import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import { after, before, describe, it } from "node:test";
import { createApp, hashPassword, sha256Hex } from "../app.js";
import type { DbQueryFn } from "../db.js";
import {
  clampPresignTtl,
  createS3StorageService,
  inferVideoMimeType,
  STORAGE_REGION,
  StorageProjectId,
  StorageService,
  validateObjectKey,
  validateStorageEndpoint,
} from "../storage.js";

interface TestUser {
  id: string;
  username: string;
  email: string;
  password_hash: string;
  role: "USER" | "ADMIN";
  is_active: boolean;
}

interface TestSession {
  id: string;
  user_id: string;
  token_hash: string;
  refresh_hash: string;
  revoked: boolean;
  expires_at: Date;
  created_at: Date;
}

interface TestVideo {
  id: string;
  title: string;
  storage_project: StorageProjectId;
  bucket_name: string;
  object_key: string;
  duration_ms: number;
  size_bytes: number;
  width: number;
  height: number;
  visible: boolean;
  available: boolean;
  sha256: string | null;
}

describe("BGMCloud backend security, API, and read-only storage", () => {
  const userId = "11111111-1111-4111-8111-111111111111";
  const adminId = "22222222-2222-4222-8222-222222222222";
  const secretUserPassword = "UserPass#2026!";
  const secretAdminPassword = "AdminPass#2026!";
  const secretCode = "KANGLEI-CODE-777";
  const bootstrapCode = "BOOTSTRAP-ONE-TIME-999";
  const dummyEnvSecret = "SUPER_SECRET_SHOULD_NEVER_LEAK";

  let users: TestUser[];
  let sessions: TestSession[];
  let accessCodes: Array<{ code_hash: string; user_id: string; is_active: boolean; expires_at: Date | null }>;
  let videos: TestVideo[];
  let watched: Array<{ user_id: string; video_id: string; progress_ms: number; watch_count: number; completed: boolean; last_watched_at: Date }>;
  let offlineAuths: Array<{ id: string; user_id: string; video_id: string; expires_at: Date }>;
  let rewardTokens: Array<{ token_hash: string; user_id: string; ad_unit_id: string; consumed: boolean; expires_at: Date }>;
  let controls: {
    app_access_enabled: boolean;
    streaming_enabled: boolean;
    offline_save_enabled: boolean;
    offline_save_expiry_hours: number;
    banner_ads_enabled: boolean;
    rewarded_ads_enabled: boolean;
    require_reward_for_offline_save: boolean;
  };
  let signedUrlCalls: Array<{ project: string; bucket: string; key: string; ttl: number }>;
  let listCalls: Array<{ project: string; prefix?: string }>;

  let server: http.Server;
  let baseUrl: string;

  function resetState(includeAdmin = true) {
    users = [
      {
        id: userId,
        username: "viewer",
        email: "viewer@kangleisana.local",
        password_hash: hashPassword(secretUserPassword),
        role: "USER",
        is_active: true,
      },
    ];
    if (includeAdmin) {
      users.push({
        id: adminId,
        username: "admin",
        email: "admin@kangleisana.local",
        password_hash: hashPassword(secretAdminPassword),
        role: "ADMIN",
        is_active: true,
      });
    }
    sessions = [];
    accessCodes = [
      {
        code_hash: sha256Hex(secretCode),
        user_id: userId,
        is_active: true,
        expires_at: null,
      },
    ];
    videos = [
      {
        id: "vid-01",
        title: "Crimson Horizon",
        storage_project: "bgmCloud-01",
        bucket_name: "telegram-archive",
        object_key: "archive/crimson-horizon.mp4",
        duration_ms: 60000,
        size_bytes: 1024000,
        width: 1080,
        height: 1920,
        visible: true,
        available: true,
        sha256: "abc123",
      },
      {
        id: "vid-02",
        title: "Hidden Vault Clip",
        storage_project: "bgmCloud-02",
        bucket_name: "telegram-archive",
        object_key: "archive/hidden.mp4",
        duration_ms: 45000,
        size_bytes: 512000,
        width: 1920,
        height: 1080,
        visible: false,
        available: true,
        sha256: null,
      },
      {
        id: "vid-03",
        title: "Unavailable Source",
        storage_project: "bgmCloud-05",
        bucket_name: "telegram-archive",
        object_key: "archive/missing.mp4",
        duration_ms: 0,
        size_bytes: 0,
        width: 1080,
        height: 1920,
        visible: true,
        available: false,
        sha256: null,
      },
    ];
    watched = [];
    offlineAuths = [];
    rewardTokens = [];
    controls = {
      app_access_enabled: true,
      streaming_enabled: true,
      offline_save_enabled: true,
      offline_save_expiry_hours: 72,
      banner_ads_enabled: true,
      rewarded_ads_enabled: true,
      require_reward_for_offline_save: false,
    };
    signedUrlCalls = [];
    listCalls = [];
  }

  const fakeQuery: DbQueryFn = async (sql, params = []) => {
    const q = sql.replace(/\s+/g, " ").trim();

    if (q.startsWith("SELECT * FROM ks_controls")) {
      return { rows: [controls] as never[] };
    }
    if (q.startsWith("SELECT COUNT(*)::text AS cnt FROM ks_users WHERE role = 'ADMIN'")) {
      return { rows: [{ cnt: String(users.filter((u) => u.role === "ADMIN").length) }] as never[] };
    }
    if (q.startsWith("INSERT INTO ks_users")) {
      const [id, username, password_hash] = params as [string, string, string];
      const u: TestUser = { id, username, email: `${username}@local`, password_hash, role: "ADMIN", is_active: true };
      users.push(u);
      return { rows: [{ id: u.id, username: u.username, role: u.role, is_active: u.is_active }] as never[] };
    }
    if (q.startsWith("SELECT id, username, password_hash, role, is_active FROM ks_users WHERE LOWER(username)")) {
      const id = String(params[0]).toLowerCase();
      const found = users.find((u) => u.username.toLowerCase() === id || u.email.toLowerCase() === id);
      return { rows: (found ? [found] : []) as never[] };
    }
    if (q.includes("FROM ks_access_codes c")) {
      const codeHash = String(params[0]);
      const code = accessCodes.find((c) => c.code_hash === codeHash && c.is_active);
      if (!code) return { rows: [] };
      const u = users.find((x) => x.id === code.user_id && x.is_active);
      return { rows: (u ? [{ id: u.id, username: u.username, role: u.role, is_active: u.is_active }] : []) as never[] };
    }
    if (q.startsWith("INSERT INTO ks_sessions")) {
      const [id, user_id, token_hash, refresh_hash, expires_at] = params as [string, string, string, string, Date];
      sessions.push({ id, user_id, token_hash, refresh_hash, revoked: false, expires_at, created_at: new Date() });
      return { rows: [] };
    }
    if (q.includes("WHERE s.token_hash = $1")) {
      const s = sessions.find((x) => x.token_hash === params[0]);
      if (!s) return { rows: [] };
      const u = users.find((x) => x.id === s.user_id);
      if (!u) return { rows: [] };
      return {
        rows: [
          {
            session_id: s.id,
            user_id: u.id,
            username: u.username,
            role: u.role,
            is_active: u.is_active,
            revoked: s.revoked,
            expires_at: s.expires_at,
          },
        ] as never[],
      };
    }
    if (q.includes("WHERE s.refresh_hash = $1")) {
      const s = sessions.find(
        (x) => x.refresh_hash === params[0] && !x.revoked && x.expires_at.getTime() > Date.now()
      );
      if (!s) return { rows: [] };
      const u = users.find((x) => x.id === s.user_id && x.is_active);
      if (!u) return { rows: [] };
      return {
        rows: [
          {
            session_id: s.id,
            user_id: u.id,
            username: u.username,
            role: u.role,
            is_active: u.is_active,
          },
        ] as never[],
      };
    }
    if (q.startsWith("UPDATE ks_sessions SET revoked = TRUE WHERE id = $1")) {
      const s = sessions.find((x) => x.id === params[0]);
      if (s) s.revoked = true;
      return { rows: [] };
    }
    if (q.startsWith("UPDATE ks_sessions SET revoked = TRUE WHERE user_id = $1")) {
      sessions.filter((x) => x.user_id === params[0]).forEach((x) => (x.revoked = true));
      return { rows: [] };
    }
    if (q.includes("COUNT(*) FILTER (WHERE available = TRUE)") || q.includes("COUNT(*) FILTER (WHERE available)")) {
      return {
        rows: [
          {
            verified: String(videos.filter((v) => v.available).length),
            unavailable: String(videos.filter((v) => !v.available).length),
          },
        ] as never[],
      };
    }
    if (q.startsWith("SELECT id, title, storage_project") && q.includes("ORDER BY title ASC")) {
      let filtered = [...videos];
      if (q.includes("visible = TRUE")) filtered = filtered.filter((v) => v.visible);
      const searchParam = params.find((p) => typeof p === "string" && p.startsWith("%")) as string | undefined;
      if (searchParam) {
        const needle = searchParam.slice(1, -1).toLowerCase();
        filtered = filtered.filter((v) => v.title.toLowerCase().includes(needle));
      }
      const bucketParam = params.find((p) => typeof p === "string" && p.startsWith("bgmCloud-")) as string | undefined;
      if (bucketParam) {
        filtered = filtered.filter((v) => v.storage_project === bucketParam);
      }
      filtered.sort((a, b) => a.title.localeCompare(b.title));
      return { rows: filtered as never[] };
    }
    if (q.includes("FROM ks_videos WHERE id = $1")) {
      const found = videos.find((v) => v.id === params[0]);
      return { rows: (found ? [found] : []) as never[] };
    }
    if (q.startsWith("INSERT INTO ks_watched_history")) {
      const [user_id, video_id, progress_ms, completed] = params as [string, string, number, boolean];
      const existing = watched.find((w) => w.user_id === user_id && w.video_id === video_id);
      if (existing) {
        existing.progress_ms = Math.max(existing.progress_ms, progress_ms);
        existing.watch_count += completed ? 1 : 0;
        existing.completed = existing.completed || completed;
        existing.last_watched_at = new Date();
      } else {
        watched.push({ user_id, video_id, progress_ms, watch_count: 1, completed, last_watched_at: new Date() });
      }
      return { rows: [] };
    }
    if (q.includes("FROM ks_watched_history w")) {
      const items = watched
        .filter((w) => w.user_id === params[0])
        .map((w) => {
          const v = videos.find((x) => x.id === w.video_id)!;
          return {
            video_id: w.video_id,
            title: v.title,
            storage_project: v.storage_project,
            duration_ms: v.duration_ms,
            progress_ms: w.progress_ms,
            watch_count: w.watch_count,
            last_watched_at: w.last_watched_at,
          };
        });
      return { rows: items as never[] };
    }
    if (q.startsWith("INSERT INTO ks_offline_authorizations")) {
      const [id, user_id, video_id, expires_at] = params as [string, string, string, Date];
      offlineAuths.push({ id, user_id, video_id, expires_at });
      return { rows: [] };
    }
    if (q.startsWith("INSERT INTO ks_reward_tokens")) {
      const [token_hash, user_id, ad_unit_id, expires_at] = params as [string, string, string, Date];
      rewardTokens.push({ token_hash, user_id, ad_unit_id, consumed: false, expires_at });
      return { rows: [] };
    }
    if (q.startsWith("UPDATE ks_reward_tokens SET consumed = TRUE")) {
      const [token_hash, user_id] = params as [string, string];
      const tok = rewardTokens.find(
        (t) => t.token_hash === token_hash && t.user_id === user_id && !t.consumed && t.expires_at.getTime() > Date.now()
      );
      if (!tok) return { rows: [] };
      tok.consumed = true;
      return { rows: [{ token_hash }] as never[] };
    }
    if (q.startsWith("UPDATE ks_controls")) {
      controls = {
        app_access_enabled: Boolean(params[0]),
        streaming_enabled: Boolean(params[1]),
        offline_save_enabled: Boolean(params[2]),
        offline_save_expiry_hours: Number(params[3]),
        banner_ads_enabled: Boolean(params[4]),
        rewarded_ads_enabled: Boolean(params[5]),
        require_reward_for_offline_save: Boolean(params[6]),
      };
      return { rows: [] };
    }
    if (q.startsWith("UPDATE ks_videos SET visible = $1")) {
      const found = videos.find((v) => v.id === params[1]);
      if (!found) return { rows: [] };
      found.visible = Boolean(params[0]);
      return { rows: [found] as never[] };
    }
    if (q.startsWith("UPDATE ks_users SET is_active = $1")) {
      const found = users.find((u) => u.id === params[1]);
      if (!found) return { rows: [] };
      found.is_active = Boolean(params[0]);
      return { rows: [{ id: found.id, username: found.username, role: found.role, is_active: found.is_active }] as never[] };
    }
    if (q.includes("GROUP BY storage_project")) {
      const map = new Map<string, number>();
      videos.forEach((v) => map.set(v.storage_project, (map.get(v.storage_project) ?? 0) + 1));
      return { rows: [...map.entries()].map(([storage_project, cnt]) => ({ storage_project, cnt: String(cnt) })) as never[] };
    }
    if (q.includes("FROM ks_users WHERE is_active = TRUE")) {
      return { rows: [{ cnt: String(users.filter((u) => u.is_active).length) }] as never[] };
    }
    if (q.includes("COUNT(*)::text AS cnt FROM ks_sessions WHERE revoked = FALSE AND expires_at > NOW()")) {
      return { rows: [{ cnt: String(sessions.filter((s) => !s.revoked && s.expires_at.getTime() > Date.now()).length) }] as never[] };
    }
    if (q.startsWith("SELECT id, username, role, is_active FROM ks_users")) {
      return { rows: users.map((u) => ({ id: u.id, username: u.username, role: u.role, is_active: u.is_active })) as never[] };
    }
    if (q.includes("FROM ks_sessions WHERE revoked = FALSE AND expires_at > NOW()")) {
      return { rows: sessions.filter((s) => !s.revoked && s.expires_at.getTime() > Date.now()) as never[] };
    }
    if (q.includes("FROM ks_sessions WHERE user_id = $1")) {
      return { rows: sessions.filter((s) => s.user_id === params[0]) as never[] };
    }
    throw new Error(`Unhandled test SQL: ${q}`);
  };

  const fakeStorage: StorageService = {
    getStorageStatus() {
      return (["bgmCloud-01", "bgmCloud-02", "bgmCloud-03", "bgmCloud-04", "bgmCloud-05"] as StorageProjectId[]).map(
        (project) => ({
          project,
          configured: true,
          bucket: "telegram-archive",
          region: STORAGE_REGION,
          forcePathStyle: true,
          accessMode: "READ_ONLY",
        })
      );
    },
    async createReadOnlySignedGetUrl(project, bucketName, objectKey, ttl) {
      signedUrlCalls.push({ project, bucket: bucketName, key: objectKey, ttl });
      return `https://storage.test/${project}/${bucketName}/${objectKey}?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Expires=${ttl}`;
    },
    async listArchiveObjects(project, options) {
      listCalls.push({ project, prefix: options?.prefix });
      return {
        project,
        bucket: "telegram-archive",
        objects: [{ key: "archive/crimson-horizon.mp4", sizeBytes: 1024000, lastModifiedEpochMs: Date.now(), etag: '"e1"' }],
        nextContinuationToken: null,
        isTruncated: false,
      };
    },
    async headArchiveObject(project, bucketName, objectKey) {
      return {
        project,
        bucket: bucketName,
        key: objectKey,
        sizeBytes: 1024000,
        contentType: "video/mp4",
        lastModifiedEpochMs: Date.now(),
        etag: '"e1"',
      };
    },
  };

  before(async () => {
    resetState(true);
    const app = createApp({
      dbQuery: fakeQuery,
      storage: fakeStorage,
      env: {
        NEON_DATABASE_URL: `postgresql://user:${dummyEnvSecret}@ep-test.ap-southeast-1.aws.neon.tech/neondb?sslmode=require`,
        BGMCLOUD_API_SECRET: dummyEnvSecret,
        AUTH_SESSION_SECRET: dummyEnvSecret,
        ADMIN_BOOTSTRAP_CODE: bootstrapCode,
        CORS_ALLOWED_ORIGIN: "https://console.kangleisana.local",
        STREAM_URL_TTL_SECONDS: "600",
        DOWNLOAD_URL_TTL_SECONDS: "180",
      },
    });
    server = http.createServer(app);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address();
    assert(addr && typeof addr === "object");
    baseUrl = `http://127.0.0.1:${addr.port}`;
  });

  after(async () => {
    await new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve())));
  });

  async function api(pathname: string, init: RequestInit = {}) {
    return fetch(`${baseUrl}${pathname}`, {
      ...init,
      headers: {
        "Content-Type": "application/json",
        ...(init.headers || {}),
      },
    });
  }

  async function loginAs(identifier: string, password: string) {
    const res = await api("/v1/auth/login", {
      method: "POST",
      body: JSON.stringify({ identifier, password }),
    });
    assert.equal(res.status, 200);
    return (await res.json()) as { sessionId: string; accessToken: string; refreshToken: string; role: string };
  }

  it("health reports region and booleans without leaking secret values", async () => {
    const res = await api("/health");
    assert.equal(res.status, 200);
    const text = await res.text();
    assert.equal(text.includes(dummyEnvSecret), false);
    const body = JSON.parse(text);
    assert.equal(body.region, "ap-southeast-1");
    assert.equal(body.databaseConfigured, true);
    assert.equal(body.storage.length, 5);
    assert.ok(body.storage.every((s: { accessMode: string; forcePathStyle: boolean }) => s.accessMode === "READ_ONLY" && s.forcePathStyle));
  });

  it("enforces strict CORS allowlist and rejects wildcard", async () => {
    const allowed = await api("/health", { headers: { Origin: "https://console.kangleisana.local" } });
    assert.equal(allowed.headers.get("access-control-allow-origin"), "https://console.kangleisana.local");
    const blocked = await api("/health", { headers: { Origin: "https://evil.example" } });
    assert.equal(blocked.headers.get("access-control-allow-origin"), null);
  });

  it("authenticates with login and secret code, rejects bad creds and expired refresh tokens", async () => {
    resetState(true);
    const bad = await api("/v1/auth/login", {
      method: "POST",
      body: JSON.stringify({ identifier: "viewer", password: "wrong" }),
    });
    assert.equal(bad.status, 401);

    const codeAuth = await api("/v1/auth/secret-code", {
      method: "POST",
      body: JSON.stringify({ code: secretCode }),
    });
    assert.equal(codeAuth.status, 200);
    const codeData = (await codeAuth.json()) as { accessToken: string; refreshToken: string };
    const me = await api("/v1/session/me", { headers: { Authorization: `Bearer ${codeData.accessToken}` } });
    assert.equal(me.status, 200);

    // Force-expire session and verify refresh is rejected
    sessions[0].expires_at = new Date(Date.now() - 1000);
    const expiredRefresh = await api("/v1/auth/refresh", {
      method: "POST",
      body: JSON.stringify({ refreshToken: codeData.refreshToken }),
    });
    assert.equal(expiredRefresh.status, 401);
  });

  it("locks bootstrap-admin after an admin account exists", async () => {
    resetState(false);
    const wrong = await api("/v1/auth/bootstrap-admin", {
      method: "POST",
      body: JSON.stringify({ bootstrapCode: "wrong", username: "rootadmin", password: "StrongPassword123!" }),
    });
    assert.equal(wrong.status, 401);

    const created = await api("/v1/auth/bootstrap-admin", {
      method: "POST",
      body: JSON.stringify({ bootstrapCode, username: "rootadmin", password: "StrongPassword123!" }),
    });
    assert.equal(created.status, 201);

    const secondAttempt = await api("/v1/auth/bootstrap-admin", {
      method: "POST",
      body: JSON.stringify({ bootstrapCode, username: "secondadmin", password: "StrongPassword123!" }),
    });
    assert.equal(secondAttempt.status, 409);
  });

  it("filters archive catalogue, enforces visibility, and validates bucket names", async () => {
    resetState(true);
    const user = await loginAs("viewer", secretUserPassword);
    const admin = await loginAs("admin", secretAdminPassword);

    const invalidBucket = await api("/v1/catalog/videos?bucket=bgmCloud-99", {
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(invalidBucket.status, 400);

    const userCat = await api("/v1/catalog/videos", {
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(userCat.status, 200);
    const userBody = (await userCat.json()) as { totalVerified: number; totalUnavailable: number; items: Array<{ id: string }> };
    assert.equal(userBody.totalVerified, 2);
    assert.equal(userBody.totalUnavailable, 1);
    assert.equal(userBody.items.some((i) => i.id === "vid-02"), false);

    const hiddenMeta = await api("/v1/videos/vid-02", {
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(hiddenMeta.status, 404);

    const adminHiddenMeta = await api("/v1/videos/vid-02", {
      headers: { Authorization: `Bearer ${admin.accessToken}` },
    });
    assert.equal(adminHiddenMeta.status, 200);
  });

  it("generates short-lived signed streaming URLs without triggering downloads", async () => {
    resetState(true);
    const user = await loginAs("viewer", secretUserPassword);

    const watchRes = await api("/v1/videos/vid-01/watched", {
      method: "POST",
      headers: { Authorization: `Bearer ${user.accessToken}` },
      body: JSON.stringify({ progressMs: 12000, completed: false }),
    });
    assert.equal(watchRes.status, 200);
    assert.equal(signedUrlCalls.length, 0);
    assert.equal(offlineAuths.length, 0);

    const streamRes = await api("/v1/videos/vid-01/stream-url", {
      method: "POST",
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(streamRes.status, 200);
    const streamBody = (await streamRes.json()) as {
      signedUrl: string;
      storageProject: string;
      contentType: string | null;
      sizeBytes: number | null;
    };
    assert.equal(streamBody.storageProject, "bgmCloud-01");
    assert.equal(streamBody.contentType, "video/mp4");
    assert.equal(streamBody.sizeBytes, 1024000);
    assert.match(streamBody.signedUrl, /X-Amz-Expires=600/);
    assert.equal(offlineAuths.length, 0);

    const unavailable = await api("/v1/videos/vid-03/stream-url", {
      method: "POST",
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(unavailable.status, 404);
  });

  it("infers reliable video MIME types and falls back safely for extensionless/octet-stream objects and HEAD failures", async () => {
    assert.equal(inferVideoMimeType("archive/clip.mp4", null), "video/mp4");
    assert.equal(inferVideoMimeType("archive/clip.MKV", "application/octet-stream"), "video/x-matroska");
    assert.equal(inferVideoMimeType("archive/12345", "video/mp4; charset=utf-8"), "video/mp4");
    assert.equal(inferVideoMimeType("archive/12345", "application/octet-stream"), null);
    assert.equal(inferVideoMimeType("archive/12345", "video/octet-stream"), null);
    assert.equal(inferVideoMimeType("archive/v1.0/12345", null), null);

    // Verify stream-url still succeeds when HEAD metadata probe throws
    resetState(true);
    videos.push({
      id: "vid-extless",
      title: "Extensionless Clip",
      storage_project: "bgmCloud-03",
      bucket_name: "telegram-archive",
      object_key: "archive/987654321",
      duration_ms: 15000,
      size_bytes: 204800,
      width: 720,
      height: 1280,
      visible: true,
      available: true,
      sha256: null,
    });
    const fallbackStorage: StorageService = {
      ...fakeStorage,
      async headArchiveObject() {
        throw new Error("HEAD forbidden by bucket policy");
      },
    };
    const fallbackApp = createApp({
      dbQuery: fakeQuery,
      storage: fallbackStorage,
      env: {
        NEON_DATABASE_URL: `postgresql://user:${dummyEnvSecret}@ep-test.ap-southeast-1.aws.neon.tech/neondb?sslmode=require`,
        BGMCLOUD_API_SECRET: dummyEnvSecret,
        AUTH_SESSION_SECRET: dummyEnvSecret,
        ADMIN_BOOTSTRAP_CODE: bootstrapCode,
        CORS_ALLOWED_ORIGIN: "https://console.kangleisana.local",
        STREAM_URL_TTL_SECONDS: "600",
        DOWNLOAD_URL_TTL_SECONDS: "180",
      },
    });
    const tmpServer = http.createServer(fallbackApp);
    await new Promise<void>((resolve) => tmpServer.listen(0, "127.0.0.1", resolve));
    const addr = tmpServer.address();
    assert(addr && typeof addr === "object");
    try {
      const loginRes = await fetch(`http://127.0.0.1:${addr.port}/v1/auth/login`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ identifier: "viewer", password: secretUserPassword }),
      });
      const { accessToken } = (await loginRes.json()) as { accessToken: string };
      const streamRes = await fetch(`http://127.0.0.1:${addr.port}/v1/videos/vid-extless/stream-url`, {
        method: "POST",
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      assert.equal(streamRes.status, 200);
      const body = (await streamRes.json()) as { contentType: string | null; sizeBytes: number | null; signedUrl: string };
      assert.equal(body.contentType, null);
      assert.equal(body.sizeBytes, null);
      assert.match(body.signedUrl, /bgmCloud-03/);
    } finally {
      await new Promise<void>((resolve, reject) => tmpServer.close((e) => (e ? reject(e) : resolve())));
    }
  });

  it("enforces admin controls, user revocation, explicit offline save, and reward gating", async () => {
    resetState(true);
    const user = await loginAs("viewer", secretUserPassword);
    const admin = await loginAs("admin", secretAdminPassword);

    // Non-admin blocked from admin endpoints
    const forbidden = await api("/v1/admin/overview", {
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(forbidden.status, 403);

    // Admin disables streaming and offline saving, requires reward token
    const updateRes = await api("/v1/admin/controls", {
      method: "PUT",
      headers: { Authorization: `Bearer ${admin.accessToken}` },
      body: JSON.stringify({
        appAccessEnabled: true,
        streamingEnabled: false,
        offlineSaveEnabled: false,
        offlineSaveExpiryHours: 24,
        bannerAdsEnabled: true,
        rewardedAdsEnabled: true,
        requireRewardForOfflineSave: true,
      }),
    });
    assert.equal(updateRes.status, 200);

    const streamDisabled = await api("/v1/videos/vid-01/stream-url", {
      method: "POST",
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(streamDisabled.status, 423);

    const saveDisabled = await api("/v1/videos/vid-01/offline-authorize", {
      method: "POST",
      headers: { Authorization: `Bearer ${user.accessToken}` },
      body: JSON.stringify({}),
    });
    assert.equal(saveDisabled.status, 423);

    // Re-enable offline saving (still requires reward)
    await api("/v1/admin/controls", {
      method: "PUT",
      headers: { Authorization: `Bearer ${admin.accessToken}` },
      body: JSON.stringify({
        appAccessEnabled: true,
        streamingEnabled: true,
        offlineSaveEnabled: true,
        offlineSaveExpiryHours: 24,
        bannerAdsEnabled: true,
        rewardedAdsEnabled: true,
        requireRewardForOfflineSave: true,
      }),
    });

    const missingReward = await api("/v1/videos/vid-01/offline-authorize", {
      method: "POST",
      headers: { Authorization: `Bearer ${user.accessToken}` },
      body: JSON.stringify({}),
    });
    assert.equal(missingReward.status, 403);

    const verifyRes = await api("/v1/ads/reward-verify", {
      method: "POST",
      headers: { Authorization: `Bearer ${user.accessToken}` },
      body: JSON.stringify({ adUnitId: "Rewarded_Android", completionToken: "unity-proof-1" }),
    });
    assert.equal(verifyRes.status, 200);
    const { rewardVerificationToken } = (await verifyRes.json()) as { rewardVerificationToken: string };

    const authSave = await api("/v1/videos/vid-01/offline-authorize", {
      method: "POST",
      headers: { Authorization: `Bearer ${user.accessToken}` },
      body: JSON.stringify({ rewardVerificationToken }),
    });
    assert.equal(authSave.status, 200);
    assert.equal(offlineAuths.length, 1);

    // Admin read-only archive listing works
    const listRes = await api("/v1/admin/storage/bgmCloud-01/objects?maxKeys=10", {
      headers: { Authorization: `Bearer ${admin.accessToken}` },
    });
    assert.equal(listRes.status, 200);
    assert.equal(listCalls.length, 1);

    // Admin disables app access -> blocks user, keeps admin active
    await api("/v1/admin/controls", {
      method: "PUT",
      headers: { Authorization: `Bearer ${admin.accessToken}` },
      body: JSON.stringify({
        appAccessEnabled: false,
        streamingEnabled: true,
        offlineSaveEnabled: true,
        offlineSaveExpiryHours: 24,
        bannerAdsEnabled: true,
        rewardedAdsEnabled: true,
        requireRewardForOfflineSave: false,
      }),
    });
    const userLocked = await api("/v1/session/me", {
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(userLocked.status, 423);
    const adminOk = await api("/v1/session/me", {
      headers: { Authorization: `Bearer ${admin.accessToken}` },
    });
    assert.equal(adminOk.status, 200);

    // Deactivating user revokes all sessions
    const deact = await api(`/v1/admin/users/${userId}/status`, {
      method: "PATCH",
      headers: { Authorization: `Bearer ${admin.accessToken}` },
      body: JSON.stringify({ isActive: false }),
    });
    assert.equal(deact.status, 200);
    assert.ok(sessions.filter((s) => s.user_id === userId).every((s) => s.revoked));
  });

  it("enforces read-only S3 safeguards, HTTPS endpoints, key validation, and ap-southeast-1", () => {
    assert.equal(STORAGE_REGION, "ap-southeast-1");
    assert.equal(clampPresignTtl(10), 60);
    assert.equal(clampPresignTtl(99999), 3600);
    assert.equal(validateObjectKey("archive/clip-01.mp4"), "archive/clip-01.mp4");
    assert.throws(() => validateObjectKey("../secret.txt"));
    assert.throws(() => validateObjectKey("/leading/slash.mp4"));
    assert.throws(() => validateStorageEndpoint("http://s3.example.net"));
    assert.throws(() => validateStorageEndpoint("https://169.254.169.254/latest"));
    assert.throws(() => validateStorageEndpoint("https://127.0.0.1:9000"));
    assert.equal(validateStorageEndpoint("https://storage.ap-southeast-1.neon.tech/"), "https://storage.ap-southeast-1.neon.tech");

    const svc = createS3StorageService({});
    const statuses = svc.getStorageStatus();
    assert.equal(statuses.length, 5);
    assert.ok(statuses.every((s) => s.region === "ap-southeast-1" && s.forcePathStyle && s.accessMode === "READ_ONLY" && !s.configured));

    // Static check: verify storage.ts contains zero mutating S3 SDK commands
    const storageSrc = fs.readFileSync(path.resolve(process.cwd(), "src/storage.ts"), "utf8");
    for (const forbidden of ["PutObjectCommand", "DeleteObjectCommand", "CopyObjectCommand", "CreateMultipartUploadCommand", "DeleteObjectsCommand"]) {
      assert.equal(storageSrc.includes(forbidden), false, `Forbidden S3 command found: ${forbidden}`);
    }
  });
});
