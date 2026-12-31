import { createHash, randomUUID } from 'node:crypto';
import type pg from 'pg';
import type { PlanStep } from './briefing.ts';
import { body, heartRate, type Reading, type SplitEvery, splits, stretches } from './splits.ts';
import { localDate } from './status.ts';
import { sportOf } from './training.ts';

export type StepKind = 'warm_up' | 'work' | 'rest' | 'cool_down';
/** A block of a workout at one speed. [effort] is 1 to 10, or 0 when it wasn't rated. */
export type Step = { kind: StepKind; seconds: number; meters: number; effort: number };
/** What was typed in for a workout. */
export type Log = { steps: Step[]; splitEvery: SplitEvery };
export type Result = { seconds: number; meters: number; bpm: number; readings: number };
export type LoggedWorkout = {
  id: string;
  title: string;
  exerciseType: number;
  startedAt: Date;
  endedAt: Date;
  log?: Log;
  stepResults: Result[];
  splits: Result[];
  /** The log of the last workout of the same kind, to start from. */
  last?: Log;
  /** What was planned for that day and sport. Empty without a plan. */
  planned: PlanStep[];
};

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

/** A workout's newest log, if it has any steps. $1 is the workout. */
const LOG = `select l.split_seconds as "splitSeconds", l.split_meters as "splitMeters",
    json_agg(json_build_object('kind', s.kind, 'seconds', s.seconds, 'meters', s.meters,
      'effort', coalesce(s.effort, 0)) order by s.position) as steps
  from (select * from workout_logs where workout_id = $1 order by id desc limit 1) l
  join workout_steps s on s.log_id = l.id
  group by l.id, l.split_seconds, l.split_meters`;

