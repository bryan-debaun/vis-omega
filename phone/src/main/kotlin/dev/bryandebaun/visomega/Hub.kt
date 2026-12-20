package dev.bryandebaun.visomega

import android.content.Context
import com.connectrpc.ProtocolClientConfig
import com.connectrpc.extensions.GoogleJavaLiteProtobufStrategy
import com.connectrpc.getOrThrow
import com.connectrpc.impl.ProtocolClient
import com.connectrpc.okhttp.ConnectOkHttpClient
import com.connectrpc.protocols.NetworkProtocol
import com.google.protobuf.timestamp
import dev.bryandebaun.visomega.v1.HubServiceClient
import dev.bryandebaun.visomega.v1.Tracker
import dev.bryandebaun.visomega.v1.WatchTodayResponse
import dev.bryandebaun.visomega.v1.entry
import dev.bryandebaun.visomega.v1.getQuipsRequest
import dev.bryandebaun.visomega.v1.listTrackersRequest
import dev.bryandebaun.visomega.v1.logEntryRequest
import dev.bryandebaun.visomega.v1.watchTodayRequest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.OkHttpClient

/** Where the hub is and the token it wants. Kept in app storage, which is not backed up. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("hub", Context.MODE_PRIVATE)

    var address: String
        get() = prefs.getString("address", null) ?: DEFAULT_ADDRESS
        set(value) = prefs.edit().putString("address", value).apply()

    var token: String
        get() = prefs.getString("token", null).orEmpty()
        set(value) = prefs.edit().putString("token", value).apply()

    /** Health Connect's bookmark: the next sync asks for whatever changed after it. */
    var changesToken: String?
        get() = prefs.getString("changesToken", null)
        set(value) = prefs.edit().putString("changesToken", value).apply()

    /** The record types [changesToken] covers. */
    var changesTypes: String
        get() = prefs.getString("changesTypes", null).orEmpty()
        set(value) = prefs.edit().putString("changesTypes", value).apply()

    var lastSync: Instant?
        get() = prefs.getLong("lastSync", 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        set(value) = prefs.edit().putLong("lastSync", value?.toEpochMilli() ?: 0).apply()

    var lastSyncReport: String
        get() = prefs.getString("lastSyncReport", null).orEmpty()
        set(value) = prefs.edit().putString("lastSyncReport", value).apply()

    val configured: Boolean get() = token.isNotEmpty()

    fun hub(): Hub = Hub(address, token)

    companion object {
        const val DEFAULT_ADDRESS = "http://192.168.1.104:8080"
    }
}

/** The hub's calls, over the Connect protocol on its HTTP/1.1 port. */
class Hub(address: String, token: String) {
    private val headers = mapOf("authorization" to listOf("Bearer $token"))
    private val client = HubServiceClient(
        ProtocolClient(
            ConnectOkHttpClient(
                OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    // The hub sends today's status at least once a minute, so wait a bit longer.
                    .readTimeout(90, TimeUnit.SECONDS)
                    .build(),
            ),
            ProtocolClientConfig(
                host = address.trim().trimEnd('/'),
                serializationStrategy = GoogleJavaLiteProtobufStrategy(),
                networkProtocol = NetworkProtocol.CONNECT,
            ),
        ),
    )

    suspend fun trackers(): List<Tracker> =
        client.listTrackers(listTrackersRequest {}, headers).getOrThrow().trackersList

    suspend fun log(draft: Draft) {
        val request = logEntryRequest {
            entry = entry {
                id = draft.id
                trackerId = draft.trackerId
                metricId = draft.metricId
                value = draft.value
                source = draft.source
                occurredAt = timestamp {
                    seconds = draft.at.epochSecond
                    nanos = draft.at.nano
                }
            }
        }
        client.logEntry(request, headers).getOrThrow()
    }

    /** Logs something typed in by hand, now. */
    suspend fun logNow(trackerId: String, metricId: String, value: Double) =
        log(Draft(UUID.randomUUID().toString(), trackerId, metricId, value, Instant.now(), "phone"))

    suspend fun quip(): String? =
        client.getQuips(getQuipsRequest { count = 1 }, headers).getOrThrow().quipsList.firstOrNull()?.text

    /** Today's status now, and again after every change. Ends when the connection drops. */
    fun today(): Flow<WatchTodayResponse> = flow {
        val stream = client.watchToday(headers)
        try {
            stream.sendAndClose(watchTodayRequest {}).getOrThrow()
            for (message in stream.responseChannel()) emit(message)
        } finally {
            stream.receiveClose()
        }
    }
}
