import { describe, expect, it } from 'vitest';
import {
  easySpeed,
  type History,
  type PlanStep,
  pieceSplits,
  plan,
  type Sport,
  tips,
  usualMeters,
  usualMinutes,
} from '../src/briefing.ts';
import type { Step } from '../src/workouts.ts';

const MPH = 0.44704;
const did = (minutes: number, metersPerSecond: number, effort: number): Step => ({
  kind: 'work',
  seconds: minutes * 60,
  meters: metersPerSecond * minutes * 60,
  effort,
});
const history = (logged: Step[][] = [], longest = 0): History => ({
  logged,
  distances: longest ? [{ meters: longest, days: 5 }] : [],
});
const minutesOf = (steps: PlanStep[]) => steps.reduce((sum, s) => sum + s.seconds, 0) / 60;
const metersOf = (steps: PlanStep[]) => steps.reduce((sum, s) => sum + s.meters, 0);
const mph = (s?: PlanStep) => (s ? s.meters / s.seconds / MPH : 0);
const split = (s?: PlanStep) => (s ? (500 * s.seconds) / s.meters : 0);
const topics = (sport: Sport, past: History, minutes = 45, twoK: number | null = null) =>
  tips(sport, plan(sport, minutes, past, twoK), past, twoK).map((t) => t.topic);

describe('easySpeed', () => {
  it('is the fastest that felt easy, from blocks long enough to tell', () => {
    const last = [did(10, 2.4, 4), did(10, 2.6, 7), did(2, 4, 2)];
    expect(easySpeed(history([last, [did(10, 2.2, 3)]]))).toBeCloseTo(2.4, 9);
    // The average is 2.3.
    expect(easySpeed(history([[did(10, 2.2, 3), did(10, 2.4, 4)]]))).toBeCloseTo(2.35, 9);
  });
  it('stays below what felt hard, or what was never rated', () => {
    expect(easySpeed(history([[did(10, 2.6, 7), did(10, 2.8, 8)]]))).toBeCloseTo(2.47, 9);
    expect(easySpeed(history([[did(30, 2.5, 0)]]))).toBeCloseTo(2.25, 9);
    expect(easySpeed(history())).toBe(0);
  });
});

