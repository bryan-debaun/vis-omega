import { create } from '@bufbuild/protobuf';
import {
  BriefingSchema,
  Evidence,
  type PlannedStep,
  PlannedStepSchema,
  Sport as SportMessage,
  type Training as TrainingMessage,
  TrainingSchema,
} from '../gen/visomega/v1/hub_pb.js';
import {
  type History,
  mostMeters,
  type Plan,
  type PlanStep,
  type Sport,
  tips,
  usualMeters,
} from './briefing.ts';
import { SOURCES, type Strength } from './evidence.ts';
import { invalid } from './invalid.ts';
import type { Training } from './training.ts';
import { KINDS } from './workout-messages.ts';

const SPORTS: Record<Sport, SportMessage> = {
  run: SportMessage.RUN,
  erg: SportMessage.ERG,
  ride: SportMessage.RIDE,
  soccer: SportMessage.SOCCER,
};
const SPORT_OF = new Map(Object.entries(SPORTS).map(([sport, m]) => [m, sport as Sport]));
const EVIDENCE: Record<Strength, Evidence> = {
  strong: Evidence.STRONG,
  some: Evidence.SOME,
  thin: Evidence.THIN,
};

/** The sport, or undefined when none was given. */
export function checkSport(message: SportMessage): Sport | undefined {
  const sport = SPORT_OF.get(message);
  if (!sport && message !== SportMessage.UNSPECIFIED) throw invalid('there is no such sport');
  return sport;
}

/** 0 for the usual length. */
export function checkMinutes(minutes: number): number {
  if (minutes !== 0 && (minutes < 20 || minutes > 300)) throw invalid('minutes must be 20 to 300');
  return minutes;
}

export function checkTraining(message: TrainingMessage | undefined): Training {
  if (!message) throw invalid('training is missing');
  const { week, minutes, ergSplit } = message;
  if (week.length !== 7) throw invalid('week must have seven days, Monday first');
  if (minutes < 20 || minutes > 180) throw invalid('minutes must be 20 to 180');
  if (ergSplit !== 0 && !(ergSplit >= 75 && ergSplit <= 240)) {
    throw invalid('erg_split must be 75 to 240 seconds for 500 m, or 0 for unknown');
  }
  return { week: week.map((s) => checkSport(s) ?? null), minutes, ergSplit: ergSplit || null };
}

export const toTraining = ({ week, minutes, ergSplit }: Training) =>
  create(TrainingSchema, {
    week: week.map((sport) => (sport ? SPORTS[sport] : SportMessage.UNSPECIFIED)),
    minutes,
    ergSplit: ergSplit ?? 0,
  });

export const toPlannedStep = (step: PlanStep): PlannedStep =>
  create(PlannedStepSchema, { ...step, kind: KINDS[step.kind] });

export function toBriefing(
  sport: Sport,
  plan: Plan,
  history: History,
  ergSplit: number | null,
  saved: boolean,
) {
  return create(BriefingSchema, {
    sport: SPORTS[sport],
    title: plan.title,
    minutes: plan.minutes,
    steps: plan.steps.map(toPlannedStep),
    tips: tips(sport, plan, history, ergSplit).map(({ evidence, sources, ...tip }) => ({
      ...tip,
      evidence: evidence ? EVIDENCE[evidence] : Evidence.UNSPECIFIED,
      sources: sources.map((id) => SOURCES[id]),
    })),
    mostMeters: sport === 'run' ? mostMeters(history) : 0,
    usualMeters: sport === 'ride' ? usualMeters(history) : 0,
    saved,
  });
}
