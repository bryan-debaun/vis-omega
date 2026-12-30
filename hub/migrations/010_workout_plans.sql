-- What to train on which day, and what plans are worked out from. The newest row counts.
create table training_settings (
  id        bigint generated always as identity primary key,
  -- Monday to Sunday. An empty string is a day with nothing planned.
  week      text[] not null check (cardinality(week) = 7),
  -- The usual length of a run or erg session.
  minutes   integer not null check (minutes between 20 and 180),
  -- Seconds per 500 m for an all-out 2,000 m on the erg. Null when unknown.
  erg_split double precision check (erg_split between 75 and 240),
  saved_at  timestamptz not null default clock_timestamp()
);

-- What was planned, as it was shown before the workout. Kept next to what was done, so the two can
-- be compared, and so guesses about effort can be checked later. The newest one for a day counts.
create table workout_plans (
  id        bigint generated always as identity primary key,
  plan_date date not null,
  sport     text not null,
  minutes   integer not null check (minutes > 0),
  title     text not null,
  -- [{kind, seconds, meters, effortFrom, effortTo, strokeRate, cue}]
  steps     jsonb not null,
  saved_at  timestamptz not null default clock_timestamp()
);
create index workout_plans_by_day on workout_plans (plan_date, sport, id desc);

create trigger training_settings_append_only before update or delete or truncate on training_settings
  for each statement execute function workout_logs_are_append_only();
create trigger workout_plans_append_only before update or delete or truncate on workout_plans
  for each statement execute function workout_logs_are_append_only();

-- The plan that counts for each day and sport. Use this for reports.
create view live_workout_plans as
  select distinct on (plan_date, sport) plan_date, sport, minutes, title, steps, saved_at
  from workout_plans order by plan_date, sport, id desc;
