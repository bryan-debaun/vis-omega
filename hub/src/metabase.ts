/**
 * Sets Metabase up: your sign-in, the read-only connection, and the dashboards in dashboards.ts.
 * Run it again after an update. It puts its own dashboards back as they are in the repo, and leaves
 * everything you made yourself alone.
 *
 *   docker compose exec hub node src/metabase.ts
 */
import { setTimeout as sleep } from 'node:timers/promises';
import { type Chart, DASHBOARDS, type Dashboard, QUESTIONS_SQL } from './dashboards.ts';
import { readLogins } from './reports.ts';

const URL_BASE = process.env.METABASE_URL || 'http://metabase:3000';
/** Only a name to sign in with. Nothing is ever sent to it. */
const EMAIL = 'me@vis-omega.local';
const COLLECTION = 'Vis Omega';

type Item = { id: number; name: string };
let session = '';

async function api<T>(method: string, path: string, body?: unknown): Promise<T> {
  const response = await fetch(`${URL_BASE}/api/${path}`, {
    method,
    headers: {
      'content-type': 'application/json',
      ...(session && { 'x-metabase-session': session }),
    },
    ...(body !== undefined && { body: JSON.stringify(body) }),
    signal: AbortSignal.timeout(60_000),
  });
  const text = await response.text();
  if (!response.ok) {
    throw new Error(`Metabase said ${response.status} to ${method} ${path}: ${text.slice(0, 300)}`);
  }
  return (text ? JSON.parse(text) : undefined) as T;
}

async function signIn(password: string): Promise<void> {
  const state = await api<{ 'has-user-setup': boolean; 'setup-token': string }>(
    'GET',
    'session/properties',
  );
  if (!state['has-user-setup']) {
    const prefs = { site_name: 'Vis Omega', site_locale: 'en', allow_tracking: false };
    const user = { email: EMAIL, first_name: 'Vis', last_name: 'Omega', password };
    await api('POST', 'setup', { token: state['setup-token'], user, prefs });
  }
  const { id } = await api<{ id: string }>('POST', 'session', { username: EMAIL, password });
  session = id;
}

async function connect(password: string): Promise<number> {
  const database = {
    name: COLLECTION,
    engine: 'postgres',
    details: {
      host: process.env.REPORTS_HOST || process.env.PGHOST,
      port: 5432,
      dbname: process.env.PGDATABASE,
      user: 'reports',
      password,
      ssl: false,
      'schema-filters-type': 'inclusion',
      'schema-filters-patterns': 'reports',
    },
  };
  const { data } = await api<{ data: Item[] }>('GET', 'database');
  const known = data.find((d) => d.name === database.name);
  if (known) {
    await api('PUT', `database/${known.id}`, database);
    return known.id;
  }
  return (await api<Item>('POST', 'database', database)).id;
}

async function collection(): Promise<number> {
  const all = await api<Item[]>('GET', 'collection');
  const known = all.find((c) => c.name === COLLECTION);
  return (known ?? (await api<Item>('POST', 'collection', { name: COLLECTION }))).id;
}

/** Finds what is in the collection by name, so running this twice changes it and adds no copies. */
async function save(kind: 'card' | 'dashboard', folder: number, item: { name: string }) {
  const { data } = await api<{ data: Item[] }>(
    'GET',
    `collection/${folder}/items?models=${kind}&limit=500`,
  );
  const known = data.find((i) => i.name === item.name);
  const body = { ...item, collection_id: folder };
  return known
    ? await api<Item>('PUT', `${kind}/${known.id}`, body)
    : await api<Item>('POST', kind, body);
}

const PICKED = 'question';

const card = (chart: Chart, database: number, question: string) => ({
  name: chart.name,
  description: chart.about,
  display: chart.display,
  dataset_query: {
    type: 'native',
    database,
    native: {
      query: chart.sql,
      'template-tags': chart.asksWhich
        ? {
            [PICKED]: {
              id: PICKED,
              name: PICKED,
              'display-name': 'Question',
              type: 'text',
              required: true,
              default: question,
            },
          }
        : {},
    },
  },
  visualization_settings: chart.settings ?? {},
});

async function build(board: Dashboard, database: number, folder: number, questions: string[]) {
  const [first = ''] = questions;
  const cards = [];
  for (const [index, part] of board.parts.entries()) {
    const [col, row, size_x, size_y] = part.at;
    // A negative id is a new one, so the dashboard ends up with exactly these.
    const place = { id: -1 - index, col, row, size_x, size_y, series: [] };
    if ('text' in part) {
      const virtual_card = { name: null, display: 'text', visualization_settings: {} };
      const visualization_settings = { virtual_card, text: part.text };
      cards.push({ ...place, card_id: null, visualization_settings, parameter_mappings: [] });
      continue;
    }
    const { id } = await save('card', folder, card(part, database, first));
    const target = ['variable', ['template-tag', PICKED]];
    const parameter_mappings = part.asksWhich
      ? [{ parameter_id: PICKED, card_id: id, target }]
      : [];
    cards.push({ ...place, card_id: id, visualization_settings: {}, parameter_mappings });
  }
  const asks = board.parts.some((part) => 'asksWhich' in part && part.asksWhich);
  const parameters = asks
    ? [
        {
          id: PICKED,
          slug: PICKED,
          name: 'Question',
          type: 'string/=',
          sectionId: 'string',
          default: [first],
          required: true,
          isMultiSelect: false,
          values_query_type: 'list',
          values_source_type: 'static-list',
          values_source_config: { values: questions },
        },
      ]
    : [];
  const { id } = await save('dashboard', folder, { name: board.name });
  const description = `${board.about} Made by vis-omega: save a copy before changing it.`;
  await api('PUT', `dashboard/${id}`, { description, parameters, dashcards: cards });
  console.log(`${board.name}: ${cards.length} parts`);
}

/**
 * The questions to pick from, asked the way a chart does, which also shows that the connection works.
 * After an update the reports are empty until the hub has filled them, so this waits for that.
 */
async function readQuestions(database: number): Promise<string[]> {
  const query = { database, type: 'native', native: { query: QUESTIONS_SQL } };
  const giveUp = Date.now() + 5 * 60_000;
  for (;;) {
    try {
      const { status, error, data } = await api<{
        status: string;
        error?: string;
        data: { rows: unknown[][] };
      }>('POST', 'dataset', query);
      if (status !== 'completed') throw new Error(error);
      return data.rows.map(([question]) => String(question));
    } catch (error) {
      const { message } = error as Error;
      if (!message.includes('has not been populated') || Date.now() > giveUp) throw error;
      console.log('waiting for the hub to fill the reports');
      await sleep(10_000);
    }
  }
}

const logins = readLogins(process.env);
if (!logins.reports || !logins.metabase) {
  throw new Error('set REPORTS_PASSWORD and METABASE_PASSWORD in .env first');
}
await signIn(logins.metabase);
const database = await connect(logins.reports);
const questions = await readQuestions(database);
const folder = await collection();
for (const board of DASHBOARDS) await build(board, database, folder, questions);
console.log(`done. Sign in as ${EMAIL} with METABASE_PASSWORD from .env`);
