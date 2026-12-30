package dev.bryandebaun.visomega

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.connectrpc.ConnectException
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Copies every Health Connect record to the hub in full, for uses nobody has thought of yet.
 * [HealthSync] makes the few numbers the trackers need; this keeps everything else.
 *
 * Each type has its own bookmark, so allowing a new one later fetches only that type. Android stops
 * background work after about 10 minutes and a year of heart rate takes longer, so a first copy
 * notes how far it got and the next run carries on. The hub records a version once, so reading a
 * few records twice does no harm.
 */
class HealthArchive(private val client: HealthConnectClient, private val hub: Hub, private val settings: Settings) {
    private var sent = 0

    private suspend fun copy(type: KClass<out Record>, allHistory: Boolean) {
        val name = name(type)
        val bookmark = settings.archiveToken(name, allHistory)
        if (bookmark == null || !copyChanges(name, bookmark, allHistory)) copyAll(type, allHistory)
    }

    private suspend fun copyAll(type: KClass<out Record>, allHistory: Boolean) {
        val name = name(type)
        val started = settings.archiveCopy(name, allHistory)
        // Taken before the first read, so nothing written during the copy is missed after it.
        val token = started?.token ?: client.getChangesToken(ChangesTokenRequest(setOf(type)))
        val from = started?.reached ?: Instant.EPOCH
        if (started != null) Log.i(TAG, "archive: $name carries on from $from")
        var page: String? = null
        do {
            // Without permission for history, Health Connect returns only its last 30 days.
            val response = client.readRecords(
                ReadRecordsRequest(
                    type,
                    TimeRangeFilter.after(from),
                    ascendingOrder = true,
                    pageSize = PAGE,
                    pageToken = page,
                ),
            )
            val records = response.records.map(::raw)
            send(name, records, emptyList())
            records.lastOrNull()?.let { settings.setArchiveCopy(name, allHistory, ArchiveCopy(token, it.start)) }
            page = response.pageToken?.takeIf { it.isNotEmpty() }
        } while (page != null)
        settings.setArchiveToken(name, allHistory, token)
    }

    /** False if the bookmark is too old, and everything has to be read again. */
    private suspend fun copyChanges(name: String, bookmark: String, allHistory: Boolean): Boolean {
        var token = bookmark
        do {
            val response = client.getChanges(token)
            if (response.changesTokenExpired) return false
            val records = response.changes.filterIsInstance<UpsertionChange>().map { raw(it.record) }
            // Fitbit updates a night or a workout by deleting it and putting it back under the same
            // id. That is listed as both, in no useful order, so a record that is here isn't gone.
            val here = records.mapTo(mutableSetOf()) { it.id }
            val deleted = response.changes.filterIsInstance<DeletionChange>().map { it.recordId }
            send(name, records, deleted.filter { it !in here })
            token = response.nextChangesToken
            settings.setArchiveToken(name, allHistory, token)
        } while (response.hasMore)
        return true
    }

    private suspend fun send(type: String, records: List<RawRecord>, deleted: List<String>) {
        val batches = maxOf(records.chunked(BATCH).size, deleted.chunked(BATCH).size)
        for (i in 0 until batches) {
            sent += hub.archive(
                type,
                records.drop(i * BATCH).take(BATCH),
                deleted.drop(i * BATCH).take(BATCH),
            )
        }
    }

    companion object {
        private const val PAGE = 1000
        private const val BATCH = 500
        private const val TAG = "VisOmega"
        private val running = Mutex()

        /** Everything about movement, the body, sleep and food. Cycle tracking is left out. */
        val TYPES: List<KClass<out Record>> = listOf(
            ExerciseSessionRecord::class,
            SleepSessionRecord::class,
            WeightRecord::class,
            RestingHeartRateRecord::class,
            HeartRateVariabilityRmssdRecord::class,
            Vo2MaxRecord::class,
            OxygenSaturationRecord::class,
            RespiratoryRateRecord::class,
            SkinTemperatureRecord::class,
            BodyTemperatureRecord::class,
            BloodPressureRecord::class,
            BloodGlucoseRecord::class,
            StepsRecord::class,
            StepsCadenceRecord::class,
            DistanceRecord::class,
            SpeedRecord::class,
            PowerRecord::class,
            CyclingPedalingCadenceRecord::class,
            FloorsClimbedRecord::class,
            ElevationGainedRecord::class,
            ActiveCaloriesBurnedRecord::class,
            TotalCaloriesBurnedRecord::class,
            BasalMetabolicRateRecord::class,
            BodyFatRecord::class,
            LeanBodyMassRecord::class,
            BoneMassRecord::class,
            BodyWaterMassRecord::class,
            HeightRecord::class,
            NutritionRecord::class,
            HydrationRecord::class,
            // Last, because it is by far the biggest and would hold up the rest.
            HeartRateRecord::class,
        )

        /** What to ask for. The archive takes whatever is allowed and skips the rest. */
        val PERMISSIONS: Set<String> =
            TYPES.map { HealthPermission.getReadPermission(it) }.toSet() +
                HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY

        fun name(type: KClass<out Record>): String = type.java.simpleName.removeSuffix("Record")

        fun raw(record: Record): RawRecord {
            // The library keeps the interfaces with these getters to itself, so look them up by name.
            val getters = record.javaClass.methods.associateBy { it.name }
            fun time(name: String) = getters[name]?.invoke(record) as Instant?
            val start = time("getTime") ?: time("getStartTime") ?: error("${record.javaClass.simpleName} has no time")
            val end = time("getEndTime") ?: start
            val meta = record.metadata
            return RawRecord(meta.id, meta.dataOrigin.packageName, start, end, meta.lastModifiedTime, RawJson.of(record))
        }

        /**
         * Copies whatever is new. The first run sends a month or more and can take minutes, so call
         * it from the background. Throws if the hub could not be reached, so the worker retries.
         */
        suspend fun run(context: Context) = running.withLock {
            val settings = Settings(context)
            if (!settings.configured) return@withLock
            if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) return@withLock
            val client = HealthConnectClient.getOrCreate(context)
            val granted = client.permissionController.getGrantedPermissions()
            val allHistory = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY in granted
            val archive = HealthArchive(client, settings.hub(), settings)
            val failed = mutableListOf<String>()
            val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("MMM d, h:mm a"))
            try {
                for (type in TYPES.filter { HealthPermission.getReadPermission(it) in granted }) {
                    try {
                        archive.copy(type, allHistory)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ConnectException) {
                        throw e
                    } catch (e: Exception) {
                        // One type this phone can't read shouldn't stop the others.
                        Log.w(TAG, "archive: ${name(type)} failed", e)
                        failed += name(type)
                    }
                }
            } catch (e: ConnectException) {
                settings.archiveReport = "Stopped $time after ${archive.sent} new records: ${e.message}"
                throw e
            }
            settings.archiveReport = "Checked $time: ${archive.sent} new records." +
                if (failed.isEmpty()) "" else " Could not read ${failed.joinToString()}."
            Log.i(TAG, "archive: ${settings.archiveReport}")
        }
    }
}
