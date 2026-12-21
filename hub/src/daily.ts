import type { Config } from './config.ts';
import type { Status } from './status.ts';

/** Tracker to metric to amount: things done every day without logging them. Read from .env only. */
export type Daily = ReadonlyMap<string, Readonly<Record<string, number>>>;

/**
 * Reads HUB_DAILY, such as "water.volume=100, music.minutes=30". A mistake stops the hub and says
 * which item is wrong, but never echoes the amount.
 */
export function readDaily(env: Record<string, string | undefined>, { trackers }: Config): Daily {
  const daily = new Map<string, Record<string, number>>();
  for (const item of (env.HUB_DAILY ?? '').split(',').map((s) => s.trim())) {
    if (item === '') continue;
    const [name = '', amount = ''] = item.split('=').map((s) => s.trim());
    const [trackerId = '', metricId = ''] = name.split('.');
    const tracker = trackers.find((t) => t.id === trackerId);
    if (!tracker?.metrics.some((m) => m.id === metricId)) {
      throw new Error(`HUB_DAILY: there is no metric "${name}"`);
    }
    if (!(Number(amount) > 0 && Number.isFinite(Number(amount)))) {
      throw new Error(`HUB_DAILY: ${name} needs an amount above zero, like ${name}=100`);
    }
    daily.set(trackerId, { ...daily.get(trackerId), [metricId]: Number(amount) });
  }
  return daily;
}

/** Counts daily amounts as done today, unless something was logged today: a real entry wins. */
export const fillToday = (statuses: Status[], daily: Daily): Status[] =>
  statuses.map((status) => {
    const values = daily.get(status.tracker.id);
    if (!values || status.state === 'done') return status;
    return { ...status, state: 'done', daysOff: 0, values: { ...status.values, ...values } };
  });

/** Counts daily amounts as logged on every day of the window. */
export const fillDays = (
  logged: ReadonlyMap<string, number>,
  daily: Daily,
  windowDays: number,
): Map<string, number> =>
  new Map([...logged, ...[...daily.keys()].map((id): [string, number] => [id, windowDays])]);
