import "dotenv/config";
import crypto from "crypto";
import express, { NextFunction, Request, Response } from "express";
import helmet from "helmet";
import { query } from "./db.js";
import {
  createReadOnlySignedGetUrl,
  getStorageStatus,
  StorageProjectId,
} from "./storage.js";

const app = express();
app.use(helmet());
app.use(express.json({ limit: "256kb" }));

const SESSION_TTL_HOURS = Number(process.env.SESSION_TTL_HOURS || "168");
const STREAM_TTL_SEC = Number(process.env.STREAM_URL_TTL_SECONDS || "900");
const DOWNLOAD_TTL_SEC = Number(process.env.DOWNLOAD_URL_TTL_SECONDS || "300");

function sha256Hex(value: string): string {
  return crypto.createHash("sha256").update(value, "utf8").digest("hex");
}

function hashPassword(secret: string): string {
  const salt = crypto.randomBytes(16).toString("hex");
  const hash = crypto.scryptSync(secret, salt, 64).toString("hex");
  return `${salt}:${hash}`;
}

function verifyPassword(secret: string, stored: string): boolean {
  const [salt, expectedHex] = stored.split(":");
  if (!salt || !expectedHex) return false;
  const derived = crypto.scryptSync(secret, salt, 64);
  const expected = Buffer.from(expectedHex, "hex");
  if (derived.length !== expected.length) return false;
  return crypto.timingSafeEqual(derived, expected);
}

