# Put the app on the watch

The watch app shows today's plan, counts each block down, and buzzes when one ends. It records nothing:
a watch can only record one workout at a time, so your usual workout app keeps doing that.

Do this on the computer that publishes the apps, in Git Bash on Windows. The phone and the watch only
talk if both apps are signed with the same key, and that computer has it.

## 1. Update the phone app

Publish and install the newest phone app first ([Update the apps](../../README.md#update-the-apps)). An
older one doesn't answer the watch.

## 2. Allow the computer to install on the watch

Once only.

1. Put the watch on its charger and on the same Wi-Fi as the computer.
2. On the watch, open **Settings → System → About → Versions**, and tap **Build number** seven times.
3. Go back to **Settings → Developer options**. Turn on **ADB debugging**, then open **Wireless
   debugging** and turn it on.
4. Tap **Pair new device**. The watch shows an address with a port, and a code.
5. On the computer, with those two:

   ```sh
   cd ~/dev/vis-omega && git switch main && git pull
   scripts/install-watch.sh pair 192.168.1.50:37001 123456
   ```

## 3. Install

Go back one screen on the watch. **Wireless debugging** shows another port, which changes over time:

```sh
scripts/install-watch.sh 192.168.1.50:41234
```

The same command installs a newer version later. Turn **Wireless debugging** off afterwards, because it
uses the battery.

## 4. Try it at home

1. In the phone app, tap **Plan a workout**, pick one, and tap **Use this plan**.
2. Open **Vis Omega** on the watch. The plan appears within about 20 seconds.
3. Tap **Start**, and allow notifications: they put an icon on the watch face that leads back to the
   plan. **Get ready** gives you 5 minutes to stretch and set up. ⏸ holds it for as long as you need, and
   ⏭ goes straight to the last 10 seconds.
4. Open your usual app and pick the workout, but don't start it yet. The watch counts down from 10. When
   it says go, start the usual app and begin. A rower's monitor starts by itself with your first stroke.
5. Lower your arm. After the 5-minute warm-up it should count down and buzz again.
6. End the plan with ⏸ and then ⏹, and end the workout in your usual app.

**It works if** it buzzed on time with the other app in front, and the other app recorded the whole time.

| Buzz | Means |
| --- | --- |
| Two long | A work block starts |
| One long | A warm-up, rest or cool-down starts |
| One short, every second | 10 to 4 seconds left, in blocks longer than 20 seconds |
| Two short, every second | 3, 2 and 1 seconds left |
| Two and a longer one | The plan is done |

## If it doesn't work

| What you see | What to do |
| --- | --- |
| "The watch isn't there" | Use the port from the **Wireless debugging** screen, not from the pairing one. Keep the watch's screen on. |
| "The phone isn't connected" | Turn on Bluetooth on the phone |
| "The phone didn't answer" | Update the phone app, open it once, then tap **Ask again** |
| "The phone can't reach the hub" | Turn on Tailscale on the phone, then tap **Ask again** |
| "No plan for today" | Make one in the phone app. A plan from another day isn't shown. |
| It doesn't buzz | Check that the watch vibrates for alarms: the app buzzes like one |
