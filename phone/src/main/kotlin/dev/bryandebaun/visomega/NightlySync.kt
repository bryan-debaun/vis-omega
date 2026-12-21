package dev.bryandebaun.visomega

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Syncs between 9 and 10 PM, once the day's training is usually over, even if the phone is lying still.
 *
 * The 15-minute [SyncWorker] waits while the phone is in Doze (unplugged, still, screen off),
 * sometimes for hours. An "allow while idle" alarm still goes off then, and gives the app a few
 * seconds of network. It is not an exact alarm, so it needs no extra permission, but Android may
 * hold it for up to an hour.
 */
class NightlySync : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (!Settings(app).configured) return
        // Each alarm goes off once, and a restart clears it, so every broadcast sets the next one.
        schedule(app)
        if (intent.action != ACTION) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Log.i(TAG, withTimeout(LIMIT_MS) { HealthSync.run(app) })
            } catch (e: Exception) {
                // Away from home, or too slow: the regular sync sends it when the phone next wakes.
                Log.i(TAG, "nightly sync failed: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "VisOmega"
        private const val ACTION = "dev.bryandebaun.visomega.NIGHTLY_SYNC"
        private const val LIMIT_MS = 9_000L
        private val AT = LocalTime.of(21, 0)

        /** The next 9 PM after [now], by the clock on the wall. */
        fun next(now: ZonedDateTime): ZonedDateTime {
            val today = now.toLocalDate().atTime(AT).atZone(now.zone)
            return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(AT).atZone(now.zone)
        }

        /** Setting it again replaces the one already waiting. */
        fun schedule(context: Context) {
            val alarm = PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, NightlySync::class.java).setAction(ACTION),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                next(ZonedDateTime.now()).toInstant().toEpochMilli(),
                alarm,
            )
        }
    }
}
