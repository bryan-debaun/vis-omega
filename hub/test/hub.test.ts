import { createHash, randomUUID } from 'node:crypto';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { create } from '@bufbuild/protobuf';
import { timestampFromDate } from '@bufbuild/protobuf/wkt';
import {
  type Client,
  Code,
  ConnectError,
  createClient,
  type Interceptor,
} from '@connectrpc/connect';
import { createConnectTransport, createGrpcTransport } from '@connectrpc/connect-node';
import { PostgreSqlContainer, type StartedPostgreSqlContainer } from '@testcontainers/postgresql';
import pg from 'pg';
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  type GetChartsResponse,
  GetChartsResponseSchema,
  HubService,
  MealKind,
  Sport,
  StepKind,
  TrackerState,
} from '../gen/visomega/v1/hub_pb.js';
import { ChartsNotReady } from '../src/charts.ts';
import { type Config, type ConfigSource, loadConfig } from '../src/config.ts';
import type { Daily, Targets } from '../src/daily.ts';
import { listed } from '../src/exercise-messages.ts';
import { loadExercises } from '../src/exercises.ts';
import { MealError, type MealReader } from '../src/meal.ts';
import { Heckler } from '../src/quips.ts';
import { startServer } from '../src/server.ts';
import { migrate, Store } from '../src/store.ts';
import { entryId } from '../src/workouts.ts';

const TOKEN = 'a-token-only-for-tests';
// With everything on the screens, whatever the real settings hide.
const config: Config = (({ trackers, quips }) => ({
  trackers: trackers.map((t) => ({ ...t, hidden: false })),
  quips,
}))(loadConfig());
const exercises = loadExercises();
const charts = vi.fn<() => Promise<GetChartsResponse>>();
// Stands in for the file watcher, so a test can change the config while the hub runs.
let live: Config = config;
const listeners = new Set<() => void>();
const source: ConfigSource = {
  get current() {
    return live;
  },
  onChange: (listener) => void listeners.add(listener),
};
const changeConfig = (next: Config) => {
  live = next;
  for (const listener of listeners) listener();
};
let container: StartedPostgreSqlContainer;
let admin: pg.Pool;
let pool: pg.Pool;
let server: Awaited<ReturnType<typeof startServer>>;
let hub: Client<typeof HubService>;
let now: Date;
let appsDir: string;
// Stands in for Anthropic's API, so no test sends a photo or spends money.
let meals: MealReader | undefined;
let daily: Daily | undefined;
let targets: Targets | undefined;
let bodySizeOnTv = false;
let archived = 0;

const withToken =
  (token: string): Interceptor =>
  (next) =>
  (request) => {
    request.header.set('authorization', `Bearer ${token}`);
    return next(request);
  };
const webClient = (token = TOKEN) =>
  createClient(
    HubService,
    createConnectTransport({
      httpVersion: '1.1',
      baseUrl: `http://127.0.0.1:${server.port}`,
      interceptors: [withToken(token)],
    }),
  );

beforeAll(async () => {
  container = await new PostgreSqlContainer('postgres:17-alpine').start();
  admin = new pg.Pool({ connectionString: container.getConnectionUri() });
});
afterAll(async () => {
  await admin?.end();
  await container?.stop();
});

beforeEach(async () => {
  // Entries cannot be deleted, so every test gets its own database.
  const name = `t_${randomUUID().replaceAll('-', '')}`;
  await admin.query(`create database ${name}`);
  const url = new URL(container.getConnectionUri());
  url.pathname = `/${name}`;
  pool = new pg.Pool({ connectionString: url.href });
  await migrate(pool);
  await migrate(pool); // Every restart runs this again.
  now = new Date('2026-12-20T18:00:00Z');
  live = config;
  listeners.clear();
  meals = undefined;
  daily = undefined;
  targets = undefined;
  bodySizeOnTv = false;
  appsDir = await mkdtemp(path.join(tmpdir(), 'vis-omega-apps-'));
  const store = new Store(pool);
  await store.saveExercises(listed(exercises));
  await store.saveExercises(listed(exercises)); // Every restart runs this again, too.
  server = await startServer({
    appsDir,
    config: source,
    store,
    exercises,
    charts,
    heckler: new Heckler(() => source.current.quips),
    onArchived: () => {
      archived++;
    },
    timeZone: 'America/Chicago',
    now: () => now,
    // A made-up person, so the comparisons have someone to compare.
    profile: { birthMonth: '1993-03', sex: 'male', country: 'US', heightIn: 70 },
    get bodySizeOnTv() {
      return bodySizeOnTv;
    },
    get targets() {
      return targets;
    },
    get daily() {
      return daily;
    },
    get meals() {
      return meals;
    },
    token: TOKEN,
    host: '127.0.0.1',
    port: 0,
    grpcPort: 0,
  });
  hub = webClient();
  return async () => {
    await server.close();
    await pool.end();
    await rm(appsDir, { recursive: true });
  };
});

const pushups = (value: number) => ({
  id: randomUUID(),
  trackerId: 'strength',
  metricId: 'pushups',
  value,
  source: 'phone',
});
async function log(trackerId: string, metricId: string, value: number, at = now, source = 'phone') {
  const occurredAt = timestampFromDate(at);
  await hub.logEntry({
    entry: { id: randomUUID(), trackerId, metricId, value, occurredAt, source },
  });
}
const daysAgo = (days: number) => new Date(now.getTime() - days * 86_400_000);
async function today(client = hub) {
  for await (const snapshot of client.watchToday({})) return snapshot;
  throw new Error('the stream ended early');
}
const statusOf = async (id: string) => (await today()).statuses.find((s) => s.trackerId === id);
const codeOf = (work: Promise<unknown>) =>
  work.then(
    () => 'ok',
    (error) => Code[ConnectError.from(error).code],
  );

it('refuses a wrong token', async () => {
  expect(await codeOf(webClient('wrong').listTrackers({}))).toBe('Unauthenticated');
  expect(await codeOf(today(webClient('wrong')))).toBe('Unauthenticated');
});

it('answers standard gRPC as well as browsers', async () => {
  const grpc = createClient(
    HubService,
    createGrpcTransport({
      baseUrl: `http://127.0.0.1:${server.grpcPort}`,
      interceptors: [withToken(TOKEN)],
    }),
  );
  await hub.logEntry({ entry: pushups(20) });
  expect((await grpc.listTrackers({})).trackers.map((t) => t.id)).toContain('italian');
  expect((await today(grpc)).entries[0]?.value).toBe(20);
});

