package dev.bryandebaun.visomega

import android.content.Context
import java.time.Instant

/** Where the hub is and the token it wants. Kept in app storage, which is not backed up. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("hub", Context.MODE_PRIVATE)

    var address: String
        get() = prefs.getString("address", null) ?: DEFAULT_ADDRESS
        set(value) = prefs.edit().putString("address", value).apply()

    var token: String
        get() = prefs.getString("token", null).orEmpty()
        set(value) = prefs.edit().putString("token", value).apply()

    /** Whether distances are shown and typed in miles. The hub always keeps kilometers. */
    var miles: Boolean
        get() = prefs.getBoolean("miles", true)
        set(value) = prefs.edit().putBoolean("miles", value).apply()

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

    /** How the last 9 PM sync went, including when it failed. */
    var nightlyReport: String
        get() = prefs.getString("nightlyReport", null).orEmpty()
        set(value) = prefs.edit().putString("nightlyReport", value).apply()

    /** How the last copy to the hub's archive went. */
    var archiveReport: String
        get() = prefs.getString("archiveReport", null).orEmpty()
        set(value) = prefs.edit().putString("archiveReport", value).apply()

    /**
     * The archive's bookmark for one record type. Kept apart for all history and for the last 30
     * days, so allowing history later reads that type again from the start.
     */
    fun archiveToken(type: String, allHistory: Boolean): String? = prefs.getString(archiveKey(type, allHistory), null)

    fun setArchiveToken(type: String, allHistory: Boolean, token: String) =
        prefs.edit().putString(archiveKey(type, allHistory), token).apply()

    private fun archiveKey(type: String, allHistory: Boolean) = "archive.$type" + if (allHistory) ".all" else ""

    val configured: Boolean get() = token.isNotEmpty()

    fun hub(): Hub = Hub(address, token)

    companion object {
        const val DEFAULT_ADDRESS = "http://192.168.1.104:8080"
    }
}
