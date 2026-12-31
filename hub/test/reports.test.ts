import { randomUUID } from 'node:crypto';
import { PostgreSqlContainer, type StartedPostgreSqlContainer } from '@testcontainers/postgresql';
import pg from 'pg';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { ChartsNotReady, readCharts } from '../src/charts.ts';
import { listed } from '../src/exercise-messages.ts';
import { loadExercises } from '../src/exercises.ts';
import { buildReports, Refresher, readLogins, refreshReports, setLogins } from '../src/reports.ts';
import { migrate, Store } from '../src/store.ts';

// Every number here is made up.
const WATCH = 'com.fitbit.FitbitMobile';
const PHONE = 'com.android.healthconnect.phone.abc';
const TZ = 'America/Chicago';
const MINUTE = 60_000;

let container: StartedPostgreSqlContainer;
let admin: pg.Pool;
let pool: pg.Pool;
let store: Store;

const database = (name: string, user?: string, password?: string) => {
  const url = new URL(container.getConnectionUri());
  url.pathname = `/${name}`;
  if (user) url.username = user;
  if (password) url.password = password;
  return url.href;
};

beforeAll(async () => {
  container = await new PostgreSqlContainer('postgres:17-alpine').start();
  admin = new pg.Pool({ connectionString: container.getConnectionUri() });
});
afterAll(async () => {
  await admin?.end();
  await container?.stop();
});
beforeEach(async () => {
  const name = `t_${randomUUID().replaceAll('-', '')}`;
  await admin.query(`create database ${name}`);
  pool = new pg.Pool({ connectionString: database(name) });
  await migrate(pool);
  await buildReports(pool, TZ);
  store = new Store(pool);
});
afterEach(async () => {
  await pool.end();
});

const at = (text: string) => new Date(text);
const plus = (time: Date, minutes: number) => new Date(time.getTime() + minutes * MINUTE);

const archive = (
  type: string,
  start: Date,
  end: Date,
  data: object,
  offset = '-06:00',
  source = WATCH,
) => {
  const id = randomUUID();
  const zones =
    start.getTime() === end.getTime()
      ? { zoneOffset: offset }
      : { startZoneOffset: offset, endZoneOffset: offset };
  const record = { id, source, startedAt: start, endedAt: end, modifiedAt: end };
  return store
    .archive(type, [{ ...record, data: JSON.stringify({ ...data, ...zones }) }], [])
    .then(() => id);
};

/** One heart rate record a minute, like the watch sends them, with two readings each. */
const beat = async (start: Date, minutes: number, bpm: (minute: number) => number) => {
  const records = Array.from({ length: minutes }, (_, i) => {
    const from = plus(start, i);
    const sample = (seconds: number, change: number) => ({
      time: new Date(from.getTime() + seconds * 1000).toISOString(),
      beatsPerMinute: bpm(i) + change,
    });
    return {
      id: randomUUID(),
      source: WATCH,
      startedAt: from,
      endedAt: plus(from, 1),
      modifiedAt: plus(from, 1),
      data: JSON.stringify({
        startZoneOffset: '-06:00',
        samples: [sample(10, -1), sample(40, 1)],
      }),
    };
  });
  await store.archive('HeartRate', records, []);
};

/** Asleep all the time, half of it deep. */
const sleep = (start: Date, minutes: number, offset?: string) => {
  const half = plus(start, minutes / 2);
  const end = plus(start, minutes);
  const stages = [
    { stage: 4, startTime: start.toISOString(), endTime: half.toISOString() },
    { stage: 5, startTime: half.toISOString(), endTime: end.toISOString() },
  ];
  return archive('SleepSession', start, end, { stages }, offset);
};
const workout = (start: Date, minutes: number, exerciseType: number, title = '') =>
  archive('ExerciseSession', start, plus(start, minutes), { exerciseType, title });

const all = async (sql: string) => {
  await refreshReports(pool);
  return (await pool.query(sql)).rows;
};

