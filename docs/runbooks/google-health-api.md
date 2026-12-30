# Try the Google Health API

Checks whether Google has more about a run than the phone gets from Health Connect: stride length,
vertical oscillation, splits, and when you really stopped. It only reads. Nothing is added to the hub yet.

Your watch data is already in your Google account. This gives a private app of your own permission to
read it, and stores a copy on your computer.

You need the personal Google account that the Google Health app uses. Work accounts don't work.

## 1. Create the Google Cloud project

1. In the [Google Cloud console](https://console.cloud.google.com/), open the project picker, choose
   **New Project** and name it `vis-omega`. Make sure it's selected afterwards.
2. In **APIs & Services → Library**, find **Google Health API** and turn it on.

## 2. Set up the sign-in screen

1. In **APIs & Services → Credentials**, choose **Create Credentials → OAuth client ID**, then
   **Configure consent screen → Get Started**.
2. Enter an app name and your email address, and choose **External**. Finish and choose **Create**.
3. In **Audience**, check that the status is **Testing**. Under **Test users**, add your own address.
4. In **Data Access**, choose **Add or remove scopes**, search for `Google Health API`, and pick only:
   - `.../auth/googlehealth.activity_and_fitness.readonly`
   - `.../auth/googlehealth.health_metrics_and_measurements.readonly` (heart rate)
5. Choose **Update**, then **Save**.

## 3. Create the client

1. Go back to **Credentials → Create Credentials → OAuth client ID** and choose **Web application**.
2. Under **Authorized redirect URIs**, add `https://developers.google.com/oauthplayground`.
3. Choose **Create**, and save the client ID and secret in your password manager. The secret is
   shown only once.

## 4. Get an access token

1. Open the [OAuth 2.0 Playground](https://developers.google.com/oauthplayground).
2. Open the gear icon, turn on **Use your own OAuth credentials**, and paste the client ID and secret.
3. In step 1 on the page, find **Google Health API v4** and pick the same two scopes. If one isn't
   listed, type it in **Input your own scopes**, starting with `https://www.googleapis.com/auth/`.
4. Choose **Authorize APIs** and sign in with the account you added as a test user. Google may warn
   that the app isn't verified. It's your own app, so continue.
5. In step 2, choose **Exchange authorization code for tokens** and copy the **access token**.
6. Put it in `.env` on the computer where you'll run the test. Never commit or share it.

   ```sh
   GOOGLE_HEALTH_TOKEN=the access token
   ```

The access token lasts about an hour. After that, repeat steps 4 and 5.

## 5. Run the test

Use a run recorded on the watch, and open the Google Health app first so it's synced. From the
`vis-omega` folder, with Node 24, give a start and end around the run in your local time:

```sh
node --env-file=.env scripts/try-google-health.mjs 2026-01-31T17:00 2026-01-31T18:00
```

It prints how much there is of each kind and saves everything to `data/google-health-workout.json`,
which Git ignores.

| Look at | What it tells us |
| --- | --- |
| `exercise` → `splits` | Whether warm-up, run and cool-down arrive separately. Try a custom run as well as a Timed Run. |
| `exercise` → `events` | Whether it knows when you stopped or paused |
| `stride-length` | Whether it changes with treadmill speed, or is a fixed guess |
| `speed` | Whether it's any closer to the treadmill than the phone's copy |
| `running-vertical-oscillation` | Whether it's recorded indoors at all |

| Message | Meaning |
| --- | --- |
| `401` | The access token ran out. Repeat step 4. |
| `403` | A scope is missing, or the API isn't turned on in this project |
| `ACCOUNT_NOT_LINKED` | Sign in to the Google Health app with this account first |
| `0` for everything | Check the times, then sync the app and try again |

## What this decides

- If it adds something useful, the hub can fetch it. While the app is in **Testing**, Google makes you
  sign in again every 7 days. Publishing it removes that limit, and it can stay unverified for up to
  100 users.
- If it doesn't, delete the project. Health Connect already covers the rest.

Speed, cadence, stride length and vertical oscillation are in Google's beta version, so they may change.

## Undo it

Remove the app's access in your [Google account](https://myaccount.google.com/connections), then delete
the project in the Google Cloud console.
