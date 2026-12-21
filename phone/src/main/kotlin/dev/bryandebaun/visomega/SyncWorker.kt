package dev.bryandebaun.visomega

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/**
 * Sends new Health Connect readings, and then the raw records, to the hub about every 15 minutes, even with the app
 * closed. That is the shortest interval Android allows, and a sync with nothing new is one small
 * Health Connect query, so it costs little battery. Android holds it back while the phone lies
 * unused; [NightlySync] covers the end of the day.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        HealthSync.run(applicationContext)
        HealthArchive.run(applicationContext)
        // Last, because it ends this process.
        QuietUpdate.run(applicationContext)
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Usually the hub is unreachable, such as when the phone is away from home. The regular
        // sync tries again. A one-off doesn't, so that asking again starts it at once.
        if (ONCE in tags) Result.failure() else Result.retry()
    }

    companion object {
        private const val ONCE = "once"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints(requiredNetworkType = NetworkType.UNMETERED))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("health-sync", ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        /** Runs once, now, and carries on if the app is closed. */
        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .addTag(ONCE)
                .setConstraints(Constraints(requiredNetworkType = NetworkType.UNMETERED))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("health-sync-now", ExistingWorkPolicy.KEEP, request)
        }
    }
}
