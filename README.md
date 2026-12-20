# Vis Omega

A personal tracker for training and habits, with a TV screensaver that keeps score and
heckles you when you skip. *Vis* is Latin for "strength", and short for "visualization".

Early days: the phone and TV apps run, and the server is next.

| Part | What it does |
| --- | --- |
| [`phone/`](phone) | Android app (Kotlin, Compose). Reads workouts, heart rate, sleep and steps from Health Connect, and exports them as CSV. No internet permission. |
| [`tv/`](tv) | Android TV screensaver (Kotlin). An animated scene with generated insults. Warning: they swear. |
| [`docs/ideas.md`](docs/ideas.md) | Where this is going. |

## Build

Needs the Android SDK and JDK 17 or newer.

```sh
./gradlew :phone:assembleDebug :tv:assembleDebug :tv:testDebugUnitTest
```

Personal health data never belongs in this repository. Exports go in `data/`, which Git
ignores.
