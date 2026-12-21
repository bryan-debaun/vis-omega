import type { Sex } from './norms.ts';

/** Who the readings belong to, for comparisons with people like them. Read from .env only. */
export type Profile = {
  /** YYYY-MM. A month is enough to know the age band, and keeps the exact birthday out. */
  birthMonth: string;
  sex: Sex;
  /** For the body-size comparison, which is skipped without it. */
  heightIn?: number;
  /** Whose population tables apply. Every one so far is from the US. */
  country: string;
};

/**
 * Reads the HUB_* profile keys. Without a birth month and sex there is no profile, and only the
 * comparisons that need neither are made. A key that is set but malformed stops the hub, naming
 * the key but never echoing the value.
 */
export function readProfile(env: Record<string, string | undefined>): Profile | undefined {
  const birthMonth = env.HUB_BIRTH_MONTH?.trim() || undefined;
  const sex = env.HUB_SEX?.trim().toLowerCase() || undefined;
  const height = env.HUB_HEIGHT_IN?.trim() || undefined;
  if (birthMonth !== undefined && !isMonth(birthMonth)) {
    throw new Error('HUB_BIRTH_MONTH must look like 1990-06');
  }
  if (sex !== undefined && sex !== 'male' && sex !== 'female') {
    throw new Error('HUB_SEX must be male or female');
  }
  const heightIn = height === undefined ? undefined : Number(height);
  if (heightIn !== undefined && !(heightIn >= 36 && heightIn <= 108)) {
    throw new Error('HUB_HEIGHT_IN must be a height in inches, such as 70');
  }
  if (birthMonth === undefined || sex === undefined) return undefined;
  const country = env.HUB_COUNTRY?.trim().toUpperCase() || 'US';
  return { birthMonth, sex, country, ...(heightIn === undefined ? {} : { heightIn }) };
}

/**
 * Whether the body-size comparison may show on the TV, which anyone in the room can see. Off unless
 * HUB_BODY_SIZE_ON_TV is yes. The phone always gets it.
 */
export function readBodySizeOnTv(env: Record<string, string | undefined>): boolean {
  const answer = env.HUB_BODY_SIZE_ON_TV?.trim().toLowerCase() || 'no';
  if (answer !== 'yes' && answer !== 'no') throw new Error('HUB_BODY_SIZE_ON_TV must be yes or no');
  return answer === 'yes';
}

function isMonth(text: string): boolean {
  const match = /^(\d{4})-(\d{2})$/.exec(text);
  const month = Number(match?.[2]);
  return match !== null && month >= 1 && month <= 12;
}

/**
 * Age in whole years on a YYYY-MM-DD date. Only the birth month is known, so the birthday is taken
 * as the first of it: at most a month early.
 */
export function ageOn(profile: Profile, date: string): number {
  const [by, bm] = profile.birthMonth.split('-').map(Number) as [number, number];
  const [y, m] = date.split('-').map(Number) as [number, number];
  return y - by - (m < bm ? 1 : 0);
}
