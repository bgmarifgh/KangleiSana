import pg from "pg";

const { Pool } = pg;

let pool: pg.Pool | null = null;

export function getPool(): pg.Pool {
  if (pool) return pool;
  const connectionString = process.env.NEON_DATABASE_URL?.trim();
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
