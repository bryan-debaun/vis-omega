import { cp, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { afterEach, describe, expect, it } from 'vitest';
import { CONFIG_DIR, checkConfig, loadConfig, type Tracker, watchConfig } from '../src/config.ts';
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
    const t = { ...tracker('pushups'), everyDays };
    expect(judge(t, '2026-12-20', last)).toEqual({ state, daysOff });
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
      [overdue('italian', 3, { words: 13000 }), overdue('music', 9), overdue('pushups', 1)],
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
    await setEveryDays('pushups', 3);
    await watcher.check();
    expect(everyDays(watcher, 'pushups')).toBe(3);
    expect(changes()).toBe(1);
    expect(logged.at(-1)).toContain('pushups every 3 days');
  });

  it('does nothing when the files are the same', async () => {
    const { watcher, logged, changes } = await watch();
    await watcher.check();
    expect(changes()).toBe(0);
    expect(logged).toEqual([]);
  });

  it('keeps the last good config after a mistake, and says so once', async () => {
    const { watcher, logged, changes } = await watch();
    await setEveryDays('pushups', 0);
    await watcher.check();
    await watcher.check();
    expect(everyDays(watcher, 'pushups')).toBe(1);
    expect(changes()).toBe(0);
    expect(logged).toHaveLength(1);
    expect(logged[0]).toContain('pushups: everyDays must be a whole number');

    await writeFile(trackersFile(), '[{ "id": ');
    await watcher.check();
    expect(logged.at(-1)).toContain('trackers.json is not valid JSON');

    await cp(new URL('trackers.json', CONFIG_DIR), trackersFile());
    await setEveryDays('pushups', 2);
    await watcher.check();
    expect(everyDays(watcher, 'pushups')).toBe(2);
    expect(changes()).toBe(1);
  });
});
