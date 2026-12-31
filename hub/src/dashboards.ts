/** A chart in Metabase: its query, how to draw it, and where it goes on a grid 24 wide. */
export type Chart = {
  name: string;
  /** Shown under the i in the corner. */
  about: string;
  sql: string;
  display: 'scalar' | 'line' | 'bar' | 'scatter' | 'table';
  settings?: Record<string, unknown>;
  /** Left, top, width and height. */
  at: [number, number, number, number];
  /** Filled in with the question picked at the top of the dashboard. */
  asksWhich?: boolean;
};
export type Note = { text: string; at: Chart['at'] };
export type Dashboard = { name: string; about: string; parts: (Chart | Note)[] };

// Each kind of workout keeps its color, whatever else is on the chart. The order is one that people
// with color blindness can tell apart where bars touch.
const COLORS = {
  walking: '#257de0',
  soccer: '#f47230',
  cycling: '#00b894',
  running: '#f2a600',
  erging: '#ee7fac',
  strength: '#008a17',
  other: '#9c9c9c',
};
const BLUE = COLORS.walking;

const axes = (x: string, y: string, more: Record<string, unknown> = {}) => ({
  'graph.dimensions': [x],
  'graph.metrics': [y],
  'graph.x_axis.title_text': '',
  'graph.y_axis.title_text': y,
  'graph.y_axis.auto_range': true,
  ...more,
});
/** One line in one color. Heart rates and weights don't start at zero, because nobody's do. */
const line = (x: string, y: string) =>
  axes(x, y, {
    series_settings: { [y]: { color: BLUE, 'line.marker_enabled': true } },
    'graph.y_axis.unpin_from_zero': true,
    'graph.show_values': false,
  });

/** A weekly average, with how many nights or days it is made of in the tooltip. */
const weekly = (column: string, label: string, days: string, digits = 1) =>
  `select week as "Week", round(avg(${column})::numeric, ${digits}) as "${label}",
  count(${column}) as "${days}"
from reports.days
where ${column} is not null
group by week order by week`;

/** Each kind has a color in COLORS, and in the phone app. */
export const WEEKLY_MINUTES_SQL = `select date_trunc('week', day::timestamp)::date as "Week",
  case when activity in ('walking', 'soccer', 'cycling', 'running', 'erging', 'strength')
    then activity when activity = 'treadmill' then 'running' else 'other' end as "Activity",
  round(sum(minutes)) as "Minutes", count(*) as "Workouts"
from reports.workouts group by 1, 2 order by 1, 2`;

/** The one with the most points first, so its chart isn't empty. */
export const QUESTIONS_SQL = 'select question from reports.links order by points desc, number';

