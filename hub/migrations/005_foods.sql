-- Foods to log again. Correcting one changes this row and what is logged next; the entries already
-- logged keep their own numbers.
create table foods (
  id         uuid primary key,
  name       text not null,
  -- For one: whatever was logged the first time, such as a bowl or two eggs.
  calories   double precision not null,
  protein    double precision not null,
  created_at timestamptz not null default clock_timestamp(),
  -- Removed foods leave the list, but the days they were eaten on still need their names.
  removed_at timestamptz
);

-- Which food an entry was, and how much of it. Null when it was only numbers.
alter table entries add column food_id uuid references foods (id);
alter table entries add column servings double precision;
create index entries_by_food on entries (food_id, occurred_at) where food_id is not null;

-- A view keeps the columns it was made with, so it has to be told about the new ones.
create or replace view live_entries as
  select e.* from entries e
  where e.value is not null
    and not exists (select 1 from entries r where r.replaces = e.id);
