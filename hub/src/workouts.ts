import { createHash, randomUUID } from 'node:crypto';
import type pg from 'pg';
import { localDate } from './status.ts';

/** A workout that looks left running, and when it probably ended. */
export type WorkoutCheck = {
  id: string;
  title: string;
  startedAt: Date;
  recordedEnd: Date;
  suggestedEnd: Date;
  /** True if the suggestion is where the steps stopped, false if it's where the heart rate did. */
  fromSteps: boolean;
};

const DAY_MS = 86_400_000;
const MINUTE_MS = 60_000;
/** How far back to ask about. */
const LOOK_BACK_MS = 14 * DAY_MS;
/** The watch may still be sending the end of a workout before this. */
const SETTLE_MS = 15 * MINUTE_MS;
/** A worn watch reads the heart every few seconds, so a gap this long means it was taken off. */
const SILENT_MS = 5 * MINUTE_MS;
/** Steps in a minute that count as moving. A slow walk is about 90. */
const MOVING = 60;

const minutes = (from: Date, to: Date) => (to.getTime() - from.getTime()) / MINUTE_MS;

/**
 * The id the phone gives a workout's entry: Java's UUID.nameUUIDFromBytes, as in Entries.kt.
 * It's how the hub finds the entry to correct.
 */
export function entryId(workoutId: string, metricId: string): string {
  const bytes = createHash('md5').update(`vis-omega:workout:${workoutId}:${metricId}`).digest();
  bytes.writeUInt8((bytes.readUInt8(6) & 0x0f) | 0x30, 6);
  bytes.writeUInt8((bytes.readUInt8(8) & 0x3f) | 0x80, 8);
  return bytes.toString('hex').replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, '$1-$2-$3-$4-$5');
}

type Workout = { source: string; startedAt: Date; endedAt: Date };
type Row = { id: string; value: number | null; occurredAt: Date };

export class Workouts {
  readonly #pool: pg.Pool;

  constructor(pool: pg.Pool) {
    this.#pool = pool;
  }

