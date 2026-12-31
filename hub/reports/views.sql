-- What Metabase and Power BI read: one row per workout, night or day, with no JSON left to unpack.
--
-- The hub rebuilds this schema whenever this file changes, so edit it freely: nothing here holds data
-- of its own. For the same reason, don't make anything else in the schema "reports".
--
-- The materialized views hold the slow part, reading a year of heart rates. The hub refreshes them
-- after new records arrive, in the order they stand here. The other views are always up to date.
--
-- Times ending in _local are the clock on the wall where it happened, also when traveling.

create schema reports;

-- Everyone who can log in may read this schema. Only the hub and the read-only user can, and a grant
-- to a named user would make a backup fail to restore where that user doesn't exist yet.
grant usage on schema reports to public;

-- The clock on the wall, from the offset the phone kept with the record, such as "-06:00" or "Z".
create function reports.local(at timestamptz, utc_offset text) returns timestamp
language sql stable as $$
  select case
    when utc_offset is null then at at time zone '{{TIME_ZONE}}'
    when utc_offset = 'Z' then at at time zone 'UTC'
    else at at time zone utc_offset::interval
  end
$$;

-- Health Connect's numbers for workouts. The names match the phone's. "sport" is what plans are made
-- for. Only steps on foot make a watch's distance worth anything without GPS.
create view reports.activities as
  select * from (values
    (0, 'other', null, true), (8, 'cycling', 'ride', false), (9, 'indoor cycling', 'ride', false),
    (13, 'calisthenics', null, false), (25, 'elliptical', null, false), (32, 'golf', null, true),
    (36, 'intervals', null, false), (37, 'hiking', null, true), (51, 'climbing', null, false),
    (53, 'rowing', 'erg', false), (54, 'erging', 'erg', false), (56, 'running', 'run', true),
    (57, 'treadmill', 'run', true), (64, 'soccer', 'soccer', true),
    (69, 'stair climber', null, false), (70, 'strength', null, false),
    (71, 'stretching', null, false), (73, 'swimming', null, false), (74, 'swimming', null, false),
    (79, 'walking', null, true), (81, 'strength', null, false), (83, 'yoga', null, false)
  ) as a (exercise_type, activity, sport, on_foot);

-- The average heart rate of every minute the watch was worn.
create materialized view reports.heart_rate_minutes as
  select r.source, m.minute_at,
    min(reports.local(m.minute_at, r.data->>'startZoneOffset')) as minute_local,
    sum(m.total)::float8 / sum(m.readings) as bpm, sum(m.readings)::int as readings
  from public.live_health_records r
  -- Each record is added up first. Sorting nine million readings at once takes gigabytes.
  cross join lateral (
    select date_trunc('minute', (s->>'time')::timestamptz) as minute_at,
      sum((s->>'beatsPerMinute')::int) as total, count(*) as readings
    from jsonb_array_elements(r.data->'samples') s group by 1
  ) m
  where r.type = 'HeartRate'
  group by 1, 2
  with no data;
create unique index on reports.heart_rate_minutes (minute_at, source);

-- Every heart rate reading during a workout, from the app that recorded the workout.
create materialized view reports.workout_readings as
  select w.id as workout_id, (s->>'time')::timestamptz as read_at,
    avg((s->>'beatsPerMinute')::int)::float8 as bpm
  from public.live_workouts w
  join public.live_health_records r on r.type = 'HeartRate' and r.source = w.source
    and r.started_at <= w.recorded_end and r.ended_at >= w.started_at
  cross join lateral jsonb_array_elements(r.data->'samples') s
  where (s->>'time')::timestamptz between w.started_at and w.recorded_end
  group by 1, 2
  with no data;
create unique index on reports.workout_readings (workout_id, read_at);

-- How far the watch says each workout went, in the pieces it was sent in.
create materialized view reports.workout_distances as
  select w.id as workout_id, r.id as record_id, r.started_at,
    (r.data->'distance'->>'meters')::float8 as meters
  from public.live_workouts w
  join public.live_health_records r on r.type = 'Distance' and r.source = w.source
    and r.started_at >= w.started_at and r.started_at < w.recorded_end
  with no data;
create unique index on reports.workout_distances (workout_id, record_id);

