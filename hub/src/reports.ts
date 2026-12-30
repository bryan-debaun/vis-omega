import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import pg from 'pg';

const VIEWS = new URL('../reports/views.sql', import.meta.url);

/**
 * Rebuilds the "reports" schema if the views or the time zone changed, and says whether it did. It
 * holds nothing that can't be worked out again. The new views are empty until [Refresher] runs.
 */
export async function buildReports(pool: pg.Pool, timeZone: string): Promise<boolean> {
  // Without \r, or the same file checked out on Windows would count as another version.
  const views = (await readFile(VIEWS, 'utf8')).replaceAll('\r', '');
  const sql = views.replaceAll("'{{TIME_ZONE}}'", pg.escapeLiteral(timeZone));
  const version = createHash('md5').update(sql).digest('hex');
  const client = await pool.connect();
  try {
    await client.query('begin');
    await client.query('select pg_advisory_xact_lock(7303)');
    const { rows } = await client.query<{ version: string | null }>(
      `select obj_description(oid, 'pg_namespace') as version from pg_namespace
       where nspname = 'reports'`,
    );
    const stale = rows[0]?.version !== version;
    if (stale) {
      await client.query('drop schema if exists reports cascade');
      await client.query(sql);
      await client.query('grant select on all tables in schema reports to public');
      await client.query(`comment on schema reports is ${pg.escapeLiteral(version)}`);
    }
    await client.query('commit');
    return stale;
  } catch (error) {
    await client.query('rollback');
    throw error;
  } finally {
    client.release();
  }
}

/** Refreshes the slow views one by one, in the order views.sql makes them. */
export async function refreshReports(pool: pg.Pool): Promise<void> {
  const { rows } = await pool.query<{ name: string }>(
    `select format('%I.%I', nspname, relname) as name
     from pg_class c join pg_namespace n on n.oid = c.relnamespace
     where nspname = 'reports' and relkind = 'm' order by c.oid`,
  );
  for (const { name } of rows) {
    await pool.query(`refresh materialized view ${name}`);
    await pool.query(`analyze ${name}`);
  }
}

const MINUTE_MS = 60_000;

export type RefresherOptions = {
  refresh: () => Promise<void>;
  /** How long to wait for the rest, because a phone sends its records in many batches. */
  settleMs?: number;
  /** The least time between two refreshes. One takes a Raspberry Pi about a minute. */
  everyMs?: number;
  log?: (message: string) => void;
};

/** Refreshes the reports at the start, and after new records arrive. */
export class Refresher {
  readonly #options: Required<RefresherOptions>;
  #timer: NodeJS.Timeout | undefined;
  #running: Promise<void> = Promise.resolve();
  #lastStart = Number.NEGATIVE_INFINITY;

  constructor(options: RefresherOptions) {
    this.#options = {
      settleMs: 2 * MINUTE_MS,
      everyMs: 60 * MINUTE_MS,
      log: console.log,
      ...options,
    };
  }

  /** Refreshes now, in the background. */
  start(): Promise<void> {
    this.#running = this.#running.then(async () => {
      this.#lastStart = Date.now();
      try {
        await this.#options.refresh();
        const seconds = Math.round((Date.now() - this.#lastStart) / 1000);
        this.#options.log(`reports refreshed in ${seconds} s`);
      } catch (error) {
        this.#options.log(`reports not refreshed: ${(error as Error).message}`);
      }
    });
    return this.#running;
  }

  /** Call this when something new arrived. */
  changed(): void {
    if (this.#timer) return;
    const { settleMs, everyMs } = this.#options;
    const wait = Math.max(settleMs, this.#lastStart + everyMs - Date.now());
    this.#timer = setTimeout(() => {
      // Cleared first, so records that arrive during a refresh get the next one.
      this.#timer = undefined;
      void this.start();
    }, wait);
    this.#timer.unref();
  }

  /** Waits for a refresh that is running, and starts no more. */
  async close(): Promise<void> {
    clearTimeout(this.#timer);
    await this.#running;
  }
}

/** The passwords from .env. Empty means that login is off. */
export type Logins = { reports: string; metabase: string };

export function readLogins(env: Record<string, string | undefined>): Logins {
  const read = (name: string) => {
    const password = env[name]?.trim() ?? '';
    if (password && password.length < 16) throw new Error(`${name} must be at least 16 characters`);
    return password;
  };
  return { reports: read('REPORTS_PASSWORD'), metabase: read('METABASE_PASSWORD') };
}

/**
 * Makes the logins match .env: "reports" can only read the schema of that name, and "metabase" owns
 * the database Metabase keeps its own charts and settings in. Safe to repeat.
 */
export async function setLogins(pool: pg.Pool, logins: Logins, timeZone: string): Promise<void> {
  const exists = async (table: 'pg_roles' | 'pg_database', column: string, name: string) =>
    (await pool.query(`select 1 from ${table} where ${column} = $1`, [name])).rowCount !== 0;
  for (const [role, password] of Object.entries(logins)) {
    const known = await exists('pg_roles', 'rolname', role);
    if (!known && password) await pool.query(`create role ${role}`);
    if (password) {
      await pool.query(`alter role ${role} login password ${pg.escapeLiteral(password)}`);
    } else if (known) {
      await pool.query(`alter role ${role} nologin`);
    }
  }
  if (logins.reports) {
    await pool.query('alter role reports connection limit 15');
    for (const setting of [
      'default_transaction_read_only = on',
      `statement_timeout = '60s'`,
      `timezone = ${pg.escapeLiteral(timeZone)}`,
      // Compiling these queries takes longer than running them.
      'jit = off',
    ]) {
      await pool.query(`alter role reports set ${setting}`);
    }
  }
  if (logins.metabase && !(await exists('pg_database', 'datname', 'metabase'))) {
    await pool.query('create database metabase owner metabase');
    await pool.query('revoke connect on database metabase from public');
  }
}