  /** Recent workouts whose heart rate stopped well before they did, newest first. */
  async leftRunning(now: Date): Promise<WorkoutCheck[]> {
    const { rows } = await this.#pool.query<{
      id: string;
      title: string | null;
      startedAt: Date;
      recordedEnd: Date;
      lastBeat: Date | null;
      lastSteps: Date | null;
      moving: number;
    }>(
      `select w.id, w.title, w.started_at as "startedAt", w.recorded_end as "recordedEnd",
         beats.last as "lastBeat", steps.last as "lastSteps", steps.moving
       from live_workouts w
       cross join lateral (
         select max(least(r.ended_at, w.recorded_end)) as last from health_records r
         where r.type = 'HeartRate' and r.source = w.source
           and r.started_at between w.started_at - interval '1 hour' and w.recorded_end
           and r.ended_at >= w.started_at
       ) beats
       cross join lateral (
         select max(r.ended_at) as last, count(distinct r.started_at)::int as moving
         from health_records r
         where r.type = 'Steps' and r.source = w.source and (r.data->>'count')::int >= $3
           and r.started_at >= w.started_at and r.ended_at <= beats.last
       ) steps
       where not w.checked and w.recorded_end between $1 and $2
       order by w.started_at desc`,
      [new Date(now.getTime() - LOOK_BACK_MS), new Date(now.getTime() - SETTLE_MS), MOVING],
    );
    return rows.flatMap((w) => {
      // Without any heart rate there is nothing to go by: it was off, or hasn't arrived.
      if (!w.lastBeat || w.recordedEnd.getTime() - w.lastBeat.getTime() < SILENT_MS) return [];
      // Rowing and cycling have few steps, so there the heart rate is the better guide.
      const onFoot = w.moving >= minutes(w.startedAt, w.lastBeat) / 2;
      const fromSteps = onFoot && w.lastSteps !== null;
      return {
        id: w.id,
        title: w.title ?? '',
        startedAt: w.startedAt,
        recordedEnd: w.recordedEnd,
        suggestedEnd: (fromSteps && w.lastSteps) || w.lastBeat,
        fromSteps,
      };
    });
  }

  /**
   * Notes when a workout really ended, and corrects its entries. False if there is no such workout
   * with that recorded end, such as when it was changed on the phone in the meantime.
   */
  async setEnd(id: string, recordedEnd: Date, endedAt: Date, timeZone: string): Promise<boolean> {
    const added = await this.#pool.query(
      `insert into workout_ends (workout_id, recorded_end, ended_at)
       select id, recorded_end, $3 from live_workouts
       where id = $1 and recorded_end = $2 and started_at < $3`,
      [id, recordedEnd, endedAt],
    );
    if (added.rowCount === 0) return false;
    await this.correct([id], timeZone);
    return true;
  }

  /**
   * Makes the entries of these workouts match them, after one was changed, deleted or trimmed. The
   * phone gives an entry the same id each time, so the hub alone would keep the first numbers.
   * Returns whether anything changed. Safe to repeat.
   */
  async correct(ids: string[], timeZone: string): Promise<boolean> {
    let changed = false;
    const client = await this.#pool.connect();
    try {
      await client.query('begin');
      await client.query('select pg_advisory_xact_lock(7302)');
      for (const id of new Set(ids)) {
        if (await this.#correctOne(client, id, timeZone)) changed = true;
      }
      await client.query('commit');
    } catch (error) {
      await client.query('rollback');
      throw error;
    } finally {
      client.release();
    }
    return changed;
  }

  async #correctOne(client: pg.PoolClient, id: string, timeZone: string): Promise<boolean> {
    const logged = await this.#newest(client, entryId(id, 'minutes'));
    // The phone logs it after this, with the right numbers.
    if (!logged) return false;
    const found = await client.query<Workout>(
      `select source, started_at as "startedAt", ended_at as "endedAt" from live_workouts where id = $1`,
      [id],
    );
    const workout = found.rows[0];
    const length = workout ? Math.floor(minutes(workout.startedAt, workout.endedAt)) || null : null;
    const moved = workout && workout.startedAt.getTime() !== logged.occurredAt.getTime();
    if (length === logged.value && !moved) return false;
    const at = workout?.startedAt ?? logged.occurredAt;
    await this.#replace(client, logged, length, at, timeZone);

    const distance = await this.#newest(client, entryId(id, 'distance'));
    if (distance) {
      const km = workout && length !== null ? await this.#distance(client, workout) : null;
      await this.#replace(client, distance, km, at, timeZone);
    }
    return true;
  }

  /** The entry with this id, or whatever replaced it last. */
  async #newest(client: pg.PoolClient, id: string): Promise<Row | undefined> {
    const { rows } = await client.query<Row>(
      `with recursive line as (
         select id, value, occurred_at from entries where id = $1
         union all
         select e.id, e.value, e.occurred_at from entries e join line on e.replaces = line.id
       )
       select id, value, occurred_at as "occurredAt" from line l
       where not exists (select 1 from entries e where e.replaces = l.id)`,
      [id],
    );
    return rows[0];
  }

  async #replace(
    client: pg.PoolClient,
    old: Row,
    value: number | null,
    at: Date,
    timeZone: string,
  ): Promise<void> {
    if (old.value === value && old.occurredAt.getTime() === at.getTime()) return;
    await client.query(
      `insert into entries
         (id, tracker_id, metric_id, value, occurred_at, local_date, source, replaces, activity)
       select $1, tracker_id, metric_id, $3, $4, $5, source, id, activity from entries where id = $2`,
      [randomUUID(), old.id, value, at, localDate(at, timeZone)],
    );
  }

  /** Kilometers the same app recorded during the workout. A record cut by the end counts in part. */
  async #distance(client: pg.PoolClient, { source, startedAt, endedAt }: Workout) {
    const { rows } = await client.query<{ km: number | null }>(
      `with live as (
         select distinct on (r.id) r.* from health_records r
         where r.type = 'Distance' and r.source = $1
           and r.started_at > $2::timestamptz - interval '1 day' and r.started_at < $3
           and r.ended_at > $2 and r.ended_at > r.started_at
           and not exists (
             select 1 from health_deletions d where d.type = r.type and d.id = r.id
               and not d.mistaken and d.received_at >= r.received_at)
         order by r.id, r.modified_at desc, r.received_at desc
       )
       select round((sum((data->'distance'->>'meters')::float8
         * extract(epoch from least(ended_at, $3) - greatest(started_at, $2))::float8
         / extract(epoch from ended_at - started_at)::float8) / 1000)::numeric, 2)::float8 as km
       from live`,
      [source, startedAt, endedAt],
    );
    return rows[0]?.km || null;
  }
}
