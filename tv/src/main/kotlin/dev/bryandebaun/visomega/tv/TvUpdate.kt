package dev.bryandebaun.visomega.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.bryandebaun.visomega.Hub
import dev.bryandebaun.visomega.Updater
import kotlinx.coroutines.CancellationException

/**
 * Downloads a new version while the picture is showing, and installs it once it has gone. Installing
 * during the screensaver would end it, and the TV then turns itself off.
 */
class TvUpdate(private val context: Context) {
    private val updater = Updater(context, "tv")

    /** [person] means the app was opened by hand, so Android's prompt may show if it wants one. */
    suspend fun run(hub: Hub, person: Boolean) {
        try {
            val release = updater.newer(hub) ?: return
            val stuck = updater.needsPerson(release)
            if (stuck && !person) return
            updater.download(hub, release)
            if (stuck) updater.install(ask = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("VisOmega", "no update: ${e.message}")
        }
    }

    companion object {
        /** Time for the screensaver to finish closing. Android can stop the app soon after. */
        private const val SETTLE_MS = 3_000L
        private val main = Handler(Looper.getMainLooper())

        fun shown() = main.removeCallbacksAndMessages(null)

        fun hidden(context: Context) {
            val app = context.applicationContext
            main.postDelayed({
                runCatching { Updater(app, "tv").install(ask = false) }
                    .onFailure { Log.i("VisOmega", "no update: ${it.message}") }
            }, SETTLE_MS)
        }
    }
}
