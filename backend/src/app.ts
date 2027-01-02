import crypto from "crypto";
import express, { Express, NextFunction, Request, Response } from "express";
import helmet from "helmet";
import {
  DbQueryFn,
  ensureRewardTicketSchema,
  ensureVersionAndAnalyticsSchema,
  isDatabaseConfigured,
  query as defaultQuery,
  runInTransaction,
} from "./db.js";
import {
  clampPresignTtl,
  classifyMediaKind,
  createS3StorageService,
  inferMediaMimeType,
  isValidStorageProjectId,
  STORAGE_REGION,
  StorageAccessError,
  StorageProjectId,
  StorageService,
} from "./storage.js";
import {
  BlockedVersionRecord,
  compareVersions,
  DEFAULT_UPDATE_MESSAGE,
  evaluateVersionAccess,
  normalizeVersion,
  sanitizeDownloadUrl,
  VersionPolicyRecord,
} from "./version-policy.js";

export interface AppDependencies {
  dbQuery?: DbQueryFn;
  dbTransaction?: <T>(fn: (txQuery: DbQueryFn) => Promise<T>) => Promise<T>;
  ensureSchema?: () => Promise<void>;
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

const FREE_TICKET_REWARD_MINUTES = 5;

const FREE_ACCESS_PACKAGES: Record<
  "PACK_1" | "PACK_5" | "PACK_30",
  { id: "PACK_1" | "PACK_5" | "PACK_30"; requiredAds: number; rewardMinutes: number; label: string }
> = {
  PACK_1: { id: "PACK_1", requiredAds: 1, rewardMinutes: FREE_TICKET_REWARD_MINUTES, label: "1 ad = 5 minutes" },
  PACK_5: { id: "PACK_5", requiredAds: 5, rewardMinutes: 5 * FREE_TICKET_REWARD_MINUTES, label: "5 ads = 25 minutes" },
  PACK_30: { id: "PACK_30", requiredAds: 30, rewardMinutes: 30 * FREE_TICKET_REWARD_MINUTES, label: "30 ads = 150 minutes" },
};

const TICKET_UNUSED_TTL_MS = 7 * 24 * 60 * 60 * 1000;

function sanitizeOwnerContactDestination(raw: string | undefined): string | null {
  const trimmed = raw?.trim() ?? "";
  if (!trimmed || trimmed.length > 512) return null;
  try {
    const parsed = new URL(trimmed);
    const allowed = new Set(["https:", "tg:", "mailto:", "tel:"]);
    return allowed.has(parsed.protocol) ? trimmed : null;
  } catch {
    return null;
  }
}

function isGuestUsername(username: string): boolean {
  return username.startsWith("free_") && username.length === 17;
}

function isValidEmail(value: string): boolean {
  return value.length >= 5 && value.length <= 160 && /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value);
}

function isValidUsername(value: string): boolean {
  return /^[a-zA-Z0-9._-]{3,32}$/.test(value);
}

function isValidDeviceId(value: string): boolean {
  return typeof value === "string" && value.trim().length >= 8 && value.trim().length <= 128;
}

function stripOuterQuotes(raw: string | undefined): string {
  const trimmed = raw?.trim() ?? "";
  if (
    trimmed.length >= 2 &&
    ((trimmed.startsWith('"') && trimmed.endsWith('"')) || (trimmed.startsWith("'") && trimmed.endsWith("'")))
  ) {
    return trimmed.slice(1, -1).trim();
  }
  return trimmed;
}

function classifyDbError(
  err: unknown,
  defaultCode: string,
  defaultError: string
): { pgCode: string | null; status: number; code: string; error: string } {
  const rawCode =
    err && typeof err === "object" && "code" in err && typeof (err as { code?: unknown }).code === "string"
      ? (err as { code: string }).code
      : null;
  const msg = err instanceof Error ? err.message : "";
  const isConnError =
    rawCode === "ECONNRESET" ||
    rawCode === "ECONNREFUSED" ||
    rawCode === "ETIMEDOUT" ||
    rawCode === "EPIPE" ||
    rawCode === "ENOTFOUND" ||
    rawCode === "57P01" ||
    rawCode === "57P02" ||
    rawCode === "57P03" ||
    rawCode === "08000" ||
    rawCode === "08003" ||
    rawCode === "08006" ||
    msg.includes("NEON_DATABASE_URL is not configured") ||
    msg.includes("Connection terminated");
  if (isConnError) {
    return {
      pgCode: rawCode,
      status: 503,
      code: "DB_UNAVAILABLE",
      error: "Database service temporarily unavailable. Please try again.",
    };
  }
  if (rawCode === "42501" || rawCode === "42P01" || rawCode === "42703") {
    return {
      pgCode: rawCode,
      status: 503,
      code: "DB_SCHEMA_MISSING",
      error: "Reward ticket database schema is missing or lacks privileges.",
    };
  }
  return {
    pgCode: rawCode,
    status: 500,
    code: defaultCode,
    error: defaultError,
  };
}

function generateTicketCode(): string {
  const raw = crypto.randomBytes(8).toString("hex").toUpperCase();
  return `KS-${raw.slice(0, 4)}-${raw.slice(4, 8)}-${raw.slice(8, 12)}-${raw.slice(12, 16)}`;
}

function generateFreeSecretKey(): string {
  const raw = crypto.randomBytes(10).toString("hex").toUpperCase();
  return `KSK-${raw.slice(0, 4)}-${raw.slice(4, 8)}-${raw.slice(8, 12)}-${raw.slice(12, 16)}-${raw.slice(16, 20)}`;
}

function maskTicketCode(code: string): string {
  const tail = code.replace(/[^A-Z0-9]/g, "").slice(-4);
  return `KS-****-****-${tail}`;
}

function mapVideoRow(r: Record<string, unknown>, includeStorageDetails = false) {
  const objectKey = String(r.object_key);
  const inferredMime = inferMediaMimeType(objectKey, r.content_type ? String(r.content_type) : null);
  return {
    id: String(r.id),
    title: String(r.title),
    storageProject: includeStorageDetails ? String(r.storage_project) : "",
    bucketName: includeStorageDetails ? String(r.bucket_name) : "",
    objectKey,
    durationMs: Number(r.duration_ms ?? 0),
    sizeBytes: Number(r.size_bytes ?? 0),
    width: Number(r.width ?? 0),
    height: Number(r.height ?? 0),
    visible: Boolean(r.visible),
    available: Boolean(r.available),
    sha256: r.sha256 ? String(r.sha256) : null,
    contentType: inferredMime,
    mediaKind: classifyMediaKind(objectKey, inferredMime),
  };
}

