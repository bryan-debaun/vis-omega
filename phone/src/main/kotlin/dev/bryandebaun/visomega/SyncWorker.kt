package dev.bryandebaun.visomega

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/**
 * Sends new Health Connect readings to the hub about every 15 minutes, even with the app
 * closed. That is the shortest interval Android allows, and a sync with nothing new is one small
 * Health Connect query, so it costs little battery. Android holds it back while the phone lies
 * unused; [NightlySync] covers the end of the day.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        HealthSync.run(applicationContext)
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Usually the hub is unreachable, such as when the phone is away from home. Try later.
        Result.retry()
    }

    companion object {
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints(requiredNetworkType = NetworkType.UNMETERED))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("health-sync", ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