describe('the schema', () => {
  it('can be read with nothing in it', async () => {
    await refreshReports(pool);
    const { rows } = await pool.query<{ name: string }>(
      `select relname as name from pg_class where relnamespace = 'reports'::regnamespace
         and relkind in ('v', 'm')`,
    );
    expect(rows.length).toBeGreaterThan(10);
    for (const { name } of rows) await pool.query(`select * from reports.${name}`);
    expect((await pool.query('select points, verdict from reports.links')).rows[0]).toEqual({
      points: 0,
      verdict: 'too few points to say',
    });
  });

  it('is rebuilt only when it changed, and makes way for a migration', async () => {
    expect(await buildReports(pool, TZ)).toBe(false);
    expect(await buildReports(pool, 'Europe/Rome')).toBe(true);
    await pool.query(`delete from migrations where name = '010_workout_plans.sql'`);
    await pool.query('drop table training_settings, workout_plans cascade');
    await migrate(pool);
    expect((await pool.query(`select to_regclass('reports.days') as days`)).rows[0].days).toBe(
      null,
    );
    expect(await buildReports(pool, TZ)).toBe(true);
  });
});

describe('nights', () => {
  it('joins a night in two parts, and leaves out naps and copies', async () => {
    await sleep(at('2026-12-02T05:00:00Z'), 180); // 11 PM to 2 AM
    await sleep(at('2026-12-02T09:00:00Z'), 240); // 3 AM to 7 AM
    await sleep(at('2026-12-02T09:10:00Z'), 200); // the same again, a little shorter
    await sleep(at('2026-12-02T20:00:00Z'), 60); // a nap at 2 PM
    await sleep(at('2026-12-03T02:00:00Z'), 90); // 8 PM to 9:30 PM is tomorrow's
    expect(
      await all('select day, parts, slept_hours, deep_hours from reports.nights order by day'),
    ).toEqual([
      { day: '2026-12-02', parts: 2, slept_hours: 7, deep_hours: 3.5 },
      { day: '2026-12-03', parts: 1, slept_hours: 1.5, deep_hours: 0.75 },
    ]);
  });

  it('goes by the clock where you slept', async () => {
    await sleep(at('2026-09-20T22:00:00Z'), 480, '+02:00'); // midnight to 8 AM in Italy
    const [night] = await all('select day, bedtime_local::text as bed from reports.nights');
    expect(night).toEqual({ day: '2026-09-21', bed: '2026-09-21 00:00:00' });
  });

  it('compares with your own last nights, once there are enough', async () => {
    for (let i = 0; i < 16; i++) {
      const start = plus(at('2026-12-01T05:00:00Z'), i * 24 * 60);
      await sleep(start, 120);
      await beat(start, 120, () => (i === 15 ? 58 : 50));
    }
    const rows = await all(
      'select sleeping_bpm, sleeping_bpm_vs_usual as change from reports.nights order by day',
    );
    expect(rows[13]).toEqual({ sleeping_bpm: 50, change: null });
    expect(rows[14]).toEqual({ sleeping_bpm: 50, change: 0 });
    expect(rows[15]).toEqual({ sleeping_bpm: 58, change: 8 });
  });
});

