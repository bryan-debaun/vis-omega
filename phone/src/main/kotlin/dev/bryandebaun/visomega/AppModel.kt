package dev.bryandebaun.visomega

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.connectrpc.Code
import com.connectrpc.ConnectException
import com.google.protobuf.Timestamp
import dev.bryandebaun.visomega.v1.AppRelease
import dev.bryandebaun.visomega.v1.Briefing
import dev.bryandebaun.visomega.v1.Entry
import dev.bryandebaun.visomega.v1.FindExercisesResponse
import dev.bryandebaun.visomega.v1.GetChartsResponse
import dev.bryandebaun.visomega.v1.Food
import dev.bryandebaun.visomega.v1.GetCardResponse
import dev.bryandebaun.visomega.v1.ReadMealResponse
import dev.bryandebaun.visomega.v1.SplitEvery
import dev.bryandebaun.visomega.v1.Sport
import dev.bryandebaun.visomega.v1.Tracker
import dev.bryandebaun.visomega.v1.Training
import dev.bryandebaun.visomega.v1.WatchTodayResponse
import dev.bryandebaun.visomega.v1.Workout
import dev.bryandebaun.visomega.v1.WorkoutCheck
import dev.bryandebaun.visomega.v1.WorkoutStep
import dev.bryandebaun.visomega.v1.food
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UiState(
    val configured: Boolean,
    val address: String,
    val connected: Boolean = false,
    val problem: String? = null,
    val trackers: List<Tracker> = emptyList(),
    val today: WatchTodayResponse? = null,
    val card: GetCardResponse? = null,
    val quip: String? = null,
    val miles: Boolean = true,
    val syncing: Boolean = false,
    val syncReport: String = "",
    val message: String? = null,
    val meal: MealState = MealState(),
    /** Foods to log again. Null until they are loaded. */
    val foods: List<Food>? = null,
    val foodsProblem: String? = null,
    val foodSaving: Boolean = false,
    /** A newer version on the hub. */
    val release: AppRelease? = null,
    /** What the update is doing, or null. */
    val updating: String? = null,
    val updateProblem: String? = null,
    /** A day before today, open to look back at. Null while today is open. */
    val pastDay: PastDay? = null,
    /** The synced workouts of the day that is open. Null until they are loaded. */
    val workouts: DayWorkouts? = null,
    /** Today's plan, or the one being looked at. Null when nothing is planned, or it isn't loaded. */
    val briefing: Briefing? = null,
    val briefingProblem: String? = null,
    /** Which day is for what. Null until it is loaded. */
    val training: Training? = null,
    /** What the last search for an exercise found. Null until it is loaded. */
    val exercises: FindExercisesResponse? = null,
    val exercisesProblem: String? = null,
    /** The past months, for the charts. Null until they are loaded. */
    val charts: GetChartsResponse? = null,
    val chartsProblem: String? = null,
)

/** One day's synced workouts, or why they can't be shown. */
data class DayWorkouts(val date: LocalDate, val list: List<Workout> = emptyList(), val problem: String? = null)

/** A past day's entries, newest first. Null until they are loaded. */
data class PastDay(val date: LocalDate, val entries: List<Entry>? = null, val problem: String? = null)

/** The photo being turned into calories. */
data class MealState(
    val photo: MealPhoto? = null,
    val reading: Boolean = false,
    val result: ReadMealResponse? = null,
    /** Names this reading, so logging it twice by accident counts once. */
    val id: String = "",
    val saving: Boolean = false,
    val problem: String? = null,
)

/** Keeps a live connection to the hub while the app is open, and does what the buttons ask. */
class AppModel(app: Application) : AndroidViewModel(app) {
    private val settings = Settings(app)
    private val _state = MutableStateFlow(
        UiState(
            settings.configured,
            settings.address,
            miles = settings.miles,
            syncReport = settings.lastSyncReport,
        ),
    )
    val state: StateFlow<UiState> = _state
    private var watching: Job? = null
    private var mealJob: Job? = null

    private val updater = Updater(app, "phone")
    val version: String get() = updater.versionName

    init {
        if (settings.configured) watch()
        viewModelScope.launch {
            Updater.problems.collect { problem ->
                if (problem != null) _state.update { it.copy(updating = null, updateProblem = problem) }
            }
        }
    }

    /** Looks for a new version. Says nothing if it can't: the rest of the screen shows a lost hub. */
    fun checkForUpdate() {
        viewModelScope.launch {
            val release = runCatching { updater.newer(settings.hub()) }.getOrNull()
            _state.update { it.copy(release = release) }
        }
    }

