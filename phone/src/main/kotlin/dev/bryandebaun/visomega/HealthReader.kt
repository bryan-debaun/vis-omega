package dev.bryandebaun.visomega

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Period
import java.time.ZoneId
import kotlin.reflect.KClass

/** What one kind of record looks like on this phone: how much there is, and who wrote it. */
data class Coverage(val type: String, val count: Int, val sources: Set<String>)

class HealthReader(private val client: HealthConnectClient) {

    private val zone: ZoneId = ZoneId.systemDefault()

    suspend fun granted(): Set<String> = client.permissionController.getGrantedPermissions()

    /** Counts records of every type we were allowed to read. */
    suspend fun coverage(days: Long, granted: Set<String>): List<Coverage> =
        TYPES.filter { HealthPermission.getReadPermission(it) in granted }
            .map { type ->
                val records = readAll(type, days)
                Coverage(
                    type = type.simpleName.orEmpty().removeSuffix("Record"),
                    count = records.size,
                    sources = records.map { it.metadata.dataOrigin.packageName }.toSet(),
                )
            }

    /** One CSV row per workout. */
    suspend fun workoutsCsv(days: Long, granted: Set<String>): String {
        val header = listOf("start", "activity", "minutes", "distance_km", "avg_bpm", "max_bpm", "title", "source")
        val metrics = buildSet {
            if (HealthPermission.getReadPermission(DistanceRecord::class) in granted) add(DistanceRecord.DISTANCE_TOTAL)
            if (HealthPermission.getReadPermission(HeartRateRecord::class) in granted) {
                add(HeartRateRecord.BPM_AVG)
                add(HeartRateRecord.BPM_MAX)
            }
        }
        val sessions =
            if (HealthPermission.getReadPermission(ExerciseSessionRecord::class) in granted) {
                readAll(ExerciseSessionRecord::class, days)
            } else {
                emptyList()
            }
        val rows = sessions.map { s ->
            val stats = if (metrics.isEmpty()) null else client.aggregate(
                AggregateRequest(metrics, TimeRangeFilter.between(s.startTime, s.endTime)),
            )
            listOf(
                s.startTime.atZone(zone).toLocalDateTime(),
                activityName(s.exerciseType) ?: "other (${s.exerciseType})",
                Duration.between(s.startTime, s.endTime).toMinutes(),
                stats?.get(DistanceRecord.DISTANCE_TOTAL)?.inKilometers,
                stats?.get(HeartRateRecord.BPM_AVG),
                stats?.get(HeartRateRecord.BPM_MAX),
                s.title,
                s.metadata.dataOrigin.packageName,
            )
        }
        return csv(header, rows)
    }

    /** One CSV row per day that has any data. */
    suspend fun dailyCsv(days: Long, granted: Set<String>): String {
        val columns = listOf(
            Triple("steps", StepsRecord::class, StepsRecord.COUNT_TOTAL),
            Triple("sleep_minutes", SleepSessionRecord::class, SleepSessionRecord.SLEEP_DURATION_TOTAL),
            Triple("resting_bpm", RestingHeartRateRecord::class, RestingHeartRateRecord.BPM_AVG),
            Triple("weight_kg", WeightRecord::class, WeightRecord.WEIGHT_AVG),
            Triple("energy_kcal", NutritionRecord::class, NutritionRecord.ENERGY_TOTAL),
            Triple("protein_g", NutritionRecord::class, NutritionRecord.PROTEIN_TOTAL),
            Triple("water_l", HydrationRecord::class, HydrationRecord.VOLUME_TOTAL),
        ).filter { (_, type, _) -> HealthPermission.getReadPermission(type) in granted }
        val header = listOf("date") + columns.map { it.first }
        if (columns.isEmpty()) return csv(header, emptyList())

        val today = LocalDate.now(zone)
        val buckets = client.aggregateGroupByPeriod(
            AggregateGroupByPeriodRequest(
                metrics = columns.map { it.third }.toSet(),
                timeRangeFilter = TimeRangeFilter.between(
                    today.minusDays(days - 1).atStartOfDay(),
                    LocalDateTime.now(zone),
                ),
                timeRangeSlicer = Period.ofDays(1),
            ),
        )
        val sleep = if (columns.any { it.first == "sleep_minutes" }) sleepByWakeDay(days) else emptyMap()
        val rows = buckets.map { bucket ->
            val r = bucket.result
            val date = bucket.startTime.toLocalDate()
            listOf<Any?>(date) + columns.map { (name, _, _) ->
                when (name) {
                    "steps" -> r[StepsRecord.COUNT_TOTAL]
                    "sleep_minutes" -> sleep[date]
                    "resting_bpm" -> r[RestingHeartRateRecord.BPM_AVG]
                    "weight_kg" -> r[WeightRecord.WEIGHT_AVG]?.inKilograms
                    "energy_kcal" -> r[NutritionRecord.ENERGY_TOTAL]?.inKilocalories
                    "protein_g" -> r[NutritionRecord.PROTEIN_TOTAL]?.inGrams
                    else -> r[HydrationRecord.VOLUME_TOTAL]?.inLiters
                }
            }
        }
        return csv(header, rows)
    }

