-- What is done every day without logging it, from HUB_DAILY in .env, such as the usual food. The hub
-- adds a row when that changes. Each one counts from its day until the next, so days in the past keep
-- the amounts that were right for them.
create table daily_amounts (
  id       bigint generated always as identity primary key,
  since    date not null,
  -- {"food": {"calories": 2000}}
  amounts  jsonb not null,
  saved_at timestamptz not null default clock_timestamp()
);
create trigger daily_amounts_append_only before update or delete or truncate on daily_amounts
  for each statement execute function workout_logs_are_append_only();
