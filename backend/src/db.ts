import pg from "pg";

const { Pool } = pg;

export type DbQueryFn = <T extends pg.QueryResultRow = pg.QueryResultRow>(
  text: string,
  params?: unknown[]
) => Promise<{ rows: T[] }>;

let pool: pg.Pool | null = null;

/**
 * Resolves the Neon PostgreSQL connection string.
 * Supports NEON_DATABASE_URL (standalone/custom env) and falls back to
 * DATABASE_URL (auto-injected by Neon Functions on branch deployments).
 */
export function resolveDatabaseUrl(env: NodeJS.ProcessEnv = process.env): string {
  return env.NEON_DATABASE_URL?.trim() || env.DATABASE_URL?.trim() || "";
}

export function isDatabaseConfigured(env: NodeJS.ProcessEnv = process.env): boolean {
  const url = resolveDatabaseUrl(env);
  return url.startsWith("postgres://") || url.startsWith("postgresql://");
}

export function getPool(): pg.Pool {
  if (pool) return pool;
  const connectionString = resolveDatabaseUrl();
  if (!connectionString) {
    throw new Error("NEON_DATABASE_URL is not configured in server environment.");
  }
  const created = new Pool({
    connectionString,
    ssl: { rejectUnauthorized: true },
    max: 10,
    idleTimeoutMillis: 10_000,
    connectionTimeoutMillis: 10_000,
  });
  created.on("error", (err) => {
    console.error(
      JSON.stringify({
        event: "db_pool_error",
        code: (err as { code?: string })?.code ?? "POOL_ERROR",
        message: err.message,
      })
    );
    if (pool === created) {
      pool = null;
    }
  });
  pool = created;
  return created;
}

export async function query<T extends pg.QueryResultRow = pg.QueryResultRow>(
  text: string,
  params: unknown[] = []
): Promise<pg.QueryResult<T>> {
  return getPool().query<T>(text, params);
}

export async function runInTransaction<T>(fn: (txQuery: DbQueryFn) => Promise<T>): Promise<T> {
  const client = await getPool().connect();
  const txQuery: DbQueryFn = (text, params = []) => client.query(text, params);
  try {
    await client.query("BEGIN");
    const result = await fn(txQuery);
    await client.query("COMMIT");
    return result;
  } catch (err) {
    try {
      await client.query("ROLLBACK");
    } catch {
      // Ignore rollback errors after failed connection/transaction
    }
    throw err;
  } finally {
    client.release();
  }
}

const REWARD_SCHEMA_STATEMENTS: readonly string[] = [
  `CREATE TABLE IF NOT EXISTS ks_ticket_batches (
      id UUID PRIMARY KEY,
      user_id UUID REFERENCES ks_users(id) ON DELETE CASCADE,
      device_id_hash TEXT NOT NULL,
      package_id TEXT NOT NULL CHECK (package_id IN ('PACK_1', 'PACK_5', 'PACK_30')),
      required_ads INT NOT NULL CHECK (required_ads IN (1, 5, 30)),
      completed_ads INT NOT NULL DEFAULT 0 CHECK (completed_ads >= 0),
      reward_minutes INT NOT NULL CHECK (reward_minutes IN (1, 5, 30)),
      status TEXT NOT NULL DEFAULT 'IN_PROGRESS' CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'CANCELLED')),
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
  )`,
  `CREATE TABLE IF NOT EXISTS ks_reward_completions (
      completion_hash TEXT PRIMARY KEY,
      batch_id UUID NOT NULL REFERENCES ks_ticket_batches(id) ON DELETE CASCADE,
      ad_unit_id TEXT NOT NULL,
      verified_via TEXT NOT NULL CHECK (verified_via IN ('S2S_HMAC', 'CALLBACK_PROOF')),
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
  )`,
  `CREATE TABLE IF NOT EXISTS ks_access_tickets (
      id UUID PRIMARY KEY,
      ticket_code_hash TEXT NOT NULL UNIQUE,
      ticket_code_masked TEXT NOT NULL,
      user_id UUID REFERENCES ks_users(id) ON DELETE CASCADE,
      device_id_hash TEXT NOT NULL,
      package_id TEXT NOT NULL CHECK (package_id IN ('PACK_1', 'PACK_5', 'PACK_30')),
      reward_minutes INT NOT NULL CHECK (reward_minutes IN (1, 5, 30)),
      status TEXT NOT NULL DEFAULT 'AVAILABLE' CHECK (status IN ('AVAILABLE', 'REDEEMED', 'EXPIRED')),
      issued_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      redeemed_at TIMESTAMPTZ,
      expires_at TIMESTAMPTZ NOT NULL,
      redeemed_session_id UUID REFERENCES ks_sessions(id) ON DELETE SET NULL
  )`,
  `ALTER TABLE ks_access_tickets ADD COLUMN IF NOT EXISTS redeemed_session_id UUID REFERENCES ks_sessions(id) ON DELETE SET NULL`,
  `CREATE INDEX IF NOT EXISTS idx_ks_ticket_batches_device ON ks_ticket_batches(device_id_hash, status)`,
  `CREATE INDEX IF NOT EXISTS idx_ks_access_tickets_user ON ks_access_tickets(user_id, status)`,
  `CREATE INDEX IF NOT EXISTS idx_ks_access_tickets_device ON ks_access_tickets(device_id_hash, status)`,
  `CREATE TABLE IF NOT EXISTS ks_free_access_profiles (
      user_id UUID PRIMARY KEY REFERENCES ks_users(id) ON DELETE CASCADE,
      device_id_hash TEXT NOT NULL UNIQUE,
      key_issued_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      access_expires_at TIMESTAMPTZ NOT NULL,
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
  )`,
  `CREATE INDEX IF NOT EXISTS idx_ks_free_access_device ON ks_free_access_profiles(device_id_hash)`,
];

