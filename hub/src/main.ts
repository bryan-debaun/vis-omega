import { fileURLToPath } from 'node:url';
import pg from 'pg';
import { readCharts } from './charts.ts';
import { watchConfig } from './config.ts';
import { readAmounts } from './daily.ts';
import { listed } from './exercise-messages.ts';
import { loadExercises } from './exercises.ts';
import { watchFeed } from './feed.ts';
import { anthropicMeals } from './meal.ts';
import { readBodySizeOnTv, readProfile } from './profile.ts';
import { Heckler } from './quips.ts';
import { buildReports, Refresher, readLogins, refreshReports, setLogins } from './reports.ts';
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
// Every query here is short, and compiling one takes longer than running it.
const pool = new pg.Pool({ options: '-c jit=off' });
pool.on('error', (error) => console.error('database connection lost:', error.message));
await migrate(pool);
const store = new Store(pool);
await store.saveDaily(daily, localDate(new Date(), timeZone));
const exercises = loadExercises();
await store.saveExercises(listed(exercises));
await buildReports(pool, timeZone);
const logins = readLogins(process.env);
await setLogins(pool, logins, timeZone);
const reports = new Refresher({ refresh: () => refreshReports(pool) });
void reports.start();

// A study app can fill a tracker; see .env.example.
const feedUrl = process.env.HUB_FEED_URL?.trim();
const feedTracker = process.env.HUB_FEED_TRACKER?.trim() || 'italian';
if (feedUrl && !config.current.trackers.some((t) => t.id === feedTracker)) {
  throw new Error(`HUB_FEED_TRACKER names no tracker: ${feedTracker}`);
}
const stopFeed = feedUrl
  ? watchFeed({
      url: feedUrl,
      token: process.env.HUB_FEED_TOKEN?.trim() ?? '',
      trackerId: feedTracker,
      store,
      today: () => localDate(new Date(), timeZone),
      now: () => new Date(),
    })
  : undefined;

const server = await startServer({
  config,
  store,
  exercises,
  charts: () => readCharts(pool),
  heckler: new Heckler(() => config.current.quips),
  timeZone,
  now: () => new Date(),
  daily,
  targets,
  ...(profile ? { profile } : {}),
  bodySizeOnTv: readBodySizeOnTv(process.env),
  ...(apiKey ? { meals: anthropicMeals(apiKey) } : {}),
  onArchived: () => reports.changed(),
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
console.log(`${exercises.all.length} exercises to search`);
console.log(logins.reports ? 'reports login on' : 'no REPORTS_PASSWORD in .env: reports login off');
console.log(apiKey ? 'meal photos on' : 'no ANTHROPIC_API_KEY in .env: meal photos off');

let stopping = false;
for (const signal of ['SIGINT', 'SIGTERM'] as const) {
  process.on(signal, async () => {
    if (stopping) return;
    stopping = true;
    stopFeed?.();
    config.close();
    await server.close();
    await reports.close();
    await pool.end();
  });
}
