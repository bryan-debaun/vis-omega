package dev.bryandebaun.visomega

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.changes.UpsertionChange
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
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Period
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.reflect.KClass

/** Reads what Health Connect has and turns it into hub entries. */
class HealthSync(private val client: HealthConnectClient, private val zone: ZoneId = ZoneId.systemDefault()) {

    /** Everything recorded since [since], for the first sync. */
    suspend fun everythingSince(since: Instant, now: Instant, types: Set<KClass<out Record>>): List<Draft> =
        buildList {
            for (type in types - StepsRecord::class) {
                for (record in readAll(type, since)) addAll(convert(record))
            }
            if (StepsRecord::class in types) {
                addAll(steps(since.atZone(zone).toLocalDate(), now.atZone(zone).toLocalDate(), now))
            }
        }

    /**
     * What was added or changed since [token], whenever it happened: a scale that uploads three
     * weeks of weigh-ins today shows up today. Null if the token has expired (Health Connect keeps
     * them for 30 days), and a full sync is needed instead.
     */
    suspend fun changesSince(token: String, now: Instant): Pair<List<Draft>, String>? {
        val drafts = mutableListOf<Draft>()
        val stepDays = sortedSetOf<LocalDate>()
        var next = token
        do {
            val response = client.getChanges(next)
            if (response.changesTokenExpired) return null
            for (change in response.changes) {
                val record = (change as? UpsertionChange)?.record ?: continue
                // A step record only moves the day's total, so recount the day rather than send it.
                if (record is StepsRecord) {
                    stepDays += record.startTime.atZone(zone).toLocalDate()
                    stepDays += record.endTime.atZone(zone).toLocalDate()
                } else {
                    drafts += convert(record)
                }
            }
            next = response.nextChangesToken
        } while (response.hasMore)
        for (day in stepDays) drafts += steps(day, day, now)
        return drafts to next
    }

    suspend fun newToken(types: Set<KClass<out Record>>): String =
        client.getChangesToken(ChangesTokenRequest(types))

    private suspend fun convert(record: Record): List<Draft> {
        val source = Entries.source(record.metadata.dataOrigin.packageName)
        val id = record.metadata.id
        return when (record) {
            is ExerciseSessionRecord -> buildList {
                val activity = HealthReader.activityName(record.exerciseType).orEmpty()
                val minutes = Duration.between(record.startTime, record.endTime).toMinutes().toDouble()
                if (Entries.usable(minutes)) {
                    add(Draft(Entries.id("workout", id, "minutes"), "workout", "minutes", minutes, record.startTime, source, activity))
                }
                // Only what the same app recorded, so the phone's own step distance isn't added in.
                val km = runCatching {
                    client.aggregate(
                        AggregateRequest(
                            setOf(DistanceRecord.DISTANCE_TOTAL),
                            TimeRangeFilter.between(record.startTime, record.endTime),
                            setOf(record.metadata.dataOrigin),
                        ),
                    )[DistanceRecord.DISTANCE_TOTAL]?.inKilometers
                }.getOrNull()
                if (km != null && Entries.usable(km)) {
                    val rounded = Math.round(km * 100) / 100.0
                    add(Draft(Entries.id("workout", id, "distance"), "workout", "distance", rounded, record.startTime, source, activity))
                }
            }
            is SleepSessionRecord -> {
                val asleep = client.aggregate(
                    AggregateRequest(
                        setOf(SleepSessionRecord.SLEEP_DURATION_TOTAL),
                        TimeRangeFilter.between(record.startTime, record.endTime),
                        setOf(record.metadata.dataOrigin),
                    ),
                )[SleepSessionRecord.SLEEP_DURATION_TOTAL] ?: Duration.between(record.startTime, record.endTime)
                val minutes = asleep.toMinutes().toDouble()
                // Dated by waking up, so a night counts toward the morning after it.
                listOfNotNull(
                    Draft(Entries.id("sleep", id), "sleep", "minutes", minutes, record.endTime, source)
                        .takeIf { Entries.usable(minutes) },
                )
            }
            is WeightRecord -> {
                val lb = Entries.pounds(record.weight.inKilograms)
                listOfNotNull(
                    Draft(Entries.id("weight", id), "weight", "weight", lb, record.time, source)
                        .takeIf { Entries.usable(lb) },
                )
            }
            is RestingHeartRateRecord -> {
                val bpm = record.beatsPerMinute.toDouble()
                listOfNotNull(
                    Draft(Entries.id("resting_hr", id), "resting_hr", "bpm", bpm, record.time, source)
                        .takeIf { Entries.usable(bpm) },
                )
            }
            is HeartRateVariabilityRmssdRecord -> {
                val ms = record.heartRateVariabilityMillis
                listOfNotNull(
                    Draft(Entries.id("hrv", id), "hrv", "rmssd", ms, record.time, source)
                        .takeIf { Entries.usable(ms) },
                )
            }
            else -> emptyList()
        }
    }

