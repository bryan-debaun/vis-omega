package dev.bryandebaun.visomega.tv

import android.content.Context
import android.util.Log
import dev.bryandebaun.visomega.Hub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Where the hub is, and what the screen last showed, so it still has something with the hub off. */
class TvSettings(context: Context) {
    private val prefs = context.getSharedPreferences("hub", Context.MODE_PRIVATE)

    val address: String get() = prefs.getString("address", null) ?: DEFAULT_ADDRESS
    val token: String get() = prefs.getString("token", null).orEmpty()

    /** Leaves out the swearing, for a TV that guests or kids watch. */
    val clean: Boolean get() = prefs.getBoolean("clean", false)

    var lastBoard: Board
        get() = Board(
            summary = prefs.getString("summary", null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty(),
            quips = prefs.getString("quips", null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty(),
            live = false,
        )
        set(board) = prefs.edit()
            .putString("summary", board.summary.joinToString("\n"))
            .putString("quips", board.quips.joinToString("\n"))
            .apply()

    companion object {
        const val DEFAULT_ADDRESS = "http://192.168.1.104:8080"
    }
}

/**
 * Follows the hub only while the screensaver is showing: today's status as it changes, and a
 * fresh batch of insults after each change and every few minutes. Reconnects if it drops.
 */
class HubFeed(context: Context, private val onBoard: (Board) -> Unit) {
    private val settings = TvSettings(context.applicationContext)
    private var scope: CoroutineScope? = null

    fun start() {
        stop()
        onBoard(settings.lastBoard)
        if (settings.token.isEmpty()) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { this.scope = it }
        scope.launch { follow() }
    }

    fun stop() {
        scope?.cancel()
        scope = null
    }

    private suspend fun CoroutineScope.follow() {
        val hub = Hub(settings.address, settings.token)
        var summary = settings.lastBoard.summary
        var refresher: Job? = null
        while (isActive) {
            try {
                val names = hub.trackers().associate { it.id to it.name }
                hub.today().collect { today ->
                    summary = Summary.lines(
                        today.statusesList.map { Item(names[it.trackerId] ?: it.trackerId, it.state, it.daysOff) },
                    )
                    publish(hub, summary)
                    // Something changed, so the old lines may be about things that are done now.
                    refresher?.cancel()
                    refresher = launch {
                        while (isActive) {
                            delay(QUIP_REFRESH_MS)
                            publish(hub, summary)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "hub unreachable: ${e.message}")
                refresher?.cancel()
                onBoard(settings.lastBoard)
            }
            delay(RETRY_MS)
        }
    }

    private suspend fun publish(hub: Hub, summary: List<String>) {
        val quips = runCatching { hub.quips(QUIP_BATCH, settings.clean) }.getOrNull()
        val board = Board(summary, quips ?: settings.lastBoard.quips, live = true)
        settings.lastBoard = board
        onBoard(board)
    }

    private companion object {
        const val TAG = "VisOmega"
        const val QUIP_BATCH = 8
        const val QUIP_REFRESH_MS = 5 * 60_000L
        const val RETRY_MS = 15_000L
    }
}
