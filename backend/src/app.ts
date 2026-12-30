import crypto from "crypto";
import express, { Express, NextFunction, Request, Response } from "express";
import helmet from "helmet";
import { DbQueryFn, isDatabaseConfigured, query as defaultQuery } from "./db.js";
import {
  clampPresignTtl,
  createS3StorageService,
  inferVideoMimeType,
  isValidStorageProjectId,
  STORAGE_REGION,
  StorageProjectId,
  StorageService,
} from "./storage.js";

export interface AppDependencies {
  dbQuery?: DbQueryFn;
  storage?: StorageService;
  env?: NodeJS.ProcessEnv;
}

export interface AuthedUser {
  sessionId: string;
  userId: string;
  username: string;
  role: "USER" | "ADMIN";
  isActive: boolean;
  expiresAtMs: number;
}

interface AuthedRequest extends Request {
  auth?: AuthedUser;
}

export function sha256Hex(value: string): string {
  return crypto.createHash("sha256").update(value, "utf8").digest("hex");
}

export function timingSafeEqualStrings(a: string, b: string): boolean {
  const bufA = crypto.createHash("sha256").update(a, "utf8").digest();
  const bufB = crypto.createHash("sha256").update(b, "utf8").digest();
  return crypto.timingSafeEqual(bufA, bufB);
}

export function hashPassword(secret: string): string {
  const salt = crypto.randomBytes(16).toString("hex");
  const hash = crypto.scryptSync(secret, salt, 64).toString("hex");
  return `${salt}:${hash}`;
}

export function verifyPassword(secret: string, stored: string): boolean {
  const [salt, expectedHex] = stored.split(":");
  if (!salt || !expectedHex) return false;
  if (!/^[0-9a-f]+$/i.test(expectedHex)) return false;
  const derived = crypto.scryptSync(secret, salt, 64);
  const expected = Buffer.from(expectedHex, "hex");
  if (derived.length !== expected.length) return false;
  return crypto.timingSafeEqual(derived, expected);
}

function parsePositiveInt(raw: string | undefined, fallback: number, min: number, max: number): number {
  if (!raw || !raw.trim()) return fallback;
  const parsed = Number(raw.trim());
  if (!Number.isFinite(parsed)) return fallback;
  return Math.min(max, Math.max(min, Math.floor(parsed)));
}

function isValidVideoId(value: string): boolean {
  return typeof value === "string" && value.length >= 1 && value.length <= 160 && !/[\u0000\r\n]/.test(value);
}

function isValidUuid(value: string): boolean {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value);
}

function parseAllowedOrigins(raw: string | undefined): Set<string> {
  if (!raw || !raw.trim()) return new Set();
  return new Set(
    raw
      .split(",")
      .map((item) => item.trim().replace(/\/+$/, ""))
      .filter((item) => item.length > 0 && item !== "*")
  );
}

function mapVideoRow(r: Record<string, unknown>) {
  return {
    id: String(r.id),
    title: String(r.title),
    storageProject: String(r.storage_project),
    bucketName: String(r.bucket_name),
    objectKey: String(r.object_key),
    durationMs: Number(r.duration_ms ?? 0),
    sizeBytes: Number(r.size_bytes ?? 0),
    width: Number(r.width ?? 0),
    height: Number(r.height ?? 0),
    visible: Boolean(r.visible),
    available: Boolean(r.available),
    sha256: r.sha256 ? String(r.sha256) : null,
  };
}

