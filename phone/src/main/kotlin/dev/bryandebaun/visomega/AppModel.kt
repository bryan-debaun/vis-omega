package dev.bryandebaun.visomega

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.connectrpc.Code
import com.connectrpc.ConnectException
import dev.bryandebaun.visomega.v1.GetCardResponse
import dev.bryandebaun.visomega.v1.Tracker
import dev.bryandebaun.visomega.v1.WatchTodayResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UiState(
    val configured: Boolean,
    val address: String,
    val connected: Boolean = false,
    val problem: String? = null,
    val trackers: List<Tracker> = emptyList(),
    val today: WatchTodayResponse? = null,
    val card: GetCardResponse? = null,
    val quip: String? = null,
    val syncing: Boolean = false,
    val syncReport: String = "",
    val message: String? = null,
)

/** Keeps a live connection to the hub while the app is open, and does what the buttons ask. */
class AppModel(app: Application) : AndroidViewModel(app) {
    private val settings = Settings(app)
    private val _state = MutableStateFlow(
        UiState(settings.configured, settings.address, syncReport = settings.lastSyncReport),
    )
    val state: StateFlow<UiState> = _state
    private var watching: Job? = null

    init {
        if (settings.configured) watch()
    }

    /** Follows today's status, reconnecting a few seconds after the connection drops. */
    private fun watch() {
        watching?.cancel()
        watching = viewModelScope.launch {
            while (true) {
                try {
                    val hub = settings.hub()
                    val trackers = hub.trackers()
                    _state.update { it.copy(trackers = trackers) }
                    hub.today().collect { today ->
                        // A new cadence or tracker arrives as a change too, so refresh the list.
                        val latest = if (today.statusesCount != _state.value.trackers.size) hub.trackers() else null
                        val quip = runCatching { hub.quip() }.getOrNull()
                        val card = runCatching { hub.card() }.getOrNull()
                        _state.update {
                            it.copy(
                                connected = true,
                                problem = null,
                                today = today,
                                trackers = latest ?: it.trackers,
                                quip = quip ?: it.quip,
                                card = card ?: it.card,
                            )
                        }
                    }
                    _state.update { it.copy(connected = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(connected = false, problem = describe(e)) }
                }
                delay(5_000)
            }
        }
    }

    /** Tries the address and token, and keeps them only if the hub accepts them. */
    fun connect(address: String, token: String) {
        viewModelScope.launch {
            try {
                Hub(address, token).trackers()
                settings.address = address.trim()
                settings.token = token.trim()
                _state.update { it.copy(configured = true, address = settings.address, message = "Connected.") }
                SyncWorker.schedule(getApplication())
                NightlySync.schedule(getApplication())
                watch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = describe(e)) }
            }
        }
    }

    fun log(trackerId: String, values: Map<String, Double>) {
        viewModelScope.launch {
            try {
                val hub = settings.hub()
                for ((metricId, value) in values) hub.logNow(trackerId, metricId, value)
                _state.update { it.copy(message = "Logged.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = "Not logged. ${describe(e)}") }
            }
        }
    }

    fun syncNow() {
        if (_state.value.syncing) return
        _state.update { it.copy(syncing = true) }
        viewModelScope.launch {
            val report = try {
                HealthSync.run(getApplication())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Sync failed. ${describe(e)}"
            }
            _state.update { it.copy(syncing = false, syncReport = report) }
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private fun describe(e: Exception): String = when {
        e is ConnectException && e.code == Code.UNAUTHENTICATED -> "The hub refused the token."
        e is ConnectException && e.code == Code.UNAVAILABLE ->
            "Can't reach the hub at ${settings.address}. Is the phone on the home Wi-Fi?"
        e is ConnectException -> e.message ?: e.code.codeName
        else -> e.message ?: e.javaClass.simpleName
    }
}
