import type { Tracker } from './config.ts';

export type State = 'not_started' | 'done' | 'resting' | 'due' | 'overdue';
export type Status = {
  tracker: Tracker;
  state: State;
  daysOff: number;
  values: Record<string, number>;
};

/** The calendar date in a time zone, as YYYY-MM-DD. */
export const localDate = (at: Date, timeZone: string): string =>
  new Intl.DateTimeFormat('en-CA', {
    timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(at);

export const daysBetween = (from: string, to: string): number =>
  (Date.parse(to) - Date.parse(from)) / 86_400_000;

export function judge(
  tracker: Tracker,
  today: string,
  lastDate: string | undefined,
): Pick<Status, 'state' | 'daysOff'> {
  if (lastDate === undefined) return { state: 'not_started', daysOff: 0 };
  const since = daysBetween(lastDate, today);
  if (since <= 0) return { state: 'done', daysOff: 0 };
  if (tracker.optional) return { state: 'resting', daysOff: 0 };
  // Today is not a day off until it is over.
  const daysOff = since - 1;
  if (since < tracker.everyDays) return { state: 'resting', daysOff };
  return { state: since === tracker.everyDays ? 'due' : 'overdue', daysOff };
}
