package dev.bryandebaun.visomega

import com.connectrpc.ProtocolClientConfig
import com.connectrpc.StreamType
import com.connectrpc.extensions.GoogleJavaLiteProtobufStrategy
import com.connectrpc.getOrThrow
import com.connectrpc.impl.ProtocolClient
import com.connectrpc.okhttp.ConnectOkHttpClient
import com.connectrpc.protocols.NetworkProtocol
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import com.google.protobuf.timestamp
import dev.bryandebaun.visomega.v1.AppRelease
import dev.bryandebaun.visomega.v1.Entry
import dev.bryandebaun.visomega.v1.FindExercisesResponse
import dev.bryandebaun.visomega.v1.Food
import dev.bryandebaun.visomega.v1.GetBriefingResponse
import dev.bryandebaun.visomega.v1.GetCardResponse
import dev.bryandebaun.visomega.v1.GetChartsResponse
import dev.bryandebaun.visomega.v1.HubServiceClient
import dev.bryandebaun.visomega.v1.ReadMealResponse
import dev.bryandebaun.visomega.v1.SplitEvery
import dev.bryandebaun.visomega.v1.Sport
import dev.bryandebaun.visomega.v1.Tracker
import dev.bryandebaun.visomega.v1.Training
import dev.bryandebaun.visomega.v1.WatchTodayResponse
import dev.bryandebaun.visomega.v1.Workout
import dev.bryandebaun.visomega.v1.WorkoutCheck
import dev.bryandebaun.visomega.v1.WorkoutStep
import dev.bryandebaun.visomega.v1.archiveHealthRequest
import dev.bryandebaun.visomega.v1.entry
import dev.bryandebaun.visomega.v1.findExercisesRequest
import dev.bryandebaun.visomega.v1.getAppReleaseRequest
import dev.bryandebaun.visomega.v1.getBriefingRequest
import dev.bryandebaun.visomega.v1.getCardRequest
import dev.bryandebaun.visomega.v1.getChartsRequest
import dev.bryandebaun.visomega.v1.getQuipsRequest
import dev.bryandebaun.visomega.v1.healthRecord
import dev.bryandebaun.visomega.v1.listEntriesRequest
import dev.bryandebaun.visomega.v1.listFoodsRequest
import dev.bryandebaun.visomega.v1.listTrackersRequest
import dev.bryandebaun.visomega.v1.listWorkoutsRequest
import dev.bryandebaun.visomega.v1.logEntryRequest
import dev.bryandebaun.visomega.v1.logWorkoutStepsRequest
import dev.bryandebaun.visomega.v1.readMealRequest
import dev.bryandebaun.visomega.v1.removeFoodRequest
import dev.bryandebaun.visomega.v1.saveFoodRequest
import dev.bryandebaun.visomega.v1.savePlanRequest
import dev.bryandebaun.visomega.v1.saveTrainingRequest
import dev.bryandebaun.visomega.v1.setWorkoutEndRequest
import dev.bryandebaun.visomega.v1.undoEntryRequest
import dev.bryandebaun.visomega.v1.watchTodayRequest
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** An entry to send to the hub, before it becomes a protobuf message. */
data class Draft(
    val id: String,
    val trackerId: String,
    val metricId: String,
    val value: Double,
    val at: Instant,
    val source: String,
    /** Which kind of workout, such as "running". Empty if there is none. */
    val activity: String = "",
    /** The food on the hub's list that this was. Empty if it was only numbers. */
    val foodId: String = "",
    /** How many of that food. [value] is already multiplied by it. */
    val servings: Double = 0.0,
    /** "breakfast", "lunch", "dinner" or "snack". Empty leaves it to the time it was eaten. */
    val meal: String = "",
    /** The exercise from the hub's list that this set was. Empty if it wasn't picked from there. */
    val exerciseId: String = "",
)

/** One Health Connect record, ready for the hub's archive. */
data class RawRecord(
    val id: String,
    val source: String,
    val start: Instant,
    val end: Instant,
    val modified: Instant,
    val json: String,
)

