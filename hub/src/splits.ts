/** A part of a workout at one speed. */
export type Block = { seconds: number; meters: number };
/** A stretch of a workout, counted in seconds from its start. */
export type Stretch = Block & { from: number };
/** How to split a workout up. */
export type SplitEvery = { by: 'seconds' | 'meters'; every: number };
export type Reading = { second: number; bpm: number };

/** Below this, what is left at the end is rounding and not a split. */
const LEAST_SECONDS = 1;
const TINY = 1e-9;

/** Each block as a stretch, one after another. */
export function stretches(blocks: Block[]): Stretch[] {
  let from = 0;
  return blocks.map(({ seconds, meters }) => {
    const stretch = { from, seconds, meters };
    from += seconds;
    return stretch;
  });
}

/**
 * The part of a workout worth splitting: from the first block of work to the last, with the rests
 * between them. Without any work, that is all of it. [from] is the second it starts.
 */
export function body<B extends Block & { kind: string }>(
  steps: B[],
): { from: number; blocks: B[] } {
  const isWork = (step: B) => step.kind === 'work';
  const first = steps.findIndex(isWork);
  if (first < 0) return { from: 0, blocks: steps };
  const from = steps.slice(0, first).reduce((sum, s) => sum + s.seconds, 0);
  return { from, blocks: steps.slice(first, steps.findLastIndex(isWork) + 1) };
}

/** Cuts blocks every so many seconds or meters. The last one is whatever is left. */
export function splits(blocks: Block[], { by, every }: SplitEvery, from = 0): Stretch[] {
  const done: Stretch[] = [];
  let open: Stretch = { from, seconds: 0, meters: 0 };
  for (const block of blocks) {
    let left = 1; // the share of this block still to be placed
    while (left > TINY) {
      // Standing still never fills a split by distance.
      const fits = block[by] > 0 ? (every - open[by]) / block[by] : Number.POSITIVE_INFINITY;
      const full = fits <= left + TINY;
      const share = full ? Math.min(fits, left) : left;
      open.seconds += block.seconds * share;
      open.meters += block.meters * share;
      left -= share;
      if (full) {
        done.push(open);
        open = { from: open.from + open.seconds, seconds: 0, meters: 0 };
      }
    }
  }
  if (open.seconds >= LEAST_SECONDS) done.push(open);
  return done;
}

/** The average heart rate of a stretch, and how many readings that is. Zero without any. */
export function heartRate(readings: Reading[], { from, seconds }: Stretch) {
  const inside = readings.filter((r) => r.second >= from && r.second < from + seconds);
  const sum = inside.reduce((total, r) => total + r.bpm, 0);
  return { bpm: inside.length ? sum / inside.length : 0, readings: inside.length };
}