type Workout = { source: string; startedAt: Date; endedAt: Date };
/** Null for none, because an entry of nothing doesn't count. */
const kilometers = ({ steps }: Log): number | null =>
  Math.round(steps.reduce((sum, s) => sum + s.meters, 0) / 10) / 100 || null;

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
    return await this.#alone(async (client) => {
      let changed = false;
      for (const id of new Set(ids)) {
        if (await this.#correctOne(client, id, timeZone)) changed = true;
      }
      return changed;
    });
  }

  /**
   * Notes what was done in a workout, and makes its distance match. Without steps, it goes back to
   * the watch's distance. False if there is no such workout.
   */
  async logSteps(id: string, { steps, splitEvery }: Log, timeZone: string): Promise<boolean> {
    return await this.#alone(async (client) => {
      const { by, every } = splitEvery;
      const added = await client.query<{ id: string }>(
        `insert into workout_logs (workout_id, split_seconds, split_meters)
         select id, $2, $3 from live_workouts where id = $1 returning id`,
        [id, by === 'seconds' ? every : null, by === 'meters' ? every : null],
      );
      const logId = added.rows[0]?.id;
      if (logId === undefined) return false;
      await client.query(
        `insert into workout_steps (log_id, position, kind, seconds, meters, effort)
         select $1, position, kind, seconds, meters, nullif(effort, 0)
         from unnest($2::text[], $3::int[], $4::float8[], $5::int[])
           with ordinality as s(kind, seconds, meters, effort, position)`,
        [
          logId,
          steps.map((s) => s.kind),
          steps.map((s) => s.seconds),
          steps.map((s) => s.meters),
          steps.map((s) => s.effort),
        ],
      );
      await this.#correctOne(client, id, timeZone, true);
      return true;
    });
  }

  /** The workouts that started on a day, earliest first, with what was logged for them. */
  async on(date: string, timeZone: string): Promise<LoggedWorkout[]> {
    const { rows } = await this.#pool.query<
      Workout & Omit<LoggedWorkout, 'log' | 'last' | 'planned'>
    >(
      `select id, source, coalesce(title, '') as title, coalesce(exercise_type, 0) as "exerciseType",
         started_at as "startedAt", ended_at as "endedAt"
       from live_workouts where (started_at at time zone $2)::date = $1::date
       order by started_at`,
      [date, timeZone],
    );
    const plans = await this.#pool.query<{ sport: string; steps: PlanStep[] }>(
      'select sport, steps from live_workout_plans where plan_date = $1',
      [date],
    );
    return await Promise.all(
      rows.map(async ({ source, ...found }) => {
        const sport = sportOf(found.exerciseType);
        const planned = plans.rows.find((p) => p.sport === sport)?.steps ?? [];
        const workout = { ...found, planned };
        const log = await this.#log(this.#pool, workout.id);
        if (!log) {
          const last = await this.#lastLike(workout);
          return { ...workout, stepResults: [], splits: [], ...(last && { last }) };
        }
        const readings = await this.#heartRate({ source, ...workout });
        const { from, blocks } = body(log.steps);
        const results = (parts: ReturnType<typeof stretches>) =>
          parts.map((part) => ({
            seconds: part.seconds,
            meters: part.meters,
            ...heartRate(readings, part),
          }));
        return {
          ...workout,
          log,
          stepResults: results(stretches(log.steps)),
          splits: results(splits(blocks, log.splitEvery, from)),
        };
      }),
    );
  }

  /** Runs [work] in a transaction, one at a time, so two corrections can't both replace an entry. */
  async #alone<T>(work: (client: pg.PoolClient) => Promise<T>): Promise<T> {
    const client = await this.#pool.connect();
    try {
      await client.query('begin');
      await client.query('select pg_advisory_xact_lock(7302)');
      const result = await work(client);
      await client.query('commit');
      return result;
    } catch (error) {
      await client.query('rollback');
      throw error;
    } finally {
      client.release();
    }
  }

  async #log(client: pg.Pool | pg.PoolClient, id: string): Promise<Log | undefined> {
    const { rows } = await client.query<{
      splitSeconds: number | null;
      splitMeters: number | null;
      steps: Step[];
    }>(LOG, [id]);
    const row = rows[0];
    if (!row) return undefined;
    const splitEvery: SplitEvery =
      row.splitSeconds !== null
        ? { by: 'seconds', every: row.splitSeconds }
        : { by: 'meters', every: row.splitMeters ?? 0 };
    return { steps: row.steps, splitEvery };
  }

  async #lastLike({ exerciseType, startedAt }: { exerciseType: number; startedAt: Date }) {
    const { rows } = await this.#pool.query<{ id: string }>(
      `select w.id from live_workouts w
       where w.exercise_type = $1 and w.started_at < $2
         and exists (select 1 from live_workout_steps s where s.workout_id = w.id)
       order by w.started_at desc limit 1`,
      [exerciseType, startedAt],
    );
    return rows[0] && (await this.#log(this.#pool, rows[0].id));
  }

  /** Every heart rate reading the same app made during the workout. */
  async #heartRate({ source, startedAt, endedAt }: Workout): Promise<Reading[]> {
    const { rows } = await this.#pool.query<Reading>(
      `with live as (
         select distinct on (r.id) r.data from health_records r
         where r.type = 'HeartRate' and r.source = $1
           and r.started_at between $2::timestamptz - interval '1 hour' and $3
           and r.ended_at >= $2
           and not exists (
             select 1 from health_deletions d where d.type = r.type and d.id = r.id
               and not d.mistaken and d.received_at >= r.received_at)
         order by r.id, r.modified_at desc, r.received_at desc
       )
       select extract(epoch from (s->>'time')::timestamptz - $2)::float8 as second,
         (s->>'beatsPerMinute')::float8 as bpm
       from live, jsonb_array_elements(data->'samples') s
       where (s->>'time')::timestamptz between $2 and $3`,
      [source, startedAt, endedAt],
    );
    return rows;
  }

  /** [relogged] when its steps have just changed, so its distance has to be worked out again. */
  async #correctOne(
    client: pg.PoolClient,
    id: string,
    timeZone: string,
    relogged = false,
  ): Promise<boolean> {
    const logged = await this.#newest(client, entryId(id, 'minutes'));
    // The phone logs it after this, with the right numbers.
    if (!logged) return false;
    // Also one that counts in another app's workout, because it may count again later.
    const found = await client.query<Workout>(
      `select source, started_at as "startedAt", ended_at as "endedAt" from recorded_workouts where id = $1`,
      [id],
    );
    const workout = found.rows[0];
    const length = workout ? Math.floor(minutes(workout.startedAt, workout.endedAt)) || null : null;
    const moved = workout && workout.startedAt.getTime() !== logged.occurredAt.getTime();
    if (length === logged.value && !moved && !relogged) return false;
    const at = workout?.startedAt ?? logged.occurredAt;
    await this.#replace(client, logged, length, at, timeZone);

    const typed = await this.#log(client, id);
    const distance = await this.#newest(client, entryId(id, 'distance'));
    if (distance) {
      const km =
        workout && length !== null
          ? typed
            ? kilometers(typed)
            : ((await this.#distance(client, workout)) ?? (await this.#sent(client, id, length)))
          : null;
      await this.#replace(client, distance, km, at, timeZone);
    } else if (typed && workout && length !== null) {
      // The watch had none to replace. Under the phone's id, so the phone can't add a second one.
      await client.query(
        `insert into entries
           (id, tracker_id, metric_id, value, occurred_at, local_date, source, activity)
         select $1, tracker_id, 'distance', $3, $4, $5, source, activity from entries where id = $2`,
        [entryId(id, 'distance'), logged.id, kilometers(typed), at, localDate(at, timeZone)],
      );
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

  /**
   * The distance the phone first sent, for a workout still as long as it was then. The raw records
   * behind it may never have been kept. Not one the hub filled in from a log.
   */
  async #sent(client: pg.PoolClient, id: string, length: number): Promise<number | null> {
    const { rows } = await client.query<{ value: number }>(
      `select d.value from entries d join entries m on m.id = $2 and m.value = $3
       where d.id = $1 and not exists (
         select 1 from workout_logs l where l.workout_id = $4 and l.logged_at <= d.recorded_at)`,
      [entryId(id, 'distance'), entryId(id, 'minutes'), length, id],
    );
    return rows[0]?.value ?? null;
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
