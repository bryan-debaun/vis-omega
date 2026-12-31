import type { Exercise, Words } from './exercises.ts';

/**
 * Finds exercises by name or description, here on the hub, without sending anything anywhere. It is
 * BM25, the usual way to rank by words: a rare word such as "towel" counts for more than "body",
 * and a word in the name for more than one in the steps.
 */

const COMPOUNDS =
  /\b(push|pull|chin|sit|step|muscle|press|body|butt|v|foot|hand|roll|clam)[ -](ups?|stands?|outs?|downs?|shells?)\b/g;
/** Words that say nothing about the exercise. */
const EMPTY = new Set(
  `a an and are as at be by can do does doing exercise exercises for from get go going have i if in into is it
   its kind like make me move my of on or some something that the them then thing this to try up use using
   want what when where which while whose with workout you your youre`.split(/\s+/),
);
const WEIGHTS = { name: 5, alias: 4, hint: 2.5, group: 2, equipment: 1.5, steps: 1 } as const;
type Field = keyof typeof WEIGHTS;
const FIELDS = Object.keys(WEIGHTS) as Field[];
const K = 1.4;
const B = 0.6;

function stem(word: string): string {
  if (word.length > 5 && word.endsWith('ing')) {
    const base = word.slice(0, -3);
    return /([bdgmnprt])\1$/.test(base) ? base.slice(0, -1) : base;
  }
  if (/(ch|sh|x|ss)es$/.test(word)) return word.slice(0, -2);
  if (word.length > 3 && /[^s]s$/.test(word)) return word.slice(0, -1);
  return word;
}

function tokens(text: string, same: Words): string[] {
  const plain = text
    .toLowerCase()
    .replace(/[’']/g, '')
    .replace(/\b(the )?one (where|that|when|with|you)\b/g, ' $2 ')
    .replace(COMPOUNDS, '$1$2');
  return (plain.match(/[a-z0-9]+/g) ?? [])
    .filter((w) => !EMPTY.has(w))
    .map((w) => stem(same[w] ?? same[stem(w)] ?? w));
}

/** Whether one letter was added, dropped, changed or swapped with the next. */
function nearly(a: string, b: string): boolean {
  if (Math.abs(a.length - b.length) > 1) return false;
  let i = 0;
  while (i < a.length && a[i] === b[i]) i++;
  const [x, y] = [a.slice(i), b.slice(i)];
  return (
    x.slice(1) === y.slice(1) ||
    x.slice(1) === y ||
    x === y.slice(1) ||
    (x[0] === y[1] && x[1] === y[0] && x.slice(2) === y.slice(2))
  );
}

export function search(
  all: readonly Exercise[],
  groupNames: (id: string) => string[],
  { same, means }: { same: Words; means: Words },
) {
  const meaning = new Map(Object.entries(means).map(([w, m]) => [stem(w), stem(m)]));
  const docs = all.map((exercise) => {
    const texts: Record<Field, string> = {
      name: exercise.name,
      alias: exercise.aliases.join(' . '),
      hint: exercise.hint,
      group: [...new Set(exercise.main.flatMap(groupNames))].join(' '),
      equipment: exercise.equipment === 'body only' ? 'bodyweight' : exercise.equipment,
      steps: exercise.steps.join(' '),
    };
    const counts = new Map<string, Partial<Record<Field, number>>>();
    const lengths = {} as Record<Field, number>;
    for (const field of FIELDS) {
      const words = tokens(texts[field], same);
      lengths[field] = words.length;
      // "deadbug" finds "Dead Bug", too.
      const joined = field === 'name' && words.length === 2 ? [words.join('')] : [];
      for (const w of [...words, ...joined]) {
        const count = counts.get(w) ?? {};
        count[field] = (count[field] ?? 0) + 1;
        counts.set(w, count);
      }
    }
    const names = [exercise.name, ...exercise.aliases].map((n) => new Set(tokens(n, same)));
    return { exercise, counts, lengths, names };
  });
  // Among the ones that have it, because most have no aliases.
  const average = Object.fromEntries(
    FIELDS.map((f) => {
      const having = docs.map((d) => d.lengths[f]).filter((n) => n > 0);
      return [f, having.reduce((sum, n) => sum + n, 0) / having.length || 1];
    }),
  ) as Record<Field, number>;
  const seen = new Map<string, number>();
  for (const d of docs) for (const w of d.counts.keys()) seen.set(w, (seen.get(w) ?? 0) + 1);
  const vocabulary = [...seen.keys()];
  const rarity = (w: string) => {
    const n = seen.get(w) ?? 0;
    return Math.log(1 + (docs.length - n + 0.5) / (n + 0.5));
  };

  /** The words a typed one can stand for, and how sure that is. */
  const readings = (typed: string, last: boolean): [string, number][] => {
    const found = new Map<string, number>();
    if (seen.has(typed)) found.set(typed, 1);
    const meant = meaning.get(typed);
    if (meant !== undefined) found.set(meant, 0.6);
    // The last word may be half typed.
    if (last && typed.length >= 2) {
      for (const w of vocabulary) if (w.startsWith(typed) && w !== typed) found.set(w, 0.5);
    }
    if (found.size === 0 && typed.length >= 4) {
      for (const w of vocabulary) if (nearly(typed, w)) found.set(w, 0.6);
    }
    return [...found];
  };

  return (
    query: string,
    fits: (e: Exercise) => boolean,
    recent: ReadonlyMap<string, number>,
  ): Exercise[] => {
    const asked = new Set(tokens(query, same));
    const words = [...asked];
    const terms = words.map((w, i) => {
      const found = readings(w, i === words.length - 1);
      return { found, worth: Math.max(rarity(w), 1) };
    });
    const worth = terms.reduce((sum, t) => sum + t.worth, 0);
    // A few words are probably a name, and many a description.
    const nameCounts = 0.8 * Math.min(1, 2 / words.length);
    const scored = docs.flatMap((d) => {
      if (!fits(d.exercise)) return [];
      let score = 0;
      let covered = 0;
      const matched = new Set<string>();
      for (const { found, worth } of terms) {
        let best = 0;
        let word = '';
        for (const [w, sure] of found) {
          const count = d.counts.get(w);
          if (!count) continue;
          let weight = 0;
          for (const f of FIELDS) {
            const length = 1 - B + (B * d.lengths[f]) / average[f];
            weight += (WEIGHTS[f] * (count[f] ?? 0)) / length;
          }
          const value = (sure * rarity(w) * weight) / (K + weight);
          if (value > best) [best, word] = [value, w];
        }
        score += best;
        if (word) {
          matched.add(word);
          covered += worth;
        }
      }
      if (score === 0) return [];
      // How much of the query it covers, and how much of its name the query covers. The second one
      // puts "Push-Up" above "Incline Push-Up" for "push up".
      const named = Math.max(
        ...d.names.map((n) => [...n].filter((w) => matched.has(w)).length / (n.size || 1)),
      );
      const exact = d.names.some((n) => n.size === asked.size && [...n].every((w) => asked.has(w)));
      const known = (d.exercise.picked ? 0.1 : 0) + (recent.has(d.exercise.id) ? 0.1 : 0);
      return [
        {
          exercise: d.exercise,
          score:
            score *
            (0.3 + (0.7 * covered) / worth) *
            (1 + nameCounts * named + known + (exact ? 1 : 0)),
        },
      ];
    });
    const best = Math.max(0, ...scored.map((s) => s.score));
    return scored
      .filter((s) => s.score > best * 0.25)
      .sort((a, b) => b.score - a.score || a.exercise.name.localeCompare(b.exercise.name))
      .map((s) => s.exercise);
  };
}
