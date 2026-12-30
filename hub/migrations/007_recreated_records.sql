-- A record can be deleted and put back under the same id. Fitbit does it each time it updates a
-- night's sleep or a workout. So a deletion hides only the versions the hub got before it.
alter table health_deletions drop constraint health_deletions_pkey;
create index health_deletions_by_id on health_deletions (type, id);

-- Until now, a record put back in the same batch as its deletion was noted as deleted a moment after
-- it arrived. Those deletions are kept, but no longer count.
alter table health_deletions add column mistaken boolean not null default false;
alter table health_deletions disable trigger health_deletions_append_only;
update health_deletions d set mistaken = true
where exists (
  select 1 from health_records r
  where r.type = d.type and r.id = d.id
    and r.received_at between d.received_at - interval '1 second' and d.received_at
);
alter table health_deletions enable trigger health_deletions_append_only;

create or replace view live_health_records as
  select distinct on (type, id) * from health_records r
  where not exists (
    select 1 from health_deletions d
    where d.type = r.type and d.id = r.id and not d.mistaken and d.received_at >= r.received_at
  )
  order by type, id, modified_at desc, received_at desc;
