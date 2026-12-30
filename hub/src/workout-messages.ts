import { create, type MessageInitShape } from '@bufbuild/protobuf';
import { timestampFromDate } from '@bufbuild/protobuf/wkt';
import {
  PlannedStepSchema,
  type SplitEvery as SplitEveryMessage,
  SplitEverySchema,
  StepKind,
  StretchSchema,
  type WorkoutSchema,
  type WorkoutStep,
  WorkoutStepSchema,
} from '../gen/visomega/v1/hub_pb.js';
import { invalid } from './invalid.ts';
import type { SplitEvery } from './splits.ts';
import type { StepKind as Kind, Log, LoggedWorkout, Result, Step } from './workouts.ts';

export const KINDS: Record<Kind, StepKind> = {
  warm_up: StepKind.WARM_UP,
  work: StepKind.WORK,
  rest: StepKind.REST,
  cool_down: StepKind.COOL_DOWN,
};
const KIND_OF = new Map(Object.entries(KINDS).map(([kind, message]) => [message, kind as Kind]));

const MAX_STEPS = 100;
const MAX_SECONDS = 86_400;
const MAX_METERS = 500_000;
// Shorter ones say nothing about pace, and would make a very long list.
const LEAST_SPLIT_SECONDS = 30;
const LEAST_SPLIT_METERS = 100;

export function checkSteps(steps: WorkoutStep[]): Step[] {
  if (steps.length > MAX_STEPS) throw invalid(`send ${MAX_STEPS} steps at most`);
  const checked = steps.map(({ kind: message, seconds, meters, effort }) => {
    const kind = KIND_OF.get(message);
    if (!kind) throw invalid('every step needs a kind');
    if (seconds < 1) throw invalid('every step needs a length');
    if (!Number.isFinite(meters) || meters < 0) throw invalid('meters must be zero or more');
    if (effort < 0 || effort > 10) throw invalid('effort must be 1 to 10, or 0 for none');
    return { kind, seconds, meters, effort };
  });
  const total = (of: 'seconds' | 'meters') => checked.reduce((sum, s) => sum + s[of], 0);
  if (total('seconds') > MAX_SECONDS) throw invalid('that is longer than a day');
  if (total('meters') > MAX_METERS) throw invalid('that is farther than 500 km');
  return checked;
}

export function checkSplit(split: SplitEveryMessage | undefined): SplitEvery {
  const { case: by, value: every = 0 } = split?.every ?? {};
  if (by === 'seconds' && every >= LEAST_SPLIT_SECONDS) return { by, every };
  if (by === 'meters' && every >= LEAST_SPLIT_METERS && every <= MAX_METERS) return { by, every };
  throw invalid(
    `split_every must be ${LEAST_SPLIT_SECONDS} seconds or ${LEAST_SPLIT_METERS} meters at least`,
  );
}

const toLog = ({ steps, splitEvery: { by, every } }: Log) => ({
  steps: steps.map((s) => create(WorkoutStepSchema, { ...s, kind: KINDS[s.kind] })),
  splitEvery: create(SplitEverySchema, { every: { case: by, value: every } }),
});

const toStretch = ({ seconds, meters, bpm, readings }: Result) =>
  create(StretchSchema, { seconds, meters, heartRate: bpm, heartRateReadings: readings });

export function toWorkout(workout: LoggedWorkout): MessageInitShape<typeof WorkoutSchema> {
  const { log, last, planned, startedAt, endedAt, stepResults, splits, ...rest } = workout;
  const before = last && toLog(last);
  return {
    ...rest,
    ...(log && toLog(log)),
    startedAt: timestampFromDate(startedAt),
    endedAt: timestampFromDate(endedAt),
    stepResults: stepResults.map(toStretch),
    splits: splits.map(toStretch),
    plannedSteps: planned.map((s) => create(PlannedStepSchema, { ...s, kind: KINDS[s.kind] })),
    ...(before && { lastSteps: before.steps, lastSplitEvery: before.splitEvery }),
  };
}
