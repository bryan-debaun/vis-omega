import { describe, expect, it } from 'vitest';
import { body, heartRate, splits, stretches } from '../src/splits.ts';

const block = (minutes: number, meters: number) => ({ seconds: minutes * 60, meters });
const MILE = 1609.344;
/** A block on a treadmill set to a speed in mph. */
const mph = (minutes: number, speed: number) => block(minutes, (speed * MILE * minutes) / 60);
const rounded = (list: { seconds: number; meters: number }[]) =>
  list.map((s) => [Math.round(s.seconds), Math.round(s.meters)]);

describe('splits', () => {
  it('cuts through blocks of different speeds', () => {
    // 4 mph is 15 minutes a mile, 6 mph is 10.
    const run = [mph(7.5, 4), mph(20, 6)];
    expect(rounded(splits(run, { by: 'meters', every: MILE }))).toEqual([
      [750, 1609], // half of it at each speed
      [600, 1609],
      [300, 805], // what was left
    ]);
  });

  it('cuts by time', () => {
    const run = [block(5, 500), block(10, 2000)];
    expect(rounded(splits(run, { by: 'seconds', every: 360 }))).toEqual([
      [360, 700],
      [360, 1200],
      [180, 600],
    ]);
  });

  it('has nothing left over when it comes out even', () => {
    // Speeds like these don't add up to exactly 3 miles in floating point.
    const run = [mph(10, 5.4), mph(10, 6.3), mph(10, 6.3)];
    expect(splits(run, { by: 'meters', every: MILE })).toHaveLength(3);
    expect(splits(run, { by: 'seconds', every: 600 })).toHaveLength(3);
  });

  it('counts standing still in the split it happened in', () => {
    const run = [block(5, 1000), block(2, 0), block(5, 1000)];
    expect(rounded(splits(run, { by: 'meters', every: 1500 }))).toEqual([
      [570, 1500],
      [150, 500],
    ]);
  });

  it('starts each one where the last one stopped, and loses nothing', () => {
    const run = [mph(5, 3), mph(12, 5.1), mph(9, 5.7), mph(4, 3)];
    for (const every of [
      { by: 'meters', every: 400 },
      { by: 'seconds', every: 77 },
    ] as const) {
      const cut = splits(run, every);
      let from = 0;
      for (const s of cut) {
        expect(s.from).toBeCloseTo(from, 6);
        from += s.seconds;
      }
      expect(from).toBeCloseTo(1800, 6);
      expect(cut.reduce((sum, s) => sum + s.meters, 0)).toBeCloseTo(
        run.reduce((sum, b) => sum + b.meters, 0),
        6,
      );
    }
    expect(splits([], { by: 'meters', every: 400 })).toEqual([]);
  });
});

describe('body', () => {
  const step = (kind: string, minutes: number) => ({ kind, ...block(minutes, minutes * 100) });

  it('leaves out what comes before and after the work, but not the rests in it', () => {
    const work = [step('work', 4), step('rest', 1), step('work', 4)];
    const run = [
      step('rest', 1),
      step('warm_up', 5),
      ...work,
      step('rest', 2),
      step('cool_down', 5),
    ];
    expect(body(run)).toEqual({ from: 360, blocks: work });
    const [first] = splits(work, { by: 'seconds', every: 60 }, 360);
    expect(first).toMatchObject({ from: 360, seconds: 60 });
  });

  it('is all of it when nothing is marked as work', () => {
    const run = [step('warm_up', 5), step('cool_down', 5)];
    expect(body(run)).toEqual({ from: 0, blocks: run });
    expect(body([])).toEqual({ from: 0, blocks: [] });
  });
});

describe('heartRate', () => {
  it('averages only the readings inside', () => {
    const [first, second] = stretches([block(1, 100), block(1, 100)]);
    const readings = [
      { second: 0, bpm: 100 },
      { second: 59, bpm: 120 },
      { second: 60, bpm: 170 },
    ];
    expect(first && heartRate(readings, first)).toEqual({ bpm: 110, readings: 2 });
    expect(second && heartRate(readings, second)).toEqual({ bpm: 170, readings: 1 });
    expect(heartRate([], { from: 0, seconds: 60, meters: 0 })).toEqual({ bpm: 0, readings: 0 });
  });
});