describe('workouts', () => {
  const start = at('2026-12-20T15:00:00Z');

  it('goes by your log first, and keeps what the watch said', async () => {
    const id = await workout(start, 20, 56, 'Run');
    await archive('Distance', start, plus(start, 1), { distance: { meters: 1609.344 } });
    await beat(start, 20, (minute) => (minute < 13 ? 120 : 150));
    const steps = [
      { kind: 'warm_up' as const, seconds: 300, meters: 0, effort: 0 },
      { kind: 'work' as const, seconds: 600, meters: 1609.344, effort: 4 },
      { kind: 'work' as const, seconds: 300, meters: 1609.344, effort: 7 },
    ];
    await store.workouts.logSteps(id, { steps, splitEvery: { by: 'seconds', every: 300 } }, TZ);
    expect(
      await all(`select day, activity, minutes, miles, miles_from, watch_miles, effort, readings
        from reports.workouts`),
    ).toEqual([
      {
        day: '2026-12-20',
        activity: 'running',
        minutes: 20,
        miles: 2,
        miles_from: 'your log',
        watch_miles: 1,
        effort: 5,
        readings: 40,
      },
    ]);
    // The second block runs from minute 5 to 15, so what counts from minute 8 has 2 of 7 at 150.
    const blocks = await all(`select block, mph, minutes_per_mile as pace, avg_bpm, settled_bpm
      from reports.workout_blocks order by block`);
    expect(blocks[0]).toMatchObject({ block: 1, mph: 0, pace: null });
    expect(blocks[1]).toMatchObject({ block: 2, mph: 6, pace: 10, avg_bpm: 126 });
    expect(blocks[1].settled_bpm).toBeCloseTo((5 * 120 + 2 * 150) / 7);
  });

  it('uses the end you said, right away', async () => {
    const id = await workout(start, 60, 79, 'Walk');
    await beat(start, 60, (minute) => (minute < 30 ? 100 : 60));
    await archive('Distance', plus(start, 40), plus(start, 41), { distance: { meters: 500 } });
    const sql = 'select minutes, avg_bpm, miles is null as none, trimmed from reports.workouts';
    expect(await all(sql)).toEqual([{ minutes: 60, avg_bpm: 80, none: false, trimmed: false }]);
    await store.workouts.setEnd(id, plus(start, 60), plus(start, 30), TZ);
    const { rows } = await pool.query(sql); // without a refresh
    expect(rows).toEqual([{ minutes: 30, avg_bpm: 100, none: true, trimmed: true }]);
  });

  it("doesn't believe a watch about miles on a bike or an erg", async () => {
    await workout(start, 30, 8, 'Bike');
    await archive('Distance', start, plus(start, 1), { distance: { meters: 300 } });
    const [ride] = await all('select miles, miles_from, watch_miles from reports.workouts');
    expect(ride).toMatchObject({ miles: null, miles_from: null });
    expect(ride.watch_miles).toBeGreaterThan(0);
  });

  it('counts an erg once when the watch and ErgData both recorded it', async () => {
    await workout(start, 40, 0, 'erg');
    await beat(start, 40, () => 130);
    const ergData = 'com.concept2.ergdata';
    const data = { exerciseType: 54, title: '7:00' };
    await archive('ExerciseSession', plus(start, 0.5), plus(start, 8), data, '-06:00', ergData);
    expect(await all('select activity, sport, minutes, avg_bpm from reports.workouts')).toEqual([
      { activity: 'erging', sport: 'erg', minutes: 40, avg_bpm: 130 },
    ]);
  });

  it('puts the plan next to what was done', async () => {
    const step = { kind: 'work' as const, seconds: 1800, meters: 4828.032, cue: '' };
    const steps = [{ ...step, effortFrom: 3, effortTo: 4, strokeRate: 0 }];
    await store.training.savePlan('2026-12-20', 'run', { title: 'Easy run', minutes: 30, steps });
    await store.training.savePlan('2026-12-21', 'run', { title: 'Easy run', minutes: 30, steps });
    await workout(start, 32, 57);
    const rows = await all(
      `select day, planned_miles, planned_hardest_effort as hardest, done, done_minutes
       from reports.plans order by day`,
    );
    expect(rows).toEqual([
      { day: '2026-12-20', planned_miles: 3, hardest: 4, done: true, done_minutes: 32 },
      { day: '2026-12-21', planned_miles: 3, hardest: 4, done: false, done_minutes: null },
    ]);
  });
});

