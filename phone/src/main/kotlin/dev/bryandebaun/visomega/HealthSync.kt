package dev.bryandebaun.visomega

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.Period
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.reflect.KClass

/** Reads what Health Connect has and sends it to the hub. */
class HealthSync(private val client: HealthConnectClient, private val zone: ZoneId = ZoneId.systemDefault()) {

    /** Everything since [since] the hub has a tracker for, as entries. */
    suspend fun drafts(since: Instant, now: Instant, granted: Set<String>): List<Draft> = buildList {
        fun allowed(type: KClass<out Record>) = HealthPermission.getReadPermission(type) in granted

        if (allowed(ExerciseSessionRecord::class)) {
            for (s in readAll(ExerciseSessionRecord::class, since)) {
                val source = Entries.source(s.metadata.dataOrigin.packageName)
                val minutes = Duration.between(s.startTime, s.endTime).toMinutes().toDouble()
                if (Entries.usable(minutes)) {
                    add(Draft(Entries.id("workout", s.metadata.id, "minutes"), "workout", "minutes", minutes, s.startTime, source))
                }
                if (allowed(DistanceRecord::class)) {
                    // Only what the same app recorded, so the phone's own step distance isn't added in.
                    val km = client.aggregate(
                        AggregateRequest(
                            setOf(DistanceRecord.DISTANCE_TOTAL),
                            TimeRangeFilter.between(s.startTime, s.endTime),
                            setOf(s.metadata.dataOrigin),
                        ),
                    )[DistanceRecord.DISTANCE_TOTAL]?.inKilometers
                    if (km != null && Entries.usable(km)) {
                        val rounded = Math.round(km * 100) / 100.0
                        add(Draft(Entries.id("workout", s.metadata.id, "distance"), "workout", "distance", rounded, s.startTime, source))
                    }
                }
            }
        }

        if (allowed(SleepSessionRecord::class)) {
            for (s in readAll(SleepSessionRecord::class, since)) {
                val asleep = client.aggregate(
                    AggregateRequest(
                        setOf(SleepSessionRecord.SLEEP_DURATION_TOTAL),
                        TimeRangeFilter.between(s.startTime, s.endTime),
                        setOf(s.metadata.dataOrigin),
                    ),
                )[SleepSessionRecord.SLEEP_DURATION_TOTAL] ?: Duration.between(s.startTime, s.endTime)
                val minutes = asleep.toMinutes().toDouble()
                // Dated by waking up, so a night counts toward the morning after it.
                if (Entries.usable(minutes)) {
                    add(Draft(Entries.id("sleep", s.metadata.id), "sleep", "minutes", minutes, s.endTime, Entries.source(s.metadata.dataOrigin.packageName)))
                }
            }
        }

        if (allowed(WeightRecord::class)) {
            for (r in readAll(WeightRecord::class, since)) {
                val lb = Entries.pounds(r.weight.inKilograms)
                if (Entries.usable(lb)) {
                    add(Draft(Entries.id("weight", r.metadata.id), "weight", "weight", lb, r.time, Entries.source(r.metadata.dataOrigin.packageName)))
                }
            }
        }

        if (allowed(RestingHeartRateRecord::class)) {
            for (r in readAll(RestingHeartRateRecord::class, since)) {
                val bpm = r.beatsPerMinute.toDouble()
                if (Entries.usable(bpm)) {
                    add(Draft(Entries.id("resting_hr", r.metadata.id), "resting_hr", "bpm", bpm, r.time, Entries.source(r.metadata.dataOrigin.packageName)))
                }
            }
        }

        if (allowed(HeartRateVariabilityRmssdRecord::class)) {
            for (r in readAll(HeartRateVariabilityRmssdRecord::class, since)) {
                val ms = r.heartRateVariabilityMillis
                if (Entries.usable(ms)) {
                    add(Draft(Entries.id("hrv", r.metadata.id), "hrv", "rmssd", ms, r.time, Entries.source(r.metadata.dataOrigin.packageName)))
                }
            }
        }

        if (allowed(StepsRecord::class)) {
            // Health Connect's daily total already settles the watch and the phone counting the same
            // steps, so this is the number to send, not each app's records.
            val buckets = client.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(
                        since.atZone(zone).toLocalDate().atStartOfDay(),
                        LocalDateTime.ofInstant(now, zone),
                    ),
                    timeRangeSlicer = Period.ofDays(1),
                ),
            )
            for (bucket in buckets) {
                val steps = bucket.result[StepsRecord.COUNT_TOTAL]?.toDouble() ?: continue
                val date = bucket.startTime.toLocalDate()
                if (Entries.usable(steps)) {
                    val day = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
                    add(Draft(Entries.id("steps", day, steps.toLong()), "steps", "steps", steps, Entries.stepsTime(date, zone, now), "health-connect"))
                }
            }
        }
    }

    private suspend fun <T : Record> readAll(type: KClass<T>, since: Instant): List<T> {
        val out = mutableListOf<T>()
        var page: String? = null
        do {
            val response = client.readRecords(ReadRecordsRequest(type, TimeRangeFilter.after(since), pageToken = page))
            out += response.records
            page = response.pageToken?.takeIf { it.isNotEmpty() }
        } while (page != null)
        return out
    }

    companion object {
        /** How far back the first sync reaches. Health Connect keeps 30 days for a new app. */
        private val FIRST_SYNC: Duration = Duration.ofDays(30)

        /** Watches and scales can upload late, so every sync looks this far behind the last one. */
        private val OVERLAP: Duration = Duration.ofDays(2)

        val PERMISSIONS: Set<String> = setOf(
            ExerciseSessionRecord::class,
            DistanceRecord::class,
            SleepSessionRecord::class,
            WeightRecord::class,
            RestingHeartRateRecord::class,
            HeartRateVariabilityRmssdRecord::class,
            StepsRecord::class,
        ).map { HealthPermission.getReadPermission(it) }.toSet() +
            HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND

        /**
         * One sync, from the screen or the background. Returns a line saying what happened, and
         * keeps it for the screen. Throws if the hub could not be reached, so the worker retries.
         */
        suspend fun run(context: Context): String {
            val settings = Settings(context)
            if (!settings.configured) return "Not connected to a hub yet."
            if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) {
                return "Health Connect is not available on this phone."
            }
            val client = HealthConnectClient.getOrCreate(context)
            val granted = client.permissionController.getGrantedPermissions()
            val started = Instant.now()
            val since = settings.lastSync?.minus(OVERLAP) ?: started.minus(FIRST_SYNC)
            val drafts = HealthSync(client).drafts(since, started, granted)

            val hub = settings.hub()
            var failed = 0
            for (draft in drafts) {
                try {
                    hub.log(draft)
                } catch (e: com.connectrpc.ConnectException) {
                    // The hub refusing one entry (say, a tracker it no longer has) shouldn't stop the rest.
                    if (e.code == com.connectrpc.Code.UNAVAILABLE || e.code == com.connectrpc.Code.UNAUTHENTICATED) throw e
                    failed++
                }
            }
            settings.lastSync = started
            val time = LocalDateTime.ofInstant(started, ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("MMM d, h:mm a"))
            val report = buildString {
                append("Synced $time: ${drafts.size - failed} readings")
                if (failed > 0) append(", $failed refused by the hub")
                val missing = PERMISSIONS.count { it !in granted }
                if (missing > 0) append(". $missing Health Connect permissions are off")
                append('.')
            }
            settings.lastSyncReport = report
            return report
        }
    }
}