-- One row per night, on the day you woke up. A night in two parts is one row. Naps are left out: they
-- start between 10 AM and 6 PM. "vs_usual" compares with your own last 28 nights, once 14 of them
-- are known, so a slow change over the year doesn't look like an effect of yesterday.
create materialized view reports.stored_nights as
  with parts as (
    select r.id, r.source, r.started_at, r.ended_at, r.data,
      reports.local(r.started_at, r.data->>'startZoneOffset') as bed,
      reports.local(r.ended_at, r.data->>'endZoneOffset') as woke
    from public.live_health_records r where r.type = 'SleepSession'
  ), night_parts as (
    -- Falling asleep and waking before 6 PM is today's night. After that, it's tomorrow's.
    select *, (woke + interval '6 hours')::date as day from parts p
    where extract(hour from bed) not between 10 and 17
      -- The same night is sometimes there twice. The longer one counts.
      and not exists (
        select 1 from parts o
        where o.id <> p.id and o.started_at < p.ended_at and p.started_at < o.ended_at
          and (o.ended_at - o.started_at, o.id) > (p.ended_at - p.started_at, p.id)
      )
  ), stages as (
    select n.day,
      sum(minutes) filter (where stage in (2, 4, 5, 6)) as asleep,
      sum(minutes) filter (where stage = 5) as deep,
      sum(minutes) filter (where stage = 6) as rem,
      sum(minutes) filter (where stage = 4) as light,
      sum(minutes) filter (where stage in (1, 3, 7)) as awake
    from night_parts n
    cross join lateral jsonb_array_elements(n.data->'stages') s
    cross join lateral (
      select (s->>'stage')::int as stage, extract(epoch from
        (s->>'endTime')::timestamptz - (s->>'startTime')::timestamptz) / 60 as minutes
    ) x
    group by n.day
  ), hearts as (
    select n.day, sum(h.total) / nullif(sum(h.minutes), 0) as bpm, sum(h.minutes) as minutes
    from night_parts n
    cross join lateral (
      select sum(bpm) as total, count(*) as minutes from reports.heart_rate_minutes h
      where h.source = n.source and h.minute_at >= n.started_at and h.minute_at < n.ended_at
    ) h
    group by n.day
  ), hrv as (
    select n.day, avg((r.data->>'heartRateVariabilityMillis')::float8) as ms, count(*) as readings
    from night_parts n
    join public.live_health_records r on r.type = 'HeartRateVariabilityRmssd'
      and r.source = n.source and r.started_at between n.started_at and n.ended_at
    group by n.day
  ), nights as (
    select day, min(bed) as bed, max(woke) as woke, count(*) as parts from night_parts group by day
  )
  select n.day, n.bed as bedtime_local, n.woke as woke_local, n.parts::int,
    round(s.asleep / 60, 2)::float8 as slept_hours,
    round(s.deep / 60, 2)::float8 as deep_hours,
    round(s.rem / 60, 2)::float8 as rem_hours,
    round(s.light / 60, 2)::float8 as light_hours,
    round(s.awake / 60, 2)::float8 as awake_hours,
    -- An hour is enough to go by. Less is a watch that was taken off.
    case when h.minutes >= 60 then h.bpm end as sleeping_bpm,
    case when h.minutes >= 60 and count(h.bpm) filter (where h.minutes >= 60) over month >= 14
      then h.bpm - avg(h.bpm) filter (where h.minutes >= 60) over month
    end as sleeping_bpm_vs_usual,
    v.ms as hrv_ms,
    case when count(v.ms) over month >= 14 then v.ms - avg(v.ms) over month end as hrv_vs_usual,
    coalesce(h.minutes, 0)::int as heart_rate_minutes, coalesce(v.readings, 0)::int as hrv_readings
  from nights n
  left join stages s using (day)
  left join hearts h using (day)
  left join hrv v using (day)
  window month as (order by n.day::timestamp
    range between interval '28 days' preceding and interval '1 day' preceding)
  with no data;
create unique index on reports.stored_nights (day);
-- Power BI doesn't list materialized views.
create view reports.nights as select * from reports.stored_nights;