describe('days', () => {
  const start = at('2026-12-20T15:00:00Z');

  it('has every day, and counts steps once', async () => {
    const step = (from: Date, count: number, source: string) =>
      archive('Steps', from, plus(from, 1), { count }, '-06:00', source);
    await step(start, 100, WATCH);
    await step(start, 90, PHONE); // the same steps
    await step(plus(start, 5), 40, PHONE); // while the watch was charging
    await workout(start, 20, 79);
    await workout(plus(start, 60), 15, 64);
    const entry = { trackerId: 'steps', metricId: 'steps', activity: '', foodId: '', servings: 0 };
    await store.add(
      {
        ...entry,
        id: randomUUID(),
        value: 5000,
        occurredAt: at('2026-12-22T18:00:00Z'),
        source: 'phone',
        meal: '',
      },
      '2026-12-22',
    );
    expect(
      await all(`select day, weekday, steps, steps_from, workouts, main_activity as main
        from reports.days order by day`),
    ).toEqual([
      {
        day: '2026-12-20',
        weekday: 'Sun',
        steps: 140,
        steps_from: 'worked out',
        workouts: 2,
        main: 'soccer',
      },
      { day: '2026-12-21', weekday: 'Mon', steps: null, steps_from: null, workouts: 0, main: null },
      {
        day: '2026-12-22',
        weekday: 'Tue',
        steps: 5000,
        steps_from: 'phone',
        workouts: 0,
        main: null,
      },
    ]);
  });
});

it('names every set, and the muscles it was for', async () => {
  await store.saveExercises(listed(loadExercises()));
  const base = {
    trackerId: 'strength',
    activity: '',
    foodId: '',
    meal: '',
    servings: 0,
    source: 'x',
  };
  const sets = [
    ['pushups', 10, undefined],
    ['pushups', 8, 'free/Pushups'],
    ['hold', 40, 'free/Side_Bridge'],
  ] as const;
  for (const [i, [metricId, value, exerciseId]] of sets.entries()) {
    await store.add(
      {
        ...base,
        id: randomUUID(),
        metricId,
        value,
        occurredAt: plus(at('2026-12-01T18:00:00Z'), i),
        ...(exerciseId ? { exerciseId } : {}),
      },
      '2026-12-01',
    );
  }
  expect(
    await all(`select exercise, main_group, body_area, set, reps, seconds_held
      from reports.exercise_sets order by done_local`),
  ).toEqual([
    {
      exercise: 'Push-Up',
      main_group: 'Chest',
      body_area: 'Chest',
      set: 1,
      reps: 10,
      seconds_held: null,
    },
    {
      exercise: 'Push-Up',
      main_group: 'Chest',
      body_area: 'Chest',
      set: 2,
      reps: 8,
      seconds_held: null,
    },
    {
      exercise: 'Side Plank',
      main_group: 'Obliques',
      body_area: 'Core',
      set: 1,
      reps: null,
      seconds_held: 40,
    },
  ]);
});

describe('usual amounts', () => {
  const food = (calories: number) => new Map([['food', { calories, protein: 100 }]]);

  it('fill the days from when they were set, until something is logged', async () => {
    const day = (ago: number) =>
      new Intl.DateTimeFormat('en-CA', { timeZone: TZ }).format(plus(new Date(), -ago * 24 * 60));
    await store.saveDaily(new Map(), day(9)); // Nothing to keep.
    await store.saveDaily(food(1900), day(4));
    await store.saveDaily(food(1900), day(3)); // Every restart runs this again.
    await store.saveDaily(food(2100), day(1));
    const entry = { trackerId: 'food', metricId: 'calories', activity: '', foodId: '', meal: '' };
    await store.add(
      { ...entry, id: randomUUID(), value: 2500, occurredAt: new Date(), source: 'x', servings: 0 },
      day(2),
    );
    expect(await all('select since from daily_amounts order by id')).toHaveLength(2);
    expect(
      await all('select day, calories, protein_g, food_from from reports.days order by day'),
    ).toEqual([
      { day: day(4), calories: 1900, protein_g: 100, food_from: 'usual' },
      { day: day(3), calories: 1900, protein_g: 100, food_from: 'usual' },
      { day: day(2), calories: 2500, protein_g: null, food_from: 'logged' },
      { day: day(1), calories: 2100, protein_g: 100, food_from: 'usual' },
      { day: day(0), calories: 2100, protein_g: 100, food_from: 'usual' },
    ]);
    await store.saveDaily(new Map(), day(0)); // Taken out of .env today.
    const { rows } = await pool.query('select max(day) as last from reports.usual_values');
    expect(rows[0].last).toBe(day(1));
  });
});