interface AuthedUser {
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

async function getControls() {
  const res = await query<{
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
    const result = await query<{
      session_id: string;
      user_id: string;
      username: string;
      role: "USER" | "ADMIN";
      is_active: boolean;
      revoked: boolean;
      expires_at: Date;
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
    if (!row || row.revoked || !row.is_active || new Date(row.expires_at).getTime() <= Date.now()) {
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
      expiresAtMs: new Date(row.expires_at).getTime(),
    };
    next();
  } catch (err) {
    console.error("Auth check failed", err);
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
  const expiresAt = new Date(Date.now() + SESSION_TTL_HOURS * 3600 * 1000);
  await query(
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

app.get("/health", (_req, res) => {
  res.json({
    service: "KangleiSana BGMCloud API",
    databaseConfigured: Boolean(process.env.NEON_DATABASE_URL),
    storage: getStorageStatus(),
  });
});

app.post("/v1/auth/login", async (req, res) => {
  try {
    const identifier = String(req.body?.identifier || "").trim();
    const password = String(req.body?.password || "");
    if (!identifier || !password) {
      res.status(400).json({ error: "Identifier and password required" });
      return;
    }
    const result = await query<{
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
    res.json(await issueSession(user));
  } catch (err) {
    console.error("Login error", err);
    res.status(500).json({ error: "Login failed" });
  }
});

app.post("/v1/auth/secret-code", async (req, res) => {
  try {
    const code = String(req.body?.code || "").trim();
    if (!code) {
      res.status(400).json({ error: "Access code required" });
      return;
    }
    const codeHash = sha256Hex(code);
    const result = await query<{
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
    res.json(await issueSession(user));
  } catch (err) {
    console.error("Secret code login error", err);
    res.status(500).json({ error: "Access code login failed" });
  }
});

app.post("/v1/auth/refresh", async (req, res) => {
  try {
    const refreshToken = String(req.body?.refreshToken || "").trim();
    if (!refreshToken) {
      res.status(400).json({ error: "Refresh token required" });
      return;
    }
    const result = await query<{
      session_id: string;
      user_id: string;
      username: string;
      role: string;
      is_active: boolean;
    }>(
      `SELECT s.id AS session_id, u.id AS user_id, u.username, u.role, u.is_active
         FROM ks_sessions s
         JOIN ks_users u ON u.id = s.user_id
        WHERE s.refresh_hash = $1 AND s.revoked = FALSE AND u.is_active = TRUE
        LIMIT 1`,
      [sha256Hex(refreshToken)]
    );
    const row = result.rows[0];
    if (!row) {
      res.status(401).json({ error: "Refresh token invalid or revoked" });
      return;
    }
    await query("UPDATE ks_sessions SET revoked = TRUE WHERE id = $1", [row.session_id]);
    res.json(await issueSession({ id: row.user_id, username: row.username, role: row.role, is_active: row.is_active }));
  } catch (err) {
    console.error("Refresh error", err);
    res.status(500).json({ error: "Refresh failed" });
  }
});

app.post("/v1/auth/logout", requireAuth, async (req: AuthedRequest, res) => {
  await query("UPDATE ks_sessions SET revoked = TRUE WHERE id = $1", [req.auth!.sessionId]);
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

app.get("/v1/catalog/videos", requireAuth, async (req: AuthedRequest, res) => {
  const search = String(req.query.query || "").trim();
  const bucket = String(req.query.bucket || "").trim();
  const page = Math.max(1, Number(req.query.page || 1));
  const pageSize = Math.min(200, Math.max(1, Number(req.query.pageSize || 50)));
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

  const counts = await query<{ verified: string; unavailable: string }>(
    `SELECT
       COUNT(*) FILTER (WHERE available = TRUE)::text AS verified,
       COUNT(*) FILTER (WHERE available = FALSE)::text AS unavailable
     FROM ks_videos`
  );
  params.push(pageSize, offset);
  const rows = await query(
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
    items: rows.rows.map((r) => ({
      id: r.id,
      title: r.title,
      storageProject: r.storage_project,
      bucketName: r.bucket_name,
      objectKey: r.object_key,
      durationMs: Number(r.duration_ms),
      sizeBytes: Number(r.size_bytes),
      width: Number(r.width),
      height: Number(r.height),
      visible: Boolean(r.visible),
      available: Boolean(r.available),
      sha256: r.sha256 ?? null,
    })),
  });
});

app.post("/v1/videos/:videoId/stream-url", requireAuth, async (req: AuthedRequest, res) => {
  const controls = await getControls();
  if (!controls.streamingEnabled) {
    res.status(423).json({ error: "Video streaming disabled by administrator" });
    return;
  }
  const videoRes = await query(
    "SELECT id, storage_project, bucket_name, object_key, visible, available FROM ks_videos WHERE id = $1 LIMIT 1",
    [req.params.videoId]
  );
  const video = videoRes.rows[0];
  if (!video || !video.available || (!video.visible && req.auth!.role !== "ADMIN")) {
    res.status(404).json({ error: "Video unavailable" });
    return;
  }
  const signedUrl = await createReadOnlySignedGetUrl(
    video.storage_project as StorageProjectId,
    video.bucket_name,
    video.object_key,
    STREAM_TTL_SEC
  );
  res.json({
    videoId: video.id,
    signedUrl,
    storageProject: video.storage_project,
    expiresAtEpochMs: Date.now() + STREAM_TTL_SEC * 1000,
  });
});

app.post("/v1/videos/:videoId/watched", requireAuth, async (req: AuthedRequest, res) => {
  const progressMs = Math.max(0, Number(req.body?.progressMs || 0));
  const completed = Boolean(req.body?.completed);
  await query(
    `INSERT INTO ks_watched_history (user_id, video_id, progress_ms, watch_count, completed, last_watched_at)
     VALUES ($1, $2, $3, 1, $4, NOW())
     ON CONFLICT (user_id, video_id)
     DO UPDATE SET
       progress_ms = GREATEST(ks_watched_history.progress_ms, EXCLUDED.progress_ms),
       watch_count = ks_watched_history.watch_count + CASE WHEN EXCLUDED.completed THEN 1 ELSE 0 END,
       completed = ks_watched_history.completed OR EXCLUDED.completed,
       last_watched_at = NOW()`,
    [req.auth!.userId, req.params.videoId, progressMs, completed]
  );
  res.json({ ok: true });
});

app.get("/v1/history/watched", requireAuth, async (req: AuthedRequest, res) => {
  const rows = await query(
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
      videoId: r.video_id,
      title: r.title,
      storageProject: r.storage_project,
      durationMs: Number(r.duration_ms),
      progressMs: Number(r.progress_ms),
      watchCount: Number(r.watch_count),
      lastWatchedAtEpochMs: new Date(r.last_watched_at).getTime(),
    }))
  );
});

app.post("/v1/videos/:videoId/offline-authorize", requireAuth, async (req: AuthedRequest, res) => {
  const controls = await getControls();
  if (!controls.offlineSaveEnabled) {
    res.status(423).json({ error: "Offline saving disabled by administrator" });
    return;
  }
  if (controls.requireRewardForOfflineSave) {
    const token = String(req.body?.rewardVerificationToken || "").trim();
    if (!token) {
      res.status(403).json({ error: "Reward verification token required before saving offline" });
      return;
    }
    const upd = await query(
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
  const videoRes = await query(
    "SELECT id, storage_project, bucket_name, object_key, visible, available FROM ks_videos WHERE id = $1 LIMIT 1",
    [req.params.videoId]
  );
  const video = videoRes.rows[0];
  if (!video || !video.available || (!video.visible && req.auth!.role !== "ADMIN")) {
    res.status(404).json({ error: "Video unavailable" });
    return;
  }
  const expiresAt = new Date(Date.now() + controls.offlineSaveExpiryHours * 3600 * 1000);
  await query(
    `INSERT INTO ks_offline_authorizations (id, user_id, video_id, expires_at)
     VALUES ($1, $2, $3, $4)`,
    [crypto.randomUUID(), req.auth!.userId, video.id, expiresAt]
  );
  const signedDownloadUrl = await createReadOnlySignedGetUrl(
    video.storage_project as StorageProjectId,
    video.bucket_name,
    video.object_key,
    DOWNLOAD_TTL_SEC
  );
  res.json({
    videoId: video.id,
    signedDownloadUrl,
    expiresAtEpochMs: expiresAt.getTime(),
    storageProject: video.storage_project,
  });
});

app.post("/v1/ads/reward-verify", requireAuth, async (req: AuthedRequest, res) => {
  const controls = await getControls();
  if (!controls.rewardedAdsEnabled) {
    res.status(423).json({ error: "Rewarded ads disabled" });
    return;
  }
  const adUnitId = String(req.body?.adUnitId || "").trim();
  const completionToken = String(req.body?.completionToken || "").trim();
  if (!adUnitId || !completionToken) {
    res.status(400).json({ verified: false, error: "Missing reward completion proof" });
    return;
  }
  // Production: verify Unity Ads Server-to-Server callback HMAC signature before minting token.
  const verificationToken = crypto.randomBytes(24).toString("base64url");
  const expiresAt = new Date(Date.now() + 15 * 60 * 1000);
  await query(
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

// ---------------- ADMIN ENDPOINTS ----------------
app.get("/v1/admin/overview", requireAuth, requireAdmin, async (_req, res) => {
  const [counts, buckets, users, sessions, controls] = await Promise.all([
    query<{ verified: string; unavailable: string }>(
      `SELECT COUNT(*) FILTER (WHERE available)::text AS verified,
              COUNT(*) FILTER (WHERE NOT available)::text AS unavailable
         FROM ks_videos`
    ),
    query<{ storage_project: string; cnt: string }>(
      "SELECT storage_project, COUNT(*)::text AS cnt FROM ks_videos GROUP BY storage_project"
    ),
    query<{ cnt: string }>("SELECT COUNT(*)::text AS cnt FROM ks_users WHERE is_active = TRUE"),
    query<{ cnt: string }>(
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

app.put("/v1/admin/controls", requireAuth, requireAdmin, async (req, res) => {
  const c = req.body ?? {};
  const expiryHours = Math.min(720, Math.max(1, Number(c.offlineSaveExpiryHours ?? 72)));
  await query(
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
      Boolean(c.appAccessEnabled),
      Boolean(c.streamingEnabled),
      Boolean(c.offlineSaveEnabled),
      expiryHours,
      Boolean(c.bannerAdsEnabled),
      Boolean(c.rewardedAdsEnabled),
      Boolean(c.requireRewardForOfflineSave),
    ]
  );
  res.json(await getControls());
});

app.patch("/v1/admin/videos/:videoId/visibility", requireAuth, requireAdmin, async (req, res) => {
  const visible = Boolean(req.body?.visible);
  const result = await query(
    `UPDATE ks_videos SET visible = $1 WHERE id = $2
      RETURNING id, title, storage_project, bucket_name, object_key, duration_ms, size_bytes,
                width, height, visible, available, sha256`,
    [visible, req.params.videoId]
  );
  const r = result.rows[0];
  if (!r) {
    res.status(404).json({ error: "Video not found" });
    return;
  }
  res.json({
    id: r.id,
    title: r.title,
    storageProject: r.storage_project,
    bucketName: r.bucket_name,
    objectKey: r.object_key,
    durationMs: Number(r.duration_ms),
    sizeBytes: Number(r.size_bytes),
    width: Number(r.width),
    height: Number(r.height),
    visible: Boolean(r.visible),
    available: Boolean(r.available),
    sha256: r.sha256 ?? null,
  });
});

app.get("/v1/admin/users", requireAuth, requireAdmin, async (_req, res) => {
  const users = await query<{ id: string; username: string; role: string; is_active: boolean }>(
    "SELECT id, username, role, is_active FROM ks_users ORDER BY created_at DESC"
  );
  const sessions = await query<{
    id: string;
    user_id: string;
    created_at: Date;
    expires_at: Date;
    revoked: boolean;
  }>("SELECT id, user_id, created_at, expires_at, revoked FROM ks_sessions WHERE revoked = FALSE");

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

app.patch("/v1/admin/users/:userId/status", requireAuth, requireAdmin, async (req, res) => {
  const isActive = Boolean(req.body?.isActive);
  const result = await query(
    "UPDATE ks_users SET is_active = $1 WHERE id = $2 RETURNING id, username, role, is_active",
    [isActive, req.params.userId]
  );
  const u = result.rows[0];
  if (!u) {
    res.status(404).json({ error: "User not found" });
    return;
  }
  if (!isActive) {
    await query("UPDATE ks_sessions SET revoked = TRUE WHERE user_id = $1", [u.id]);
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
  await query("UPDATE ks_sessions SET revoked = TRUE WHERE id = $1", [req.params.sessionId]);
  res.json({ ok: true });
});

export { hashPassword };

const port = Number(process.env.PORT || "8080");
app.listen(port, () => {
  console.log(`KangleiSana BGMCloud API listening on :${port}`);
});