describe('logging', () => {
  it('adds up the day, and records a retried entry once', async () => {
    const entry = pushups(15);
    await hub.logEntry({ entry: pushups(20) });
    await hub.logEntry({ entry });
    await hub.logEntry({ entry });
    const status = await statusOf('strength');
    expect(status).toMatchObject({ state: TrackerState.DONE, values: { pushups: 35 } });
  });

  it('corrects an entry, then undoes the correction', async () => {
    const [wrong, right] = [pushups(200), pushups(20)];
    await hub.logEntry({ entry: wrong });
    await hub.logEntry({ entry: right, replaces: wrong.id });
    await hub.logEntry({ entry: right, replaces: wrong.id });
    expect((await statusOf('strength'))?.values.pushups).toBe(20);
    const undo = { id: randomUUID(), entryId: right.id };
    await hub.undoEntry(undo);
    await hub.undoEntry(undo);
    expect((await today()).entries).toEqual([]);
    expect((await statusOf('strength'))?.state).toBe(TrackerState.NOT_STARTED);
  });

  it('refuses to change an entry twice, or one that is not there', async () => {
    const entry = pushups(20);
    await hub.logEntry({ entry });
    const undo = (entryId: string) => codeOf(hub.undoEntry({ id: randomUUID(), entryId }));
    expect(await undo(entry.id)).toBe('ok');
    expect(await undo(entry.id)).toBe('FailedPrecondition');
    expect(await undo(randomUUID())).toBe('FailedPrecondition');
    expect(await codeOf(hub.logEntry({ entry: pushups(5), replaces: entry.id }))).toBe(
      'FailedPrecondition',
    );
  });

  it('counts any exercise as strength, and keeps each count apart', async () => {
    await log('strength', 'pullups', 8, daysAgo(1));
    await log('strength', 'dips', 12);
    const status = await statusOf('strength');
    expect(status).toMatchObject({ state: TrackerState.DONE, values: { dips: 12 } });
    expect(status?.values.pullups).toBeUndefined();
    const { trackers } = await hub.listTrackers({});
    const sets = (id: string) => trackers.find((t) => t.id === id)?.metrics.map((m) => m.sets);
    expect(new Set(sets('strength'))).toEqual(new Set([true]));
    expect(sets('water')).toEqual([false]);
  });

  it('keeps which kind of workout it was, listed or not', async () => {
    const run = { id: randomUUID(), trackerId: 'workout', metricId: 'distance', value: 5 };
    const send = (activity: string, change = {}) =>
      hub.logEntry({ entry: { ...run, source: 'phone', activity, ...change } });
    expect((await send('running')).entry?.activity).toBe('running');
    await send('golf', { id: randomUUID() });
    await log('workout', 'minutes', 30);
    const kinds = (await today()).entries.map((e) => e.activity);
    expect(kinds.sort()).toEqual(['', 'golf', 'running']);
    expect(await codeOf(send('Running!', { id: randomUUID() }))).toBe('InvalidArgument');
    expect(
      await codeOf(send('running', { id: randomUUID(), trackerId: 'steps', metricId: 'steps' })),
    ).toBe('InvalidArgument');
    const listed = (await hub.listTrackers({})).trackers;
    expect(listed.find((t) => t.id === 'workout')?.activities).toContain('erging');
    expect(listed.find((t) => t.id === 'steps')?.activities).toEqual([]);
  });

  it('keeps the newest weight until there is another', async () => {
    await log('weight', 'weight', 181.5, daysAgo(3));
    await log('weight', 'weight', 183, daysAgo(5));
    expect((await statusOf('weight'))?.values.weight).toBe(181.5);
  });

  it('counts a late evening toward that day', async () => {
    now = new Date('2026-12-21T05:30:00Z'); // 11:30 pm on the 20th in Kansas.
    await log('italian', 'minutes', 10);
    expect((await today()).date).toBe('2026-12-20');
    now = new Date('2026-12-21T06:30:00Z');
    expect((await today()).date).toBe('2026-12-21');
    expect(await statusOf('italian')).toMatchObject({ state: TrackerState.DUE, values: {} });
  });

  it.each([
    ['an unknown tracker', { trackerId: 'naps' }],
    ['an unknown metric', { metricId: 'miles' }],
    ['a bad id', { id: '1' }],
    ['zero', { value: 0 }],
    ['not a number', { value: Number.NaN }],
    ['no source', { source: '' }],
    ['the future', { occurredAt: timestampFromDate(new Date('2026-12-22T18:00:00Z')) }],
  ])('refuses %s', async (_name, change) => {
    const work = hub.logEntry({ entry: { ...pushups(5), ...change } });
    expect(await codeOf(work)).toBe('InvalidArgument');
  });

  it('cannot be rewritten, even with SQL', async () => {
    await hub.logEntry({ entry: pushups(20) });
    await expect(pool.query('update entries set value = 500')).rejects.toThrow(/append-only/);
    await expect(pool.query('delete from entries')).rejects.toThrow(/append-only/);
  });
});

it('pushes a change to an open screen', async () => {
  const seen: (number | undefined)[] = [];
  for await (const { statuses } of hub.watchToday({})) {
    seen.push(statuses.find((s) => s.trackerId === 'strength')?.values.pushups);
    if (seen.length === 2) break;
    await hub.logEntry({ entry: pushups(20) });
  }
  expect(seen).toEqual([undefined, 20]);
});

it('uses a new cadence at once, and tells an open screen', async () => {
  await log('strength', 'pushups', 10, daysAgo(2));
  const seen: (TrackerState | undefined)[] = [];
  for await (const { statuses } of hub.watchToday({})) {
    seen.push(statuses.find((s) => s.trackerId === 'strength')?.state);
    if (seen.length === 2) break;
    changeConfig({
      ...config,
      trackers: config.trackers.map((t) => (t.id === 'strength' ? { ...t, everyDays: 3 } : t)),
    });
  }
  expect(seen).toEqual([TrackerState.OVERDUE, TrackerState.RESTING]);
  const listed = (await hub.listTrackers({})).trackers.find((t) => t.id === 'strength');
  expect(listed?.everyDays).toBe(3);
});

it('mocks what is overdue, and stops once it is done', async () => {
  await log('music', 'minutes', 30, daysAgo(10));
  const roast = (await hub.getQuips({ count: 8 })).quips;
  expect(roast.every((q) => q.trackerId === 'music')).toBe(true);
  expect(roast.some((q) => q.text.startsWith('9 days off'))).toBe(true);
  await log('music', 'minutes', 5);
  expect((await hub.getQuips({ count: 1 })).quips[0]?.trackerId).toBe('');
  expect(await codeOf(hub.getQuips({ count: 0 }))).toBe('InvalidArgument');
});

it('gives history by day, with each source kept apart', async () => {
  await log('italian', 'words', 13000, daysAgo(2), 'duolingo');
  await log('italian', 'words', 900, daysAgo(1), 'rosetta');
  await log('strength', 'pushups', 10, daysAgo(1));
  await log('strength', 'pushups', 15, daysAgo(1));
  const range = { from: '2026-12-01', to: '2026-12-20' };
  const words = await hub.getHistory({ trackerId: 'italian', metricId: 'words', ...range });
  expect(words.points).toMatchObject([
    { date: '2026-12-18', value: 13000, source: 'duolingo' },
    { date: '2026-12-19', value: 900, source: 'rosetta' },
  ]);
  const reps = { trackerId: 'strength', metricId: 'pushups', ...range };
  expect((await hub.getHistory(reps)).points).toMatchObject([{ date: '2026-12-19', value: 25 }]);
  expect(await codeOf(hub.getHistory({ ...reps, from: '2026-02-30' }))).toBe('InvalidArgument');
});

it('counts a daily amount without logging it, until something is logged', async () => {
  const mind = async () => (await hub.getCard({})).groups.find((g) => g.group === 'Mind')?.rating;
  expect(await mind()).toBe(0);

  daily = new Map([['music', { minutes: 30 }]]);
  expect(await statusOf('music')).toMatchObject({
    state: TrackerState.DONE,
    values: { minutes: 30 },
  });
  expect(await mind()).toBe(50); // music in full; no Italian
  expect((await today()).entries).toEqual([]);

  await log('music', 'minutes', 40);
  expect((await statusOf('music'))?.values).toEqual({ minutes: 40 });
});