describe('links', () => {
  /** Nights of 7 or 8 hours, each followed by a walk whose heart rate goes by [bpm]. */
  const walks = async (days: number, bpm: (slept: number, day: number) => number) => {
    for (let day = 0; day < days; day++) {
      const midnight = plus(at('2026-10-01T06:00:00Z'), day * 24 * 60);
      const slept = day % 2 ? 7 : 8;
      await sleep(midnight, slept * 60);
      await workout(plus(midnight, 12 * 60), 20, 79);
      await beat(plus(midnight, 12 * 60), 20, () => bpm(slept, day));
    }
    const [link] = await all('select * from reports.links where number = 4');
    return link;
  };

  it('says nothing from a few points', async () => {
    const link = await walks(29, (slept) => 160 - slept * 5);
    expect(link).toMatchObject({ points: 29, strength: null, verdict: 'too few points to say' });
  });

  it('finds a link that is there', async () => {
    const link = await walks(30, (slept, day) => 160 - slept * 5 + (day % 3));
    expect(link).toMatchObject({ points: 30, verdict: 'strong link' });
    expect(link.strength).toBeLessThan(-0.8);
    expect(link.high).toBeLessThan(0);
  });

  it("doesn't find one that isn't", async () => {
    expect(await walks(30, (_, day) => 100 + (day % 3))).toMatchObject({
      verdict: 'no clear link',
    });
  });

  it('copes when nothing varies', async () => {
    expect(await walks(30, () => 100)).toMatchObject({ verdict: 'one of them never changes' });
  });

  it('copes with a perfect line', async () => {
    const link = await walks(30, (slept) => 160 - slept * 5);
    expect(link).toMatchObject({ strength: -0.999, verdict: 'strong link' });
  });

  it('compares nights by what the day was about', async () => {
    for (let i = 0; i < 20; i++) {
      const midnight = plus(at('2026-10-01T06:00:00Z'), i * 24 * 60);
      await sleep(midnight, 120);
      await beat(midnight, 120, () => (i === 18 ? 56 : 50));
      if (i === 17) await workout(plus(midnight, 18 * 60), 60, 64);
    }
    const rows = await all(`select activity, nights, sleeping_bpm_vs_usual as bpm
      from reports.nights_after order by activity`);
    expect(rows[1]).toEqual({ activity: 'soccer', nights: 1, bpm: 6 });
    expect(rows[0]).toMatchObject({ activity: 'no workout', nights: 5 });
  });
});

describe('charts for the phone', () => {
  it('are missing until the reports are filled', async () => {
    await expect(readCharts(pool)).rejects.toThrow(ChartsNotReady);
    // The connection is fit for use again.
    await refreshReports(pool);
    expect(await readCharts(pool)).toMatchObject({ charts: [], upTo: '' });
  });

  it('say how much is behind each week', async () => {
    // Two nights in the week of Monday, November 2, none in the next, one in the week after.
    for (const [day, bpm] of [
      ['2026-11-03', 50],
      ['2026-11-04', 53],
      ['2026-11-17', 60],
    ] as const) {
      await sleep(at(`${day}T06:00:00Z`), 480);
      await beat(at(`${day}T06:00:00Z`), 480, () => bpm);
    }
    await workout(at('2026-11-03T18:00:00Z'), 30, 57);
    await workout(at('2026-11-05T18:00:00Z'), 20, 57);
    await workout(at('2026-11-05T20:00:00Z'), 45, 64);
    await refreshReports(pool);

    const { charts, links, upTo } = await readCharts(pool);
    const chart = (title: string) => charts.find((c) => c.title === title);
    expect(chart('Heart rate while asleep')?.series[0]?.points).toMatchObject([
      { day: '2026-11-02', value: 51.5, count: 2 },
      { day: '2026-11-16', value: 60, count: 1 },
    ]);
    expect(chart('Workout minutes each week')?.series).toMatchObject([
      { name: 'running', points: [{ day: '2026-11-02', value: 50, count: 2 }] },
      { name: 'soccer', points: [{ day: '2026-11-02', value: 45, count: 1 }] },
    ]);
    expect(chart('Weight')).toBeUndefined();
    expect(upTo).toBe('Nov 17, 7:59 AM');
    // With so little data, no link has a strength.
    expect(links.length).toBeGreaterThan(5);
    for (const link of links) {
      expect(link.points).toHaveLength(link.count);
      expect(link.range).toBeUndefined();
    }
  });
});

