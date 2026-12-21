import { fileURLToPath } from 'node:url';
import pg from 'pg';
import { watchConfig } from './config.ts';
import { readAmounts } from './daily.ts';
import { anthropicMeals } from './meal.ts';
import { readBodySizeOnTv, readProfile } from './profile.ts';
import { Heckler } from './quips.ts';
import { startServer } from './server.ts';
import { localDate } from './status.ts';
import { migrate, Store } from './store.ts';

const token = process.env.HUB_TOKEN ?? '';
if (token.length < 16) throw new Error('HUB_TOKEN must be at least 16 characters');
const timeZone = process.env.HUB_TZ || 'America/Chicago';
localDate(new Date(), timeZone); // Throws now if the time zone is misspelled.
const profile = readProfile(process.env);

const apiKey = process.env.ANTHROPIC_API_KEY?.trim();

const config = watchConfig();
const daily = readAmounts(process.env, 'HUB_DAILY', config.current);
const targets = readAmounts(process.env, 'HUB_TARGETS', config.current);
const pool = new pg.Pool();
pool.on('error', (error) => console.error('database connection lost:', error.message));
await migrate(pool);

const server = await startServer({
  config,
  store: new Store(pool),
  heckler: new Heckler(() => config.current.quips),
  timeZone,
  now: () => new Date(),
  daily,
  targets,
  ...(profile ? { profile } : {}),
  bodySizeOnTv: readBodySizeOnTv(process.env),
  ...(apiKey ? { meals: anthropicMeals(apiKey) } : {}),
  appsDir: fileURLToPath(new URL('../../apps/', import.meta.url)),
  token,
  host: process.env.HUB_HOST || '127.0.0.1',
  port: 8080,
  grpcPort: 8081,
});
console.log(`hub ready: web ${server.port}, gRPC ${server.grpcPort}, time zone ${timeZone}`);
console.log(
  profile ? 'profile set: comparisons on' : 'no profile in .env: only the step comparison',
);
if (daily.size > 0) console.log(`counted every day: ${[...daily.keys()].join(', ')}`);
if (targets.size > 0) console.log(`daily targets: ${[...targets.keys()].join(', ')}`);
console.log(apiKey ? 'meal photos on' : 'no ANTHROPIC_API_KEY in .env: meal photos off');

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