it('scores the days that add up to a target', async () => {
  targets = new Map([['food', { protein: 100 }]]);
  await log('food', 'protein', 60);
  await log('food', 'protein', 40); // 100 with the last one
  await log('food', 'protein', 99, daysAgo(1)); // just short
  const { groups } = await hub.getCard({});
  // No weigh-in, food on 2 of 14 days, the target on 1: (0 + 2/14 + 1/14) / 3
  expect(groups.find((g) => g.group === 'Body and fuel')?.rating).toBe(7);
  const food = (await hub.listTrackers({})).trackers.find((t) => t.id === 'food');
  expect(food?.metrics.map((m) => [m.id, m.target])).toEqual([
    ['calories', 0],
    ['protein', 100],
  ]);
});

describe('exercises', () => {
  const find = async (query: string, more: { group?: string; bodyweight?: boolean } = {}) =>
    (await hub.findExercises({ query, bodyweight: true, ...more })).exercises;
  const set = (exerciseId: string, metricId: string, value: number, occurredAt = now) => ({
    id: randomUUID(),
    trackerId: 'strength',
    metricId,
    value,
    source: 'phone',
    occurredAt: timestampFromDate(occurredAt),
    exerciseId,
  });

  it('are found, logged and remembered', async () => {
    const [hold] = await find('hollow hold');
    expect(hold).toMatchObject({
      name: 'Hollow Hold',
      mainGroups: ['Core › Abdominals'],
      trackerId: 'strength',
      metricId: 'hold',
      held: true,
      source: { name: 'wger', license: 'CC0', author: 'Behrooz' },
    });
    expect(hold?.last).toBeUndefined();
    const id = hold?.id ?? '';
    await hub.logEntry({ entry: set(id, 'hold', 20, daysAgo(3)) });
    for (const [i, seconds] of [30, 25].entries()) {
      await hub.logEntry({ entry: set(id, 'hold', seconds, new Date(+daysAgo(1) + i * 60_000)) });
    }
    expect((await find('hollow hold'))[0]?.last?.amounts).toEqual([30, 25]);
    // Looking through a group starts with what was done before.
    const core = await hub.findExercises({ group: 'core', bodyweight: true });
    expect(core.exercises[0]?.name).toBe('Hollow Hold');
    expect([core.exercises.length, core.more]).toEqual([30, true]);
    const { entries } = await hub.listEntries({ date: '2026-12-19' });
    expect(entries.map((e) => e.exerciseName)).toEqual(['Hollow Hold', 'Hollow Hold']);
    expect((await statusOf('strength'))?.values).toEqual({});
  });

  it('name the narrowest groups, once', async () => {
    const [found] = await find('bicycle crunch');
    expect(found?.mainGroups).toEqual(['Core › Abdominals › Obliques']);
  });

  it('count push-ups together, however they were logged', async () => {
    await hub.logEntry({ entry: pushups(12) });
    const [found] = await find('push ups');
    expect(found).toMatchObject({ name: 'Push-Up', metricId: 'pushups', held: false });
    expect(found?.last?.amounts).toEqual([12]);
    await hub.logEntry({ entry: set(found?.id ?? '', 'pushups', 8) });
    expect((await statusOf('strength'))?.values).toMatchObject({ pushups: 20 });
  });

  it.each([
    ['reps without an exercise', '', 'reps', /needs an exercise/],
    ['an exercise that is not there', 'free/Nope', 'reps', /no such exercise/],
    ['reps for a hold', 'free/Plank', 'reps', /counted in "hold"/],
  ])('refuses %s', async (_name, id, metric, message) => {
    await expect(hub.logEntry({ entry: set(id, metric, 5) })).rejects.toThrow(message);
  });

  it('refuses a group that is not there, and an essay', async () => {
    await expect(find('', { group: 'wings' })).rejects.toThrow(/no group "wings"/);
    await expect(find('x'.repeat(201))).rejects.toThrow(/200 characters/);
  });
});

it('gives the charts, or says why there are none yet', async () => {
  charts.mockResolvedValueOnce(create(GetChartsResponseSchema, { upTo: 'Dec 20, 9:12 PM' }));
  expect((await hub.getCharts({})).upTo).toBe('Dec 20, 9:12 PM');
  charts.mockRejectedValueOnce(new ChartsNotReady('Try again in a minute.'));
  await expect(hub.getCharts({})).rejects.toThrow(/failed_precondition.*in a minute/);
});

it('keeps a hidden tracker off the screens, and counts it', async () => {
  changeConfig({
    ...config,
    trackers: config.trackers.map((t) => ({ ...t, hidden: t.id === 'food' })),
  });
  daily = new Map([['food', { calories: 2000, protein: 120 }]]);
  targets = new Map([['food', { protein: 100 }]]);
  expect((await hub.listTrackers({})).trackers.map((t) => t.id)).not.toContain('food');
  expect(await statusOf('food')).toBeUndefined();
  await log('food', 'protein', 60, daysAgo(1)); // a real entry wins, so this day falls short
  const { groups } = await hub.getCard({});
  // No weigh-in, food every day, the target on 13 of 14: (0 + 1 + 13/14) / 3
  expect(groups.find((g) => g.group === 'Body and fuel')?.rating).toBe(64);
});

it('scores the last two weeks and compares with people like you', async () => {
  for (const day of [0, 1, 2]) {
    await log('resting_hr', 'bpm', 57, daysAgo(day), 'fitbit');
    await log('steps', 'steps', 5000, daysAgo(day), 'fitbit');
    // A second app counting the same walk must not double it.
    await log('steps', 'steps', 3000, daysAgo(day), 'google-fit');
  }
  await log('workout', 'minutes', 30, daysAgo(20)); // Too long ago to count.
  const card = await hub.getCard({});
  expect(card.windowDays).toBe(14);
  expect(card.restingBpm).toBe(57);
  // Steps on 3 of 14 days; no workout in the window.
  expect(card.groups.find((g) => g.group === 'Engine')?.rating).toBe(11);
  expect(card.groups.map((g) => g.group)).toEqual([
    'Engine',
    'Strength',
    'Body and fuel',
    'Mind',
    'Recovery',
  ]);
  expect(card.facts.map((f) => [f.trackerId, f.headline, f.text])).toEqual([
    ['resting_hr', 'Top 15%', 'Your 57 bpm resting is lower than about 85% of them.'],
    ['steps', '+5%', '5,000 steps a day against 4,774.'],
  ]);
});

it('compares body size on your own screen, and on the TV only if allowed', async () => {
  const shown = async (onlyYou: boolean) =>
    (await hub.getCard({ onlyYou })).facts.map((f) => f.trackerId);
  await log('weight', 'weight', 180, daysAgo(14)); // A day too old to count.
  expect(await shown(true)).toEqual([]);
  await log('weight', 'weight', 180, daysAgo(13));
  expect(await shown(true)).toEqual(['weight']);
  expect(await shown(false)).toEqual([]);
  bodySizeOnTv = true;
  expect(await shown(false)).toEqual(['weight']);
});