const VERSION_AND_ANALYTICS_SCHEMA_STATEMENTS: readonly string[] = [
  `ALTER TABLE ks_sessions ADD COLUMN IF NOT EXISTS app_version TEXT`,
  `CREATE TABLE IF NOT EXISTS ks_version_policy (
      id INT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
      enabled BOOLEAN NOT NULL DEFAULT FALSE,
      latest_version TEXT NOT NULL DEFAULT '1.0.0',
      min_supported_version TEXT NOT NULL DEFAULT '1.0.0',
      update_message TEXT NOT NULL DEFAULT 'A new version of KangleiSana is required to continue. Please update to the latest version.',
      download_url TEXT,
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_by_user_id UUID REFERENCES ks_users(id) ON DELETE SET NULL,
      updated_by_username TEXT
  )`,
  `INSERT INTO ks_version_policy (id) VALUES (1) ON CONFLICT (id) DO NOTHING`,
  `CREATE TABLE IF NOT EXISTS ks_blocked_versions (
      version TEXT PRIMARY KEY,
      reason TEXT,
      blocked_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      blocked_by_user_id UUID REFERENCES ks_users(id) ON DELETE SET NULL,
      blocked_by_username TEXT
  )`,
  `CREATE TABLE IF NOT EXISTS ks_streaming_analytics (
      id UUID PRIMARY KEY,
      event_type TEXT NOT NULL CHECK (
          event_type IN ('STARTUP', 'BUFFERING', 'ERROR', 'URL_REFRESH', 'RECOVERY')
      ),
      video_id TEXT,
      startup_ms INT,
      ttff_ms INT,
      buffer_duration_ms INT,
      buffer_count INT,
      http_status INT,
      error_category TEXT,
      refresh_attempts INT,
      recovery_success BOOLEAN,
      low_data_mode BOOLEAN NOT NULL DEFAULT FALSE,
      app_version TEXT,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
  )`,
  `CREATE INDEX IF NOT EXISTS idx_ks_sessions_app_version ON ks_sessions(app_version)`,
  `CREATE INDEX IF NOT EXISTS idx_ks_streaming_analytics_created ON ks_streaming_analytics(created_at DESC)`,
  `CREATE INDEX IF NOT EXISTS idx_ks_streaming_analytics_event ON ks_streaming_analytics(event_type, created_at DESC)`,
];

/**
 * Safely checks whether additive reward-ticket, version-control, and analytics tables exist
 * and creates any missing tables/columns/indexes non-destructively (IF NOT EXISTS).
 * Never modifies or deletes existing data.
 */
export async function ensureRewardTicketSchema(dbQuery: DbQueryFn): Promise<void> {
  const probe = await dbQuery<{
    batches: string | null;
    completions: string | null;
    tickets: string | null;
    free_profiles: string | null;
    has_redeemed_session: boolean;
  }>(
    `SELECT
       to_regclass('public.ks_ticket_batches')::text AS batches,
       to_regclass('public.ks_reward_completions')::text AS completions,
       to_regclass('public.ks_access_tickets')::text AS tickets,
       to_regclass('public.ks_free_access_profiles')::text AS free_profiles,
       EXISTS (
         SELECT 1
           FROM information_schema.columns
          WHERE table_schema = 'public'
            AND table_name = 'ks_access_tickets'
            AND column_name = 'redeemed_session_id'
       ) AS has_redeemed_session`
  );
  const row = probe.rows[0];
  if (row?.batches && row?.completions && row?.tickets && row?.free_profiles && row?.has_redeemed_session) {
    return;
  }
  for (const stmt of REWARD_SCHEMA_STATEMENTS) {
    await dbQuery(stmt);
  }
}

export async function ensureVersionAndAnalyticsSchema(dbQuery: DbQueryFn): Promise<void> {
  const probe = await dbQuery<{
    version_policy: string | null;
    blocked_versions: string | null;
    streaming_analytics: string | null;
    has_app_version: boolean;
  }>(
    `SELECT
       to_regclass('public.ks_version_policy')::text AS version_policy,
       to_regclass('public.ks_blocked_versions')::text AS blocked_versions,
       to_regclass('public.ks_streaming_analytics')::text AS streaming_analytics,
       EXISTS (
         SELECT 1
           FROM information_schema.columns
          WHERE table_schema = 'public'
            AND table_name = 'ks_sessions'
            AND column_name = 'app_version'
       ) AS has_app_version`
  );
  const row = probe.rows[0];
  if (row?.version_policy && row?.blocked_versions && row?.streaming_analytics && row?.has_app_version) {
    return;
  }
  for (const stmt of VERSION_AND_ANALYTICS_SCHEMA_STATEMENTS) {
    await dbQuery(stmt);
  }
}


