import { cp, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { afterEach, describe, expect, it } from 'vitest';
import { facts, type Readings, ratings } from '../src/card.ts';
import { CONFIG_DIR, checkConfig, loadConfig, type Tracker, watchConfig } from '../src/config.ts';
import { daysReached, readAmounts } from '../src/daily.ts';
import { tidy } from '../src/meal.ts';
import { OVERNIGHT_HRV, percentileOf } from '../src/norms.ts';
import { ageOn, type Profile, readBodySizeOnTv, readProfile } from '../src/profile.ts';
import { Heckler } from '../src/quips.ts';
import { judge, localDate, type Status } from '../src/status.ts';

const config = loadConfig();
const tracker = (id: string) => config.trackers.find((t) => t.id === id) as Tracker;
const overdue = (id: string, daysOff: number, values = {}): Status => ({
  tracker: tracker(id),
  state: 'overdue',
  daysOff,
  values,
});
const pick = (statuses: Status[], count: number, clean = false) =>
  new Heckler(() => config.quips).pick(statuses, count, clean);

describe('judge', () => {
  it.each([
    ['daily, done today', 1, '2026-12-20', 'done', 0],
    ['daily, done yesterday', 1, '2026-12-19', 'due', 0],
    ['daily, one day missed', 1, '2026-12-18', 'overdue', 1],
    ['every other day, done yesterday', 2, '2026-12-19', 'resting', 0],
    ['every other day, due today', 2, '2026-12-18', 'due', 1],
    ['every other day, missed', 2, '2026-12-17', 'overdue', 2],
  ])('%s', (_name, everyDays, last, state, daysOff) => {
    const t = { ...tracker('strength'), everyDays };
    expect(judge(t, '2026-12-20', last)).toEqual({ state, daysOff });
  });

  it('never nags about an optional tracker', () => {
    const t = { ...tracker('strength'), optional: true };
    expect(judge(t, '2026-12-20', '2026-12-01')).toEqual({ state: 'resting', daysOff: 0 });
    expect(judge(t, '2026-12-20', '2026-12-20').state).toBe('done');
  });

  it('does not nag about something never started', () => {
    expect(judge(tracker('music'), '2026-12-20', undefined).state).toBe('not_started');
  });
});

it('uses the local calendar day, not UTC', () => {
  expect(localDate(new Date('2026-12-21T04:30:00Z'), 'America/Chicago')).toBe('2026-12-20');
});

describe('quips', () => {
  it('fills every slot', () => {
    const lines = pick(
      [overdue('italian', 3, { words: 13000 }), overdue('music', 9), overdue('strength', 1)],
      200,
    ).map((q) => q.text);
    expect(lines.filter((l) => /[{}]|undefined/.test(l))).toEqual([]);
    expect(lines).toContain("9 days off. I'm sure Louis Armstrong took this many days off.");
    expect(lines).toContain("13,000 words, and you'd still panic ordering a coffee.");
    expect(lines).toContain('1 day off. The couch has a dent shaped like you.');
  });

  it('skips lines about numbers it does not have', () => {
    expect(pick([overdue('italian', 3)], 50).some((q) => q.text.includes('words'))).toBe(false);
  });

  it('uses every line before repeating one', () => {
    const size = config.quips.music?.length ?? 0;
    expect(new Set(pick([overdue('music', 9)], size).map((q) => q.text)).size).toBe(size);
  });

  it('can keep it clean', () => {
    const everyone = config.trackers.map((t) => overdue(t.id, 4, { words: 5 }));
    const lines = [...pick(everyone, 200, true), ...pick([], 50, true)].map((q) => q.text);
    expect(lines.filter((l) => /shit|\bass\b|assed|damn|cazzo/i.test(l))).toEqual([]);
  });

  it('mocks a skipped weigh-in, never the number', () => {
    const lines = pick([overdue('weight', 9, { weight: 187.4 })], 12);
    expect(lines.every((q) => q.trackerId === 'weight')).toBe(true);
    expect(lines.some((q) => q.text.includes('9 days'))).toBe(true);
    expect(lines.filter((q) => q.text.includes('187'))).toEqual([]);
  });

  it('never mocks water', () => {
    const lines = pick([overdue('water', 5)], 10);
    expect(lines.every((q) => q.trackerId === '')).toBe(true);
  });
});

it.each([
  ['a repeated tracker', [tracker('music'), tracker('music')], /listed twice/],
  ['a missing quip set', [{ ...tracker('music'), quips: 'x' }], /no quips called "x"/],
  ['a slot the tracker lacks', [{ ...tracker('music'), quips: 'italian' }], /unknown slot {words}/],
  [
    'a hidden that is not yes or no',
    [{ ...tracker('music'), hidden: 'no' as never }],
    /hidden must be/,
  ],
])('refuses %s in the config', (_name, trackers, message) => {
  expect(() => checkConfig({ ...config, trackers })).toThrow(message);
});

describe('watching the config', () => {
  let dir: string;
  let watcher: ReturnType<typeof watchConfig> | undefined;
  afterEach(async () => {
    watcher?.close();
    await rm(dir, { recursive: true, force: true });
  });

  /** A copy of the real config in a temporary folder, watched without a timer. */
  async function watch() {
    dir = await mkdtemp(join(tmpdir(), 'hub-config-'));
    await cp(CONFIG_DIR, dir, { recursive: true });
    const logged: string[] = [];
    let changes = 0;
    const url = pathToFileURL(`${dir}/`);
    watcher = watchConfig(url, { intervalMs: 60_000, log: (m) => logged.push(m) });
    watcher.onChange(() => changes++);
    return { watcher, logged, changes: () => changes };
  }
  const trackersFile = () => join(dir, 'trackers.json');
  async function setEveryDays(id: string, everyDays: unknown) {
    const trackers = JSON.parse(await readFile(trackersFile(), 'utf8'));
    for (const t of trackers) if (t.id === id) t.everyDays = everyDays;
    await writeFile(trackersFile(), JSON.stringify(trackers));
  }
  const everyDays = (w: ReturnType<typeof watchConfig>, id: string) =>
    w.current.trackers.find((t) => t.id === id)?.everyDays;

  it('picks up a saved change', async () => {
    const { watcher, logged, changes } = await watch();
    await setEveryDays('strength', 3);
    await watcher.check();
    expect(everyDays(watcher, 'strength')).toBe(3);
    expect(changes()).toBe(1);
    expect(logged.at(-1)).toContain('strength every 3 days');
  });

  it('does nothing when the files are the same', async () => {
    const { watcher, logged, changes } = await watch();
    await watcher.check();
    expect(changes()).toBe(0);
    expect(logged).toEqual([]);
  });

  it('keeps the last good config after a mistake, and says so once', async () => {
    const { watcher, logged, changes } = await watch();
    await setEveryDays('strength', 0);
    await watcher.check();
    await watcher.check();
    expect(everyDays(watcher, 'strength')).toBe(1);
    expect(changes()).toBe(0);
    expect(logged).toHaveLength(1);
    expect(logged[0]).toContain('strength: everyDays must be a whole number');

    await writeFile(trackersFile(), '[{ "id": ');
    await watcher.check();
    expect(logged.at(-1)).toContain('trackers.json is not valid JSON');

    await cp(new URL('trackers.json', CONFIG_DIR), trackersFile());
    await setEveryDays('strength', 2);
    await watcher.check();
    expect(everyDays(watcher, 'strength')).toBe(2);
    expect(changes()).toBe(1);
  });
});

describe('ratings', () => {
  const ids = (...pairs: [string, number][]) => new Map(pairs);

  it('scores how much of two weeks kept each cadence', () => {
    const { groups } = ratings(
      config.trackers,
      ids(['strength', 7], ['weight', 2], ['workout', 9]),
    );
    const of = (group: string) => groups.find((g) => g.group === group)?.rating;
    expect(of('Strength')).toBe(50); // daily, 7 of 14 days
    expect(of('Engine')).toBe(50); // a workout every other day is full marks; no steps
    expect(of('Body and fuel')).toBe(50); // weekly weigh-ins in full; no food
    expect(of('Mind')).toBe(0);
  });

  it('leaves optional trackers out', () => {
    const extra: Tracker = {
      id: 'extra',
      name: 'Extra',
      group: 'Strength',
      everyDays: 1,
      optional: true,
      metrics: [{ id: 'n', unit: 'n', kind: 'sum' }],
    };
    const logged = ids(['strength', 14]);
    expect(ratings([...config.trackers, extra], logged)).toEqual(ratings(config.trackers, logged));
  });

  it('scores a target next to its tracker, and does not score water', () => {
    const fuel = (days: number) =>
      ratings(config.trackers, ids(['weight', 2], ['food', 14], ['water', 14]), [
        { trackerId: 'food', days },
      ]).groups.find((g) => g.group === 'Body and fuel')?.rating;
    expect(fuel(14)).toBe(99);
    expect(fuel(7)).toBe(83); // (1 + 1 + 0.5) / 3
    expect(fuel(0)).toBe(66);
  });

  it('gives each group the same weight in the overall', () => {
    const all = ids(...config.trackers.map((t): [string, number] => [t.id, 14]));
    expect(ratings(config.trackers, all).overall).toBe(99);
    expect(ratings(config.trackers, ids(['strength', 14])).overall).toBe(20); // 1 of 5 groups
  });
});

describe('HUB_DAILY and HUB_TARGETS', () => {
  const read = (HUB_DAILY?: string) => [...readAmounts({ HUB_DAILY }, 'HUB_DAILY', config)];

  it('reads amounts, and is optional', () => {
    expect(read()).toEqual([]);
    expect(read('')).toEqual([]);
    expect(read('water.volume=100, music.minutes=30')).toEqual([
      ['water', { volume: 100 }],
      ['music', { minutes: 30 }],
    ]);
  });

  it('names a mistake', () => {
    expect(() => read('water.cups=9')).toThrow('there is no metric "water.cups"');
    expect(() => read('water.volume=lots')).toThrow('water.volume needs an amount above zero');
    expect(() => readAmounts({ HUB_TARGETS: 'food.carbs=9' }, 'HUB_TARGETS', config)).toThrow(
      'HUB_TARGETS: there is no metric "food.carbs"',
    );
  });
});

describe('daysReached', () => {
  const logged = [{ value: 60 }, { value: 120 }];

  it('counts days without a log as the daily amount', () => {
    expect(daysReached(logged, 100, undefined, 14)).toBe(1);
    expect(daysReached(logged, 100, 100, 14)).toBe(13);
    expect(daysReached(logged, 100, 90, 14)).toBe(1); // The usual amount isn't enough.
  });
});

describe('tidy', () => {
  const meal = {
    kind: 'plate' as const,
    name: 'Soup',
    calories: 412.6,
    caloriesLow: 300,
    caloriesHigh: 550,
    proteinG: 18.4,
    servings: 1,
    basis: 'One bowl.',
  };

  it('rounds, and keeps the estimate inside its range', () => {
    expect(tidy(meal)).toMatchObject({ calories: 413, proteinG: 18 });
    expect(tidy({ ...meal, caloriesLow: 500, caloriesHigh: 200 })).toMatchObject({
      caloriesLow: 413,
      caloriesHigh: 413,
    });
  });

  it('replaces numbers that make no sense', () => {
    expect(tidy({ ...meal, proteinG: -4, servings: 0 })).toMatchObject({
      proteinG: 0,
      servings: 1,
    });
  });
});

describe('percentileOf', () => {
  const table: [number, number][] = [
    [25, 34],
    [50, 49],
    [75, 71],
  ];

  it('reads between the points', () => {
    expect(percentileOf(49, table).percentile).toBe(50);
    expect(percentileOf(60, table).percentile).toBe(62.5);
  });

  it('only gives a bound past the ends', () => {
    expect(percentileOf(20, table)).toEqual({ percentile: 25, beyond: 'below' });
    expect(percentileOf(90, table)).toEqual({ percentile: 75, beyond: 'above' });
  });
});

describe('facts', () => {
  const me: Profile = { birthMonth: '1993-03', sex: 'male', country: 'US' };
  const days = (value: number, count = 5) => Array<number>(count).fill(value);
  const readings = (some: Partial<Readings>): Readings => ({
    restingHr: [],
    hrv: [],
    steps: [],
    sleepMinutes: [],
    weightLb: [],
    ...some,
  });
  const only = (some: Partial<Readings>, profile: Profile | undefined = me) => {
    const [fact, ...rest] = facts(readings(some), profile, '2026-12-20');
    expect(rest).toEqual([]);
    return fact;
  };

  it('puts a low resting heart rate near the top of the age band', () => {
    expect(only({ restingHr: days(57) })).toMatchObject({
      versus: 'US men 20–39',
      headline: 'Top 15%',
      text: 'Your 57 bpm resting is lower than about 85% of them.',
    });
  });

  it('calls a reading near the middle the median', () => {
    expect(only({ hrv: [46, 50, 48] })).toMatchObject({
      versus: 'men aged 30 on Fitbit',
      headline: 'Median',
      text: 'Your 48 ms HRV sits right on their median of 49.',
    });
  });

  it('only claims a bound past the table', () => {
    expect(only({ hrv: days(20) })).toMatchObject({
      headline: 'Bottom 25%',
      text: 'Your 20 ms HRV is lower than at least 75% of them.',
    });
  });

  it('compares steps and sleep', () => {
    expect(only({ steps: days(4839) })).toMatchObject({
      headline: '+1%',
      text: '4,839 steps a day against 4,774.',
    });
    expect(only({ sleepMinutes: [380, 400, 410] })).toMatchObject({
      versus: 'US men 18–44',
      headline: '6.6 h',
      text: "Over 3 tracked nights: you're with the 29% who get under 7.",
    });
  });

  it('says where a body size falls, without calling it good or bad', () => {
    const tall: Profile = { ...me, heightIn: 70 };
    // 180 lb at 70 in is a BMI of 25.8, between the 25th (24.9) and 50th (27.8) percentiles.
    expect(only({ weightLb: [230, 180] }, tall)).toEqual({
      trackerId: 'weight',
      versus: 'US men 30–39',
      headline: '33rd percentile',
      text: "Your BMI of 25.8 is higher than about 33% of them. BMI can't tell muscle from fat.",
      source: 'NHANES 2021–2023 body measurements, NCHS series 3 no. 50',
    });
    expect(only({ weightLb: [130] }, tall)).toMatchObject({
      headline: 'Under the 5th',
      text: expect.stringContaining('lower than at least 95% of them'),
    });
    expect(only({ weightLb: [320] }, tall)).toMatchObject({
      headline: 'Over the 95th',
      text: expect.stringContaining('higher than at least 95% of them'),
    });
  });

  it('skips body size without a height, a weight, or a row for the age', () => {
    const tall: Profile = { ...me, heightIn: 70 };
    const count = (weightLb: number[], profile: Profile) =>
      facts(readings({ weightLb }), profile, '2026-12-20').length;
    expect(count([180], tall)).toBe(1);
    expect(count([180], me)).toBe(0);
    expect(count([], tall)).toBe(0);
    expect(count([180], { ...tall, birthMonth: '2008-03' })).toBe(0);
    expect(count([180], { ...tall, country: 'CA' })).toBe(0);
    expect(count([180], { ...tall, birthMonth: '1940-01' })).toBe(1);
  });

  it('waits for a few days of readings', () => {
    expect(facts(readings({ restingHr: [57, 58], steps: [9000] }), me, '2026-12-20')).toEqual([]);
  });

  it('uses the women’s tables for a woman', () => {
    expect(only({ restingHr: days(57) }, { ...me, sex: 'female' })).toMatchObject({
      versus: 'US women 20–39',
      headline: 'Top 5%',
    });
  });

  it('keeps to what applies without a profile or outside the US', () => {
    const all = readings({
      restingHr: days(57),
      hrv: days(48),
      steps: days(5000),
      sleepMinutes: days(480),
    });
    const ids = (profile?: Profile) => facts(all, profile, '2026-12-20').map((f) => f.trackerId);
    expect(ids(me)).toEqual(['resting_hr', 'hrv', 'steps', 'sleep']);
    expect(ids()).toEqual(['steps']);
    expect(ids({ ...me, country: 'CA' })).toEqual(['hrv']);
    // Past the HRV study's oldest row, that comparison is dropped, not stretched.
    expect(OVERNIGHT_HRV.row(66)).toBeUndefined();
    expect(ids({ ...me, birthMonth: '1960-01' })).toEqual(['resting_hr', 'steps', 'sleep']);
  });
});

describe('profile', () => {
  it('keeps body size off the TV unless told otherwise', () => {
    expect(readBodySizeOnTv({})).toBe(false);
    expect(readBodySizeOnTv({ HUB_BODY_SIZE_ON_TV: 'no' })).toBe(false);
    expect(readBodySizeOnTv({ HUB_BODY_SIZE_ON_TV: ' Yes ' })).toBe(true);
    expect(() => readBodySizeOnTv({ HUB_BODY_SIZE_ON_TV: 'maybe' })).toThrow(/must be yes or no/);
  });

  it('needs a birth month and sex', () => {
    expect(readProfile({})).toBeUndefined();
    expect(readProfile({ HUB_SEX: 'male' })).toBeUndefined();
    expect(
      readProfile({ HUB_BIRTH_MONTH: '1993-03', HUB_SEX: 'Male', HUB_HEIGHT_IN: '70' }),
    ).toEqual({
      birthMonth: '1993-03',
      sex: 'male',
      heightIn: 70,
      country: 'US',
    });
  });

  it('names a bad key without repeating its value', () => {
    expect(() => readProfile({ HUB_BIRTH_MONTH: '06/1995' })).toThrow(/^HUB_BIRTH_MONTH must/);
    expect(() => readProfile({ HUB_BIRTH_MONTH: '1995-13' })).toThrow(/HUB_BIRTH_MONTH/);
    expect(() => readProfile({ HUB_SEX: 'm' })).toThrow('HUB_SEX must be male or female');
    expect(() => readProfile({ HUB_HEIGHT_IN: '180' })).toThrow(/HUB_HEIGHT_IN/);
    try {
      readProfile({ HUB_BIRTH_MONTH: 'secret-1993' });
    } catch (error) {
      expect(String(error)).not.toContain('secret');
    }
  });

  it('counts age from the first of the birth month', () => {
    const p: Profile = { birthMonth: '1993-03', sex: 'male', country: 'US' };
    expect(ageOn(p, '2026-02-28')).toBe(32);
    expect(ageOn(p, '2026-03-01')).toBe(33);
  });
});
