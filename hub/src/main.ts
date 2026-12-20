import pg from 'pg';
import { watchConfig } from './config.ts';
import { Heckler } from './quips.ts';
import { startServer } from './server.ts';
import { localDate } from './status.ts';
import { migrate, Store } from './store.ts';

const token = process.env.HUB_TOKEN ?? '';
if (token.length < 16) throw new Error('HUB_TOKEN must be at least 16 characters');
const timeZone = process.env.HUB_TZ || 'America/Chicago';
localDate(new Date(), timeZone); // Throws now if the time zone is misspelled.

const config = watchConfig();
const pool = new pg.Pool();
pool.on('error', (error) => console.error('database connection lost:', error.message));
await migrate(pool);

const server = await startServer({
  config,
  store: new Store(pool),
  heckler: new Heckler(() => config.current.quips),
  timeZone,
  now: () => new Date(),
  token,
  host: process.env.HUB_HOST || '127.0.0.1',
  port: 8080,
  grpcPort: 8081,
});
console.log(`hub ready: web ${server.port}, gRPC ${server.grpcPort}, time zone ${timeZone}`);

let stopping = false;
for (const signal of ['SIGINT', 'SIGTERM'] as const) {
  process.on(signal, async () => {
    if (stopping) return;
    stopping = true;
    config.close();
    await server.close();
    await pool.end();
  });
}