describe('logins', () => {
  const passwords = { reports: 'only-for-tests-1234', metabase: 'only-for-tests-5678' };
  const as = async <T>(user: string, password: string, use: (client: pg.Client) => Promise<T>) => {
    const { rows } = await pool.query<{ name: string }>('select current_database() as name');
    const name = user === 'metabase' ? 'metabase' : (rows[0]?.name ?? '');
    const client = new pg.Client({ connectionString: database(name, user, password) });
    await client.connect();
    try {
      return await use(client);
    } finally {
      await client.end();
    }
  };

  it('lets the reports login read the reports and nothing else', async () => {
    await setLogins(pool, passwords, TZ);
    await setLogins(pool, passwords, TZ); // Every restart runs this again.
    await refreshReports(pool);
    await as('reports', passwords.reports, async (client) => {
      await client.query('select * from reports.days');
      await client.query('select * from reports.heart_rate_minutes');
      expect((await client.query('show timezone')).rows[0].TimeZone).toBe(TZ);
      for (const table of ['entries', 'live_health_records', 'training_settings']) {
        await expect(client.query(`select * from ${table}`)).rejects.toThrow('permission denied');
      }
      // Turning read-only off doesn't help it.
      await client.query('set default_transaction_read_only = off');
      await expect(client.query('create table reports.x ()')).rejects.toThrow('permission denied');
      await expect(client.query('create table public.x ()')).rejects.toThrow('permission denied');
      await expect(
        client.query('refresh materialized view reports.stored_nights'),
      ).rejects.toThrow();
    });
  });

  it('keeps Metabase out of the tracker, and the reports login out of Metabase', async () => {
    await setLogins(pool, passwords, TZ);
    await as('metabase', passwords.metabase, (client) => client.query('create table x ()'));
    const client = new pg.Client({
      connectionString: database('metabase', 'reports', passwords.reports),
    });
    await expect(client.connect()).rejects.toThrow('permission denied');
  });

  it('turns a login off without a password', async () => {
    await setLogins(pool, passwords, TZ);
    await setLogins(pool, { reports: '', metabase: '' }, TZ);
    await expect(as('reports', passwords.reports, async () => {})).rejects.toThrow('not permitted');
  });

  it('wants long passwords', () => {
    expect(readLogins({})).toEqual({ reports: '', metabase: '' });
    expect(() => readLogins({ REPORTS_PASSWORD: 'short' })).toThrow('REPORTS_PASSWORD must be');
  });
});

describe('refreshing', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it('waits for the rest of a sync, and at most once an hour', async () => {
    vi.useFakeTimers();
    const refresh = vi.fn(async () => {});
    const refresher = new Refresher({ refresh, log: () => {} });
    await refresher.start();
    expect(refresh).toHaveBeenCalledTimes(1);
    refresher.changed();
    refresher.changed();
    await vi.advanceTimersByTimeAsync(59 * MINUTE);
    expect(refresh).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(MINUTE);
    expect(refresh).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(180 * MINUTE); // Nothing new, so nothing to do.
    expect(refresh).toHaveBeenCalledTimes(2);
    refresher.changed();
    await vi.advanceTimersByTimeAsync(2 * MINUTE);
    expect(refresh).toHaveBeenCalledTimes(3);
    await refresher.close();
  });

  it('carries on after a failure', async () => {
    const log = vi.fn();
    const refresh = vi
      .fn()
      .mockRejectedValueOnce(new Error('disk full'))
      .mockResolvedValue(undefined);
    const refresher = new Refresher({ refresh, log });
    await refresher.start();
    await refresher.start();
    expect(log.mock.calls.map(([line]) => line)).toEqual([
      'reports not refreshed: disk full',
      expect.stringContaining('reports refreshed'),
    ]);
  });
});
