package dev.bryandebaun.visomega

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** An entry to send to the hub, before it becomes a protobuf message. */
data class Draft(
    val id: String,
    val trackerId: String,
    val metricId: String,
    val value: Double,
    val at: Instant,
    val source: String,
)

/** Turns Health Connect readings into hub entries. Plain functions, so they can be tested. */
object Entries {
    private const val POUNDS_PER_KG = 2.2046226218

    /**
     * The same reading always gets the same id, and the hub records an id only once. So syncing
     * the same days again, or from the background and the screen at once, never counts twice.
     */
    fun id(vararg parts: Any): String =
        UUID.nameUUIDFromBytes("vis-omega:${parts.joinToString(":")}".toByteArray()).toString()

    /** A short name for the app that wrote a record, because the hub keeps sources apart. */
    fun source(packageName: String): String = when {
        packageName == "com.fitbit.FitbitMobile" -> "fitbit"
        packageName.startsWith("com.google.android.apps.fitness") -> "google-fit"
        packageName.startsWith("com.android.healthconnect") || packageName == "android" -> "phone"
        else -> packageName
    }

    fun pounds(kg: Double): Double = Math.round(kg * POUNDS_PER_KG * 10) / 10.0

    /**
     * Steps are a running total for a day, so each total is its own entry and the newest one wins.
     * Past days are dated to their last second; today, to now.
     */
    fun stepsTime(date: LocalDate, zone: ZoneId, now: Instant): Instant {
        val lastSecond = date.plusDays(1).atStartOfDay(zone).toInstant().minusSeconds(1)
        return if (lastSecond.isBefore(now)) lastSecond else now
    }

    /** Values the hub would refuse: it takes only numbers above zero. */
    fun usable(value: Double?): Boolean = value != null && value.isFinite() && value > 0
}