describe('plan', () => {
  const easyLast = [did(30, 5 * MPH, 4)];
  const hardLast = [did(20, 5 * MPH, 4), did(10, 6 * MPH, 8)];

  it('goes by feel when there is nothing to go on', () => {
    const { title, steps } = plan('run', 45, history(), null);
    expect(title).toBe('Easy run');
    expect(steps[1]).toMatchObject({ seconds: 2100, meters: 0, effortFrom: 3, effortTo: 4 });
  });

  it('runs easy after a hard one, and quicker at the end after an easy one', () => {
    const easy = plan('run', 45, history([hardLast]), null);
    expect(easy.steps.map((s) => s.kind)).toEqual(['warm_up', 'work', 'cool_down']);
    expect(mph(easy.steps[1])).toBeCloseTo(5, 9);
    const quicker = plan('run', 45, history([easyLast]), null);
    expect(quicker.steps.map((s) => s.effortTo)).toEqual([2, 4, 6, 2]);
    expect(mph(quicker.steps[2])).toBeCloseTo(5.4, 9);
    expect(minutesOf(quicker.steps)).toBe(45);
  });

  it('stays easy when nobody said how the last one felt', () => {
    const past = history([[did(30, 5 * MPH, 0)]]);
    expect(plan('run', 45, past, null).title).toBe('Easy run');
    expect(plan('erg', 45, past, 120).title).toBe('Easy erg in pieces');
    const why = tips('run', plan('run', 45, past, null), past, null).find(
      (t) => t.topic === 'Why this one',
    );
    expect(why?.text).toContain('didn’t rate');
  });

  it('never goes more than 10% past the longest recent run', () => {
    for (const last of [easyLast, hardLast]) {
      for (const minutes of [30, 45, 60]) {
        for (const longest of [4000, 4900, 6000]) {
          const { steps } = plan('run', minutes, history([last], longest), null);
          expect(metersOf(steps)).toBeLessThanOrEqual(longest * 1.1 + 1e-6);
          expect(minutesOf(steps)).toBeLessThanOrEqual(minutes);
          expect(minutesOf(steps)).toBeGreaterThan(20);
        }
      }
    }
    // Only the last 30 days count.
    const old: History = { logged: [hardLast], distances: [{ meters: 1000, days: 31 }] };
    expect(minutesOf(plan('run', 60, old, null).steps)).toBe(60);
  });

  it('guesses erg splits from a 2k, until there is a log', () => {
    const target = (past: History) => {
      const work = plan('erg', 45, past, 120).steps.filter((s) => s.kind === 'work');
      return (500 * minutesOf(work) * 60) / metersOf(work);
    };
    expect(target(history())).toBeCloseTo(147, 0);
    expect(target(history([[did(10, 500 / 140, 4), did(10, 4, 7)]]))).toBeCloseTo(140, 0);
    expect(plan('erg', 45, history(), null).steps[1]).toMatchObject({ meters: 0, effortTo: 4 });
  });

  it('holds back in the first pieces, and finishes strongest', () => {
    expect(pieceSplits(4, 154)).toEqual([156, 156, 153, 151]);
    for (const count of [2, 3, 4, 5, 6, 7]) {
      const splits = pieceSplits(count, 154);
      expect(splits).toEqual(splits.toSorted((a, b) => b - a));
      const average = splits.reduce((sum, s) => sum + s, 0) / count;
      expect(Math.abs(average - 154)).toBeLessThanOrEqual(0.5);
    }
    // All of it was hard, so the target is a little slower than the slowest.
    const past = history([[did(9, 500 / 140, 7), did(9, 500 / 146, 6)]]);
    const { steps } = plan('erg', 50, past, null);
    expect(
      steps
        .filter((s) => s.kind === 'work')
        .map(split)
        .map(Math.round),
    ).toEqual([156, 156, 153, 151]);
    const tip = tips('erg', plan('erg', 50, past, null), past, null).find(
      (t) => t.topic === 'Target split',
    );
    expect(tip?.text).toContain('Aim to average 2:34: 2:36, 2:36, 2:33, 2:31.');
  });

  it('breaks the erg into pieces, and fits the time', () => {
    for (const past of [history(), history([[did(20, 3.4, 3)]])]) {
      for (const minutes of [20, 30, 45, 60]) {
        const { steps } = plan('erg', minutes, past, 125);
        const pieces = steps.filter((s) => s.kind === 'work');
        expect(pieces.length).toBeGreaterThan(1);
        expect(Math.max(...pieces.map((s) => s.seconds))).toBeLessThanOrEqual(840);
        expect(steps.filter((s) => s.kind === 'rest')).toHaveLength(pieces.length - 1);
        expect(minutesOf(steps)).toBeGreaterThan(minutes - 8);
        // Two pieces are the least there is, so the shortest one can run a little over.
        expect(minutesOf(steps)).toBeLessThanOrEqual(minutes + 2);
      }
    }
  });

  it('starts the erg short, and plans rides by the hour', () => {
    expect(usualMinutes('erg', 60, history())).toBe(30);
    expect(usualMinutes('erg', 60, history([[did(20, 3.4, 3)]]))).toBe(60);
    expect(usualMinutes('run', 60, history())).toBe(60);
    expect(usualMinutes('ride', 60, history())).toBe(120);
    expect(minutesOf(plan('soccer', 20, history(), null).steps)).toBe(20);
  });
});

describe('tips', () => {
  it('fit the plan', () => {
    const slow = history([[did(30, 5 * MPH, 7)]], 3000);
    expect(topics('run', slow)).toContain('Incline');
    expect(topics('run', slow)).toContain('Distance');
    expect(topics('run', history([[did(30, 9 * MPH, 7)]]))).not.toContain('Incline');
    expect(topics('erg', history(), 45, 120)).toContain('Splits');
    expect(topics('erg', history(), 45, 120)).toEqual(
      expect.arrayContaining(['Connect by Bluetooth', 'On the monitor']),
    );
    expect(topics('erg', slow, 45, 120)).not.toContain('Splits');
    expect(topics('ride', history(), 120)).toContain('Food');
    expect(topics('ride', history(), 60)).not.toContain('Food');
  });

  it('say so when the run is shorter than asked for', () => {
    const past = history([[did(30, 5 * MPH, 7)]], 3000);
    const text = (minutes: number) =>
      tips('run', plan('run', minutes, past, null), past, null).find((t) => t.topic === 'Distance')
        ?.text;
    expect(text(60)).toContain('shorter than you asked for');
    expect(text(20)).not.toContain('shorter than you asked for');
  });
});

describe('usualMeters', () => {
  it('is the one in the middle', () => {
    const distances = [10, 90, 30].map((meters) => ({ meters, days: 1 }));
    expect(usualMeters({ logged: [], distances })).toBe(30);
    expect(usualMeters(history())).toBe(0);
  });
});
