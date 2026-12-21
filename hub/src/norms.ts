/**
 * Published reference numbers that a reading is compared against. Every number here was copied from
 * the source named next to it; none is estimated. A comparison is skipped where a table has no row
 * for the person, rather than borrowing a neighbour's.
 */

export type Sex = 'male' | 'female';
/** [percentile, value]: that share of people are at or below the value. Ascending. */
export type Percentiles = [number, number][];

type AgeBand<T> = { from: number; to: number; label: string; data: Record<Sex, T> };

const inBand = <T>(bands: AgeBand<T>[], age: number) =>
  bands.find((b) => age >= b.from && age <= b.to);

/**
 * Resting pulse of US adults with nothing that affects it, measured seated in a clinic.
 * NCHS, National Health Statistics Reports no. 41 (2011), tables 2 and 3: NHANES 1999–2008.
 */
export const RESTING_PULSE = {
  source: 'NHANES 1999–2008 resting pulse, NCHS report 41',
  bands: [
    {
      from: 20,
      to: 39,
      label: '20–39',
      data: {
        male: pulse(47, 50, 52, 55, 61, 69, 76, 84, 89, 95, 101),
        female: pulse(52, 55, 57, 60, 66, 74, 82, 89, 95, 99, 104),
      },
    },
    {
      from: 40,
      to: 59,
      label: '40–59',
      data: {
        male: pulse(46, 49, 52, 55, 61, 68, 77, 85, 90, 95, 104),
        female: pulse(51, 53, 56, 59, 64, 71, 79, 86, 92, 97, 101),
      },
    },
    {
      from: 60,
      to: 79,
      label: '60–79',
      data: {
        male: pulse(45, 48, 50, 54, 60, 67, 75, 84, 91, 98, 102),
        female: pulse(52, 54, 56, 59, 64, 70, 78, 86, 92, 96, 102),
      },
    },
  ] satisfies AgeBand<Percentiles>[],
  band: (age: number) => inBand(RESTING_PULSE.bands, age),
};

function pulse(...values: number[]): Percentiles {
  const at = [1, 2.5, 5, 10, 25, 50, 75, 90, 95, 97.5, 99];
  return values.map((value, i) => [at[i] ?? 0, value]);
}

/**
 * Overnight HRV (RMSSD, ms) of Fitbit wearers, measured 6–7 am, by year of age. Natarajan et al.,
 * "Heart rate variability with photoplethysmography in 8 million individuals" (preprint
 * 10.1101/772285, table S2; published in Lancet Digital Health, 2020).
 */
export const OVERNIGHT_HRV = {
  source: 'Natarajan et al. 2020, 8 million Fitbit users, 6–7 am',
  rows: [
    { age: 20, male: hrv(45, 66, 96), female: hrv(37, 56, 85) },
    { age: 25, male: hrv(35, 54, 79), female: hrv(32, 48, 73) },
    { age: 30, male: hrv(34, 49, 71), female: hrv(31, 45, 67) },
    { age: 35, male: hrv(31, 43, 62), female: hrv(29, 41, 60) },
    { age: 40, male: hrv(27, 38, 54), female: hrv(26, 37, 52) },
    { age: 45, male: hrv(25, 34, 48), female: hrv(24, 33, 46) },
    { age: 50, male: hrv(23, 31, 42), female: hrv(22, 31, 42) },
    { age: 55, male: hrv(21, 29, 39), female: hrv(22, 29, 40) },
    { age: 60, male: hrv(20, 27, 37), female: hrv(21, 28, 38) },
  ],
  /** The study's rows are single years five apart, so this is the nearest one not above the age. */
  row: (age: number) => OVERNIGHT_HRV.rows.findLast((r) => r.age <= age && age < r.age + 5),
};

function hrv(p25: number, median: number, p75: number): Percentiles {
  return [
    [25, p25],
    [50, median],
    [75, p75],
  ];
}

/** Average daily steps counted by smartphones in the US. Althoff et al., Nature 547 (2017). */
export const US_STEPS = {
  source: 'Althoff et al. 2017, Nature, smartphone step counts',
  average: 4774,
};

/**
 * Body mass index of US adults, measured in a clinic. NCHS, Vital and Health Statistics series 3,
 * no. 50 (2025), table 10: NHANES August 2021–August 2023. Leaves out pregnant women.
 */
