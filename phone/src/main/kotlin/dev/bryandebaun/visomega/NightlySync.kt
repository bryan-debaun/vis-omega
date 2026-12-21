package dev.bryandebaun.visomega

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Syncs between 9 and 10 PM, once the day's training is usually over, even if the phone is lying still.
 *
 * The 15-minute [SyncWorker] waits while the phone is in Doze (unplugged, still, screen off),
 * sometimes for hours. An "allow while idle" alarm still goes off then. It is not an exact alarm,
 * so it needs no extra permission, but Android may hold it for up to an hour.
 *
 * Going off is not enough: Android also blocks background network for an app that is rarely
 * opened, so the sync only gets through reliably once [BackgroundAccess] is allowed.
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
                val report = try {
                    withTimeout(LIMIT_MS) { retrying(TRIES, PAUSE_MS) { HealthSync.run(app) } }
                } catch (e: Exception) {
                    // Away from home, or too slow: the regular sync sends it when the phone next wakes.
                    "Failed ${LocalDateTime.now().format(TIME)}: ${e.message}"
                }
                Settings(app).nightlyReport = report
                Log.i(TAG, "nightly sync: $report")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "VisOmega"
        private const val ACTION = "dev.bryandebaun.visomega.NIGHTLY_SYNC"

        /** Android allows a background broadcast 60 seconds. */
        private const val LIMIT_MS = 40_000L
        private const val TRIES = 3
        private const val PAUSE_MS = 3_000L
        private val TIME = DateTimeFormatter.ofPattern("MMM d, h:mm a")
        private val AT = LocalTime.of(21, 0)

        /** The next 9 PM after [now], by the clock on the wall. */
        fun next(now: ZonedDateTime): ZonedDateTime {
            val today = now.toLocalDate().atTime(AT).atZone(now.zone)
            return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(AT).atZone(now.zone)
        }

        /** Tries again after a pause, since Wi-Fi can take a moment to wake. The last failure is thrown. */
        suspend fun <T> retrying(tries: Int, pauseMs: Long, work: suspend () -> T): T {
            repeat(tries - 1) {
                try {
                    return work()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    delay(pauseMs)
                }
            }
            return work()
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
