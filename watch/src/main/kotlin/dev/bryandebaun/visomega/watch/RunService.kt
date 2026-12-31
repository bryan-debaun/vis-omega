package dev.bryandebaun.visomega.watch

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import dev.bryandebaun.visomega.v1.StepKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Counts the blocks down and buzzes when one ends, whichever app is on the screen. It records nothing:
 * a watch can only record one workout at a time, and that is left to the watch's own app.
 */
class RunService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "visomega:run")
            .apply { setReferenceCounted(false) }
    }
    private val vibrator by lazy { getSystemService(VibratorManager::class.java).defaultVibrator }
    private var following: Job? = null
    private var announced: Int? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Plan being followed", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(NOTIFICATION, notification(Runs.run.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: IllegalStateException) {
            // Android restarted it in the background and doesn't allow this. Opening the app goes on.
            Log.w("RunService", "Can't go on in the background: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (following == null) following = scope.launch { follow() }
        return START_STICKY
    }

    private suspend fun follow(): Nothing = Runs.run.collectLatest { saved ->
        val run = saved?.at(System.currentTimeMillis())
        if (run != saved) {
            Runs.change { it?.at(System.currentTimeMillis()) } // Comes back here with the new block.
            return@collectLatest
        }
        if (run == null || run.over) {
            if (run != null) buzz(DONE)
            stop()
            return@collectLatest
        }
        if (run.step != announced) {
            announced = run.step
            buzz(if (run.now?.kind == StepKind.STEP_KIND_WORK) WORK else EASY)
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(run))
        if (run.pausedAt != null) {
            awake.release()
            return@collectLatest
        }
        awake.acquire(run.left(System.currentTimeMillis()) + 60_000)
        var count = run.nextCount(System.currentTimeMillis())
        while (count != null) {
            delay(run.left(System.currentTimeMillis()) - count * 1000L)
            buzz(if (count > Run.COUNT_HARD) COUNT else COUNT_HARD)
            count = (count - 1).takeIf { it > 0 }
        }
        while (run.left(System.currentTimeMillis()) > 0) delay(run.left(System.currentTimeMillis()))
        Runs.change { it?.at(System.currentTimeMillis()) }
    }

    private fun stop() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        awake.release()
        super.onDestroy()
    }

    /** As an alarm, because Android mutes other buzzing from an app that isn't on the screen. */
    private fun buzz(pattern: LongArray) = vibrator.vibrate(
        VibrationEffect.createWaveform(pattern, -1),
        VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
    )

    /** Also puts an icon on the watch face that leads back here. */
    private fun notification(run: Run?) = NotificationCompat.Builder(this, CHANNEL).run {
        val open = PendingIntent.getActivity(
            this@RunService,
            0,
            Intent(this@RunService, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = run?.title() ?: getString(R.string.app_name)
        setSmallIcon(R.drawable.play)
        setContentTitle(title)
        setContentIntent(open)
        setCategory(NotificationCompat.CATEGORY_WORKOUT)
        setOngoing(true)
        if (run != null && !run.over) {
            // The watch face counts by its own clock, which starts when the watch does.
            val offset = SystemClock.elapsedRealtime() - System.currentTimeMillis()
            val end = run.beganAt + run.length + offset
            OngoingActivity.Builder(this@RunService, NOTIFICATION, this)
                .setStaticIcon(R.drawable.play)
                .setTouchIntent(open)
                .setStatus(
                    Status.Builder().addTemplate("#name# #time#")
                        .addPart("name", Status.TextPart(title))
                        .addPart("time", run.pausedAt?.let { Status.TimerPart(end, it + offset) } ?: Status.TimerPart(end))
                        .build(),
                )
                .build()
                .apply(this@RunService)
        }
        build()
    }

    companion object {
        private const val CHANNEL = "run"
        private const val NOTIFICATION = 1

        // Off, on, off, on… in milliseconds. Two long ones to go, one to ease off.
        private val WORK = longArrayOf(0, 450, 200, 450)
        private val EASY = longArrayOf(0, 700)
        private val COUNT = longArrayOf(0, 100)
        private val COUNT_HARD = longArrayOf(0, 150, 100, 150)
        private val DONE = longArrayOf(0, 300, 150, 300, 150, 800)

        fun start(context: Context) {
            context.startForegroundService(Intent(context, RunService::class.java))
        }
    }
}
