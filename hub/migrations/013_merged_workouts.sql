-- One workout recorded by two apps, such as the watch's own and ErgData, arrives twice. Only one of the
-- two may count. Nothing is changed or removed: this works it out each time, so it also holds when the
-- records arrive late, or when one of them is deleted.

-- Every workout as it was recorded, with its real end. "counted_in" is the other app's workout that
-- counts instead of it, or null if this is the one that counts.
create view recorded_workouts as
  with base as (
    select r.id, r.source, r.data->>'title' as title, (r.data->>'exerciseType')::int as exercise_type,
      r.started_at, coalesce(e.ended_at, r.ended_at) as ended_at, r.ended_at as recorded_end,
      e.ended_at is not null as checked
    from live_health_records r
    left join lateral (
      select ended_at from workout_ends w
      where w.workout_id = r.id and w.recorded_end = r.ended_at
      order by decided_at desc limit 1
    ) e on true
    where r.type = 'ExerciseSession'
  ), days as (
    -- Only workouts of the same day are compared, or it would be every one with every other.
    select b.*, day from base b cross join lateral (
      select (b.started_at at time zone 'UTC')::date as day
      union select (b.ended_at at time zone 'UTC')::date
    ) d
  ), pairs as (
    -- The same workout: they share at least half of the shorter one.
    select distinct a.id, b.id as other, b.exercise_type as other_type
    from days a
    join days b on b.day = a.day and b.source <> a.source
      and b.started_at < a.ended_at and a.started_at < b.ended_at
      and least(a.ended_at, b.ended_at) - greatest(a.started_at, b.started_at)
        >= least(a.ended_at - a.started_at, b.ended_at - b.started_at) / 2
  ), weights as (
    -- The longer one counts. Heart rate is worth double, because the other one has none to show.
    select b.id, extract(epoch from b.ended_at - b.started_at) * case when exists (
        select 1 from health_records h
        where h.type = 'HeartRate' and h.source = b.source and h.ended_at > b.started_at
          and h.started_at between b.started_at - interval '1 hour' and b.ended_at
      ) then 2 else 1 end as weight
    from base b where b.id in (select id from pairs)
  ), winners as (
    select distinct on (p.id) p.id, p.other from pairs p
    join weights mine on mine.id = p.id
    join weights theirs on theirs.id = p.other
    where (theirs.weight, theirs.id) > (mine.weight, mine.id)
    order by p.id, theirs.weight desc, theirs.id desc
  )
  select b.id, b.source, b.title,
    -- Google's app has no erg, so there it is "Other" with a name. 54 is a rowing machine.
    case when coalesce(b.exercise_type, 0) = 0 and (
        b.title ~* '\m(erg|erging|ergometer|rowing machine)\M'
        or b.id in (select id from pairs where other_type in (53, 54))
      ) then 54 else b.exercise_type end as exercise_type,
    b.started_at, b.ended_at, b.recorded_end, b.checked, winners.other as counted_in
  from base b left join winners using (id);

-- Every workout once. Use this for reports, not the raw records.
create or replace view live_workouts as
  select id, source, title, exercise_type, started_at, ended_at, recorded_end, checked
  from recorded_workouts where counted_in is null;

-- The entries of a workout that counts in another one are left out. Its distance stays until the other
-- one has its own: ErgData knows the meters, and a watch doesn't.
--
-- Columns added to entries later have to be named here too.
create or replace view live_entries as
  with w as materialized (
    select id, started_at, exercise_type, counted_in from recorded_workouts
  ), merged as materialized (
    select w.started_at, exists (
        select 1 from entries d
        where d.tracker_id = 'workout' and d.metric_id = 'distance' and d.value is not null
          and d.occurred_at = kept.started_at
          and not exists (select 1 from entries r where r.replaces = d.id)
      ) as has_distance
    from w join w as kept on kept.id = w.counted_in
    where kept.started_at <> w.started_at
  )
  select e.id, e.tracker_id, e.metric_id, e.value, e.occurred_at, e.local_date, e.source, e.replaces,
    e.recorded_at,
    case when e.tracker_id = 'workout' and coalesce(e.activity, '') = '' and exists (
        select 1 from w where w.started_at = e.occurred_at and w.exercise_type = 54
      ) then 'erging' else e.activity end as activity,
    e.food_id, e.servings, e.meal, e.exercise_id
  from entries e
  where e.value is not null
    and not exists (select 1 from entries r where r.replaces = e.id)
    and (e.tracker_id <> 'workout' or not exists (
      select 1 from merged m
      where m.started_at = e.occurred_at and (e.metric_id <> 'distance' or m.has_distance)
    ));
