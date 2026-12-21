-- What kind of workout an entry was, such as running or soccer. Null when it was not given.
alter table entries add column activity text;

-- A view keeps the columns it was made with, so it has to be told about the new one.
create or replace view live_entries as
  select e.* from entries e
  where e.value is not null
    and not exists (select 1 from entries r where r.replaces = e.id);
