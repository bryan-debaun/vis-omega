import { describe, expect, it } from 'vitest';
import { Exercises, loadExercises, type Own } from '../src/exercises.ts';

const list = loadExercises();
const names = (query: string, options = {}) =>
  list.find(query, { bodyweight: true, ...options }).map((e) => e.name);

describe('the list', () => {
  it('says where every exercise is from', () => {
    for (const { id, name, source, steps } of list.all) {
      expect(source.license, id).not.toBe('');
      expect(source.licenseUrl, id).toMatch(/^https:/);
      // The Creative Commons licenses ask for a name.
      if (source.license.startsWith('CC-BY')) expect(source.author, id).not.toBe('');
      if (list.get(id)?.picked) expect(steps.length, name).toBeGreaterThan(0);
    }
  });

  it('has no addresses or links in it', () => {
    const text = JSON.stringify(list.all.map((e) => [e.name, e.steps, e.source.author]));
    expect(text).not.toMatch(/[\w.]+@[\w.]+|https?:/);
  });

  it('puts the obliques in the abdominals, in the core', () => {
    expect(list.path('obliques').map((g) => g.name)).toEqual(['Core', 'Abdominals', 'Obliques']);
    const core = names('', { group: 'core', limit: 500 });
    expect(core).toEqual(expect.arrayContaining(['Side Plank', 'Crunch', 'Superman']));
    expect(names('', { group: 'obliques', limit: 500 })).not.toContain('Crunch');
  });

  it('counts holds in seconds, and push-ups with the others', () => {
    expect(list.get('free/Plank')?.metricId).toBe('hold');
    expect(list.get('free/Pushups')?.metricId).toBe('pushups');
    expect(list.get('own/toes-to-bar')?.metricId).toBe('reps');
  });

  it('refuses a mistake in own.json', () => {
    const own: Own = { groups: [], same: {}, means: {}, edits: {}, exercises: [] };
    const one = { id: 'own/a', name: 'A', steps: [] };
    expect(() => new Exercises([], { ...own, edits: { nope: {} } })).toThrow(/"nope"/);
    expect(() => new Exercises([], { ...own, exercises: [one, one] })).toThrow(/twice/);
    expect(() => new Exercises([], { ...own, exercises: [{ ...one, main: ['x'] }] })).toThrow(
      /"x"/,
    );
  });
});

describe('search', () => {
  it.each([
    ['push up', 'Push-Up'],
    ['pullups', 'Pull-Up'],
    ['side plank', 'Side Plank'],
    ['squats', 'Bodyweight Squat'],
    ['australian pull ups', 'Inverted Row'],
    ['deadbug', 'Dead Bug'],
    ['v ups', 'V-Up'],
    ['mountan climbers', 'Mountain Climbers'], // A typo.
    ['holl', 'Hollow Hold'], // Half typed.
  ])('finds "%s" by name', (query, name) => {
    expect(names(query)[0]).toBe(name);
  });

  it.each([
    ['lean against a wall like you are sitting in a chair', 'Wall Sit'],
    ['on hands and knees reach opposite arm and leg', 'Bird Dog'],
    ['squat on one leg with the other leg straight out in front', 'Pistol Squat'],
    ['lie face down and lift arms and legs off the ground', 'Superman'],
    ['upside down push ups against the wall', 'Handstand Push-Up'],
    ['running in place in push up position', 'Mountain Climbers'],
    ['kneeling, lower my body forward using my hamstrings', 'Nordic Curl'],
    ['hang from a bar and lift your legs', 'Hanging Leg Raise'],
    ['lunge but stepping backwards', 'Reverse Lunge'],
    ['holding my chin above the bar as long as I can', 'Top Pull-Up Hold'],
    ['hold my body straight sideways on my forearm', 'Side Plank'],
  ])('finds "%s"', (query, name) => {
    expect(names(query).slice(0, 3)).toContain(name);
  });

  it('keeps weights out unless they are wanted', () => {
    expect(names('deadlift').some((n) => n.includes('Barbell'))).toBe(false);
    expect(names('barbell deadlift', { bodyweight: false })[0]).toBe('Barbell Deadlift');
  });

  it('finds nothing for nonsense', () => {
    expect(names('qwertyuiop')).toEqual([]);
    expect(names('the one where you')).toEqual([]);
  });
});
