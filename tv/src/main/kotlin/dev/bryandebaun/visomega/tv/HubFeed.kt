package dev.bryandebaun.visomega.tv

import android.content.Context
import android.util.Log
import dev.bryandebaun.visomega.Hub
import dev.bryandebaun.visomega.Item
import dev.bryandebaun.visomega.Labels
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

    var lastCard: Card
        get() = Card.fromJson(prefs.getString("card", null))
        set(card) = prefs.edit().putString("card", card.toJson()).apply()

    companion object {
        const val DEFAULT_ADDRESS = "http://192.168.1.104:8080"
    }
}

/**
 * Follows the hub only while the screensaver is showing: today's status as it changes, and a
 * fresh card and batch of insults after each change and every few minutes. Reconnects if it drops.
 */
class HubFeed(private val context: Context, private val byHand: Boolean = false, private val onCard: (Card) -> Unit) {
    private val settings = TvSettings(context.applicationContext)
    private var scope: CoroutineScope? = null

    fun start() {
        scope?.cancel()
        TvUpdate.shown()
        onCard(settings.lastCard)
        if (settings.token.isEmpty()) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { this.scope = it }
        scope.launch { follow() }
        scope.launch { TvUpdate(context).run(Hub(settings.address, settings.token), byHand) }
    }

    fun stop() {
        scope?.cancel()
        scope = null
        TvUpdate.hidden(context)
    }

    private suspend fun CoroutineScope.follow() {
        val hub = Hub(settings.address, settings.token)
        var refresher: Job? = null
        while (isActive) {
            try {
                val trackers = hub.trackers().associateBy { it.id }
                hub.today().collect { today ->
                    val items = today.statusesList.map {
                        val tracker = trackers[it.trackerId]
                        Item(tracker?.name ?: it.trackerId, tracker?.group.orEmpty(), it.state, it.daysOff)
                    }
                    val date = today.date
                    val flags = Labels.flags(items)
                    publish(hub, date, flags)
                    // Something changed, so the ratings and lines may be out of date.
                    refresher?.cancel()
                    refresher = launch {
                        while (isActive) {
                            delay(REFRESH_MS)
                            publish(hub, date, flags)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "hub unreachable: ${e.message}")
                refresher?.cancel()
                onCard(settings.lastCard)
            }
            delay(RETRY_MS)
        }
    }

    /** Whatever fails to arrive is kept from the last card, so one slow call doesn't blank the screen. */
    private suspend fun publish(hub: Hub, date: String, flags: Map<String, String>) {
        val last = settings.lastCard
        val scores = runCatching { hub.card() }.onFailure { Log.i(TAG, "no card: ${it.message}") }.getOrNull()
        val quips = runCatching { hub.quips(QUIP_BATCH, settings.clean) }.getOrNull()
        var card = last.copy(date = date, flags = flags, quips = quips ?: last.quips, live = true)
        if (scores != null) {
            card = card.copy(
                overall = scores.overall,
                groups = scores.groupsList.map { Rating(it.group, it.rating) },
                restingBpm = scores.restingBpm,
                facts = scores.factsList.map { FactLine(it.versus, it.headline, it.text, it.source) },
            )
        }
        settings.lastCard = card
        onCard(card)
    }

    private companion object {
        const val TAG = "VisOmega"
        const val QUIP_BATCH = 8
        const val REFRESH_MS = 5 * 60_000L
        const val RETRY_MS = 15_000L
    }
}
