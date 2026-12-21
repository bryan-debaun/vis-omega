package dev.bryandebaun.visomega

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings as SystemSettings

/** Android's "unrestricted" battery setting, which keeps the network open to [NightlySync]. */
object BackgroundAccess {
    fun allowed(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    /** Opens Android's own yes-or-no dialog. Google Play restricts this, but the app isn't on Play. */
    @SuppressLint("BatteryLife")
    fun request(context: Context) = Intent(
        SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
}