-- One setting of HUB_DAILY as rows, for each day it was in force. "rows" and "strict" tell Postgres to expect
-- a few hundred of them. It would guess millions, and take a third of a second to get ready for those.
create function reports.each_day(amounts jsonb, first date, last date)
returns table (day date, tracker text, metric text, amount float8)
language sql immutable strict rows 300 as $$
  select g::date, t.key, m.key, m.value::float8
  from generate_series(first::timestamp, last, interval '1 day') g
  cross join lateral jsonb_each(amounts) t
  cross join lateral jsonb_each_text(t.value) m
$$;

-- What HUB_DAILY says is done every day, one row per day and number, from the day it was set.
create view reports.usual_values as
  with settings as (
    select since, amounts, lead(since) over (order by since) as until
    from (select distinct on (since) since, amounts from public.daily_amounts order by since, id desc) s
  )
  select d.* from settings s
  cross join lateral reports.each_day(s.amounts, s.since,
    coalesce(s.until - 1, (now() at time zone '{{TIME_ZONE}}')::date)) d;

-- Everything logged or synced, one row per day and number. A sum such as push-ups is in "total", and
-- something that is measured, such as weight, is in "latest". With 0 entries it is the usual amount for
-- every day, which counts until something is logged for that tracker.
create view reports.daily_values as
  with logged as (
    select local_date as day, tracker_id as tracker, metric_id as metric,
      sum(value) as total, (array_agg(value order by occurred_at desc, recorded_at desc))[1] as latest,
      count(*)::int as entries
    from public.live_entries group by 1, 2, 3
  )
  select * from logged
  union all
  select day, tracker, metric, amount, amount, 0 from reports.usual_values u
  where not exists (select 1 from logged l where l.day = u.day and l.tracker = u.tracker);

-- One row per set of strength work. "set" counts from 1 for each exercise and day. Only one of reps
-- and seconds_held is filled in.
create view reports.exercise_sets as
  select local_date as day, (occurred_at at time zone '{{TIME_ZONE}}') as done_local,
    name as exercise, main_group, body_area,
    row_number() over (partition by local_date, exercise_id order by occurred_at, recorded_at)::int as set,
    case when metric_id <> 'hold' then value end as reps,
    case when metric_id = 'hold' then value end as seconds_held
  from public.live_sets;

-- One row per workout, with what the night before was like. effort is what you gave its blocks of
-- work, weighted by their length.
create view reports.workouts as
  with base as (
    select w.id, w.title, w.source, w.started_at, w.ended_at, w.checked,
      w.ended_at < w.recorded_end as trimmed,
      reports.local(w.started_at, r.data->>'startZoneOffset') as started_local,
      coalesce(a.activity, 'other (' || w.exercise_type || ')') as activity, a.sport,
      coalesce(a.on_foot, false) as on_foot
    from public.live_workouts w
    join public.live_health_records r on r.type = 'ExerciseSession' and r.id = w.id
    left join reports.activities a on a.exercise_type = w.exercise_type
  ), logged as (
    select workout_id, sum(meters) as meters,
      sum(effort * seconds) filter (where kind = 'work')::float8
        / sum(seconds) filter (where kind = 'work' and effort is not null) as effort,
      max(effort) as hardest
    from public.live_workout_steps group by workout_id
  )
  select b.id as workout_id, b.started_local::date as day, b.started_local, b.activity, b.sport, b.title,
    extract(epoch from b.ended_at - b.started_at)::float8 / 60 as minutes,
    coalesce(nullif(l.meters, 0), case when b.on_foot then d.meters end) / 1609.344 as miles,
    case when l.meters > 0 then 'your log' when b.on_foot and d.meters > 0 then 'watch' end
      as miles_from,
    d.meters / 1609.344 as watch_miles,
    h.bpm as avg_bpm, h.highest as max_bpm, coalesce(h.readings, 0)::int as readings,
    l.effort, l.hardest as hardest_effort, b.trimmed,
    b.started_local::date - lag(b.started_local::date) over (order by b.started_at)
      as days_since_last,
    lag(b.activity) over (order by b.started_at) as last_activity,
    n.slept_hours, n.sleeping_bpm, n.sleeping_bpm_vs_usual, n.hrv_ms, n.hrv_vs_usual
  from base b
  left join logged l on l.workout_id = b.id
  left join reports.nights n on n.day = b.started_local::date
  left join lateral (
    select avg(bpm) as bpm, max(bpm) as highest, count(*) as readings
    from reports.workout_readings h
    where h.workout_id = b.id and h.read_at between b.started_at and b.ended_at
  ) h on true
  left join lateral (
    select sum(meters) as meters from reports.workout_distances d
    where d.workout_id = b.id and d.started_at < b.ended_at
  ) d on true;

