import { create } from '@bufbuild/protobuf';
import {
  ExerciseGroupSchema,
  type Exercise as ExerciseMessage,
  ExerciseSchema,
  type ExerciseGroup as GroupMessage,
} from '../gen/visomega/v1/hub_pb.js';
import { type Exercise, type Exercises, type Group, HOLD } from './exercises.ts';
import type { LastSets, ListedExercise } from './store.ts';

export const toGroup = (group: Group): GroupMessage =>
  create(ExerciseGroupSchema, { id: group.id, name: group.name, parent: group.in ?? '' });

export function toExercise(
  e: Exercise,
  list: Exercises,
  trackerId: string,
  last: LastSets | undefined,
): ExerciseMessage {
  // Obliques already says Abdominals, so that isn't repeated.
  const within = (id: string) =>
    e.main.some((m) => m !== id && list.path(m).some((g) => g.id === id));
  return create(ExerciseSchema, {
    id: e.id,
    name: e.name,
    aliases: e.aliases,
    mainGroups: e.main
      .filter((id) => !within(id))
      .map((id) =>
        list
          .path(id)
          .map((g) => g.name)
          .join(' › '),
      ),
    otherGroups: e.also.map((id) => list.path(id).at(-1)?.name ?? id),
    equipment: e.equipment === 'body only' ? 'no weights' : e.equipment,
    level: e.level,
    steps: e.steps,
    source: e.source,
    trackerId,
    metricId: e.metricId,
    held: e.metricId === HOLD,
    ...(last ? { last: { date: last.date, amounts: last.amounts } } : {}),
  });
}

/** What the reports need to know about each one. */
export const listed = (list: Exercises): ListedExercise[] =>
  list.all.map((e) => {
    const path = list.path(e.main[0] ?? '');
    return {
      id: e.id,
      name: e.name,
      mainGroup: path.at(-1)?.name ?? '',
      bodyArea: path[0]?.name ?? '',
      metricId: e.metricId,
    };
  });
