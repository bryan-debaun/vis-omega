import { PostgreSqlContainer, type StartedPostgreSqlContainer } from '@testcontainers/postgresql';
import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { applyFeed, type Feed } from '../src/feed.ts';
import { migrate, Store } from '../src/store.ts';

let container: StartedPostgreSqlContainer;
let pool: pg.Pool;
let store: Store;

beforeAll(async () => {
  container = await new PostgreSqlContainer('postgres:17-alpine').start();
  pool = new pg.Pool({ connectionString: container.getConnectionUri() });
  await migrate(pool);
  store = new Store(pool);
});
afterAll(async () => {
  await pool?.end();
  await container?.stop();
});

const apply = (feed: Feed, today = '2026-12-22') =>
  applyFeed(feed, {
    store,
    trackerId: 'italian',
    today,
    now: new Date(`${today}T20:00:00Z`),
  });
const entries = async () =>
  (await store.entriesFrom('italian', 'study-feed', '2026-12-01', '2026-12-31')).map(
    (e) => `${e.date} ${e.metricId} ${e.value}`,
  );

describe('the study feed', () => {
  it('keeps the tracker matching the feed, changing only what differs', async () => {
    const feed: Feed = {
      days: [
        { date: '2026-12-21', minutes: 12.4 },
        { date: '2026-12-22', minutes: 0 },
        { date: '2026-12-23', minutes: 5 },
      ],
      words: 40,
    };
    expect(await apply(feed)).toBe(2);
    expect(await apply(feed)).toBe(0);
    expect(await entries()).toEqual(['2026-12-21 minutes 12', '2026-12-22 words 40']);

    expect(await apply({ days: [{ date: '2026-12-22', minutes: 7 }], words: 45 })).toBe(2);
    expect((await entries()).sort()).toEqual([
      '2026-12-21 minutes 12',
      '2026-12-22 minutes 7',
      '2026-12-22 words 45',
    ]);
  });

  it('writes no new word count on a day when it has not moved', async () => {
    expect(await apply({ days: [], words: 45 }, '2026-12-23')).toBe(0);
  });

  it('takes back a day the study app no longer has', async () => {
    expect(await apply({ days: [{ date: '2026-12-21', minutes: 0 }] })).toBe(1);
    expect(await entries()).not.toContain('2026-12-21 minutes 12');
  });

  it('shows no words once the study app has none', async () => {
    expect(await apply({ days: [], words: 0 }, '2026-12-24')).toBe(1);
    expect(await entries()).toContain('2026-12-24 words 0');
    expect(await apply({ days: [], words: 0 }, '2026-12-25')).toBe(0);
  });
});
