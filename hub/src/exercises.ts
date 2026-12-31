import { readFileSync } from 'node:fs';
import { search } from './exercise-search.ts';

/** As scripts/import-exercises.mjs writes them. Most of it is left out of the ones in own.json. */
type Raw = {
  id: string;
  name: string;
  /** What it trains most, and what it trains too. */
  main?: string[];
  also?: string[];
  equipment?: string;
  category?: string;
  level?: string;
  /** Held instead of repeated. */
  still?: boolean;
  steps: string[];
  author?: string;
  license?: string;
  licenseUrl?: string;
};
type Edit = {
  name?: string;
  aliases?: string[];
  /** How someone who doesn't know the name might describe it. */
  hint?: string;
  groups?: string[];
  steps?: string[];
  hold?: boolean;
  bodyweight?: boolean;
  metric?: string;
};
export type Group = { id: string; name: string; in?: string };
export type Words = Record<string, string>;
export type Own = {
  groups: Group[];
  /** Words that mean the same everywhere, such as "feet" and "foot". */
  same: Words;
  /** Words for a muscle group that can mean something else too, such as "side". */
  means: Words;
  edits: Record<string, Edit>;
  exercises: (Raw & Edit)[];
};
export type Source = {
  name: string;
  url: string;
  author: string;
  license: string;
  licenseUrl: string;
  /** What it is called there, when that isn't its name here. */
  originalName: string;
};
export type Exercise = {
  id: string;
  name: string;
  aliases: string[];
  hint: string;
  /** Group ids. */
  main: string[];
  also: string[];
  equipment: string;
  level: string;
  /** Without weights or machines. A bar, a bench or a wall is fine. */
  bodyweight: boolean;
  /** Where its sets are counted: reps, seconds held, or a metric of its own. */
  metricId: string;
  steps: string[];
  source: Source;
  /** Named or grouped by hand, so probably one that is worth finding first. */
  picked: boolean;
};

export const REPS = 'reps';
export const HOLD = 'hold';

const FREE = {
  name: 'free-exercise-db',
  url: 'https://github.com/yuhonas/free-exercise-db',
  author: '',
  license: 'Public domain (Unlicense)',
  licenseUrl: 'https://unlicense.org/',
};
const OWN = {
  name: 'Vis Omega',
  url: '',
  author: '',
  license: 'Public domain (CC0)',
  licenseUrl: 'https://creativecommons.org/publicdomain/zero/1.0/',
};

function sourceOf(raw: Raw, name: string): Source {
  const originalName = raw.name === name ? '' : raw.name;
  if (raw.id.startsWith('free/')) return { ...FREE, originalName };
  if (raw.id.startsWith('own/')) return { ...OWN, originalName };
  return {
    name: 'wger',
    url: `https://wger.de/en/exercise/${raw.id.slice('wger/'.length)}/view/`,
    author: raw.author ?? '',
    license: raw.license ?? '',
    licenseUrl: raw.licenseUrl ?? '',
    originalName,
  };
}

function build(raw: Raw, edit: Edit | undefined): Exercise {
  const name = edit?.name ?? raw.name;
  const main = edit?.groups ?? raw.main ?? [];
  const stretch = raw.category === 'stretching';
  const equipment = raw.equipment ?? 'body only';
  const held = edit?.hold ?? (raw.still === true || stretch || raw.category === 'cardio');
  return {
    id: raw.id,
    name,
    aliases: edit?.aliases ?? [],
    hint: edit?.hint ?? '',
    main,
    also: (raw.also ?? []).filter((g) => !main.includes(g)),
    equipment,
    level: raw.level ?? '',
    bodyweight:
      edit?.bodyweight ?? (equipment === 'body only' || (stretch && equipment === 'other')),
    metricId: edit?.metric ?? (held ? HOLD : REPS),
    steps: edit?.steps ?? raw.steps,
    source: sourceOf(raw, name),
    picked: edit !== undefined,
  };
}

export class Exercises {
  readonly all: readonly Exercise[];
  readonly groups: readonly Group[];
  readonly #byId: ReadonlyMap<string, Exercise>;
  readonly #groups: ReadonlyMap<string, Group>;
  readonly #find: ReturnType<typeof search>;

  constructor(imported: Raw[], own: Own) {
    const ids = new Set(imported.map((e) => e.id));
    for (const id of Object.keys(own.edits)) {
      if (!ids.has(id)) throw new Error(`own.json changes "${id}", which isn't in the lists`);
    }
    this.groups = own.groups;
    this.#groups = new Map(own.groups.map((g) => [g.id, g]));
    this.all = [
      ...imported.map((e) => build(e, own.edits[e.id])),
      ...own.exercises.map((e) => build(e, e)),
    ];
    this.#byId = new Map(this.all.map((e) => [e.id, e]));
    if (this.#byId.size !== this.all.length) throw new Error('an exercise is listed twice');
    for (const e of this.all) {
      for (const g of [...e.main, ...e.also]) {
        if (!this.#groups.has(g)) throw new Error(`${e.id}: there is no group "${g}"`);
      }
    }
    this.#find = search(this.all, (id) => this.path(id).map((g) => g.name), own);
  }

  get(id: string): Exercise | undefined {
    return this.#byId.get(id);
  }

  /** From the widest group down, such as Core, Abdominals, Obliques. */
  path(id: string): Group[] {
    const group = this.#groups.get(id);
    if (!group) return [];
    return group.in === undefined ? [group] : [...this.path(group.in), group];
  }

  /**
   * The best matches for a name, or for a description in your own words. Without one, whatever is
   * in the group, starting with the ones done before.
   */
  find(
    query: string,
    { group = '', bodyweight = false, limit = 30, done = [] as readonly string[] } = {},
  ): Exercise[] {
    const fits = (e: Exercise) =>
      (!bodyweight || e.bodyweight) &&
      (group === '' || e.main.some((id) => this.path(id).some((g) => g.id === group)));
    const recent = new Map(done.map((id, i) => [id, i]));
    if (query.trim() !== '') return this.#find(query, fits, recent).slice(0, limit);
    const place = (e: Exercise) => recent.get(e.id) ?? (e.picked ? 1e6 : 2e6);
    return this.all
      .filter(fits)
      .sort((a, b) => place(a) - place(b) || a.name.localeCompare(b.name))
      .slice(0, limit);
  }
}

export function loadExercises(): Exercises {
  const read = (file: string) =>
    JSON.parse(readFileSync(new URL(`../exercises/${file}`, import.meta.url), 'utf8'));
  return new Exercises([...read('free-exercise-db.json'), ...read('wger.json')], read('own.json'));
}