export function createApp(deps: AppDependencies = {}): Express {
  const env = deps.env ?? process.env;
  const dbQuery: DbQueryFn = deps.dbQuery ?? ((text, params) => defaultQuery(text, params));
  const storage: StorageService = deps.storage ?? createS3StorageService(env);

  const sessionTtlHours = parsePositiveInt(env.SESSION_TTL_HOURS, 168, 1, 720);
  const streamTtlSec = clampPresignTtl(parsePositiveInt(env.STREAM_URL_TTL_SECONDS, 900, 60, 3600));
  const downloadTtlSec = clampPresignTtl(parsePositiveInt(env.DOWNLOAD_URL_TTL_SECONDS, 300, 60, 3600));
  const allowedOrigins = parseAllowedOrigins(env.CORS_ALLOWED_ORIGIN);

  const app = express();
  app.disable("x-powered-by");
  app.use(helmet());
  app.use(express.json({ limit: "256kb" }));

  // Strict origin allowlist CORS (never wildcard '*' on authenticated APIs)
  app.use((req: Request, res: Response, next: NextFunction) => {
    const origin = req.headers.origin?.trim().replace(/\/+$/, "");
    if (origin && allowedOrigins.has(origin)) {
      res.setHeader("Access-Control-Allow-Origin", origin);
      res.setHeader("Vary", "Origin");
      res.setHeader("Access-Control-Allow-Methods", "GET,POST,PUT,PATCH,DELETE,OPTIONS");
      res.setHeader("Access-Control-Allow-Headers", "Authorization,Content-Type,X-Client-App");
    }
    if (req.method === "OPTIONS") {
      res.status(204).end();
      return;
    }
    next();
  });

  // Malformed JSON body guard
  app.use((err: unknown, _req: Request, res: Response, next: NextFunction) => {
    if (err && typeof err === "object" && "type" in err && (err as { type?: string }).type === "entity.parse.failed") {
      res.status(400).json({ error: "Invalid JSON payload" });
      return;
    }
    next(err);
  });

  async function getControls() {
    const res = await dbQuery<{
      app_access_enabled: boolean;
      streaming_enabled: boolean;
      offline_save_enabled: boolean;
      offline_save_expiry_hours: number;
      banner_ads_enabled: boolean;
      rewarded_ads_enabled: boolean;
      require_reward_for_offline_save: boolean;
    }>("SELECT * FROM ks_controls WHERE id = 1");
    const row = res.rows[0];
    return {
      appAccessEnabled: row?.app_access_enabled ?? true,
      streamingEnabled: row?.streaming_enabled ?? true,
      offlineSaveEnabled: row?.offline_save_enabled ?? true,
      offlineSaveExpiryHours: row?.offline_save_expiry_hours ?? 72,
      bannerAdsEnabled: row?.banner_ads_enabled ?? true,
      rewardedAdsEnabled: row?.rewarded_ads_enabled ?? true,
      requireRewardForOfflineSave: row?.require_reward_for_offline_save ?? false,
    };
  }

  async function requireAuth(req: AuthedRequest, res: Response, next: NextFunction) {
    try {
      const header = req.headers.authorization || "";
      const token = header.startsWith("Bearer ") ? header.slice(7).trim() : "";
      if (!token) {
        res.status(401).json({ error: "Missing bearer token" });
        return;
      }
      const tokenHash = sha256Hex(token);
      const result = await dbQuery<{
        session_id: string;
        user_id: string;
        username: string;
        role: "USER" | "ADMIN";
        is_active: boolean;
        revoked: boolean;
        expires_at: Date | string;
      }>(
        `SELECT s.id AS session_id, u.id AS user_id, u.username, u.role, u.is_active,
                s.revoked, s.expires_at
           FROM ks_sessions s
           JOIN ks_users u ON u.id = s.user_id
          WHERE s.token_hash = $1
          LIMIT 1`,
        [tokenHash]
      );
      const row = result.rows[0];
      const expiresAtMs = row ? new Date(row.expires_at).getTime() : 0;
      if (!row || row.revoked || !row.is_active || !Number.isFinite(expiresAtMs) || expiresAtMs <= Date.now()) {
        res.status(401).json({ error: "Session expired or revoked" });
        return;
      }
      const controls = await getControls();
      if (!controls.appAccessEnabled && row.role !== "ADMIN") {
        res.status(423).json({ error: "Application access disabled by administrator" });
        return;
      }
      req.auth = {
        sessionId: row.session_id,
        userId: row.user_id,
        username: row.username,
        role: row.role,
        isActive: row.is_active,
        expiresAtMs,
      };
      next();
    } catch (err) {
      console.error("Auth check failed", err instanceof Error ? err.message : "unknown");
      res.status(500).json({ error: "Authentication service error" });
    }
  }

  function requireAdmin(req: AuthedRequest, res: Response, next: NextFunction) {
    if (!req.auth || req.auth.role !== "ADMIN") {
      res.status(403).json({ error: "Administrator role required" });
      return;
    }
    next();
  }

  async function issueSession(user: { id: string; username: string; role: string; is_active: boolean }) {
    const sessionId = crypto.randomUUID();
    const accessToken = crypto.randomBytes(32).toString("base64url");
    const refreshToken = crypto.randomBytes(32).toString("base64url");
    const expiresAt = new Date(Date.now() + sessionTtlHours * 3600 * 1000);
    await dbQuery(
      `INSERT INTO ks_sessions (id, user_id, token_hash, refresh_hash, revoked, expires_at)
       VALUES ($1, $2, $3, $4, FALSE, $5)`,
      [sessionId, user.id, sha256Hex(accessToken), sha256Hex(refreshToken), expiresAt]
    );
    return {
      sessionId,
      accessToken,
      refreshToken,
      userId: user.id,
      username: user.username,
      role: user.role,
      isActive: user.is_active,
      expiresAtEpochMs: expiresAt.getTime(),
    };
  }

  // ---------------- HEALTH (booleans only, never exposes secrets) ----------------
  app.get("/health", (_req, res) => {
    res.json({
      service: "KangleiSana BGMCloud API",
      region: STORAGE_REGION,
      databaseConfigured: isDatabaseConfigured(env),
      apiSecretConfigured: Boolean(env.BGMCLOUD_API_SECRET?.trim()),
      authSessionSecretConfigured: Boolean(env.AUTH_SESSION_SECRET?.trim()),
      adminBootstrapConfigured: Boolean(env.ADMIN_BOOTSTRAP_CODE?.trim()),
      storage: storage.getStorageStatus(),
    });
  });

  // ---------------- AUTHENTICATION ----------------
  app.post("/v1/auth/bootstrap-admin", async (req, res) => {
    try {
      const configuredCode = env.ADMIN_BOOTSTRAP_CODE?.trim() ?? "";
      if (!configuredCode) {
        res.status(403).json({ error: "Admin bootstrap is not enabled" });
        return;
      }
      const providedCode = typeof req.body?.bootstrapCode === "string" ? req.body.bootstrapCode.trim() : "";
      const username = typeof req.body?.username === "string" ? req.body.username.trim() : "";
      const password = typeof req.body?.password === "string" ? req.body.password : "";

      if (!providedCode || !timingSafeEqualStrings(providedCode, configuredCode)) {
        res.status(401).json({ error: "Invalid bootstrap code" });
        return;
      }
      if (username.length < 3 || username.length > 64 || password.length < 10) {
        res.status(400).json({ error: "Username (3-64 chars) and password (min 10 chars) required" });
        return;
      }
      const existingAdmins = await dbQuery<{ cnt: string }>(
        "SELECT COUNT(*)::text AS cnt FROM ks_users WHERE role = 'ADMIN'"
      );
      if (Number(existingAdmins.rows[0]?.cnt ?? 0) > 0) {
        res.status(409).json({ error: "Admin account already exists; bootstrap locked" });
        return;
      }
      const userId = crypto.randomUUID();
      const inserted = await dbQuery<{
        id: string;
        username: string;
        role: string;
        is_active: boolean;
      }>(
        `INSERT INTO ks_users (id, username, password_hash, role, is_active)
         VALUES ($1, $2, $3, 'ADMIN', TRUE)
         RETURNING id, username, role, is_active`,
        [userId, username, hashPassword(password)]
      );
      res.status(201).json(await issueSession(inserted.rows[0]));
    } catch (err) {
      console.error("Bootstrap admin error", err instanceof Error ? err.message : "unknown");
      res.status(500).json({ error: "Admin bootstrap failed" });
    }
  });

  app.post("/v1/auth/login", async (req, res) => {
    try {
      const identifier = typeof req.body?.identifier === "string" ? req.body.identifier.trim() : "";
      const password = typeof req.body?.password === "string" ? req.body.password : "";
      if (!identifier || !password || identifier.length > 160 || password.length > 512) {
        res.status(400).json({ error: "Identifier and password required" });
        return;
      }
      const result = await dbQuery<{
        id: string;
        username: string;
        password_hash: string;
        role: string;
        is_active: boolean;
      }>(
        `SELECT id, username, password_hash, role, is_active
           FROM ks_users
          WHERE LOWER(username) = LOWER($1) OR LOWER(email) = LOWER($1)
          LIMIT 1`,
        [identifier]
      );
      const user = result.rows[0];
      if (!user || !user.is_active || !verifyPassword(password, user.password_hash)) {
        res.status(401).json({ error: "Invalid credentials or inactive account" });
        return;
      }
      const controls = await getControls();
      if (!controls.appAccessEnabled && user.role !== "ADMIN") {
        res.status(423).json({ error: "Application access disabled by administrator" });
        return;
      }
      res.json(await issueSession(user));
    } catch (err) {
      console.error("Login error", err instanceof Error ? err.message : "unknown");
      res.status(500).json({ error: "Login failed" });
    }
  });

  app.post("/v1/auth/secret-code", async (req, res) => {
    try {
      const code = typeof req.body?.code === "string" ? req.body.code.trim() : "";
      if (!code || code.length > 256) {
        res.status(400).json({ error: "Access code required" });
        return;
      }
      const codeHash = sha256Hex(code);
      const result = await dbQuery<{
        id: string;
        username: string;
        role: string;
        is_active: boolean;
      }>(
        `SELECT u.id, u.username, u.role, u.is_active
           FROM ks_access_codes c
           JOIN ks_users u ON u.id = c.user_id
          WHERE c.code_hash = $1
            AND c.is_active = TRUE
            AND (c.expires_at IS NULL OR c.expires_at > NOW())
            AND u.is_active = TRUE
          LIMIT 1`,
        [codeHash]
      );
      const user = result.rows[0];
      if (!user) {
        res.status(401).json({ error: "Invalid or expired secret code" });
        return;
      }
      const controls = await getControls();
      if (!controls.appAccessEnabled && user.role !== "ADMIN") {
        res.status(423).json({ error: "Application access disabled by administrator" });
        return;
      }
      res.json(await issueSession(user));
    } catch (err) {
      console.error("Secret code login error", err instanceof Error ? err.message : "unknown");
      res.status(500).json({ error: "Access code login failed" });
    }
  });

  app.post("/v1/auth/refresh", async (req, res) => {
    try {
      const refreshToken = typeof req.body?.refreshToken === "string" ? req.body.refreshToken.trim() : "";
      if (!refreshToken || refreshToken.length > 256) {
        res.status(400).json({ error: "Refresh token required" });
        return;
      }
      const result = await dbQuery<{
        session_id: string;
        user_id: string;
        username: string;
        role: string;
        is_active: boolean;
      }>(
        `SELECT s.id AS session_id, u.id AS user_id, u.username, u.role, u.is_active
           FROM ks_sessions s
           JOIN ks_users u ON u.id = s.user_id
          WHERE s.refresh_hash = $1
            AND s.revoked = FALSE
            AND s.expires_at > NOW()
            AND u.is_active = TRUE
          LIMIT 1`,
        [sha256Hex(refreshToken)]
      );
      const row = result.rows[0];
      if (!row) {
        res.status(401).json({ error: "Refresh token invalid, expired, or revoked" });
        return;
      }
      const controls = await getControls();
      if (!controls.appAccessEnabled && row.role !== "ADMIN") {
        res.status(423).json({ error: "Application access disabled by administrator" });
        return;
      }
      await dbQuery("UPDATE ks_sessions SET revoked = TRUE WHERE id = $1", [row.session_id]);
      res.json(
        await issueSession({
          id: row.user_id,
          username: row.username,
          role: row.role,
          is_active: row.is_active,
        })
      );
    } catch (err) {
      console.error("Refresh error", err instanceof Error ? err.message : "unknown");
      res.status(500).json({ error: "Refresh failed" });
    }
  });

  app.post("/v1/auth/logout", requireAuth, async (req: AuthedRequest, res) => {
    await dbQuery("UPDATE ks_sessions SET revoked = TRUE WHERE id = $1", [req.auth!.sessionId]);
    res.json({ ok: true });
  });

  app.get("/v1/session/me", requireAuth, async (req: AuthedRequest, res) => {
    const controls = await getControls();
    res.json({
      sessionId: req.auth!.sessionId,
      userId: req.auth!.userId,
      username: req.auth!.username,
      role: req.auth!.role,
      isActive: req.auth!.isActive,
      revoked: false,
      expiresAtEpochMs: req.auth!.expiresAtMs,
      controls,
    });
  });

  app.get("/v1/config/controls", requireAuth, async (_req, res) => {
    res.json(await getControls());
  });

  // ---------------- CATALOGUE & METADATA ----------------
  app.get("/v1/catalog/videos", requireAuth, async (req: AuthedRequest, res) => {
    const search = typeof req.query.query === "string" ? req.query.query.trim().slice(0, 120) : "";
    const bucket = typeof req.query.bucket === "string" ? req.query.bucket.trim() : "";
    if (bucket && !isValidStorageProjectId(bucket)) {
      res.status(400).json({ error: "Invalid storage project filter" });
      return;
    }
    const page = parsePositiveInt(typeof req.query.page === "string" ? req.query.page : undefined, 1, 1, 10000);
    const pageSize = parsePositiveInt(
      typeof req.query.pageSize === "string" ? req.query.pageSize : undefined,
      50,
      1,
      200
    );
    const offset = (page - 1) * pageSize;
    const isAdmin = req.auth!.role === "ADMIN";

    const where: string[] = [];
    const params: unknown[] = [];
    if (!isAdmin) where.push("visible = TRUE");
    if (search) {
      params.push(`%${search}%`);
      where.push(`title ILIKE $${params.length}`);
    }
    if (bucket) {
      params.push(bucket);
      where.push(`storage_project = $${params.length}`);
    }
    const whereClause = where.length ? `WHERE ${where.join(" AND ")}` : "";

    const counts = await dbQuery<{ verified: string; unavailable: string }>(
      `SELECT
         COUNT(*) FILTER (WHERE available = TRUE)::text AS verified,
         COUNT(*) FILTER (WHERE available = FALSE)::text AS unavailable
       FROM ks_videos`
    );
    params.push(pageSize, offset);
    const rows = await dbQuery(
      `SELECT id, title, storage_project, bucket_name, object_key, duration_ms, size_bytes,
              width, height, visible, available, sha256
         FROM ks_videos
         ${whereClause}
        ORDER BY title ASC
        LIMIT $${params.length - 1} OFFSET $${params.length}`,
      params
    );

    res.json({
      totalVerified: Number(counts.rows[0]?.verified ?? 0),
      totalUnavailable: Number(counts.rows[0]?.unavailable ?? 0),
      page,
      pageSize,
      items: rows.rows.map((r) => mapVideoRow(r)),
    });
  });

  app.get("/v1/videos/:videoId", requireAuth, async (req: AuthedRequest, res) => {
    const videoId = req.params.videoId;
    if (!isValidVideoId(videoId)) {
      res.status(400).json({ error: "Invalid videoId" });
      return;
    }
    const result = await dbQuery(
      `SELECT id, title, storage_project, bucket_name, object_key, duration_ms, size_bytes,
              width, height, visible, available, sha256
         FROM ks_videos
        WHERE id = $1
        LIMIT 1`,
      [videoId]
    );
    const row = result.rows[0];
    if (!row || (!row.visible && req.auth!.role !== "ADMIN")) {
      res.status(404).json({ error: "Video not found" });
      return;
    }
    res.json(mapVideoRow(row));
  });

  // ---------------- STREAMING (presigned GET, never downloads automatically) ----------------
  app.post("/v1/videos/:videoId/stream-url", requireAuth, async (req: AuthedRequest, res) => {
    const videoId = req.params.videoId;
    if (!isValidVideoId(videoId)) {
      res.status(400).json({ error: "Invalid videoId" });
      return;
    }
    const controls = await getControls();
    if (!controls.streamingEnabled) {
      res.status(423).json({ error: "Video streaming disabled by administrator" });
      return;
    }
    const videoRes = await dbQuery(
      "SELECT id, storage_project, bucket_name, object_key, visible, available FROM ks_videos WHERE id = $1 LIMIT 1",
      [videoId]
    );
    const video = videoRes.rows[0];
    if (!video || !video.available || (!video.visible && req.auth!.role !== "ADMIN")) {
      res.status(404).json({ error: "Video unavailable" });
      return;
    }
    if (!isValidStorageProjectId(String(video.storage_project))) {
      res.status(500).json({ error: "Invalid storage project routing" });
      return;
    }
    const signedUrl = await storage.createReadOnlySignedGetUrl(
      video.storage_project as StorageProjectId,
      String(video.bucket_name),
      String(video.object_key),
      streamTtlSec
    );
    let headContentType: string | null = null;
    let headSizeBytes: number | null = null;
    try {
      const head = await storage.headArchiveObject(
        video.storage_project as StorageProjectId,
        String(video.bucket_name),
        String(video.object_key)
      );
      headContentType = head.contentType;
      headSizeBytes = head.sizeBytes > 0 ? head.sizeBytes : null;
    } catch {
      // Non-fatal: presigned GET still works even if HEAD metadata probe is unavailable
    }
    const contentType = inferVideoMimeType(String(video.object_key), headContentType);
    res.json({
      videoId: String(video.id),
      signedUrl,
      storageProject: String(video.storage_project),
      expiresAtEpochMs: Date.now() + streamTtlSec * 1000,
      contentType,
      sizeBytes: headSizeBytes,
    });
  });

  // ---------------- WATCHED HISTORY (strictly separate from offline save) ----------------
  app.post("/v1/videos/:videoId/watched", requireAuth, async (req: AuthedRequest, res) => {
    const videoId = req.params.videoId;
    if (!isValidVideoId(videoId)) {
      res.status(400).json({ error: "Invalid videoId" });
      return;
    }
    const rawProgress = Number(req.body?.progressMs ?? 0);
    if (!Number.isFinite(rawProgress) || rawProgress < 0) {
      res.status(400).json({ error: "progressMs must be a non-negative number" });
      return;
    }
    const progressMs = Math.floor(rawProgress);
    const completed = Boolean(req.body?.completed);
    await dbQuery(
      `INSERT INTO ks_watched_history (user_id, video_id, progress_ms, watch_count, completed, last_watched_at)
       VALUES ($1, $2, $3, 1, $4, NOW())
       ON CONFLICT (user_id, video_id)
       DO UPDATE SET
         progress_ms = GREATEST(ks_watched_history.progress_ms, EXCLUDED.progress_ms),
         watch_count = ks_watched_history.watch_count + CASE WHEN EXCLUDED.completed THEN 1 ELSE 0 END,
         completed = ks_watched_history.completed OR EXCLUDED.completed,
         last_watched_at = NOW()`,
      [req.auth!.userId, videoId, progressMs, completed]
    );
    res.json({ ok: true });
  });

  app.get("/v1/history/watched", requireAuth, async (req: AuthedRequest, res) => {
    const rows = await dbQuery(
      `SELECT w.video_id, v.title, v.storage_project, v.duration_ms,
              w.progress_ms, w.watch_count, w.last_watched_at
         FROM ks_watched_history w
         JOIN ks_videos v ON v.id = w.video_id
        WHERE w.user_id = $1
        ORDER BY w.last_watched_at DESC`,
      [req.auth!.userId]
    );
    res.json(
      rows.rows.map((r) => ({
        videoId: String(r.video_id),
        title: String(r.title),
        storageProject: String(r.storage_project),
        durationMs: Number(r.duration_ms ?? 0),
        progressMs: Number(r.progress_ms ?? 0),
        watchCount: Number(r.watch_count ?? 1),
        lastWatchedAtEpochMs: new Date(String(r.last_watched_at)).getTime(),
      }))
    );
  });

  // ---------------- EXPLICIT OFFLINE SAVE AUTHORIZATION ONLY ----------------
  app.post("/v1/videos/:videoId/offline-authorize", requireAuth, async (req: AuthedRequest, res) => {
    const videoId = req.params.videoId;
    if (!isValidVideoId(videoId)) {
      res.status(400).json({ error: "Invalid videoId" });
      return;
    }
    const controls = await getControls();
    if (!controls.offlineSaveEnabled) {
      res.status(423).json({ error: "Offline saving disabled by administrator" });
      return;
    }
    if (controls.requireRewardForOfflineSave) {
      const token =
        typeof req.body?.rewardVerificationToken === "string"
          ? req.body.rewardVerificationToken.trim()
          : "";
      if (!token) {
        res.status(403).json({ error: "Reward verification token required before saving offline" });
        return;
      }
      const upd = await dbQuery(
        `UPDATE ks_reward_tokens
            SET consumed = TRUE
          WHERE token_hash = $1 AND user_id = $2 AND consumed = FALSE AND expires_at > NOW()
          RETURNING token_hash`,
        [sha256Hex(token), req.auth!.userId]
      );
      if (!upd.rows[0]) {
        res.status(403).json({ error: "Invalid or expired reward token" });
        return;
      }
    }
    const videoRes = await dbQuery(
      "SELECT id, storage_project, bucket_name, object_key, visible, available FROM ks_videos WHERE id = $1 LIMIT 1",
      [videoId]
    );
    const video = videoRes.rows[0];
    if (!video || !video.available || (!video.visible && req.auth!.role !== "ADMIN")) {
      res.status(404).json({ error: "Video unavailable" });
      return;
    }
    if (!isValidStorageProjectId(String(video.storage_project))) {
      res.status(500).json({ error: "Invalid storage project routing" });
      return;
    }
    const expiresAt = new Date(Date.now() + controls.offlineSaveExpiryHours * 3600 * 1000);
    await dbQuery(
      `INSERT INTO ks_offline_authorizations (id, user_id, video_id, expires_at)
       VALUES ($1, $2, $3, $4)`,
      [crypto.randomUUID(), req.auth!.userId, video.id, expiresAt]
    );
    const signedDownloadUrl = await storage.createReadOnlySignedGetUrl(
      video.storage_project as StorageProjectId,
      String(video.bucket_name),
      String(video.object_key),
      downloadTtlSec
    );
    res.json({
      videoId: String(video.id),
      signedDownloadUrl,
      expiresAtEpochMs: expiresAt.getTime(),
      storageProject: String(video.storage_project),
    });
  });

  app.post("/v1/ads/reward-verify", requireAuth, async (req: AuthedRequest, res) => {
    const controls = await getControls();
    if (!controls.rewardedAdsEnabled) {
      res.status(423).json({ error: "Rewarded ads disabled" });
      return;
    }
    const adUnitId = typeof req.body?.adUnitId === "string" ? req.body.adUnitId.trim() : "";
    const completionToken =
      typeof req.body?.completionToken === "string" ? req.body.completionToken.trim() : "";
    if (!adUnitId || !completionToken || adUnitId.length > 128 || completionToken.length > 512) {
      res.status(400).json({ verified: false, error: "Missing reward completion proof" });
      return;
    }
    // Note: in production, verify Unity Ads S2S callback HMAC signature using BGMCLOUD_API_SECRET
    // before minting single-use reward verification tokens.
    const verificationToken = crypto.randomBytes(24).toString("base64url");
    const expiresAt = new Date(Date.now() + 15 * 60 * 1000);
    await dbQuery(
      `INSERT INTO ks_reward_tokens (token_hash, user_id, ad_unit_id, expires_at)
       VALUES ($1, $2, $3, $4)`,
      [sha256Hex(verificationToken), req.auth!.userId, adUnitId, expiresAt]
    );
    res.json({
      verified: true,
      rewardVerificationToken: verificationToken,
      expiresAtEpochMs: expiresAt.getTime(),
    });
  });

  // ---------------- ADMIN CONTROLS & READ-ONLY ARCHIVE LISTING ----------------
  app.get("/v1/admin/overview", requireAuth, requireAdmin, async (_req, res) => {
    const [counts, buckets, users, sessions, controls] = await Promise.all([
      dbQuery<{ verified: string; unavailable: string }>(
        `SELECT COUNT(*) FILTER (WHERE available)::text AS verified,
                COUNT(*) FILTER (WHERE NOT available)::text AS unavailable
           FROM ks_videos`
      ),
      dbQuery<{ storage_project: string; cnt: string }>(
        "SELECT storage_project, COUNT(*)::text AS cnt FROM ks_videos GROUP BY storage_project"
      ),
      dbQuery<{ cnt: string }>("SELECT COUNT(*)::text AS cnt FROM ks_users WHERE is_active = TRUE"),
      dbQuery<{ cnt: string }>(
        "SELECT COUNT(*)::text AS cnt FROM ks_sessions WHERE revoked = FALSE AND expires_at > NOW()"
      ),
      getControls(),
    ]);
    const bucketCounts: Record<string, number> = {};
    for (const row of buckets.rows) {
      bucketCounts[row.storage_project] = Number(row.cnt);
    }
    res.json({
      totalVerified: Number(counts.rows[0]?.verified ?? 0),
      totalUnavailable: Number(counts.rows[0]?.unavailable ?? 0),
      bucketCounts,
      activeUsers: Number(users.rows[0]?.cnt ?? 0),
      activeSessions: Number(sessions.rows[0]?.cnt ?? 0),
      controls,
    });
  });

  app.get("/v1/admin/storage/:project/objects", requireAuth, requireAdmin, async (req, res) => {
    const project = req.params.project;
    if (!isValidStorageProjectId(project)) {
      res.status(400).json({ error: "Invalid storage project" });
      return;
    }
    try {
      const prefix = typeof req.query.prefix === "string" ? req.query.prefix.trim() : undefined;
      const continuationToken =
        typeof req.query.continuationToken === "string" ? req.query.continuationToken.trim() : undefined;
      const maxKeys = parsePositiveInt(
        typeof req.query.maxKeys === "string" ? req.query.maxKeys : undefined,
        50,
        1,
        200
      );
      const listing = await storage.listArchiveObjects(project, {
        prefix: prefix || undefined,
        continuationToken: continuationToken || undefined,
        maxKeys,
      });
      res.json(listing);
    } catch (err) {
      console.error("Archive list error", err instanceof Error ? err.message : "unknown");
      res.status(502).json({ error: "Unable to list objects for storage project" });
    }
  });

  app.put("/v1/admin/controls", requireAuth, requireAdmin, async (req, res) => {
    const c = req.body ?? {};
    const requiredBooleans = [
      "appAccessEnabled",
      "streamingEnabled",
      "offlineSaveEnabled",
      "bannerAdsEnabled",
      "rewardedAdsEnabled",
      "requireRewardForOfflineSave",
    ];
    for (const key of requiredBooleans) {
      if (typeof c[key] !== "boolean") {
        res.status(400).json({ error: `Field '${key}' must be a boolean` });
        return;
      }
    }
    const rawHours = Number(c.offlineSaveExpiryHours);
    if (!Number.isFinite(rawHours) || rawHours < 1 || rawHours > 720) {
      res.status(400).json({ error: "offlineSaveExpiryHours must be between 1 and 720" });
      return;
    }
    const expiryHours = Math.floor(rawHours);
    await dbQuery(
      `UPDATE ks_controls
          SET app_access_enabled = $1,
              streaming_enabled = $2,
              offline_save_enabled = $3,
              offline_save_expiry_hours = $4,
              banner_ads_enabled = $5,
              rewarded_ads_enabled = $6,
              require_reward_for_offline_save = $7,
              updated_at = NOW()
        WHERE id = 1`,
      [
        c.appAccessEnabled,
        c.streamingEnabled,
        c.offlineSaveEnabled,
        expiryHours,
        c.bannerAdsEnabled,
        c.rewardedAdsEnabled,
        c.requireRewardForOfflineSave,
      ]
    );
    res.json(await getControls());
  });

  app.patch("/v1/admin/videos/:videoId/visibility", requireAuth, requireAdmin, async (req, res) => {
    const videoId = req.params.videoId;
    if (!isValidVideoId(videoId) || typeof req.body?.visible !== "boolean") {
      res.status(400).json({ error: "Valid videoId and boolean 'visible' field required" });
      return;
    }
    const result = await dbQuery(
      `UPDATE ks_videos SET visible = $1 WHERE id = $2
        RETURNING id, title, storage_project, bucket_name, object_key, duration_ms, size_bytes,
                  width, height, visible, available, sha256`,
      [req.body.visible, videoId]
    );
    const r = result.rows[0];
    if (!r) {
      res.status(404).json({ error: "Video not found" });
      return;
    }
    res.json(mapVideoRow(r));
  });

  app.get("/v1/admin/users", requireAuth, requireAdmin, async (_req, res) => {
    const users = await dbQuery<{ id: string; username: string; role: string; is_active: boolean }>(
      "SELECT id, username, role, is_active FROM ks_users ORDER BY created_at DESC"
    );
    const sessions = await dbQuery<{
      id: string;
      user_id: string;
      created_at: Date | string;
      expires_at: Date | string;
      revoked: boolean;
    }>("SELECT id, user_id, created_at, expires_at, revoked FROM ks_sessions WHERE revoked = FALSE AND expires_at > NOW()");

    res.json(
      users.rows.map((u) => ({
        userId: u.id,
        username: u.username,
        role: u.role,
        isActive: u.is_active,
        activeSessions: sessions.rows
          .filter((s) => s.user_id === u.id)
          .map((s) => ({
            sessionId: s.id,
            createdAtEpochMs: new Date(s.created_at).getTime(),
            expiresAtEpochMs: new Date(s.expires_at).getTime(),
            revoked: s.revoked,
          })),
      }))
    );
  });

  app.get("/v1/admin/users/:userId/sessions", requireAuth, requireAdmin, async (req, res) => {
    if (!isValidUuid(req.params.userId)) {
      res.status(400).json({ error: "Invalid userId" });
      return;
    }
    const sessions = await dbQuery<{
      id: string;
      created_at: Date | string;
      expires_at: Date | string;
      revoked: boolean;
    }>(
      "SELECT id, created_at, expires_at, revoked FROM ks_sessions WHERE user_id = $1 ORDER BY created_at DESC",
      [req.params.userId]
    );
    res.json(
      sessions.rows.map((s) => ({
        sessionId: s.id,
        createdAtEpochMs: new Date(s.created_at).getTime(),
        expiresAtEpochMs: new Date(s.expires_at).getTime(),
        revoked: s.revoked,
      }))
    );
  });

  app.patch("/v1/admin/users/:userId/status", requireAuth, requireAdmin, async (req, res) => {
    if (!isValidUuid(req.params.userId) || typeof req.body?.isActive !== "boolean") {
      res.status(400).json({ error: "Valid userId and boolean 'isActive' field required" });
      return;
    }
    const isActive = req.body.isActive;
    const result = await dbQuery<{ id: string; username: string; role: string; is_active: boolean }>(
      "UPDATE ks_users SET is_active = $1 WHERE id = $2 RETURNING id, username, role, is_active",
      [isActive, req.params.userId]
    );
    const u = result.rows[0];
    if (!u) {
      res.status(404).json({ error: "User not found" });
      return;
    }
    if (!isActive) {
      await dbQuery("UPDATE ks_sessions SET revoked = TRUE WHERE user_id = $1", [u.id]);
    }
    res.json({
      userId: u.id,
      username: u.username,
      role: u.role,
      isActive: u.is_active,
      activeSessions: [],
    });
  });

  app.post("/v1/admin/sessions/:sessionId/revoke", requireAuth, requireAdmin, async (req, res) => {
    if (!isValidUuid(req.params.sessionId)) {
      res.status(400).json({ error: "Invalid sessionId" });
      return;
    }
    await dbQuery("UPDATE ks_sessions SET revoked = TRUE WHERE id = $1", [req.params.sessionId]);
    res.json({ ok: true });
  });

  // Catch-all 404
  app.use((_req, res) => {
    res.status(404).json({ error: "Endpoint not found" });
  });

  // Final error handler (never leaks stack traces or env vars)
  app.use((err: unknown, _req: Request, res: Response, _next: NextFunction) => {
    console.error("Unhandled API error", err instanceof Error ? err.message : "unknown");
    res.status(500).json({ error: "Internal server error" });
  });

  return app;
}
