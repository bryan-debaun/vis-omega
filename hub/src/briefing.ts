import type { SourceId, Strength } from './evidence.ts';
import type { Step, StepKind } from './workouts.ts';

export type Sport = 'run' | 'erg' | 'ride' | 'soccer';
/** A block to do. No meters means go by feel, or stand still in a rest. No effort means any. */
export type PlanStep = {
  kind: StepKind;
  seconds: number;
  meters: number;
  effortFrom: number;
  effortTo: number;
  strokeRate: number;
  cue: string;
};
/** [minutes] is the length it was asked for; the steps can add up to less. */
export type Plan = { title: string; minutes: number; steps: PlanStep[] };
/** Advice. Without sources, it comes from the person's own log or plain sense, and says so. */
export type Tip = { topic: string; text: string; evidence?: Strength; sources: SourceId[] };
/** What was done before in one sport. [logged] is the steps of each workout, newest first. */
export type History = { logged: Step[][]; distances: { meters: number; days: number }[] };

/** Up to here a person can still talk in full sentences. */
const EASY = 4;
/** From here on, a workout counts as a hard one. */
const HARD = 6;
const MPH = 0.44704;
const WALK = 3 * MPH;
/** The slowest speed at which 1% of incline was tested, and made no difference. */
const INCLINE_MATTERS_ABOVE = 3.34;
const WARM_UP = 300;
const COOL_DOWN = 300;
/** A block shorter than this says little about how a speed feels over a workout. */
const TELLING_SECONDS = 300;

const total = (steps: { seconds: number }[]) => steps.reduce((sum, s) => sum + s.seconds, 0);
const distance = (steps: { meters: number }[]) => steps.reduce((sum, s) => sum + s.meters, 0);
const speed = (s: { seconds: number; meters: number }) => s.meters / s.seconds;
const work = (steps: Step[]) => steps.filter((s) => s.kind === 'work' && s.meters > 0);

