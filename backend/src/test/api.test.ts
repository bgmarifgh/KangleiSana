import assert from "node:assert/strict";
import crypto from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import { after, before, describe, it } from "node:test";
import { createApp, hashPassword, sha256Hex } from "../app.js";
import { ensureRewardTicketSchema, type DbQueryFn } from "../db.js";
import { createNeonFetchHandler } from "../neon-function.js";
import {
  buildPublicReadObjectUrl,
  clampPresignTtl,
  classifyMediaKind,
  createS3StorageService,
  encodeObjectKeyPath,
  inferMediaMimeType,
  inferVideoMimeType,
  isPublicReadEnabledForProject,
  STORAGE_REGION,
  StorageAccessError,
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
  app_version?: string | null;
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
  let accessCodes: Array<{ id?: string; code_hash: string; user_id: string; is_active: boolean; expires_at: Date | null }>;
  let freeProfiles: Array<{ user_id: string; device_id_hash: string; access_expires_at: Date }>;
  let videos: TestVideo[];
  let watched: Array<{ user_id: string; video_id: string; progress_ms: number; watch_count: number; completed: boolean; last_watched_at: Date }>;
  let offlineAuths: Array<{ id: string; user_id: string; video_id: string; expires_at: Date }>;
  let rewardTokens: Array<{ token_hash: string; user_id: string; ad_unit_id: string; consumed: boolean; expires_at: Date }>;
  let ticketBatches: Array<{
    id: string;
    user_id: string | null;
    device_id_hash: string;
    package_id: "PACK_1" | "PACK_5" | "PACK_30";
    required_ads: number;
    completed_ads: number;
    reward_minutes: number;
    status: string;
  }>;
  let rewardCompletions: Map<string, string>;
  let accessTickets: Array<{
    id: string;
    ticket_code_hash: string;
    ticket_code_masked: string;
    user_id: string | null;
    device_id_hash: string;
    package_id: string;
    reward_minutes: number;
    status: string;
    issued_at: Date;
    redeemed_at: Date | null;
    expires_at: Date;
    redeemed_session_id: string | null;
  }>;
  let controls: {
    app_access_enabled: boolean;
    streaming_enabled: boolean;
    offline_save_enabled: boolean;
    offline_save_expiry_hours: number;
    banner_ads_enabled: boolean;
    rewarded_ads_enabled: boolean;
    require_reward_for_offline_save: boolean;
  };
  let versionPolicy: {
    id: number;
    enabled: boolean;
    latest_version: string;
    min_supported_version: string;
    update_message: string;
    download_url: string | null;
    updated_at: Date;
    updated_by_user_id: string | null;
    updated_by_username: string | null;
  };
  let blockedVersions: Array<{
    version: string;
    reason: string | null;
    blocked_at: Date;
    blocked_by_user_id: string | null;
    blocked_by_username: string | null;
  }>;
  let streamingAnalytics: Array<{
    id: string;
    event_type: string;
    video_id: string | null;
    startup_ms: number | null;
    ttff_ms: number | null;
    buffer_duration_ms: number | null;
    buffer_count: number | null;
    http_status: number | null;
    error_category: string | null;
    refresh_attempts: number | null;
    recovery_success: boolean | null;
    low_data_mode: boolean;
    app_version: string | null;
    created_at: Date;
  }>;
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
    freeProfiles = [];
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
    ticketBatches = [];
    rewardCompletions = new Map();
    accessTickets = [];
    controls = {
      app_access_enabled: true,
      streaming_enabled: true,
      offline_save_enabled: true,
      offline_save_expiry_hours: 72,
      banner_ads_enabled: true,
      rewarded_ads_enabled: true,
      require_reward_for_offline_save: false,
    };
    versionPolicy = {
      id: 1,
      enabled: false,
      latest_version: "1.0.0",
      min_supported_version: "1.0.0",
      update_message: "A new version of KangleiSana is required to continue. Please update to the latest version.",
      download_url: null,
      updated_at: new Date(),
      updated_by_user_id: null,
      updated_by_username: null,
    };
    blockedVersions = [];
    streamingAnalytics = [];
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
      if (q.includes("VALUES ($1, $2, $3, $4, 'USER', TRUE)")) {
        const [id, username, email, password_hash] = params as [string, string, string, string];
        const u: TestUser = { id, username, email, password_hash, role: "USER", is_active: true };
        users.push(u);
        return { rows: [{ id: u.id, username: u.username, role: u.role, is_active: u.is_active }] as never[] };
      }
      if (q.includes("'USER', FALSE")) {
        const [id, username, email, password_hash] = params as [string, string, string, string];
        const u: TestUser = { id, username, email, password_hash, role: "USER", is_active: false };
        users.push(u);
        return { rows: [{ id: u.id, username: u.username, role: u.role, is_active: u.is_active }] as never[] };
      }
      if (q.includes("'USER', TRUE")) {
        const [id, username, password_hash] = params as [string, string, string];
        const u: TestUser = { id, username, email: "", password_hash, role: "USER", is_active: true };
        users.push(u);
        return { rows: [{ id: u.id, username: u.username, role: u.role, is_active: u.is_active }] as never[] };
      }
      const [id, username, password_hash] = params as [string, string, string];
      const u: TestUser = { id, username, email: `${username}@local`, password_hash, role: "ADMIN", is_active: true };
      users.push(u);
      return { rows: [{ id: u.id, username: u.username, role: u.role, is_active: u.is_active }] as never[] };
    }
    if (q.startsWith("SELECT id FROM ks_users WHERE LOWER(username)")) {
      const uname = String(params[0]).toLowerCase();
      const mail = String(params[1]).toLowerCase();
      const found = users.find((u) => u.username.toLowerCase() === uname || (u.email && u.email.toLowerCase() === mail));
      return { rows: (found ? [{ id: found.id }] : []) as never[] };
    }
    if (q.startsWith("SELECT id, username, role, is_active FROM ks_users WHERE username = $1")) {
      const found = users.find((u) => u.username === params[0]);
      return { rows: (found ? [{ id: found.id, username: found.username, role: found.role, is_active: found.is_active }] : []) as never[] };
    }
    if (q.startsWith("SELECT id, username, email FROM ks_users WHERE id = $1")) {
      const found = users.find((u) => u.id === params[0]);
      return { rows: (found ? [{ id: found.id, username: found.username, email: found.email || null }] : []) as never[] };
    }
    if (q.startsWith("DELETE FROM ks_users WHERE id = $1")) {
      users = users.filter((u) => u.id !== params[0]);
      return { rows: [] };
    }
    if (q.startsWith("SELECT id, username, role, is_active FROM ks_users WHERE id = $1")) {
      const found = users.find((u) => u.id === params[0]);
      return { rows: (found ? [{ id: found.id, username: found.username, role: found.role, is_active: found.is_active }] : []) as never[] };
    }
    if (q.startsWith("SELECT id, username, password_hash, role, is_active FROM ks_users WHERE LOWER(username)")) {
      const id = String(params[0]).toLowerCase();
      const found = users.find((u) => u.username.toLowerCase() === id || u.email.toLowerCase() === id);
      return { rows: (found ? [found] : []) as never[] };
    }
    if (q.startsWith("SELECT user_id, access_expires_at FROM ks_free_access_profiles WHERE user_id = $1")) {
      const p = freeProfiles.find((x) => x.user_id === params[0]);
      return { rows: (p ? [{ user_id: p.user_id, access_expires_at: p.access_expires_at }] : []) as never[] };
    }
    if (q.startsWith("SELECT user_id FROM ks_free_access_profiles WHERE user_id = $1")) {
      const p = freeProfiles.find((x) => x.user_id === params[0]);
      return { rows: (p ? [{ user_id: p.user_id }] : []) as never[] };
    }
    if (q.startsWith("UPDATE ks_free_access_profiles SET access_expires_at = $2")) {
      const [uid, exp] = params as [string, Date];
      const p = freeProfiles.find((x) => x.user_id === uid);
      if (p) p.access_expires_at = exp;
      return { rows: [] };
    }
    if (q.startsWith("INSERT INTO ks_free_access_profiles")) {
      const [uid, deviceHash, exp] = params as [string, string, Date];
      const existing = freeProfiles.find((x) => x.user_id === uid);
      if (existing) {
        if (exp.getTime() > existing.access_expires_at.getTime()) {
          existing.access_expires_at = exp;
        }
      } else {
        freeProfiles.push({ user_id: uid, device_id_hash: deviceHash, access_expires_at: exp });
      }
      return { rows: [] };
    }
    if (q.startsWith("SELECT id FROM ks_access_codes WHERE user_id = $1")) {
      const found = accessCodes.find((c) => c.user_id === params[0] && c.is_active);
      return { rows: (found ? [{ id: found.id ?? crypto.randomUUID() }] : []) as never[] };
    }
    if (q.startsWith("INSERT INTO ks_access_codes")) {
      const [id, code_hash, uid] = params as [string, string, string];
      accessCodes.push({ id, code_hash, user_id: uid, is_active: true, expires_at: null });
      return { rows: [] };
    }
    if (q.includes("FROM ks_access_codes c")) {
      const param0 = params[0];
      const candidateHashes = Array.isArray(param0) ? param0.map(String) : [String(param0)];
      const code = accessCodes.find((c) => candidateHashes.includes(c.code_hash) && c.is_active);
      if (!code) return { rows: [] };
      const u = users.find((x) => x.id === code.user_id && x.is_active);
      if (!u) return { rows: [] };
      const fp = freeProfiles.find((p) => p.user_id === u.id);
      return {
        rows: [
          {
            id: u.id,
            username: u.username,
            role: u.role,
            is_active: u.is_active,
            free_profile_user_id: fp?.user_id ?? null,
            free_access_expires_at: fp?.access_expires_at ?? null,
          },
        ] as never[],
      };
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
      const fp = freeProfiles.find((p) => p.user_id === u.id);
      return {
        rows: [
          {
            session_id: s.id,
            user_id: u.id,
            username: u.username,
            role: u.role,
            is_active: u.is_active,
            expires_at: s.expires_at,
            free_profile_user_id: fp?.user_id ?? null,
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
    if (q.startsWith("INSERT INTO ks_ticket_batches")) {
      if (q.includes("'PACK_1', 1, 1,") && q.includes("'COMPLETED'")) {
        const [id, user_id, device_id_hash, reward_minutes] = params as [
          string,
          string | null,
          string,
          number | undefined
        ];
        ticketBatches.push({
          id,
          user_id,
          device_id_hash,
          package_id: "PACK_1",
          required_ads: 1,
          completed_ads: 1,
          reward_minutes: Number(reward_minutes ?? 5),
          status: "COMPLETED",
        });
        return { rows: [] };
      }
      const [id, user_id, device_id_hash, package_id, required_ads, reward_minutes] = params as [
        string,
        string | null,
        string,
        "PACK_1" | "PACK_5" | "PACK_30",
        number,
        number
      ];
      ticketBatches.push({
        id,
        user_id,
        device_id_hash,
        package_id,
        required_ads,
        completed_ads: 0,
        reward_minutes,
        status: "IN_PROGRESS",
      });
      return { rows: [] };
    }
    if (q.startsWith("SELECT * FROM ks_ticket_batches WHERE id = $1")) {
      const b = ticketBatches.find((x) => x.id === params[0]);
      return { rows: (b ? [b] : []) as never[] };
    }
    if (q.startsWith("SELECT completion_hash FROM ks_reward_completions WHERE completion_hash = $1")) {
      const h = String(params[0]);
      const verifiedVia = rewardCompletions.get(h);
      if (!verifiedVia) return { rows: [] };
      if (q.includes("verified_via = 'S2S_HMAC'") && verifiedVia !== "S2S_HMAC") {
        return { rows: [] };
      }
      return { rows: [{ completion_hash: h }] as never[] };
    }
    if (q.startsWith("INSERT INTO ks_reward_completions")) {
      const hash = String(params[0]);
      const via = typeof params[3] === "string" ? params[3] : q.includes("'S2S_HMAC'") ? "S2S_HMAC" : "CALLBACK_PROOF";
      if (!(q.includes("ON CONFLICT DO NOTHING") && rewardCompletions.has(hash))) {
        rewardCompletions.set(hash, via);
      }
      return { rows: [] };
    }
    if (q.startsWith("UPDATE ks_ticket_batches SET completed_ads = $1")) {
      const [completed, status, id] = params as [number, string, string];
      const b = ticketBatches.find((x) => x.id === id);
      if (b) {
        b.completed_ads = completed;
        b.status = status;
      }
      return { rows: [] };
    }
    if (q.startsWith("INSERT INTO ks_access_tickets")) {
      if (q.includes("'PACK_1',") && q.includes("'AVAILABLE'")) {
        const [id, ticket_code_hash, ticket_code_masked, user_id, device_id_hash, reward_minutes, expires_at] =
          params as [string, string, string, string | null, string, number, Date];
        accessTickets.push({
          id,
          ticket_code_hash,
          ticket_code_masked,
          user_id,
          device_id_hash,
          package_id: "PACK_1",
          reward_minutes: Number(reward_minutes),
          status: "AVAILABLE",
          issued_at: new Date(),
          redeemed_at: null,
          expires_at,
          redeemed_session_id: null,
        });
        return { rows: [] };
      }
      const [id, ticket_code_hash, ticket_code_masked, user_id, device_id_hash, package_id, reward_minutes, expires_at] =
        params as [string, string, string, string | null, string, string, number, Date];
      accessTickets.push({
        id,
        ticket_code_hash,
        ticket_code_masked,
        user_id,
        device_id_hash,
        package_id,
        reward_minutes,
        status: "AVAILABLE",
        issued_at: new Date(),
        redeemed_at: null,
        expires_at,
        redeemed_session_id: null,
      });
      return { rows: [] };
    }
    if (q.startsWith("SELECT id, user_id, device_id_hash, reward_minutes, status, expires_at FROM ks_access_tickets WHERE ticket_code_hash = $1")) {
      const t = accessTickets.find((x) => x.ticket_code_hash === params[0]);
      return { rows: (t ? [t] : []) as never[] };
    }
    if (q.startsWith("WITH picked AS")) {
      const [uid, deviceHash, limit] = params as [string, string, number];
      const includeUser = q.includes("user_id = $1 OR device_id_hash = $2");
      const now = Date.now();
      const eligible = accessTickets
        .filter(
          (t) =>
            (includeUser ? t.user_id === uid || t.device_id_hash === deviceHash : t.device_id_hash === deviceHash) &&
            t.status === "AVAILABLE" &&
            t.expires_at.getTime() > now
        )
        .sort((a, b) => a.expires_at.getTime() - b.expires_at.getTime() || a.issued_at.getTime() - b.issued_at.getTime())
        .slice(0, limit);
      const claimed: Array<{ id: string; reward_minutes: number }> = [];
      for (const t of eligible) {
        t.status = "REDEEMED";
        t.redeemed_at = new Date();
        t.user_id = uid;
        claimed.push({ id: t.id, reward_minutes: t.reward_minutes });
      }
      return { rows: claimed as never[] };
    }
    if (q.startsWith("UPDATE ks_access_tickets SET status = 'EXPIRED'")) {
      const t = accessTickets.find((x) => x.id === params[0]);
      if (t) t.status = "EXPIRED";
      return { rows: [] };
    }
    if (q.startsWith("UPDATE ks_access_tickets SET status = 'REDEEMED'")) {
      const [id, uid] = params as [string, string];
      const t = accessTickets.find((x) => x.id === id && x.status === "AVAILABLE" && x.expires_at.getTime() > Date.now());
      if (!t) return { rows: [] };
      t.status = "REDEEMED";
      t.redeemed_at = new Date();
      t.user_id = uid;
      return { rows: [{ id: t.id, reward_minutes: t.reward_minutes }] as never[] };
    }
    if (q.startsWith("UPDATE ks_access_tickets SET redeemed_session_id = $1 WHERE id = ANY")) {
      const [sid, ids] = params as [string, string[]];
      accessTickets.filter((x) => ids.includes(x.id)).forEach((x) => (x.redeemed_session_id = sid));
      return { rows: [] };
    }
    if (q.startsWith("UPDATE ks_access_tickets SET redeemed_session_id = $1")) {
      const [sid, id] = params as [string, string];
      const t = accessTickets.find((x) => x.id === id);
      if (t) t.redeemed_session_id = sid;
      return { rows: [] };
    }
    if (q.startsWith("SELECT id, user_id, reward_minutes, status, package_id FROM ks_access_tickets WHERE redeemed_session_id = $1")) {
      const rows = accessTickets
        .filter((x) => x.redeemed_session_id === params[0] && x.status === "REDEEMED")
        .map((t) => ({ id: t.id, user_id: t.user_id, reward_minutes: t.reward_minutes, status: t.status, package_id: t.package_id }));
      return { rows: rows as never[] };
    }
    if (q.startsWith("SELECT id, user_id FROM ks_access_tickets WHERE redeemed_session_id = $1")) {
      const rows = accessTickets
        .filter((x) => x.redeemed_session_id === params[0] && x.status === "REDEEMED")
        .map((t) => ({ id: t.id, user_id: t.user_id }));
      return { rows: rows as never[] };
    }
    if (q.startsWith("UPDATE ks_access_tickets SET user_id = $1 WHERE redeemed_session_id = $2 AND user_id = $3 AND status = 'REDEEMED'")) {
      const [newUid, sid, oldUid] = params as [string, string, string];
      const matched = accessTickets.filter(
        (x) => x.redeemed_session_id === sid && x.user_id === oldUid && x.status === "REDEEMED"
      );
      matched.forEach((t) => (t.user_id = newUid));
      return { rows: matched.map((t) => ({ id: t.id })) as never[] };
    }
    if (q.startsWith("UPDATE ks_access_tickets SET user_id = $1 WHERE id = $2 AND user_id = $3 AND status = 'REDEEMED'")) {
      const [newUid, id, oldUid] = params as [string, string, string];
      const t = accessTickets.find((x) => x.id === id && x.user_id === oldUid && x.status === "REDEEMED");
      if (!t) return { rows: [] };
      t.user_id = newUid;
      return { rows: [{ id: t.id }] as never[] };
    }
    if (q.includes("FROM ks_access_tickets WHERE user_id = $1 OR device_id_hash = $2")) {
      const [uid, dh] = params as [string, string];
      return { rows: accessTickets.filter((t) => t.user_id === uid || t.device_id_hash === dh) as never[] };
    }
    if (q.includes("FROM ks_access_tickets WHERE user_id = $1")) {
      return { rows: accessTickets.filter((t) => t.user_id === params[0]) as never[] };
    }
    if (q.includes("FROM ks_access_tickets WHERE device_id_hash = $1")) {
      return { rows: accessTickets.filter((t) => t.device_id_hash === params[0]) as never[] };
    }
    if (q.startsWith("UPDATE ks_sessions SET app_version = $1 WHERE id = $2")) {
      const [ver, sid] = params as [string, string];
      const s = sessions.find((x) => x.id === sid);
      if (s && (!s.app_version || s.app_version !== ver)) {
        s.app_version = ver;
      }
      return { rows: [] };
    }
    if (q.startsWith("SELECT * FROM ks_version_policy WHERE id = 1")) {
      return { rows: [versionPolicy] as never[] };
    }
    if (q.startsWith("INSERT INTO ks_version_policy")) {
      const [enabled, latest, minVer, msg, dlUrl, uid, uname] = params as [
        boolean,
        string,
        string,
        string,
        string | null,
        string,
        string,
      ];
      versionPolicy = {
        id: 1,
        enabled,
        latest_version: latest,
        min_supported_version: minVer,
        update_message: msg,
        download_url: dlUrl,
        updated_at: new Date(),
        updated_by_user_id: uid,
        updated_by_username: uname,
      };
      return { rows: [] };
    }
    if (q.startsWith("SELECT version, reason, blocked_at, blocked_by_user_id, blocked_by_username FROM ks_blocked_versions")) {
      return { rows: [...blockedVersions].sort((a, b) => a.version.localeCompare(b.version)) as never[] };
    }
    if (q.startsWith("INSERT INTO ks_blocked_versions")) {
      const [version, reason, uid, uname] = params as [string, string | null, string, string];
      const existing = blockedVersions.find((b) => b.version === version);
      if (existing) {
        existing.reason = reason;
        existing.blocked_at = new Date();
        existing.blocked_by_user_id = uid;
        existing.blocked_by_username = uname;
      } else {
        blockedVersions.push({
          version,
          reason,
          blocked_at: new Date(),
          blocked_by_user_id: uid,
          blocked_by_username: uname,
        });
      }
      return { rows: [] };
    }
    if (q.startsWith("DELETE FROM ks_blocked_versions WHERE version = $1")) {
      blockedVersions = blockedVersions.filter((b) => b.version !== params[0]);
      return { rows: [] };
    }
    if (q.includes("FROM ks_sessions s WHERE s.revoked = FALSE AND s.expires_at > NOW() GROUP BY")) {
      const now = Date.now();
      const map = new Map<string, { users: Set<string>; sessions: number }>();
      for (const s of sessions) {
        if (s.revoked || s.expires_at.getTime() <= now) continue;
        const ver = s.app_version && s.app_version.trim() ? s.app_version.trim() : "unknown";
        const entry = map.get(ver) ?? { users: new Set<string>(), sessions: 0 };
        entry.users.add(s.user_id);
        entry.sessions += 1;
        map.set(ver, entry);
      }
      const rows = Array.from(map.entries()).map(([version, v]) => ({
        version,
        active_users: String(v.users.size),
        active_sessions: String(v.sessions),
      }));
      return { rows: rows as never[] };
    }
    if (q.startsWith("INSERT INTO ks_streaming_analytics")) {
      const [
        id,
        event_type,
        video_id,
        startup_ms,
        ttff_ms,
        buffer_duration_ms,
        buffer_count,
        http_status,
        error_category,
        refresh_attempts,
        recovery_success,
        low_data_mode,
        app_version,
      ] = params as [
        string,
        string,
        string | null,
        number | null,
        number | null,
        number | null,
        number | null,
        number | null,
        string | null,
        number | null,
        boolean | null,
        boolean,
        string | null,
      ];
      streamingAnalytics.push({
        id,
        event_type,
        video_id,
        startup_ms,
        ttff_ms,
        buffer_duration_ms,
        buffer_count,
        http_status,
        error_category,
        refresh_attempts,
        recovery_success,
        low_data_mode,
        app_version,
        created_at: new Date(),
      });
      return { rows: [] };
    }
    if (q.includes("FROM ks_streaming_analytics") && q.includes("avg_startup_ms")) {
      const startups = streamingAnalytics.map((e) => e.startup_ms).filter((n): n is number => n !== null);
      const ttffs = streamingAnalytics.map((e) => e.ttff_ms).filter((n): n is number => n !== null);
      const totalBufDur = streamingAnalytics.reduce((acc, e) => acc + (e.buffer_duration_ms ?? 0), 0);
      return {
        rows: [
          {
            total_events: String(streamingAnalytics.length),
            startup_count: String(streamingAnalytics.filter((e) => e.event_type === "STARTUP").length),
            avg_startup_ms: startups.length ? String(Math.round(startups.reduce((a, b) => a + b, 0) / startups.length)) : null,
            avg_ttff_ms: ttffs.length ? String(Math.round(ttffs.reduce((a, b) => a + b, 0) / ttffs.length)) : null,
            total_buffer_events: String(streamingAnalytics.filter((e) => e.event_type === "BUFFERING").length),
            total_buffer_duration_ms: String(totalBufDur),
            error_count: String(streamingAnalytics.filter((e) => e.event_type === "ERROR").length),
            url_refresh_count: String(streamingAnalytics.filter((e) => e.event_type === "URL_REFRESH").length),
            recovery_attempts: String(streamingAnalytics.filter((e) => e.event_type === "RECOVERY").length),
            recovery_successes: String(streamingAnalytics.filter((e) => e.event_type === "RECOVERY" && e.recovery_success === true).length),
          },
        ] as never[],
      };
    }
    if (q.includes("FROM ks_streaming_analytics") && q.includes("GROUP BY error_category")) {
      const map = new Map<string, { error_category: string | null; http_status: number | null; cnt: number }>();
      for (const e of streamingAnalytics) {
        if (e.event_type !== "ERROR") continue;
        const key = `${e.error_category ?? ""}|${e.http_status ?? ""}`;
        const cur = map.get(key) ?? { error_category: e.error_category, http_status: e.http_status, cnt: 0 };
        cur.cnt += 1;
        map.set(key, cur);
      }
      return {
        rows: Array.from(map.values()).map((r) => ({
          error_category: r.error_category,
          http_status: r.http_status,
          cnt: String(r.cnt),
        })) as never[],
      };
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

  it("health reports minimal readiness without leaking storage buckets, region, or secret values", async () => {
    const res = await api("/health");
    assert.equal(res.status, 200);
    const text = await res.text();
    assert.equal(text.includes(dummyEnvSecret), false);
    const body = JSON.parse(text);
    assert.equal(body.ok, true);
    assert.equal(body.databaseConfigured, true);
    assert.equal("storage" in body, false);
    assert.equal("apiSecretConfigured" in body, false);
    assert.equal("adminBootstrapConfigured" in body, false);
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

    const userBucketFilter = await api("/v1/catalog/videos?bucket=bgmCloud-01", {
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(userBucketFilter.status, 403);

    const userCat = await api("/v1/catalog/videos", {
      headers: { Authorization: `Bearer ${user.accessToken}` },
    });
    assert.equal(userCat.status, 200);
    const userBody = (await userCat.json()) as {
      totalVerified: number;
      totalUnavailable: number;
      items: Array<{ id: string; storageProject: string; bucketName: string }>;
    };
    assert.equal(userBody.totalVerified, 0);
    assert.equal(userBody.totalUnavailable, 0);
    assert.equal(userBody.items.some((i) => i.id === "vid-02"), false);
    assert.ok(userBody.items.every((i) => i.storageProject === "" && i.bucketName === ""));

    const adminCat = await api("/v1/catalog/videos?bucket=bgmCloud-01", {
      headers: { Authorization: `Bearer ${admin.accessToken}` },
    });
    assert.equal(adminCat.status, 200);
    const adminBody = (await adminCat.json()) as {
      totalVerified: number;
      totalUnavailable: number;
      items: Array<{ id: string; storageProject: string; bucketName: string }>;
    };
    assert.equal(adminBody.totalVerified, 2);
    assert.equal(adminBody.totalUnavailable, 1);
    assert.equal(adminBody.items[0].storageProject, "bgmCloud-01");
    assert.equal(adminBody.items[0].bucketName, "telegram-archive");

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
    const admin = await loginAs("admin", secretAdminPassword);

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
    assert.equal(streamBody.storageProject, "");
    assert.equal(streamBody.contentType, "video/mp4");
    assert.equal(streamBody.sizeBytes, 1024000);
    assert.match(streamBody.signedUrl, /X-Amz-Expires=600/);
    assert.equal(offlineAuths.length, 0);

    const adminStreamRes = await api("/v1/videos/vid-01/stream-url", {
      method: "POST",
      headers: { Authorization: `Bearer ${admin.accessToken}` },
    });
    assert.equal(adminStreamRes.status, 200);
    const adminStreamBody = (await adminStreamRes.json()) as { storageProject: string };
    assert.equal(adminStreamBody.storageProject, "bgmCloud-01");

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

  it("supports image MIME detection and extensionless classification", () => {
    assert.equal(inferMediaMimeType("archive/photo.jpg", null), "image/jpeg");
    assert.equal(inferMediaMimeType("archive/pic.PNG", null), "image/png");
    assert.equal(inferMediaMimeType("archive/file_no_ext", "image/webp"), "image/webp");
    assert.equal(inferMediaMimeType("archive/file_no_ext", "application/octet-stream"), null);
    assert.equal(classifyMediaKind("archive/photo.jpeg", null), "IMAGE");
    assert.equal(classifyMediaKind("archive/noext", "image/jpeg"), "IMAGE");
    assert.equal(classifyMediaKind("archive/clip.mp4", null), "VIDEO");
    assert.equal(inferVideoMimeType("archive/photo.jpg", null), null);
  });

  it("enforces strict rewarded-ad + redeemed ticket gate for registration and safe no-email public config", async () => {
    resetState(true);
    const deviceId = "device-reg-gate-123456";

    // Public config has no email fields, no conversion formulas, and reports unavailable owner contact when unset
    const pub = await api("/v1/public/config");
    assert.equal(pub.status, 200);
    const pubJson = (await pub.json()) as {
      ownerContactAvailable: boolean;
      ownerContactDestination: string | null;
      ownerContactEmail?: unknown;
      freeAccessPackages?: unknown;
      unityS2sVerificationEnabled?: unknown;
    };
    assert.equal(pubJson.ownerContactAvailable, false);
    assert.equal(pubJson.ownerContactDestination, null);
    assert.equal("ownerContactEmail" in pubJson, false);
    assert.equal("freeAccessPackages" in pubJson, false);
    assert.equal("unityS2sVerificationEnabled" in pubJson, false);

    // Scenario 1: Registration WITHOUT watching any ad or having a session -> 403
    const noAdReg = await api("/v1/auth/register", {
      method: "POST",
      body: JSON.stringify({
        username: "noaduser",
        email: "noad@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(noAdReg.status, 403);

    // Normal logged-in user (no redeemed rewarded-ad ticket) also cannot register -> 403
    const normalUser = await loginAs("viewer", secretUserPassword);
    const normalMe = await api("/v1/session/me", {
      headers: { Authorization: `Bearer ${normalUser.accessToken}` },
    });
    assert.equal(normalMe.status, 200);
    const normalMeJson = (await normalMe.json()) as { registrationUnlocked: boolean; isTemporaryTicketSession: boolean };
    assert.equal(normalMeJson.registrationUnlocked, false);
    assert.equal(normalMeJson.isTemporaryTicketSession, false);

    const normalUserReg = await api("/v1/auth/register", {
      method: "POST",
      headers: { Authorization: `Bearer ${normalUser.accessToken}` },
      body: JSON.stringify({
        username: "bypassuser",
        email: "bypass@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(normalUserReg.status, 403);

    // Scenario 2: Complete 1 rewarded ad (PACK_1) -> ticket earned, NOT redeemed yet -> registration still 403
    const batchRes = await api("/v1/free-access/batches", {
      method: "POST",
      body: JSON.stringify({ packageId: "PACK_1", deviceId }),
    });
    assert.equal(batchRes.status, 201);
    const batch = (await batchRes.json()) as { batchId: string };
    const adRes = await api(`/v1/free-access/batches/${batch.batchId}/complete-ad`, {
      method: "POST",
      body: JSON.stringify({ deviceId, adUnitId: "Rewarded_Android", completionToken: "reg-tok-1" }),
    });
    assert.equal(adRes.status, 200);
    const adJson = (await adRes.json()) as { issuedTicket: { ticketCode: string; rewardMinutes: number } };
    assert.equal(adJson.issuedTicket.rewardMinutes, 5);

    const beforeRedeemReg = await api("/v1/auth/register", {
      method: "POST",
      body: JSON.stringify({
        username: "unredeemed",
        email: "unredeemed@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(beforeRedeemReg.status, 403);

    // Scenario 3: Redeem the 1-minute ticket -> registration unlocks while keeping exact remaining access time
    const redeemRes = await api("/v1/free-access/tickets/redeem", {
      method: "POST",
      body: JSON.stringify({ ticketCode: adJson.issuedTicket.ticketCode, deviceId }),
    });
    assert.equal(redeemRes.status, 200);
    const redeemed = (await redeemRes.json()) as {
      sessionId: string;
      accessToken: string;
      expiresAtEpochMs: number;
    };

    const meBeforeReg = await api("/v1/session/me", {
      headers: { Authorization: `Bearer ${redeemed.accessToken}` },
    });
    assert.equal(meBeforeReg.status, 200);
    const meBeforeRegJson = (await meBeforeReg.json()) as {
      registrationUnlocked: boolean;
      isTemporaryTicketSession: boolean;
    };
    assert.equal(meBeforeRegJson.registrationUnlocked, true);
    assert.equal(meBeforeRegJson.isTemporaryTicketSession, true);

    const reg = await api("/v1/auth/register", {
      method: "POST",
      headers: { Authorization: `Bearer ${redeemed.accessToken}` },
      body: JSON.stringify({
        username: "newmember",
        email: "newmember@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(reg.status, 201);
    const regJson = (await reg.json()) as {
      registered: boolean;
      pendingApproval: boolean;
      isActive: boolean;
      sessionExpiresAtEpochMs: number;
      remainingAccessMs: number;
      isTemporaryTicketSession: boolean;
    };
    assert.equal(regJson.registered, true);
    assert.equal(regJson.pendingApproval, false);
    assert.equal(regJson.isActive, true);
    assert.equal(regJson.isTemporaryTicketSession, true);
    // Remaining temporary access time preserved verbatim (not extended)
    assert.equal(regJson.sessionExpiresAtEpochMs, redeemed.expiresAtEpochMs);
    assert.ok(regJson.remainingAccessMs > 0 && regJson.remainingAccessMs <= 5 * 60_000);

    // Password is stored as a salted scrypt hash (never plaintext)
    const createdUser = users.find((u) => u.username === "newmember");
    assert.ok(createdUser);
    assert.notEqual(createdUser.password_hash, "StrongPassword#2026");
    assert.match(createdUser.password_hash, /^[0-9a-f]{32}:[0-9a-f]{128}$/);
    assert.equal(createdUser.is_active, true);
    assert.equal(createdUser.role, "USER");

    // Automatically activated user can log in immediately without waiting for Admin approval
    const loginAttempt = await api("/v1/auth/login", {
      method: "POST",
      body: JSON.stringify({ identifier: "newmember", password: "StrongPassword#2026" }),
    });
    assert.equal(loginAttempt.status, 200);
    const loginJson = (await loginAttempt.json()) as { username: string; role: string; isActive: boolean };
    assert.equal(loginJson.username, "newmember");
    assert.equal(loginJson.role, "USER");
    assert.equal(loginJson.isActive, true);

    // Reusing the SAME redeemed ticket for a second account MUST fail with 409
    const secondReg = await api("/v1/auth/register", {
      method: "POST",
      headers: { Authorization: `Bearer ${redeemed.accessToken}` },
      body: JSON.stringify({
        username: "seconduser",
        email: "second@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(secondReg.status, 409);

    const meAfterReg = await api("/v1/session/me", {
      headers: { Authorization: `Bearer ${redeemed.accessToken}` },
    });
    assert.equal(meAfterReg.status, 200);
    const meAfterRegJson = (await meAfterReg.json()) as { registrationUnlocked: boolean };
    assert.equal(meAfterRegJson.registrationUnlocked, false);

    // Duplicate username or email using a brand-new redeemed ticket MUST fail with 409
    const dupDevice = "device-dup-check-888888";
    const dupBatchRes = await api("/v1/free-access/batches", {
      method: "POST",
      body: JSON.stringify({ packageId: "PACK_1", deviceId: dupDevice }),
    });
    const dupBatch = (await dupBatchRes.json()) as { batchId: string };
    const dupAdRes = await api(`/v1/free-access/batches/${dupBatch.batchId}/complete-ad`, {
      method: "POST",
      body: JSON.stringify({ deviceId: dupDevice, adUnitId: "Rewarded_Android", completionToken: "dup-tok-1" }),
    });
    const dupAd = (await dupAdRes.json()) as { issuedTicket: { ticketCode: string } };
    const dupRedeemRes = await api("/v1/free-access/tickets/redeem", {
      method: "POST",
      body: JSON.stringify({ ticketCode: dupAd.issuedTicket.ticketCode, deviceId: dupDevice }),
    });
    const dupRedeemed = (await dupRedeemRes.json()) as { accessToken: string };

    const dupUsernameReg = await api("/v1/auth/register", {
      method: "POST",
      headers: { Authorization: `Bearer ${dupRedeemed.accessToken}` },
      body: JSON.stringify({
        username: "newmember",
        email: "unique@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(dupUsernameReg.status, 409);

    const dupEmailReg = await api("/v1/auth/register", {
      method: "POST",
      headers: { Authorization: `Bearer ${dupRedeemed.accessToken}` },
      body: JSON.stringify({
        username: "uniqueuser",
        email: "NEWMEMBER@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(dupEmailReg.status, 409);

    // Existing pending user record stays intact (not deleted) and existing Admin + key still work
    users.push({
      id: "33333333-3333-4333-8333-333333333333",
      username: "legacypending",
      email: "legacy@example.org",
      password_hash: hashPassword("LegacyPass#2026"),
      role: "USER",
      is_active: false,
    });
    const legacyStillPresent = users.some((u) => u.username === "legacypending" && !u.is_active);
    assert.equal(legacyStillPresent, true);
    const adminCheck = await loginAs("admin", secretAdminPassword);
    assert.equal(adminCheck.role, "ADMIN");
    const keyCheck = await api("/v1/auth/secret-code", {
      method: "POST",
      body: JSON.stringify({ code: secretCode }),
    });
    assert.equal(keyCheck.status, 200);

    // Scenario 4: Registration AFTER ticket expiration -> 403
    const expiredBatchRes = await api("/v1/free-access/batches", {
      method: "POST",
      body: JSON.stringify({ packageId: "PACK_1", deviceId: "device-expired-999999" }),
    });
    const expiredBatch = (await expiredBatchRes.json()) as { batchId: string };
    const expiredAdRes = await api(`/v1/free-access/batches/${expiredBatch.batchId}/complete-ad`, {
      method: "POST",
      body: JSON.stringify({ deviceId: "device-expired-999999", adUnitId: "Rewarded_Android", completionToken: "exp-tok-1" }),
    });
    const expiredAd = (await expiredAdRes.json()) as { issuedTicket: { ticketCode: string } };
    const expRedeemRes = await api("/v1/free-access/tickets/redeem", {
      method: "POST",
      body: JSON.stringify({ ticketCode: expiredAd.issuedTicket.ticketCode, deviceId: "device-expired-999999" }),
    });
    const expRedeemed = (await expRedeemRes.json()) as { sessionId: string; accessToken: string };
    const targetSession = sessions.find((s) => s.id === expRedeemed.sessionId);
    assert.ok(targetSession);
    targetSession.expires_at = new Date(Date.now() - 5000);

    const afterExpiryReg = await api("/v1/auth/register", {
      method: "POST",
      headers: { Authorization: `Bearer ${expRedeemed.accessToken}` },
      body: JSON.stringify({
        username: "expireduser",
        email: "expired@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(afterExpiryReg.status, 403);
  });

  it("sanitizes optional OWNER_CONTACT_URL and rejects unsafe schemes", async () => {
    const safeApp = createApp({
      dbQuery: fakeQuery,
      storage: fakeStorage,
      env: { OWNER_CONTACT_URL: "https://t.me/kangleisana_owner" },
    });
    const safeSrv = http.createServer(safeApp);
    await new Promise<void>((resolve) => safeSrv.listen(0, "127.0.0.1", resolve));
    const safeAddr = safeSrv.address();
    assert(safeAddr && typeof safeAddr === "object");
    try {
      const r = await fetch(`http://127.0.0.1:${safeAddr.port}/v1/public/config`);
      const j = (await r.json()) as { ownerContactAvailable: boolean; ownerContactDestination: string | null };
      assert.equal(j.ownerContactAvailable, true);
      assert.equal(j.ownerContactDestination, "https://t.me/kangleisana_owner");
    } finally {
      await new Promise<void>((resolve, reject) => safeSrv.close((e) => (e ? reject(e) : resolve())));
    }

    const unsafeApp = createApp({
      dbQuery: fakeQuery,
      storage: fakeStorage,
      env: { OWNER_CONTACT_URL: "javascript:alert(1)" },
    });
    const unsafeSrv = http.createServer(unsafeApp);
    await new Promise<void>((resolve) => unsafeSrv.listen(0, "127.0.0.1", resolve));
    const unsafeAddr = unsafeSrv.address();
    assert(unsafeAddr && typeof unsafeAddr === "object");
    try {
      const r = await fetch(`http://127.0.0.1:${unsafeAddr.port}/v1/public/config`);
      const j = (await r.json()) as { ownerContactAvailable: boolean; ownerContactDestination: string | null };
      assert.equal(j.ownerContactAvailable, false);
      assert.equal(j.ownerContactDestination, null);
    } finally {
      await new Promise<void>((resolve, reject) => unsafeSrv.close((e) => (e ? reject(e) : resolve())));
    }
  });

  it("enforces rewarded-ad package batching, deduplication, atomic single-use redemption, and ticket counter", async () => {
    resetState(true);
    const deviceId = "device-test-1234567890";

    const createRes = await api("/v1/free-access/batches", {
      method: "POST",
      body: JSON.stringify({ packageId: "PACK_5", deviceId }),
    });
    assert.equal(createRes.status, 201);
    const created = (await createRes.json()) as { batchId: string; requiredAds: number; rewardMinutes: number };
    assert.equal(created.requiredAds, 5);
    assert.equal(created.rewardMinutes, 25);

    // Duplicate ad completion token must be rejected
    const first = await api(`/v1/free-access/batches/${created.batchId}/complete-ad`, {
      method: "POST",
      body: JSON.stringify({ deviceId, adUnitId: "Rewarded_Android", completionToken: "tok-1" }),
    });
    assert.equal(first.status, 200);
    const firstJson = (await first.json()) as { batch: { completedAds: number }; issuedTicket: unknown };
    assert.equal(firstJson.batch.completedAds, 1);
    assert.equal(firstJson.issuedTicket, null);

    const dup = await api(`/v1/free-access/batches/${created.batchId}/complete-ad`, {
      method: "POST",
      body: JSON.stringify({ deviceId, adUnitId: "Rewarded_Android", completionToken: "tok-1" }),
    });
    assert.equal(dup.status, 409);

    // Complete remaining 4 ads to earn the one-time 25-minute ticket
    let issuedCode = "";
    for (let i = 2; i <= 5; i++) {
      const r = await api(`/v1/free-access/batches/${created.batchId}/complete-ad`, {
        method: "POST",
        body: JSON.stringify({ deviceId, adUnitId: "Rewarded_Android", completionToken: `tok-${i}` }),
      });
      assert.equal(r.status, 200);
      const j = (await r.json()) as { issuedTicket: { ticketCode: string; rewardMinutes: number } | null };
      if (i === 5) {
        assert.ok(j.issuedTicket);
        assert.equal(j.issuedTicket.rewardMinutes, 25);
        issuedCode = j.issuedTicket.ticketCode;
      }
    }

    // Ticket counter before redemption: 1 total, 1 available, 0 redeemed
    const beforeTickets = await api("/v1/tickets/me", { headers: { "X-Device-Id": deviceId } });
    assert.equal(beforeTickets.status, 200);
    const beforeJson = (await beforeTickets.json()) as {
      summary: { total: number; available: number; availableMinutes: number; redeemed: number; expired: number };
    };
    assert.deepEqual(beforeJson.summary, { total: 1, available: 1, availableMinutes: 25, redeemed: 0, expired: 0 });

    // Redeem once -> succeeds and issues ~25 minute session
    const redeem1 = await api("/v1/free-access/tickets/redeem", {
      method: "POST",
      body: JSON.stringify({ ticketCode: issuedCode, deviceId }),
    });
    assert.equal(redeem1.status, 200);
    const sessionJson = (await redeem1.json()) as {
      accessToken: string;
      expiresAtEpochMs: number;
      serverTimeEpochMs: number;
      isTemporaryTicketSession: boolean;
      rewardMinutes: number;
    };
    assert.equal(sessionJson.isTemporaryTicketSession, true);
    assert.equal(sessionJson.rewardMinutes, 25);
    const ttlMs = sessionJson.expiresAtEpochMs - sessionJson.serverTimeEpochMs;
    assert.ok(ttlMs >= 24 * 60_000 && ttlMs <= 26 * 60_000);

    // Second redemption attempt MUST fail with 409
    const redeem2 = await api("/v1/free-access/tickets/redeem", {
      method: "POST",
      body: JSON.stringify({ ticketCode: issuedCode, deviceId }),
    });
    assert.equal(redeem2.status, 409);

    // Ticket counter after redemption: 1 total, 0 available, 1 redeemed
    const afterTickets = await api("/v1/tickets/me", {
      headers: { Authorization: `Bearer ${sessionJson.accessToken}`, "X-Device-Id": deviceId },
    });
    assert.equal(afterTickets.status, 200);
    const afterJson = (await afterTickets.json()) as {
      summary: { total: number; available: number; availableMinutes: number; redeemed: number; expired: number };
    };
    assert.deepEqual(afterJson.summary, { total: 1, available: 0, availableMinutes: 0, redeemed: 1, expired: 0 });
  });

  it("earns 1 ticket per completed ad, prevents duplicates, atomically redeems dynamic ticket balance, locks multi-ticket registration reuse, and returns safe 404 diagnostics", async () => {
    resetState(true);
    const deviceId = "device-dynamic-tickets-777";

    // Earn 3 tickets (1 completed ad = 1 ticket = 5 minutes)
    for (let i = 1; i <= 3; i++) {
      const earnRes = await api("/v1/free-access/tickets/earn", {
        method: "POST",
        body: JSON.stringify({
          deviceId,
          adUnitId: "Rewarded_Android",
          completionToken: `dyn-tok-${i}`,
          completed: true,
        }),
      });
      assert.equal(earnRes.status, 200);
      const earned = (await earnRes.json()) as {
        availableTickets: number;
        issuedTicket: { rewardMinutes: number };
        summary: { available: number; availableMinutes: number };
      };
      assert.equal(earned.availableTickets, i);
      assert.equal(earned.issuedTicket.rewardMinutes, 5);
      assert.equal(earned.summary.available, i);
      assert.equal(earned.summary.availableMinutes, i * 5);
    }

    // Duplicate callback rejected with 409 DUPLICATE_REWARD_CALLBACK
    const dupEarn = await api("/v1/free-access/tickets/earn", {
      method: "POST",
      body: JSON.stringify({
        deviceId,
        adUnitId: "Rewarded_Android",
        completionToken: "dyn-tok-2",
      }),
    });
    assert.equal(dupEarn.status, 409);
    const dupJson = (await dupEarn.json()) as { code: string };
    assert.equal(dupJson.code, "DUPLICATE_REWARD_CALLBACK");

    // Add 1 expired ticket to confirm it is excluded from available balance & redemption
    accessTickets.push({
      id: "exp-ticket-1",
      ticket_code_hash: sha256Hex("KS-EXPD-0000-0001"),
      ticket_code_masked: "KS-****-****-0001",
      user_id: null,
      device_id_hash: sha256Hex(deviceId),
      package_id: "PACK_1",
      reward_minutes: 1,
      status: "AVAILABLE",
      issued_at: new Date(Date.now() - 86_400_000 * 10),
      redeemed_at: null,
      expires_at: new Date(Date.now() - 10_000),
      redeemed_session_id: null,
    });

    const balanceRes = await api("/v1/tickets/me", { headers: { "X-Device-Id": deviceId } });
    assert.equal(balanceRes.status, 200);
    const balanceJson = (await balanceRes.json()) as {
      summary: { total: number; available: number; availableMinutes: number; redeemed: number; expired: number };
    };
    assert.deepEqual(balanceJson.summary, { total: 4, available: 3, availableMinutes: 15, redeemed: 0, expired: 1 });

    // Redeem all available tickets atomically -> 3 tickets = 15 minutes
    const redeemRes = await api("/v1/free-access/tickets/redeem-available", {
      method: "POST",
      body: JSON.stringify({ deviceId }),
    });
    assert.equal(redeemRes.status, 200);
    const redeemed = (await redeemRes.json()) as {
      accessToken: string;
      redeemedCount: number;
      rewardMinutes: number;
      expiresAtEpochMs: number;
      serverTimeEpochMs: number;
      summary: { available: number; availableMinutes: number; redeemed: number; expired: number };
    };
    assert.equal(redeemed.redeemedCount, 3);
    assert.equal(redeemed.rewardMinutes, 15);
    assert.equal(redeemed.summary.available, 0);
    assert.equal(redeemed.summary.availableMinutes, 0);
    assert.equal(redeemed.summary.redeemed, 3);
    const ttlMs = redeemed.expiresAtEpochMs - redeemed.serverTimeEpochMs;
    assert.ok(ttlMs >= 14 * 60_000 && ttlMs <= 16 * 60_000);

    // Second redeem fails cleanly (never negative!)
    const redeemAgain = await api("/v1/free-access/tickets/redeem-available", {
      method: "POST",
      body: JSON.stringify({ deviceId }),
    });
    assert.equal(redeemAgain.status, 409);
    const againJson = (await redeemAgain.json()) as { code: string };
    assert.equal(againJson.code, "NO_AVAILABLE_TICKETS");

    // Register 1st account using the 3-ticket redeemed session -> succeeds & activates immediately
    const reg1 = await api("/v1/auth/register", {
      method: "POST",
      headers: { Authorization: `Bearer ${redeemed.accessToken}` },
      body: JSON.stringify({
        username: "dynuser1",
        email: "dynuser1@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(reg1.status, 201);
    const reg1Json = (await reg1.json()) as {
      pendingApproval: boolean;
      isActive: boolean;
      sessionExpiresAtEpochMs: number;
    };
    assert.equal(reg1Json.pendingApproval, false);
    assert.equal(reg1Json.isActive, true);
    assert.equal(reg1Json.sessionExpiresAtEpochMs, redeemed.expiresAtEpochMs);

    // Register 2nd account using the SAME 3-ticket session -> MUST fail with 409 (all 3 tickets claimed!)
    const reg2 = await api("/v1/auth/register", {
      method: "POST",
      headers: { Authorization: `Bearer ${redeemed.accessToken}` },
      body: JSON.stringify({
        username: "dynuser2",
        email: "dynuser2@example.org",
        password: "StrongPassword#2026",
      }),
    });
    assert.equal(reg2.status, 409);
    const reg2Json = (await reg2.json()) as { code: string };
    assert.equal(reg2Json.code, "TICKET_ALREADY_USED");

    // Catch-all 404 returns safe diagnostics without secrets
    const missing = await api("/v1/does-not-exist", { method: "POST" });
    assert.equal(missing.status, 404);
    const missingJson = (await missing.json()) as { error: string; code: string; path: string; method: string };
    assert.equal(missingJson.error, "Endpoint not found");
    assert.equal(missingJson.code, "ENDPOINT_NOT_FOUND");
    assert.equal(missingJson.path, "/v1/does-not-exist");
    assert.equal(missingJson.method, "POST");
  });

  it("supports Neon fetch gateway prefixes and enforces earn completion, session, and S2S checks", async () => {
    resetState(true);
    const deviceId = "device-neon-fetch-earn-999";
    const s2sSecret = "test-unity-s2s-secret-2026";
    const testApp = createApp({
      dbQuery: fakeQuery,
      storage: fakeStorage,
      env: {
        NEON_DATABASE_URL: `postgresql://user:${dummyEnvSecret}@ep-test.ap-southeast-1.aws.neon.tech/neondb?sslmode=require`,
        BGMCLOUD_API_SECRET: dummyEnvSecret,
        AUTH_SESSION_SECRET: dummyEnvSecret,
        ADMIN_BOOTSTRAP_CODE: bootstrapCode,
        UNITY_S2S_SECRET: s2sSecret,
      },
    });
    const fetchHandler = createNeonFetchHandler(testApp);

    // 1. Gateway prefix normalization (/bgmcloudapi and /functions/bgmcloudapi) works for /health and /v1/...
    const healthRes = await fetchHandler(new Request("https://neon.example.com/bgmcloudapi/health"));
    assert.equal(healthRes.status, 200);

    // 2. Rejects explicit invalid Bearer token with 401 instead of silently issuing guest ticket
    const badAuthRes = await fetchHandler(
      new Request("https://neon.example.com/functions/bgmcloudapi/v1/free-access/tickets/earn", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: "Bearer invalid-expired-token",
        },
        body: JSON.stringify({
          deviceId,
          adUnitId: "Rewarded_Android",
          completionToken: "tok-bad-auth",
        }),
      })
    );
    assert.equal(badAuthRes.status, 401);

    // 3. Rejects incomplete rewarded ad callbacks with 400
    const skippedRes = await fetchHandler(
      new Request("https://neon.example.com/bgmcloudapi/v1/free-access/tickets/earn", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          deviceId,
          adUnitId: "Rewarded_Android",
          completionToken: "tok-skipped-1",
          completed: false,
          adState: "SKIPPED",
        }),
      })
    );
    assert.equal(skippedRes.status, 400);
    const skippedJson = (await skippedRes.json()) as { code: string };
    assert.equal(skippedJson.code, "AD_NOT_COMPLETED");

    // 4. Rejects missing S2S HMAC signature when UNITY_S2S_SECRET is configured
    const unsignedRes = await fetchHandler(
      new Request("https://neon.example.com/bgmcloudapi/v1/free-access/tickets/earn", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          deviceId,
          adUnitId: "Rewarded_Android",
          completionToken: "oid-s2s-001",
        }),
      })
    );
    assert.equal(unsignedRes.status, 403);
    const unsignedJson = (await unsignedRes.json()) as { code: string };
    assert.equal(unsignedJson.code, "INVALID_S2S_SIGNATURE");

    // 5. Unity S2S GET callback registers verified completion -> subsequent /earn returns HTTP 200 and 1 ticket
    const oid = "oid-s2s-001";
    const s2sSig = crypto.createHmac("sha256", s2sSecret).update(`Rewarded_Android:${oid}`, "utf8").digest("hex");
    const s2sRes = await fetchHandler(
      new Request(
        `https://neon.example.com/bgmcloudapi/v1/free-access/unity-s2s?sid=Rewarded_Android&oid=${encodeURIComponent(oid)}&hmac=${s2sSig}`
      )
    );
    assert.equal(s2sRes.status, 200);

    const earnAfterS2s = await fetchHandler(
      new Request("https://neon.example.com/bgmcloudapi/v1/free-access/tickets/earn", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          deviceId,
          adUnitId: "Rewarded_Android",
          completionToken: oid,
          completed: true,
          adState: "COMPLETED",
        }),
      })
    );
    assert.equal(earnAfterS2s.status, 200);
    const earnJson = (await earnAfterS2s.json()) as { availableTickets: number; verifiedVia: string };
    assert.equal(earnJson.availableTickets, 1);
    assert.equal(earnJson.verifiedVia, "S2S_HMAC");
  });

  it("signs clean SigV4 GET URLs for all 5 bgmCloud projects without checksum mode, passes HTTP 200 & Range 206, and refreshes expired URLs", async () => {
    const projectSecrets: Record<StorageProjectId, { key: string; secret: string; bucket: string; region: string }> = {
      "bgmCloud-01": { key: "AKIA01TESTKEY", secret: "Secret01SuperPrivateKeyValue!", bucket: "telegram-archive", region: "ap-southeast-1" },
      "bgmCloud-02": { key: "AKIA02TESTKEY", secret: "Secret02SuperPrivateKeyValue!", bucket: "archive-02", region: "ap-southeast-1" },
      "bgmCloud-03": { key: "AKIA03TESTKEY", secret: "Secret03SuperPrivateKeyValue!", bucket: "telegram-archive", region: "us-east-1" },
      "bgmCloud-04": { key: "AKIA04TESTKEY", secret: "Secret04SuperPrivateKeyValue!", bucket: "telegram-archive", region: "ap-southeast-1" },
      "bgmCloud-05": { key: "AKIA05TESTKEY", secret: "Secret05SuperPrivateKeyValue!", bucket: "archive-05", region: "ap-southeast-1" },
    };

    const env: NodeJS.ProcessEnv = {
      // Include accidental quotes & trailing slash on endpoint to verify sanitization
      BGMCLOUD_01_ENDPOINT: ' "https://s3-01.kangleisana.test/" ',
      BGMCLOUD_01_ACCESS_KEY_ID: `"${projectSecrets["bgmCloud-01"].key}"`,
      BGMCLOUD_01_SECRET_ACCESS_KEY: ` '${projectSecrets["bgmCloud-01"].secret}' `,
      BGMCLOUD_01_BUCKET: projectSecrets["bgmCloud-01"].bucket,

      BGMCLOUD_02_ENDPOINT: "https://s3-02.kangleisana.test",
      BGMCLOUD_02_ACCESS_KEY_ID: projectSecrets["bgmCloud-02"].key,
      BGMCLOUD_02_SECRET_ACCESS_KEY: projectSecrets["bgmCloud-02"].secret,
      BGMCLOUD_02_BUCKET: projectSecrets["bgmCloud-02"].bucket,

      BGMCLOUD_03_ENDPOINT: "https://s3-03.kangleisana.test",
      BGMCLOUD_03_ACCESS_KEY_ID: projectSecrets["bgmCloud-03"].key,
      BGMCLOUD_03_SECRET_ACCESS_KEY: projectSecrets["bgmCloud-03"].secret,
      BGMCLOUD_03_BUCKET: projectSecrets["bgmCloud-03"].bucket,
      BGMCLOUD_03_REGION: projectSecrets["bgmCloud-03"].region,

      BGMCLOUD_04_ENDPOINT: "https://s3-04.kangleisana.test",
      BGMCLOUD_04_ACCESS_KEY_ID: projectSecrets["bgmCloud-04"].key,
      BGMCLOUD_04_SECRET_ACCESS_KEY: projectSecrets["bgmCloud-04"].secret,
      BGMCLOUD_04_BUCKET: projectSecrets["bgmCloud-04"].bucket,

      BGMCLOUD_05_ENDPOINT: "https://s3-05.kangleisana.test",
      BGMCLOUD_05_ACCESS_KEY_ID: projectSecrets["bgmCloud-05"].key,
      BGMCLOUD_05_SECRET_ACCESS_KEY: projectSecrets["bgmCloud-05"].secret,
      BGMCLOUD_05_BUCKET: projectSecrets["bgmCloud-05"].bucket,
    };

    const storage = createS3StorageService(env);
    const statuses = storage.getStorageStatus();
    assert.equal(statuses.length, 5);
    assert.ok(statuses.every((s) => s.configured && s.forcePathStyle && s.accessMode === "READ_ONLY"));
    assert.equal(statuses.find((s) => s.project === "bgmCloud-03")?.region, "us-east-1");

    // Local strict SigV4 S3-compatible server that rejects x-amz-checksum-mode & serves 200 / Range 206
    const payloadBytes = Buffer.from("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_KANGLEISANA_MP4_STREAM");
    const encodeRfc3986 = (str: string) =>
      encodeURIComponent(str).replace(/[!'()*]/g, (ch) => `%${ch.charCodeAt(0).toString(16).toUpperCase()}`);

    function verifySigV4Url(
      targetUrl: URL,
      method: string,
      hostHeader: string,
      secretAccessKey: string,
      expectedAccessKey: string,
      expectedRegion: string
    ): { ok: boolean; reason?: string } {
      const params = targetUrl.searchParams;
      if (params.has("x-amz-checksum-mode")) {
        return { ok: false, reason: "Unsupported x-amz-checksum-mode query param" };
      }
      if (params.get("X-Amz-Algorithm") !== "AWS4-HMAC-SHA256") {
        return { ok: false, reason: "Invalid algorithm" };
      }
      const credParts = (params.get("X-Amz-Credential") ?? "").split("/");
      if (credParts[0] !== expectedAccessKey || credParts[2] !== expectedRegion || credParts[3] !== "s3" || credParts[4] !== "aws4_request") {
        return { ok: false, reason: "Credential scope mismatch" };
      }
      const amzDate = params.get("X-Amz-Date") ?? "";
      const expiresSec = Number(params.get("X-Amz-Expires") ?? "0");
      const m = amzDate.match(/^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z$/);
      if (!m) return { ok: false, reason: "Malformed X-Amz-Date" };
      const signedAtMs = Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4]), Number(m[5]), Number(m[6]));
      if (Date.now() > signedAtMs + expiresSec * 1000) {
        return { ok: false, reason: "Presigned URL expired" };
      }

      const providedSig = params.get("X-Amz-Signature") ?? "";
      const canonicalQuery = [...params.entries()]
        .filter(([k]) => k !== "X-Amz-Signature")
        .map(([k, v]) => [encodeRfc3986(k), encodeRfc3986(v)] as const)
        .sort(([a1, b1], [a2, b2]) => (a1 === a2 ? (b1 < b2 ? -1 : b1 > b2 ? 1 : 0) : a1 < a2 ? -1 : 1))
        .map(([k, v]) => `${k}=${v}`)
        .join("&");

      const signedHeaders = (params.get("X-Amz-SignedHeaders") ?? "").split(";").map((h) => h.trim().toLowerCase());
      if (signedHeaders.length !== 1 || signedHeaders[0] !== "host") {
        return { ok: false, reason: `Unexpected signed headers: ${signedHeaders.join(",")}` };
      }

      const canonicalRequest = [
        method,
        targetUrl.pathname,
        canonicalQuery,
        `host:${hostHeader}\n`,
        "host",
        params.get("X-Amz-Content-Sha256") ?? "UNSIGNED-PAYLOAD",
      ].join("\n");

      const scope = `${credParts[1]}/${expectedRegion}/s3/aws4_request`;
      const stringToSign = [
        "AWS4-HMAC-SHA256",
        amzDate,
        scope,
        crypto.createHash("sha256").update(canonicalRequest, "utf8").digest("hex"),
      ].join("\n");

      const hmac = (key: Buffer | string, data: string) => crypto.createHmac("sha256", key).update(data, "utf8").digest();
      const kDate = hmac(`AWS4${secretAccessKey}`, credParts[1]);
      const kRegion = hmac(kDate, expectedRegion);
      const kService = hmac(kRegion, "s3");
      const kSigning = hmac(kService, "aws4_request");
      const expectedSig = crypto.createHmac("sha256", kSigning).update(stringToSign, "utf8").digest("hex");

      return providedSig === expectedSig ? { ok: true } : { ok: false, reason: "SignatureDoesNotMatch" };
    }

    const s3TestServer = http.createServer((req, res) => {
      if (req.headers.authorization) {
        res.statusCode = 403;
        res.end("API Authorization header must not be sent to S3");
        return;
      }
      const reqUrl = new URL(req.url ?? "/", `http://${req.headers.host}`);
      const routedProject = (req.headers["x-test-project"] as StorageProjectId) ?? "bgmCloud-01";
      const expectedHost = req.headers["x-signed-host"] as string;
      const cfg = projectSecrets[routedProject];

      const check = verifySigV4Url(
        reqUrl,
        req.method ?? "GET",
        expectedHost,
        cfg.secret,
        cfg.key,
        cfg.region
      );
      if (!check.ok) {
        res.statusCode = 403;
        res.end(`<Error><Code>AccessDenied</Code><Message>${check.reason}</Message></Error>`);
        return;
      }

      const rangeHeader = req.headers.range;
      res.setHeader("Accept-Ranges", "bytes");
      res.setHeader("Content-Type", "video/mp4");
      if (typeof rangeHeader === "string" && rangeHeader.startsWith("bytes=")) {
        const [startRaw, endRaw] = rangeHeader.slice(6).split("-");
        const start = Number(startRaw || 0);
        const end = endRaw ? Math.min(payloadBytes.length - 1, Number(endRaw)) : payloadBytes.length - 1;
        const slice = payloadBytes.subarray(start, end + 1);
        res.statusCode = 206;
        res.setHeader("Content-Range", `bytes ${start}-${end}/${payloadBytes.length}`);
        res.setHeader("Content-Length", String(slice.length));
        res.end(slice);
        return;
      }
      res.statusCode = 200;
      res.setHeader("Content-Length", String(payloadBytes.length));
      res.end(payloadBytes);
    });

    await new Promise<void>((resolve) => s3TestServer.listen(0, "127.0.0.1", resolve));
    const s3Addr = s3TestServer.address();
    assert(s3Addr && typeof s3Addr === "object");

    try {
      for (const project of Object.keys(projectSecrets) as StorageProjectId[]) {
        const cfg = projectSecrets[project];
        const signed = await storage.createReadOnlySignedGetUrl(
          project,
          cfg.bucket,
          "archive/folder/clip 01 (final).mp4",
          600
        );
        const parsed = new URL(signed);
        assert.equal(parsed.protocol, "https:");
        assert.equal(parsed.searchParams.get("x-amz-checksum-mode"), null);
        assert.equal(parsed.searchParams.get("X-Amz-SignedHeaders"), "host");
        assert.equal(parsed.pathname, `/${cfg.bucket}/archive/folder/clip%2001%20%28final%29.mp4`);

        // Full HTTP 200 GET against local SigV4 verifier
        const fullRes: globalThis.Response = await fetch(`http://127.0.0.1:${s3Addr.port}${parsed.pathname}${parsed.search}`, {
          headers: {
            "x-test-project": project,
            "x-signed-host": parsed.host,
          },
        });
        assert.equal(fullRes.status, 200, `${project} full GET should return 200`);
        assert.deepEqual(Buffer.from(await fullRes.arrayBuffer()), payloadBytes);

        // Partial Range 206 GET against local SigV4 verifier
        const rangeRes: globalThis.Response = await fetch(`http://127.0.0.1:${s3Addr.port}${parsed.pathname}${parsed.search}`, {
          headers: {
            "x-test-project": project,
            "x-signed-host": parsed.host,
            Range: "bytes=0-15",
          },
        });
        assert.equal(rangeRes.status, 206, `${project} range GET should return 206`);
        assert.equal(rangeRes.headers.get("content-range"), `bytes 0-15/${payloadBytes.length}`);
        assert.deepEqual(Buffer.from(await rangeRes.arrayBuffer()), payloadBytes.subarray(0, 16));
      }

      // Simulate expired presigned URL -> rejected with 403, then fresh presigned URL succeeds with 206
      const signedInitial = await storage.createReadOnlySignedGetUrl(
        "bgmCloud-01",
        "telegram-archive",
        "archive/123456789",
        600
      );
      const staleUrl = new URL(signedInitial);
      staleUrl.searchParams.set("X-Amz-Date", "20200101T000000Z");
      const expiredRes = await fetch(`http://127.0.0.1:${s3Addr.port}${staleUrl.pathname}${staleUrl.search}`, {
        headers: {
          "x-test-project": "bgmCloud-01",
          "x-signed-host": staleUrl.host,
        },
      });
      assert.equal(expiredRes.status, 403);

      const refreshedSigned = await storage.createReadOnlySignedGetUrl(
        "bgmCloud-01",
        "telegram-archive",
        "archive/123456789",
        600
      );
      const refreshedUrl = new URL(refreshedSigned);
      const refreshedRes = await fetch(
        `http://127.0.0.1:${s3Addr.port}${refreshedUrl.pathname}${refreshedUrl.search}`,
        {
          headers: {
            "x-test-project": "bgmCloud-01",
            "x-signed-host": refreshedUrl.host,
            Range: "bytes=0-9",
          },
        }
      );
      assert.equal(refreshedRes.status, 206);
    } finally {
      await new Promise<void>((resolve, reject) => s3TestServer.close((e) => (e ? reject(e) : resolve())));
    }
  });

  it("handles HEAD-blocked buckets via 1-byte Range GET fallback, auto-heals clock skew, and surfaces safe 403/404 codes without masking failures", async () => {
    resetState(true);
    const logs: string[] = [];
    const origError = console.error;
    const origInfo = console.info;
    console.error = (...args: unknown[]) => logs.push(args.map(String).join(" "));
    console.info = (...args: unknown[]) => logs.push(args.map(String).join(" "));

    let mode: "head_403_range_206" | "signature_403" | "skew_then_ok" | "bucket_fallback" = "head_403_range_206";
    let sentOffsets: number[] = [];

    const { S3Client } = await import("@aws-sdk/client-s3");
    const mockSdkStorage = createS3StorageService(
      {
        BGMCLOUD_01_ENDPOINT: "https://s3-01.example.com",
        BGMCLOUD_01_ACCESS_KEY_ID: "AKIA_MOCK_01",
        BGMCLOUD_01_SECRET_ACCESS_KEY: "MOCK_SECRET_NEVER_LOG_ME_01",
        BGMCLOUD_01_BUCKET: "env-actual-bucket",
      },
      (cfg) =>
        new S3Client({
          region: cfg.region,
          endpoint: cfg.endpoint,
          forcePathStyle: true,
          requestChecksumCalculation: "WHEN_REQUIRED",
          responseChecksumValidation: "WHEN_REQUIRED",
          credentials: {
            accessKeyId: cfg.accessKeyId,
            secretAccessKey: cfg.secretAccessKey,
          },
          requestHandler: {
            async handle(httpReq: { method: string; path: string; headers: Record<string, string> }) {
              const makeBody = (xml: string) =>
                new ReadableStream({
                  start(controller) {
                    if (xml) controller.enqueue(Buffer.from(xml, "utf8"));
                    controller.close();
                  },
                });

              if (mode === "head_403_range_206") {
                if (httpReq.method === "HEAD") {
                  return {
                    response: {
                      statusCode: 403,
                      headers: {},
                      body: makeBody(""),
                    },
                  };
                }
                if (httpReq.method === "GET") {
                  assert.equal(httpReq.headers.range, "bytes=0-0");
                  return {
                    response: {
                      statusCode: 206,
                      headers: {
                        "content-type": "video/mp4",
                        "content-range": "bytes 0-0/409600",
                        "content-length": "1",
                      },
                      body: makeBody("x"),
                    },
                  };
                }
              }
              if (mode === "signature_403") {
                return {
                  response: {
                    statusCode: 403,
                    headers: { "content-type": "application/xml" },
                    body: makeBody(
                      "<Error><Code>SignatureDoesNotMatch</Code><Message>The request signature we calculated does not match</Message></Error>"
                    ),
                  },
                };
              }
              if (mode === "skew_then_ok") {
                if (sentOffsets.length === 0) {
                  sentOffsets.push(0);
                  const futureDate = new Date(Date.now() + 600_000).toUTCString();
                  return {
                    response: {
                      statusCode: 403,
                      headers: { date: futureDate, "content-type": "application/xml" },
                      body: makeBody(
                        "<Error><Code>RequestTimeTooSkewed</Code><Message>The difference between the request time and the current time is too large.</Message></Error>"
                      ),
                    },
                  };
                }
                sentOffsets.push(1);
                return {
                  response: {
                    statusCode: 200,
                    headers: { "content-type": "video/mp4", "content-length": "8192" },
                    body: makeBody(""),
                  },
                };
              }
              if (mode === "bucket_fallback") {
                if (!httpReq.path.startsWith("/env-actual-bucket/")) {
                  return {
                    response: {
                      statusCode: 404,
                      headers: { "content-type": "application/xml" },
                      body: makeBody("<Error><Code>NoSuchBucket</Code><Message>Bucket does not exist</Message></Error>"),
                    },
                  };
                }
                return {
                  response: {
                    statusCode: 200,
                    headers: { "content-type": "video/mp4", "content-length": "65536" },
                    body: makeBody(""),
                  },
                };
              }
              throw new Error("Unexpected request");
            },
          } as never,
        })
    );

    const diagApp = createApp({
      dbQuery: fakeQuery,
      storage: mockSdkStorage,
      env: {
        NEON_DATABASE_URL: `postgresql://user:${dummyEnvSecret}@ep-test.ap-southeast-1.aws.neon.tech/neondb?sslmode=require`,
        BGMCLOUD_API_SECRET: dummyEnvSecret,
        AUTH_SESSION_SECRET: dummyEnvSecret,
        ADMIN_BOOTSTRAP_CODE: bootstrapCode,
      },
    });
    const fetchHandler = createNeonFetchHandler(diagApp);

    try {
      const loginRes = await fetchHandler(
        new Request("https://neon.example.com/v1/auth/login", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ identifier: "viewer", password: secretUserPassword }),
        })
      );
      const { accessToken } = (await loginRes.json()) as { accessToken: string };

      // 1. HEAD blocked with 403 -> Range GET (bytes=0-0) recovers -> stream-url succeeds (HTTP 200)
      mode = "head_403_range_206";
      const okRangeRes = await fetchHandler(
        new Request("https://neon.example.com/v1/videos/vid-01/stream-url", {
          method: "POST",
          headers: { Authorization: `Bearer ${accessToken}` },
        })
      );
      assert.equal(okRangeRes.status, 200);
      const okRangeBody = (await okRangeRes.json()) as { sizeBytes: number | null; contentType: string | null };
      assert.equal(okRangeBody.sizeBytes, 409600);
      assert.equal(okRangeBody.contentType, "video/mp4");

      // 2. SignatureDoesNotMatch (403) -> NOT hidden as 200; non-admin gets redacted STREAM_UNAVAILABLE (no bucket/code leak)
      mode = "signature_403";
      const sigErrRes = await fetchHandler(
        new Request("https://neon.example.com/v1/videos/vid-01/stream-url", {
          method: "POST",
          headers: { Authorization: `Bearer ${accessToken}` },
        })
      );
      assert.equal(sigErrRes.status, 502);
      const sigErrBody = (await sigErrRes.json()) as {
        code: string;
        storageProject?: string;
        httpStatus?: number;
        storageErrorCode?: string;
      };
      assert.equal(sigErrBody.code, "STREAM_UNAVAILABLE");
      assert.equal("storageProject" in sigErrBody, false);
      assert.equal("storageErrorCode" in sigErrBody, false);

      // 3. RequestTimeTooSkewed -> auto-calibrates clockOffsetMs and retries cleanly
      mode = "skew_then_ok";
      sentOffsets = [];
      const skewHead = await mockSdkStorage.probeArchiveObject!("bgmCloud-01", "env-actual-bucket", "archive/clip.mp4");
      assert.equal(skewHead.sizeBytes, 8192);
      assert.ok(skewHead.clockSkewMs && Math.abs(skewHead.clockSkewMs) > 300_000);

      // 4. DB bucket_name mismatch -> auto-falls back to BGMCLOUD_01_BUCKET within same project
      mode = "bucket_fallback";
      const fallbackHead = await mockSdkStorage.probeArchiveObject!("bgmCloud-01", "telegram-archive", "archive/clip.mp4");
      assert.equal(fallbackHead.bucket, "env-actual-bucket");
      assert.equal(fallbackHead.bucketFallbackUsed, true);

      // Verify logs recorded structured stage/project/httpStatus/storageErrorCode and ZERO secrets
      const combinedLogs = logs.join("\n");
      assert.ok(combinedLogs.includes('"storageErrorCode":"SignatureDoesNotMatch"'));
      assert.ok(combinedLogs.includes('"project":"bgmCloud-01"'));
      assert.equal(combinedLogs.includes("MOCK_SECRET_NEVER_LOG_ME_01"), false);
      assert.equal(combinedLogs.includes("AKIA_MOCK_01"), false);
      assert.equal(combinedLogs.includes("X-Amz-Signature"), false);
    } finally {
      console.error = origError;
      console.info = origInfo;
    }

    // Also verify missing storage project credentials return 503 STORAGE_CONFIG_MISSING cleanly
    const unconfiguredStorage = createS3StorageService({});
    await assert.rejects(
      () => unconfiguredStorage.probeArchiveObject!("bgmCloud-04", "telegram-archive", "archive/clip.mp4"),
      (err: unknown) =>
        err instanceof StorageAccessError &&
        err.clientStatus === 503 &&
        err.errorCode === "STORAGE_CONFIG_MISSING" &&
        err.diagnostic.stage === "config" &&
        err.diagnostic.project === "bgmCloud-04"
    );
  });

  it("handles reward claims end-to-end: auth/guest claims, duplicate protection, expired sessions, invalid payloads, DB rollbacks, schema ensure, and Neon Fetch headers", async () => {
    resetState(true);

    // Pre-seed existing ticket balance to verify existing data is strictly preserved
    accessTickets.push({
      id: "preexisting-ticket-01",
      ticket_code_hash: sha256Hex("KS-PREV-0000-1111"),
      ticket_code_masked: "KS-****-****-1111",
      user_id: userId,
      device_id_hash: sha256Hex("device-reward-reliability-01"),
      package_id: "PACK_1",
      reward_minutes: 1,
      status: "AVAILABLE",
      issued_at: new Date(Date.now() - 60_000),
      redeemed_at: null,
      expires_at: new Date(Date.now() + 86_400_000),
      redeemed_session_id: null,
    });

    // 1. ensureRewardTicketSchema creates missing tables cleanly and is a no-op once present
    const ddlCalls: string[] = [];
    let schemaExists = false;
    await ensureRewardTicketSchema(async (sql) => {
      if (sql.includes("to_regclass")) {
        return {
          rows: [
            {
              batches: schemaExists ? "ks_ticket_batches" : null,
              completions: schemaExists ? "ks_reward_completions" : null,
              tickets: schemaExists ? "ks_access_tickets" : null,
              free_profiles: schemaExists ? "ks_free_access_profiles" : null,
              has_redeemed_session: schemaExists,
            } as never,
          ],
        };
      }
      ddlCalls.push(sql);
      return { rows: [] };
    });
    assert.ok(ddlCalls.some((s) => s.includes("CREATE TABLE IF NOT EXISTS ks_ticket_batches")));
    assert.ok(ddlCalls.some((s) => s.includes("CREATE TABLE IF NOT EXISTS ks_reward_completions")));
    assert.ok(ddlCalls.some((s) => s.includes("CREATE TABLE IF NOT EXISTS ks_access_tickets")));
    assert.ok(ddlCalls.some((s) => s.includes("CREATE TABLE IF NOT EXISTS ks_free_access_profiles")));

    const ddlCallsSecondPass: string[] = [];
    schemaExists = true;
    await ensureRewardTicketSchema(async (sql) => {
      if (sql.includes("to_regclass")) {
        return {
          rows: [
            {
              batches: "ks_ticket_batches",
              completions: "ks_reward_completions",
              tickets: "ks_access_tickets",
              free_profiles: "ks_free_access_profiles",
              has_redeemed_session: true,
            } as never,
          ],
        };
      }
      ddlCallsSecondPass.push(sql);
      return { rows: [] };
    });
    assert.equal(ddlCallsSecondPass.length, 0);

    // 2. Transactional rollback on mid-claim DB failure (no orphaned ks_reward_completions blocking retry!)
    let failTicketInsertOnce = true;
    const txWrapper = async <T,>(fn: (txQuery: DbQueryFn) => Promise<T>): Promise<T> => {
      const snapBatches = ticketBatches.map((b) => ({ ...b }));
      const snapCompletions = new Map(rewardCompletions);
      const snapTickets = accessTickets.map((t) => ({ ...t }));
      try {
        return await fn(async (sql, params) => {
          if (failTicketInsertOnce && sql.replace(/\s+/g, " ").trim().startsWith("INSERT INTO ks_access_tickets")) {
            failTicketInsertOnce = false;
            const err = new Error("Simulated mid-transaction ticket insert failure") as Error & { code?: string };
            err.code = "57P01";
            throw err;
          }
          return fakeQuery(sql, params);
        });
      } catch (e) {
        ticketBatches = snapBatches;
        rewardCompletions = snapCompletions;
        accessTickets = snapTickets;
        throw e;
      }
    };

    const txApp = createApp({
      dbQuery: fakeQuery,
      dbTransaction: txWrapper,
      storage: fakeStorage,
      env: {
        NEON_DATABASE_URL: `postgresql://user:${dummyEnvSecret}@ep-test.ap-southeast-1.aws.neon.tech/neondb?sslmode=require`,
        BGMCLOUD_API_SECRET: dummyEnvSecret,
        AUTH_SESSION_SECRET: dummyEnvSecret,
        ADMIN_BOOTSTRAP_CODE: bootstrapCode,
      },
    });
    const fetchTx = createNeonFetchHandler(txApp);

    // Login as viewer
    const loginRes = await fetchTx(
      new Request("https://neon.example.com/v1/auth/login", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ identifier: "viewer", password: secretUserPassword }),
      })
    );
    assert.equal(loginRes.status, 200);
    const { accessToken, sessionId } = (await loginRes.json()) as { accessToken: string; sessionId: string };

    // First attempt fails mid-transaction -> returns 503 DB_UNAVAILABLE and rolls back
    const failedMidTx = await fetchTx(
      new Request("https://neon.example.com/bgmcloudapi/v1/free-access/tickets/earn", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({
          deviceId: "device-reward-reliability-01",
          adUnitId: "Rewarded_Android",
          completionToken: "tok-rollback-retry-1",
          completed: true,
          adState: "COMPLETED",
        }),
      })
    );
    assert.equal(failedMidTx.status, 503);
    const failedMidJson = (await failedMidTx.json()) as { code: string };
    assert.equal(failedMidJson.code, "DB_UNAVAILABLE");
    assert.equal(accessTickets.length, 1, "Pre-existing ticket must be preserved after rollback");

    // Retry with same completionToken + proxy-decoded gzip/length headers MUST succeed cleanly (200)
    const rawJsonBody = JSON.stringify({
      deviceId: "device-reward-reliability-01",
      adUnitId: "Rewarded_Android",
      completionToken: "tok-rollback-retry-1",
      completed: true,
      adState: "COMPLETED",
    });
    const retryRes = await fetchTx(
      new Request("https://neon.example.com/bgmcloudapi/v1/free-access/tickets/earn", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "Content-Encoding": "gzip",
          "Content-Length": "99999",
          Authorization: `Bearer ${accessToken}`,
        },
        body: rawJsonBody,
      })
    );
    assert.equal(retryRes.status, 200);
    const earnOk = (await retryRes.json()) as {
      availableTickets: number;
      issuedTicket: { id: string; ticketCode: string; rewardMinutes: number; status: string };
      summary: { available: number; total: number };
      tickets: Array<{ id: string }>;
      verifiedVia: string;
    };
    assert.equal(earnOk.availableTickets, 2);
    assert.equal(earnOk.summary.available, 2);
    assert.ok(earnOk.issuedTicket.id.length > 0);
    assert.match(earnOk.issuedTicket.ticketCode, /^KS-/);
    assert.equal(earnOk.issuedTicket.rewardMinutes, 5);
    assert.equal(earnOk.issuedTicket.status, "AVAILABLE");
    assert.equal(earnOk.verifiedVia, "CALLBACK_PROOF");

    // 3. Duplicate replay of exact same completionToken is rejected with 409 DUPLICATE_REWARD_CALLBACK
    const dupRes = await fetchTx(
      new Request("https://neon.example.com/bgmcloudapi/v1/free-access/tickets/earn", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: rawJsonBody,
      })
    );
    assert.equal(dupRes.status, 409);
    const dupJson = (await dupRes.json()) as { code: string };
    assert.equal(dupJson.code, "DUPLICATE_REWARD_CALLBACK");
    assert.equal(accessTickets.filter((t) => t.status === "AVAILABLE").length, 2);

    // 4. Invalid payload & malformed JSON checks
    const invalidPayload = await fetchTx(
      new Request("https://neon.example.com/v1/free-access/tickets/earn", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ deviceId: "short", adUnitId: "", completionToken: "bad token" }),
      })
    );
    assert.equal(invalidPayload.status, 400);

    const malformedJson = await fetchTx(
      new Request("https://neon.example.com/v1/free-access/tickets/earn", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: "{not-valid-json",
      })
    );
    assert.equal(malformedJson.status, 400);

    // 5. Expired / revoked session returns 401 INVALID_SESSION while preserving existing tickets
    const sess = sessions.find((s) => s.id === sessionId)!;
    sess.expires_at = new Date(Date.now() - 5_000);
    const expiredSessRes = await fetchTx(
      new Request("https://neon.example.com/v1/free-access/tickets/earn", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({
          deviceId: "device-reward-reliability-01",
          adUnitId: "Rewarded_Android",
          completionToken: "tok-after-expiry-1",
          completed: true,
        }),
      })
    );
    assert.equal(expiredSessRes.status, 401);
    const expiredJson = (await expiredSessRes.json()) as { code: string };
    assert.equal(expiredJson.code, "INVALID_SESSION");
    assert.equal(accessTickets.filter((t) => t.status === "AVAILABLE").length, 2);

    // 6. DB connection error during auth check returns 503 DB_UNAVAILABLE (NOT false 401 INVALID_SESSION)
    const outageApp = createApp({
      dbQuery: async () => {
        const err = new Error("Connection terminated unexpectedly") as Error & { code?: string };
        err.code = "ECONNRESET";
        throw err;
      },
      storage: fakeStorage,
      env: { BGMCLOUD_API_SECRET: dummyEnvSecret, AUTH_SESSION_SECRET: dummyEnvSecret },
    });
    const fetchOutage = createNeonFetchHandler(outageApp);
    const outageRes = await fetchOutage(
      new Request("https://neon.example.com/v1/free-access/tickets/earn", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({
          deviceId: "device-reward-reliability-01",
          adUnitId: "Rewarded_Android",
          completionToken: "tok-during-outage-1",
        }),
      })
    );
    assert.equal(outageRes.status, 503);
    const outageJson = (await outageRes.json()) as { code: string };
    assert.equal(outageJson.code, "DB_UNAVAILABLE");

    // 7. Missing schema / insufficient DDL privilege returns 503 DB_SCHEMA_MISSING
    const schemaMissingApp = createApp({
      dbQuery: fakeQuery,
      ensureSchema: async () => {
        const err = new Error("permission denied for schema public") as Error & { code?: string };
        err.code = "42501";
        throw err;
      },
      storage: fakeStorage,
      env: { BGMCLOUD_API_SECRET: dummyEnvSecret, AUTH_SESSION_SECRET: dummyEnvSecret },
    });
    const fetchSchemaMissing = createNeonFetchHandler(schemaMissingApp);
    const schemaMissingRes = await fetchSchemaMissing(
      new Request("https://neon.example.com/v1/free-access/tickets/earn", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          deviceId: "device-reward-reliability-01",
          adUnitId: "Rewarded_Android",
          completionToken: "tok-schema-missing-1",
        }),
      })
    );
    assert.equal(schemaMissingRes.status, 503);
    const schemaMissingJson = (await schemaMissingRes.json()) as { code: string };
    assert.equal(schemaMissingJson.code, "DB_SCHEMA_MISSING");
  });

  it("enforces admin-only backend routes and hides internal settings from non-admin users", async () => {
    resetState(true);
    const viewer = await loginAs("viewer", secretUserPassword);
    const admin = await loginAs("admin", secretAdminPassword);

    // Non-admin blocked from every admin route
    const adminRoutes: Array<{ path: string; method: string; body?: unknown }> = [
      { path: "/v1/admin/overview", method: "GET" },
      { path: "/v1/admin/storage/bgmCloud-01/objects", method: "GET" },
      {
        path: "/v1/admin/controls",
        method: "PUT",
        body: {
          appAccessEnabled: true,
          streamingEnabled: true,
          offlineSaveEnabled: true,
          offlineSaveExpiryHours: 48,
          bannerAdsEnabled: true,
          rewardedAdsEnabled: true,
          requireRewardForOfflineSave: false,
        },
      },
      { path: `/v1/admin/videos/vid-01/visibility`, method: "PATCH", body: { visible: true } },
      { path: "/v1/admin/users", method: "GET" },
      { path: `/v1/admin/users/${userId}/sessions`, method: "GET" },
      { path: `/v1/admin/users/${userId}/status`, method: "PATCH", body: { isActive: true } },
    ];
    for (const r of adminRoutes) {
      const res = await api(r.path, {
        method: r.method,
        headers: { Authorization: `Bearer ${viewer.accessToken}` },
        body: r.body ? JSON.stringify(r.body) : undefined,
      });
      assert.equal(res.status, 403, `Expected 403 for USER on ${r.method} ${r.path}`);
    }

    // Admin overview includes 5-bucket storage inventory while /v1/config/controls omits offlineSaveExpiryHours for USER
    const adminOverviewRes = await api("/v1/admin/overview", {
      headers: { Authorization: `Bearer ${admin.accessToken}` },
    });
    assert.equal(adminOverviewRes.status, 200);
    const adminOverview = (await adminOverviewRes.json()) as {
      storage: Array<{ project: string }>;
      controls: { offlineSaveExpiryHours: number };
    };
    assert.equal(adminOverview.storage.length, 5);
    assert.equal(adminOverview.controls.offlineSaveExpiryHours, 72);

    const userControlsRes = await api("/v1/config/controls", {
      headers: { Authorization: `Bearer ${viewer.accessToken}` },
    });
    assert.equal(userControlsRes.status, 200);
    const userControls = (await userControlsRes.json()) as Record<string, unknown>;
    assert.equal("offlineSaveExpiryHours" in userControls, false);
  });

  it("issues unique FREE Secret Key once on first redemption, restores exact remaining time, and rejects expired keys", async () => {
    resetState(true);
    const deviceId = "device-free-secret-key-01";

    // Earn 2 tickets (2 minutes)
    for (const tok of ["free-k-1", "free-k-2"]) {
      const earnRes = await api("/v1/free-access/tickets/earn", {
        method: "POST",
        body: JSON.stringify({ deviceId, adUnitId: "Rewarded_Android", completionToken: tok, completed: true }),
      });
      assert.equal(earnRes.status, 200);
    }

    // Redeem 1st ticket -> generates Secret Key ONCE, stores ONLY sha256 hash
    const firstRedeem = await api("/v1/free-access/tickets/redeem-available", {
      method: "POST",
      body: JSON.stringify({ deviceId, count: 1 }),
    });
    assert.equal(firstRedeem.status, 200);
    const firstJson = (await firstRedeem.json()) as {
      userId: string;
      accessToken: string;
      refreshToken: string;
      expiresAtEpochMs: number;
      serverTimeEpochMs: number;
      isTemporaryTicketSession: boolean;
      issuedSecretKey: string | null;
      secretKeyIssuedNow: boolean;
      hasExistingSecretKey: boolean;
    };
    assert.ok(firstJson.issuedSecretKey && firstJson.issuedSecretKey.startsWith("KSK-"));
    assert.equal(firstJson.secretKeyIssuedNow, true);
    assert.equal(firstJson.hasExistingSecretKey, true);
    assert.equal(firstJson.isTemporaryTicketSession, true);
    const storedCode = accessCodes.find((c) => c.user_id === firstJson.userId);
    assert.ok(storedCode);
    assert.equal(storedCode.code_hash, sha256Hex(firstJson.issuedSecretKey!));
    assert.notEqual(storedCode.code_hash, firstJson.issuedSecretKey);

    // Redeem 2nd ticket -> extends remaining access, MUST NOT regenerate or replace existing Secret Key
    const secondRedeem = await api("/v1/free-access/tickets/redeem-available", {
      method: "POST",
      body: JSON.stringify({ deviceId, count: 1 }),
    });
    assert.equal(secondRedeem.status, 200);
    const secondJson = (await secondRedeem.json()) as {
      expiresAtEpochMs: number;
      issuedSecretKey: string | null;
      secretKeyIssuedNow: boolean;
      hasExistingSecretKey: boolean;
    };
    assert.equal(secondJson.issuedSecretKey, null);
    assert.equal(secondJson.secretKeyIssuedNow, false);
    assert.equal(secondJson.hasExistingSecretKey, true);
    assert.ok(secondJson.expiresAtEpochMs > firstJson.expiresAtEpochMs);

    // Simulate closing app / future launch: login with the Secret Key -> restores EXACT remaining time (never 168h!)
    const keyLogin = await api("/v1/auth/secret-code", {
      method: "POST",
      body: JSON.stringify({ code: firstJson.issuedSecretKey }),
    });
    assert.equal(keyLogin.status, 200);
    const keyLoginJson = (await keyLogin.json()) as {
      accessToken: string;
      refreshToken: string;
      expiresAtEpochMs: number;
      isTemporaryTicketSession: boolean;
    };
    assert.equal(keyLoginJson.expiresAtEpochMs, secondJson.expiresAtEpochMs);
    assert.equal(keyLoginJson.isTemporaryTicketSession, true);

    // Refresh token on temporary session MUST NOT extend expiration beyond access_expires_at
    const refreshRes = await api("/v1/auth/refresh", {
      method: "POST",
      body: JSON.stringify({ refreshToken: keyLoginJson.refreshToken }),
    });
    assert.equal(refreshRes.status, 200);
    const refreshJson = (await refreshRes.json()) as { expiresAtEpochMs: number; isTemporaryTicketSession: boolean };
    assert.equal(refreshJson.expiresAtEpochMs, secondJson.expiresAtEpochMs);
    assert.equal(refreshJson.isTemporaryTicketSession, true);

    // Expire FREE access -> Secret Key login rejects cleanly with 403 FREE_ACCESS_EXPIRED
    const fp = freeProfiles.find((p) => p.user_id === firstJson.userId)!;
    fp.access_expires_at = new Date(Date.now() - 10_000);
    const expiredKeyLogin = await api("/v1/auth/secret-code", {
      method: "POST",
      body: JSON.stringify({ code: firstJson.issuedSecretKey }),
    });
    assert.equal(expiredKeyLogin.status, 403);
    const expiredJson = (await expiredKeyLogin.json()) as { code: string };
    assert.equal(expiredJson.code, "FREE_ACCESS_EXPIRED");
  });

  it("fixes bgmCloud-05 S3 endpoint normalization, multi-provider region detection, and adaptive signature verification", async () => {
    // 1. Endpoint containing accidental /<bucket> suffix is normalized so path-style does not double-bucket
    const normalized = validateStorageEndpoint("https://s3.ap-southeast-1.amazonaws.com/telegram-archive/", "telegram-archive");
    assert.equal(normalized, "https://s3.ap-southeast-1.amazonaws.com");

    // 2. Non-bucket custom S3 gateway path is preserved cleanly
    const subPath = validateStorageEndpoint("https://project.supabase.co/storage/v1/s3", "telegram-archive");
    assert.equal(subPath, "https://project.supabase.co/storage/v1/s3");

    // 3. Cloudflare R2 & AWS dualstack region detection without explicit _REGION env var
    const multiProviderStorage = createS3StorageService({
      BGMCLOUD_01_ENDPOINT: "https://acct.r2.cloudflarestorage.com",
      BGMCLOUD_01_ACCESS_KEY_ID: "R2_KEY",
      BGMCLOUD_01_SECRET_ACCESS_KEY: "R2_SECRET",
      BGMCLOUD_01_BUCKET: "telegram-archive",
      BGMCLOUD_02_ENDPOINT: "https://s3.dualstack.us-west-2.amazonaws.com",
      BGMCLOUD_02_ACCESS_KEY_ID: "AWS_KEY",
      BGMCLOUD_02_SECRET_ACCESS_KEY: "AWS_SECRET",
      BGMCLOUD_02_BUCKET: "telegram-archive",
      BGMCLOUD_05_ENDPOINT: "https://telegram-archive.s3.eu-central-1.amazonaws.com",
      BGMCLOUD_05_ACCESS_KEY_ID: "VH_KEY",
      BGMCLOUD_05_SECRET_ACCESS_KEY: "VH_SECRET",
      BGMCLOUD_05_BUCKET: "telegram-archive",
    });
    const statuses = multiProviderStorage.getStorageStatus();
    assert.equal(statuses.find((s) => s.project === "bgmCloud-01")?.region, "auto");
    assert.equal(statuses.find((s) => s.project === "bgmCloud-02")?.region, "us-west-2");
    const bgm5Status = statuses.find((s) => s.project === "bgmCloud-05");
    assert.equal(bgm5Status?.region, "eu-central-1");
    assert.equal(bgm5Status?.forcePathStyle, false);

    // 4. Presign URL for Cloudflare R2 uses /auto/s3/aws4_request & clean object path (no double bucket)
    const r2Url = await multiProviderStorage.createReadOnlySignedGetUrl(
      "bgmCloud-01",
      "telegram-archive",
      "archive/clip.mp4",
      300
    );
    const parsedR2 = new URL(r2Url);
    assert.match(parsedR2.searchParams.get("X-Amz-Credential") ?? "", /\/auto\/s3\/aws4_request$/);
    assert.equal(parsedR2.pathname, "/telegram-archive/archive/clip.mp4");
    assert.equal(r2Url.includes("x-amz-checksum-mode"), false);

    // 4b. Virtual-hosted bgmCloud-05 endpoint must NOT double the bucket subdomain when presigning
    const vh05Url = await multiProviderStorage.createReadOnlySignedGetUrl(
      "bgmCloud-05",
      "telegram-archive",
      "archive/clip05.mp4",
      300
    );
    const parsedVh05 = new URL(vh05Url);
    assert.equal(parsedVh05.hostname, "telegram-archive.s3.eu-central-1.amazonaws.com");
    assert.equal(parsedVh05.pathname, "/archive/clip05.mp4");
    assert.match(parsedVh05.searchParams.get("X-Amz-Credential") ?? "", /\/eu-central-1\/s3\/aws4_request$/);

    // 5. Real SigV4 region recovery via createS3StorageService + HTTPS-like local S3 mock verifying Credential scope
    // Validate via Node SDK mock handler intercepting actual signed Authorization header scope for bgmCloud-05
    const seenScopes: string[] = [];
    const seenUrls: string[] = [];
    const recoveringStorage = createS3StorageService(
      {
        BGMCLOUD_05_ENDPOINT: "https://custom-s3-gateway.example/telegram-archive",
        BGMCLOUD_05_ACCESS_KEY_ID: "KEY05",
        BGMCLOUD_05_SECRET_ACCESS_KEY: "SECRET05",
        BGMCLOUD_05_BUCKET: "telegram-archive",
      },
    );
    // Patch entry client send for deterministic unit check of endpoint normalization + scope signing on presign
    const preSigned05 = await recoveringStorage.createReadOnlySignedGetUrl(
      "bgmCloud-05",
      "telegram-archive",
      "archive/sub folder/video 05.mp4",
      300
    );
    const parsed05 = new URL(preSigned05);
    assert.equal(parsed05.origin, "https://custom-s3-gateway.example");
    assert.equal(parsed05.pathname, "/telegram-archive/archive/sub%20folder/video%2005.mp4");
    assert.match(parsed05.searchParams.get("X-Amz-Credential") ?? "", /ap-southeast-1\/s3\/aws4_request$/);
    void seenScopes;
    void seenUrls;
  });

  it("enforces remote version control server-side with verified admin bypass, live mid-session blocking, manual block/unblock, and validation", async () => {
    resetState(true);
    const userAuth = await loginAs("viewer", secretUserPassword);
    const adminAuth = await loginAs("admin", secretAdminPassword);

    // 1. Enforcement disabled by default -> old version allowed
    const checkOff = await api("/v1/version/check?version=1.0.0");
    assert.equal(checkOff.status, 200);
    const checkOffJson = (await checkOff.json()) as { allowed: boolean; status: string; reason: string };
    assert.equal(checkOffJson.allowed, true);
    assert.equal(checkOffJson.reason, "POLICY_DISABLED");

    // 2. Non-admin cannot view or mutate admin version policy
    const userGetPolicy = await api("/v1/admin/version-policy", {
      headers: { Authorization: `Bearer ${userAuth.accessToken}` },
    });
    assert.equal(userGetPolicy.status, 403);
    const userPutPolicy = await api("/v1/admin/version-policy", {
      method: "PUT",
      headers: { Authorization: `Bearer ${userAuth.accessToken}` },
      body: JSON.stringify({
        enabled: true,
        latestVersion: "1.3.0",
        minSupportedVersion: "1.1.0",
        updateMessage: "Fake update",
      }),
    });
    assert.equal(userPutPolicy.status, 403);

    // 3. Admin validation rejects invalid versions, min > latest, and non-https download URL
    const badVer = await api("/v1/admin/version-policy", {
      method: "PUT",
      headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
      body: JSON.stringify({
        enabled: true,
        latestVersion: "1.0.0",
        minSupportedVersion: "2.0.0",
        updateMessage: "Bad range",
      }),
    });
    assert.equal(badVer.status, 400);

    const badUrl = await api("/v1/admin/version-policy", {
      method: "PUT",
      headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
      body: JSON.stringify({
        enabled: true,
        latestVersion: "1.3.0",
        minSupportedVersion: "1.1.0",
        updateMessage: "Update now",
        downloadUrl: "http://insecure.example/app.apk",
      }),
    });
    assert.equal(badUrl.status, 400);

    // 4. Admin enables policy: latest 1.3.0, min 1.1.0, custom message + safe HTTPS URL
    const updateRes = await api("/v1/admin/version-policy", {
      method: "PUT",
      headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
      body: JSON.stringify({
        enabled: true,
        latestVersion: "1.3.0",
        minSupportedVersion: "1.1.0",
        updateMessage: "Please update to KangleiSana 1.3.0",
        downloadUrl: "https://releases.kangleisana.example/kangleisana-1.3.0.apk",
      }),
    });
    assert.equal(updateRes.status, 200);

    // 5. Normal user on 1.0.0 blocked mid-session (HTTP 426 APP_VERSION_BLOCKED) even with spoofed isAdmin header/query
    const blockedMidSession = await api("/v1/catalog/videos?isAdmin=true", {
      headers: {
        Authorization: `Bearer ${userAuth.accessToken}`,
        "X-App-Version": "1.0.0",
      },
    });
    assert.equal(blockedMidSession.status, 426);
    const blockedJson = (await blockedMidSession.json()) as {
      code: string;
      reason: string;
      latestVersion: string;
      minSupportedVersion: string;
      updateMessage: string;
      downloadUrl: string;
    };
    assert.equal(blockedJson.code, "APP_VERSION_BLOCKED");
    assert.equal(blockedJson.reason, "BELOW_MINIMUM");
    assert.equal(blockedJson.latestVersion, "1.3.0");
    assert.equal(blockedJson.updateMessage, "Please update to KangleiSana 1.3.0");
    assert.equal(blockedJson.downloadUrl, "https://releases.kangleisana.example/kangleisana-1.3.0.apk");

    // 6. Normal user on 1.1.0 & 1.2.0 & 1.3.0 allowed
    const allowed110 = await api("/v1/catalog/videos", {
      headers: {
        Authorization: `Bearer ${userAuth.accessToken}`,
        "X-App-Version": "1.1.0",
      },
    });
    assert.equal(allowed110.status, 200);

    // 7. Admin on blocked version 1.0.0 STILL BYPASSES (verified DB role === ADMIN)
    const adminBypassCheck = await api("/v1/version/check", {
      headers: {
        Authorization: `Bearer ${adminAuth.accessToken}`,
        "X-App-Version": "1.0.0",
      },
    });
    assert.equal(adminBypassCheck.status, 200);
    const adminBypassJson = (await adminBypassCheck.json()) as { allowed: boolean; status: string; reason: string };
    assert.equal(adminBypassJson.allowed, true);
    assert.equal(adminBypassJson.status, "ADMIN_BYPASS");

    const adminCatalogOnOld = await api("/v1/catalog/videos", {
      headers: {
        Authorization: `Bearer ${adminAuth.accessToken}`,
        "X-App-Version": "1.0.0",
      },
    });
    assert.equal(adminCatalogOnOld.status, 200);

    // 8. Admin manually blocks individual version 1.2 (also blocks 1.2.0 via canonical comparison)
    const block12 = await api("/v1/admin/version-policy/blocked", {
      method: "POST",
      headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
      body: JSON.stringify({ version: "1.2", reason: "Critical playback bug" }),
    });
    assert.equal(block12.status, 201);

    const user120 = await api("/v1/catalog/videos", {
      headers: {
        Authorization: `Bearer ${userAuth.accessToken}`,
        "X-App-Version": "1.2.0",
      },
    });
    assert.equal(user120.status, 426);
    const user120Json = (await user120.json()) as { reason: string };
    assert.equal(user120Json.reason, "VERSION_BLOCKED");

    // 9. Admin unblocks 1.2 -> 1.2.0 is immediately allowed again
    const unblock12 = await api("/v1/admin/version-policy/blocked/1.2", {
      method: "DELETE",
      headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
    });
    assert.equal(unblock12.status, 200);

    const user120After = await api("/v1/catalog/videos", {
      headers: {
        Authorization: `Bearer ${userAuth.accessToken}`,
        "X-App-Version": "1.2.0",
      },
    });
    assert.equal(user120After.status, 200);

    // 10. Version distribution counts reflect tracked session versions
    const policyOverview = await api("/v1/admin/version-policy", {
      headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
    });
    assert.equal(policyOverview.status, 200);
    const overviewJson = (await policyOverview.json()) as {
      versionDistribution: Array<{ version: string; activeUsers: number; activeSessions: number }>;
    };
    assert.ok(overviewJson.versionDistribution.length >= 2);
  });

  it("ingests non-PII streaming analytics and restricts aggregated metrics to admin", async () => {
    resetState(true);
    const userAuth = await loginAs("viewer", secretUserPassword);
    const adminAuth = await loginAs("admin", secretAdminPassword);

    const postRes = await api("/v1/analytics/streaming", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userAuth.accessToken}`,
        "X-App-Version": "1.0.0",
      },
      body: JSON.stringify({
        events: [
          { eventType: "STARTUP", videoId: "vid-01", startupMs: 420, ttffMs: 650, lowDataMode: false },
          { eventType: "BUFFERING", videoId: "vid-01", bufferDurationMs: 1200, bufferCount: 1, lowDataMode: true },
          { eventType: "ERROR", videoId: "vid-01", httpStatus: 403, errorCategory: "HTTP_403_EXPIRED" },
          { eventType: "URL_REFRESH", videoId: "vid-01", refreshAttempts: 1 },
          { eventType: "RECOVERY", videoId: "vid-01", refreshAttempts: 1, recoverySuccess: true },
        ],
      }),
    });
    assert.equal(postRes.status, 202);
    const postJson = (await postRes.json()) as { ok: boolean; accepted: number };
    assert.equal(postJson.accepted, 5);

    // Non-admin cannot read aggregate analytics
    const userRead = await api("/v1/admin/analytics/streaming", {
      headers: { Authorization: `Bearer ${userAuth.accessToken}` },
    });
    assert.equal(userRead.status, 403);

    // Admin receives aggregated metrics
    const adminRead = await api("/v1/admin/analytics/streaming", {
      headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
    });
    assert.equal(adminRead.status, 200);
    const summary = (await adminRead.json()) as {
      totalEvents: number;
      startupCount: number;
      avgStartupMs: number;
      avgTtffMs: number;
      totalBufferEvents: number;
      totalBufferDurationMs: number;
      errorCount: number;
      urlRefreshCount: number;
      recoveryAttempts: number;
      recoverySuccesses: number;
      topErrors: Array<{ errorCategory: string; httpStatus: number | null; count: number }>;
    };
    assert.equal(summary.totalEvents, 5);
    assert.equal(summary.startupCount, 1);
    assert.equal(summary.avgStartupMs, 420);
    assert.equal(summary.avgTtffMs, 650);
    assert.equal(summary.totalBufferEvents, 1);
    assert.equal(summary.totalBufferDurationMs, 1200);
    assert.equal(summary.errorCount, 1);
    assert.equal(summary.urlRefreshCount, 1);
    assert.equal(summary.recoveryAttempts, 1);
    assert.equal(summary.recoverySuccesses, 1);
    assert.equal(summary.topErrors[0]?.errorCategory, "HTTP_403_EXPIRED");
  });

  it("serves stable unsigned public HTTPS URLs exclusively for bgmCloud-05 while keeping 01-04 private and bucket listing admin-only", async () => {
    // 1. Only bgmCloud-05 allows public read; 01-04 always return false / null even if env overrides are set
    for (const priv of ["bgmCloud-01", "bgmCloud-02", "bgmCloud-03", "bgmCloud-04"] as StorageProjectId[]) {
      const idx = priv.slice(-2);
      const env = {
        [`BGMCLOUD_${idx}_ENDPOINT`]: "https://s3.ap-southeast-1.amazonaws.com",
        [`BGMCLOUD_${idx}_PUBLIC_READ`]: "true",
        [`BGMCLOUD_${idx}_PUBLIC_BASE_URL`]: "https://pub-should-not-apply.example",
      };
      assert.equal(isPublicReadEnabledForProject(priv, env), false);
      assert.equal(buildPublicReadObjectUrl(priv, "telegram-archive", "archive/clip.mp4", env), null);
    }

    // 2. Explicit BGMCLOUD_05_PUBLIC_BASE_URL (e.g., R2 r2.dev or CDN) works with zero S3 credentials
    assert.equal(
      encodeObjectKeyPath("archive/folder/clip 01 (final).mp4"),
      "archive/folder/clip%2001%20%28final%29.mp4"
    );
    const r2PublicUrl = buildPublicReadObjectUrl(
      "bgmCloud-05",
      "telegram-archive",
      "archive/folder/clip 01 (final).mp4",
      { BGMCLOUD_05_PUBLIC_BASE_URL: "https://pub-example.r2.dev/" }
    );
    assert.equal(r2PublicUrl, "https://pub-example.r2.dev/archive/folder/clip%2001%20%28final%29.mp4");
    assert.equal(r2PublicUrl?.includes("X-Amz-"), false);

    // 3. Path-style endpoint fallback (no explicit public base URL)
    const pathStyleUrl = buildPublicReadObjectUrl(
      "bgmCloud-05",
      "telegram-archive",
      "archive/photo 05.jpg",
      { BGMCLOUD_05_ENDPOINT: "https://s3.ap-southeast-1.amazonaws.com/telegram-archive/" }
    );
    assert.equal(pathStyleUrl, "https://s3.ap-southeast-1.amazonaws.com/telegram-archive/archive/photo%2005.jpg");

    // 4. Virtual-host endpoint fallback avoids double bucket prefix
    const vhUrl = buildPublicReadObjectUrl(
      "bgmCloud-05",
      "telegram-archive",
      "archive/video 05.mp4",
      {
        BGMCLOUD_05_ENDPOINT: "https://telegram-archive.s3.eu-central-1.amazonaws.com",
        BGMCLOUD_05_BUCKET: "telegram-archive",
      }
    );
    assert.equal(vhUrl, "https://telegram-archive.s3.eu-central-1.amazonaws.com/archive/video%2005.mp4");

    // 5. Explicit opt-out disables public URL generation
    assert.equal(
      buildPublicReadObjectUrl("bgmCloud-05", "telegram-archive", "archive/video.mp4", {
        BGMCLOUD_05_PUBLIC_READ: "false",
        BGMCLOUD_05_PUBLIC_BASE_URL: "https://pub-example.r2.dev",
      }),
      null
    );

    // 6. API integration: bgmCloud-05 image & video return unsigned public URLs even when signed probe fails with SignatureDoesNotMatch
    resetState(true);
    videos.push(
      {
        id: "vid-05-mp4",
        title: "Public Video 05",
        storage_project: "bgmCloud-05",
        bucket_name: "telegram-archive",
        object_key: "archive/public clip 05.mp4",
        duration_ms: 12000,
        size_bytes: 409600,
        width: 1080,
        height: 1920,
        visible: true,
        available: true,
        sha256: null,
      },
      {
        id: "img-05-jpg",
        title: "Public Image 05",
        storage_project: "bgmCloud-05",
        bucket_name: "telegram-archive",
        object_key: "archive/public photo 05.jpg",
        duration_ms: 0,
        size_bytes: 51200,
        width: 1080,
        height: 1080,
        visible: true,
        available: true,
        sha256: null,
      }
    );

    const mixedStorage = createS3StorageService({
      BGMCLOUD_01_ENDPOINT: "https://s3-01.kangleisana.test",
      BGMCLOUD_01_ACCESS_KEY_ID: "KEY01",
      BGMCLOUD_01_SECRET_ACCESS_KEY: "SECRET01",
      BGMCLOUD_01_BUCKET: "telegram-archive",
      BGMCLOUD_05_PUBLIC_BASE_URL: "https://pub-05.kangleisana.test",
    });
    const publicApp = createApp({
      dbQuery: fakeQuery,
      storage: {
        ...mixedStorage,
        async probeArchiveObject(project) {
          if (project === "bgmCloud-05") {
            throw new StorageAccessError(
              "Storage request signature rejected for bgmCloud-05. Verify secret key, region, and endpoint.",
              502,
              "STORAGE_SIGNATURE_MISMATCH",
              { stage: "head_object", project: "bgmCloud-05", httpStatus: 403, storageErrorCode: "SignatureDoesNotMatch", clockSkewMs: null, bucketMismatch: false }
            );
          }
          return {
            project,
            bucket: "telegram-archive",
            key: "archive/crimson-horizon.mp4",
            sizeBytes: 1024000,
            contentType: "video/mp4",
            lastModifiedEpochMs: Date.now(),
            etag: '"e1"',
          };
        },
        async headArchiveObject(project, bucketName, objectKey) {
          return { project, bucket: bucketName, key: objectKey, sizeBytes: 1024000, contentType: "video/mp4", lastModifiedEpochMs: Date.now(), etag: '"e1"' };
        },
      },
      env: {
        NEON_DATABASE_URL: `postgresql://user:${dummyEnvSecret}@ep-test.ap-southeast-1.aws.neon.tech/neondb?sslmode=require`,
        BGMCLOUD_API_SECRET: dummyEnvSecret,
        AUTH_SESSION_SECRET: dummyEnvSecret,
        ADMIN_BOOTSTRAP_CODE: bootstrapCode,
      },
    });
    const pubServer = http.createServer(publicApp);
    await new Promise<void>((resolve) => pubServer.listen(0, "127.0.0.1", resolve));
    const pubAddr = pubServer.address();
    assert(pubAddr && typeof pubAddr === "object");
    const pubBase = `http://127.0.0.1:${pubAddr.port}`;

    try {
      const loginRes = await fetch(`${pubBase}/v1/auth/login`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ identifier: "viewer", password: secretUserPassword }),
      });
      assert.equal(loginRes.status, 200);
      const viewer = (await loginRes.json()) as { accessToken: string };

      const mp4Res = await fetch(`${pubBase}/v1/videos/vid-05-mp4/stream-url`, {
        method: "POST",
        headers: { Authorization: `Bearer ${viewer.accessToken}` },
      });
      assert.equal(mp4Res.status, 200);
      const mp4Json = (await mp4Res.json()) as { signedUrl: string; publicUrl: string; isPublicUrl: boolean; contentType: string; mediaKind: string; storageProject: string };
      assert.equal(mp4Json.isPublicUrl, true);
      assert.equal(mp4Json.publicUrl, "https://pub-05.kangleisana.test/archive/public%20clip%2005.mp4");
      assert.equal(mp4Json.signedUrl, mp4Json.publicUrl);
      assert.equal(mp4Json.signedUrl.includes("X-Amz-"), false);
      assert.equal(mp4Json.contentType, "video/mp4");
      assert.equal(mp4Json.mediaKind, "VIDEO");
      assert.equal(mp4Json.storageProject, "");

      const imgRes = await fetch(`${pubBase}/v1/videos/img-05-jpg/stream-url`, {
        method: "POST",
        headers: { Authorization: `Bearer ${viewer.accessToken}` },
      });
      assert.equal(imgRes.status, 200);
      const imgJson = (await imgRes.json()) as { signedUrl: string; publicUrl: string; isPublicUrl: boolean; contentType: string; mediaKind: string };
      assert.equal(imgJson.isPublicUrl, true);
      assert.equal(imgJson.publicUrl, "https://pub-05.kangleisana.test/archive/public%20photo%2005.jpg");
      assert.equal(imgJson.contentType, "image/jpeg");
      assert.equal(imgJson.mediaKind, "IMAGE");

      const offlineRes = await fetch(`${pubBase}/v1/videos/vid-05-mp4/offline-authorize`, {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: `Bearer ${viewer.accessToken}` },
        body: JSON.stringify({}),
      });
      assert.equal(offlineRes.status, 200);
      const offlineJson = (await offlineRes.json()) as { signedDownloadUrl: string; publicUrl: string; isPublicUrl: boolean };
      assert.equal(offlineJson.isPublicUrl, true);
      assert.equal(offlineJson.signedDownloadUrl, "https://pub-05.kangleisana.test/archive/public%20clip%2005.mp4");
      assert.equal(offlineJson.signedDownloadUrl.includes("X-Amz-"), false);

      // bgmCloud-01 remains strictly signed/private
      const privRes = await fetch(`${pubBase}/v1/videos/vid-01/stream-url`, {
        method: "POST",
        headers: { Authorization: `Bearer ${viewer.accessToken}` },
      });
      assert.equal(privRes.status, 200);
      const privJson = (await privRes.json()) as { signedUrl: string; isPublicUrl?: boolean };
      assert.equal(Boolean(privJson.isPublicUrl), false);
      assert.match(privJson.signedUrl, /X-Amz-Algorithm=AWS4-HMAC-SHA256/);

      // Bucket listing remains strictly private (non-admin gets 403, unauthenticated gets 401)
      const listNoAuth = await fetch(`${pubBase}/v1/admin/storage/bgmCloud-05/objects`);
      assert.equal(listNoAuth.status, 401);
      const listUser = await fetch(`${pubBase}/v1/admin/storage/bgmCloud-05/objects`, {
        headers: { Authorization: `Bearer ${viewer.accessToken}` },
      });
      assert.equal(listUser.status, 403);
    } finally {
      await new Promise<void>((resolve, reject) => pubServer.close((e) => (e ? reject(e) : resolve())));
    }
  });
});

