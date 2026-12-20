import quipsJson from '../config/quips.json' with { type: 'json' };
import trackersJson from '../config/trackers.json' with { type: 'json' };

export type Metric = { id: string; unit: string; kind: 'sum' | 'latest' };
export type Tracker = {
  id: string;
  name: string;
  group: string;
  everyDays: number;
  /** Which set of lines to use when it is overdue. Without one, it is never mocked. */
  quips?: string;
  metrics: Metric[];
};
export type QuipTemplate = { text: string; swears?: boolean };
export type Config = { trackers: Tracker[]; quips: Record<string, QuipTemplate[]> };

/** The {names} a line needs filled in. */
export const slots = (text: string): string[] =>
  [...text.matchAll(/\{(\w+)\}/g)].map((match) => match[1] ?? '');

const ALWAYS_KNOWN = ['days', 'tracker'];

function problems({ trackers, quips }: Config): string[] {
  const found: string[] = [];
  if (!quips.praise?.some((q) => !q.swears)) found.push('"praise" needs a clean line');
  const ids = trackers.map((t) => t.id);
  for (const id of new Set(ids.filter((id, i) => ids.indexOf(id) !== i))) {
    found.push(`tracker "${id}" is listed twice`);
  }
  for (const t of trackers) {
    const metricIds = t.metrics.map((m) => m.id);
    if (!(Number.isInteger(t.everyDays) && t.everyDays >= 1)) {
      found.push(`${t.id}: everyDays must be a whole number, 1 or more`);
    }
    if (metricIds.length === 0) found.push(`${t.id}: needs a metric`);
    if (new Set(metricIds).size !== metricIds.length) found.push(`${t.id}: repeats a metric`);
    if (t.metrics.some((m) => m.kind !== 'sum' && m.kind !== 'latest')) {
      found.push(`${t.id}: a metric's kind must be sum or latest`);
    }
    if (t.quips === undefined) continue;
    const set = quips[t.quips];
    if (!set) {
      found.push(`${t.id}: there are no quips called "${t.quips}"`);
      continue;
    }
    const known = [...ALWAYS_KNOWN, ...metricIds];
    for (const q of set) {
      for (const s of slots(q.text).filter((s) => !known.includes(s))) {
        found.push(`${t.id}: unknown slot {${s}} in "${q.text}"`);
      }
    }
    // Lines about a metric are skipped until it is logged, so one line must always work.
    if (!set.some((q) => !q.swears && slots(q.text).every((s) => ALWAYS_KNOWN.includes(s)))) {
      found.push(`"${t.quips}" needs a clean line that uses no metric`);
    }
  }
  return found;
}

/** Adding a tracker means editing JSON, so a mistake stops the hub with a clear message. */
export function checkConfig(config: Config): Config {
  const found = problems(config);
  if (found.length > 0) throw new Error(`Problems in hub/config:\n- ${found.join('\n- ')}`);
  return config;
}

export const loadConfig = (): Config =>
  checkConfig({ trackers: trackersJson as Tracker[], quips: quipsJson as Config['quips'] });