export const BODY_SIZE = {
  source: 'NHANES 2021–2023 body measurements, NCHS series 3 no. 50',
  bands: [
    {
      from: 20,
      to: 29,
      label: '20–29',
      data: {
        male: bmi(18.9, 19.9, 21.6, 23.3, 27.0, 31.1, 34.2, 36.1, 39.6),
        female: bmi(18.6, 19.9, 21.0, 22.2, 25.5, 31.6, 36.6, 39.7, 45.6),
      },
    },
    {
      from: 30,
      to: 39,
      label: '30–39',
      data: {
        male: bmi(21.2, 22.7, 23.3, 24.9, 27.8, 33.0, 35.6, 38.0, 42.5),
        female: bmi(19.7, 21.3, 22.3, 24.2, 28.6, 35.2, 40.4, 42.1, 47.4),
      },
    },
    {
      from: 40,
      to: 49,
      label: '40–49',
      data: {
        male: bmi(22.2, 23.3, 24.1, 25.7, 28.9, 33.5, 35.8, 39.2, 45.0),
        female: bmi(19.7, 21.9, 23.0, 24.6, 28.5, 35.1, 38.8, 41.0, 45.6),
      },
    },
    {
      from: 50,
      to: 59,
      label: '50–59',
      data: {
        male: bmi(21.6, 23.0, 24.1, 25.5, 29.0, 33.3, 36.6, 38.9, 44.6),
        female: bmi(20.8, 22.3, 23.4, 24.9, 30.0, 36.5, 40.2, 42.4, 45.9),
      },
    },
    {
      from: 60,
      to: 69,
      label: '60–69',
      data: {
        male: bmi(21.2, 22.7, 23.9, 25.2, 28.3, 32.1, 34.1, 36.0, 39.9),
        female: bmi(20.0, 22.0, 23.1, 24.8, 28.8, 34.5, 37.9, 40.0, 42.5),
      },
    },
    {
      from: 70,
      to: 79,
      label: '70–79',
      data: {
        male: bmi(21.6, 22.9, 23.9, 25.6, 28.8, 32.3, 34.6, 36.5, 39.2),
        female: bmi(20.7, 22.0, 23.2, 24.7, 28.0, 33.4, 36.5, 38.3, 42.2),
      },
    },
    {
      from: 80,
      to: 200,
      label: '80 and over',
      data: {
        male: bmi(21.1, 22.8, 24.2, 24.6, 27.2, 30.2, 32.1, 32.6, 34.8),
        female: bmi(19.2, 21.1, 22.0, 23.6, 26.9, 31.3, 33.3, 34.7, 36.3),
      },
    },
  ] satisfies AgeBand<Percentiles>[],
  band: (age: number) => inBand(BODY_SIZE.bands, age),
};

function bmi(...values: number[]): Percentiles {
  const at = [5, 10, 15, 25, 50, 75, 85, 90, 95];
  return values.map((value, i) => [at[i] ?? 0, value]);
}

/**
 * Share of US adults sleeping under 7 hours a day. NCHS QuickStats from NHIS 2020 (MMWR 71(10),
 * 2022).
 */
export const SHORT_SLEEP = {
  source: 'NHIS 2020, NCHS QuickStats',
  bands: [
    { from: 18, to: 44, label: '18–44', data: { male: 28.8, female: 25.6 } },
    { from: 45, to: 64, label: '45–64', data: { male: 31.1, female: 30.7 } },
    { from: 65, to: 200, label: '65 and over', data: { male: 22.6, female: 25.5 } },
  ] satisfies AgeBand<number>[],
  band: (age: number) => inBand(SHORT_SLEEP.bands, age),
};

/**
 * The share of people at or below a value, read between the table's points. Outside them, only a
 * bound is known: `beyond` says which way.
 */
export function percentileOf(
  value: number,
  table: Percentiles,
): { percentile: number; beyond?: 'below' | 'above' } {
  const first = table[0];
  const last = table.at(-1);
  if (!first || !last) throw new Error('empty table');
  if (value < first[1]) return { percentile: first[0], beyond: 'below' };
  if (value > last[1]) return { percentile: last[0], beyond: 'above' };
  for (let i = 1; i < table.length; i++) {
    const [p0, v0] = table[i - 1] as [number, number];
    const [p1, v1] = table[i] as [number, number];
    if (value <= v1)
      return { percentile: v1 === v0 ? p1 : p0 + ((value - v0) / (v1 - v0)) * (p1 - p0) };
  }
  return { percentile: last[0] };
}
