# Ideas

Things to build toward, in no fixed order. Lines marked **Bryan** are Bryan's own asks.
Everything else is a suggestion and can change.

## Track anything, not just fitness

**Bryan:** the app should be extensible, so new things to track can be added. The first two
beyond fitness are learning a language and practicing music.

Suggested approach: a tracker is data, not code. Adding one means filling in a definition,
with no new screen or database table.

| Field | Language | Music | Pushups |
| --- | --- | --- | --- |
| Measures | words learned, minutes | minutes practiced | reps |
| Rhythm | once a day | to decide | to decide |
| Better is | higher | higher | higher |
| Group | Mind | Mind | Strength |
| Levels | by words learned | none yet | none yet |
| Insults | language pack | music pack | fitness pack |

- The rhythm ("did I do it today?") is separate from the total ("how far have I come?").
  Language needs both.
- "Mind" would be a sixth group beside Engine, Strength, Volume, Recovery, and Body and
  fuel, so any ring or profile drawing must not assume five.

## Language

- **Bryan:** study once a day.
- **Bryan:** a sarcastic school-grade level based on the number of words learned, such as
  "you're at a first-grade level".
- Native first graders know thousands of words, so an honest scale starts well below first
  grade: newborn, toddler, preschooler, kindergartner, first grader. Look up real vocabulary
  sizes before setting the cutoffs.

- **Bryan:** the language is Italian, with a few college semesters behind it. Using Duolingo
  now, planning to move to Rosetta Stone in 2027. Duolingo shows roughly 13,000 words.
- **Bryan:** track whatever other language metrics make sense. Candidates: minutes studied,
  days studied per week, minutes by skill (listening, speaking, reading, writing), real
  conversations, and a level check every few months (A1 to C2).
- Store which app a word count came from. Two apps will not count words the same way, so
  switching must start a new line on the chart, not look like a sudden loss or gain.
- 13,000 may count word forms (parlo, parli, parla) separately. Check before using it for a
  grade level.

## Music

- **Bryan:** track practice.
- **Bryan:** insults that compare days off with the greats, such as "I'm sure Louis
  Armstrong took this many days off."

- **Bryan:** more lines in the Armstrong style, with different famous musicians.

## Insults

Each tracker brings its own pack, and lines can use real numbers: days off, words learned,
current level, the goal that was missed.

- "{days} days off. I'm sure Louis Armstrong took this many days off." (**Bryan**)
- "{words} words. Congratulations, you can now argue with a toddler and lose."
- "No studying today? Your vocabulary and your excuses are now the same size."
- "Your instrument called. It's seeing other people."

Lines that name a real person should be obvious jokes, never invented quotes or facts.

## Serving it to every device

**Bryan:** put as much of this as makes sense in a server the app can call quickly, with gRPC
if it fits.

Suggested split, on the Mac mini hub:

- The hub owns the trackers, the entries and the insult packs, so a new line or tracker shows
  up on every device without reinstalling anything.
- Phone and TV talk to it over gRPC: `LogEntry` to record something, `WatchToday` as a
  stream that pushes changes, `GetHistory` for charts. Browsers use the same contract
  through ConnectRPC.
- The hub picks the insult, so it can use real numbers and avoid repeats across both TVs.
- Each TV keeps the last summary and a few spare lines, so it still works if the hub is off.

## Workouts

- **Bryan:** guided workouts made for Bryan's own goals and fitness, sent to the watch. The first watch
  app only guides, next to the usual workout app. In the long run it should plan workouts, record as much
  as it can, and send that to the hub. Steps toward it:
  1. Send back when each block really began and ended, to fill in the log.
  2. Rate the effort on the watch, right after a block.
  3. Record the workout itself, with heart rate. A watch records one at a time, so this replaces the usual
     app. It needs to be at least as reliable first.
- Splits by time or by distance work for treadmill speeds typed in by hand. Outdoor runs could get
  them too, from the distance the watch records minute by minute.
- **Bryan:** search for exercises, especially calisthenics beyond push-ups, sit-ups, pull-ups and
  dips: by name, by group (core > abdominals > obliques, with groups of our own), or by describing one.
- A workout is a list of steps, each with an end (time or distance) and optional targets (pace, stroke
  rate, heart rate). What was planned and what was done use the same steps, so they can be compared.
- Plans before a workout work on the phone and the watch, from rules and the log. Next: a reminder at a
  set time.
- **Bryan:** train a model on this data. Not before there is enough of it. `live_workout_plans` keeps
  what was expected and `live_workout_steps` what happened, so a first model could guess how hard a
  planned workout will feel. It has to beat a simple guess, such as "the same as last time", to be kept.
- Tests to run first: [Concept2](runbooks/concept2.md) and
  [Google Health API](runbooks/google-health-api.md).
