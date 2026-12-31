import { readFileSync } from 'node:fs';
import { readFile } from 'node:fs/promises';

export type Metric = {
  id: string;
  unit: string;
  kind: 'sum' | 'latest';
  /** Logged as sets and reps, with one entry for each set. */
  sets?: boolean;
  /** Only for exercises picked from the list, because the number alone would say nothing. */
  byExercise?: boolean;
};
export type Tracker = {
  id: string;
  name: string;
  group: string;
  everyDays: number;
  /** Which set of lines to use when it is overdue. Without one, it is never mocked. */
  quips?: string;
  /** Never due or overdue, and left out of the ratings unless `rated`. */
  optional?: boolean;
  /** Counts toward the ratings even though it is optional, so it scores without nagging. */
  rated?: boolean;
  /** Left off the screens, but still counted, such as food that is the same every day. */
  hidden?: boolean;
  /** What to pick from when logging. Synced workouts may bring others. */
  activities?: string[];
  metrics: Metric[];
};
/** Lowercase, so a synced "running" and a logged one are the same. */
export const ACTIVITY = /^[a-z][a-z -]{0,39}$/;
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
    if (t.metrics.some((m) => m.sets !== undefined && typeof m.sets !== 'boolean')) {
      found.push(`${t.id}: a metric's sets must be true or false`);
    }
    if (t.metrics.some((m) => m.byExercise !== undefined && typeof m.byExercise !== 'boolean')) {
      found.push(`${t.id}: a metric's byExercise must be true or false`);
    }
    if (t.optional !== undefined && typeof t.optional !== 'boolean') {
      found.push(`${t.id}: optional must be true or false`);
    }
    if (t.rated !== undefined && typeof t.rated !== 'boolean') {
      found.push(`${t.id}: rated must be true or false`);
    }
    if (t.hidden !== undefined && typeof t.hidden !== 'boolean') {
      found.push(`${t.id}: hidden must be true or false`);
    }
    if (t.activities !== undefined) {
      const { activities } = t;
      if (!Array.isArray(activities) || !activities.every((a) => ACTIVITY.test(a))) {
        found.push(`${t.id}: activities must be a list of lowercase names`);
      } else if (new Set(activities).size !== activities.length) {
        found.push(`${t.id}: repeats an activity`);
      }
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

/** Adding a tracker means editing JSON, so a mistake comes with a clear message. */
export function checkConfig(config: Config): Config {
  const found = problems(config);
  if (found.length > 0) throw new Error(`Problems in hub/config:\n- ${found.join('\n- ')}`);
  return config;
}

/** Where trackers.json and quips.json live. Docker mounts the repo's copy here. */
export const CONFIG_DIR = new URL('../config/', import.meta.url);

const FILES = ['trackers.json', 'quips.json'] as const;
type Texts = readonly [string, string];

function parse([trackers, quips]: Texts): Config {
  const read = (text: string, file: string): unknown => {
    try {
      return JSON.parse(text);
    } catch (error) {
      throw new Error(
        `Problems in hub/config:\n- ${file} is not valid JSON: ${(error as Error).message}`,
      );
    }
  };
  return checkConfig({
    trackers: read(trackers, FILES[0]) as Tracker[],
    quips: read(quips, FILES[1]) as Config['quips'],
  });
}

const readTexts = (dir: URL): Texts => [
  readFileSync(new URL(FILES[0], dir), 'utf8'),
  readFileSync(new URL(FILES[1], dir), 'utf8'),
];

/** Reads the config once. A mistake throws, so the hub refuses to start. */
export const loadConfig = (dir: URL = CONFIG_DIR): Config => parse(readTexts(dir));

/** The settings in force right now, and a way to hear when they change. */
export type ConfigSource = {
  readonly current: Config;
  onChange(listener: () => void): void;
};

/** Settings that never change, for tests. */
export const fixedConfig = (config: Config): ConfigSource => ({
  current: config,
  onChange() {},
});

export type WatchOptions = {
  intervalMs?: number;
  log?: (message: string) => void;
};

/**
 * Loads the config, then checks the files every couple of seconds and swaps in a changed
 * version. Polling, not fs.watch: editors save by replacing the file, and file events do not
 * always cross a Docker bind mount. A mistake is logged and the last good settings stay.
 */
export function watchConfig(dir: URL = CONFIG_DIR, options: WatchOptions = {}) {
  const { intervalMs = 2_000, log = console.log } = options;
  let texts = readTexts(dir);
  let current = parse(texts);
  let reported = '';
  const listeners = new Set<() => void>();

  const check = async () => {
    let next: Texts;
    try {
      next = [
        await readFile(new URL(FILES[0], dir), 'utf8'),
        await readFile(new URL(FILES[1], dir), 'utf8'),
      ];
    } catch (error) {
      // Mid-save, a file can be missing for a moment. Try again next time.
      return report(`config not reloaded: ${(error as Error).message}`);
    }
    if (next[0] === texts[0] && next[1] === texts[1]) return;
    try {
      const config = parse(next);
      texts = next;
      current = config;
      reported = '';
      log(`config reloaded: ${describe(config)}`);
      for (const listener of listeners) listener();
    } catch (error) {
      report(`config not reloaded, keeping the last good one. ${(error as Error).message}`);
    }
  };
  // Say each problem once, not every couple of seconds until it is fixed.
  const report = (message: string) => {
    if (message !== reported) log(message);
    reported = message;
  };

  let running = Promise.resolve();
  const timer = setInterval(() => {
    running = running.then(check);
  }, intervalMs);
  timer.unref();

  return {
    get current() {
      return current;
    },
    onChange(listener: () => void) {
      listeners.add(listener);
    },
    /** Checks right away, for tests. */
    check: () => (running = running.then(check)),
    close: () => clearInterval(timer),
  } satisfies ConfigSource & Record<string, unknown>;
}

const describe = ({ trackers }: Config): string =>
  trackers
    .map((t) => `${t.id} every ${t.everyDays === 1 ? 'day' : `${t.everyDays} days`}`)
    .join(', ');
