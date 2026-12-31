import { create } from '@bufbuild/protobuf';
import { type Timestamp, timestampDate, timestampFromDate } from '@bufbuild/protobuf/wkt';
import { Code, ConnectError, type ServiceImpl } from '@connectrpc/connect';
import {
  type Entry as EntryMessage,
  EntrySchema,
  type GetChartsResponse,
  type HubService,
  MealKind,
  MetricKind,
  TrackerState,
} from '../gen/visomega/v1/hub_pb.js';
import { isApp, latestRelease } from './apps.ts';
import { type History, type Plan, plan, type Sport, usualMinutes } from './briefing.ts';
import { facts, MEASURES, ratings, WINDOW_DAYS } from './card.ts';
import { ChartsNotReady } from './charts.ts';
import { ACTIVITY, type ConfigSource } from './config.ts';
import { type Daily, daysReached, fillDays, fillToday, type Targets } from './daily.ts';
import { toExercise, toGroup } from './exercise-messages.ts';
import type { Exercises } from './exercises.ts';
import { invalid } from './invalid.ts';
import { type Meal, MealError, type MealReader } from './meal.ts';
import type { Profile } from './profile.ts';
import type { Heckler } from './quips.ts';
import { localDate, type State } from './status.ts';
import { ReplaceError, type Store, type StoredEntry } from './store.ts';
import {
  checkMinutes,
  checkSport,
  checkTraining,
  toBriefing,
  toTraining,
} from './training-messages.ts';
import { checkSplit, checkSteps, toWorkout } from './workout-messages.ts';

export type Deps = {
  /** Read fresh on every call, because the files can change while the hub runs. */
  config: ConfigSource;
  store: Store;
  heckler: Heckler;
  exercises: Exercises;
  /** The charts for the phone. Throws ChartsNotReady while the reports are being filled. */
  charts: () => Promise<GetChartsResponse>;
  timeZone: string;
  now: () => Date;
  /** Who the readings belong to. Without it, the comparisons that need it are left out. */
  profile?: Profile;
  /** Sends the body-size comparison to screens that others can see too. */
  bodySizeOnTv?: boolean;
  /** Amounts counted every day without logging them. */
  daily?: Daily;
  /** What a day should add up to. Each one is scored next to its tracker. */
  targets?: Targets;
  /** Reads photos of food. Without an API key there is none, and ReadMeal says so. */
  meals?: MealReader;
  /** Hears about every change to the archive, for the reports. */
  onArchived?: () => void;
  /** The folder scripts/publish-apps.sh fills with new versions of the apps. */
  appsDir: string;
};

const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const RESEND_MS = 60_000;

const MAX_PHOTO_BYTES = 5 * 1024 * 1024;
const MAX_NOTE = 500;
const MAX_FOOD_NAME = 80;
const MAX_ARCHIVE = 1000;
const MAX_QUERY = 200;
const MAX_FOUND = 30;

const KINDS: Record<Meal['kind'], MealKind> = {
  label: MealKind.LABEL,
  plate: MealKind.PLATE,
  none: MealKind.NONE,
};

const STATES: Record<State, TrackerState> = {
  not_started: TrackerState.NOT_STARTED,
  done: TrackerState.DONE,
  resting: TrackerState.RESTING,
  due: TrackerState.DUE,
  overdue: TrackerState.OVERDUE,
};

/** The meals an entry can be put in. */
const MEALS = ['breakfast', 'lunch', 'dinner', 'snack'];

const toMessage = (e: StoredEntry): EntryMessage =>
  create(EntrySchema, { ...e, occurredAt: timestampFromDate(e.occurredAt) });

function checkUuid(id: string, name: string): string {
  if (!UUID.test(id)) throw invalid(`${name} must be a UUID`);
  return id.toLowerCase();
}

function checkTime(time: Timestamp | undefined, name: string): Date {
  const date = time && timestampDate(time);
  if (!date || Number.isNaN(date.getTime())) throw invalid(`${name} is missing or not a time`);
  return date;
}

/** Checks for a JSON object, and says nothing about what is in it. */
function checkObject(text: string, name: string): string {
  try {
    const value: unknown = JSON.parse(text);
    if (typeof value === 'object' && value !== null && !Array.isArray(value)) return text;
  } catch {
    // Reported below.
  }
  throw invalid(`${name} must be a JSON object`);
}