    /**
     * Daily step totals. Health Connect's total already settles the watch and the phone counting
     * the same steps, so it's the number to send, not each app's records.
     */
    private suspend fun steps(from: LocalDate, to: LocalDate, now: Instant): List<Draft> {
        val end = minOf(LocalDateTime.ofInstant(now, zone), to.plusDays(1).atStartOfDay())
        if (!end.isAfter(from.atStartOfDay())) return emptyList()
        val buckets = client.aggregateGroupByPeriod(
            AggregateGroupByPeriodRequest(
                metrics = setOf(StepsRecord.COUNT_TOTAL),
                timeRangeFilter = TimeRangeFilter.between(from.atStartOfDay(), end),
                timeRangeSlicer = Period.ofDays(1),
            ),
        )
        return buckets.mapNotNull { bucket ->
            val steps = bucket.result[StepsRecord.COUNT_TOTAL]?.toDouble()
            val date = bucket.startTime.toLocalDate()
            if (steps == null || !Entries.usable(steps)) return@mapNotNull null
            val day = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
            Draft(Entries.id("steps", day, steps.toLong()), "steps", "steps", steps, Entries.stepsTime(date, zone, now), "health-connect")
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

        private val TYPES: List<KClass<out Record>> = listOf(
            ExerciseSessionRecord::class,
            SleepSessionRecord::class,
            WeightRecord::class,
            RestingHeartRateRecord::class,
            HeartRateVariabilityRmssdRecord::class,
            StepsRecord::class,
        )

        val PERMISSIONS: Set<String> =
            (TYPES + DistanceRecord::class).map { HealthPermission.getReadPermission(it) }.toSet() +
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
            val types = TYPES.filter { HealthPermission.getReadPermission(it) in granted }.toSet()
            if (types.isEmpty()) return "Nothing to sync: allow Health Connect in Settings."
            val typesKey = types.mapNotNull { it.simpleName }.sorted().joinToString(",")
            val sync = HealthSync(client)
            val now = Instant.now()

            // A token only covers the types it was made for, so allowing a new one means a full sync.
            val saved = settings.changesToken?.takeIf { settings.changesTypes == typesKey }
            val incremental = saved?.let { sync.changesSince(it, now) }
            val (drafts, token) = incremental ?: run {
                // Taken before reading, so nothing written during the read is missed next time.
                val fresh = sync.newToken(types)
                sync.everythingSince(now.minus(FIRST_SYNC), now, types) to fresh
            }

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
            // Only now, so a sync that failed halfway is tried again from the same point.
            settings.changesToken = token
            settings.changesTypes = typesKey
            settings.lastSync = now

            val time = LocalDateTime.ofInstant(now, ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("MMM d, h:mm a"))
            val report = buildString {
                append("Synced $time: ")
                val sent = drafts.size - failed
                append(if (sent == 0) "nothing new" else "$sent ${if (sent == 1) "reading" else "readings"}")
                if (incremental == null) append(" from the last 30 days")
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