export function createApp(deps: AppDependencies = {}): Express {
  const env = deps.env ?? process.env;
  const dbQuery: DbQueryFn = deps.dbQuery ?? ((text, params) => defaultQuery(text, params));
  const dbTransaction: <T>(fn: (txQuery: DbQueryFn) => Promise<T>) => Promise<T> =
    deps.dbTransaction ?? (deps.dbQuery ? async (fn) => fn(deps.dbQuery!) : runInTransaction);
  let schemaEnsuredPromise: Promise<void> | null = null;
  async function ensureTicketSchema(): Promise<void> {
    if (deps.ensureSchema) {
      return deps.ensureSchema();
    }
    if (deps.dbQuery) {
      return;
    }
    if (!schemaEnsuredPromise) {
      schemaEnsuredPromise = Promise.all([
        ensureRewardTicketSchema(dbQuery),
        ensureVersionAndAnalyticsSchema(dbQuery),
      ])
        .then(() => undefined)
        .catch((err) => {
          schemaEnsuredPromise = null;
          throw err;
        });
    }
    return schemaEnsuredPromise;
  }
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
      res.setHeader("Access-Control-Allow-Headers", "Authorization,Content-Type,X-Client-App,X-App-Version");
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

  function sanitizeControlsForRole(
    controls: Awaited<ReturnType<typeof getControls>>,
    isAdmin: boolean
  ) {
    if (isAdmin) {
      return controls;
    }
    return {
      appAccessEnabled: controls.appAccessEnabled,
      streamingEnabled: controls.streamingEnabled,
      offlineSaveEnabled: controls.offlineSaveEnabled,
      bannerAdsEnabled: controls.bannerAdsEnabled,
      rewardedAdsEnabled: controls.rewardedAdsEnabled,
      requireRewardForOfflineSave: controls.requireRewardForOfflineSave,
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
      const clientVersion = getClientAppVersion(req);
      if (clientVersion) {
        // Best-effort non-blocking tracking for version distribution stats
        dbQuery("UPDATE ks_sessions SET app_version = $1 WHERE id = $2 AND (app_version IS NULL OR app_version <> $1)", [
          clientVersion,
          row.session_id,
        ]).catch(() => {});
      }
      const skipVersionGate = req.path === "/v1/auth/logout" || req.path === "/v1/version/check";
      if (!skipVersionGate) {
        const versionOk = await enforceVersionGate(req, res, row.role === "ADMIN");
        if (!versionOk) {
          return;
        }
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

  function getClientAppVersion(req: Request): string | null {
    const headerVal = req.headers["x-app-version"];
    if (typeof headerVal === "string" && headerVal.trim()) {
      return normalizeVersion(headerVal);
    }
    const queryVal = req.query?.version;
    if (typeof queryVal === "string" && queryVal.trim()) {
      return normalizeVersion(queryVal);
    }
    return null;
  }

  async function loadVersionPolicyAndBlocked(): Promise<{
    policy: VersionPolicyRecord;
    blocked: BlockedVersionRecord[];
  }> {
    await ensureTicketSchema();
    const [policyRes, blockedRes] = await Promise.all([
      dbQuery<{
        enabled: boolean;
        latest_version: string;
        min_supported_version: string;
        update_message: string;
        download_url: string | null;
        updated_at: Date | string;
        updated_by_user_id: string | null;
        updated_by_username: string | null;
      }>("SELECT * FROM ks_version_policy WHERE id = 1"),
      dbQuery<{
        version: string;
        reason: string | null;
        blocked_at: Date | string;
        blocked_by_user_id: string | null;
        blocked_by_username: string | null;
      }>("SELECT version, reason, blocked_at, blocked_by_user_id, blocked_by_username FROM ks_blocked_versions ORDER BY version ASC"),
    ]);
    const row = policyRes.rows[0];
    const policy: VersionPolicyRecord = {
      enabled: Boolean(row?.enabled ?? false),
      latestVersion: row?.latest_version ? String(row.latest_version) : "1.0.0",
      minSupportedVersion: row?.min_supported_version ? String(row.min_supported_version) : "1.0.0",
      updateMessage: row?.update_message ? String(row.update_message) : DEFAULT_UPDATE_MESSAGE,
      downloadUrl: row?.download_url ? String(row.download_url) : null,
      updatedAtEpochMs: row?.updated_at ? new Date(row.updated_at).getTime() : 0,
      updatedByUserId: row?.updated_by_user_id ? String(row.updated_by_user_id) : null,
      updatedByUsername: row?.updated_by_username ? String(row.updated_by_username) : null,
    };
    const blocked: BlockedVersionRecord[] = blockedRes.rows.map((b) => ({
      version: String(b.version),
      reason: b.reason ? String(b.reason) : null,
      blockedAtEpochMs: b.blocked_at ? new Date(b.blocked_at).getTime() : 0,
      blockedByUserId: b.blocked_by_user_id ? String(b.blocked_by_user_id) : null,
      blockedByUsername: b.blocked_by_username ? String(b.blocked_by_username) : null,
    }));
    return { policy, blocked };
  }

  async function enforceVersionGate(req: Request, res: Response, isAdmin: boolean): Promise<boolean> {
    if (isAdmin) return true;
    const { policy, blocked } = await loadVersionPolicyAndBlocked();
    if (!policy.enabled) return true;
    const headerVal = req.headers["x-app-version"];
    const rawVersion = typeof headerVal === "string" ? headerVal : null;
    const evaluation = evaluateVersionAccess(
      policy,
      blocked.map((b) => b.version),
      rawVersion,
      false
    );
    if (evaluation.allowed) return true;
    res.status(426).json({
      error: evaluation.updateMessage,
      code: "APP_VERSION_BLOCKED",
      status: evaluation.status,
      reason: evaluation.reason,
      clientVersion: evaluation.clientVersion,
      latestVersion: evaluation.latestVersion,
      minSupportedVersion: evaluation.minSupportedVersion,
      updateMessage: evaluation.updateMessage,
      downloadUrl: evaluation.downloadUrl,
    });
    return false;
  }

  // ---------------- HEALTH (minimal readiness only; internal storage & secrets stay admin-only) ----------------
  app.get("/health", (_req, res) => {
    res.json({
      ok: true,
      service: "KangleiSana BGMCloud API",
      databaseConfigured: isDatabaseConfigured(env),
      serverTimeEpochMs: Date.now(),
    });
  });

  // Public client configuration (no admin flags, no reward conversion packages, no secrets)
  app.get("/v1/public/config", (_req, res) => {
    const contactDestination = sanitizeOwnerContactDestination(env.OWNER_CONTACT_URL);
    res.json({
      ownerContactAvailable: contactDestination !== null,
      ownerContactDestination: contactDestination,
      serverTimeEpochMs: Date.now(),
    });
  });

  // Remote Version Control check (admin bypass determined strictly by verified DB session role)
  app.get("/v1/version/check", async (req, res) => {
    try {
      const auth = await tryResolveOptionalAuth(req);
      const isAdmin = auth?.role === "ADMIN";
      const { policy, blocked } = await loadVersionPolicyAndBlocked();
      const rawVersion =
        typeof req.headers["x-app-version"] === "string"
          ? req.headers["x-app-version"]
          : typeof req.query.version === "string"
            ? req.query.version
            : null;
      const evaluation = evaluateVersionAccess(
        policy,
        blocked.map((b) => b.version),
        rawVersion,
        isAdmin
      );
      res.json({
        ...evaluation,
        serverTimeEpochMs: Date.now(),
      });
    } catch (err) {
      const classified = classifyDbError(err, "VERSION_CHECK_FAILED", "Version policy temporarily unavailable.");
      console.error(
        JSON.stringify({
          event: "version_check_failed",
          code: classified.code,
          pgCode: classified.pgCode,
          status: classified.status,
        })
      );
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  async function tryResolveOptionalAuth(req: Request): Promise<AuthedUser | null> {
    const header = req.headers.authorization || "";
    const token = header.startsWith("Bearer ") ? header.slice(7).trim() : "";
    if (!token) return null;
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
      [sha256Hex(token)]
    );
    const row = result.rows[0];
    const expiresAtMs = row ? new Date(row.expires_at).getTime() : 0;
    if (!row || row.revoked || !row.is_active || !Number.isFinite(expiresAtMs) || expiresAtMs <= Date.now()) {
      return null;
    }
    return {
      sessionId: row.session_id,
      userId: row.user_id,
      username: row.username,
      role: row.role,
      isActive: row.is_active,
      expiresAtMs,
    };
  }

  async function issueSessionAtExpiry(
    user: { id: string; username: string; role: string; is_active: boolean },
    expiresAt: Date,
    isTemporaryTicketSession: boolean,
    q: DbQueryFn = dbQuery
  ) {
    const sessionId = crypto.randomUUID();
    const accessToken = crypto.randomBytes(32).toString("base64url");
    const refreshToken = crypto.randomBytes(32).toString("base64url");
    const nowMs = Date.now();
    await q(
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
      serverTimeEpochMs: nowMs,
      isTemporaryTicketSession,
    };
  }

  async function issueTemporarySession(
    user: { id: string; username: string; role: string; is_active: boolean },
    durationMinutes: number,
    q: DbQueryFn = dbQuery
  ) {
    const expiresAt = new Date(Date.now() + durationMinutes * 60 * 1000);
    return issueSessionAtExpiry(user, expiresAt, true, q);
  }

  async function syncGuestFreeAccessProfileOnRedeem(
    sessionUser: { id: string; username: string; role: string; is_active: boolean },
    deviceHash: string,
    addedMinutes: number,
    q: DbQueryFn
  ): Promise<{
    expiresAt: Date;
    issuedSecretKey: string | null;
    secretKeyIssuedNow: boolean;
    hasExistingSecretKey: boolean;
  }> {
    const nowMs = Date.now();
    const isGuest = isGuestUsername(sessionUser.username);
    if (!isGuest) {
      return {
        expiresAt: new Date(nowMs + addedMinutes * 60 * 1000),
        issuedSecretKey: null,
        secretKeyIssuedNow: false,
        hasExistingSecretKey: false,
      };
    }

    const existingProfileRes = await q<{ user_id: string; access_expires_at: Date | string }>(
      "SELECT user_id, access_expires_at FROM ks_free_access_profiles WHERE user_id = $1 FOR UPDATE",
      [sessionUser.id]
    );
    const existingProfile = existingProfileRes.rows[0];
    if (existingProfile) {
      const prevExpiresMs = new Date(existingProfile.access_expires_at).getTime();
      const baseMs = Number.isFinite(prevExpiresMs) ? Math.max(nowMs, prevExpiresMs) : nowMs;
      const extendedExpiresAt = new Date(baseMs + addedMinutes * 60 * 1000);
      await q(
        "UPDATE ks_free_access_profiles SET access_expires_at = $2, updated_at = NOW() WHERE user_id = $1",
        [sessionUser.id, extendedExpiresAt]
      );
      return {
        expiresAt: extendedExpiresAt,
        issuedSecretKey: null,
        secretKeyIssuedNow: false,
        hasExistingSecretKey: true,
      };
    }

    const newExpiresAt = new Date(nowMs + addedMinutes * 60 * 1000);
    const existingCodeRes = await q<{ id: string }>(
      "SELECT id FROM ks_access_codes WHERE user_id = $1 AND is_active = TRUE LIMIT 1",
      [sessionUser.id]
    );
    let issuedSecretKey: string | null = null;
    let secretKeyIssuedNow = false;
    if (!existingCodeRes.rows[0]) {
      issuedSecretKey = generateFreeSecretKey();
      secretKeyIssuedNow = true;
      await q(
        `INSERT INTO ks_access_codes (id, code_hash, user_id, is_active, expires_at)
         VALUES ($1, $2, $3, TRUE, NULL)`,
        [crypto.randomUUID(), sha256Hex(issuedSecretKey), sessionUser.id]
      );
    }

    await q(
      `INSERT INTO ks_free_access_profiles (user_id, device_id_hash, access_expires_at)
       VALUES ($1, $2, $3)
       ON CONFLICT (user_id) DO UPDATE
         SET access_expires_at = GREATEST(ks_free_access_profiles.access_expires_at, EXCLUDED.access_expires_at),
             updated_at = NOW()`,
      [sessionUser.id, deviceHash, newExpiresAt]
    );

    return {
      expiresAt: newExpiresAt,
      issuedSecretKey,
      secretKeyIssuedNow,
      hasExistingSecretKey: true,
    };
  }

  async function getOrCreateGuestUserForDevice(
    deviceHash: string,
    q: DbQueryFn = dbQuery
  ): Promise<{
    id: string;
    username: string;
    role: string;
    is_active: boolean;
  }> {
    const guestUsername = `free_${deviceHash.slice(0, 12)}`;
    const existing = await q<{
      id: string;
      username: string;
      role: string;
      is_active: boolean;
    }>(
      "SELECT id, username, role, is_active FROM ks_users WHERE username = $1 LIMIT 1",
      [guestUsername]
    );
    if (existing.rows[0]) {
      return existing.rows[0];
    }
    const id = crypto.randomUUID();
    // Random unguessable password hash so guest ticket accounts cannot log in with passwords
    const randomHash = hashPassword(crypto.randomBytes(32).toString("hex"));
    const inserted = await q<{
      id: string;
      username: string;
      role: string;
      is_active: boolean;
    }>(
      `INSERT INTO ks_users (id, username, email, password_hash, role, is_active)
       VALUES ($1, $2, NULL, $3, 'USER', TRUE)
       ON CONFLICT (username) DO NOTHING
       RETURNING id, username, role, is_active`,
      [id, guestUsername, randomHash]
    );
    if (inserted.rows[0]) {
      return inserted.rows[0];
    }
    const refetched = await q<{
      id: string;
      username: string;
      role: string;
      is_active: boolean;
    }>(
      "SELECT id, username, role, is_active FROM ks_users WHERE username = $1 LIMIT 1",
      [guestUsername]
    );
    if (!refetched.rows[0]) {
      throw new Error("Unable to resolve guest ticket user");
    }
    return refetched.rows[0];
  }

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

  // Account registration: STRICTLY requires an active, non-expired, redeemed rewarded-ad ticket session.
  // Hashes password with scrypt, activates the account immediately (is_active=TRUE, role='USER'),
  // binds the ticket atomically so one ticket can register at most one account, and preserves
  // the exact remaining temporary access time of the redeemed session without extending it.
  app.post("/v1/auth/register", async (req, res) => {
    try {
      await ensureTicketSchema();
      const auth = await tryResolveOptionalAuth(req);
      if (!auth) {
        res.status(403).json({
          error: "Registration requires completing a rewarded advertisement and redeeming your access ticket first.",
        });
        return;
      }

      const ticketLookup = await dbQuery<{
        id: string;
        user_id: string | null;
        reward_minutes: number;
        status: string;
        package_id: string;
      }>(
        `SELECT id, user_id, reward_minutes, status, package_id
           FROM ks_access_tickets
          WHERE redeemed_session_id = $1 AND status = 'REDEEMED'`,
        [auth.sessionId]
      );
      const sessionTickets = ticketLookup.rows.filter(
        (t) => t.user_id && t.package_id in FREE_ACCESS_PACKAGES
      );
      if (sessionTickets.length === 0) {
        res.status(403).json({
          error: "Registration requires a successfully redeemed rewarded-ad access ticket.",
          code: "TICKET_REQUIRED",
        });
        return;
      }

      // If ANY ticket redeemed into this session already belongs to a non-guest account, block reuse
      let guestOwnerId: string | null = null;
      for (const t of sessionTickets) {
        const ownerRes = await dbQuery<{ id: string; username: string; email: string | null }>(
          "SELECT id, username, email FROM ks_users WHERE id = $1 LIMIT 1",
          [t.user_id]
        );
        const owner = ownerRes.rows[0];
        if (!owner || owner.email || !isGuestUsername(owner.username)) {
          res.status(409).json({
            error: "This redeemed ticket has already been used to create an account.",
            code: "TICKET_ALREADY_USED",
          });
          return;
        }
        guestOwnerId = owner.id;
      }
      const redeemedTicket = sessionTickets[0];
      if (!guestOwnerId) {
        res.status(409).json({
          error: "This redeemed ticket has already been used to create an account.",
          code: "TICKET_ALREADY_USED",
        });
        return;
      }

      const username = typeof req.body?.username === "string" ? req.body.username.trim() : "";
      const email = typeof req.body?.email === "string" ? req.body.email.trim().toLowerCase() : "";
      const password = typeof req.body?.password === "string" ? req.body.password : "";

      if (!isValidUsername(username)) {
        res.status(400).json({ error: "Username must be 3-32 characters (letters, numbers, ., _, -)." });
        return;
      }
      if (!isValidEmail(email)) {
        res.status(400).json({ error: "A valid email address is required." });
        return;
      }
      if (password.length < 8 || password.length > 512) {
        res.status(400).json({ error: "Password must be at least 8 characters." });
        return;
      }

      const duplicate = await dbQuery<{ id: string }>(
        `SELECT id FROM ks_users
          WHERE LOWER(username) = LOWER($1) OR LOWER(email) = LOWER($2)
          LIMIT 1`,
        [username, email]
      );
      if (duplicate.rows[0]) {
        res.status(409).json({ error: "Username or email is already registered." });
        return;
      }

      const userId = crypto.randomUUID();
      const inserted = await dbQuery<{ id: string; username: string; role: string; is_active: boolean }>(
        `INSERT INTO ks_users (id, username, email, password_hash, role, is_active)
         VALUES ($1, $2, $3, $4, 'USER', TRUE)
         RETURNING id, username, role, is_active`,
        [userId, username, email, hashPassword(password)]
      );
      const user = inserted.rows[0];

      // Atomically claim ALL redeemed tickets on this session for the newly created account (1 session -> max 1 account)
      const claimed = await dbQuery<{ id: string }>(
        `UPDATE ks_access_tickets
            SET user_id = $1
          WHERE redeemed_session_id = $2 AND user_id = $3 AND status = 'REDEEMED'
          RETURNING id`,
        [user.id, auth.sessionId, guestOwnerId]
      );
      if (claimed.rows.length !== sessionTickets.length) {
        await dbQuery("DELETE FROM ks_users WHERE id = $1", [user.id]);
        res.status(409).json({
          error: "This redeemed ticket has already been used to create an account.",
          code: "TICKET_ALREADY_USED",
        });
        return;
      }

      const nowMs = Date.now();
      const remainingAccessMs = Math.max(0, auth.expiresAtMs - nowMs);
      res.status(201).json({
        registered: true,
        pendingApproval: false,
        isActive: Boolean(user.is_active),
        userId: user.id,
        username: user.username,
        sessionExpiresAtEpochMs: auth.expiresAtMs,
        remainingAccessMs,
        serverTimeEpochMs: nowMs,
        isTemporaryTicketSession: true,
        redeemedTicketId: redeemedTicket.id,
        message: "Account created and activated. You can log in immediately. Your remaining temporary access time continues until the ticket expires.",
      });
    } catch (err) {
      const pgCode = err && typeof err === "object" && "code" in err ? (err as { code?: string }).code : undefined;
      if (pgCode === "23505") {
        res.status(409).json({ error: "Username or email is already registered." });
        return;
      }
      console.error("Registration error", err instanceof Error ? err.message : "unknown");
      res.status(500).json({ error: "Registration failed" });
    }
  });

  app.post("/v1/auth/secret-code", async (req, res) => {
    try {
      await ensureTicketSchema();
      const code = typeof req.body?.code === "string" ? req.body.code.trim().toUpperCase() : "";
      const rawCode = typeof req.body?.code === "string" ? req.body.code.trim() : "";
      if (!rawCode || rawCode.length > 256) {
        res.status(400).json({ error: "Access code required" });
        return;
      }
      const normalizedHash = sha256Hex(code);
      const rawHash = sha256Hex(rawCode);
      const result = await dbQuery<{
        id: string;
        username: string;
        role: string;
        is_active: boolean;
        free_profile_user_id: string | null;
        free_access_expires_at: Date | string | null;
      }>(
        `SELECT u.id, u.username, u.role, u.is_active,
                p.user_id AS free_profile_user_id,
                p.access_expires_at AS free_access_expires_at
           FROM ks_access_codes c
           JOIN ks_users u ON u.id = c.user_id
           LEFT JOIN ks_free_access_profiles p ON p.user_id = u.id
          WHERE c.code_hash = ANY($1::text[])
            AND c.is_active = TRUE
            AND (c.expires_at IS NULL OR c.expires_at > NOW())
            AND u.is_active = TRUE
          LIMIT 1`,
        [normalizedHash === rawHash ? [rawHash] : [rawHash, normalizedHash]]
      );
      const user = result.rows[0];
      if (!user) {
        res.status(401).json({ error: "Invalid or expired secret key", code: "INVALID_SECRET_KEY" });
        return;
      }
      const controls = await getControls();
      if (!controls.appAccessEnabled && user.role !== "ADMIN") {
        res.status(423).json({ error: "Application access disabled by administrator" });
        return;
      }
      if (user.free_profile_user_id || isGuestUsername(user.username)) {
        const expiresAtMs = user.free_access_expires_at
          ? new Date(user.free_access_expires_at).getTime()
          : 0;
        if (!Number.isFinite(expiresAtMs) || expiresAtMs <= Date.now()) {
          res.status(403).json({
            error: "Your FREE temporary access has expired. Watch ads and redeem new tickets to continue.",
            code: "FREE_ACCESS_EXPIRED",
          });
          return;
        }
        const sessionPayload = await issueSessionAtExpiry(user, new Date(expiresAtMs), true);
        res.json(sessionPayload);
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
      await ensureTicketSchema();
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
        expires_at: Date | string;
        free_profile_user_id: string | null;
      }>(
        `SELECT s.id AS session_id, u.id AS user_id, u.username, u.role, u.is_active,
                s.expires_at, p.user_id AS free_profile_user_id
           FROM ks_sessions s
           JOIN ks_users u ON u.id = s.user_id
           LEFT JOIN ks_free_access_profiles p ON p.user_id = u.id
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
      if (row.free_profile_user_id || isGuestUsername(row.username)) {
        res.json(
          await issueSessionAtExpiry(
            {
              id: row.user_id,
              username: row.username,
              role: row.role,
              is_active: row.is_active,
            },
            new Date(row.expires_at),
            true
          )
        );
        return;
      }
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
    await ensureTicketSchema();
    const isAdmin = req.auth!.role === "ADMIN";
    const controls = await getControls();
    const ticketRes = await dbQuery<{ id: string; user_id: string | null }>(
      "SELECT id, user_id FROM ks_access_tickets WHERE redeemed_session_id = $1 AND status = 'REDEEMED'",
      [req.auth!.sessionId]
    );
    const freeProfileRes = await dbQuery<{ user_id: string }>(
      "SELECT user_id FROM ks_free_access_profiles WHERE user_id = $1 LIMIT 1",
      [req.auth!.userId]
    );
    const sessionTickets = ticketRes.rows;
    let registrationUnlocked = false;
    if (sessionTickets.length > 0) {
      let allGuest = true;
      for (const t of sessionTickets) {
        if (!t.user_id) {
          allGuest = false;
          break;
        }
        const ownerRes = await dbQuery<{ id: string; username: string; email: string | null }>(
          "SELECT id, username, email FROM ks_users WHERE id = $1 LIMIT 1",
          [t.user_id]
        );
        const owner = ownerRes.rows[0];
        if (!owner || owner.email || !isGuestUsername(owner.username)) {
          allGuest = false;
          break;
        }
      }
      registrationUnlocked = allGuest;
    }
    res.json({
      sessionId: req.auth!.sessionId,
      userId: req.auth!.userId,
      username: req.auth!.username,
      role: req.auth!.role,
      isActive: req.auth!.isActive,
      revoked: false,
      expiresAtEpochMs: req.auth!.expiresAtMs,
      serverTimeEpochMs: Date.now(),
      isTemporaryTicketSession:
        sessionTickets.length > 0 ||
        Boolean(freeProfileRes.rows[0]) ||
        isGuestUsername(req.auth!.username),
      registrationUnlocked,
      controls: sanitizeControlsForRole(controls, isAdmin),
    });
  });

  app.get("/v1/config/controls", requireAuth, async (req: AuthedRequest, res) => {
    const controls = await getControls();
    res.json(sanitizeControlsForRole(controls, req.auth!.role === "ADMIN"));
  });

  // ---------------- CATALOGUE & METADATA ----------------
  app.get("/v1/catalog/videos", requireAuth, async (req: AuthedRequest, res) => {
    const search = typeof req.query.query === "string" ? req.query.query.trim().slice(0, 120) : "";
    const bucket = typeof req.query.bucket === "string" ? req.query.bucket.trim() : "";
    if (bucket && !isValidStorageProjectId(bucket)) {
      res.status(400).json({ error: "Invalid storage project filter" });
      return;
    }
    const isAdmin = req.auth!.role === "ADMIN";
    if (bucket && !isAdmin) {
      res.status(403).json({ error: "Administrator role required" });
      return;
    }
    const page = parsePositiveInt(typeof req.query.page === "string" ? req.query.page : undefined, 1, 1, 10000);
    const pageSize = parsePositiveInt(
      typeof req.query.pageSize === "string" ? req.query.pageSize : undefined,
      50,
      1,
      250
    );
    const offset = (page - 1) * pageSize;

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

    const counts = isAdmin
      ? await dbQuery<{ verified: string; unavailable: string }>(
          `SELECT
             COUNT(*) FILTER (WHERE available = TRUE)::text AS verified,
             COUNT(*) FILTER (WHERE available = FALSE)::text AS unavailable
           FROM ks_videos`
        )
      : null;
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
      totalVerified: isAdmin ? Number(counts?.rows[0]?.verified ?? 0) : 0,
      totalUnavailable: isAdmin ? Number(counts?.rows[0]?.unavailable ?? 0) : 0,
      page,
      pageSize,
      items: rows.rows.map((r) => mapVideoRow(r, isAdmin)),
    });
  });

  app.get("/v1/videos/:videoId", requireAuth, async (req: AuthedRequest, res) => {
    const videoId = req.params.videoId;
    if (!isValidVideoId(videoId)) {
      res.status(400).json({ error: "Invalid videoId" });
      return;
    }
    const isAdmin = req.auth!.role === "ADMIN";
    const result = await dbQuery(
      `SELECT id, title, storage_project, bucket_name, object_key, duration_ms, size_bytes,
              width, height, visible, available, sha256
         FROM ks_videos
        WHERE id = $1
        LIMIT 1`,
      [videoId]
    );
    const row = result.rows[0];
    if (!row || (!row.visible && !isAdmin)) {
      res.status(404).json({ error: "Video not found" });
      return;
    }
    res.json(mapVideoRow(row, isAdmin));
  });

  // ---------------- STREAMING (presigned GET, never downloads automatically) ----------------
  app.post("/v1/videos/:videoId/stream-url", requireAuth, async (req: AuthedRequest, res) => {
    const videoId = req.params.videoId;
    if (!isValidVideoId(videoId)) {
      res.status(400).json({ error: "Invalid videoId", code: "INVALID_VIDEO_ID" });
      return;
    }
    const controls = await getControls();
    if (!controls.streamingEnabled) {
      res.status(423).json({
        error: "Video streaming disabled by administrator",
        code: "STREAMING_DISABLED",
      });
      return;
    }
    const videoRes = await dbQuery(
      "SELECT id, storage_project, bucket_name, object_key, visible, available FROM ks_videos WHERE id = $1 LIMIT 1",
      [videoId]
    );
    const video = videoRes.rows[0];
    if (!video || !video.available || (!video.visible && req.auth!.role !== "ADMIN")) {
      res.status(404).json({ error: "Video unavailable", code: "VIDEO_UNAVAILABLE" });
      return;
    }
    const projectRaw = String(video.storage_project);
    if (!isValidStorageProjectId(projectRaw)) {
      res.status(500).json({ error: "Invalid storage project routing", code: "INVALID_STORAGE_PROJECT" });
      return;
    }
    const project = projectRaw as StorageProjectId;
    const dbBucket = String(video.bucket_name ?? "");
    const objectKey = String(video.object_key ?? "");

    try {
      const publicUrl =
        typeof storage.getPublicReadObjectUrl === "function"
          ? storage.getPublicReadObjectUrl(project, dbBucket, objectKey)
          : null;
      if (publicUrl) {
        const contentType = inferMediaMimeType(objectKey, null);
        const mediaKind = classifyMediaKind(objectKey, contentType);
        const nowMs = Date.now();
        const publicExpiryMs = nowMs + 365 * 24 * 3600 * 1000;
        console.info(
          JSON.stringify({
            event: "stream_url_issued",
            stage: "public_read",
            project,
            videoId,
            httpStatus: 200,
            storageErrorCode: null,
            clockSkewAdjusted: false,
            bucketFallbackUsed: false,
            isPublicUrl: true,
          })
        );
        const isAdmin = req.auth!.role === "ADMIN";
        res.json({
          videoId: String(video.id),
          signedUrl: publicUrl,
          publicUrl,
          isPublicUrl: true,
          storageProject: isAdmin ? project : "",
          expiresAtEpochMs: publicExpiryMs,
          serverTimeEpochMs: nowMs,
          contentType,
          mediaKind,
          sizeBytes: null,
        });
        return;
      }

      let resolvedBucket = dbBucket;
      let headContentType: string | null = null;
      let headSizeBytes: number | null = null;
      let probeStage: string = "head_object";
      let clockSkewAdjusted = false;
      let bucketFallbackUsed = false;

      if (typeof storage.probeArchiveObject === "function") {
        const probe = await storage.probeArchiveObject(project, dbBucket, objectKey);
        resolvedBucket = probe.bucket || dbBucket;
        headContentType = probe.contentType;
        headSizeBytes = probe.sizeBytes > 0 ? probe.sizeBytes : null;
        probeStage = probe.probeStage ?? "head_object";
        clockSkewAdjusted = Boolean(probe.clockSkewMs);
        bucketFallbackUsed = Boolean(probe.bucketFallbackUsed);
      } else {
        try {
          const head = await storage.headArchiveObject(project, dbBucket, objectKey);
          resolvedBucket = head.bucket || dbBucket;
          headContentType = head.contentType;
          headSizeBytes = head.sizeBytes > 0 ? head.sizeBytes : null;
        } catch (headErr) {
          if (headErr instanceof StorageAccessError) {
            throw headErr;
          }
          probeStage = "head_skipped";
          console.warn(
            JSON.stringify({
              event: "stream_url_probe_fallback",
              stage: "head_object",
              project,
              videoId,
              httpStatus: null,
              storageErrorCode: "HeadProbeUnavailable",
            })
          );
        }
      }

      const signedUrl = await storage.createReadOnlySignedGetUrl(
        project,
        resolvedBucket,
        objectKey,
        streamTtlSec
      );
      const contentType = inferMediaMimeType(objectKey, headContentType);
      const mediaKind = classifyMediaKind(objectKey, contentType);
      const nowMs = Date.now();

      console.info(
        JSON.stringify({
          event: "stream_url_issued",
          stage: probeStage,
          project,
          videoId,
          httpStatus: 200,
          storageErrorCode: null,
          clockSkewAdjusted,
          bucketFallbackUsed,
        })
      );

      const isAdmin = req.auth!.role === "ADMIN";
      res.json({
        videoId: String(video.id),
        signedUrl,
        storageProject: isAdmin ? project : "",
        expiresAtEpochMs: nowMs + streamTtlSec * 1000,
        serverTimeEpochMs: nowMs,
        contentType,
        mediaKind,
        sizeBytes: headSizeBytes,
      });
    } catch (err) {
      const isAdmin = req.auth!.role === "ADMIN";
      if (err instanceof StorageAccessError) {
        console.error(
          JSON.stringify({
            event: "stream_url_failed",
            stage: err.diagnostic.stage,
            project: err.diagnostic.project,
            videoId,
            httpStatus: err.diagnostic.httpStatus,
            storageErrorCode: err.diagnostic.storageErrorCode,
            errorCode: err.errorCode,
            bucketMismatch: err.diagnostic.bucketMismatch,
          })
        );
        if (isAdmin) {
          res.status(err.clientStatus).json({
            error: err.message,
            code: err.errorCode,
            storageProject: project,
            httpStatus: err.diagnostic.httpStatus,
            storageErrorCode: err.diagnostic.storageErrorCode,
          });
        } else {
          res.status(err.clientStatus).json({
            error:
              err.errorCode === "ARCHIVE_OBJECT_NOT_FOUND"
                ? "Requested video is currently unavailable."
                : "Video playback is temporarily unavailable. Please try again.",
            code:
              err.errorCode === "ARCHIVE_OBJECT_NOT_FOUND"
                ? "ARCHIVE_OBJECT_NOT_FOUND"
                : "STREAM_UNAVAILABLE",
          });
        }
        return;
      }
      const msg = err instanceof Error ? err.message : "Unable to generate stream URL";
      const isKeyError = msg.includes("Invalid archive object key");
      console.error(
        JSON.stringify({
          event: "stream_url_failed",
          stage: "presign",
          project,
          videoId,
          httpStatus: isKeyError ? 422 : 502,
          storageErrorCode: isKeyError ? "InvalidObjectKey" : "PresignError",
        })
      );
      res.status(isKeyError ? 422 : 502).json({
        error: isKeyError ? "Invalid archive object key" : "Unable to prepare video stream URL",
        code: isKeyError ? "INVALID_OBJECT_KEY" : "STREAM_URL_FAILED",
        ...(isAdmin ? { storageProject: project } : {}),
      });
    }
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
    const isAdmin = req.auth!.role === "ADMIN";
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
        storageProject: isAdmin ? String(r.storage_project) : "",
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
    const projectRaw = String(video.storage_project);
    if (!isValidStorageProjectId(projectRaw)) {
      res.status(500).json({ error: "Invalid storage project routing", code: "INVALID_STORAGE_PROJECT" });
      return;
    }
    const project = projectRaw as StorageProjectId;
    const dbBucket = String(video.bucket_name ?? "");
    const objectKey = String(video.object_key ?? "");

    try {
      const publicUrl =
        typeof storage.getPublicReadObjectUrl === "function"
          ? storage.getPublicReadObjectUrl(project, dbBucket, objectKey)
          : null;
      if (publicUrl) {
        const expiresAt = new Date(Date.now() + controls.offlineSaveExpiryHours * 3600 * 1000);
        await dbQuery(
          `INSERT INTO ks_offline_authorizations (id, user_id, video_id, expires_at)
           VALUES ($1, $2, $3, $4)`,
          [crypto.randomUUID(), req.auth!.userId, video.id, expiresAt]
        );
        const isAdmin = req.auth!.role === "ADMIN";
        res.json({
          videoId: String(video.id),
          signedDownloadUrl: publicUrl,
          publicUrl,
          isPublicUrl: true,
          expiresAtEpochMs: expiresAt.getTime(),
          storageProject: isAdmin ? project : "",
        });
        return;
      }

      let resolvedBucket = dbBucket;
      if (typeof storage.probeArchiveObject === "function") {
        const probe = await storage.probeArchiveObject(project, dbBucket, objectKey);
        resolvedBucket = probe.bucket || dbBucket;
      }
      const signedDownloadUrl = await storage.createReadOnlySignedGetUrl(
        project,
        resolvedBucket,
        objectKey,
        downloadTtlSec
      );
      const expiresAt = new Date(Date.now() + controls.offlineSaveExpiryHours * 3600 * 1000);
      await dbQuery(
        `INSERT INTO ks_offline_authorizations (id, user_id, video_id, expires_at)
         VALUES ($1, $2, $3, $4)`,
        [crypto.randomUUID(), req.auth!.userId, video.id, expiresAt]
      );
      const isAdmin = req.auth!.role === "ADMIN";
      res.json({
        videoId: String(video.id),
        signedDownloadUrl,
        expiresAtEpochMs: expiresAt.getTime(),
        storageProject: isAdmin ? project : "",
      });
    } catch (err) {
      const isAdmin = req.auth!.role === "ADMIN";
      if (err instanceof StorageAccessError) {
        console.error(
          JSON.stringify({
            event: "offline_authorize_failed",
            stage: err.diagnostic.stage,
            project: err.diagnostic.project,
            videoId,
            httpStatus: err.diagnostic.httpStatus,
            storageErrorCode: err.diagnostic.storageErrorCode,
            errorCode: err.errorCode,
          })
        );
        if (isAdmin) {
          res.status(err.clientStatus).json({
            error: err.message,
            code: err.errorCode,
            storageProject: project,
            httpStatus: err.diagnostic.httpStatus,
            storageErrorCode: err.diagnostic.storageErrorCode,
          });
        } else {
          res.status(err.clientStatus).json({
            error: "Offline save is temporarily unavailable. Please try again.",
            code: "OFFLINE_UNAVAILABLE",
          });
        }
        return;
      }
      console.error(
        JSON.stringify({
          event: "offline_authorize_failed",
          stage: "presign",
          project,
          videoId,
          httpStatus: 502,
          storageErrorCode: "PresignError",
        })
      );
      res.status(502).json({
        error: "Unable to authorize offline download URL",
        code: "OFFLINE_AUTHORIZE_FAILED",
        ...(isAdmin ? { storageProject: project } : {}),
      });
    }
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

  // ---------------- FREE ACCESS REWARDED AD TICKETS ----------------
  app.post("/v1/free-access/batches", async (req, res) => {
    let stage = "schema";
    try {
      await ensureTicketSchema();
      stage = "controls";
      const controls = await getControls();
      if (!controls.rewardedAdsEnabled) {
        res.status(423).json({ error: "Rewarded ads are currently disabled by administrator." });
        return;
      }
      stage = "payload";
      const rawPkg = typeof req.body?.packageId === "string" ? req.body.packageId.trim().toUpperCase() : "";
      const rawDeviceId = typeof req.body?.deviceId === "string" ? req.body.deviceId.trim() : "";
      if (!(rawPkg in FREE_ACCESS_PACKAGES)) {
        res.status(400).json({ error: "Invalid packageId. Choose PACK_1, PACK_5, or PACK_30." });
        return;
      }
      if (!isValidDeviceId(rawDeviceId)) {
        res.status(400).json({ error: "Valid deviceId required." });
        return;
      }
      const pkg = FREE_ACCESS_PACKAGES[rawPkg as keyof typeof FREE_ACCESS_PACKAGES];
      stage = "auth";
      const auth = await tryResolveOptionalAuth(req);
      const batchId = crypto.randomUUID();
      const deviceHash = sha256Hex(rawDeviceId);

      stage = "insert_batch";
      await dbQuery(
        `INSERT INTO ks_ticket_batches
           (id, user_id, device_id_hash, package_id, required_ads, completed_ads, reward_minutes, status)
         VALUES ($1, $2, $3, $4, $5, 0, $6, 'IN_PROGRESS')`,
        [batchId, auth?.userId ?? null, deviceHash, pkg.id, pkg.requiredAds, pkg.rewardMinutes]
      );

      res.status(201).json({
        batchId,
        packageId: pkg.id,
        requiredAds: pkg.requiredAds,
        completedAds: 0,
        rewardMinutes: pkg.rewardMinutes,
        status: "IN_PROGRESS",
        serverTimeEpochMs: Date.now(),
      });
    } catch (err) {
      const classified = classifyDbError(err, "BATCH_CREATE_FAILED", "Unable to create reward package batch");
      console.error(
        JSON.stringify({
          event: "ticket_batch_create_failed",
          stage,
          code: classified.code,
          pgCode: classified.pgCode,
          status: classified.status,
        })
      );
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  app.post("/v1/free-access/batches/:batchId/complete-ad", async (req, res) => {
    let stage = "payload";
    try {
      const batchId = req.params.batchId;
      if (!isValidUuid(batchId)) {
        res.status(400).json({ error: "Invalid batchId" });
        return;
      }
      const rawDeviceId = typeof req.body?.deviceId === "string" ? req.body.deviceId.trim() : "";
      const adUnitId = typeof req.body?.adUnitId === "string" ? req.body.adUnitId.trim() : "";
      const completionToken = typeof req.body?.completionToken === "string" ? req.body.completionToken.trim() : "";
      const hmacSignature = typeof req.body?.hmacSignature === "string" ? req.body.hmacSignature.trim() : "";

      if (!isValidDeviceId(rawDeviceId) || !adUnitId || !completionToken || completionToken.length > 512) {
        res.status(400).json({ error: "Valid deviceId, adUnitId, and completionToken are required." });
        return;
      }
      const deviceHash = sha256Hex(rawDeviceId);

      // If UNITY_S2S_SECRET is configured, require a valid HMAC-SHA256 signature over batchId:adUnitId:completionToken
      stage = "s2s_check";
      const s2sSecret = stripOuterQuotes(env.UNITY_S2S_SECRET);
      let verifiedVia: "S2S_HMAC" | "CALLBACK_PROOF" = "CALLBACK_PROOF";
      if (s2sSecret) {
        const expected = crypto
          .createHmac("sha256", s2sSecret)
          .update(`${batchId}:${adUnitId}:${completionToken}`, "utf8")
          .digest("hex");
        if (!hmacSignature || !timingSafeEqualStrings(hmacSignature.toLowerCase(), expected.toLowerCase())) {
          res.status(403).json({ error: "Reward verification signature rejected.", code: "INVALID_S2S_SIGNATURE" });
          return;
        }
        verifiedVia = "S2S_HMAC";
      }

      stage = "schema";
      await ensureTicketSchema();
      stage = "auth";
      const auth = await tryResolveOptionalAuth(req);
      const completionHash = sha256Hex(`${batchId}:${completionToken}`);

      const txResult = await dbTransaction(async (txQuery) => {
        stage = "tx_lookup_batch";
        const batchRes = await txQuery<{
          id: string;
          user_id: string | null;
          device_id_hash: string;
          package_id: "PACK_1" | "PACK_5" | "PACK_30";
          required_ads: number;
          completed_ads: number;
          reward_minutes: number;
          status: string;
        }>("SELECT * FROM ks_ticket_batches WHERE id = $1 LIMIT 1", [batchId]);
        const batch = batchRes.rows[0];
        if (!batch || batch.device_id_hash !== deviceHash) {
          return { kind: "not_found" as const };
        }
        if (batch.status !== "IN_PROGRESS") {
          return { kind: "batch_not_in_progress" as const };
        }

        stage = "tx_duplicate_check";
        const existingProof = await txQuery<{ completion_hash: string }>(
          "SELECT completion_hash FROM ks_reward_completions WHERE completion_hash = $1 LIMIT 1",
          [completionHash]
        );
        if (existingProof.rows[0]) {
          return { kind: "duplicate" as const };
        }

        stage = "tx_insert_completion";
        await txQuery(
          `INSERT INTO ks_reward_completions (completion_hash, batch_id, ad_unit_id, verified_via)
           VALUES ($1, $2, $3, $4)`,
          [completionHash, batchId, adUnitId, verifiedVia]
        );

        const newCompleted = Math.min(batch.required_ads, Number(batch.completed_ads) + 1);
        const isNowComplete = newCompleted >= batch.required_ads;
        const newStatus = isNowComplete ? "COMPLETED" : "IN_PROGRESS";

        stage = "tx_update_batch";
        await txQuery(
          `UPDATE ks_ticket_batches
              SET completed_ads = $1, status = $2, updated_at = NOW()
            WHERE id = $3`,
          [newCompleted, newStatus, batchId]
        );

        let issuedTicket: null | {
          id: string;
          ticketCode: string;
          ticketCodeMasked: string;
          packageId: string;
          rewardMinutes: number;
          status: string;
          issuedAtEpochMs: number;
          expiresAtEpochMs: number;
        } = null;

        if (isNowComplete) {
          stage = "tx_insert_ticket";
          const ticketId = crypto.randomUUID();
          const rawCode = generateTicketCode();
          const masked = maskTicketCode(rawCode);
          const nowMs = Date.now();
          const expiresAt = new Date(nowMs + TICKET_UNUSED_TTL_MS);
          const ownerUserId = batch.user_id ?? auth?.userId ?? null;

          await txQuery(
            `INSERT INTO ks_access_tickets
               (id, ticket_code_hash, ticket_code_masked, user_id, device_id_hash, package_id, reward_minutes, status, expires_at)
             VALUES ($1, $2, $3, $4, $5, $6, $7, 'AVAILABLE', $8)`,
            [ticketId, sha256Hex(rawCode), masked, ownerUserId, deviceHash, batch.package_id, batch.reward_minutes, expiresAt]
          );
          issuedTicket = {
            id: ticketId,
            ticketCode: rawCode,
            ticketCodeMasked: masked,
            packageId: batch.package_id,
            rewardMinutes: batch.reward_minutes,
            status: "AVAILABLE",
            issuedAtEpochMs: nowMs,
            expiresAtEpochMs: expiresAt.getTime(),
          };
        }

        return {
          kind: "ok" as const,
          batch: {
            batchId: batch.id,
            packageId: batch.package_id,
            requiredAds: Number(batch.required_ads),
            completedAds: newCompleted,
            rewardMinutes: Number(batch.reward_minutes),
            status: newStatus,
          },
          issuedTicket,
        };
      });

      if (txResult.kind === "not_found") {
        res.status(404).json({ error: "Reward batch not found." });
        return;
      }
      if (txResult.kind === "batch_not_in_progress") {
        res.status(409).json({ error: "Reward batch is already completed or cancelled." });
        return;
      }
      if (txResult.kind === "duplicate") {
        res.status(409).json({ error: "Duplicate rewarded ad completion rejected.", code: "DUPLICATE_REWARD_CALLBACK" });
        return;
      }

      res.json({
        batch: txResult.batch,
        issuedTicket: txResult.issuedTicket,
        verifiedVia,
        serverTimeEpochMs: Date.now(),
      });
    } catch (err) {
      const pgCode = err && typeof err === "object" && "code" in err ? (err as { code?: string }).code : undefined;
      if (pgCode === "23505") {
        res.status(409).json({ error: "Duplicate rewarded ad completion rejected.", code: "DUPLICATE_REWARD_CALLBACK" });
        return;
      }
      const classified = classifyDbError(err, "COMPLETE_AD_FAILED", "Unable to record rewarded ad completion");
      console.error(
        JSON.stringify({
          event: "complete_ad_failed",
          stage,
          code: classified.code,
          pgCode: classified.pgCode,
          status: classified.status,
        })
      );
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  app.post("/v1/free-access/tickets/redeem", async (req, res) => {
    let stage = "payload";
    try {
      const ticketCode = typeof req.body?.ticketCode === "string" ? req.body.ticketCode.trim().toUpperCase() : "";
      const rawDeviceId = typeof req.body?.deviceId === "string" ? req.body.deviceId.trim() : "";
      if (!ticketCode || ticketCode.length > 64) {
        res.status(400).json({ error: "Valid ticketCode is required." });
        return;
      }
      if (!isValidDeviceId(rawDeviceId)) {
        res.status(400).json({ error: "Valid deviceId is required." });
        return;
      }
      const codeHash = sha256Hex(ticketCode);
      const deviceHash = sha256Hex(rawDeviceId);

      stage = "schema";
      await ensureTicketSchema();
      stage = "auth";
      const authHeader = typeof req.headers.authorization === "string" ? req.headers.authorization.trim() : "";
      const auth = await tryResolveOptionalAuth(req);
      if (authHeader && !auth) {
        res.status(401).json({ error: "Session expired or revoked.", code: "INVALID_SESSION" });
        return;
      }
      stage = "controls";
      const controls = await getControls();

      const txResult = await dbTransaction(async (txQuery) => {
        stage = "tx_lookup_ticket";
        const lookup = await txQuery<{
          id: string;
          user_id: string | null;
          device_id_hash: string;
          reward_minutes: number;
          status: string;
          expires_at: Date | string;
        }>(
          "SELECT id, user_id, device_id_hash, reward_minutes, status, expires_at FROM ks_access_tickets WHERE ticket_code_hash = $1 LIMIT 1",
          [codeHash]
        );
        const ticket = lookup.rows[0];
        if (!ticket) {
          return { kind: "not_found" as const };
        }
        if (ticket.status === "REDEEMED") {
          return { kind: "already_redeemed" as const };
        }
        const expiresMs = new Date(ticket.expires_at).getTime();
        if (ticket.status === "EXPIRED" || !Number.isFinite(expiresMs) || expiresMs <= Date.now()) {
          await txQuery("UPDATE ks_access_tickets SET status = 'EXPIRED' WHERE id = $1", [ticket.id]);
          return { kind: "expired" as const };
        }

        stage = "tx_resolve_user";
        let sessionUser: { id: string; username: string; role: string; is_active: boolean };
        if (auth) {
          sessionUser = { id: auth.userId, username: auth.username, role: auth.role, is_active: auth.isActive };
        } else if (ticket.user_id) {
          const uRes = await txQuery<{ id: string; username: string; role: string; is_active: boolean }>(
            "SELECT id, username, role, is_active FROM ks_users WHERE id = $1 LIMIT 1",
            [ticket.user_id]
          );
          sessionUser = uRes.rows[0] ?? (await getOrCreateGuestUserForDevice(deviceHash, txQuery));
        } else {
          sessionUser = await getOrCreateGuestUserForDevice(deviceHash, txQuery);
        }

        if (!controls.appAccessEnabled && sessionUser.role !== "ADMIN") {
          return { kind: "access_disabled" as const };
        }

        stage = "tx_claim_ticket";
        const redeemed = await txQuery<{ id: string; reward_minutes: number }>(
          `UPDATE ks_access_tickets
              SET status = 'REDEEMED', redeemed_at = NOW(), user_id = $2
            WHERE id = $1 AND status = 'AVAILABLE' AND expires_at > NOW()
            RETURNING id, reward_minutes`,
          [ticket.id, sessionUser.id]
        );
        if (!redeemed.rows[0]) {
          return { kind: "conflict" as const };
        }

        stage = "tx_issue_session";
        const rewardMinutes = Number(redeemed.rows[0].reward_minutes);
        const freeProfile = await syncGuestFreeAccessProfileOnRedeem(
          sessionUser,
          deviceHash,
          rewardMinutes,
          txQuery
        );
        const session = await issueSessionAtExpiry(sessionUser, freeProfile.expiresAt, true, txQuery);
        await txQuery(
          "UPDATE ks_access_tickets SET redeemed_session_id = $1 WHERE id = $2",
          [session.sessionId, ticket.id]
        );

        return {
          kind: "ok" as const,
          payload: {
            ...session,
            redeemedTicketId: ticket.id,
            rewardMinutes,
            issuedSecretKey: freeProfile.issuedSecretKey,
            secretKeyIssuedNow: freeProfile.secretKeyIssuedNow,
            hasExistingSecretKey: freeProfile.hasExistingSecretKey,
          },
        };
      });

      if (txResult.kind === "not_found") {
        res.status(404).json({ error: "Ticket not found or invalid." });
        return;
      }
      if (txResult.kind === "already_redeemed") {
        res.status(409).json({ error: "This ticket has already been redeemed." });
        return;
      }
      if (txResult.kind === "expired") {
        res.status(410).json({ error: "This ticket has expired." });
        return;
      }
      if (txResult.kind === "access_disabled") {
        res.status(423).json({ error: "Application access disabled by administrator." });
        return;
      }
      if (txResult.kind === "conflict") {
        res.status(409).json({ error: "Ticket was already redeemed or expired." });
        return;
      }

      res.json(txResult.payload);
    } catch (err) {
      const classified = classifyDbError(err, "REDEEM_FAILED", "Unable to redeem ticket");
      console.error(
        JSON.stringify({
          event: "redeem_ticket_failed",
          stage,
          code: classified.code,
          pgCode: classified.pgCode,
          status: classified.status,
        })
      );
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  // Helper to fetch server-authoritative ticket summary for a user/device
  async function loadTicketSummary(auth: AuthedUser | null, deviceHash: string | null, q: DbQueryFn = dbQuery) {
    const rows = auth
      ? await q<{
          id: string;
          ticket_code_masked: string;
          package_id: string;
          reward_minutes: number;
          status: string;
          issued_at: Date | string;
          redeemed_at: Date | string | null;
          expires_at: Date | string;
        }>(
          deviceHash
            ? `SELECT id, ticket_code_masked, package_id, reward_minutes, status, issued_at, redeemed_at, expires_at
                 FROM ks_access_tickets
                WHERE user_id = $1 OR device_id_hash = $2
                ORDER BY issued_at DESC`
            : `SELECT id, ticket_code_masked, package_id, reward_minutes, status, issued_at, redeemed_at, expires_at
                 FROM ks_access_tickets
                WHERE user_id = $1
                ORDER BY issued_at DESC`,
          deviceHash ? [auth.userId, deviceHash] : [auth.userId]
        )
      : await q<{
          id: string;
          ticket_code_masked: string;
          package_id: string;
          reward_minutes: number;
          status: string;
          issued_at: Date | string;
          redeemed_at: Date | string | null;
          expires_at: Date | string;
        }>(
          `SELECT id, ticket_code_masked, package_id, reward_minutes, status, issued_at, redeemed_at, expires_at
             FROM ks_access_tickets
            WHERE device_id_hash = $1
            ORDER BY issued_at DESC`,
          [deviceHash]
        );

    const nowMs = Date.now();
    const tickets = rows.rows.map((r) => {
      const expMs = new Date(r.expires_at).getTime();
      const effectiveStatus = r.status === "AVAILABLE" && expMs <= nowMs ? "EXPIRED" : r.status;
      return {
        id: String(r.id),
        ticketCodeMasked: String(r.ticket_code_masked),
        packageId: String(r.package_id),
        rewardMinutes: Number(r.reward_minutes),
        status: effectiveStatus,
        issuedAtEpochMs: new Date(r.issued_at).getTime(),
        redeemedAtEpochMs: r.redeemed_at ? new Date(r.redeemed_at).getTime() : null,
        expiresAtEpochMs: expMs,
      };
    });

    const availableTickets = tickets.filter((t) => t.status === "AVAILABLE");
    const available = availableTickets.length;
    const availableMinutes = availableTickets.reduce((sum, t) => sum + Math.max(0, t.rewardMinutes), 0);
    const redeemed = tickets.filter((t) => t.status === "REDEEMED").length;
    const expired = tickets.filter((t) => t.status === "EXPIRED").length;
    return {
      summary: {
        total: tickets.length,
        available,
        availableMinutes,
        redeemed,
        expired,
      },
      tickets,
      serverTimeEpochMs: nowMs,
    };
  }

  // Optional Unity Ads Server-to-Server (S2S) callback receiver (signed with UNITY_S2S_SECRET)
  app.get("/v1/free-access/unity-s2s", async (req, res) => {
    let stage = "config";
    try {
      const s2sSecret = stripOuterQuotes(env.UNITY_S2S_SECRET);
      if (!s2sSecret) {
        res.status(403).json({ error: "S2S verification is not configured.", code: "S2S_NOT_CONFIGURED" });
        return;
      }
      stage = "params";
      const adUnitId = typeof req.query.sid === "string" ? req.query.sid.trim() : "";
      const oid = typeof req.query.oid === "string" ? req.query.oid.trim() : "";
      const hmac = typeof req.query.hmac === "string" ? req.query.hmac.trim() : "";
      if (!adUnitId || !oid || !hmac || oid.length > 512) {
        res.status(400).json({ error: "Invalid Unity S2S callback parameters.", code: "INVALID_S2S_PARAMS" });
        return;
      }
      stage = "hmac";
      const expected = crypto
        .createHmac("sha256", s2sSecret)
        .update(`${adUnitId}:${oid}`, "utf8")
        .digest("hex");
      if (!timingSafeEqualStrings(hmac.toLowerCase(), expected.toLowerCase())) {
        res.status(403).json({ error: "Invalid Unity S2S HMAC signature.", code: "INVALID_S2S_SIGNATURE" });
        return;
      }
      stage = "schema";
      await ensureTicketSchema();
      const s2sProofHash = sha256Hex(`s2s:${adUnitId}:${oid}`);
      const batchId = crypto.randomUUID();
      await dbTransaction(async (txQuery) => {
        stage = "tx_insert_batch";
        await txQuery(
          `INSERT INTO ks_ticket_batches
             (id, user_id, device_id_hash, package_id, required_ads, completed_ads, reward_minutes, status)
           VALUES ($1, NULL, $2, 'PACK_1', 1, 1, $3, 'COMPLETED')`,
          [batchId, sha256Hex("unity_s2s_webhook"), FREE_TICKET_REWARD_MINUTES]
        );
        stage = "tx_insert_completion";
        await txQuery(
          `INSERT INTO ks_reward_completions (completion_hash, batch_id, ad_unit_id, verified_via)
           VALUES ($1, $2, $3, 'S2S_HMAC')
           ON CONFLICT DO NOTHING`,
          [s2sProofHash, batchId, adUnitId]
        );
      });
      res.status(200).json({ ok: true, oid });
    } catch (err) {
      const classified = classifyDbError(err, "S2S_ERROR", "Unable to process S2S callback");
      console.error(
        JSON.stringify({
          event: "unity_s2s_failed",
          stage,
          code: classified.code,
          pgCode: classified.pgCode,
          status: classified.status,
        })
      );
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  // Dynamic FREE access: 1 completed rewarded ad = 1 ticket (5 minutes). Zero fixed packages required.
  app.post("/v1/free-access/tickets/earn", async (req, res) => {
    let stage = "auth";
    try {
      const authHeader = typeof req.headers.authorization === "string" ? req.headers.authorization.trim() : "";
      const auth = await tryResolveOptionalAuth(req);
      if (authHeader && !auth) {
        console.warn(JSON.stringify({ event: "ticket_earn_rejected", stage, code: "INVALID_SESSION", status: 401 }));
        res.status(401).json({
          error: "Session expired or revoked.",
          code: "INVALID_SESSION",
        });
        return;
      }

      stage = "controls";
      const controls = await getControls();
      if (!controls.appAccessEnabled && auth?.role !== "ADMIN") {
        res.status(423).json({
          error: "Application access is currently disabled by administrator.",
          code: "APP_ACCESS_DISABLED",
        });
        return;
      }
      if (!controls.rewardedAdsEnabled) {
        res.status(423).json({
          error: "Rewarded ads are currently disabled by administrator.",
          code: "REWARDED_ADS_DISABLED",
        });
        return;
      }

      stage = "payload";
      const rawDeviceId = typeof req.body?.deviceId === "string" ? req.body.deviceId.trim() : "";
      const adUnitId = typeof req.body?.adUnitId === "string" ? req.body.adUnitId.trim() : "";
      const completionToken = typeof req.body?.completionToken === "string" ? req.body.completionToken.trim() : "";
      const hmacSignature = typeof req.body?.hmacSignature === "string" ? req.body.hmacSignature.trim() : "";
      const completedFlag = req.body?.completed;
      const adState = typeof req.body?.adState === "string" ? req.body.adState.trim().toUpperCase() : "";

      if (completedFlag === false || (adState && adState !== "COMPLETED")) {
        console.warn(JSON.stringify({ event: "ticket_earn_rejected", stage, code: "AD_NOT_COMPLETED", status: 400 }));
        res.status(400).json({
          error: "Only completed rewarded advertisements earn tickets.",
          code: "AD_NOT_COMPLETED",
        });
        return;
      }

      if (
        !isValidDeviceId(rawDeviceId) ||
        !adUnitId ||
        adUnitId.length > 128 ||
        !completionToken ||
        completionToken.length < 4 ||
        completionToken.length > 512 ||
        /\s/.test(completionToken)
      ) {
        console.warn(JSON.stringify({ event: "ticket_earn_rejected", stage, code: "INVALID_REWARD_PAYLOAD", status: 400 }));
        res.status(400).json({
          error: "Valid deviceId, adUnitId, and completionToken are required.",
          code: "INVALID_REWARD_PAYLOAD",
        });
        return;
      }

      stage = "schema";
      await ensureTicketSchema();

      stage = "s2s_check";
      const s2sSecret = stripOuterQuotes(env.UNITY_S2S_SECRET);
      let verifiedVia: "S2S_HMAC" | "CALLBACK_PROOF" = "CALLBACK_PROOF";
      if (s2sSecret) {
        const expected = crypto
          .createHmac("sha256", s2sSecret)
          .update(`${adUnitId}:${completionToken}`, "utf8")
          .digest("hex");
        const hasValidHmac =
          Boolean(hmacSignature) && timingSafeEqualStrings(hmacSignature.toLowerCase(), expected.toLowerCase());
        if (!hasValidHmac) {
          const s2sProofHash = sha256Hex(`s2s:${adUnitId}:${completionToken}`);
          const s2sPreVerified = await dbQuery<{ completion_hash: string }>(
            "SELECT completion_hash FROM ks_reward_completions WHERE completion_hash = $1 AND verified_via = 'S2S_HMAC' LIMIT 1",
            [s2sProofHash]
          );
          if (!s2sPreVerified.rows[0]) {
            console.warn(JSON.stringify({ event: "ticket_earn_rejected", stage, code: "INVALID_S2S_SIGNATURE", status: 403 }));
            res.status(403).json({
              error: "Reward verification signature rejected.",
              code: "INVALID_S2S_SIGNATURE",
            });
            return;
          }
        }
        verifiedVia = "S2S_HMAC";
      }

      const completionHash = sha256Hex(`earn:${adUnitId}:${completionToken}`);
      const deviceHash = sha256Hex(rawDeviceId);
      const batchId = crypto.randomUUID();
      const ticketId = crypto.randomUUID();
      const rawCode = generateTicketCode();
      const masked = maskTicketCode(rawCode);
      const nowMs = Date.now();
      const expiresAt = new Date(nowMs + TICKET_UNUSED_TTL_MS);
      const ownerUserId = auth?.userId ?? null;

      const txResult = await dbTransaction(async (txQuery) => {
        stage = "tx_duplicate_check";
        const existingProof = await txQuery<{ completion_hash: string }>(
          "SELECT completion_hash FROM ks_reward_completions WHERE completion_hash = $1 LIMIT 1",
          [completionHash]
        );
        if (existingProof.rows[0]) {
          return { kind: "duplicate" as const };
        }

        stage = "tx_insert_batch";
        await txQuery(
          `INSERT INTO ks_ticket_batches
             (id, user_id, device_id_hash, package_id, required_ads, completed_ads, reward_minutes, status)
           VALUES ($1, $2, $3, 'PACK_1', 1, 1, $4, 'COMPLETED')`,
          [batchId, ownerUserId, deviceHash, FREE_TICKET_REWARD_MINUTES]
        );

        stage = "tx_insert_completion";
        await txQuery(
          `INSERT INTO ks_reward_completions (completion_hash, batch_id, ad_unit_id, verified_via)
           VALUES ($1, $2, $3, $4)`,
          [completionHash, batchId, adUnitId, verifiedVia]
        );

        stage = "tx_insert_ticket";
        await txQuery(
          `INSERT INTO ks_access_tickets
             (id, ticket_code_hash, ticket_code_masked, user_id, device_id_hash, package_id, reward_minutes, status, expires_at)
           VALUES ($1, $2, $3, $4, $5, 'PACK_1', $6, 'AVAILABLE', $7)`,
          [ticketId, sha256Hex(rawCode), masked, ownerUserId, deviceHash, FREE_TICKET_REWARD_MINUTES, expiresAt]
        );

        stage = "tx_summary";
        const state = await loadTicketSummary(auth, deviceHash, txQuery);
        return { kind: "issued" as const, state };
      });

      if (txResult.kind === "duplicate") {
        console.warn(
          JSON.stringify({ event: "ticket_earn_rejected", stage, code: "DUPLICATE_REWARD_CALLBACK", status: 409 })
        );
        res.status(409).json({
          error: "Duplicate rewarded ad completion rejected.",
          code: "DUPLICATE_REWARD_CALLBACK",
        });
        return;
      }

      const { state } = txResult;
      console.info(
        JSON.stringify({
          event: "ticket_earn_issued",
          ticketId,
          availableTickets: state.summary.available,
          verifiedVia,
          authenticated: Boolean(auth),
        })
      );
      res.status(200).json({
        availableTickets: state.summary.available,
        issuedTicket: {
          id: ticketId,
          ticketCode: rawCode,
          ticketCodeMasked: masked,
          packageId: "PACK_1",
          rewardMinutes: FREE_TICKET_REWARD_MINUTES,
          status: "AVAILABLE",
          issuedAtEpochMs: nowMs,
          expiresAtEpochMs: expiresAt.getTime(),
        },
        summary: state.summary,
        tickets: state.tickets,
        verifiedVia,
        serverTimeEpochMs: state.serverTimeEpochMs,
      });
    } catch (err) {
      const pgCode = err && typeof err === "object" && "code" in err ? (err as { code?: string }).code : undefined;
      if (pgCode === "23505") {
        console.warn(
          JSON.stringify({ event: "ticket_earn_rejected", stage, code: "DUPLICATE_REWARD_CALLBACK", pgCode, status: 409 })
        );
        res.status(409).json({
          error: "Duplicate rewarded ad completion rejected.",
          code: "DUPLICATE_REWARD_CALLBACK",
        });
        return;
      }
      const classified = classifyDbError(err, "TICKET_ISSUE_FAILED", "Unable to issue ticket");
      console.error(
        JSON.stringify({
          event: "ticket_earn_failed",
          stage,
          code: classified.code,
          pgCode: classified.pgCode,
          status: classified.status,
        })
      );
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  // Atomically redeem available saved tickets (1 ticket = 5 minutes; never negative, never double-redeemed)
  app.post("/v1/free-access/tickets/redeem-available", async (req, res) => {
    let stage = "payload";
    try {
      const rawDeviceId = typeof req.body?.deviceId === "string" ? req.body.deviceId.trim() : "";
      if (!isValidDeviceId(rawDeviceId)) {
        res.status(400).json({ error: "Valid deviceId is required.", code: "INVALID_DEVICE_ID" });
        return;
      }
      const requestedCountRaw = req.body?.count;
      const requestedCount =
        requestedCountRaw === undefined || requestedCountRaw === null
          ? null
          : Number(requestedCountRaw);
      if (
        requestedCount !== null &&
        (!Number.isInteger(requestedCount) || requestedCount < 1 || requestedCount > 1000)
      ) {
        res.status(400).json({ error: "Ticket count must be a positive integer.", code: "INVALID_TICKET_COUNT" });
        return;
      }

      stage = "schema";
      await ensureTicketSchema();
      stage = "auth";
      const authHeader = typeof req.headers.authorization === "string" ? req.headers.authorization.trim() : "";
      const auth = await tryResolveOptionalAuth(req);
      if (authHeader && !auth) {
        res.status(401).json({ error: "Session expired or revoked.", code: "INVALID_SESSION" });
        return;
      }
      const deviceHash = sha256Hex(rawDeviceId);

      stage = "controls";
      const controls = await getControls();
      if (!controls.appAccessEnabled && auth?.role !== "ADMIN") {
        res.status(423).json({
          error: "Application access disabled by administrator.",
          code: "APP_ACCESS_DISABLED",
        });
        return;
      }

      const limit = requestedCount ?? 1000;
      const txResult = await dbTransaction(async (txQuery) => {
        stage = "tx_resolve_user";
        const sessionUser = auth
          ? { id: auth.userId, username: auth.username, role: auth.role, is_active: auth.isActive }
          : await getOrCreateGuestUserForDevice(deviceHash, txQuery);

        stage = "tx_claim_tickets";
        const claimedRes = auth
          ? await txQuery<{ id: string; reward_minutes: number }>(
              `WITH picked AS (
                 SELECT id
                   FROM ks_access_tickets
                  WHERE (user_id = $1 OR device_id_hash = $2)
                    AND status = 'AVAILABLE'
                    AND expires_at > NOW()
                  ORDER BY expires_at ASC, issued_at ASC
                  LIMIT $3
                  FOR UPDATE SKIP LOCKED
               )
               UPDATE ks_access_tickets t
                  SET status = 'REDEEMED', redeemed_at = NOW(), user_id = $1
                 FROM picked
                WHERE t.id = picked.id AND t.status = 'AVAILABLE' AND t.expires_at > NOW()
                RETURNING t.id, t.reward_minutes`,
              [sessionUser.id, deviceHash, limit]
            )
          : await txQuery<{ id: string; reward_minutes: number }>(
              `WITH picked AS (
                 SELECT id
                   FROM ks_access_tickets
                  WHERE device_id_hash = $2
                    AND status = 'AVAILABLE'
                    AND expires_at > NOW()
                  ORDER BY expires_at ASC, issued_at ASC
                  LIMIT $3
                  FOR UPDATE SKIP LOCKED
               )
               UPDATE ks_access_tickets t
                  SET status = 'REDEEMED', redeemed_at = NOW(), user_id = $1
                 FROM picked
                WHERE t.id = picked.id AND t.status = 'AVAILABLE' AND t.expires_at > NOW()
                RETURNING t.id, t.reward_minutes`,
              [sessionUser.id, deviceHash, limit]
            );

        if (claimedRes.rows.length === 0) {
          return { kind: "none" as const };
        }

        const redeemedIds = claimedRes.rows.map((r) => String(r.id));
        const totalMinutes = claimedRes.rows.reduce((sum, r) => sum + Math.max(0, Number(r.reward_minutes)), 0);
        if (totalMinutes <= 0) {
          throw new Error("NO_VALID_MINUTES");
        }

        stage = "tx_issue_session";
        const freeProfile = await syncGuestFreeAccessProfileOnRedeem(
          sessionUser,
          deviceHash,
          totalMinutes,
          txQuery
        );
        const session = await issueSessionAtExpiry(sessionUser, freeProfile.expiresAt, true, txQuery);
        await txQuery(
          "UPDATE ks_access_tickets SET redeemed_session_id = $1 WHERE id = ANY($2::uuid[])",
          [session.sessionId, redeemedIds]
        );

        stage = "tx_summary";
        const state = await loadTicketSummary(auth, deviceHash, txQuery);
        return {
          kind: "ok" as const,
          payload: {
            ...session,
            redeemedTicketId: redeemedIds[0],
            redeemedTicketIds: redeemedIds,
            redeemedCount: redeemedIds.length,
            rewardMinutes: totalMinutes,
            issuedSecretKey: freeProfile.issuedSecretKey,
            secretKeyIssuedNow: freeProfile.secretKeyIssuedNow,
            hasExistingSecretKey: freeProfile.hasExistingSecretKey,
            summary: state.summary,
          },
        };
      });

      if (txResult.kind === "none") {
        res.status(409).json({
          error: "No available tickets to redeem. Watch Ads to Earn Tickets first.",
          code: "NO_AVAILABLE_TICKETS",
        });
        return;
      }

      res.json(txResult.payload);
    } catch (err) {
      if (err instanceof Error && err.message === "NO_VALID_MINUTES") {
        res.status(409).json({ error: "No valid access minutes available.", code: "NO_AVAILABLE_TICKETS" });
        return;
      }
      const classified = classifyDbError(err, "REDEEM_FAILED", "Unable to redeem tickets");
      console.error(
        JSON.stringify({
          event: "redeem_available_failed",
          stage,
          code: classified.code,
          pgCode: classified.pgCode,
          status: classified.status,
        })
      );
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  app.get("/v1/tickets/me", async (req, res) => {
    let stage = "schema";
    try {
      await ensureTicketSchema();
      stage = "auth";
      const auth = await tryResolveOptionalAuth(req);
      const rawDeviceId = typeof req.headers["x-device-id"] === "string"
        ? req.headers["x-device-id"].trim()
        : typeof req.query.deviceId === "string"
          ? req.query.deviceId.trim()
          : "";

      if (!auth && !isValidDeviceId(rawDeviceId)) {
        res.status(401).json({ error: "Authentication or valid X-Device-Id required.", code: "DEVICE_ID_REQUIRED" });
        return;
      }

      stage = "summary";
      const deviceHash = isValidDeviceId(rawDeviceId) ? sha256Hex(rawDeviceId) : null;
      const state = await loadTicketSummary(auth, deviceHash);
      res.json(state);
    } catch (err) {
      const classified = classifyDbError(err, "TICKET_LOOKUP_FAILED", "Unable to load tickets");
      console.error(
        JSON.stringify({
          event: "ticket_lookup_failed",
          stage,
          code: classified.code,
          pgCode: classified.pgCode,
          status: classified.status,
        })
      );
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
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
      storage: storage.getStorageStatus(),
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
      if (err instanceof StorageAccessError) {
        console.error(
          JSON.stringify({
            event: "admin_storage_list_failed",
            stage: err.diagnostic.stage,
            project: err.diagnostic.project,
            httpStatus: err.diagnostic.httpStatus,
            storageErrorCode: err.diagnostic.storageErrorCode,
          })
        );
        res.status(err.clientStatus).json({
          error: err.message,
          code: err.errorCode,
          storageProject: project,
        });
        return;
      }
      console.error(
        JSON.stringify({
          event: "admin_storage_list_failed",
          stage: "list_objects",
          project,
          httpStatus: 502,
          storageErrorCode: err instanceof Error ? err.name : "Unknown",
        })
      );
      res.status(502).json({ error: "Unable to list objects for storage project", code: "STORAGE_LIST_FAILED" });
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
    res.json(mapVideoRow(r, true));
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

  // ---------------- STREAMING ANALYTICS (Non-PII) ----------------
  const ALLOWED_ANALYTICS_EVENTS = new Set(["STARTUP", "BUFFERING", "ERROR", "URL_REFRESH", "RECOVERY"]);

  app.post("/v1/analytics/streaming", requireAuth, async (req: AuthedRequest, res) => {
    try {
      await ensureTicketSchema();
      const rawEvents = Array.isArray(req.body?.events) ? req.body.events : [req.body];
      if (rawEvents.length === 0 || rawEvents.length > 25) {
        res.status(400).json({ error: "Provide between 1 and 25 analytics events." });
        return;
      }
      const clientVersion = getClientAppVersion(req);
      let accepted = 0;
      for (const raw of rawEvents) {
        if (!raw || typeof raw !== "object") continue;
        const ev = raw as Record<string, unknown>;
        const eventType = typeof ev.eventType === "string" ? ev.eventType.trim().toUpperCase() : "";
        if (!ALLOWED_ANALYTICS_EVENTS.has(eventType)) continue;
        const videoId =
          typeof ev.videoId === "string" && isValidVideoId(ev.videoId.trim()) ? ev.videoId.trim() : null;
        const clampInt = (v: unknown, max: number): number | null => {
          if (v === undefined || v === null) return null;
          const n = Number(v);
          if (!Number.isFinite(n) || n < 0) return null;
          return Math.min(max, Math.round(n));
        };
        const startupMs = clampInt(ev.startupMs, 300_000);
        const ttffMs = clampInt(ev.ttffMs, 300_000);
        const bufferDurationMs = clampInt(ev.bufferDurationMs, 600_000);
        const bufferCount = clampInt(ev.bufferCount, 10_000);
        const httpStatus = clampInt(ev.httpStatus, 599);
        const refreshAttempts = clampInt(ev.refreshAttempts, 100);
        const errorCategory =
          typeof ev.errorCategory === "string" && ev.errorCategory.trim()
            ? ev.errorCategory.trim().slice(0, 64)
            : null;
        const recoverySuccess =
          typeof ev.recoverySuccess === "boolean" ? ev.recoverySuccess : null;
        const lowDataMode = Boolean(ev.lowDataMode);
        const evVersion =
          (typeof ev.appVersion === "string" ? normalizeVersion(ev.appVersion) : null) ?? clientVersion;

        await dbQuery(
          `INSERT INTO ks_streaming_analytics (
             id, event_type, video_id, startup_ms, ttff_ms, buffer_duration_ms,
             buffer_count, http_status, error_category, refresh_attempts,
             recovery_success, low_data_mode, app_version
           ) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13)`,
          [
            crypto.randomUUID(),
            eventType,
            videoId,
            startupMs,
            ttffMs,
            bufferDurationMs,
            bufferCount,
            httpStatus,
            errorCategory,
            refreshAttempts,
            recoverySuccess,
            lowDataMode,
            evVersion,
          ]
        );
        accepted += 1;
      }
      if (accepted === 0) {
        res.status(400).json({ error: "No valid streaming analytics events provided." });
        return;
      }
      res.status(202).json({ ok: true, accepted });
    } catch (err) {
      const classified = classifyDbError(err, "ANALYTICS_WRITE_FAILED", "Unable to store streaming analytics.");
      console.error(
        JSON.stringify({
          event: "streaming_analytics_write_failed",
          code: classified.code,
          pgCode: classified.pgCode,
          status: classified.status,
        })
      );
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  app.get("/v1/admin/analytics/streaming", requireAuth, requireAdmin, async (_req, res) => {
    try {
      await ensureTicketSchema();
      const [summaryRes, errorsRes] = await Promise.all([
        dbQuery<{
          total_events: string;
          startup_count: string;
          avg_startup_ms: string | null;
          avg_ttff_ms: string | null;
          total_buffer_events: string;
          total_buffer_duration_ms: string;
          error_count: string;
          url_refresh_count: string;
          recovery_attempts: string;
          recovery_successes: string;
        }>(
          `SELECT
             COUNT(*)::text AS total_events,
             COUNT(*) FILTER (WHERE event_type = 'STARTUP')::text AS startup_count,
             ROUND(AVG(startup_ms) FILTER (WHERE startup_ms IS NOT NULL))::text AS avg_startup_ms,
             ROUND(AVG(ttff_ms) FILTER (WHERE ttff_ms IS NOT NULL))::text AS avg_ttff_ms,
             COUNT(*) FILTER (WHERE event_type = 'BUFFERING')::text AS total_buffer_events,
             COALESCE(SUM(buffer_duration_ms), 0)::text AS total_buffer_duration_ms,
             COUNT(*) FILTER (WHERE event_type = 'ERROR')::text AS error_count,
             COUNT(*) FILTER (WHERE event_type = 'URL_REFRESH')::text AS url_refresh_count,
             COUNT(*) FILTER (WHERE event_type = 'RECOVERY')::text AS recovery_attempts,
             COUNT(*) FILTER (WHERE event_type = 'RECOVERY' AND recovery_success = TRUE)::text AS recovery_successes
           FROM ks_streaming_analytics`
        ),
        dbQuery<{ error_category: string | null; http_status: number | null; cnt: string }>(
          `SELECT error_category, http_status, COUNT(*)::text AS cnt
             FROM ks_streaming_analytics
            WHERE event_type = 'ERROR'
            GROUP BY error_category, http_status
            ORDER BY COUNT(*) DESC
            LIMIT 10`
        ),
      ]);
      const s = summaryRes.rows[0];
      res.json({
        totalEvents: Number(s?.total_events ?? 0),
        startupCount: Number(s?.startup_count ?? 0),
        avgStartupMs: s?.avg_startup_ms !== null && s?.avg_startup_ms !== undefined ? Number(s.avg_startup_ms) : null,
        avgTtffMs: s?.avg_ttff_ms !== null && s?.avg_ttff_ms !== undefined ? Number(s.avg_ttff_ms) : null,
        totalBufferEvents: Number(s?.total_buffer_events ?? 0),
        totalBufferDurationMs: Number(s?.total_buffer_duration_ms ?? 0),
        errorCount: Number(s?.error_count ?? 0),
        urlRefreshCount: Number(s?.url_refresh_count ?? 0),
        recoveryAttempts: Number(s?.recovery_attempts ?? 0),
        recoverySuccesses: Number(s?.recovery_successes ?? 0),
        topErrors: errorsRes.rows.map((e) => ({
          errorCategory: e.error_category ?? "UNKNOWN",
          httpStatus: e.http_status ?? null,
          count: Number(e.cnt),
        })),
      });
    } catch (err) {
      const classified = classifyDbError(err, "ANALYTICS_READ_FAILED", "Unable to load streaming analytics.");
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  // ---------------- ADMIN REMOTE VERSION CONTROL ----------------
  app.get("/v1/admin/version-policy", requireAuth, requireAdmin, async (_req, res) => {
    try {
      const { policy, blocked } = await loadVersionPolicyAndBlocked();
      const distRes = await dbQuery<{ version: string; active_users: string; active_sessions: string }>(
        `SELECT COALESCE(NULLIF(TRIM(s.app_version), ''), 'unknown') AS version,
                COUNT(DISTINCT s.user_id)::text AS active_users,
                COUNT(*)::text AS active_sessions
           FROM ks_sessions s
          WHERE s.revoked = FALSE AND s.expires_at > NOW()
          GROUP BY COALESCE(NULLIF(TRIM(s.app_version), ''), 'unknown')
          ORDER BY COUNT(DISTINCT s.user_id) DESC`
      );
      const blockedList = blocked.map((b) => b.version);
      res.json({
        policy,
        blockedVersions: blocked,
        versionDistribution: distRes.rows.map((r) => {
          const evalResult =
            r.version === "unknown"
              ? null
              : evaluateVersionAccess(policy, blockedList, r.version, false);
          return {
            version: String(r.version),
            activeUsers: Number(r.active_users ?? 0),
            activeSessions: Number(r.active_sessions ?? 0),
            status: evalResult ? evalResult.status : policy.enabled ? "BLOCKED" : "ALLOWED",
          };
        }),
        serverTimeEpochMs: Date.now(),
      });
    } catch (err) {
      const classified = classifyDbError(err, "VERSION_POLICY_READ_FAILED", "Unable to load version policy.");
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  app.put("/v1/admin/version-policy", requireAuth, requireAdmin, async (req: AuthedRequest, res) => {
    try {
      await ensureTicketSchema();
      const body = req.body ?? {};
      if (typeof body.enabled !== "boolean") {
        res.status(400).json({ error: "Field 'enabled' must be a boolean." });
        return;
      }
      const latestVersion = normalizeVersion(body.latestVersion);
      const minSupportedVersion = normalizeVersion(body.minSupportedVersion);
      if (!latestVersion || !minSupportedVersion) {
        res.status(400).json({ error: "latestVersion and minSupportedVersion must be valid numeric versions (e.g. 1.0.0)." });
        return;
      }
      if (compareVersions(minSupportedVersion, latestVersion) > 0) {
        res.status(400).json({ error: "minSupportedVersion cannot be higher than latestVersion." });
        return;
      }
      const rawMessage = typeof body.updateMessage === "string" ? body.updateMessage.trim() : DEFAULT_UPDATE_MESSAGE;
      const updateMessage = (rawMessage || DEFAULT_UPDATE_MESSAGE).slice(0, 500);
      const urlCheck = sanitizeDownloadUrl(body.downloadUrl);
      if (!urlCheck.valid) {
        res.status(400).json({ error: "downloadUrl must be a valid https:// URL or empty." });
        return;
      }

      await dbQuery(
        `INSERT INTO ks_version_policy (
           id, enabled, latest_version, min_supported_version, update_message,
           download_url, updated_at, updated_by_user_id, updated_by_username
         ) VALUES (1, $1, $2, $3, $4, $5, NOW(), $6, $7)
         ON CONFLICT (id) DO UPDATE SET
           enabled = EXCLUDED.enabled,
           latest_version = EXCLUDED.latest_version,
           min_supported_version = EXCLUDED.min_supported_version,
           update_message = EXCLUDED.update_message,
           download_url = EXCLUDED.download_url,
           updated_at = NOW(),
           updated_by_user_id = EXCLUDED.updated_by_user_id,
           updated_by_username = EXCLUDED.updated_by_username`,
        [
          body.enabled,
          latestVersion,
          minSupportedVersion,
          updateMessage,
          urlCheck.value,
          req.auth!.userId,
          req.auth!.username,
        ]
      );
      const { policy, blocked } = await loadVersionPolicyAndBlocked();
      res.json({ policy, blockedVersions: blocked, serverTimeEpochMs: Date.now() });
    } catch (err) {
      const classified = classifyDbError(err, "VERSION_POLICY_UPDATE_FAILED", "Unable to update version policy.");
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  app.post("/v1/admin/version-policy/blocked", requireAuth, requireAdmin, async (req: AuthedRequest, res) => {
    try {
      await ensureTicketSchema();
      const version = normalizeVersion(req.body?.version);
      if (!version) {
        res.status(400).json({ error: "Valid numeric version string required (e.g. 1.0 or 1.0.0)." });
        return;
      }
      const reason =
        typeof req.body?.reason === "string" && req.body.reason.trim()
          ? req.body.reason.trim().slice(0, 240)
          : null;
      await dbQuery(
        `INSERT INTO ks_blocked_versions (version, reason, blocked_at, blocked_by_user_id, blocked_by_username)
         VALUES ($1, $2, NOW(), $3, $4)
         ON CONFLICT (version) DO UPDATE SET
           reason = EXCLUDED.reason,
           blocked_at = NOW(),
           blocked_by_user_id = EXCLUDED.blocked_by_user_id,
           blocked_by_username = EXCLUDED.blocked_by_username`,
        [version, reason, req.auth!.userId, req.auth!.username]
      );
      const { policy, blocked } = await loadVersionPolicyAndBlocked();
      res.status(201).json({ policy, blockedVersions: blocked, serverTimeEpochMs: Date.now() });
    } catch (err) {
      const classified = classifyDbError(err, "VERSION_BLOCK_FAILED", "Unable to block version.");
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  app.delete("/v1/admin/version-policy/blocked/:version", requireAuth, requireAdmin, async (req, res) => {
    try {
      await ensureTicketSchema();
      const version = normalizeVersion(req.params.version);
      if (!version) {
        res.status(400).json({ error: "Valid numeric version string required." });
        return;
      }
      await dbQuery("DELETE FROM ks_blocked_versions WHERE version = $1", [version]);
      const { policy, blocked } = await loadVersionPolicyAndBlocked();
      res.json({ policy, blockedVersions: blocked, serverTimeEpochMs: Date.now() });
    } catch (err) {
      const classified = classifyDbError(err, "VERSION_UNBLOCK_FAILED", "Unable to unblock version.");
      res.status(classified.status).json({ error: classified.error, code: classified.code });
    }
  });

  // Catch-all 404 with safe diagnostic path/method/code (never leaks headers or secrets)
  app.use((req, res) => {
    res.status(404).json({
      error: "Endpoint not found",
      code: "ENDPOINT_NOT_FOUND",
      path: req.path,
      method: req.method,
    });
  });

  // Final error handler (never leaks stack traces or env vars)
  app.use((err: unknown, _req: Request, res: Response, _next: NextFunction) => {
    console.error("Unhandled API error", err instanceof Error ? err.message : "unknown");
    res.status(500).json({ error: "Internal server error" });
  });

  return app;
}
