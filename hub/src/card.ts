import type { Tracker } from './config.ts';
import {
  BODY_SIZE,
  OVERNIGHT_HRV,
  type Percentiles,
  percentileOf,
  RESTING_PULSE,
  SHORT_SLEEP,
  US_STEPS,
} from './norms.ts';
import { ageOn, type Profile } from './profile.ts';

/** Ratings and averages look back this many days, today included. */
export const WINDOW_DAYS = 14;
/** Fewer days than this, and an average says more about luck than about you. */
export const MIN_DAYS = 3;

/** The tracker and metric each comparison reads. A config without one skips that comparison. */
export const MEASURES = {
  restingHr: { trackerId: 'resting_hr', metricId: 'bpm' },
  hrv: { trackerId: 'hrv', metricId: 'rmssd' },
  steps: { trackerId: 'steps', metricId: 'steps' },
  sleepMinutes: { trackerId: 'sleep', metricId: 'minutes' },
  weightLb: { trackerId: 'weight', metricId: 'weight' },
} as const;
/** One value for each day in the window that has one, oldest first. */
export type Readings = Record<keyof typeof MEASURES, number[]>;

export type GroupRating = { group: string; rating: number };
export type Fact = {
  trackerId: string;
  versus: string;
  headline: string;
  text: string;
  source: string;
};

/**
 * 0 to 99 for each group: how much of the window kept each tracker's cadence, averaged over the
 * group's trackers. A daily tracker logged on 7 of 14 days scores half; a weekly one logged twice
 * scores full. A daily target counts as one more tracker, by the days that reached it. Optional
 * trackers are left out unless they are `rated`. Overall is the average of the groups, so a big group does not outweigh the rest.
 */
export function ratings(
  trackers: Tracker[],
  daysLogged: ReadonlyMap<string, number>,
  targetDays: readonly { trackerId: string; days: number }[] = [],
): { overall: number; groups: GroupRating[] } {
  const shares = new Map<string, number[]>();
  const add = (group: string, share: number) =>
    shares.set(group, [...(shares.get(group) ?? []), Math.min(1, share)]);
  for (const t of trackers) {
    if (!t.optional || t.rated) {
      add(t.group, ((daysLogged.get(t.id) ?? 0) * t.everyDays) / WINDOW_DAYS);
    }
    for (const { days } of targetDays.filter((d) => d.trackerId === t.id)) {
      add(t.group, days / WINDOW_DAYS);
    }
  }
  const groups = [...shares].map(([group, s]) => ({ group, rating: Math.round(99 * mean(s)) }));
  const overall = groups.length === 0 ? 0 : Math.round(mean(groups.map((g) => g.rating)));
  return { overall, groups };
}

/** Comparisons with published numbers for people like the profile, in a fixed order. */
export function facts(readings: Readings, profile: Profile | undefined, today: string): Fact[] {
  const found: Fact[] = [];
  const age = profile && ageOn(profile, today);
  const us = profile?.country === 'US';
  const people = profile?.sex === 'female' ? 'women' : 'men';

  const pulseBand = age === undefined ? undefined : RESTING_PULSE.band(age);
  if (profile && us && pulseBand && enough(readings.restingHr)) {
    const bpm = Math.round(mean(readings.restingHr));
    found.push({
      trackerId: MEASURES.restingHr.trackerId,
      versus: `US ${people} ${pulseBand.label}`,
      source: RESTING_PULSE.source,
      ...standing(bpm, pulseBand.data[profile.sex], {
        lowerIsBetter: true,
        reading: `Your ${bpm} bpm resting`,
      }),
    });
  }

  const hrvRow = age === undefined ? undefined : OVERNIGHT_HRV.row(age);
  if (profile && hrvRow && enough(readings.hrv)) {
    const ms = Math.round(mean(readings.hrv));
    found.push({
      trackerId: MEASURES.hrv.trackerId,
      versus: `${people} aged ${hrvRow.age} on Fitbit`,
      source: OVERNIGHT_HRV.source,
      ...standing(ms, hrvRow[profile.sex], { lowerIsBetter: false, reading: `Your ${ms} ms HRV` }),
    });
  }

  // Everyone's average, so it needs no profile; but it is the US's.
  if ((profile === undefined || us) && enough(readings.steps)) {
    const steps = Math.round(mean(readings.steps));
    const change = Math.round((steps / US_STEPS.average - 1) * 100);
    found.push({
      trackerId: MEASURES.steps.trackerId,
      versus: 'the US average',
      headline: `${change > 0 ? '+' : change < 0 ? '−' : '±'}${Math.abs(change)}%`,
      text: `${thousands(steps)} steps a day against ${thousands(US_STEPS.average)}.`,
      source: US_STEPS.source,
    });
  }

  const sleepBand = age === undefined ? undefined : SHORT_SLEEP.band(age);
  if (profile && us && sleepBand && enough(readings.sleepMinutes)) {
    const hours = mean(readings.sleepMinutes) / 60;
    const short = Math.round(sleepBand.data[profile.sex]);
    const nights = readings.sleepMinutes.length;
    found.push({
      trackerId: MEASURES.sleepMinutes.trackerId,
      versus: `US ${people} ${sleepBand.label}`,
      headline: `${hours.toFixed(1)} h`,
      text:
        hours < 7
          ? `Over ${nights} tracked nights: you're with the ${short}% who get under 7.`
          : `Over ${nights} tracked nights. ${short}% of them get under 7.`,
      source: SHORT_SLEEP.source,
    });
  }
  // The newest weight, not an average: it is logged about once a week.
  const weightLb = readings.weightLb.at(-1);
  const bodyBand = age === undefined ? undefined : BODY_SIZE.band(age);
  if (profile?.heightIn && us && bodyBand && weightLb !== undefined) {
    found.push({
      trackerId: MEASURES.weightLb.trackerId,
      versus: `US ${people} ${bodyBand.label}`,
      source: BODY_SIZE.source,
      ...bodySize(weightLb, profile.heightIn, bodyBand.data[profile.sex]),
    });
  }
  return found;
}

