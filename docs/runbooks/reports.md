# Charts of your own data

Metabase runs next to the hub and shows dashboards in the browser. Power BI Desktop, on a Windows PC,
reads the same views. Both are free, and both sign in as `reports`, which can read the `reports` schema
and nothing else. The **Charts** button in the phone app needs neither, and nothing on this page to set up.

```text
the archive  →  views in the schema "reports"  →  Metabase (on the hub's machine, over Tailscale)
                                               →  Power BI Desktop (on a PC, through an SSH tunnel)
                                               →  the hub  →  Charts in the phone app
```

The steps are for the Raspberry Pi. On a Mac, leave out `sudo`.

## Set up Metabase

It needs about 1.5 GB of memory and a 1 GB download. Check with `free -h` that `available` is over 2 GB.

1. On the Pi, make the two passwords. This writes them to `.env` without showing them:

   ```sh
   cd ~/services/vis-omega
   git pull
   grep -q '^REPORTS_PASSWORD=.' .env || printf '\nREPORTS_PASSWORD=%s\nMETABASE_PASSWORD=%s\nCOMPOSE_PROFILES=metabase\n' \
     "$(openssl rand -hex 24)" "$(openssl rand -hex 24)" >> .env
   ```

2. Start everything. The first start takes a few minutes:

   ```sh
   sudo docker compose up -d --build --wait
   ```

   A warning that the kernel doesn't support memory limits is fine. Metabase limits its own memory
   with `METABASE_MEMORY`.

3. Make your sign-in, the connection and the dashboards. Right after an update it may first wait a
   minute for the hub to fill the reports:

   ```sh
   sudo docker compose exec hub node src/metabase.ts
   ```

4. Let your own devices reach it over Tailscale:

   ```sh
   sudo tailscale serve --bg --https=8444 3000
   sudo tailscale serve status
   ```

   **Never use `tailscale funnel` for it.** Funnel makes an address public.

5. Open the address from step 4 that ends in `:8444`, on a device with
   [Tailscale](https://tailscale.com/download) installed and signed in to the same account. Other
   devices can't find it, even on your home network. Sign in as `me@vis-omega.local`, which is only a
   name: nothing is sent there. The password is `METABASE_PASSWORD`. To see it, run
   `grep METABASE_PASSWORD .env` on the Pi, and save it in your password manager.

The dashboards are in **Our analytics → Vis Omega**.

## Read the dashboards

- **The year so far:** training, sleep, heart and weight.
- **What goes with what:** which numbers move together, how many points are behind each answer, and
  whether that is enough to say anything.
- **Workouts:** each workout, its plan, and heart rate at the same speed.

The data is up to an hour old: the hub fills the reports after new records arrive, at most once an hour.

To make your own chart, choose **New → Question** and pick a table from Vis Omega. To change one of
these, save a copy first, because step 3 puts them back as they are in
[dashboards.ts](../../hub/src/dashboards.ts). Your own charts are left alone. They are in the database
`metabase`, which the nightly backup saves too, as `metabase-DATE.dump`.

## Connect Power BI

1. On the PC, open a tunnel and leave the window open while you load data:

   ```sh
   ssh -N -L 5434:127.0.0.1:5434 pi
   ```

2. In Power BI Desktop, choose **Get data → More → PostgreSQL database**.
3. Server: `localhost:5434`. Database: `hub`. Choose **Import**.
4. Choose **Database**, with the user name `reports` and `REPORTS_PASSWORD` from the Pi's `.env`.
5. If it says it can't make an encrypted connection, choose **OK**. The tunnel already encrypts it.
6. Pick these views, then **Load**: `days`, `workouts`, `nights`, `workout_blocks`, `workout_minutes`,
   `daily_values`, `links` and `link_points`.
7. In the model view, make these connections, and delete any others it made by itself:

   | From | To | By |
   | --- | --- | --- |
   | `workouts`, `nights`, `daily_values`, `exercise_sets`, `link_points` | `days` | `day` |
   | `workout_blocks`, `workout_minutes` | `workouts` | `workout_id` |
   | `link_points` | `links` | `number` |

   Then select `days` and choose **Table tools → Mark as date table**, with `day`.

A first page to try, which Metabase can't do as easily: click a workout and see its heart rate.

1. A **scatter chart** from `workouts`: `slept_hours` on X, `avg_bpm` on Y, `activity` as the legend, and
   `workout_id` as the values.
2. A **line chart** from `workout_minutes`: `minute` on X and `bpm` on Y, as an average.
3. A **card** with the count of `workout_id` from `workouts`, so you see how many points are behind it.
4. A **slicer** with `activity` from `workouts`.

Compare one activity at a time, because running and walking have different heart rates anyway.

To update, open the tunnel again and choose **Refresh**.

**Don't choose Publish.** It uploads a copy of your health data to Microsoft. Keep the `.pbix` file on
your own computers, and out of this repo.

## What each view is

| View | One row for each |
| --- | --- |
| `days` | day, without gaps: steps, workouts, sleep, heart, weight and food |
| `nights` | night, on the day you woke up, without naps |
| `workouts` | workout, with the night before it |
| `workout_blocks` | block you logged, with speed, effort and heart rate |
| `workout_minutes` | minute of a workout |
| `plans` | plan you chose, next to what you did |
| `daily_values` | day and number of any tracker, such as push-ups |
| `exercise_sets` | set of an exercise, with its muscle group |
| `links`, `link_points` | question about two numbers, and the points behind it |
| `nights_after`, `workouts_after` | kind of day, and how the next night or workout went |

They are all in [views.sql](../../hub/reports/views.sql), with a comment on each. `..._vs_usual` compares
a night with your own 28 nights before it. Food and caffeine are the usual amounts from `HUB_DAILY`, unless
you logged some: `food_from` says which. An amount that is the same every day can't explain why one day
differs from another, so no question here uses them.

## Restore your charts

This replaces everything in Metabase with the backup.

```sh
sudo docker compose stop metabase
sudo docker compose exec -T db dropdb -U hub metabase
sudo docker compose exec -T db createdb -U hub -O metabase metabase
sudo docker compose exec -T db pg_restore -U hub -d metabase --exit-on-error < metabase-DATE.dump
sudo docker compose up -d --wait
```

## If something is wrong

| What you see | What to do |
| --- | --- |
| The browser can't find the address | Turn Tailscale on. Without it, run `ssh -N -L 3000:127.0.0.1:3000 pi` and open `http://localhost:3000`. |
| "has not been populated" | The hub is still filling the reports. Wait a minute. |
| Charts stopped at an old day | `sudo docker compose logs --tail 50 hub`, and look for "reports" |
| Metabase keeps restarting | It ran out of memory. Set `METABASE_MEMORY=1500m` in `.env` if there is room. |
| Port 5434 is taken | Set `DB_PORT` in `.env` on the Pi, and use it in the tunnel |
| You want it gone | Set `COMPOSE_PROFILES=` in `.env`, then `sudo docker compose --profile metabase rm -sf metabase` |
