-- A copy of the hub's exercise list, filled again at every start, so that entries and reports can name
-- them. One that leaves the list stays here, because the days it was done on still need its name.
create table exercises (
  id         text primary key,
  name       text not null,
  -- The muscle group it trains most, and the wider one that is in, such as Obliques and Core.
  main_group text,
  body_area  text,
  -- Where its sets are counted, such as reps, hold or pushups.
  metric_id  text not null
);

-- Which exercise a set was. Null for sets logged without one, such as push-ups from the log box.
alter table entries add column exercise_id text references exercises (id);
create index entries_by_exercise on entries (exercise_id, local_date) where exercise_id is not null;

-- A view keeps the columns it was made with, so it has to be told about the new one.
create or replace view live_entries as
  select e.* from entries e
  where e.value is not null
    and not exists (select 1 from entries r where r.replaces = e.id);

-- Every set, with the exercise it was. Push-ups and others with a metric of their own have one even
-- when it wasn't picked from the list.
create view live_sets as
  select e.id, e.local_date, e.occurred_at, e.recorded_at, e.tracker_id, e.metric_id, e.value,
    x.id as exercise_id, x.name, x.main_group, x.body_area
  from live_entries e
  join exercises x on x.id = coalesce(e.exercise_id, (
    select o.id from exercises o
    where o.metric_id = e.metric_id and e.metric_id not in ('reps', 'hold') order by o.id limit 1));
