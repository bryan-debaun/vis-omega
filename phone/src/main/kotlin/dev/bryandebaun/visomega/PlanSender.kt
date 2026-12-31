package dev.bryandebaun.visomega

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.bryandebaun.visomega.v1.GetBriefingResponse
import dev.bryandebaun.visomega.v1.watchPlan
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Gives today's plan to the watch app. */
object PlanSender {
    /** Does nothing on a phone without a watch: the plan is still on the phone. */
    suspend fun send(context: Context, found: GetBriefingResponse, miles: Boolean) = withContext(Dispatchers.IO) {
        val plan = watchPlan {
            date = LocalDate.now().toString()
            if (found.hasBriefing()) briefing = found.briefing
            this.miles = miles
        }
        val request = PutDataRequest.create(WatchLink.PLAN).setData(plan.toByteArray()).setUrgent()
        try {
            Tasks.await(Wearable.getDataClient(context).putDataItem(request))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("PlanSender", "No plan for the watch: ${e.message}")
        }
    }
}

/** Answers the watch when it asks for today's plan, even while this app is closed. */
class WatchListener : WearableListenerService() {
    // Called on a background thread, and the phone stays awake until it returns.
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WatchLink.REFRESH) return
        val settings = Settings(this)
        val problem = when {
            !settings.configured -> "Set up the phone app first."
            else -> try {
                runBlocking {
                    withTimeout(TIMEOUT_MS) { PlanSender.send(this@WatchListener, settings.hub().briefing(), settings.miles) }
                }
                null
            } catch (e: Exception) {
                Log.i("WatchListener", "No plan from the hub: ${e.message}")
                "The phone can't reach the hub."
            }
        } ?: return
        Wearable.getMessageClient(this).sendMessage(event.sourceNodeId, WatchLink.PROBLEM, problem.toByteArray())
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
    }
}
