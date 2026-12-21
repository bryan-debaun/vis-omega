package dev.bryandebaun.visomega

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.time.LocalTime
import kotlinx.coroutines.CancellationException

/** Installs new versions while nobody is using the app, because installing closes it. */
object QuietUpdate {
    /** Long enough to come back from the camera or another app without losing what was typed. */
    private const val AWAY_MS = 10 * 60_000L

    @Volatile private var open = false
    @Volatile private var closedAt: Long? = null

    fun opened() {
        open = true
    }

    fun closed() {
        open = false
        closedAt = SystemClock.elapsedRealtime()
    }

    /** Not while the 9 PM sync is due either: an update sets its alarm again, for the next day. */
    fun goodTime(open: Boolean, awayMs: Long?, time: LocalTime): Boolean =
        !open && (awayMs == null || awayMs >= AWAY_MS) && time.hour != 21

    private fun goodTimeNow() =
        goodTime(open, closedAt?.let { SystemClock.elapsedRealtime() - it }, LocalTime.now())

    /** Leaves a version alone once Android turned it down. The app's Update button can still try it. */
    suspend fun run(context: Context) {
        if (!goodTimeNow()) return
        try {
            val hub = Settings(context).hub()
            val updater = Updater(context, "phone")
            val release = updater.newer(hub)?.takeUnless(updater::needsPerson) ?: return
            updater.download(hub, release)
            // The app may have been opened during the download.
            if (goodTimeNow()) updater.install(ask = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The next sync tries again.
            Log.i("VisOmega", "no update: ${e.message}")
        }
    }
}
