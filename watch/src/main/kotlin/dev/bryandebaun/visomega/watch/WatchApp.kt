package dev.bryandebaun.visomega.watch

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.bryandebaun.visomega.WatchLink
import dev.bryandebaun.visomega.v1.WatchPlan
import dev.bryandebaun.visomega.v1.WatchRun
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withContext

class WatchApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Plans.open(this)
        Runs.open(this)
    }
}

/** Today's plan, kept on the watch so it is there without the phone. */
object Plans {
    private lateinit var file: AtomicFile
    private val _plan = MutableStateFlow<WatchPlan?>(null)
    val plan: StateFlow<WatchPlan?> = _plan

    /** Why there might not be a newer plan, or null. */
    private val _note = MutableStateFlow<String?>(null)
    val note: StateFlow<String?> = _note

    fun open(context: Context) {
        file = AtomicFile(File(context.filesDir, "plan.pb"))
        _plan.value = file.read(WatchPlan::parseFrom)
    }

    fun save(bytes: ByteArray) {
        val plan = runCatching { WatchPlan.parseFrom(bytes) }.getOrNull() ?: return
        file.write(bytes)
        _plan.value = plan
        _note.value = null
    }

    fun problem(text: String) {
        _note.value = text
    }

    /** Asks the phone for the newest plan. The answer comes to [PhoneListener]. */
    suspend fun refresh(context: Context) {
        val before = _plan.value
        _note.value = "Asking the phone…"
        try {
            val near = withContext(Dispatchers.IO) {
                // What came while this app couldn't be told, such as before it was installed.
                val uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(WatchLink.PLAN).build()
                val items = Tasks.await(Wearable.getDataClient(context).getDataItems(uri))
                val latest = try {
                    items.mapNotNull { it.data }.mapNotNull { runCatching { WatchPlan.parseFrom(it) }.getOrNull() }.maxByOrNull { it.date }
                } finally {
                    items.release()
                }
                if (latest != null && latest != before && latest.date >= before?.date.orEmpty()) save(latest.toByteArray())
                val nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes)
                for (node in nodes) Tasks.await(Wearable.getMessageClient(context).sendMessage(node.id, WatchLink.REFRESH, null))
                nodes.isNotEmpty()
            }
            if (!near) {
                _note.value = "The phone isn't connected."
                return
            }
            // The phone sends nothing when the plan hasn't changed, so silence is fine if there is one.
            _note.value = _note.value ?: "Asking the phone…"
            delay(ANSWER_MS)
            if (_note.value == "Asking the phone…") {
                _note.value = if (today() == null) "The phone didn't answer." else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("Plans", "Can't ask the phone: ${e.message}")
            _note.value = "Can't reach the phone."
        }
    }

    /** The plan, unless it is an old one. */
    fun today(): WatchPlan? = _plan.value?.takeIf { it.date == LocalDate.now().toString() }

    private const val ANSWER_MS = 20_000L
}

/** The plan being followed, or null. Saved at every change. */
object Runs {
    private lateinit var file: AtomicFile
    private val _run = MutableStateFlow<Run?>(null)
    val run: StateFlow<Run?> = _run

    fun open(context: Context) {
        file = AtomicFile(File(context.filesDir, "run.pb"))
        // One that ended while the watch was off is not worth coming back to.
        _run.value = file.read(WatchRun::parseFrom)?.let(Run::of)?.takeIf { !it.at(System.currentTimeMillis()).over }
    }

    fun change(to: (Run?) -> Run?) {
        val run = _run.updateAndGet(to)
        if (run == null) file.delete() else file.write(run.toProto().toByteArray())
    }
}

private fun <T> AtomicFile.read(parse: (ByteArray) -> T): T? = runCatching { parse(readFully()) }.getOrNull()

private fun AtomicFile.write(bytes: ByteArray) {
    val out = startWrite()
    try {
        out.write(bytes)
        finishWrite(out)
    } catch (e: Exception) {
        failWrite(out)
        throw e
    }
}

/** Receives plans from the phone, also while this app is closed. */
class PhoneListener : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        for (event in events) {
            if (event.type == DataEvent.TYPE_CHANGED && event.dataItem.uri.path == WatchLink.PLAN) {
                event.dataItem.data?.let(Plans::save)
            }
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == WatchLink.PROBLEM) Plans.problem(String(event.data))
    }
}
