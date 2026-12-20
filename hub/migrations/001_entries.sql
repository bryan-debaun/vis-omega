-- Entries are never changed or removed. A correction is a new row that replaces an old one,
-- and an undo is a replacement with no value.
create table entries (
  id          uuid primary key,
  tracker_id  text not null,
  metric_id   text not null,
  value       double precision,
  occurred_at timestamptz not null,
  -- The day it counts toward, in the hub's time zone at the time it was logged.
  local_date  date not null,
  source      text not null,
  replaces    uuid unique references entries (id),
  recorded_at timestamptz not null default clock_timestamp(),
  check (value is not null or replaces is not null)
);

create index entries_by_day on entries (tracker_id, metric_id, local_date);

create function entries_are_append_only() returns trigger language plpgsql as $$
begin
  raise exception 'entries are append-only';
end $$;

create trigger entries_append_only before update or delete or truncate on entries
  for each statement execute function entries_are_append_only();

create view live_entries as
  select e.* from entries e
  where e.value is not null
    and not exists (select 1 from entries r where r.replaces = e.id);