-- One row per block you logged. settled_bpm leaves out the first 3 minutes, while the heart is still
-- catching up, so use it to compare the same speed over the weeks.
create view reports.workout_blocks as
  select s.workout_id, w.day, w.activity, s.position as block, s.kind,
    s.seconds / 60.0::float8 as minutes, s.meters / 1609.344 as miles,
    s.meters / 1609.344 / (s.seconds / 3600.0::float8) as mph,
    case when s.meters > 0 then s.seconds / 60.0::float8 / (s.meters / 1609.344) end
      as minutes_per_mile,
    case when s.meters > 0 and w.sport = 'erg' then s.seconds / (s.meters / 500) end
      as seconds_per_500m,
    s.effort, h.bpm as avg_bpm, h.settled as settled_bpm, coalesce(h.readings, 0)::int as readings
  from public.live_workout_steps s
  join reports.workouts w on w.workout_id = s.workout_id
  left join lateral (
    select avg(bpm) as bpm, count(*) as readings,
      avg(bpm) filter (where h.read_at >= s.started_at + interval '3 minutes') as settled
    from reports.workout_readings h
    where h.workout_id = s.workout_id and h.read_at >= s.started_at and h.read_at < s.ended_at
  ) h on true;

-- Heart rate through each workout, minute by minute. Minute 1 is the first.
create view reports.workout_minutes as
  select w.id as workout_id, x.minute, avg(h.bpm) as bpm, min(h.bpm) as lowest_bpm,
    max(h.bpm) as highest_bpm, count(*)::int as readings
  from public.live_workouts w
  join reports.workout_readings h on h.workout_id = w.id and h.read_at <= w.ended_at
  cross join lateral (
    select floor(extract(epoch from h.read_at - w.started_at) / 60)::int + 1 as minute
  ) x
  group by 1, 2;

-- What was planned, next to what was done that day in the same sport.
create view reports.plans as
  select p.plan_date as day, p.sport, p.title, p.minutes as planned_minutes,
    s.miles as planned_miles, s.hardest as planned_hardest_effort,
    w.workouts > 0 as done, w.minutes as done_minutes, w.miles as done_miles,
    w.hardest as hardest_effort
  from public.live_workout_plans p
  cross join lateral (
    select nullif(sum((x->>'meters')::float8), 0) / 1609.344 as miles,
      nullif(max((x->>'effortTo')::int), 0) as hardest
    from jsonb_array_elements(p.steps) x
  ) s
  left join lateral (
    select count(*) as workouts, sum(minutes) as minutes, sum(miles) as miles,
      max(hardest_effort) as hardest
    from reports.workouts w where w.day = p.plan_date and w.sport = p.sport
  ) w on true;

