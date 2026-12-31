import type { Config } from './config.ts';
import type { Status } from './status.ts';

/** Tracker to metric to amount. Read from .env only, because the amounts are personal. */
export type Amounts = ReadonlyMap<string, Readonly<Record<string, number>>>;

/** Things done every day without logging them. */
export type Daily = Amounts;
/** The least that a day should add up to. */
export type Targets = Amounts;

/**
 * Reads HUB_DAILY or HUB_TARGETS, such as "water.volume=100, music.minutes=30". A mistake stops the hub and says
 * which item is wrong, but never echoes the amount.
 */
export function readAmounts(
  env: Record<string, string | undefined>,
  name: 'HUB_DAILY' | 'HUB_TARGETS',
  { trackers }: Config,
): Amounts {
  const amounts = new Map<string, Record<string, number>>();
  for (const item of (env[name] ?? '').split(',').map((s) => s.trim())) {
    if (item === '') continue;
    const [key = '', amount = ''] = item.split('=').map((s) => s.trim());
    const [trackerId = '', metricId = ''] = key.split('.');
    const tracker = trackers.find((t) => t.id === trackerId);
    if (!tracker?.metrics.some((m) => m.id === metricId)) {
      throw new Error(`${name}: there is no metric "${key}"`);
    }
    if (!(Number(amount) > 0 && Number.isFinite(Number(amount)))) {
      throw new Error(`${name}: ${key} needs an amount above zero, like ${key}=100`);
    }
    amounts.set(trackerId, { ...amounts.get(trackerId), [metricId]: Number(amount) });
  }
  return amounts;
}

/** Counts daily amounts as done today, unless something was logged today: a real entry wins. */
export const fillToday = (statuses: Status[], daily: Daily): Status[] =>
  statuses.map((status) => {
    const values = daily.get(status.tracker.id);
    if (!values || status.state === 'done') return status;
    return { ...status, state: 'done', daysOff: 0, values: { ...status.values, ...values } };
  });

/** How many days of the window reached a target. A day without anything logged had the daily amount. */
export function daysReached(
  logged: readonly { value: number }[],
  target: number,
  daily: number | undefined,
  windowDays: number,
): number {
  const reached = logged.filter((day) => day.value >= target).length;
  return daily !== undefined && daily >= target ? reached + windowDays - logged.length : reached;
}

/** Counts daily amounts as logged on every day of the window. */
export const fillDays = (
  logged: ReadonlyMap<string, number>,
  daily: Daily,
  windowDays: number,
): Map<string, number> =>
  new Map([...logged, ...[...daily.keys()].map((id): [string, number] => [id, windowDays])]);