describe('reading a meal', () => {
  const photo = new Uint8Array([0xff, 0xd8, 0xff, 0xe0]);
  const meal = {
    kind: 'label' as const,
    name: 'Granola bar',
    calories: 190,
    caloriesLow: 190,
    caloriesHigh: 190,
    proteinG: 4,
    servings: 2,
    basis: 'As printed.',
  };
  const usage = { model: 'test-model', inputTokens: 2000, outputTokens: 300 };

  it('returns the reading, keeps its cost, and logs no entry', async () => {
    let asked = '';
    meals = {
      read: async (_photo, note) => {
        asked = note;
        return { meal, usage };
      },
    };
    const read = await hub.readMeal({ photo, note: ' had two ' });
    expect(read).toMatchObject({ ...meal, kind: MealKind.LABEL });
    expect(asked).toBe('had two');
    const { rows } = await pool.query('select model, input_tokens, output_tokens from meal_reads');
    expect(rows).toEqual([{ model: 'test-model', input_tokens: 2000, output_tokens: 300 }]);
    expect((await today()).entries).toEqual([]);
  });

  it('says so when there is no API key', async () => {
    expect(await codeOf(hub.readMeal({ photo }))).toBe('FailedPrecondition');
  });

  it('refuses what is not a JPEG, or too much of it, before sending anything', async () => {
    let calls = 0;
    meals = {
      read: async () => {
        calls++;
        return { meal, usage };
      },
    };
    const huge = new Uint8Array(5 * 1024 * 1024 + 1);
    huge.set(photo);
    expect(await codeOf(hub.readMeal({ photo: new Uint8Array([1, 2]) }))).toBe('InvalidArgument');
    expect(await codeOf(hub.readMeal({ photo: huge }))).toBe('InvalidArgument');
    expect(await codeOf(hub.readMeal({ photo, note: 'x'.repeat(501) }))).toBe('InvalidArgument');
    expect(calls).toBe(0);
  });

  it('passes on why a photo could not be read', async () => {
    meals = { read: () => Promise.reject(new MealError('Too blurry.')) };
    await expect(hub.readMeal({ photo })).rejects.toThrow('Too blurry.');
  });
});

describe('foods to log again', () => {
  const oats = { name: 'Oats and milk', calories: 310, proteinG: 14 };
  const save = async (food: { id?: string; name: string; calories: number; proteinG: number }) => {
    const saved = await hub.saveFood({ food: { id: randomUUID(), ...food } });
    if (!saved.food) throw new Error('nothing came back');
    return saved.food;
  };
  const eat = (foodId: string, servings: number, value: number, at = now) =>
    hub.logEntry({
      entry: {
        id: randomUUID(),
        trackerId: 'food',
        metricId: 'calories',
        value,
        source: 'phone',
        occurredAt: timestampFromDate(at),
        foodId,
        servings,
      },
    });
  const names = async () => (await hub.listFoods({})).foods.map((f) => f.name);

  it('shows on the day what was eaten, and how much', async () => {
    const food = await save(oats);
    await eat(food.id, 0.5, 155);
    const { entries } = await today();
    expect(entries).toMatchObject([{ foodName: 'Oats and milk', servings: 0.5, value: 155 }]);
    expect((await statusOf('food'))?.values).toEqual({ calories: 155 });
  });

  it('lists the most recently eaten first', async () => {
    const first = await save(oats);
    await save({ name: 'Eggs', calories: 140, proteinG: 12 });
    now = new Date(Date.now() + 60_000);
    await eat(first.id, 1, 310);
    expect(await names()).toEqual(['Oats and milk', 'Eggs']);
  });

  it('corrects what is logged next, and leaves logged days alone', async () => {
    const food = await save(oats);
    await eat(food.id, 1, 310);
    await save({ id: food.id, name: 'Porridge', calories: 350, proteinG: 15 });
    expect((await hub.listFoods({})).foods).toMatchObject([{ name: 'Porridge', calories: 350 }]);
    expect((await today()).entries).toMatchObject([{ foodName: 'Porridge', value: 310 }]);
  });

  it('lists the same food once, but keeps one with other numbers apart', async () => {
    const food = await save(oats);
    expect((await save({ ...oats, name: ' oats and MILK ' })).id).toBe(food.id);
    await save({ ...oats, calories: 400 });
    expect(await names()).toHaveLength(2);
  });

  it('removes a food from the list but not from the day', async () => {
    const food = await save(oats);
    await eat(food.id, 1, 310);
    await hub.removeFood({ id: food.id });
    await hub.removeFood({ id: food.id });
    expect(await names()).toEqual([]);
    expect((await today()).entries).toMatchObject([{ foodName: 'Oats and milk' }]);
  });

  it('refuses what it could not log again', async () => {
    const bad = [
      { ...oats, name: '  ' },
      { ...oats, name: 'x'.repeat(81) },
      { ...oats, calories: 0 },
      { ...oats, proteinG: -1 },
    ];
    for (const food of bad) expect(await codeOf(save(food))).toBe('InvalidArgument');
    expect(await codeOf(eat(randomUUID(), 1, 100))).toBe('InvalidArgument');
    expect(await codeOf(eat((await save(oats)).id, 0, 100))).toBe('InvalidArgument');
  });
});

describe('past days', () => {
  const water = (at: Date) =>
    hub.logEntry({
      entry: {
        id: randomUUID(),
        trackerId: 'water',
        metricId: 'volume',
        value: 20,
        source: 'phone',
        occurredAt: timestampFromDate(at),
      },
    });

  it('lists what was logged on a day, and what was added to it later', async () => {
    // Late dinner on the 19th in Kansas, logged on the 20th.
    await water(new Date('2026-12-20T03:30:00Z'));
    await water(new Date('2026-12-20T17:00:00Z'));
    const { entries } = await hub.listEntries({ date: '2026-12-19' });
    expect(entries).toHaveLength(1);
    expect((await hub.listEntries({ date: '2026-12-20' })).entries).toHaveLength(1);
    await hub.undoEntry({ id: randomUUID(), entryId: entries[0]?.id ?? '' });
    expect((await hub.listEntries({ date: '2026-12-19' })).entries).toEqual([]);
  });

  it('refuses a date it cannot read, or one after today', async () => {
    expect(await codeOf(hub.listEntries({ date: '2026-13-01' }))).toBe('InvalidArgument');
    expect(await codeOf(hub.listEntries({ date: '2026-12-21' }))).toBe('InvalidArgument');
  });
});

describe('meals', () => {
  const calories = (meal: string, id = randomUUID()) => ({
    id,
    trackerId: 'food',
    metricId: 'calories',
    value: 300,
    source: 'phone',
    occurredAt: timestampFromDate(now),
    meal,
  });

  it('keeps the meal an entry was put in, and moves it to another', async () => {
    const first = await hub.logEntry({ entry: calories('breakfast') });
    expect((await today()).entries).toMatchObject([{ meal: 'breakfast' }]);
    await hub.logEntry({ entry: calories('lunch'), replaces: first.entry?.id });
    expect((await today()).entries).toMatchObject([{ meal: 'lunch', value: 300 }]);
    expect((await statusOf('food'))?.values).toEqual({ calories: 300 });
  });

  it('leaves the meal empty when none was chosen', async () => {
    await hub.logEntry({ entry: calories('') });
    expect((await today()).entries).toMatchObject([{ meal: '' }]);
  });

  it('refuses a meal it does not know', async () => {
    expect(await codeOf(hub.logEntry({ entry: calories('brunch') }))).toBe('InvalidArgument');
    expect(await codeOf(hub.logEntry({ entry: calories('Lunch') }))).toBe('InvalidArgument');
  });
});