    /** Minutes asleep, counted on the day you woke up, so a night is not split at midnight. */
    private suspend fun sleepByWakeDay(days: Long): Map<LocalDate, Long> =
        readAll(SleepSessionRecord::class, days)
            .groupBy { it.endTime.atZone(zone).toLocalDate() }
            .mapValues { (_, sessions) ->
                sessions.sumOf { s ->
                    client.aggregate(
                        AggregateRequest(
                            setOf(SleepSessionRecord.SLEEP_DURATION_TOTAL),
                            TimeRangeFilter.between(s.startTime, s.endTime),
                        ),
                    )[SleepSessionRecord.SLEEP_DURATION_TOTAL]?.toMinutes() ?: 0L
                }
            }

    private suspend fun <T : Record> readAll(type: KClass<T>, days: Long): List<T> {
        val from = LocalDate.now(zone).minusDays(days - 1).atStartOfDay(zone).toInstant()
        val out = mutableListOf<T>()
        var page: String? = null
        do {
            val response = client.readRecords(
                ReadRecordsRequest(type, TimeRangeFilter.after(from), pageToken = page),
            )
            out += response.records
            page = response.pageToken?.takeIf { it.isNotEmpty() }
        } while (page != null)
        return out
    }

    companion object {
        val TYPES: List<KClass<out Record>> = listOf(
            ExerciseSessionRecord::class,
            StepsRecord::class,
            DistanceRecord::class,
            HeartRateRecord::class,
            RestingHeartRateRecord::class,
            HeartRateVariabilityRmssdRecord::class,
            Vo2MaxRecord::class,
            SleepSessionRecord::class,
            WeightRecord::class,
            NutritionRecord::class,
            HydrationRecord::class,
        )

        val PERMISSIONS: Set<String> = TYPES.map { HealthPermission.getReadPermission(it) }.toSet()

        /** The hub's name for a kind of workout, matching its trackers.json where it has one. */
        fun activityName(type: Int): String? = when (type) {
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING -> "running"
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "treadmill"
            ExerciseSessionRecord.EXERCISE_TYPE_SOCCER -> "soccer"
            ExerciseSessionRecord.EXERCISE_TYPE_GOLF -> "golf"
            ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE -> "erging"
            ExerciseSessionRecord.EXERCISE_TYPE_ROWING -> "rowing"
            ExerciseSessionRecord.EXERCISE_TYPE_BIKING -> "cycling"
            ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "indoor cycling"
            ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS -> "calisthenics"
            ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING -> "strength"
            ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "walking"
            ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "hiking"
            ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL,
            ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER,
            -> "swimming"
            else -> null
        }

        fun csv(header: List<String>, rows: List<List<Any?>>): String =
            (listOf(header) + rows).joinToString("\n", postfix = "\n") { row ->
                row.joinToString(",") { cell ->
                    val text = cell?.toString().orEmpty()
                    if (text.any { it in ",\"\n\r" }) "\"" + text.replace("\"", "\"\"") + "\"" else text
                }
            }
    }
}
