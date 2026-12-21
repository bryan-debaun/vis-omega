-- Every Health Connect record in full, apart from the entries the ratings use. A record edited on
-- the phone is a new row, so nothing is ever overwritten. The digest also catches a record that
-- gains detail without a new modified_at, such as a workout route allowed later.
create table health_records (
  type        text not null,
  id          text not null,
  source      text not null,
  started_at  timestamptz not null,
  ended_at    timestamptz not null,
  modified_at timestamptz not null,
  data        jsonb not null,
  digest      text not null generated always as (md5(data::text)) stored,
  received_at timestamptz not null default clock_timestamp(),
  primary key (type, id, modified_at, digest)
);
create index health_records_by_time on health_records (type, started_at);

-- Records deleted on the phone. The rows above stay.
create table health_deletions (
  type        text not null,
  id          text not null,
  received_at timestamptz not null default clock_timestamp(),
  primary key (type, id)
);

create function health_archive_is_append_only() returns trigger language plpgsql as $$
begin
  raise exception 'the health archive is append-only';
end $$;
create trigger health_records_append_only before update or delete or truncate on health_records
  for each statement execute function health_archive_is_append_only();
create trigger health_deletions_append_only before update or delete or truncate on health_deletions
  for each statement execute function health_archive_is_append_only();

-- The newest version of each record that has not been deleted.
create view live_health_records as
  select distinct on (type, id) * from health_records r
  where not exists (select 1 from health_deletions d where d.type = r.type and d.id = r.id)
  order by type, id, modified_at desc, received_at desc;
