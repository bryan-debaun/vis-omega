# Connect the Concept2

Tests two things: heart rate from the Pixel Watch on the rower, and every stroke of a workout
reaching your computer. Nothing is added to the hub yet.

```text
Pixel Watch ──heart rate──> PM5 ──Bluetooth──> ErgData on the phone ──> Concept2 Logbook ──> test script
```

You need a rower with a **PM5** monitor, a Pixel Watch 2 or newer, and your phone.

## 1. Set up ErgData and the Logbook

1. Install [ErgData](https://play.google.com/store/apps/details?id=com.concept2.ergdata) on the
   phone and sign in with a Concept2 Logbook account, or create one.
2. Take any USB stick out of the PM5. Concept2 says it can stop workouts being saved.
3. Turn on Bluetooth on the phone. On the PM5's main menu, press **Connect**, then connect to the PM5 in
   ErgData. The [ErgData page](https://www.concept2.com/support/ergdata) has a video of it.
4. Record with ErgData only. Concept2 says that a second app recording from the PM5 can cause errors.

The phone and the watch connect separately: the phone saves the row, and the watch sends heart rate
(step 3). An erg plan in the app has a short version of both.

## 2. Update the PM5

Google supports the Concept2 only on its latest firmware.

1. In ErgData, tap the PM5's ID. If an update is waiting, tap **More Info** and follow the steps.
2. If ErgData says the monitor is too old to update wirelessly, use a USB cable and the
   [Concept2 Utility](https://www.concept2.com/support/monitors/pm5/firmware).

## 3. Send heart rate from the watch

1. On the watch, swipe down from the clock face and tap **Connected Fitness**, then **Connect**.
   If it isn't there, go to **Settings → Connectivity → Share Heart Rate**.
2. On the PM5, choose **Connect**, then **Connect Heart Rate**. The names may differ on other
   firmware. Older versions have it under **More Options**.
3. Pick the watch on the PM5, and accept on the watch. It may ask for a PIN.

**It works if** the PM5 shows a heart rate close to the watch's.

| Problem | Try |
| --- | --- |
| The PM5 doesn't find the watch | In **Connected Fitness → Allow more devices**, check that **Extended pairing** is on |
| It still doesn't | Restart the watch, and disconnect it from other equipment or apps |
| Two copies of the watch are listed | Pick the newer one |

## 4. Row a test piece

1. In ErgData, set up a short workout with changes in it, such as 3 × 2 minutes with 1 minute of rest.
2. Row it with the watch connected, then save it. If you disconnect on the PM5, wait a few seconds until the
   workout shows up in ErgData.
3. Open [log.concept2.com](https://log.concept2.com) and check that it's there, with a heart rate.

## 5. Get a token

1. In the Logbook, go to **Edit Profile → Applications → Concept2 Logbook API** and create a token.
   It's meant for reading your own data.
2. Add it to `.env` on the computer where you'll run the test. Never commit or share it.

   ```sh
   CONCEPT2_TOKEN=the token
   ```

## 6. Run the test

From the `vis-omega` folder, with Node 24:

```sh
node --env-file=.env scripts/try-concept2.mjs
```

It prints your newest row and saves the whole thing to `data/concept2-newest.json`, which Git ignores.

**It works if:**

- the distance and time match the PM5
- it found one interval for each piece you rowed
- it found strokes, and nearly all of them have a heart rate

| Message | Meaning |
| --- | --- |
| `Set CONCEPT2_TOKEN` | The token isn't in `.env` |
| `Concept2 said 401` | The token is wrong or was removed. Make a new one. |
| `has no rows in it yet` | ErgData hasn't uploaded the workout. Open it and sync. |
| `Strokes: 0` | The Logbook has only the totals. Check that you rowed with ErgData connected. |

## What this decides

If strokes and heart rate arrive, the hub can fetch rows from the Logbook by itself, with pace and
stroke rate for every stroke. That covers rate-capped pieces and splits by time or distance.

If a row is also recorded on the watch, it reaches the hub twice. The import has to match the two.