export const DASHBOARDS: Dashboard[] = [
  {
    name: 'The year so far',
    about: 'Training, sleep, heart and weight over time.',
    parts: [
      {
        name: 'Workouts',
        about: 'Every workout in the archive.',
        sql: 'select count(*) as "Workouts" from reports.workouts',
        display: 'scalar',
        at: [0, 0, 6, 3],
      },
      {
        name: 'Nights with heart rate',
        about: 'Nights with at least an hour of heart rate. The sleep charts are made of these.',
        sql: 'select count(sleeping_bpm) as "Nights" from reports.nights',
        display: 'scalar',
        at: [6, 0, 6, 3],
      },
      {
        name: 'Hours worn a day, last 30 days',
        about: 'How long the watch measured your heart. Fewer hours make a day less certain.',
        sql: `select round(avg(hours_worn)::numeric, 1) as "Hours"
from reports.days where day > current_date - 30`,
        display: 'scalar',
        at: [12, 0, 6, 3],
      },
      {
        name: 'Data up to',
        about: 'The last minute of heart rate the reports know about. They refresh once an hour.',
        sql: `select to_char(max(minute_local), 'FMMon FMDD, FMHH12:MI AM') as "Data up to"
from reports.heart_rate_minutes`,
        display: 'scalar',
        at: [18, 0, 6, 3],
      },
      {
        name: 'Workout minutes each week',
        about: 'Climbing, golf and anything else rare is under "other".',
        sql: WEEKLY_MINUTES_SQL,
        display: 'bar',
        settings: {
          ...axes('Week', 'Minutes'),
          'graph.dimensions': ['Week', 'Activity'],
          'stackable.stack_type': 'stacked',
          series_settings: Object.fromEntries(
            Object.entries(COLORS).map(([name, color]) => [name, { color }]),
          ),
        },
        at: [0, 3, 24, 7],
      },
      {
        name: 'Heart rate while asleep',
        about: 'The average of each week. Lower usually means rested, or fitter over months.',
        sql: weekly('sleeping_bpm', 'Average bpm', 'Nights'),
        display: 'line',
        settings: line('Week', 'Average bpm'),
        at: [0, 10, 12, 6],
      },
      {
        name: 'Heart rate variability while asleep',
        about: 'The average of each week (RMSSD). Compare it only with your own.',
        sql: weekly('hrv_ms', 'Milliseconds', 'Nights'),
        display: 'line',
        settings: line('Week', 'Milliseconds'),
        at: [12, 10, 12, 6],
      },
      {
        name: 'Hours slept',
        about: 'The average of each week, without naps.',
        sql: weekly('slept_hours', 'Hours a night', 'Nights', 2),
        display: 'line',
        settings: line('Week', 'Hours a night'),
        at: [0, 16, 12, 6],
      },
      {
        name: 'Steps',
        about:
          'The average of each week. Before late November 2026 they are worked out from the watch and the phone, within a few percent.',
        sql: weekly('steps', 'Steps a day', 'Days', 0),
        display: 'line',
        settings: { ...line('Week', 'Steps a day'), 'graph.y_axis.unpin_from_zero': false },
        at: [12, 16, 12, 6],
      },
      {
        name: 'Resting heart rate',
        about: "Fitbit's own number for each day.",
        sql: `select day as "Day", resting_bpm as "Bpm" from reports.days
where resting_bpm is not null order by day`,
        display: 'line',
        settings: line('Day', 'Bpm'),
        at: [0, 22, 12, 6],
      },
      {
        name: 'Weight',
        about: 'The days you weighed yourself.',
        sql: `select day as "Day", round(weight_lb::numeric, 1) as "Pounds" from reports.days
where weight_lb is not null order by day`,
        display: 'scatter',
        settings: line('Day', 'Pounds'),
        at: [12, 22, 12, 6],
      },
    ],
  },
  {
    name: 'What goes with what',
    about: 'Which numbers move together, and how sure that is.',
    parts: [
      {
        text: `**How to read this.** Strength goes from -1 to 1, and 0 is no link. "From" and "To" are where the true value probably lies: if they are on both sides of 0, there may be nothing there. Under 30 points it doesn't guess.

A link doesn't say what causes what. With ten questions, the chance that at least one looks like a link by luck alone is about 40%.`,
        at: [0, 0, 24, 3],
      },
      {
        name: 'Links',
        about: 'The questions were picked before looking at the answers.',
        sql: `select question as "Question", points as "Points", verdict as "Verdict",
  round(strength::numeric, 2) as "Strength", round(low::numeric, 2) as "From",
  round(high::numeric, 2) as "To"
from reports.links order by number`,
        display: 'table',
        at: [0, 3, 24, 11],
      },
      {
        name: 'The points behind a link',
        about: 'Pick a question at the top. Each point is one workout or one night.',
        sql: `select x as "Across", y as "Up", day as "Day",
  x_name as "Across is", y_name as "Up is"
from reports.link_points where question = {{question}}`,
        display: 'scatter',
        settings: {
          ...axes('Across', 'Up'),
          'graph.x_axis.scale': 'linear',
          'graph.y_axis.unpin_from_zero': true,
          'graph.y_axis.title_text': '',
          series_settings: { Up: { color: BLUE } },
        },
        at: [0, 14, 16, 9],
        asksWhich: true,
      },
      {
        name: 'What the axes are',
        about: 'For the question picked at the top.',
        sql: `select x_name as "Across", y_name as "Up", points as "Points"
from reports.links where question = {{question}}`,
        display: 'table',
        at: [16, 14, 8, 4],
        asksWhich: true,
      },
      {
        name: 'The night after',
        about:
          'Compared with your own last 28 nights. The number after ± is how far off the average could easily be.',
        sql: `select activity as "The day was about", nights as "Nights",
  to_char(sleeping_bpm_vs_usual, 'FMS990.0') || coalesce(' ± ' || to_char(sleeping_bpm_margin, 'FM990.0'), '')
    as "Sleeping heart rate (bpm)", sleeping_bpm_verdict as "That is",
  to_char(hrv_vs_usual, 'FMS990.0') || coalesce(' ± ' || to_char(hrv_margin, 'FM990.0'), '')
    as "HRV (ms)", hrv_verdict as "And that is",
  round(slept_hours::numeric, 1) as "Hours slept"
from reports.nights_after order by nights desc`,
        display: 'table',
        at: [0, 23, 24, 9],
      },
      {
        name: 'Heart rate, by the day before',
        about: 'Whether soccer yesterday raises your heart rate today. Only groups of 5 or more.',
        sql: `select activity as "Workout", the_day_before as "The day before", workouts as "Workouts",
  round(avg_bpm::numeric) as "Average bpm", round(margin::numeric, 1) as "Give or take"
from reports.workouts_after where workouts >= 5 order by activity, workouts desc`,
        display: 'table',
        at: [0, 32, 24, 8],
      },
    ],
  },
  {
    name: 'Workouts',
    about: 'Each workout, the plan for it, and heart rate at the same speed.',
    parts: [
      {
        name: 'Latest workouts',
        about: 'Miles come from your log, or from the watch when you were on foot.',
        sql: `select day as "Day", activity as "Workout", round(minutes) as "Minutes",
  round(miles::numeric, 2) as "Miles", miles_from as "Miles from",
  round(avg_bpm::numeric) as "Average bpm", round(max_bpm::numeric) as "Highest bpm",
  round(effort::numeric, 1) as "Effort", round(slept_hours::numeric, 1) as "Slept before"
from reports.workouts order by started_local desc limit 50`,
        display: 'table',
        at: [0, 0, 24, 8],
      },
      {
        name: 'Heart rate in the last workout you logged',
        about: 'Minute by minute. Without a log yet, the last workout of any kind.',
        sql: `select m.minute as "Minute", round(m.bpm::numeric) as "Bpm"
from reports.workout_minutes m
where m.workout_id = (
  select w.workout_id from reports.workouts w where w.readings > 0
  order by exists (select 1 from reports.workout_blocks b where b.workout_id = w.workout_id) desc,
    w.started_local desc limit 1)
order by m.minute`,
        display: 'line',
        settings: {
          ...axes('Minute', 'Bpm', {
            series_settings: { Bpm: { color: BLUE, 'line.marker_enabled': false } },
            'graph.y_axis.unpin_from_zero': true,
          }),
          'graph.x_axis.title_text': 'Minute',
          'graph.x_axis.scale': 'linear',
        },
        at: [0, 8, 24, 7],
      },
      {
        name: 'Heart rate at the same speed',
        about:
          'Each block of 5 minutes or more, without its first 3. The same speed at a lower heart rate means you are getting fitter.',
        sql: `select day as "Day", activity as "Workout", round(mph::numeric, 1) as "Mph",
  to_char(make_interval(secs => seconds_per_500m), 'FMMI:SS') as "Split",
  round(minutes) as "Minutes", round(settled_bpm::numeric) as "Bpm", effort as "Effort"
from reports.workout_blocks
where kind = 'work' and minutes >= 5 and settled_bpm is not null
order by activity, round(mph::numeric, 1), day`,
        display: 'table',
        at: [0, 15, 12, 8],
      },
      {
        name: 'Planned and done',
        about: 'The plans you chose with "Use this plan".',
        sql: `select day as "Day", title as "Plan", planned_minutes as "Planned min",
  round(done_minutes) as "Done min", round(planned_miles::numeric, 2) as "Planned mi",
  round(done_miles::numeric, 2) as "Done mi", planned_hardest_effort as "Planned effort",
  hardest_effort as "Hardest effort"
from reports.plans where day <= current_date order by day desc`,
        display: 'table',
        at: [12, 15, 12, 8],
      },
    ],
  },
];
