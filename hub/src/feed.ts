/**
 * Fills a tracker from a study app. The hub asks a URL every few minutes for the last days' study
 * time and a word count, and keeps the tracker's entries matching. The answer looks like
 * `{ "days": [{ "date": "2026-12-21", "minutes": 12.5 }], "words": 340 }`.
 */
import { randomUUID } from 'node:crypto';
import { z } from 'zod';
import type { Store } from './store.ts';

const SOURCE = 'study-feed';
const EVERY_MS = 5 * 60_000;

const answer = z.object({
  days: z.array(z.object({ date: z.iso.date(), minutes: z.number().nonnegative() })).max(366),
  words: z.number().nonnegative().optional(),
});
export type Feed = z.infer<typeof answer>;

export type FeedOptions = {
  store: Store;
  /** The tracker to fill. Its `minutes` metric adds up, and `words` is the newest count. */
  trackerId: string;
  today: string;
  now: Date;
};

/** Writes what differs from the feed. Returns how many entries changed. */
export async function applyFeed(feed: Feed, options: FeedOptions): Promise<number> {
  const { store, trackerId, today, now } = options;
  const days = feed.days.filter((d) => d.date <= today);
  // All of them: the last word count may be weeks old, and there are only a few a day.
  const mine = await store.entriesFrom(trackerId, SOURCE, '1970-01-01', today);
  let changed = 0;

  const write = async (metricId: string, date: string, value: number, replaces?: string) => {
    changed++;
    const entry = {
      id: randomUUID(),
      trackerId,
      metricId,
      value,
      occurredAt: date === today ? now : new Date(`${date}T12:00:00Z`),
      source: SOURCE,
      activity: '',
      foodId: '',
      servings: 0,
      meal: '',
    };
    await store.add(entry, date, replaces);
  };

  for (const { date, minutes } of days) {
    const old = mine.find((e) => e.metricId === 'minutes' && e.date === date);
    const value = Math.round(minutes);
    if (value === (old?.value ?? 0)) continue;
    // Nothing that day after all, such as when the study app's history was cleared.
    if (old && value === 0) {
      changed++;
      await store.undo(randomUUID(), old.id);
    } else {
      await write('minutes', date, value, old?.id);
    }
  }

  if (feed.words !== undefined) {
    // A count rather than a day's work, so a day only gets a new entry when it has moved. A fall
    // to nothing is written too, or the count from an earlier day would go on showing.
    const last = mine.findLast((e) => e.metricId === 'words');
    const words = Math.round(feed.words);
    if (words !== (last?.value ?? 0)) {
      await write('words', today, words, last?.date === today ? last.id : undefined);
    }
  }
  return changed;
}

export type FeedSource = {
  url: string;
  token: string;
  trackerId: string;
  store: Store;
  today: () => string;
  now: () => Date;
};

/** Checks the feed now and every few minutes, until the returned function is called. */
export function watchFeed({ url, token, today, now, ...options }: FeedSource): () => void {
  let problem = '';
  let busy = false;
  const check = async () => {
    if (busy) return;
    busy = true;
    try {
      const response = await fetch(url, {
        headers: { authorization: `Bearer ${token}` },
        signal: AbortSignal.timeout(15_000),
      });
      if (!response.ok) throw new Error(`it answered ${response.status}`);
      const feed = answer.parse(await response.json());
      const changed = await applyFeed(feed, { ...options, today: today(), now: now() });
      if (changed) console.log(`study feed: ${changed} entries changed`);
      problem = '';
    } catch (error) {
      // Said once, not every few minutes while the study app is off.
      const message = (error as Error).message;
      if (message !== problem) console.error(`study feed: ${message}`);
      problem = message;
    } finally {
      busy = false;
    }
  };
  void check();
  const timer = setInterval(check, EVERY_MS);
  return () => clearInterval(timer);
}
