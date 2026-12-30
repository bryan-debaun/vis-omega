// Shows what the Google Health API has for one workout, and saves it in data/.
// Times are your local time. Run from the repo:
//   node --env-file=.env scripts/try-google-health.mjs 2026-01-31T17:00 2026-01-31T18:00
import { writeFile } from 'node:fs/promises';

const token = process.env.GOOGLE_HEALTH_TOKEN;
if (!token) throw new Error('Set GOOGLE_HEALTH_TOKEN in .env first.');
const [from, to] = process.argv.slice(2);
if (Number.isNaN(Date.parse(from)) || Number.isNaN(Date.parse(to))) {
  throw new Error('Give a start and an end, such as 2026-01-31T17:00 2026-01-31T18:00');
}

async function points(version, type, filter) {
  const all = [];
  let pageToken = '';
  do {
    const query = new URLSearchParams({ filter, ...(pageToken && { pageToken }) });
    const response = await fetch(
      `https://health.googleapis.com/${version}/users/me/dataTypes/${type}/dataPoints:reconcile?${query}`,
      { headers: { authorization: `Bearer ${token}`, accept: 'application/json' } },
    );
    if (!response.ok) throw new Error(`${response.status}: ${await response.text()}`);
    const page = await response.json();
    all.push(...(page.dataPoints ?? []));
    pageToken = page.nextPageToken;
  } while (pageToken);
  return all;
}

const saved = {};
async function show(version, type, filter, describe) {
  try {
    saved[type] = await points(version, type, filter);
    console.log(`${type}: ${saved[type].length}`, describe(saved[type]));
  } catch (error) {
    // One type that isn't allowed shouldn't hide the others.
    console.log(`${type}: failed, ${error.message}`);
  }
}

const between = (field, a, b) => `${field} >= "${a}" AND ${field} < "${b}"`;
const seconds = (time) => (time.length === 16 ? `${time}:00` : time);

await show(
  'v4',
  'exercise',
  between('exercise.interval.civil_start_time', seconds(from), seconds(to)),
  (found) =>
    found.map(({ exercise: e }) => ({
      name: e.displayName ?? e.exerciseType,
      splits: e.splitSummaries?.length ?? 0,
      events: e.exerciseEvents?.map((x) => x.exerciseEventType ?? x.type) ?? [],
      form: e.metricsSummary?.mobilityMetrics,
    })),
);

const utc = (time) => new Date(time).toISOString();
for (const [version, type, value] of [
  ['v4', 'heart-rate', 'beatsPerMinute'],
  ['v4beta', 'speed', 'millimetersPerSecond'],
  ['v4beta', 'step-cadence', 'stepsPerMinute'],
  ['v4beta', 'stride-length', 'millimeters'],
  ['v4beta', 'running-vertical-oscillation', 'millimeters'],
]) {
  const name = type.replaceAll('-', '_');
  const key = type.replace(/-(.)/g, (_, c) => c.toUpperCase());
  await show(version, type, between(`${name}.sample_time.physical_time`, utc(from), utc(to)), (found) => {
    const numbers = found.map((p) => Number(p[key]?.[value])).filter(Number.isFinite);
    const mean = numbers.reduce((a, b) => a + b, 0) / numbers.length;
    return numbers.length ? `average ${mean.toFixed(1)} ${value}` : '';
  });
}
await writeFile('data/google-health-workout.json', JSON.stringify(saved, null, 2));
console.log('Saved to data/google-health-workout.json');