-- One row per day without gaps, so it also works as the calendar in Power BI. Steps come from the
-- phone's own total. Before it kept those, they are worked out: the watch's steps, and the phone's for
-- the minutes without any. That lands within a few percent, as steps_from says.
create view reports.days as
  with step_minutes as (
    select reports.local(date_trunc('minute', started_at), data->>'startZoneOffset') as minute,
      sum((data->>'count')::int) filter (where source not like '%phone%') as watch,
      sum((data->>'count')::int) filter (where source like '%phone%') as phone
    from public.live_health_records where type = 'Steps' group by 1
  ), steps as (
    select minute::date as day, sum(coalesce(watch, phone)) as steps from step_minutes group by 1
  ), worn as (
    select minute_local::date as day, count(distinct minute_at) / 60.0 as hours
    from reports.heart_rate_minutes group by 1
  ), resting as (
    select reports.local(started_at, data->>'zoneOffset')::date as day,
      avg((data->>'beatsPerMinute')::int) as bpm
    from public.live_health_records where type = 'RestingHeartRate' group by 1
  ), scale as (
    select reports.local(started_at, data->>'zoneOffset')::date as day,
      avg((data->'weight'->>'kilograms')::float8) * 2.2046226 as lb
    from public.live_health_records where type = 'Weight' group by 1
  ), values as (
    select day,
      max(latest) filter (where tracker = 'steps') as steps,
      max(latest) filter (where tracker = 'weight') as lb,
      max(total) filter (where tracker = 'food' and metric = 'calories') as calories,
      max(total) filter (where tracker = 'food' and metric = 'protein') as protein,
      max(total) filter (where tracker = 'caffeine') as caffeine,
      case when sum(entries) filter (where tracker = 'food') > 0 then 'logged'
        when count(*) filter (where tracker = 'food') > 0 then 'usual' end as food_from
    from reports.daily_values group by 1
  ), trained as (
    select day, count(*) as workouts, sum(minutes) as minutes,
      string_agg(distinct activity, ', ' order by activity) as activities,
      -- What the day was about: the longest thing that wasn't a walk, else the walk.
      (array_agg(activity order by activity = 'walking', minutes desc))[1] as main
    from reports.workouts group by 1
  ), span as (
    select min(day) as first, max(day) as last from (
      select day from steps union all select day from worn union all select day from values
      union all select day from trained
    ) x
  )
  select d.day, to_char(d.day, 'Dy') as weekday, extract(isodow from d.day)::int as weekday_number,
    date_trunc('week', d.day::timestamp)::date as week, date_trunc('month', d.day::timestamp)::date as month,
    coalesce(v.steps, s.steps)::float8 as steps,
    case when v.steps is not null then 'phone' when s.steps is not null then 'worked out' end
      as steps_from,
    coalesce(t.workouts, 0)::int as workouts, coalesce(t.minutes, 0) as workout_minutes,
    t.activities, t.main as main_activity,
    n.slept_hours, n.sleeping_bpm, n.sleeping_bpm_vs_usual, n.hrv_ms, n.hrv_vs_usual,
    r.bpm::float8 as resting_bpm, coalesce(v.lb, w.lb) as weight_lb, v.calories, v.protein as protein_g,
    v.food_from, v.caffeine as caffeine_mg,
    round(coalesce(h.hours, 0), 1)::float8 as hours_worn
  from span
  cross join lateral generate_series(span.first::timestamp, span.last, interval '1 day') g
  cross join lateral (select g::date as day) d
  left join steps s using (day)
  left join worn h using (day)
  left join resting r using (day)
  left join scale w using (day)
  left join values v using (day)
  left join trained t using (day)
  left join reports.nights n using (day);

-- The questions worth asking of pairs of numbers. The list is short and was written down before
-- looking at any answers: testing everything against everything always finds something.
create view reports.questions as
  select * from (values
    (1, 'Sleep and how hard a workout feels', 'hours slept', 'effort, 1 to 10'),
    (2, 'Sleeping heart rate and how hard a workout feels', 'bpm above usual', 'effort, 1 to 10'),
    (3, 'HRV and how hard a workout feels', 'ms above usual', 'effort, 1 to 10'),
    (4, 'Sleep and heart rate on a walk', 'hours slept', 'average bpm'),
    (5, 'Sleeping heart rate and heart rate on a walk', 'bpm above usual', 'average bpm'),
    (6, 'Sleep and heart rate at soccer', 'hours slept', 'average bpm'),
    (7, 'Sleeping heart rate and heart rate at soccer', 'bpm above usual', 'average bpm'),
    (8, 'Workout minutes and sleeping heart rate that night', 'minutes', 'bpm above usual'),
    (9, 'Workout minutes and HRV that night', 'minutes', 'ms above usual'),
    (10, 'Steps and sleep that night', 'steps', 'hours slept')
  ) as q (number, question, x_name, y_name);