/** The hub's calls, over the Connect protocol on its HTTP/1.1 port. */
class Hub(address: String, token: String) {
    private val host = address.trim().trimEnd('/')
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        // The hub sends today's status at least once a minute, so wait a bit longer.
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
    private val headers = mapOf("authorization" to listOf("Bearer $token"))
    private val client = HubServiceClient(
        ProtocolClient(
            ConnectOkHttpClient(http),
            ProtocolClientConfig(
                host = host,
                serializationStrategy = GoogleJavaLiteProtobufStrategy(),
                networkProtocol = NetworkProtocol.CONNECT,
                // Connect's default deadline would cut WatchToday after 10 quiet seconds. A stream
                // stays open as long as a screen is watching; the read timeout above notices a dead hub.
                timeoutOracle = { method ->
                    when {
                        method.streamType != StreamType.UNARY -> null
                        // The hub waits on Anthropic for this one, for up to 50 seconds.
                        method.path.endsWith("/ReadMeal") -> 60.seconds
                        method.path.endsWith("/ArchiveHealth") -> 30.seconds
                        else -> 10.seconds
                    }
                },
            ),
        ),
    )

    suspend fun trackers(): List<Tracker> =
        client.listTrackers(listTrackersRequest {}, headers).getOrThrow().trackersList

    /** Records [draft]. With [replaces], it takes the place of that earlier entry. */
    suspend fun log(draft: Draft, replaces: String? = null) {
        val request = logEntryRequest {
            entry = entry {
                id = draft.id
                trackerId = draft.trackerId
                metricId = draft.metricId
                value = draft.value
                source = draft.source
                activity = draft.activity
                foodId = draft.foodId
                servings = draft.servings
                meal = draft.meal
                exerciseId = draft.exerciseId
                occurredAt = time(draft.at)
            }
            replaces?.let { this.replaces = it }
        }
        client.logEntry(request, headers).getOrThrow()
    }

    /** What was logged on [date], a YYYY-MM-DD on the hub's clock, newest first. */
    suspend fun entries(date: String): List<Entry> =
        client.listEntries(listEntriesRequest { this.date = date }, headers).getOrThrow().entriesList

    /** Stops an entry from counting. The same [id] again changes nothing. */
    suspend fun undo(id: String, entryId: String) {
        client.undoEntry(
            undoEntryRequest {
                this.id = id
                this.entryId = entryId
            },
            headers,
        ).getOrThrow()
    }

    /** Logs something typed in by hand, now. */
    suspend fun logNow(trackerId: String, metricId: String, value: Double, activity: String = "") =
        log(Draft(UUID.randomUUID().toString(), trackerId, metricId, value, Instant.now(), "phone", activity))

    suspend fun quip(): String? = quips(1).firstOrNull()

    /** Lines about whatever is overdue, or grudging praise. The hub avoids repeats across devices. */
    suspend fun quips(count: Int, clean: Boolean = false): List<String> {
        val request = getQuipsRequest {
            this.count = count
            this.clean = clean
        }
        return client.getQuips(request, headers).getOrThrow().quipsList.map { it.text }
    }

    /**
     * Ratings for the last two weeks, the resting heart rate, and comparisons with people like you.
     * [onlyYou] adds what is kept off a screen others can see.
     */
    suspend fun card(onlyYou: Boolean = false): GetCardResponse =
        client.getCard(getCardRequest { this.onlyYou = onlyYou }, headers).getOrThrow()

    /** Calories and protein in a photo of food or a label. Logs nothing. */
    suspend fun readMeal(jpeg: ByteArray, note: String): ReadMealResponse {
        val request = readMealRequest {
            photo = ByteString.copyFrom(jpeg)
            this.note = note
        }
        return client.readMeal(request, headers).getOrThrow()
    }

    /** Foods logged before, the most recently eaten first. */
    suspend fun foods(): List<Food> = client.listFoods(listFoodsRequest {}, headers).getOrThrow().foodsList

    /** Remembers a food, or corrects the one with its id. Returns the one now on the list. */
    suspend fun saveFood(food: Food): Food =
        client.saveFood(saveFoodRequest { this.food = food }, headers).getOrThrow().food

    suspend fun removeFood(id: String) {
        client.removeFood(removeFoodRequest { this.id = id }, headers).getOrThrow()
    }

