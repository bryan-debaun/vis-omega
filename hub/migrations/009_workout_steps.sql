-- What was done in a workout, block by block, typed in by hand. A watch guesses distance on a
-- treadmill from your steps; the treadmill's own speeds are right. The newest log of a workout
-- counts, and one without steps means "go by the watch again".
create table workout_logs (
  id            bigint generated always as identity primary key,
  workout_id    text not null,
  -- How to split it up: by time or by distance.
  split_seconds integer check (split_seconds > 0),
  split_meters  double precision check (split_meters > 0),
  logged_at     timestamptz not null default clock_timestamp(),
  check (num_nonnulls(split_seconds, split_meters) = 1)
);
create index workout_logs_by_workout on workout_logs (workout_id, id desc);

create table workout_steps (
  log_id   bigint not null references workout_logs,
  position integer not null,
  kind     text not null check (kind in ('warm_up', 'work', 'rest', 'cool_down')),
  seconds  integer not null check (seconds > 0),
  meters   double precision not null check (meters >= 0),
  -- How hard it felt, from 1 to 10. Null when it wasn't rated.
  effort   integer check (effort between 1 and 10),
  primary key (log_id, position)
);

create function workout_logs_are_append_only() returns trigger language plpgsql as $$
begin
  raise exception 'workout logs are append-only';
end $$;
create trigger workout_logs_append_only before update or delete or truncate on workout_logs
  for each statement execute function workout_logs_are_append_only();
create trigger workout_steps_append_only before update or delete or truncate on workout_steps
  for each statement execute function workout_logs_are_append_only();

-- The steps that count, with when each one happened. Use this for reports.
create view live_workout_steps as
  select w.id as workout_id, s.position, s.kind, s.seconds, s.meters, s.effort,
    w.started_at + make_interval(secs => sum(s.seconds) over so_far - s.seconds) as started_at,
    w.started_at + make_interval(secs => sum(s.seconds) over so_far) as ended_at
  from live_workouts w
  join lateral (
    select id from workout_logs l where l.workout_id = w.id order by l.id desc limit 1
  ) newest on true
  join workout_steps s on s.log_id = newest.id
  window so_far as (partition by w.id order by s.position);