-- The pairs behind them, one row per point, for drawing.
create view reports.link_points as
  with workouts as (
    select * from reports.workouts where minutes >= 15
  ), nights as (
    select n.*, d.workout_minutes, d.steps
    from reports.nights n join reports.days d on d.day = n.day - 1
  ), pairs as (
    select n.number, day, n.x, effort as y from workouts w
    cross join lateral (values
      (1, slept_hours), (2, sleeping_bpm_vs_usual), (3, hrv_vs_usual)) n (number, x)
    union all select n.number, day, n.x, avg_bpm from workouts w
    cross join lateral (values (4, slept_hours), (5, sleeping_bpm_vs_usual)) n (number, x)
    where activity = 'walking'
    union all select n.number, day, n.x, avg_bpm from workouts w
    cross join lateral (values (6, slept_hours), (7, sleeping_bpm_vs_usual)) n (number, x)
    where activity = 'soccer'
    union all select n.number, day, n.x, n.y from nights
    cross join lateral (values (8, workout_minutes, sleeping_bpm_vs_usual),
      (9, workout_minutes, hrv_vs_usual), (10, steps, slept_hours)) n (number, x, y)
  )
  select q.number, q.question, q.x_name, q.y_name, p.day, p.x, p.y
  from pairs p join reports.questions q using (number)
  where p.x is not null and p.y is not null;

-- How strong each link is, from -1 to 1, and the range the true value is probably in. Days in a row
-- are alike, so the real range is somewhat wider. A link doesn't say what causes what.
create view reports.links as
  with r as (
    select number, points,
      -- A perfect 1 has no range, and rounding can even go past it.
      case when abs(r) > 0.999 then 0.999 * sign(r) else r end as r
    from (
      select number, count(*)::int as points, corr(x, y) as r from reports.link_points group by 1
    ) x
  ), ranged as (
    select q.*, coalesce(r.points, 0) as points, r.r,
      case when r.points >= 30 then tanh(atanh(r.r) - 1.96 / sqrt(r.points - 3)) end as low,
      case when r.points >= 30 then tanh(atanh(r.r) + 1.96 / sqrt(r.points - 3)) end as high
    from reports.questions q left join r using (number)
  )
  select number, question, x_name, y_name, points,
    case when low is not null then r end as strength, low, high,
    case
      when points < 30 then 'too few points to say'
      when low is null then 'one of them never changes'
      when low <= 0 and high >= 0 then 'no clear link'
      when abs(r) < 0.3 then 'weak link'
      when abs(r) < 0.5 then 'moderate link'
      else 'strong link'
    end as verdict
  from ranged;

-- What the night after each kind of day is like, compared with your usual. "margin" is how far off the
-- average could easily be, so a difference smaller than it means nothing yet.
create view reports.nights_after as
  with by_activity as (
    select coalesce(d.main_activity, 'no workout') as activity,
      count(n.sleeping_bpm_vs_usual)::int as nights,
      avg(n.sleeping_bpm_vs_usual) as bpm, stddev_samp(n.sleeping_bpm_vs_usual) as bpm_spread,
      count(n.hrv_vs_usual)::int as hrv_nights,
      avg(n.hrv_vs_usual) as hrv, stddev_samp(n.hrv_vs_usual) as hrv_spread,
      avg(n.slept_hours) as slept_hours
    from reports.nights n join reports.days d on d.day = n.day - 1
    group by 1
  ), margins as (
    select *, 1.96 * bpm_spread / sqrt(nullif(nights, 0)) as bpm_margin,
      1.96 * hrv_spread / sqrt(nullif(hrv_nights, 0)) as hrv_margin
    from by_activity
  )
  select activity, nights, bpm as sleeping_bpm_vs_usual, bpm_margin as sleeping_bpm_margin,
    case when nights < 10 then 'too few nights to say' when abs(bpm) <= bpm_margin then 'no clear difference'
      when bpm > 0 then 'higher' else 'lower' end as sleeping_bpm_verdict,
    hrv_nights, hrv as hrv_vs_usual, hrv_margin,
    case when hrv_nights < 10 then 'too few nights to say' when abs(hrv) <= hrv_margin then 'no clear difference'
      when hrv > 0 then 'higher' else 'lower' end as hrv_verdict,
    slept_hours
  from margins;

-- The average heart rate of workouts, by what the day before was about.
create view reports.workouts_after as
  select w.activity, coalesce(d.main_activity, 'no workout') as the_day_before,
    count(w.avg_bpm)::int as workouts, avg(w.avg_bpm) as avg_bpm,
    1.96 * stddev_samp(w.avg_bpm) / sqrt(nullif(count(w.avg_bpm), 0)) as margin
  from reports.workouts w join reports.days d on d.day = w.day - 1
  where w.minutes >= 15
  group by 1, 2;