describe('new versions of the apps', () => {
  const apk = Buffer.from('not really an APK');
  const publish = async (release: object) => {
    await writeFile(path.join(appsDir, 'phone-120.apk'), apk);
    await writeFile(path.join(appsDir, 'phone.json'), JSON.stringify(release));
  };
  const release = {
    versionCode: 120,
    versionName: '0.1.120',
    sha256: createHash('sha256').update(apk).digest('hex'),
  };
  const get = (where: string, token = TOKEN) =>
    fetch(`http://127.0.0.1:${server.port}${where}`, {
      headers: { authorization: `Bearer ${token}` },
    });

  it('offers what was published, and sends the whole file', async () => {
    await publish(release);
    const offered = (await hub.getAppRelease({ app: 'phone' })).release;
    expect(offered).toMatchObject({ versionCode: 120n, versionName: '0.1.120' });
    const response = await get(offered?.path ?? '');
    const body = Buffer.from(await response.arrayBuffer());
    expect(body.length).toBe(Number(offered?.size));
    expect(createHash('sha256').update(body).digest('hex')).toBe(offered?.sha256);
  });

  it('offers nothing when nothing was published, or the file is not there', async () => {
    expect((await hub.getAppRelease({ app: 'phone' })).release).toBeUndefined();
    await publish({ ...release, versionCode: 121 });
    expect((await hub.getAppRelease({ app: 'phone' })).release).toBeUndefined();
    expect((await get('/apps/phone-121.apk')).status).toBe(404);
  });

  it('wants the token, and gives out nothing but APKs', async () => {
    await publish(release);
    expect((await get('/apps/phone-120.apk', 'wrong')).status).toBe(401);
    for (const where of ['/apps/phone.json', '/apps/..%2f.env', '/apps/', '/apps/phone-1/x.apk']) {
      expect((await get(where)).status).toBe(404);
    }
    expect(await codeOf(hub.getAppRelease({ app: '../phone' }))).toBe('InvalidArgument');
  });
});

describe('the health archive', () => {
  const at = timestampFromDate(new Date('2026-12-20T12:00:00Z'));
  const later = timestampFromDate(new Date('2026-12-20T13:00:00Z'));
  const beat = (id: string, bpm: number, modifiedAt = at) => ({
    id,
    source: 'com.example',
    startedAt: at,
    endedAt: at,
    modifiedAt,
    data: JSON.stringify({ samples: [{ beatsPerMinute: bpm }], title: 'a "quoted", {odd} one' }),
  });
  const live = async () =>
    (await pool.query('select id, data from live_health_records order by id')).rows.map((r) => [
      r.id,
      r.data.samples[0].beatsPerMinute,
    ]);

  it('keeps each record once, and every version of an edited one', async () => {
    const send = (...records: ReturnType<typeof beat>[]) =>
      hub.archiveHealth({ type: 'HeartRate', records });
    expect((await send(beat('a', 60), beat('b', 70))).added).toBe(2);
    expect((await send(beat('a', 60), beat('b', 71, later))).added).toBe(1);
    expect(await live()).toEqual([
      ['a', 60],
      ['b', 71],
    ]);
    expect((await pool.query('select 1 from health_records')).rowCount).toBe(3);
    expect((await send(beat('a', 62))).added).toBe(1); // more detail, same modified time
    expect((await live())[0]).toEqual(['a', 62]);
  });

  it('hides a deleted record but keeps it', async () => {
    archived = 0;
    await hub.archiveHealth({ type: 'HeartRate', records: [beat('a', 60)] });
    await hub.archiveHealth({ type: 'HeartRate', records: [beat('a', 60)] }); // Nothing new.
    expect(archived).toBe(1);
    await hub.archiveHealth({ type: 'HeartRate', deletedIds: ['a'] });
    expect(archived).toBe(2);
    await hub.archiveHealth({ type: 'HeartRate', deletedIds: ['a'] });
    expect(await live()).toEqual([]);
    expect((await pool.query('select 1 from health_records')).rowCount).toBe(1);
    await expect(pool.query('delete from health_records')).rejects.toThrow('append-only');
  });

  it('shows a record that was deleted and put back', async () => {
    const type = 'HeartRate';
    const deletions = async () =>
      (await pool.query('select 1 from health_deletions where not mistaken')).rowCount;
    await hub.archiveHealth({ type, records: [beat('a', 60)] });
    // Health Connect lists an updated record as both, without saying which came first.
    await hub.archiveHealth({ type, records: [beat('a', 61, later)], deletedIds: ['a'] });
    expect(await live()).toEqual([['a', 61]]);
    expect(await deletions()).toBe(0);

    await hub.archiveHealth({ type, deletedIds: ['a'] });
    await hub.archiveHealth({ type, deletedIds: ['a'] });
    expect(await live()).toEqual([]);
    expect(await deletions()).toBe(1);

    const latest = timestampFromDate(new Date('2026-12-20T14:00:00Z'));
    await hub.archiveHealth({ type, records: [beat('a', 62, latest)] });
    expect(await live()).toEqual([['a', 62]]);
    await hub.archiveHealth({ type, deletedIds: ['a'] });
    expect(await live()).toEqual([]);
    expect(await deletions()).toBe(2);
  });

  it('refuses a batch with a mistake in it, whole', async () => {
    const send = (record: object) =>
      codeOf(
        hub.archiveHealth({
          type: 'HeartRate',
          records: [beat('a', 60), { ...beat('b', 1), ...record }],
        }),
      );
    expect(await send({ data: '[1]' })).toBe('InvalidArgument');
    expect(await send({ data: '{' })).toBe('InvalidArgument');
    expect(await send({ id: '' })).toBe('InvalidArgument');
    expect(await send({ modifiedAt: undefined })).toBe('InvalidArgument');
    expect(await live()).toEqual([]);
  });

  it('leaves trackers alone', async () => {
    await hub.archiveHealth({ type: 'Weight', records: [beat('a', 60)] });
    expect((await today()).entries).toEqual([]);
  });
});

