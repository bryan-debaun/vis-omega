# Vis Omega

A personal tracker for training and habits, with a TV screensaver that keeps score and
heckles you when you skip. *Vis* is Latin for "strength", and short for "visualization".

Early days: the phone app talks to the hub. The TV app runs on its own, and isn't connected yet.

| Part | What it does |
| --- | --- |
| [`hub/`](hub) | The server (TypeScript, ConnectRPC, Postgres). Keeps every tracker and entry, streams today's status, and picks the insults. |
| [`proto/`](proto/visomega/v1/hub.proto) | The contract between the hub and every device. |
| [`phone/`](phone) | Android app (Kotlin, Compose). Shows today's status live from the hub, logs anything by hand, and sends workouts, sleep, weight, steps, resting heart rate and HRV from Health Connect to the hub about every 15 minutes on Wi-Fi. |
| [`tv/`](tv) | Android TV screensaver (Kotlin). An animated scene with generated insults. Warning: they swear. |
| [`docs/ideas.md`](docs/ideas.md) | Where this is going. |

Personal health data never belongs in this repository. Exports go in `data/`, which Git
ignores, and entries live in the hub's database.

## Run the hub

Needs Docker.

1. Copy `.env.example` to `.env` and fill in the password and token.
2. Run `docker compose up -d --build --wait`.

For an always-on Mac, including sleep settings and backups, follow the
[Mac mini runbook](docs/runbooks/mac-mini.md).

Port 8080 serves browsers and other HTTP/1.1 clients, and 8081 serves standard gRPC. Both
need the token. Connections are not encrypted, so keep the hub on a home network.

**`docker compose down -v` deletes every entry.** Without `-v`, they are kept. To make a backup:

```sh
docker compose exec -T db pg_dump -U hub hub > backup.sql
```

## Add a tracker or an insult

Edit [`trackers.json`](hub/config/trackers.json) or [`quips.json`](hub/config/quips.json)
and save. The running hub checks them every couple of seconds and applies a change at once,
with no restart; screens showing today's status update straight away. If something in them
is wrong, the hub keeps the last good version and says what in its log
(`docker compose logs --tail 20 hub`). At startup, a mistake stops the hub instead.

- `everyDays` is how often it should happen: 1 is daily, 7 is weekly.
- `kind` is `sum` if entries add up over a day, or `latest` if the newest one is the value.
- Insults can use `{days}`, `{tracker}` and any of the tracker's metric ids. Mark the ones
  that swear, so they can be left out.

## Work on it

The hub needs Node 24, pnpm and Docker. From `hub/`:

```sh
pnpm install && pnpm gen
pnpm lint && pnpm typecheck && pnpm test
```

The apps need the Android SDK and JDK 17 or newer:

```sh
./gradlew :phone:assembleDebug :tv:assembleDebug :phone:testDebugUnitTest :tv:testDebugUnitTest
```

The phone app is generated from the same [`hub.proto`](proto/visomega/v1/hub.proto) as the hub,
so a change there shows up as a compile error in whichever side wasn't updated.

## Put the phone app on a phone

Needs Android 14 or newer, on the same network as the hub.

1. Turn on Developer options and **Wireless debugging**, then pair with
   `adb pair IP:PORT CODE` (from **Pair device with pairing code**).
2. `adb install -r phone/build/outputs/apk/debug/phone-debug.apk`
3. Open the app, enter the hub's address (`http://MAC_IP:8080`) and the `HUB_TOKEN` from `.env`,
   and tap **Connect**. Then tap **Allow Health Connect**.

To update, build and run step 2 again. Entries, settings and permissions are kept. Builds are signed with `~/.android/debug.keystore`; a build signed with a
different key can't update the app, so keep that file with your backups.
