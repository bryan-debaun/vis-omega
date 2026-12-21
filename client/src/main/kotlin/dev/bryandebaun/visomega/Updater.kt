package dev.bryandebaun.visomega

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import dev.bryandebaun.visomega.v1.AppRelease
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Updates this app from the hub. Downloading and installing are apart, because installing closes the
 * app: the caller picks a moment when nobody is looking at it.
 *
 * Android lets an app update itself without asking once "install unknown apps" is on for it: see
 * [allowed]. It may still want a person's OK. It also only accepts a build
 * signed with the same key, so nothing else on the network can slip one in.
 *
 * [app] is the hub's name for it, "phone" or "tv".
 */
class Updater(context: Context, private val app: String) {
    private val context = context.applicationContext
    private val installer = this.context.packageManager.packageInstaller
    private val prefs = prefs(this.context)

    private val info = this.context.packageManager.getPackageInfo(this.context.packageName, 0)
    val versionName: String = info.versionName.orEmpty()

    /** The hub's newest version, or null when this is it. */
    suspend fun newer(hub: Hub): AppRelease? =
        hub.release(app)?.takeIf { it.versionCode > info.longVersionCode }

    /** Whether Android would ask, or turned this version down before. */
    fun needsPerson(release: AppRelease): Boolean =
        !allowed(context) || prefs.getLong(REFUSED, 0) == release.versionCode

    /** Downloads [release], unless it already was. If it stops part way, nothing is kept. */
    suspend fun download(hub: Hub, release: AppRelease, onProgress: (percent: Int) -> Unit = {}) = one.withLock {
        if (downloaded(release.versionCode) != null) return@withLock
        withContext(Dispatchers.IO) {
            // Whatever is left of older tries.
            for (old in installer.mySessions) runCatching { installer.abandonSession(old.sessionId) }
            val params = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setSize(release.size)
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            try {
                installer.openSession(id).use { session ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    session.openWrite("app.apk", 0, release.size).use { file ->
                        val out = DigestOutputStream(file, digest)
                        hub.download(release.path, out) { onProgress((it * 100 / release.size).toInt()) }
                        out.flush()
                        session.fsync(file)
                    }
                    check(hex(digest.digest()) == release.sha256) { "The download was damaged. Try again." }
                }
            } catch (e: Throwable) {
                runCatching { installer.abandonSession(id) }
                throw e
            }
            prefs.edit().putInt(SESSION, id).putLong(VERSION, release.versionCode).commit()
        }
    }

    /**
     * Installs what [download] fetched, if anything, which closes this app. Pass [ask] only while
     * the app is on screen: it lets Android's prompt open. Otherwise the version waits for a person.
     */
    fun install(ask: Boolean) {
        val version = prefs.getLong(VERSION, 0)
        if (version <= info.longVersionCode) return
        val id = downloaded(version) ?: return
        // Forgotten first, because Android takes a session only once.
        prefs.edit().remove(SESSION).remove(VERSION).commit()
        problem.value = null
        val result = PendingIntent.getBroadcast(
            context,
            id,
            Intent(context, UpdateReceiver::class.java).putExtra(VERSION, version).putExtra(ASK, ask),
            // Android fills in how it went.
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
        )
        installer.openSession(id).use { it.commit(result.intentSender) }
    }

    private fun downloaded(version: Long): Int? =
        prefs.getInt(SESSION, 0).takeIf { it != 0 && prefs.getLong(VERSION, 0) == version && installer.getSessionInfo(it) != null }

    companion object {
        internal const val TAG = "VisOmega"
        internal const val VERSION = "version"
        internal const val ASK = "ask"
        internal const val REFUSED = "refused"
        private const val SESSION = "session"
        private val one = Mutex()
        internal val problem = MutableStateFlow<String?>(null)

        /** Why the last install did not work, for the screen that asked for it. */
        val problems: StateFlow<String?> = problem

        /** Whether "install unknown apps" is on for this app. */
        fun allowed(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

        /** Android's screen with that switch. */
        fun allowScreen(context: Context): Intent =
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

        internal fun prefs(context: Context) = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}

/** Hears from Android how an install went. After a success, this already runs in the new version. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val version = intent.getLongExtra(Updater.VERSION, 0)
        val prefs = Updater.prefs(context)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> {
                Log.i(Updater.TAG, "updated to $version")
                prefs.edit().remove(Updater.REFUSED).apply()
            }
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") // The replacement needs Android 13, and TVs can be older.
                val prompt = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (intent.getBooleanExtra(Updater.ASK, false) && prompt != null) {
                    context.startActivity(prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else {
                    Log.i(Updater.TAG, "version $version needs a person's OK")
                    prefs.edit().putLong(Updater.REFUSED, version).apply()
                    val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0)
                    runCatching { context.packageManager.packageInstaller.abandonSession(id) }
                }
            }
            else -> {
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Log.w(Updater.TAG, "version $version was not installed: $status $why")
                // Not tried again by itself, or it would download again every few minutes.
                prefs.edit().putLong(Updater.REFUSED, version).apply()
                Updater.problem.value =
                    if (status == PackageInstaller.STATUS_FAILURE_ABORTED) "The update was cancelled."
                    else "Android did not install the update. ${why.orEmpty()}".trim()
            }
        }
    }
}