describe('workouts left running', () => {
  const start = new Date('2026-12-20T15:00:00Z');
  const at = (minute: number) => new Date(start.getTime() + minute * 60_000);
  const source = 'com.example.watch';
  const record = (id: string, from: number, to: number, data: object, modified = to) => ({
    id,
    source,
    startedAt: timestampFromDate(at(from)),
    endedAt: timestampFromDate(at(to)),
    modifiedAt: timestampFromDate(at(modified)),
    data: JSON.stringify(data),
  });
  const each = (count: number, make: (minute: number) => ReturnType<typeof record>) =>
    Array.from({ length: count }, (_, minute) => make(minute));
  const session = (to: number, modified = to) =>
    record('w', 0, to, { title: 'Timed run', exerciseType: 56 }, modified);
  const send = (type: string, records: ReturnType<typeof record>[], deletedIds: string[] = []) =>
    hub.archiveHealth({ type, records, deletedIds });

  /** A workout as the phone sends it: the entries first, then the raw records. */
  async function workout({ length = 118, beats = 46, steps = 40, perMinute = 146 } = {}) {
    for (const [metricId, value] of [
      ['minutes', length],
      ['distance', 4.25],
    ] as const) {
      await hub.logEntry({
        entry: {
          id: entryId('w', metricId),
          trackerId: 'workout',
          metricId,
          value,
          occurredAt: timestampFromDate(start),
          source: 'fitbit',
          activity: 'running',
        },
      });
    }
    await send('ExerciseSession', [session(length)]);
    await send(
      'Steps',
      each(steps, (m) => record(`s${m}`, m, m + 1, { count: perMinute })),
    );
    await send(
      'Distance',
      each(steps, (m) => record(`d${m}`, m, m + 1, { distance: { meters: 100 } })),
    );
    await send(
      'HeartRate',
      each(beats, (m) => record(`h${m}`, m, m + 1, { samples: [] })),
    );
  }
  const values = async () => {
    const { entries } = await today();
    return Object.fromEntries(
      entries.filter((e) => e.trackerId === 'workout').map((e) => [e.metricId, e.value]),
    );
  };
  const checks = async () => (await today()).checks;
  const answer = (end: number, recorded = 118) =>
    hub.setWorkoutEnd({
      id: 'w',
      recordedEnd: timestampFromDate(at(recorded)),
      endedAt: timestampFromDate(at(end)),
    });

  it('gives entries the same id as the phone does', () => {
    // EntriesTest.kt checks the same one.
    expect(entryId('a-workout', 'minutes')).toBe('86486421-422d-3dfc-976f-e1f469c42b50');
  });

  it('asks about one whose heart rate stopped early, and trims it', async () => {
    await workout();
    const [check, ...others] = await checks();
    expect(others).toEqual([]);
    expect(check).toMatchObject({ id: 'w', title: 'Timed run', fromSteps: true });
    expect(check?.suggestedEnd).toEqual(timestampFromDate(at(40)));
    expect(await values()).toEqual({ minutes: 118, distance: 4.25 }); // nothing changes unasked

    await answer(39.5);
    await answer(39.5); // a retry
    expect(await values()).toEqual({ minutes: 39, distance: 3.95 });
    expect(await checks()).toEqual([]);
    const [entry] = (await today()).entries;
    expect(entry).toMatchObject({ source: 'fitbit', activity: 'running' });
    const raw = await pool.query(`select ended_at from live_health_records where id = 'w'`);
    expect(raw.rows).toEqual([{ ended_at: at(118) }]);
  });

  it('keeps one as it is when told to, and stops asking', async () => {
    await workout();
    await answer(118);
    expect(await checks()).toEqual([]);
    expect(await values()).toEqual({ minutes: 118, distance: 4.25 });
  });

  it('goes by the heart rate when there are few steps, as on a rower', async () => {
    await workout({ perMinute: 20 });
    expect(await checks()).toMatchObject([
      { fromSteps: false, suggestedEnd: timestampFromDate(at(46)) },
    ]);
  });

  it('says nothing about a normal one, one without heart rate, or one that just ended', async () => {
    await workout({ length: 47 });
    expect(await checks()).toEqual([]);
    await send('ExerciseSession', [record('quiet', 200, 230, { exerciseType: 56 })]);
    expect(await checks()).toEqual([]);
    await send('ExerciseSession', [session(118, 119)]);
    now = at(120);
    expect(await checks()).toEqual([]);
    now = at(134);
    expect(await checks()).toHaveLength(1);
  });

  it('follows a workout changed on the phone, and asks again about the new end', async () => {
    await workout();
    await answer(39.5);
    // Changed again without a new end: the answer still holds.
    await send('ExerciseSession', [session(118, 130)], ['w']);
    expect(await values()).toEqual({ minutes: 39, distance: 3.95 });

    await send('ExerciseSession', [session(30, 140)], ['w']);
    expect(await values()).toEqual({ minutes: 30, distance: 3 });
    expect(await codeOf(answer(20))).toBe('FailedPrecondition');

    await send('ExerciseSession', [session(100, 150)]);
    expect(await checks()).toHaveLength(1);
  });

  it('takes a deleted workout off, and puts it back if it returns', async () => {
    await workout({ length: 47 });
    await send('ExerciseSession', [], ['w']);
    await send('ExerciseSession', [], ['w']);
    expect(await values()).toEqual({});
    await send('ExerciseSession', [session(47, 60)]);
    expect(await values()).toEqual({ minutes: 47, distance: 4 });
  });

  it('refuses an end that makes no sense', async () => {
    await workout();
    expect(await codeOf(answer(119))).toBe('InvalidArgument');
    expect(await codeOf(answer(-1))).toBe('FailedPrecondition');
    expect(await codeOf(hub.setWorkoutEnd({ id: 'w' }))).toBe('InvalidArgument');
    expect(await values()).toEqual({ minutes: 118, distance: 4.25 });
  });
});