    /**
     * Installs the new version now, which closes the app. Only ever from a tap: Play Protect asks about
     * each new build, and would otherwise do so on top of another app.
     */
    fun updateApp() {
        val release = _state.value.release ?: return
        if (_state.value.updating != null) return
        _state.update { it.copy(updating = "Downloading…", updateProblem = null) }
        viewModelScope.launch {
            try {
                updater.download(settings.hub(), release) { percent ->
                    _state.update { it.copy(updating = "Downloading, $percent%") }
                }
                _state.update { it.copy(updating = "Installing. The app closes when it's done.") }
                updater.install(ask = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(updating = null, updateProblem = describe(e)) }
            }
        }
    }

    /** Follows today's status, reconnecting a few seconds after the connection drops. */
    private fun watch() {
        watching?.cancel()
        watching = viewModelScope.launch {
            while (true) {
                try {
                    val hub = settings.hub()
                    val trackers = hub.trackers()
                    _state.update { it.copy(trackers = trackers) }
                    loadBriefing()
                    hub.today().collect { today ->
                        if (_state.value.today.let { it != null && it.date != today.date }) loadBriefing()
                        // A new cadence or tracker arrives as a change too, so refresh the list.
                        val latest = if (today.statusesCount != _state.value.trackers.size) hub.trackers() else null
                        val quip = runCatching { hub.quip() }.getOrNull()
                        val card = runCatching { hub.card(onlyYou = true) }.getOrNull()
                        _state.update {
                            it.copy(
                                connected = true,
                                problem = null,
                                today = today,
                                trackers = latest ?: it.trackers,
                                quip = quip ?: it.quip,
                                card = card ?: it.card,
                            )
                        }
                    }
                    _state.update { it.copy(connected = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(connected = false, problem = describe(e)) }
                }
                delay(5_000)
            }
        }
    }

    /** Tries the address and token, and keeps them only if the hub accepts them. */
    fun connect(address: String, token: String) {
        viewModelScope.launch {
            try {
                Hub(address, token).trackers()
                settings.address = address.trim()
                settings.token = token.trim()
                _state.update { it.copy(configured = true, address = settings.address, message = "Connected.") }
                SyncWorker.schedule(getApplication())
                NightlySync.schedule(getApplication())
                watch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = describe(e)) }
            }
        }
    }

    /**
     * Logs each metric and amount as its own entry, so every set is kept. They share one time, so
     * the day's list shows them together.
     */
    fun log(
        trackerId: String,
        amounts: List<Pair<String, Double>>,
        activity: String = "",
        meal: Meal? = null,
        at: Instant = Instant.now(),
        exerciseId: String = "",
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            var sent = 0
            try {
                val hub = settings.hub()
                val now = at
                for ((metricId, value) in amounts) {
                    hub.log(
                        Draft(
                            UUID.randomUUID().toString(), trackerId, metricId, value, now, "phone", activity,
                            meal = meal?.id.orEmpty(), exerciseId = exerciseId,
                        ),
                    )
                    sent++
                }
                _state.update { it.copy(message = "Logged.") }
                reloadPastDay()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = "${if (sent == 0) "Not logged" else "Only the first $sent of ${amounts.size} were logged"}. ${describe(e)}") }
            }
            onDone()
        }
    }

    /** Puts what was logged together in another meal. The old entries stay, but stop counting. */
    fun moveToMeal(entries: List<Entry>, meal: Meal, onMoved: () -> Unit) = foodWork {
        val hub = settings.hub()
        for (e in entries) {
            hub.log(
                Draft(
                    Day.moveId(e, meal), e.trackerId, e.metricId, e.value,
                    Instant.ofEpochSecond(e.occurredAt.seconds, e.occurredAt.nanos.toLong()), e.source,
                    e.activity, e.foodId, e.servings, meal.id,
                ),
                replaces = e.id,
            )
        }
        onMoved()
    }

    /** Puts [drafts] in the place of [entries], one for one. The old ones stay, but stop counting. */
    fun replace(entries: List<Entry>, drafts: List<Draft>, onDone: () -> Unit) = foodWork {
        val hub = settings.hub()
        for ((old, new) in entries.zip(drafts)) {
            if (old.value != new.value || old.servings != new.servings || old.occurredAt.seconds != new.at.epochSecond) {
                hub.log(new, replaces = old.id)
            }
        }
        say("Saved.")
        onDone()
    }

    /** Takes what was logged together off today. */
    fun remove(entries: List<Entry>, onRemoved: () -> Unit) = foodWork {
        val hub = settings.hub()
        for (e in entries) hub.undo(Day.removeId(e), e.id)
        say("Removed.")
        onRemoved()
    }

    /** Answers a workout that looks left running. The hub corrects its entries and stops asking. */
    fun endWorkout(check: WorkoutCheck, end: Timestamp) = foodWork {
        settings.hub().setWorkoutEnd(check, end)
        say(if (end == check.recordedEnd) "Kept as it was." else "Trimmed.")
    }

    /** Keeps what was done in [workout]. The hub works out its distance from it. */
    fun saveSteps(date: LocalDate, workout: Workout, steps: List<WorkoutStep>, every: SplitEvery, onSaved: () -> Unit) =
        foodWork {
            settings.hub().logSteps(workout.id, steps, every)
            loadWorkouts(date)
            say("Saved.")
            onSaved()
        }

    private var exercisesJob: Job? = null

    /** Looks for exercises, keeping the ones on screen until the answer is there. */
    fun findExercises(query: String, group: String, bodyweight: Boolean) {
        exercisesJob?.cancel()
        exercisesJob = viewModelScope.launch {
            // Waits for a pause in the typing.
            if (query.isNotEmpty()) delay(200)
            try {
                val found = settings.hub().findExercises(query, group, bodyweight)
                _state.update { it.copy(exercises = found, exercisesProblem = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(exercisesProblem = describe(e)) }
            }
        }
    }

    private var workoutsJob: Job? = null

    /** Gets the workouts of [date], keeping the ones on screen until they arrive. */
    fun loadWorkouts(date: LocalDate) {
        workoutsJob?.cancel()
        workoutsJob = viewModelScope.launch {
            val loaded = try {
                DayWorkouts(date, settings.hub().workouts(date.toString()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val shown = _state.value.workouts?.takeIf { it.date == date }
                DayWorkouts(date, shown?.list.orEmpty(), describe(e))
            }
            _state.update { it.copy(workouts = loaded) }
        }
    }

    /** Brings the charts up to date, keeping the ones on screen until the answer is there. */
    fun loadCharts() {
        viewModelScope.launch {
            try {
                val found = settings.hub().charts()
                _state.update { it.copy(charts = found, chartsProblem = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(chartsProblem = describe(e)) }
            }
        }
    }

    private var briefingJob: Job? = null

    /** Gets today's plan. Without a [sport], the one saved for today or the one the week names. */
    fun loadBriefing(sport: Sport = Sport.SPORT_UNSPECIFIED, minutes: Int = 0) {
        briefingJob?.cancel()
        briefingJob = viewModelScope.launch {
            try {
                val found = settings.hub().briefing(sport, minutes)
                _state.update {
                    it.copy(
                        briefing = if (found.hasBriefing()) found.briefing else null,
                        briefingProblem = null,
                        training = found.training,
                    )
                }
                // Another sport is only being looked at, until it is saved.
                if (sport == Sport.SPORT_UNSPECIFIED || found.briefing.saved) {
                    PlanSender.send(getApplication(), found, settings.miles)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(briefingProblem = describe(e)) }
            }
        }
    }

    fun savePlan(sport: Sport, minutes: Int) = foodWork {
        settings.hub().savePlan(sport, minutes)
        loadBriefing(sport)
        say("Planned.")
    }

    fun saveTraining(training: Training, onSaved: () -> Unit) = foodWork {
        settings.hub().saveTraining(training)
        loadBriefing()
        say("Saved.")
        onSaved()
    }

    fun useMiles(miles: Boolean) {
        settings.miles = miles
        _state.update { it.copy(miles = miles) }
    }

    fun syncNow() {
        if (_state.value.syncing) return
        _state.update { it.copy(syncing = true) }
        viewModelScope.launch {
            val report = try {
                HealthSync.run(getApplication())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Sync failed. ${describe(e)}"
            }
            _state.update { it.copy(syncing = false, syncReport = report) }
            // The raw records can take minutes the first time, so the screen doesn't wait for them.
            SyncWorker.runNow(getApplication())
        }
    }

    fun loadPhoto(uri: Uri) = mealWork(MealState()) {
        val photo = withContext(Dispatchers.IO) {
            try {
                Meals.load(getApplication(), uri)
            } finally {
                Meals.cameraFile(getApplication()).delete()
            }
        }
        _state.update { it.copy(meal = MealState(photo)) }
    }

    fun readMeal(note: String) {
        val photo = _state.value.meal.photo ?: return
        mealWork(MealState(photo, reading = true)) {
            val result = settings.hub().readMeal(photo.jpeg, note)
            _state.update { it.copy(meal = MealState(photo, result = result, id = UUID.randomUUID().toString())) }
        }
    }

    fun saveMeal(name: String, calories: Double, protein: Double?, inMeal: Meal, onSaved: () -> Unit) {
        val meal = _state.value.meal
        if (meal.saving) return
        mealWork(meal.copy(saving = true, problem = null)) {
            logNew(meal.id, name, calories, protein, inMeal)
            say("Logged.")
            onSaved()
        }
    }

    /** Remembers a new food and logs one of it. The same [id] again changes nothing. */
    private suspend fun logNew(
        id: String,
        name: String,
        calories: Double,
        protein: Double?,
        meal: Meal,
        at: Instant = Instant.now(),
    ) {
        val saved = settings.hub().saveFood(
            food {
                this.id = Entries.id("food", id)
                this.name = name
                this.calories = calories
                proteinG = protein ?: 0.0
            },
        )
        eat(id, saved, 1.0, meal, at)
    }

    private suspend fun eat(id: String, food: Food, servings: Double, meal: Meal, at: Instant = Instant.now()) {
        val hub = settings.hub()
        val now = at
        for ((metric, value) in Foods.amounts(food, servings)) {
            hub.log(
                Draft(
                    Entries.id("meal", id, metric), Meals.TRACKER, metric, value, now, "phone",
                    foodId = food.id, servings = servings, meal = meal.id,
                ),
            )
        }
    }

    fun loadFoods() {
        _state.update { it.copy(foodsProblem = null) }
        viewModelScope.launch {
            try {
                val foods = settings.hub().foods()
                _state.update { it.copy(foods = foods) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(foodsProblem = describe(e)) }
            }
        }
    }

    /** Logs [servings] of a food from the list. The same [id] again counts once. */
    fun logFood(id: String, food: Food, servings: Double, meal: Meal, at: Instant, onSaved: () -> Unit) = foodWork {
        eat(id, food, servings, meal, at)
        say("Logged.")
        onSaved()
    }

    /** Logs a food typed in by hand, and remembers it. */
    fun logNamedFood(
        id: String,
        name: String,
        calories: Double,
        protein: Double?,
        meal: Meal,
        at: Instant,
        onSaved: () -> Unit,
    ) = foodWork {
        logNew(id, name, calories, protein, meal, at)
        say("Logged.")
        onSaved()
    }

    fun saveFood(food: Food, onSaved: () -> Unit) = foodWork {
        settings.hub().saveFood(food)
        onSaved()
        loadFoods()
    }

    fun removeFood(food: Food, onRemoved: () -> Unit) = foodWork {
        settings.hub().removeFood(food.id)
        onRemoved()
        loadFoods()
    }

    private fun foodWork(work: suspend () -> Unit) {
        if (_state.value.foodSaving) return
        _state.update { it.copy(foodSaving = true) }
        viewModelScope.launch {
            try {
                work()
                reloadPastDay()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(describe(e))
            } finally {
                _state.update { it.copy(foodSaving = false) }
            }
        }
    }

    /** Opens [date] to look back at, or today again when it is null or today. */
    fun openDay(date: LocalDate?) {
        val today = _state.value.today?.date?.let(LocalDate::parse) ?: LocalDate.now()
        if (date == null || !date.isBefore(today)) {
            _state.update { it.copy(pastDay = null) }
            return
        }
        _state.update { it.copy(pastDay = PastDay(date)) }
        reloadPastDay()
    }

    private var pastJob: Job? = null

    /** Today's entries come live from the hub; a past day has to be asked for again after a change. */
    private fun reloadPastDay() {
        val date = _state.value.pastDay?.date ?: return
        pastJob?.cancel()
        pastJob = viewModelScope.launch {
            val loaded = try {
                PastDay(date, settings.hub().entries(date.toString()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PastDay(date, _state.value.pastDay?.entries, describe(e))
            }
            _state.update { if (it.pastDay?.date == date) it.copy(pastDay = loaded) else it }
        }
    }

    fun clearMeal() {
        mealJob?.cancel()
        _state.update { it.copy(meal = MealState()) }
    }

    /** Shows [during] while [work] runs. If it fails, says why and keeps the photo and any result. */
    private fun mealWork(during: MealState, work: suspend () -> Unit) {
        mealJob?.cancel()
        _state.update { it.copy(meal = during) }
        mealJob = viewModelScope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(meal = during.copy(reading = false, saving = false, problem = describe(e))) }
            }
        }
    }

    fun say(text: String) = _state.update { it.copy(message = text) }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private fun describe(e: Exception): String = when {
        e is ConnectException && e.code == Code.UNAUTHENTICATED -> "The hub refused the token."
        (e is ConnectException && e.code == Code.UNAVAILABLE) ||
            generateSequence<Throwable>(e) { it.cause }.any { it is java.net.ConnectException } ->
            "Can't reach the hub at ${settings.address}. Is Tailscale on, or the phone on the home Wi-Fi?"
        e is ConnectException -> e.message ?: e.code.codeName
        else -> e.message ?: e.javaClass.simpleName
    }
}
