import { create } from '@bufbuild/protobuf';
import type pg from 'pg';
import {
  type Chart,
  ChartKind,
  ChartSchema,
  type GetChartsResponse,
  GetChartsResponseSchema,
} from '../gen/visomega/v1/hub_pb.js';
import { WEEKLY_MINUTES_SQL } from './dashboards.ts';

type Drawing = { title: string; about: string; unit: string; counted: string; digits: number };
/** The weekly averages, by their column in reports.days. The hub fills them in, so no input gets here. */
const WEEKLY: Record<string, Drawing> = {
  sleeping_bpm: {
    title: 'Heart rate while asleep',
    about: 'The average of each week. Lower usually means rested, or fitter over months.',
    unit: 'bpm',
    counted: 'nights',
    digits: 1,
  },
  hrv_ms: {
    title: 'Heart rate variability while asleep',
    about: 'The average of each week (RMSSD). Compare it only with your own.',
    unit: 'ms',
    counted: 'nights',
    digits: 1,
  },
  resting_bpm: {
    title: 'Resting heart rate',
    about: "The average of each week, from your watch's own number for each day.",
    unit: 'bpm',
    counted: 'days',
    digits: 1,
  },
  slept_hours: {
    title: 'Hours slept',
    about: 'The average of each week, without naps.',
    unit: 'hours a night',
    counted: 'nights',
    digits: 2,
  },
  steps: {
    title: 'Steps',
    about: 'The average day of each week.',
    unit: 'steps a day',
    counted: 'days',
    digits: 0,
  },
};

/** The reports are empty for a minute after an update, until the hub has filled them. */
export class ChartsNotReady extends Error {}

const drawing = (kind: ChartKind, d: Drawing, series: Chart['series']): Chart =>
  create(ChartSchema, { kind, ...d, series });

/** What the phone draws, from the same tables as Metabase. It only reads. */
export async function readCharts(pool: pg.Pool): Promise<GetChartsResponse> {
  const client = await pool.connect();
  const rows = async <T extends pg.QueryResultRow>(sql: string) =>
    (await client.query<T>(sql)).rows;
  try {
    await client.query('begin transaction isolation level repeatable read, read only');
    // Compiling these queries takes longer than running them.
    await client.query("set local jit = off; set local statement_timeout = '30s'");

    const minutes = await rows<{
      Week: string;
      Activity: string;
      Minutes: number;
      Workouts: number;
    }>(WEEKLY_MINUTES_SQL);
    const columns = Object.keys(WEEKLY);
    const weeks = await rows<Record<string, string | number | null>>(
      `select week, ${columns
        .map((c) => `avg(${c})::float8 as ${c}, count(${c})::int as ${c}_count`)
        .join(', ')}
       from reports.days group by week order by week`,
    );
    const weights = await rows<{ day: string; lb: number }>(
      `select day, weight_lb::float8 as lb from reports.days
       where weight_lb is not null order by day`,
    );
    const links = await rows<{
      question: string;
      x_name: string;
      y_name: string;
      points: number;
      verdict: string;
      strength: number | null;
      low: number | null;
      high: number | null;
    }>('select * from reports.links order by points desc, number');
    const points = await rows<{ question: string; day: string; x: number; y: number }>(
      'select question, day, x::float8, y::float8 from reports.link_points order by day',
    );
    const [latest] = await rows<{ up_to: string | null }>(
      `select to_char(max(minute_local), 'FMMon FMDD, FMHH12:MI AM') as up_to
       from reports.heart_rate_minutes`,
    );
    await client.query('commit');

    const activities = [...new Set(minutes.map((m) => m.Activity))];
    const charts = [
      drawing(
        ChartKind.BARS,
        {
          title: 'Workout minutes each week',
          about: 'Climbing, golf and anything else rare is under "other".',
          unit: 'min',
          counted: 'workouts',
          digits: 0,
        },
        create(ChartSchema, {
          series: activities.map((name) => ({
            name,
            points: minutes
              .filter((m) => m.Activity === name)
              .map((m) => ({ day: m.Week, value: Number(m.Minutes), count: Number(m.Workouts) })),
          })),
        }).series,
      ),
      ...Object.entries(WEEKLY).map(([column, d]) =>
        drawing(
          ChartKind.LINE,
          d,
          create(ChartSchema, {
            series: [
              {
                points: weeks
                  .filter((w) => w[column] !== null)
                  .map((w) => ({
                    day: String(w.week),
                    value: Number(w[column]),
                    count: Number(w[`${column}_count`]),
                  })),
              },
            ],
          }).series,
        ),
      ),
      drawing(
        ChartKind.DOTS,
        {
          title: 'Weight',
          about: 'The days you weighed yourself.',
          unit: 'lb',
          counted: '',
          digits: 1,
        },
        create(ChartSchema, {
          series: [{ points: weights.map((w) => ({ day: w.day, value: w.lb, count: 1 })) }],
        }).series,
      ),
    ];
    return create(GetChartsResponseSchema, {
      charts: charts.filter((c) => c.series.some((s) => s.points.length > 0)),
      links: links.map((l) => ({
        question: l.question,
        xName: l.x_name,
        yName: l.y_name,
        verdict: l.verdict,
        count: l.points,
        ...(l.strength !== null && l.low !== null && l.high !== null
          ? { range: { strength: l.strength, low: l.low, high: l.high } }
          : {}),
        points: points
          .filter((p) => p.question === l.question)
          .map(({ day, x, y }) => ({ day, x, y })),
      })),
      upTo: latest?.up_to ?? '',
    });
  } catch (error) {
    await client.query('rollback');
    // "has not been populated"
    if ((error as pg.DatabaseError).code === '55000') {
      throw new ChartsNotReady('The charts are being worked out. Try again in a minute.');
    }
    throw error;
  } finally {
    client.release();
  }
}