    /** Says when a workout really ended. The same as its recorded end keeps it as it is. */
    suspend fun setWorkoutEnd(check: WorkoutCheck, end: Timestamp) {
        client.setWorkoutEnd(
            setWorkoutEndRequest {
                id = check.id
                recordedEnd = check.recordedEnd
                endedAt = end
            },
            headers,
        ).getOrThrow()
    }

    /** The synced workouts of [date], a YYYY-MM-DD on the hub's clock, earliest first. */
    suspend fun workouts(date: String): List<Workout> =
        client.listWorkouts(listWorkoutsRequest { this.date = date }, headers).getOrThrow().workoutsList

    /** Says what was done in a workout. No steps goes back to the watch's distance. */
    suspend fun logSteps(workoutId: String, steps: List<WorkoutStep>, splitEvery: SplitEvery) {
        client.logWorkoutSteps(
            logWorkoutStepsRequest {
                this.workoutId = workoutId
                this.steps += steps
                this.splitEvery = splitEvery
            },
            headers,
        ).getOrThrow()
    }

    /** What to do in today's workout. Without a [sport], whatever the week says; 0 [minutes] is the usual. */
    suspend fun briefing(sport: Sport = Sport.SPORT_UNSPECIFIED, minutes: Int = 0): GetBriefingResponse {
        val request = getBriefingRequest {
            this.sport = sport
            this.minutes = minutes
        }
        return client.getBriefing(request, headers).getOrThrow()
    }

    /** Works today's plan out again and keeps it. */
    suspend fun savePlan(sport: Sport, minutes: Int) {
        val request = savePlanRequest {
            this.sport = sport
            this.minutes = minutes
        }
        client.savePlan(request, headers).getOrThrow()
    }

    /** Exercises by name or description. Without a [query], whatever is in the [group]. */
    suspend fun findExercises(query: String, group: String, bodyweight: Boolean): FindExercisesResponse {
        val request = findExercisesRequest {
            this.query = query
            this.group = group
            this.bodyweight = bodyweight
        }
        return client.findExercises(request, headers).getOrThrow()
    }

    /** What to draw about the past year. */
    suspend fun charts(): GetChartsResponse = client.getCharts(getChartsRequest {}, headers).getOrThrow()

    suspend fun saveTraining(training: Training) {
        client.saveTraining(saveTrainingRequest { this.training = training }, headers).getOrThrow()
    }

    /** Keeps raw health records on the hub. Returns how many it did not have yet. */
    suspend fun archive(type: String, records: List<RawRecord>, deletedIds: List<String>): Int {
        val request = archiveHealthRequest {
            this.type = type
            this.records += records.map {
                healthRecord {
                    id = it.id
                    source = it.source
                    startedAt = time(it.start)
                    endedAt = time(it.end)
                    modifiedAt = time(it.modified)
                    data = it.json
                }
            }
            this.deletedIds += deletedIds
        }
        return client.archiveHealth(request, headers).getOrThrow().added
    }

    /** The newest version of an app on the hub, or null if none was published. */
    suspend fun release(app: String): AppRelease? {
        val response = client.getAppRelease(getAppReleaseRequest { this.app = app }, headers).getOrThrow()
        return if (response.hasRelease()) response.release else null
    }

    /** Copies a file from the hub into [out], saying how many bytes it has so far. */
    suspend fun download(path: String, out: OutputStream, onBytes: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(host + path)
        for ((name, values) in headers) for (value in values) request.header(name, value)
        http.newCall(request.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The hub answered ${response.code} for the download.")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            response.body.byteStream().use { input ->
                while (true) {
                    ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    out.write(buffer, 0, count)
                    total += count
                    onBytes(total)
                }
            }
        }
    }

    private fun time(at: Instant) = timestamp {
        seconds = at.epochSecond
        nanos = at.nano
    }

    /** Today's status now, and again after every change. Ends when the connection drops. */
    fun today(): Flow<WatchTodayResponse> = flow {
        val stream = client.watchToday(headers)
        try {
            stream.sendAndClose(watchTodayRequest {}).getOrThrow()
            for (message in stream.responseChannel()) emit(message)
        } finally {
            stream.receiveClose()
        }
    }
}
