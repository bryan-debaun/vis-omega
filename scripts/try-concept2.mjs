// Shows what the Concept2 Logbook has for your newest row, and saves it in data/.
// Run from the repo: node --env-file=.env scripts/try-concept2.mjs
import { writeFile } from 'node:fs/promises';

const token = process.env.CONCEPT2_TOKEN;
if (!token) throw new Error('Set CONCEPT2_TOKEN in .env first.');

async function get(path) {
  const response = await fetch(`https://log.concept2.com/api/users/me/${path}`, {
    headers: { authorization: `Bearer ${token}`, accept: 'application/vnd.c2logbook.v1+json' },
  });
  if (response.status === 404) return null;
  if (!response.ok) throw new Error(`Concept2 said ${response.status}: ${await response.text()}`);
  return (await response.json()).data;
}

const results = (await get('results?type=rower')) ?? [];
const newest = results.toSorted((a, b) => b.date.localeCompare(a.date))[0];
if (!newest) {
  console.log('The Logbook works, but has no rows in it yet.');
} else {
  const strokes = (await get(`results/${newest.id}/strokes`)) ?? [];
  const pieces = newest.workout?.splits ?? newest.workout?.intervals ?? [];
  const beats = strokes.filter((s) => s.hr > 0).length;
  console.log(`${newest.date}: ${newest.distance} m in ${(newest.time / 600).toFixed(1)} min`);
  console.log(`Splits or intervals: ${pieces.length}`);
  console.log(`Strokes: ${strokes.length}, with heart rate: ${beats}`);
  if (strokes.length) console.log('A stroke from the middle:', strokes[strokes.length >> 1]);
  await writeFile('data/concept2-newest.json', JSON.stringify({ newest, strokes }, null, 2));
  console.log('Saved to data/concept2-newest.json');
}
