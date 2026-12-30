import type pg from 'pg';
import type { History, Plan, Sport } from './briefing.ts';

/** Which day is for what, Monday to Sunday. Null is a day with nothing planned. */
export type Training = { week: (Sport | null)[]; minutes: number; ergSplit: number | null };

/** Until something is saved. */
const NOTHING_PLANNED: Training = { week: Array(7).fill(null), minutes: 45, ergSplit: null };

/** Health Connect's numbers for each sport. */
const EXERCISE_TYPES: Record<Sport, number[]> = {
  run: [56, 57],
  erg: [53, 54],
  ride: [8, 9],
  soccer: [64],
};
/** What the phone calls them on the entries it logs. */
const ACTIVITIES: Record<Sport, string[]> = {
  run: ['running', 'treadmill'],
  erg: ['erging', 'rowing'],
  ride: ['cycling', 'indoor cycling'],
  soccer: ['soccer'],
};

export const sportOf = (exerciseType: number): Sport | undefined =>
  (Object.keys(EXERCISE_TYPES) as Sport[]).find((s) => EXERCISE_TYPES[s].includes(exerciseType));

/** What to train and what was planned. Rows are only added; the newest one counts. */
export class TrainingStore {
  readonly #pool: pg.Pool;

  constructor(pool: pg.Pool) {
    this.#pool = pool;
  }

  async settings(): Promise<Training> {
    const { rows } = await this.#pool.query<{
      week: (Sport | '')[];
      minutes: number;
      ergSplit: number | null;
    }>(
      `select week, minutes, erg_split as "ergSplit" from training_settings
       order by id desc limit 1`,
    );
    const row = rows[0];
    return row ? { ...row, week: row.week.map((sport) => sport || null) } : NOTHING_PLANNED;
  }

  async saveSettings({ week, minutes, ergSplit }: Training): Promise<void> {
    await this.#pool.query(
      'insert into training_settings (week, minutes, erg_split) values ($1, $2, $3)',
      [week.map((sport) => sport ?? ''), minutes, ergSplit],
    );
  }

  async plan(date: string, sport: Sport): Promise<Plan | undefined> {
    const { rows } = await this.#pool.query<Plan>(
      `select title, minutes, steps from live_workout_plans where plan_date = $1 and sport = $2`,
      [date, sport],
    );
    return rows[0];
  }

  /** What a plan was last saved for on a day. */
  async plannedOn(date: string): Promise<Sport | undefined> {
    const { rows } = await this.#pool.query<{ sport: Sport }>(
      'select sport from workout_plans where plan_date = $1 order by id desc limit 1',
      [date],
    );
    return rows[0]?.sport;
  }

  async savePlan(date: string, sport: Sport, { title, minutes, steps }: Plan): Promise<void> {
    await this.#pool.query(
      `insert into workout_plans (plan_date, sport, minutes, title, steps)
       values ($1, $2, $3, $4, $5)`,
      [date, sport, minutes, title, JSON.stringify(steps)],
    );
  }

  /** What was done before [date] in a sport, for working out what to do next. */
  async history(sport: Sport, date: string, timeZone: string): Promise<History> {
    const [logged, distances] = await Promise.all([
      this.#pool.query<{ steps: History['logged'][number] }>(
        `select json_agg(json_build_object('kind', s.kind, 'seconds', s.seconds,
             'meters', s.meters, 'effort', coalesce(s.effort, 0)) order by s.position) as steps
         from live_workout_steps s join live_workouts w on w.id = s.workout_id
         where w.exercise_type = any($1)
           and (w.started_at at time zone $3)::date between $2::date - 60 and $2::date - 1
         group by w.id, w.started_at order by w.started_at desc`,
        [EXERCISE_TYPES[sport], date, timeZone],
      ),
      this.#pool.query<{ meters: number; days: number }>(
        `select value * 1000 as meters, $2::date - local_date as days from live_entries
         where tracker_id = 'workout' and metric_id = 'distance' and activity = any($1)
           and local_date between $2::date - 180 and $2::date - 1`,
        [ACTIVITIES[sport], date],
      ),
    ]);
    return { logged: logged.rows.map((r) => r.steps), distances: distances.rows };
  }
}
