-- Which meal a food entry was, when it was chosen. Null means the phone guesses from the time.
alter table entries add column meal text
  check (meal in ('breakfast', 'lunch', 'dinner', 'snack'));

-- A view keeps the columns it was made with, so it has to be told about the new one.
create or replace view live_entries as
  select e.* from entries e
  where e.value is not null
    and not exists (select 1 from entries r where r.replaces = e.id);
