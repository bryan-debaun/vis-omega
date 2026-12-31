import { readdir, readFile } from 'node:fs/promises';
import pg from 'pg';
import type { Metric, Tracker } from './config.ts';
import type { Daily } from './daily.ts';
import { judge, type Status } from './status.ts';
import { TrainingStore } from './training.ts';
import { Workouts } from './workouts.ts';

// Keep dates as YYYY-MM-DD. The driver would otherwise turn them into midnight somewhere.
pg.types.setTypeParser(pg.types.builtins.DATE, (text) => text);

export type Entry = {
  id: string;
  trackerId: string;
  metricId: string;
  value: number;
  occurredAt: Date;
  source: string;
  /** Empty when it was not given. */
  activity: string;
  /** Empty when it was only numbers. */
  foodId: string;
  servings: number;
  /** Breakfast, lunch, dinner or snack, when it was chosen. Empty otherwise. */
  meal: string;
  /** Empty when the set wasn't picked from the list of exercises. */
  exerciseId?: string;
};
/** An entry read back, with the names of its food and exercise as they are now. */
export type StoredEntry = Entry & { foodName: string; exerciseId: string; exerciseName: string };
/** An exercise as the reports name it. */
export type ListedExercise = {
  id: string;
  name: string;
  mainGroup: string;
  bodyArea: string;
  metricId: string;
};
/** The sets of the last day it was done, in order. */
export type LastSets = { id: string; date: string; amounts: number[] };
export type Food = { id: string; name: string; calories: number; proteinG: number };
export type HealthRecord = {
  id: string;
  source: string;
  startedAt: Date;
  endedAt: Date;
  modifiedAt: Date;
  /** JSON text. */
  data: string;
};
export type HistoryPoint = { date: string; value: number; source: string };
type MetricRow = { tracker_id: string; metric_id: string; value: number };

/** The entry to change is missing, or was already changed. */
export class ReplaceError extends Error {}

const ENTRY = `id, tracker_id as "trackerId", metric_id as "metricId", value,
  occurred_at as "occurredAt", source, coalesce(activity, '') as activity,
  coalesce(food_id::text, '') as "foodId", coalesce(servings, 0) as servings,
  coalesce(meal, '') as meal,
  coalesce((select name from foods where foods.id = food_id), '') as "foodName",
  coalesce(exercise_id, '') as "exerciseId",
  coalesce((select name from exercises where exercises.id = exercise_id), '') as "exerciseName"`;
const FOOD = 'id, name, calories, protein as "proteinG"';

export async function migrate(pool: pg.Pool): Promise<void> {
  const dir = new URL('../migrations/', import.meta.url);
  const files = (await readdir(dir)).filter((f) => f.endsWith('.sql')).sort();
  const client = await pool.connect();
  try {
    await client.query('begin');
    await client.query('select pg_advisory_xact_lock(7301)');
    await client.query('create table if not exists migrations (name text primary key)');
    const done = await client.query<{ name: string }>('select name from migrations');
    const applied = new Set(done.rows.map((r) => r.name));
    const waiting = files.filter((f) => !applied.has(f));
    // The reports are built on these tables and would be in the way. buildReports makes them again.
    if (waiting.length > 0) await client.query('drop schema if exists reports cascade');
    for (const file of waiting) {
      await client.query(await readFile(new URL(file, dir), 'utf8'));
      await client.query('insert into migrations values ($1)', [file]);
    }
    await client.query('commit');
  } catch (error) {
    await client.query('rollback');
    throw error;
  } finally {
    client.release();
  }
}

export class Store {
  readonly #pool: pg.Pool;
  readonly workouts: Workouts;
  readonly training: TrainingStore;

  constructor(pool: pg.Pool) {
    this.#pool = pool;
    this.workouts = new Workouts(pool);
    this.training = new TrainingStore(pool);
  }