const addDays = (date: string, days: number): string =>
  new Date(Date.parse(`${date}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);

function checkDate(text: string, name: string): string {
  const parsed = new Date(`${text}T00:00:00Z`);
  if (Number.isNaN(parsed.getTime()) || parsed.toISOString().slice(0, 10) !== text) {
    throw invalid(`${name} must be a date like 2026-12-20`);
  }
  return text;
}

/** 0 for Monday to 6 for Sunday. */
const weekday = (date: string): number => (new Date(`${date}T00:00:00Z`).getUTCDay() + 6) % 7;

/** Wakes every open stream when something is logged or the config changes. */
class Changes {
  #next = Promise.withResolvers<void>();

  get next(): Promise<void> {
    return this.#next.promise;
  }

  announce(): void {
    const current = this.#next;
    this.#next = Promise.withResolvers<void>();
    current.resolve();
  }
}

/** Waits for a change, the resend time or a disconnect, whichever is first. */
async function nextWake(change: Promise<void>, signal: AbortSignal): Promise<void> {
  if (signal.aborted) return;
  const { promise: other, resolve } = Promise.withResolvers<void>();
  const stop = () => resolve();
  const timer = setTimeout(stop, RESEND_MS);
  signal.addEventListener('abort', stop, { once: true });
  await Promise.race([change, other]);
  clearTimeout(timer);
  signal.removeEventListener('abort', stop);
}

export function hubService(deps: Deps): ServiceImpl<typeof HubService> {
  const { config, store, heckler, exercises, timeZone, now, profile } = deps;
  const changes = new Changes();
  // A new cadence can change who is due or overdue, so the TVs hear about it straight away.
  config.onChange(() => changes.announce());
  const today = () => localDate(now(), timeZone);
  const trackers = () => config.current.trackers;
  const daily = () => deps.daily ?? new Map();
  const shown = () => trackers().filter((t) => !t.hidden);
  const statuses = async (date: string) => fillToday(await store.statuses(shown(), date), daily());

  const findMetric = (trackerId: string, metricId: string) => {
    const tracker = trackers().find((t) => t.id === trackerId);
    const metric = tracker?.metrics.find((m) => m.id === metricId);
    if (!metric) throw invalid(`there is no metric "${metricId}" on a tracker "${trackerId}"`);
    return metric;
  };

  const changing = async <T>(work: Promise<T>): Promise<T> => {
    try {
      const result = await work;
      changes.announce();
      return result;
    } catch (error) {
      if (error instanceof ReplaceError) {
        throw new ConnectError(error.message, Code.FailedPrecondition);
      }
      throw error;
    }
  };

  /** Works out today's plan for a sport from what was done before. 0 minutes is the usual. */
  const planFor = async (
    sport: Sport,
    minutes: number,
  ): Promise<{ plan: Plan; history: History }> => {
    const [history, training] = await Promise.all([
      store.training.history(sport, today(), timeZone),
      store.training.settings(),
    ]);
    const length = minutes || usualMinutes(sport, training.minutes, history);
    return { plan: plan(sport, length, history, training.ergSplit), history };
  };

  return {
    listTrackers() {
      return {
        trackers: shown().map(({ id, name, group, everyDays, optional, activities, metrics }) => ({
          id,
          name,
          group,
          everyDays,
          optional: optional ?? false,
          activities: activities ?? [],
          metrics: metrics.map((m) => ({
            id: m.id,
            unit: m.unit,
            target: deps.targets?.get(id)?.[m.id] ?? 0,
            sets: m.sets ?? false,
            byExercise: m.byExercise ?? false,
            kind: m.kind === 'sum' ? MetricKind.SUM : MetricKind.LATEST,
          })),
        })),
      };
    },

    async logEntry({ entry, replaces }) {
      if (!entry) throw invalid('entry is missing');
      const { trackerId, metricId, value, source, activity, servings, meal } = entry;
      const id = checkUuid(entry.id, 'entry.id');
      const metric = findMetric(trackerId, metricId);
      const { exerciseId } = entry;
      if (exerciseId !== '') {
        const exercise = exercises.get(exerciseId);
        if (!exercise) throw invalid('there is no such exercise');
        if (exercise.metricId !== metricId) {
          throw invalid(`sets of "${exerciseId}" are counted in "${exercise.metricId}"`);
        }
      } else if (metric.byExercise) {
        throw invalid(`an entry for "${metricId}" needs an exercise`);
      }
      if (!Number.isFinite(value) || value <= 0) throw invalid('entry.value must be above zero');
      if (!source) throw invalid('entry.source is missing');
      if (activity !== '') {
        if (!trackers().find((t) => t.id === trackerId)?.activities) {
          throw invalid(`"${trackerId}" has no activities`);
        }
        if (!ACTIVITY.test(activity)) throw invalid('entry.activity must be a lowercase name');
      }
      const foodId = entry.foodId === '' ? '' : checkUuid(entry.foodId, 'entry.food_id');
      if (foodId !== '') {
        if (!Number.isFinite(servings) || servings <= 0) {
          throw invalid('entry.servings must be above zero');
        }
        if (!(await store.hasFood(foodId))) throw invalid('there is no such food');
      }
      if (meal !== '' && !MEALS.includes(meal)) {
        throw invalid(`entry.meal must be one of ${MEALS.join(', ')}`);
      }
      const occurredAt = entry.occurredAt ? timestampDate(entry.occurredAt) : now();
      if (Number.isNaN(occurredAt.getTime())) throw invalid('entry.occurred_at is not a time');
      const date = localDate(occurredAt, timeZone);
      if (date > today()) throw invalid('entry.occurred_at is in the future');
      const replaced = replaces === undefined ? undefined : checkUuid(replaces, 'replaces');
      const stored = await changing(
        store.add(
          {
            id,
            trackerId,
            metricId,
            value,
            occurredAt,
            source,
            activity,
            foodId,
            servings,
            meal,
            exerciseId,
          },
          date,
          replaced,
        ),
      );
      return { entry: toMessage(stored) };
    },

    async undoEntry({ id, entryId }) {
      await changing(store.undo(checkUuid(id, 'id'), checkUuid(entryId, 'entry_id')));
      return {};
    },

    async *watchToday(_request, context) {
      while (!context.signal.aborted) {
        // Taken before reading, so a change made while we read is not missed.
        const change = changes.next;
        const date = today();
        const [current, entries, checks] = await Promise.all([
          statuses(date),
          store.entriesOn(date),
          store.workouts.leftRunning(now()),
        ]);
        yield {
          date,
          statuses: current.map(({ tracker, state, daysOff, values }) => ({
            trackerId: tracker.id,
            state: STATES[state],
            daysOff,
            values,
          })),
          entries: entries.map(toMessage),
          checks: checks.map((c) => ({
            ...c,
            startedAt: timestampFromDate(c.startedAt),
            recordedEnd: timestampFromDate(c.recordedEnd),
            suggestedEnd: timestampFromDate(c.suggestedEnd),
          })),
        };
        await nextWake(change, context.signal);
      }
    },

    async getHistory({ trackerId, metricId, from, to }) {
      const metric = findMetric(trackerId, metricId);
      const [start, end] = [checkDate(from, 'from'), checkDate(to, 'to')];
      return { points: await store.history(trackerId, metric, start, end) };
    },

    async listEntries({ date }) {
      const day = checkDate(date, 'date');
      if (day > today()) throw invalid('date is in the future');
      return { entries: (await store.entriesOn(day)).map(toMessage) };
    },

    async getQuips({ count, clean }) {
      if (count < 1 || count > 20) throw invalid('count must be between 1 and 20');
      return { quips: heckler.pick(await statuses(today()), count, clean) };
    },

    async getCard({ onlyYou }) {
      const to = today();
      const from = addDays(to, 1 - WINDOW_DAYS);
      const series = async ({ trackerId, metricId }: { trackerId: string; metricId: string }) => {
        const metric = trackers()
          .find((t) => t.id === trackerId)
          ?.metrics.find((m) => m.id === metricId);
        // The comparison is worked out from pounds, so another unit skips it.
        if (trackerId === MEASURES.weightLb.trackerId && metric?.unit !== 'lb') return [];
        return metric ? await store.daily(trackerId, metric, from, to) : [];
      };
      const reached = [...(deps.targets ?? [])].flatMap(([trackerId, amounts]) =>
        Object.entries(amounts).map(async ([metricId, amount]) => ({
          trackerId,
          days: daysReached(
            await series({ trackerId, metricId }),
            amount,
            daily().get(trackerId)?.[metricId],
            WINDOW_DAYS,
          ),
        })),
      );
      const [logged, targetDays, restingHr, hrv, steps, sleepMinutes, weightLb] = await Promise.all(
        [
          store.daysLogged(from, to),
          Promise.all(reached),
          series(MEASURES.restingHr),
          series(MEASURES.hrv),
          series(MEASURES.steps),
          series(MEASURES.sleepMinutes),
          onlyYou || deps.bodySizeOnTv ? series(MEASURES.weightLb) : [],
        ],
      );
      const values = (points: { value: number }[]) => points.map((p) => p.value);
      const readings = {
        restingHr: values(restingHr),
        hrv: values(hrv),
        steps: values(steps),
        sleepMinutes: values(sleepMinutes),
        weightLb: values(weightLb),
      };
      return {
        ...ratings(trackers(), fillDays(logged, daily(), WINDOW_DAYS), targetDays),
        restingBpm: restingHr.at(-1)?.value ?? 0,
        facts: facts(readings, profile, to),
        windowDays: WINDOW_DAYS,
      };
    },

    async listFoods() {
      return { foods: await store.foods() };
    },

    async saveFood({ food }) {
      if (!food) throw invalid('food is missing');
      const { calories, proteinG } = food;
      const id = checkUuid(food.id, 'food.id');
      const name = food.name.trim();
      // The messages leave the name out, because errors can end up in a log.
      if (!name || name.length > MAX_FOOD_NAME) {
        throw invalid(`food.name must be 1 to ${MAX_FOOD_NAME} characters`);
      }
      if (!Number.isFinite(calories) || calories <= 0) {
        throw invalid('food.calories must be above zero');
      }
      if (!Number.isFinite(proteinG) || proteinG < 0) {
        throw invalid('food.protein_g must be zero or more');
      }
      // Announced, because today's entries show the name.
      return { food: await changing(store.saveFood({ id, name, calories, proteinG })) };
    },

    async removeFood({ id }) {
      await store.removeFood(checkUuid(id, 'id'));
      return {};
    },

    async findExercises({ query, group, bodyweight }) {
      if (query.length > MAX_QUERY) {
        throw invalid(`query must be ${MAX_QUERY} characters or fewer`);
      }
      if (group !== '' && exercises.path(group).length === 0) {
        throw invalid(`there is no group "${group}"`);
      }
      const last = new Map((await store.lastSets()).map((s) => [s.id, s]));
      const found = exercises.find(query, {
        group,
        bodyweight,
        limit: MAX_FOUND + 1,
        done: [...last.keys()],
      });
      return {
        // One that no tracker counts can't be logged, so it isn't offered.
        exercises: found.slice(0, MAX_FOUND).flatMap((e) => {
          const tracker = trackers().find((t) => t.metrics.some((m) => m.id === e.metricId));
          return tracker ? [toExercise(e, exercises, tracker.id, last.get(e.id))] : [];
        }),
        groups: exercises.groups.map(toGroup),
        more: found.length > MAX_FOUND,
      };
    },

    async getCharts() {
      try {
        return await deps.charts();
      } catch (error) {
        if (!(error instanceof ChartsNotReady)) throw error;
        throw new ConnectError(error.message, Code.FailedPrecondition);
      }
    },

    async getAppRelease({ app }) {
      if (!isApp(app)) throw invalid('app must be "phone" or "tv"');
      const release = await latestRelease(deps.appsDir, app);
      return release
        ? {
            release: {
              ...release,
              versionCode: BigInt(release.versionCode),
              size: BigInt(release.size),
            },
          }
        : {};
    },

    async archiveHealth({ type, records, deletedIds }) {
      if (!/^[A-Za-z0-9]{1,60}$/.test(type)) throw invalid('type must be letters and digits');
      if (records.length > MAX_ARCHIVE || deletedIds.length > MAX_ARCHIVE) {
        throw invalid(`send ${MAX_ARCHIVE} records at most`);
      }
      if (deletedIds.includes('')) throw invalid('a deleted id is empty');
      const checked = records.map(({ id, source, startedAt, endedAt, modifiedAt, data }) => {
        if (!id || !source) throw invalid('every record needs an id and a source');
        return {
          id,
          source,
          startedAt: checkTime(startedAt, 'started_at'),
          endedAt: checkTime(endedAt, 'ended_at'),
          modifiedAt: checkTime(modifiedAt, 'modified_at'),
          data: checkObject(data, 'data'),
        };
      });
      const added = await store.archive(type, checked, deletedIds);
      if (type === 'ExerciseSession') {
        const ids = [...checked.map((r) => r.id), ...deletedIds];
        const corrected = await store.workouts.correct(ids, timeZone);
        if (corrected || added > 0) changes.announce();
      }
      if (added > 0 || deletedIds.length > 0) deps.onArchived?.();
      return { added };
    },

    async setWorkoutEnd({ id, recordedEnd, endedAt }) {
      if (!id) throw invalid('id is missing');
      const recorded = checkTime(recordedEnd, 'recorded_end');
      const end = checkTime(endedAt, 'ended_at');
      if (end > recorded) throw invalid('ended_at is after recorded_end');
      if (!(await changing(store.workouts.setEnd(id, recorded, end, timeZone)))) {
        throw new ConnectError(
          'that workout has changed, or starts later',
          Code.FailedPrecondition,
        );
      }
      return {};
    },

    async listWorkouts({ date }) {
      const workouts = await store.workouts.on(checkDate(date, 'date'), timeZone);
      return { workouts: workouts.map(toWorkout) };
    },

    async logWorkoutSteps({ workoutId, steps, splitEvery }) {
      if (!workoutId) throw invalid('workout_id is missing');
      const log = { steps: checkSteps(steps), splitEvery: checkSplit(splitEvery) };
      if (!(await changing(store.workouts.logSteps(workoutId, log, timeZone)))) {
        throw new ConnectError('there is no such workout', Code.NotFound);
      }
      return {};
    },

    async getBriefing({ sport: asked, minutes }) {
      const date = today();
      const wanted = checkSport(asked);
      const length = checkMinutes(minutes);
      const training = await store.training.settings();
      const sport =
        wanted ?? (await store.training.plannedOn(date)) ?? training.week[weekday(date)];
      if (!sport) return { training: toTraining(training) };
      const kept = await store.training.plan(date, sport);
      const saved = kept && (length === 0 || length === kept.minutes) ? kept : undefined;
      const { history, plan: made } = await planFor(sport, length);
      const briefing = toBriefing(sport, saved ?? made, history, training.ergSplit, !!saved);
      return { briefing, training: toTraining(training) };
    },

    async savePlan({ sport: asked, minutes }) {
      const sport = checkSport(asked);
      if (!sport) throw invalid('sport is missing');
      const { plan: made } = await planFor(sport, checkMinutes(minutes));
      await store.training.savePlan(today(), sport, made);
      return {};
    },

    async saveTraining({ training }) {
      await store.training.saveSettings(checkTraining(training));
      return {};
    },

    async readMeal({ photo, note }, context) {
      const { meals } = deps;
      if (!meals) {
        throw new ConnectError(
          "Set ANTHROPIC_API_KEY in the hub's .env to read photos.",
          Code.FailedPrecondition,
        );
      }
      if (photo[0] !== 0xff || photo[1] !== 0xd8) throw invalid('photo must be a JPEG');
      if (photo.length > MAX_PHOTO_BYTES) throw invalid('photo must be 5 MB or smaller');
      if (note.length > MAX_NOTE) throw invalid(`note must be ${MAX_NOTE} characters or fewer`);
      try {
        const { meal, usage } = await meals.read(photo, note.trim(), context.signal);
        await store.addMealRead(usage);
        return { ...meal, kind: KINDS[meal.kind] };
      } catch (error) {
        if (error instanceof MealError) throw new ConnectError(error.message, Code.Aborted);
        throw error;
      }
    },
  };
}
