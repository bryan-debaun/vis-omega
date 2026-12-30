-- When a workout really ended, for one that was left running. The archive keeps what the watch said.
-- An answer is for one recorded end: if the workout is changed on the phone, the new end counts.
create table workout_ends (
  workout_id   text not null,
  recorded_end timestamptz not null,
  -- The same as recorded_end when it was right after all.
  ended_at     timestamptz not null check (ended_at <= recorded_end),
  decided_at   timestamptz not null default clock_timestamp(),
  primary key (workout_id, decided_at)
);
create trigger workout_ends_append_only before update or delete or truncate on workout_ends
  for each statement execute function health_archive_is_append_only();

-- Every workout once, with its real end. Use this for reports, not the raw records.
create view live_workouts as
  select r.id, r.source, r.data->>'title' as title, (r.data->>'exerciseType')::int as exercise_type,
    r.started_at, coalesce(e.ended_at, r.ended_at) as ended_at, r.ended_at as recorded_end,
    e.ended_at is not null as checked
  from live_health_records r
  left join lateral (
    select ended_at from workout_ends w
    where w.workout_id = r.id and w.recorded_end = r.ended_at
    order by decided_at desc limit 1
  ) e on true
  where r.type = 'ExerciseSession';