/** Says where a BMI falls and nothing about whether that is good, because it has no better end. */
function bodySize(
  weightLb: number,
  heightIn: number,
  table: Percentiles,
): Pick<Fact, 'headline' | 'text'> {
  const bmi = Math.round(((weightLb * 0.45359237) / (heightIn * 0.0254) ** 2) * 10) / 10;
  const { percentile, beyond } = percentileOf(bmi, table);
  const rank = Math.round(percentile);
  const caveat = "BMI can't tell muscle from fat.";
  if (beyond) {
    const [side, share] = beyond === 'below' ? ['lower', 100 - rank] : ['higher', rank];
    return {
      headline: `${beyond === 'below' ? 'Under' : 'Over'} the ${ordinal(rank)}`,
      text: `Your BMI of ${bmi} is ${side} than at least ${share}% of them. ${caveat}`,
    };
  }
  return {
    headline: `${ordinal(rank)} percentile`,
    text: `Your BMI of ${bmi} is higher than about ${rank}% of them. ${caveat}`,
  };
}

function ordinal(n: number): string {
  const teen = n % 100 >= 11 && n % 100 <= 13;
  return `${n}${teen ? 'th' : (['th', 'st', 'nd', 'rd'][n % 10] ?? 'th')}`;
}

/** Where a reading stands in a table, as a short headline and a sentence. */
function standing(
  value: number,
  table: Percentiles,
  { lowerIsBetter, reading }: { lowerIsBetter: boolean; reading: string },
): Pick<Fact, 'headline' | 'text'> {
  const { percentile, beyond } = percentileOf(value, table);
  // The share of people this reading beats.
  const beats = lowerIsBetter ? 100 - percentile : percentile;
  const [better, worse] = lowerIsBetter ? ['lower', 'higher'] : ['higher', 'lower'];
  const median = table.find(([p]) => p === 50)?.[1];
  if (beyond === undefined && Math.abs(beats - 50) <= 5 && median !== undefined) {
    return { headline: 'Median', text: `${reading} sits right on their median of ${median}.` };
  }
  // Past the table's last point, the share is only a bound.
  const about = beyond === undefined ? 'about' : 'at least';
  return beats > 50
    ? {
        headline: `Top ${Math.max(1, Math.round(100 - beats))}%`,
        text: `${reading} is ${better} than ${about} ${Math.round(beats)}% of them.`,
      }
    : {
        headline: `Bottom ${Math.max(1, Math.round(beats))}%`,
        text: `${reading} is ${worse} than ${about} ${Math.round(100 - beats)}% of them.`,
      };
}

const enough = (values: number[]) => values.length >= MIN_DAYS;
const mean = (values: number[]) => values.reduce((sum, v) => sum + v, 0) / values.length;
const thousands = (n: number) => n.toLocaleString('en-US');