describe('what was done in a workout', () => {
  const watch = 'com.example.watch';
  const start = new Date('2026-12-19T15:00:00Z');
  const seconds = (count: number, from = start) => new Date(from.getTime() + count * 1000);
  const { WARM_UP, WORK, COOL_DOWN } = StepKind;
  const step = (kind: StepKind, minutes: number, meters: number, effort = 0) => ({
    kind,
    seconds: minutes * 60,
    meters,
    effort,
  });
  const steps = [step(WARM_UP, 5, 500), step(WORK, 20, 4000, 7), step(COOL_DOWN, 5, 500)];
  const by = (every: { seconds: number } | { meters: number }) => ({
    every:
      'seconds' in every
        ? { case: 'seconds' as const, value: every.seconds }
        : { case: 'meters' as const, value: every.meters },
  });
  const save = (workoutId: string, what = steps, splitEvery = by({ meters: 1000 })) =>
    hub.logWorkoutSteps({ workoutId, steps: what, splitEvery });
  const on = async (date: string) => (await hub.listWorkouts({ date })).workouts;

  /** A half-hour run that the watch thought was 4 km, unless it had no distance. */
  async function run(id = 'r', from = start, { km = 4, type = 56, raw = true } = {}) {
    const times = (at: Date, to: Date) => ({
      startedAt: timestampFromDate(at),
      endedAt: timestampFromDate(to),
      modifiedAt: timestampFromDate(to),
    });
    const record = { id, source: watch, ...times(from, seconds(1800, from)) };
    for (const [metricId, value] of [
      ['minutes', 30],
      ...(km ? [['distance', km] as const] : []),
    ] as const) {
      await hub.logEntry({
        entry: {
          id: entryId(id, metricId),
          trackerId: 'workout',
          metricId,
          value,
          occurredAt: record.startedAt,
          source: watch,
          activity: 'running',
        },
      });
    }
    await hub.archiveHealth({
      type: 'ExerciseSession',
      records: [{ ...record, data: JSON.stringify({ title: 'Test run', exerciseType: type }) }],
    });
    if (km && raw) {
      await hub.archiveHealth({
        type: 'Distance',
        records: [{ ...record, data: JSON.stringify({ distance: { meters: km * 1000 } }) }],
      });
    }
  }
  /** One heart rate record with these readings, as [seconds from the start, bpm]. */
  const beats = (...readings: [number, number][]) =>
    hub.archiveHealth({
      type: 'HeartRate',
      records: [
        {
          id: 'h',
          source: watch,
          startedAt: timestampFromDate(start),
          endedAt: timestampFromDate(seconds(1800)),
          modifiedAt: timestampFromDate(seconds(1800)),
          data: JSON.stringify({
            samples: readings.map(([at, beatsPerMinute]) => ({
              time: seconds(at).toISOString(),
              beatsPerMinute,
            })),
          }),
        },
      ],
    });
  const values = async (date = '2026-12-19') => {
    const { entries } = await hub.listEntries({ date });
    return Object.fromEntries(entries.map((e) => [e.metricId, e.value]));
  };

  it('takes the place of the watch distance, and gives it back', async () => {
    await run();
    expect(await values()).toEqual({ minutes: 30, distance: 4 });
    await save('r');
    await save('r'); // A retry changes nothing more.
    expect(await values()).toEqual({ minutes: 30, distance: 5 });
    const { rows } = await pool.query('select count(*)::int as n from entries');
    expect(rows[0].n).toBe(3);

    await save('r', []);
    expect(await values()).toEqual({ minutes: 30, distance: 4 });
    expect((await on('2026-12-19'))[0]).toMatchObject({ steps: [], splits: [] });
  });

  it('adds a distance when the watch had none, and only once', async () => {
    await run('r', start, { km: 0 });
    await save('r');
    expect(await values()).toEqual({ minutes: 30, distance: 5 });
    await run(); // The phone sends it again, this time with a distance.
    expect(await values()).toEqual({ minutes: 30, distance: 5 });
    await save('r', []);
    expect(await values()).toEqual({ minutes: 30, distance: 4 });
  });

  it('goes back to what the phone sent when the raw distance was never kept', async () => {
    await run('r', start, { raw: false });
    await save('r');
    await save('r', []);
    expect(await values()).toEqual({ minutes: 30, distance: 4 });
  });

  it('has no distance to go back to when only the log had one', async () => {
    await run('r', start, { km: 0 });
    await save('r');
    await save('r', []);
    expect(await values()).toEqual({ minutes: 30 });
  });

  it('keeps the typed distance when the workout is trimmed later', async () => {
    await run();
    await save('r');
    await hub.setWorkoutEnd({
      id: 'r',
      recordedEnd: timestampFromDate(seconds(1800)),
      endedAt: timestampFromDate(seconds(1500)),
    });
    expect(await values()).toEqual({ minutes: 25, distance: 5 });
  });

  it('shows each step and split with its heart rate', async () => {
    await run();
    await beats([0, 100], [299, 110], [300, 150], [1499, 160], [1700, 120]);
    await save('r');
    const [workout, ...others] = await on('2026-12-19');
    expect(others).toEqual([]);
    expect(workout).toMatchObject({ id: 'r', title: 'Test run', exerciseType: 56, steps });
    expect(workout?.splitEvery?.every).toEqual({ case: 'meters', value: 1000 });
    expect(workout?.stepResults).toMatchObject([
      { seconds: 300, meters: 500, heartRate: 105, heartRateReadings: 2 },
      { seconds: 1200, meters: 4000, heartRate: 155, heartRateReadings: 2 },
      { seconds: 300, meters: 500, heartRate: 120, heartRateReadings: 1 },
    ]);
    // Only the work, so the first one starts after the warm-up.
    expect(workout?.splits.map((s) => Math.round(s.seconds))).toEqual([300, 300, 300, 300]);
    expect(workout?.splits[0]).toMatchObject({ heartRate: 150, heartRateReadings: 1 });
    expect(workout?.splits[1]).toMatchObject({ heartRate: 0, heartRateReadings: 0 });
    expect(workout?.splits[3]).toMatchObject({ heartRate: 160, heartRateReadings: 1 });

    await save('r', steps, by({ seconds: 600 }));
    const again = await on('2026-12-19');
    expect(again[0]?.splits.map((s) => Math.round(s.meters))).toEqual([2000, 2000]);
  });

  it('offers the last workout of the same kind to start from', async () => {
    await run('older', new Date('2026-12-15T15:00:00Z'));
    await run('walk', new Date('2026-12-17T15:00:00Z'), { type: 79 });
    await run();
    await save('older', steps, by({ seconds: 300 }));
    await save('walk', [step(WORK, 30, 2000)]);
    const [workout] = await on('2026-12-19');
    expect(workout).toMatchObject({ steps: [], lastSteps: steps });
    expect(workout?.lastSplitEvery?.every).toEqual({ case: 'seconds', value: 300 });
    expect((await on('2026-12-15'))[0]?.lastSteps).toEqual([]); // later ones don't count
  });

  it('lists a workout on the day it started here, not in London', async () => {
    await run('late', new Date('2026-12-19T03:00:00Z'));
    expect((await on('2026-12-18')).map((w) => w.id)).toEqual(['late']);
    expect(await on('2026-12-19')).toEqual([]);
  });

  it('gives reports the steps with their times', async () => {
    await run();
    await save('r', [step(WORK, 1, 1)]);
    await save('r');
    const { rows } = await pool.query(
      'select kind, effort, started_at, ended_at from live_workout_steps order by position',
    );
    expect(rows).toEqual([
      { kind: 'warm_up', effort: null, started_at: start, ended_at: seconds(300) },
      { kind: 'work', effort: 7, started_at: seconds(300), ended_at: seconds(1500) },
      { kind: 'cool_down', effort: null, started_at: seconds(1500), ended_at: seconds(1800) },
    ]);
    await expect(pool.query('delete from workout_steps')).rejects.toThrow('append-only');
    await expect(pool.query('update workout_logs set split_meters = 1')).rejects.toThrow(
      'append-only',
    );
  });

  it('refuses what makes no sense', async () => {
    await run();
    expect(await codeOf(save('nope'))).toBe('NotFound');
    expect(await codeOf(save(''))).toBe('InvalidArgument');
    for (const bad of [
      step(StepKind.UNSPECIFIED, 5, 500),
      step(WORK, 0, 500),
      step(WORK, 5, -1),
      step(WORK, 5, Number.NaN),
      step(WORK, 5, 500, 11),
      step(WORK, 1441, 500),
    ]) {
      expect(await codeOf(save('r', [bad]))).toBe('InvalidArgument');
    }
    expect(await codeOf(save('r', steps, by({ meters: 1 })))).toBe('InvalidArgument');
    expect(await codeOf(save('r', steps, by({ seconds: 1 })))).toBe('InvalidArgument');
    expect(await codeOf(hub.logWorkoutSteps({ workoutId: 'r', steps }))).toBe('InvalidArgument');
    expect(await values()).toEqual({ minutes: 30, distance: 4 });
  });
});

