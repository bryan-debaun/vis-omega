# Vis Omega

A personal tracker for training and habits, with a TV screensaver that keeps score and
heckles you when you skip. *Vis* is Latin for "strength", and short for "visualization".

Early days: the phone and TV apps both talk to the hub. The phone can also estimate calories from a photo.

| Part | What it does |
| --- | --- |
| [`hub/`](hub) | The server (TypeScript, ConnectRPC, Postgres). Keeps every tracker and entry, streams today's status, and picks the insults. |
| [`proto/`](proto/visomega/v1/hub.proto) | The contract between the hub and every device. |
| [`phone/`](phone) | Android app (Kotlin, Compose). Shows today's status live from the hub, logs anything by hand, and sends workouts, sleep, weight, steps, resting heart rate and HRV from Health Connect to the hub: about every 15 minutes on Wi-Fi while the phone is in use, when the app opens, and between 9 and 10 PM even if the phone is asleep, once you tap **Allow syncing while asleep** in the app. |
| [`tv/`](tv) | Android TV screensaver (Kotlin). The Ω card: an Ω that beats at your resting heart rate, wedges and sports-card ratings for each group, how you compare with people like you, and the hub's insults. Live while it's on screen; the last card it got if the hub is off. Warning: the insults swear. |
| [`watch/`](watch) | Wear OS app (Kotlin, Compose). Gets today's plan from the phone, counts its blocks down, and buzzes when one ends. |
| [`client/`](client) | What the apps share: the hub client, generated from `proto/`, and the words for plans. |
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
need the token. The hub itself doesn't encrypt connections, so never open these ports to the
internet.