/** "9:30", as the erg's monitor shows it. */
const clock = (seconds: number) =>
  `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;

/** The numbers a treadmill or an erg can be set to: tenths of a mile an hour, and whole splits. */
const treadmill = (metersPerSecond: number) =>
  (Math.round((metersPerSecond / MPH) * 10) / 10) * MPH;
const erg = (metersPerSecond: number) => 500 / Math.round(500 / metersPerSecond);

/**
 * The fastest speed that has felt easy, in meters a second. Pieces that get quicker count halfway
 * between their average and the last one, because nobody could hold the last one all along. Without an
 * easy one, a little below what was done last. 0 when nothing was logged.
 */
export function easySpeed({ logged }: History): number {
  const telling = logged.map((steps) => work(steps).filter((s) => s.seconds >= TELLING_SECONDS));
  const blocks = telling.flat();
  const easy = telling
    .map((steps) => steps.filter((s) => s.effort > 0 && s.effort <= EASY))
    .filter((steps) => steps.length > 0)
    .map((steps) => (distance(steps) / total(steps) + Math.max(...steps.map(speed))) / 2);
  if (easy.length > 0) return Math.max(...easy);
  const hard = blocks.filter((s) => s.effort > EASY).map(speed);
  if (hard.length > 0) return Math.min(...hard) * 0.95;
  const last = logged.map(work).find((steps) => steps.length > 0);
  return last ? (distance(last) / total(last)) * 0.9 : 0;
}

/** How hard the last workout got, from 1 to 10. 0 when nobody said, which is not the same as easy. */
const lastEffort = ({ logged }: History) => Math.max(0, ...(logged[0] ?? []).map((s) => s.effort));

/** Whether there is room for something harder. Only when the last one is known to have been easy. */
const roomForMore = (history: History) => {
  const effort = lastEffort(history);
  return effort > 0 && effort < HARD;
};

/** 10% past the longest of the last 30 days. 0 without one. */
export const mostMeters = ({ distances }: History): number =>
  Math.max(0, ...distances.filter((d) => d.days <= 30).map((d) => d.meters)) * 1.1;

/** The one in the middle, so a single long ride doesn't set the bar. 0 without any. */
export function usualMeters({ distances }: History): number {
  const sorted = distances.map((d) => d.meters).sort((a, b) => a - b);
  return sorted[Math.floor(sorted.length / 2)] ?? 0;
}

function block(kind: StepKind, seconds: number, rest: Partial<PlanStep> = {}): PlanStep {
  return { kind, seconds, meters: 0, effortFrom: 0, effortTo: 0, strokeRate: 0, cue: '', ...rest };
}

function planRun(minutes: number, history: History): Omit<Plan, 'minutes'> {
  const easy = treadmill(easySpeed(history));
  const warmUp = block('warm_up', WARM_UP, { meters: WALK * WARM_UP, effortFrom: 1, effortTo: 2 });
  const coolDown = block('cool_down', COOL_DOWN, { ...warmUp, kind: 'cool_down' });
  let seconds = minutes * 60 - WARM_UP - COOL_DOWN;
  const most = mostMeters(history);
  const around = distance([warmUp, coolDown]);
  // Whole minutes, and never so short that it isn't a run.
  while (most > 0 && seconds > 600 && around + easy * seconds > most) seconds -= 60;

  const steady = (length: number) =>
    block('work', length, {
      meters: easy * length,
      effortFrom: 3,
      effortTo: EASY,
      cue: easy > 0 ? 'Settle in, and keep it relaxed.' : 'Pick a speed at which you could chat.',
    });
  const finish = Math.max(300, Math.min(480, Math.floor(seconds / 240) * 60));
  if (easy > 0 && roomForMore(history) && seconds >= 1200) {
    const quicker = treadmill(Math.max(easy * 1.08, easy + 0.3 * MPH));
    const faster = block('work', finish, {
      meters: quicker * finish,
      effortFrom: 5,
      effortTo: HARD,
      cue: 'Quicker, but still in control. You should not have to hang on.',
    });
    const steps = [warmUp, steady(seconds - finish), faster, coolDown];
    if (most > 0 && distance(steps) > most) steps[1] = steady(seconds - finish - 60);
    return { title: 'Easy run with a quicker finish', steps };
  }
  return { title: 'Easy run', steps: [warmUp, steady(seconds), coolDown] };
}

/**
 * Guesses from an all-out 2k split, in seconds. Concept2 counts from a 5k split, and a 5k is taken
 * to be 6.6 seconds slower than a 2k: 5 for every doubling, a rule of thumb without research.
 */
const FROM_2K = { easy: 6.6 + 20, threshold: 6.6 + 8 };

/**
 * Seconds to add to the target split in each quarter: hold back for half, get under it in the third,
 * and finish strongest. It averages the target.
 */
const QUARTERS = [2, 2, -1, -3];

/** The split of each piece, in whole seconds, around [target]. */
export function pieceSplits(count: number, target: number): number[] {
  const added = Array.from({ length: count }, (_, i) => {
    return QUARTERS[Math.floor(((i + 0.5) / count) * QUARTERS.length)] ?? 0;
  });
  const middle = added.reduce((sum, s) => sum + s, 0) / count;
  return added.map((s) => Math.round(target + s - middle));
}

function planErg(minutes: number, history: History, ergSplit: number | null) {
  const guess = (slower: number) => (ergSplit ? 500 / (ergSplit + slower) : 0);
  const known = easySpeed(history);
  const easy = known || guess(FROM_2K.easy);
  const paced = (metersPerSecond: number, seconds: number) =>
    metersPerSecond > 0 ? erg(metersPerSecond) * seconds : 0;
  const slow = (kind: 'warm_up' | 'cool_down', seconds: number) =>
    block(kind, seconds, {
      meters: paced(easy * 0.92, seconds),
      effortFrom: 1,
      effortTo: 2,
      strokeRate: 18,
    });
  /** Around [metersPerSecond], or by feel when it is 0. */
  const pieces = (
    count: number,
    seconds: number,
    rest: number,
    metersPerSecond: number,
    piece: Partial<PlanStep>,
  ) => {
    const splits = metersPerSecond > 0 ? pieceSplits(count, Math.round(500 / metersPerSecond)) : [];
    return Array.from({ length: count * 2 - 1 }, (_, i) => {
      if (i % 2 === 1) return block('rest', rest, { cue: 'Stand up and move your back.' });
      const split = splits[i / 2];
      return block('work', seconds, { ...piece, meters: split ? (500 * seconds) / split : 0 });
    });
  };
  const between = minutes * 60 - WARM_UP - COOL_DOWN;

  if (easy > 0 && roomForMore(history)) {
    const count = Math.max(2, Math.floor((between + 120) / 420));
    const quicker = Math.max(easy * 1.05, guess(FROM_2K.threshold));
    const steps = pieces(count, 300, 120, quicker, {
      effortFrom: HARD,
      effortTo: 7,
      strokeRate: 24,
      cue: 'If the last one gets away from you, the first was too fast.',
    });
    return {
      title: `${count} quicker pieces on the erg`,
      steps: [slow('warm_up', WARM_UP), ...steps, slow('cool_down', COOL_DOWN)],
    };
  }
  const count = Math.max(2, Math.round(between / 660));
  // Half minutes, because odd seconds are hard to set on the monitor.
  const seconds = Math.floor((between - (count - 1) * 60) / count / 30) * 30;
  const steps = pieces(count, seconds, 60, easy, {
    effortFrom: 3,
    effortTo: EASY,
    strokeRate: 20,
    cue: 'Long, strong strokes with a slow slide.',
  });
  return {
    title: 'Easy erg in pieces',
    steps: [slow('warm_up', WARM_UP), ...steps, slow('cool_down', COOL_DOWN)],
  };
}

/** The length to plan when none was asked for. */
export function usualMinutes(sport: Sport, minutes: number, history: History): number {
  if (sport === 'ride') return 120;
  if (sport === 'soccer') return 20;
  // Long erg sessions are the ones linked to back pain, so the first one starts short.
  return sport === 'erg' && history.logged.length === 0 ? Math.min(minutes, 30) : minutes;
}

export function plan(
  sport: Sport,
  minutes: number,
  history: History,
  ergSplit: number | null,
): Plan {
  switch (sport) {
    case 'run':
      return { minutes, ...planRun(minutes, history) };
    case 'erg':
      return { minutes, ...planErg(minutes, history, ergSplit) };
    case 'ride':
      return {
        title: 'Easy ride',
        minutes,
        steps: [
          block('work', minutes * 60, {
            effortFrom: 3,
            effortTo: EASY,
            cue: 'Start easier than you want to, and shift before the hill does it for you.',
          }),
        ],
      };
    case 'soccer':
      return {
        title: 'Soccer warm-up',
        minutes,
        steps: [
          block('warm_up', 480, { cue: 'Jog, with hip circles, side shuffles and quick stops.' }),
          block('warm_up', 600, {
            cue: 'Planks, side planks, hamstring lowers, single-leg balance, squats and jumps.',
          }),
          block('warm_up', 120, {
            cue: 'Fast runs across the field, bounding, and plant and cut.',
          }),
        ],
      };
  }
}

/** How to do a plan, what to expect of it, and why. */
export function tips(
  sport: Sport,
  { steps, minutes }: Plan,
  history: History,
  ergSplit: number | null,
): Tip[] {
  const known = easySpeed(history) > 0;
  const hard = steps.some((s) => s.effortTo >= HARD);
  const found: Tip[] = [];
  const add = (topic: string, text: string, evidence?: Strength, sources: SourceId[] = []) =>
    found.push({ topic, text, ...(evidence && { evidence }), sources });

  if (sport === 'soccer') {
    add(
      'Warm-up',
      'This is the FIFA 11+. Teams that did all 20 minutes at least twice a week had about a third fewer injuries. The studies don’t say what less does, but it is a sound warm-up either way.',
      'strong',
      ['soccerWarmUp', 'soccerRoutine'],
    );
    add('Expect', 'A game is a hard workout, so keep the ones around it easy.');
  } else {
    add(
      'Effort',
      hard
        ? 'In the easy parts you can speak in full sentences. In the quicker ones, only a few words at a time. If it gets harder than that, slow down, whatever the plan says.'
        : 'Keep it at 3 or 4 out of 10, where you can speak in full sentences. If you can’t, slow down, whatever the plan says.',
      'some',
      ['talkTest', 'perceivedEffort'],
    );
  }
  if (sport === 'run') {
    add(
      'Breathing',
      hard
        ? 'Slow and deep on the easy part, through your nose if that is comfortable. In the quicker part, use your mouth and push the air out.'
        : 'Slow and deep, from your belly, and through your nose if that is comfortable. When it stops being comfortable, use your mouth.',
      'thin',
      ['runBreathing'],
    );
    add(
      'Pacing',
      'Hold one speed in each part. If the effort says otherwise, change it: no fixed pattern has been shown to beat your own judgment.',
      'some',
      ['pacing'],
    );
    const fastest = Math.max(...steps.map(speed));
    if (fastest > 0 && fastest < INCLINE_MATTERS_ABOVE) {
      add(
        'Incline',
        'On a treadmill, leave it flat. The 1% you may have heard of only makes up for the wind at faster speeds.',
        'some',
        ['incline'],
      );
    }
    if (mostMeters(history) > 0) {
      const shorter = total(steps) < minutes * 60;
      add(
        'Distance',
        `Injuries are more common after a run much longer than your recent ones.${shorter ? ' So this is shorter than you asked for.' : ''}`,
        'some',
        ['runSpike'],
      );
    }
  }
  if (sport === 'erg') {
    const pieces = steps.filter((s) => s.kind === 'work');
    const piece = pieces[0];
    if (piece && piece.meters > 0) {
      const clockSplit = (of: PlanStep[]) => clock(Math.round((500 * total(of)) / distance(of)));
      const last = hard
        ? 'and finish with the strongest one.'
        : 'and make the last one the quickest, but still easy.';
      add(
        'Target split',
        `Aim to average ${clockSplit(pieces)}: ${pieces.map((s) => clockSplit([s])).join(', ')}. Hold back for the first half, then get under the average, ${last} Rate each piece afterward, and your next target follows from that.`,
        'some',
        ['ergPacing', 'medalPacing', 'pacing'],
      );
    }
    if (!known && ergSplit) {
      add(
        'Splits',
        'These are a starting guess from your 2k. Trust the effort more than the number. Once you have logged a piece with its effort, your own splits take over.',
        'thin',
        ['ergZones'],
      );
    }
    add(
      'Breathing',
      'Whatever feels natural. Once a stroke when it is easy and twice when it is hard are both common, and breathing out on the drive has not been shown to help.',
      'thin',
      ['ergBreathingTest', 'ergBreathingHabit'],
    );
    add(
      'Connect by Bluetooth',
      'Phone: press Connect on the PM5, then connect to it in ErgData. Watch: open Connected Fitness and tap Connect, then choose Connect Heart Rate on the PM5 and pick your watch. Do this before the warm-up.',
    );
    const rest = steps.find((s) => s.kind === 'rest');
    if (piece && rest) {
      const count = pieces.length;
      add(
        'On the monitor',
        `After the warm-up, choose Select Workout, New Workout, then Intervals: Time. Set ${clock(piece.seconds)} of work and ${clock(rest.seconds)} of rest, and row ${count} of them.`,
      );
    }
    add(
      'Your back',
      'The rests are for your back. Long erg sessions are linked to back pain in rowers, so stand up in each one, and stop if your back hurts or your stroke falls apart.',
      'some',
      ['ergBack'],
    );
  }
  if (sport === 'ride') {
    add('How far', 'Turn around at half of what you feel up to today, while it still feels easy.');
    if (minutes > 60) {
      add(
        'Food',
        'Bring carbohydrate: 30 to 60 g an hour, such as a banana or a bottle of sports drink. On an easy ride the low end is plenty.',
        'strong',
        ['carbs'],
      );
    }
    add('Water', 'Drink when you are thirsty. There is no need to force it.', 'some', ['drinking']);
  }
  if (sport === 'run' || sport === 'erg') {
    add(
      'Warm-up',
      'Don’t skip the first five minutes. Warming up usually helps, and hardly ever hurts.',
      'some',
      ['warmUp'],
    );
    add('Expect', expectation(known, hard));
    add('Why this one', reason(hard, history), 'some', ['mostlyEasy', 'easyRecreational']);
  }
  add(
    'Stop if',
    'You get chest pain, feel faint, or something hurts sharply. Get chest pain checked.',
  );
  return found;
}

function expectation(known: boolean, hard: boolean): string {
  if (!known) {
    return 'This one is for finding your easy pace. Rate each block afterward, and the next plan will be yours.';
  }
  return hard
    ? 'The end should feel like work, but you should finish knowing you could have done a little more.'
    : 'It should feel almost too easy at first. Finish feeling you could do more.';
}

function reason(hard: boolean, history: History): string {
  if (hard) {
    return 'Your last one was easy, so there is room for some harder work. Most of your week should still be easy.';
  }
  if (lastEffort(history) >= HARD) {
    return 'Your last one got hard, so this one is easy. Most of your week should be.';
  }
  return history.logged.length > 0
    ? 'You didn’t rate your last one, so this one is easy to be safe. Most of your week should be.'
    : 'Most of your week should be easy, so that the hard days can be hard.';
}
