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
  pool = new Pool({
    connectionString,
    ssl: { rejectUnauthorized: true },
    max: 10,
  });
  return pool;
}

export async function query<T extends pg.QueryResultRow = pg.QueryResultRow>(
  text: string,
  params: unknown[] = []
): Promise<pg.QueryResult<T>> {
  return getPool().query<T>(text, params);
}