describe('one workout from two apps', () => {
  const start = new Date('2026-12-20T15:00:00Z');
  const at = (minute: number) => timestampFromDate(new Date(start.getTime() + minute * 60_000));

  async function add(
    id: string,
    source: string,
    [from, to]: [number, number],
    { type = 0, title = '', km = 0 } = {},
  ) {
    for (const [metricId, value] of [
      ['minutes', Math.floor(to - from)],
      ['distance', km],
    ] as const) {
      if (value === 0) continue;
      await hub.logEntry({
        entry: {
          id: entryId(id, metricId),
          trackerId: 'workout',
          metricId,
          value,
          occurredAt: at(from),
          source,
          activity: type === 54 ? 'erging' : type === 56 ? 'running' : '',
        },
      });
    }
    const times = { startedAt: at(from), endedAt: at(to), modifiedAt: at(to) };
    const data = JSON.stringify({ title, exerciseType: type });
    await hub.archiveHealth({ type: 'ExerciseSession', records: [{ id, source, ...times, data }] });
  }
  /** The watch's recording has heart rate for its first minutes. */
  const beats = (count: number) =>
    hub.archiveHealth({
      type: 'HeartRate',
      records: Array.from({ length: count }, (_, m) => ({
        id: `h${m}`,
        source: 'watch',
        startedAt: at(m),
        endedAt: at(m + 1),
        modifiedAt: at(m + 1),
        data: '{"samples":[]}',
      })),
    });
  const entries = async () =>
    (await today()).entries
      .map((e) => `${e.metricId} ${e.value} ${e.activity}`)
      .sort((a, b) => a.localeCompare(b));
  const workouts = async () =>
    (await hub.listWorkouts({ date: '2026-12-20' })).workouts.map((w) => [w.id, w.exerciseType]);

  it('counts once, as an erg, with the meters only ErgData has', async () => {
    await add('g', 'watch', [0, 40], { title: 'erg' });
    await add('c', 'ergdata', [1, 8], { type: 54, title: '7:00', km: 1.5 });
    expect(await entries()).toEqual(['distance 1.5 erging', 'minutes 40 erging']);
    expect(await workouts()).toEqual([['g', 54]]);

    // Splits typed in take the place of both.
    await hub.logWorkoutSteps({
      workoutId: 'g',
      steps: [{ kind: StepKind.WORK, seconds: 2400, meters: 7000, effort: 5 }],
      splitEvery: { every: { case: 'meters', value: 500 } },
    });
    expect(await entries()).toEqual(['distance 7 erging', 'minutes 40 erging']);
  });

  it('knows an erg by the name it was given, without ErgData', async () => {
    await add('g', 'watch', [0, 40], { title: 'Erg' });
    await add('e', 'watch', [60, 70], { title: 'Energy drink run' });
    expect(await workouts()).toEqual([
      ['g', 54],
      ['e', 0],
    ]);
  });

  it('keeps the one with heart rate, unless the other is more than twice as long', async () => {
    await add('g', 'watch', [0, 30], { title: 'erg' });
    await add('c', 'ergdata', [0.5, 40], { type: 54 });
    expect(await workouts()).toEqual([['c', 54]]);
    await beats(30);
    expect(await workouts()).toEqual([['g', 54]]);
    await add('long', 'ergdata', [0.6, 80], { type: 54 });
    expect(await workouts()).toEqual([['long', 54]]);
  });

  it('counts the other one again when the first is deleted', async () => {
    await add('g', 'watch', [0, 40], { title: 'erg' });
    await add('c', 'ergdata', [1, 38], { type: 54, km: 8 });
    expect(await entries()).toEqual(['distance 8 erging', 'minutes 40 erging']);
    await hub.archiveHealth({ type: 'ExerciseSession', deletedIds: ['g'] });
    expect(await entries()).toEqual(['distance 8 erging', 'minutes 37 erging']);
  });

  it('leaves workouts one after the other alone, and two from the same app', async () => {
    await add('a', 'watch', [0, 30], { type: 56 });
    await add('b', 'ergdata', [28, 60], { type: 54 });
    await add('c', 'ergdata', [40, 60.5], { type: 54 });
    expect(await workouts()).toEqual([
      ['a', 56],
      ['b', 54],
      ['c', 54],
    ]);
  });
});

describe('briefings', () => {
  const { UNSPECIFIED: NONE, RUN, ERG, SOCCER } = Sport;
  // The test clock is on a Sunday.
  const week = [NONE, SOCCER, NONE, ERG, NONE, NONE, RUN];
  const save = (training: { week?: Sport[]; minutes?: number; ergSplit?: number } = {}) =>
    hub.saveTraining({ training: { week, minutes: 45, ergSplit: 120, ...training } });
  const get = (sport: Sport = NONE, minutes = 0) => hub.getBriefing({ sport, minutes });

  /** A run some days ago with one block of work: 30 minutes at 2.5 m/s. */
  async function ran(days: number, effort: number) {
    const id = `run${days}`;
    const start = daysAgo(days);
    const end = new Date(start.getTime() + 1800_000);
    const times = { startedAt: timestampFromDate(start), endedAt: timestampFromDate(end) };
    await hub.logEntry({
      entry: {
        id: entryId(id, 'minutes'),
        trackerId: 'workout',
        metricId: 'minutes',
        value: 30,
        occurredAt: times.startedAt,
        source: 'fitbit',
        activity: 'running',
      },
    });
    const data = JSON.stringify({ title: 'Run', exerciseType: 56 });
    const record = { id, source: 'watch', ...times, modifiedAt: times.endedAt, data };
    await hub.archiveHealth({ type: 'ExerciseSession', records: [record] });
    await hub.logWorkoutSteps({
      workoutId: id,
      steps: [{ kind: StepKind.WORK, seconds: 1800, meters: 4500, effort }],
      splitEvery: { every: { case: 'meters', value: 1000 } },
    });
  }

  it('has nothing to say until the week is set', async () => {
    const { briefing, training } = await get();
    expect(briefing).toBeUndefined();
    expect(training).toMatchObject({ week: Array(7).fill(NONE), minutes: 45, ergSplit: 0 });
  });

  it('plans what the week says for today, or any sport asked for', async () => {
    await save();
    const { briefing, training } = await get();
    expect(briefing).toMatchObject({ sport: RUN, minutes: 45, saved: false, mostMeters: 0 });
    expect(training).toMatchObject({ week, minutes: 45, ergSplit: 120 });
    expect((await get(ERG)).briefing?.title).toContain('erg');
    now = new Date('2026-12-21T18:00:00Z');
    expect((await get()).briefing).toBeUndefined();
  });

  it('works the speed and the distance out from the log', async () => {
    await save();
    await ran(3, 4);
    const { briefing } = await get();
    const [, main] = briefing?.steps ?? [];
    expect((main?.meters ?? 0) / (main?.seconds ?? 1)).toBeCloseTo(2.5, 1);
    expect(briefing?.mostMeters).toBeCloseTo(4950, 6);
    const far = briefing?.steps.reduce((sum, s) => sum + s.meters, 0) ?? 0;
    expect(far).toBeGreaterThan(4500);
    expect(far).toBeLessThanOrEqual(4950);
  });

  it('keeps the plan as it was, and shows it next to the workout', async () => {
    await save();
    await hub.savePlan({ sport: RUN, minutes: 30 });
    const { briefing } = await get();
    expect(briefing).toMatchObject({ minutes: 30, saved: true });
    await ran(3, 4); // Would change the plan, if it weren't kept.
    expect((await get()).briefing?.steps).toEqual(briefing?.steps);
    expect((await get(RUN, 60)).briefing).toMatchObject({ minutes: 60, saved: false });

    await ran(0, 5);
    const { workouts } = await hub.listWorkouts({ date: '2026-12-20' });
    expect(workouts[0]?.plannedSteps).toEqual(briefing?.steps);
    const before = await hub.listWorkouts({ date: '2026-12-17' });
    expect(before.workouts[0]?.plannedSteps).toEqual([]);
  });

  it('opens what was planned today, whatever the week says', async () => {
    await save();
    await hub.savePlan({ sport: ERG, minutes: 0 });
    expect((await get()).briefing).toMatchObject({ sport: ERG, saved: true });
  });

  it('sends sources with every tip that claims research', async () => {
    for (const sport of [RUN, ERG, Sport.RIDE, SOCCER]) {
      const { briefing } = await get(sport);
      expect(briefing?.tips.length).toBeGreaterThan(2);
      for (const tip of briefing?.tips ?? []) {
        expect(tip.sources.length > 0).toBe(tip.evidence !== 0);
        for (const source of tip.sources) expect(source.url).toMatch(/^https:/);
      }
    }
  });

  it('refuses what makes no sense', async () => {
    for (const bad of [
      { week: [RUN] },
      { minutes: 5 },
      { ergSplit: 10 },
      { ergSplit: Number.NaN },
    ]) {
      expect(await codeOf(save(bad))).toBe('InvalidArgument');
    }
    expect(await codeOf(hub.saveTraining({}))).toBe('InvalidArgument');
    expect(await codeOf(get(RUN, 5))).toBe('InvalidArgument');
    expect(await codeOf(get(99 as Sport))).toBe('InvalidArgument');
    expect(await codeOf(hub.savePlan({ minutes: 30 }))).toBe('InvalidArgument');
    await expect(pool.query('delete from workout_plans')).rejects.toThrow('append-only');
  });
});