  /** Keeps what is done every day without logging it, for the reports. Safe to repeat. */
  async saveDaily(daily: Daily, today: string): Promise<void> {
    await this.#pool.query(
      `insert into daily_amounts (since, amounts) select $1, $2::jsonb
       where $2::jsonb is distinct from coalesce(
         (select amounts from daily_amounts order by id desc limit 1), '{}')`,
      [today, JSON.stringify(Object.fromEntries(daily))],
    );
  }

  /** Records an entry once. Sending the same id again returns what was stored the first time. */
  async add(entry: Entry, date: string, replaces?: string): Promise<StoredEntry> {
    if (replaces !== undefined) {
      const old = await this.#pool.query(
        `select 1 from entries
         where id = $1 and tracker_id = $2 and metric_id = $3 and value is not null`,
        [replaces, entry.trackerId, entry.metricId],
      );
      if (old.rowCount === 0) throw new ReplaceError('there is no such entry for this metric');
    }
    await this.#insert(
      `insert into entries
         (id, tracker_id, metric_id, value, occurred_at, local_date, source, replaces, activity,
          food_id, servings, meal, exercise_id)
       values ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13) on conflict (id) do nothing`,
      [
        entry.id,
        entry.trackerId,
        entry.metricId,
        entry.value,
        entry.occurredAt,
        date,
        entry.source,
        replaces ?? null,
        entry.activity || null,
        entry.foodId || null,
        entry.foodId ? entry.servings : null,
        entry.meal || null,
        entry.exerciseId || null,
      ],
    );
    const stored = await this.#pool.query<StoredEntry>(
      `select ${ENTRY} from entries where id = $1 and value is not null`,
      [entry.id],
    );
    if (!stored.rows[0]) throw new ReplaceError('that id was already used for an undo');
    return stored.rows[0];
  }

  /** One source's entries that still count, oldest day first. */
  async entriesFrom(trackerId: string, source: string, from: string, to: string) {
    const result = await this.#pool.query<{
      id: string;
      metricId: string;
      date: string;
      value: number;
    }>(
      `select id, metric_id as "metricId", local_date as date, value from live_entries
       where tracker_id = $1 and source = $2 and local_date between $3 and $4
       order by local_date, occurred_at, recorded_at`,
      [trackerId, source, from, to],
    );
    return result.rows;
  }

  async undo(id: string, entryId: string): Promise<void> {
    const added = await this.#insert(
      `insert into entries
         (id, tracker_id, metric_id, value, occurred_at, local_date, source, replaces)
       select $1, tracker_id, metric_id, null, occurred_at, local_date, source, id
       from entries where id = $2 and value is not null
       on conflict (id) do nothing`,
      [id, entryId],
    );
    if (added.rowCount === 1) return;
    const retry = await this.#pool.query(
      'select 1 from entries where id = $1 and replaces = $2 and value is null',
      [id, entryId],
    );
    if (retry.rowCount === 0) throw new ReplaceError('there is no such entry');
  }

  async statuses(trackers: Tracker[], today: string): Promise<Status[]> {
    const [last, sums, latest] = await Promise.all([
      this.#pool.query<{ tracker_id: string; date: string }>(
        `select tracker_id, max(local_date) as date from live_entries
         where local_date <= $1 group by tracker_id`,
        [today],
      ),
      this.#pool.query<MetricRow>(
        `select tracker_id, metric_id, sum(value) as value from live_entries
         where local_date = $1 group by tracker_id, metric_id`,
        [today],
      ),
      this.#pool.query<MetricRow>(
        `select distinct on (tracker_id, metric_id) tracker_id, metric_id, value
         from live_entries where local_date <= $1
         order by tracker_id, metric_id, occurred_at desc, recorded_at desc`,
        [today],
      ),
    ]);
    const lastDates = new Map(last.rows.map((r) => [r.tracker_id, r.date]));
    return trackers.map((tracker) => {
      const values: Record<string, number> = {};
      for (const metric of tracker.metrics) {
        const row = (metric.kind === 'sum' ? sums : latest).rows.find(
          (r) => r.tracker_id === tracker.id && r.metric_id === metric.id,
        );
        if (row) values[metric.id] = row.value;
      }
      return { tracker, values, ...judge(tracker, today, lastDates.get(tracker.id)) };
    });
  }

  async entriesOn(date: string): Promise<StoredEntry[]> {
    const result = await this.#pool.query<StoredEntry>(
      `select ${ENTRY} from live_entries where local_date = $1
       order by occurred_at desc, recorded_at desc`,
      [date],
    );
    return result.rows;
  }

  async history(
    trackerId: string,
    metric: Metric,
    from: string,
    to: string,
  ): Promise<HistoryPoint[]> {
    const value =
      metric.kind === 'sum'
        ? 'sum(value)'
        : '(array_agg(value order by occurred_at desc, recorded_at desc))[1]';
    const result = await this.#pool.query<HistoryPoint>(
      `select local_date as date, source, ${value} as value from live_entries
       where tracker_id = $1 and metric_id = $2 and local_date between $3 and $4
       group by local_date, source order by local_date, source`,
      [trackerId, metric.id, from, to],
    );
    return result.rows;
  }

  /** How many different days each tracker has an entry on, both dates included. */
  async daysLogged(from: string, to: string): Promise<Map<string, number>> {
    const result = await this.#pool.query<{ tracker_id: string; days: number }>(
      `select tracker_id, count(distinct local_date)::int as days from live_entries
       where local_date between $1 and $2 group by tracker_id`,
      [from, to],
    );
    return new Map(result.rows.map((r) => [r.tracker_id, r.days]));
  }

  /**
   * One value per day with entries, oldest first. Where two sources report the same day, the
   * larger is kept: a watch and a phone both counting steps must not be added together.
   */
  async daily(
    trackerId: string,
    metric: Metric,
    from: string,
    to: string,
  ): Promise<{ date: string; value: number }[]> {
    const points = await this.history(trackerId, metric, from, to);
    const best = new Map<string, number>();
    for (const p of points) best.set(p.date, Math.max(best.get(p.date) ?? -Infinity, p.value));
    return [...best].map(([date, value]) => ({ date, value }));
  }

  /** Foods to log again, the most recently eaten first. */
  async foods(): Promise<Food[]> {
    const result = await this.#pool.query<Food>(
      `select ${FOOD} from foods where removed_at is null
       order by coalesce(
         (select max(occurred_at) from live_entries where food_id = foods.id), created_at) desc, id`,
    );
    return result.rows;
  }

  async hasFood(id: string): Promise<boolean> {
    return (await this.#pool.query('select 1 from foods where id = $1', [id])).rowCount === 1;
  }

  /**
   * Corrects the food with this id, or remembers a new one. A new one that matches a food on the
   * list returns that one instead, so eating the same thing twice doesn't list it twice.
   */
  async saveFood({ id, name, calories, proteinG }: Food): Promise<Food> {
    const values = [id, name, calories, proteinG];
    const corrected = await this.#pool.query<Food>(
      `update foods set name = $2, calories = $3, protein = $4 where id = $1 returning ${FOOD}`,
      values,
    );
    if (corrected.rows[0]) return corrected.rows[0];
    const same = await this.#pool.query<Food>(
      `select ${FOOD} from foods where removed_at is null
         and lower(name) = lower($1) and calories = $2 and protein = $3 limit 1`,
      [name, calories, proteinG],
    );
    if (same.rows[0]) return same.rows[0];
    await this.#pool.query(
      `insert into foods (id, name, calories, protein) values ($1, $2, $3, $4)
       on conflict (id) do nothing`,
      values,
    );
    return { id, name, calories, proteinG };
  }

  async removeFood(id: string): Promise<void> {
    await this.#pool.query(
      'update foods set removed_at = coalesce(removed_at, clock_timestamp()) where id = $1',
      [id],
    );
  }

  /** Copies the list of exercises into the database. Safe to repeat, and never removes one. */
  async saveExercises(list: ListedExercise[]): Promise<void> {
    await this.#pool.query(
      `insert into exercises (id, name, main_group, body_area, metric_id)
       select * from unnest($1::text[], $2::text[], $3::text[], $4::text[], $5::text[])
       on conflict (id) do update set name = excluded.name, main_group = excluded.main_group,
         body_area = excluded.body_area, metric_id = excluded.metric_id`,
      [
        list.map((e) => e.id),
        list.map((e) => e.name),
        list.map((e) => e.mainGroup || null),
        list.map((e) => e.bodyArea || null),
        list.map((e) => e.metricId),
      ],
    );
  }

  /** Every exercise done before, the latest first. */
  async lastSets(): Promise<LastSets[]> {
    const result = await this.#pool.query<LastSets>(
      `select exercise_id as id, local_date as date,
         array_agg(value order by occurred_at, recorded_at) as amounts
       from (select *, max(local_date) over (partition by exercise_id) as last from live_sets) s
       where local_date = last
       group by exercise_id, local_date order by max(occurred_at) desc`,
    );
    return result.rows;
  }

  /** Keeps what a photo cost to read, so the real price can be added up. */
  async addMealRead(u: { model: string; inputTokens: number; outputTokens: number }) {
    await this.#pool.query(
      'insert into meal_reads (model, input_tokens, output_tokens) values ($1, $2, $3)',
      [u.model, u.inputTokens, u.outputTokens],
    );
  }

  /**
   * Keeps raw health records, and notes which were deleted. Returns how many records were new.
   * Health Connect lists a record that was deleted and put back as both, so one that is here wins.
   */
  async archive(type: string, records: HealthRecord[], deletedIds: string[]): Promise<number> {
    const added = await this.#pool.query(
      `insert into health_records (type, id, source, started_at, ended_at, modified_at, data)
       select $1, * from unnest($2::text[], $3::text[], $4::timestamptz[], $5::timestamptz[],
         $6::timestamptz[], $7::jsonb[])
       on conflict do nothing`,
      [
        type,
        records.map((r) => r.id),
        records.map((r) => r.source),
        records.map((r) => r.startedAt),
        records.map((r) => r.endedAt),
        records.map((r) => r.modifiedAt),
        records.map((r) => r.data),
      ],
    );
    await this.#pool.query(
      `insert into health_deletions (type, id)
       select distinct $1, gone.id from unnest($2::text[]) as gone (id)
       where gone.id <> all ($3::text[]) and not exists (
         select 1 from health_deletions d
         where d.type = $1 and d.id = gone.id and not d.mistaken and not exists (
           select 1 from health_records r
           where r.type = d.type and r.id = d.id and r.received_at > d.received_at))`,
      [type, deletedIds, records.map((r) => r.id)],
    );
    return added.rowCount ?? 0;
  }

  async #insert(sql: string, values: unknown[]): Promise<pg.QueryResult> {
    try {
      return await this.#pool.query(sql, values);
    } catch (error) {
      if (error instanceof pg.DatabaseError && error.constraint === 'entries_replaces_key') {
        throw new ReplaceError('that entry was already changed');
      }
      throw error;
    }
  }
}
