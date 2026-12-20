import { describe, expect, it } from 'vitest';
import { checkConfig, loadConfig, type Tracker } from '../src/config.ts';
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
  new Heckler(config.quips).pick(statuses, count, clean);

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

  it('never mocks weight or water', () => {
    const lines = pick([overdue('weight', 30), overdue('water', 5)], 10);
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