To use the phone away from home, put the hub on a [Tailscale](https://tailscale.com) network,
which gives it an `https` address that only your own devices can reach. The phone then doesn't
have to be on the hub's network. See
[Reach the hub from anywhere](docs/runbooks/mac-mini.md#8-reach-the-hub-from-anywhere).

**`docker compose down -v` deletes every entry.** Without `-v`, they are kept. To back it up
every night on a Mac, run `scripts/install-backup.sh`; see the
[runbook](docs/runbooks/mac-mini.md#back-up).

## Add a tracker or an insult

Edit [`trackers.json`](hub/config/trackers.json) or [`quips.json`](hub/config/quips.json)
and save. The running hub checks them every couple of seconds and applies a change at once,
with no restart; screens showing today's status update straight away. If something in them
is wrong, the hub keeps the last good version and says what in its log
(`docker compose logs --tail 20 hub`). At startup, a mistake stops the hub instead.

- `everyDays` is how often it should happen: 1 is daily, 7 is weekly.
- Something you do every day without logging it goes in `HUB_DAILY` in `.env`, such as
  `HUB_DAILY=water.volume=100`. It counts as done each day and in the ratings, but no entry is
  stored. Logging that tracker by hand replaces the amount for that day. In the reports it counts from
  the day you set it. Run `docker compose up -d hub` after changing it.
- `hidden: true` keeps a tracker off the phone and the TV, and still counts it. Food and caffeine are
  hidden, because they are the same every day and `HUB_DAILY` has them. Take it off to log food again.
- `activities` lists the kinds of workout to pick from when logging. Synced workouts bring their own
  kind, which may be one the list does not have. A run logged by hand and also synced from a watch
  counts twice, so log only what the watch missed. Two apps recording the same workout, such as the watch
  and ErgData, count once: see `013_merged_workouts.sql`.
- The least a day should add up to goes in `HUB_TARGETS` in `.env`, such as
  `HUB_TARGETS=food.protein=100`. The days that reach it are scored with that tracker's group.
- `optional: true` means a tracker is never due or overdue, and is left out of the ratings. Add
  `rated: true` to score it anyway, without nagging.
- `sets: true` on a metric logs it as sets and reps. Every set is its own entry.
- `kind` is `sum` if entries add up over a day, or `latest` if the newest one is the value.
- Insults can use `{days}`, `{tracker}` and any of the tracker's metric ids. Mark the ones
  that swear, so they can be left out.

## Study feed

A study app can fill a tracker on its own, `italian` to begin with: set `HUB_FEED_URL` in `.env`
and the hub asks it for minutes and words every five minutes. The format is in
[`.env.example`](.env.example). Its entries replace their own earlier ones, and what you log by
hand is added on top, so log only what the app can't see.

## The health archive

The trackers use a few numbers from Health Connect. The hub also keeps every record you allow in
full, such as heart rate through the day, sleep stages and workout types, so it can be used later.
They are in the `health_records` table as JSON, apart from the entries, and don't affect the
ratings, except that an edited or deleted workout corrects its entries. An edited record is kept next to its earlier version; `live_health_records` shows the
newest of each. In the phone app, tap **Allow Health Connect** in Settings to choose what to share.

Without permission for past data, Health Connect gives an app only the last 30 days. Workout routes
aren't kept yet: Android doesn't let an app read them in the background.

## Ratings and "people like you"

`GetCard` gives the screens a scorecard for the last 14 days, today included:

- **Ratings, 0 to 99.** These show how much of the window kept each tracker's cadence, averaged
  over its group. A daily tracker logged on 7 of 14 days scores 50; a weekly one logged twice
  scores 99. Trackers marked `optional` are left out unless they are `rated`. Body and fuel is the
  average of weighing in weekly, logging food daily and, if you set one, reaching a protein target.
  A tracker that has never been logged counts as 0. The overall rating averages the
  groups.
- **Facts.** These compare your averages with published numbers for people your age and sex:
  resting heart rate, overnight HRV, steps, sleep and body size. Each needs at least 3 days of
  readings, except body size, which uses the newest weight and your height. Every reference number is in [`norms.ts`](hub/src/norms.ts) with its source.
  Where a study has no row for you, that fact is skipped, never estimated.

The phone lists every fact, and the TV takes turns. Body size stays off the TV, where anyone in the
room can see it, unless `HUB_BODY_SIZE_ON_TV=yes`. It says where your BMI falls, not whether that is
good.

Age, sex and height come from the optional `HUB_BIRTH_MONTH`, `HUB_SEX` and `HUB_HEIGHT_IN` in `.env` (see
[`.env.example`](.env.example)). They never go in the repo. Without them, only the step
comparison is made. Restart the hub after changing them:
`docker compose up -d hub`.

## Calories from a photo

The Food card is hidden for now. For this and the next section, remove `hidden: true` from `food` in
`hub/config/trackers.json`.

On the phone, tap **Photo** on the Food card, then take or choose a picture of a meal or a
nutrition label. The hub has Claude read it, and you correct the numbers before logging them.
Labels are copied as printed. A plate is an estimate, shown with a range.

This is off until `ANTHROPIC_API_KEY` is set in `.env`; run `docker compose up -d hub` after
adding it. **It is the only thing that sends data outside your network:** the photo, without its
location or other metadata, and your note go to Anthropic's API. The hub keeps only the name and
numbers you log, plus what each read cost:

```sh
docker compose exec -T db psql -U hub -d hub -c "select date_trunc('month', read_at)::date as month,
  model, count(*), sum(input_tokens) as input, sum(output_tokens) as output from meal_reads group by 1, 2"
```

## Log a food again

Every food logged from a photo, or typed in under **Log** with a name, goes on a list. Tap **Again**
on the Food card, pick one, and choose how many: 1 is what you logged the first time. It logs the
same calories and protein without a photo or an API key.

Foods can be renamed, corrected and removed there. Days already logged keep their numbers. The names
are in the hub's `foods` table and its backups, and nowhere else.

## Find an exercise

Tap **Exercises** on the strength card, and type a name or what it looks like, such as "on hands and
knees, reach opposite arm and leg". Or pick a muscle group: core opens to abdominals, and those to
obliques. Each one has its steps, its other names, and what you did last time. Log reps or seconds
there, all sets at once or each as you finish it.

The search runs on the hub, over about 950 exercises, and needs no internet. It matches words, so a
description finds the right one in the first three most of the time, not always. Weights can't be
logged yet. To add an exercise or another name for one, edit [`own.json`](hub/exercises/own.json) and
rebuild the hub with `docker compose up -d --build --wait`. The texts come from
[free-exercise-db and wger](hub/exercises/README.md).

## See the day

Tap a tracker's card to see what was logged today, each with its time. Food is split into
breakfast, lunch, dinner and snack. Logging food asks which meal, guessed from the clock: 4 to 10:59
breakfast, 11 to 3:59 lunch, 4 to 9:59 dinner, otherwise a snack. Food logged without one goes by the
same clock. Tap something typed on the phone to change its numbers or time, or to remove it, and
a food to move it to another meal. A changed entry keeps the old one on the hub, which stops counting.
What came from Health Connect can only be looked at here: change it in Health Connect.

## A workout left running

If the watch stops reading your heart rate 5 minutes or more before a workout ends, the phone asks
whether it was left running, and offers to trim it. On foot, it suggests the minute your steps
stopped; otherwise, when the heart rate did. Nothing changes until you answer, and it asks about the
last two weeks only.

Trimming corrects the minutes and distance. The raw record stays as the watch sent it, and the
`live_workouts` view has the corrected end. If you change or delete a workout in the app that
recorded it, the next sync corrects its entries too.

## Speeds and splits

On a treadmill, a watch counts your steps and guesses how long they are, so its distance can be well
off. Open **Workout** on the phone, tap **Add speeds** under a run or walk, and enter the minutes
and speed of each block, with how hard it felt from 1 to 10 if you like. **Same as last time**
starts from the last one. The distance then comes from the speeds, and each block shows its average
heart rate.

For an erg session, tap **Add splits** and enter the minutes and split of each piece; `220` means
2:20.

Pick splits by distance or by time for each workout. They run from the first **Work** block to the
last, with the rests between but without the warm-up and cool-down. They are worked out from the
speeds, so for now only a workout with speeds has them. Blocks count from the start of the workout: if
the watch was started first, begin with a rest at speed 0.

The raw records and the watch's distance are kept, and **Use the watch's distance instead** goes back
to it. For reports, `live_workout_steps` has every block with its start and end.

## Plans before a workout

The phone shows today's workout above the trackers. Tap it for the plan: each block with its speed or
split, how hard it should feel, how to breathe, and what to expect. **Change my week** says which day is
for what, how long you usually have, and your best 2k split on the erg.

Plans are worked out on the hub from what you logged, by rules in `hub/src/briefing.ts`. Nothing is sent
anywhere. The easy speed is the fastest one you rated 4 or lower. After a workout that got to 6 or more,
or one you didn't rate, the next is easy; otherwise it has a harder part. A run never goes more than 10%
past the longest of the last 30 days. Erg sessions come in pieces.

Every tip that claims research says how well it is supported, and tapping that shows the study and who
was in it. The sources are in `hub/src/evidence.ts`: read a study before adding it. This is not medical
advice.

**Use this plan** keeps it. After the workout, **Workout** shows it next to what you logged, and **As
planned** fills in its blocks. Plans are kept as they were shown, in `live_workout_plans`.

The [watch app](docs/runbooks/watch.md) shows the same plan. It gets it from the phone and keeps it, so it
also works away from the phone. Start it next to your usual workout app: it buzzes at each new block, and
records nothing itself.

## Look back

Use **‹ Earlier** and **Later ›** to look back at past days, and **Log** or **Again** there to fill in
what you forgot, at a time you pick. Picking a meal starts the clock at its usual time: 8 AM, 12:30,
7 PM, or 3 PM for a snack.

## Charts

**Charts** in the phone app shows workout minutes, sleep, heart rate, steps and weight by week, and what
seems to go with what. Tap a chart, or drag along it, to read a week and how many nights or workouts are
behind it. **Numbers** lists them all. The hub sends the numbers from the tables below
(`hub/src/charts.ts`), so this works without Metabase.

The hub turns the archive into plain tables, one row for each day, night and workout, in the database
schema `reports`. [Metabase](https://www.metabase.com) shows them as dashboards, and Power BI Desktop can
read them too, both with a login that can read nothing else. To set them up, follow
[the runbook](docs/runbooks/reports.md).

The tables are in `hub/reports/views.sql` and the dashboards in `hub/src/dashboards.ts`. The hub rebuilds
the schema when the first one changes. Every answer comes with the number of points behind it, and with
too few it says so. The questions are a short list, written down before looking: add one because you want
to know, not because it came out well.

## Work on it

The hub needs Node 24, pnpm and Docker. From `hub/`:

```sh
pnpm install && pnpm gen
pnpm lint && pnpm typecheck && pnpm test
```

The apps need the Android SDK and JDK 17 or newer:

```sh
./gradlew assembleDebug testDebugUnitTest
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

4. Tap **Allow updates** and turn the switch on, so later versions can come from the hub.

## Update the apps

After merging, update the hub on the machine that runs it:

```sh
git pull && docker compose up -d --build --wait
```

Then publish the apps from a Mac, or from Windows in Git Bash:

```sh
scripts/publish-apps.sh                     # or: scripts/publish-apps.sh phone
HUB_SSH=pi scripts/publish-apps.sh          # if the hub is on another machine, here `ssh pi`
```

This builds the apps from `main` and puts them in the hub's `apps/` folder, where it offers them to
devices that have the token. A Raspberry Pi can run the hub but can't build the apps, because Google
doesn't make its Android build tools for ARM Linux.

- **Phone:** the app shows an **Update** button. It doesn't install in the background, because Google
  Play Protect asks about every build it hasn't seen, on top of whatever you are doing. To skip the
  scan, tap **More details**, then **Install without scanning**.
- **TV:** by itself. It downloads while the screensaver shows, and installs after it closes. Opening **Vis Omega**
  from the TV's apps and leaving it again does the same.
- **Watch:** with `scripts/install-watch.sh`, over Wi-Fi. See [the runbook](docs/runbooks/watch.md).

Entries, settings and permissions are kept. Each app needs Android's "install unknown apps" switch
on once. If an update is refused or fails, the installed version keeps working. The TV doesn't try
that version again by itself: open the app there to do so.

The version is the number of commits on `main`, so it goes up with every merge. Builds are signed
with `~/.android/debug.keystore`, which Android Studio makes on each computer. A build signed with
another key can't update the apps, so the script refuses to publish one. Keep the file with your
backups. To publish from another computer, copy it there under another name, then add its full path
to `~/.gradle/gradle.properties`:

```properties
visOmega.keystore=C:/Users/YOU/.android/vis-omega.keystore
```

## Put the screensaver on a TV

Needs Android TV or Google TV, on the same network as the hub.

1. On the TV, turn on Developer options (**Settings → System → About**, press **Android TV OS
   build** seven times) and **Wireless debugging**, then pair with `adb pair IP:PORT CODE`.
2. `adb install -r tv/build/outputs/apk/debug/tv-debug.apk`
3. Give it the hub's address and token. The TV has no settings screen yet, so write them in from
   the Mac (debug builds only):

   ```sh
   printf '<map><string name="address">http://MAC_IP:8080</string><string name="token">%s</string></map>' \
     "$(grep '^HUB_TOKEN=' .env | cut -d= -f2)" |
     adb shell "run-as dev.bryandebaun.visomega.tv sh -c 'mkdir -p shared_prefs && cat > shared_prefs/hub.xml'"
   ```

   Add `<boolean name="clean" value="true" />` inside `<map>` to leave out the swearing.
4. Let it install its own updates:
   `adb shell appops set dev.bryandebaun.visomega.tv REQUEST_INSTALL_PACKAGES allow`
5. Make it the screensaver. Google TV hides other apps' screensavers in Settings, so use adb:

   ```sh
   adb shell settings put secure screensaver_components dev.bryandebaun.visomega.tv/.OmegaDream
   ```

   To go back to Google's Ambient mode:
   `adb shell settings put secure screensaver_components com.google.android.apps.tv.dreamx/.service.Backdrop`

It connects to the hub only while it's showing. Opening **Vis Omega** from the TV's apps shows the
same picture, for a quick check. With **Remove animations** on in the TV's accessibility settings,
the Ω holds still.

### Try it on an emulator first

To see a change without walking to the TV, run it on an Android TV emulator on the Mac. Use the
Google TV image for the TV's Android version (14 is API 34):

```sh
sdkmanager "system-images;android-34;google-tv;arm64-v8a" emulator
avdmanager create avd -n VisOmega_TV -k "system-images;android-34;google-tv;arm64-v8a" -d tv_1080p
emulator -avd VisOmega_TV &
```

Then do steps 2 and 3 above with `adb -s emulator-5554`, and open **Vis Omega**. The emulator
reaches the hub at the Mac's own address, as the TV does.
