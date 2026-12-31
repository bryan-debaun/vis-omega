// Makes hub/exercises/free-exercise-db.json and wger.json from their sources. The hub never fetches
// them itself. Run it to bring in corrections, then look at the diff:
//
//   node scripts/import-exercises.mjs
import { writeFile } from 'node:fs/promises';

const FREE = 'https://raw.githubusercontent.com/yuhonas/free-exercise-db/main/dist/exercises.json';
const WGER = 'https://wger.de/api/v2/exerciseinfo/?limit=2000&format=json';
const ENGLISH = 2;

// Bodyweight exercises that the first list lacks, and that are explained well. wger has many more,
// but anyone can add them, so they repeat each other and some have no text.
const PICKED = [
  297, 386, 718, 980, 983, 988, 991, 999, 1001, 1020, 1091, 1200, 1201, 1215, 1218, 1238, 1263, 1288, 1388,
  1435, 1572, 1605, 1607, 1704, 1741, 1743, 1823, 1846, 1847, 1852, 2530, 2531, 2532, 2675, 2681, 2689, 2690,
  2691, 2730, 2731, 2746, 2748, 2768, 2779,
];
const MUSCLES = {
  Abs: 'abdominals',
  'Obliquus externus abdominis': 'obliques',
  Lats: 'lats',
  Biceps: 'biceps',
  Brachialis: 'biceps',
  Triceps: 'triceps',
  Chest: 'chest',
  Shoulders: 'shoulders',
  'Serratus anterior': 'shoulders',
  Trapezius: 'traps',
  Quads: 'quadriceps',
  Hamstrings: 'hamstrings',
  Glutes: 'glutes',
  Calves: 'calves',
  Soleus: 'calves',
};

const get = async (url) => {
  const response = await fetch(url, { signal: AbortSignal.timeout(60_000) });
  if (!response.ok) throw new Error(`${url} said ${response.status}`);
  return response.json();
};

const clean = (text) => text.replace(/[\u200b\ufeff]/g, '').replace(/\s+/g, ' ').trim();
const unique = (list) => [...new Set(list)];

/** Markdown to plain steps, without bullets, bold, headings that say nothing, or links to videos. */
const steps = (text) =>
  text
    .split(/\n+/)
    .map((line) => clean(line.replace(/\*\*|__/g, '').replace(/^\s*([*-]|\d+\.)\s+/, '').replace(/^starting position:?\s*/i, '')))
    .filter((line) => line && !/https?:/.test(line) && !/^(starting position|steps|resources|movement|execution|position):?$/i.test(line));

const free = (await get(FREE)).map((e) => ({
  id: `free/${e.id}`,
  name: clean(e.name),
  main: unique(e.primaryMuscles),
  also: unique(e.secondaryMuscles.filter((m) => !e.primaryMuscles.includes(m))),
  equipment: e.equipment ?? 'other',
  category: e.category,
  level: e.level,
  still: e.force === 'static',
  steps: e.instructions.map(clean).filter(Boolean),
}));

const all = new Map((await get(WGER)).results.map((e) => [e.id, e]));
const wger = PICKED.map((id) => {
  const e = all.get(id);
  const text = e?.translations.find((t) => t.language === ENGLISH);
  if (!text) throw new Error(`wger has no English text for ${id} anymore`);
  const names = (list) => unique(list.map((m) => MUSCLES[m.name_en] ?? MUSCLES[m.name]).filter(Boolean));
  const main = names(e.muscles);
  return {
    id: `wger/${id}`,
    name: clean(text.name),
    main,
    also: names(e.muscles_secondary).filter((m) => !main.includes(m)),
    equipment: 'body only',
    category: 'strength',
    level: '',
    still: false,
    steps: steps(text.description_source),
    author: clean(text.license_author || e.license_author || '') || 'wger.de contributors',
    license: e.license.short_name,
    licenseUrl: e.license.url.replace(/^http:/, 'https:'),
  };
});

// One exercise to a line, so a diff shows which ones changed.
const save = (file, list) =>
  writeFile(new URL(`../hub/exercises/${file}`, import.meta.url), `[\n${list.map((e) => JSON.stringify(e)).join(',\n')}\n]\n`);
await save('free-exercise-db.json', free);
await save('wger.json', wger);
console.log(`${free.length} from free-exercise-db, ${wger.length} from wger`);
