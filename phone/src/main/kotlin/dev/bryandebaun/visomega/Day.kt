package dev.bryandebaun.visomega

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bryandebaun.visomega.v1.Entry
import dev.bryandebaun.visomega.v1.Metric
import dev.bryandebaun.visomega.v1.Tracker
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/** The meals food can be put in. [id] is what the hub keeps. */
enum class Meal(val id: String, val label: String) {
    BREAKFAST("breakfast", "Breakfast"),
    LUNCH("lunch", "Lunch"),
    DINNER("dinner", "Dinner"),
    SNACK("snack", "Snack"),
    ;

    companion object {
        fun of(id: String): Meal? = entries.firstOrNull { it.id == id }

        /** A guess from the clock, for food nobody put in a meal: late at night is a snack. */
        fun at(time: LocalTime): Meal = when (time.hour) {
            in 4..10 -> BREAKFAST
            in 11..15 -> LUNCH
            in 16..21 -> DINNER
            else -> SNACK
        }

        /** The guess for food logged now. */
        fun now(): Meal = at(LocalTime.now())
    }

    /** Where the clock starts when this meal is filled in for an earlier day. */
    val usual: LocalTime get() = when (this) {
        BREAKFAST -> LocalTime.of(8, 0)
        LUNCH -> LocalTime.of(12, 30)
        DINNER -> LocalTime.of(19, 0)
        SNACK -> LocalTime.of(15, 0)
    }
}

/** What one tap of Log made: a food's calories and protein, or a few sets, logged together. */
data class Logged(val entries: List<Entry>) {
    private val first = entries.first()
    val at: Instant = Instant.ofEpochSecond(first.occurredAt.seconds)
    val foodName: String get() = first.foodName
    val servings: Double get() = first.servings
    val activity: String get() = first.activity
    val exerciseName: String get() = first.exerciseName

    /** Only what was typed on a phone can be changed here; Health Connect would disagree. */
    val byHand: Boolean get() = entries.all { it.source == "phone" }

    fun meal(zone: ZoneId): Meal = Meal.of(first.meal) ?: Meal.at(at.atZone(zone).toLocalTime())

    fun total(metricId: String): Double = entries.filter { it.metricId == metricId }.sumOf { it.value }
}

/** A tracker's day, entry by entry. Plain functions, so they can be tested. */
object Day {
    /**
     * Today's entries for [trackerId], newest first, put back together into what was logged at
     * once. Entries logged in the same second, with the same food, meal, activity and exercise, belong together.
     */
    fun logged(trackerId: String, entries: List<Entry>): List<Logged> =
        entries.filter { it.trackerId == trackerId }
            .groupBy { listOf(it.occurredAt.seconds, it.foodId, it.meal, it.activity, it.exerciseId) }
            .values.map(::Logged)

    /** Food by meal, in the order meals are eaten, leaving out the empty ones. */
    fun meals(logged: List<Logged>, zone: ZoneId): List<Pair<Meal, List<Logged>>> {
        val byMeal = logged.groupBy { it.meal(zone) }
        return Meal.entries.mapNotNull { meal -> byMeal[meal]?.let { meal to it } }
    }

    /** "Chicken bowl × 2", the exercise, or just the numbers when no name was given. */
    fun title(logged: Logged, tracker: Tracker, text: TrackerText): String {
        if (logged.foodName.isNotEmpty()) {
            val times = if (logged.servings == 1.0 || logged.servings == 0.0) "" else " × ${Foods.amount(logged.servings)}"
            return logged.foodName + times
        }
        return when {
            logged.exerciseName.isNotEmpty() -> logged.exerciseName
            logged.activity.isNotEmpty() -> TrackerText.capital(logged.activity)
            else -> tracker.name
        }
    }

    /** "620 kcal · 40 g", or "Pull-ups: 10, 10, 8" when one metric was logged more than once. */
    fun amounts(logged: Logged, tracker: Tracker, text: TrackerText): String =
        tracker.metricsList.mapNotNull { m ->
            val values = logged.entries.filter { it.metricId == m.id }.map { it.value }
            when {
                values.isEmpty() -> null
                values.size == 1 -> text.amount(m, values.single())
                // The title already says which exercise it was.
                logged.exerciseName.isNotEmpty() -> "${values.asReversed().joinToString { number(it) }} ${m.unit}"
                else -> "${text.label(m)}: ${values.asReversed().joinToString { number(it) }}"
            }
        }.joinToString(" · ")

    /** Totals for a group of logged things, such as a meal: "820 kcal · 45 g". */
    fun totals(logged: List<Logged>, tracker: Tracker, text: TrackerText): String =
        tracker.metricsList.mapNotNull { m ->
            logged.sumOf { it.total(m.id) }.takeIf { it > 0 }?.let { text.amount(m, it) }
        }.joinToString(" · ")

    /** [entry]'s amount for [servings] of its food, from what one serving was when it was logged. */
    fun scaled(entry: Entry, servings: Double): Double =
        Math.round(entry.value / entry.servings * servings * 10) / 10.0

    /** When [entry] was, moved to [time] on the same day. To the second if that is the minute it was in. */
    fun moved(entry: Entry, zone: ZoneId, time: LocalTime): Instant {
        val at = Instant.ofEpochSecond(entry.occurredAt.seconds, entry.occurredAt.nanos.toLong())
        val was = at.atZone(zone)
        return if (was.hour == time.hour && was.minute == time.minute) at else sameDay(at, zone, time)
    }

    /** The same day as [at], at [time]. */
    fun sameDay(at: Instant, zone: ZoneId, time: LocalTime): Instant =
        at.atZone(zone).toLocalDate().atTime(time).atZone(zone).toInstant()

    /** An id for a change, so trying it again after a failure changes the entry once. */
    fun editId(entry: Entry, value: Double, servings: Double, at: Instant): String =
        Entries.id("edit", entry.id, value, servings, at.epochSecond)

    /** [day] at [hour]:[minute] on this phone's clock. */
    fun on(day: LocalDate, hour: Int, minute: Int, zone: ZoneId): Instant = day.atTime(hour, minute).atZone(zone).toInstant()

    /** "Today", "Yesterday", or "Mon, Dec 21". */
    fun name(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> day.format(DateTimeFormatter.ofPattern("EEE, MMM d"))
    }

    /** Ids for moving an entry, so trying again after a failure moves it once. */
    fun moveId(entry: Entry, meal: Meal): String = Entries.id("move", entry.id, meal.id)

    fun removeId(entry: Entry): String = Entries.id("remove", entry.id)
}

private val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

/** Everything logged today for one tracker, and for food, meal by meal. */
@Composable
fun DayScreen(
    state: UiState,
    model: AppModel,
    tracker: Tracker,
    onAgain: (LocalDate) -> Unit,
    onExercises: (LocalDate) -> Unit,
    onDone: () -> Unit,
) {
    val text = TrackerText(state.miles)
    val zone = ZoneId.systemDefault()
    val today = state.today?.date?.let(LocalDate::parse) ?: LocalDate.now()
    val past = state.pastDay
    val day = past?.date ?: today
    val logged = Day.logged(tracker.id, if (past == null) state.today?.entriesList.orEmpty() else past.entries.orEmpty())
    var open by remember { mutableStateOf<Logged?>(null) }
    var logging by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    val workouts = state.workouts?.takeIf { tracker.id == RunLog.TRACKER && it.date == day }
    if (tracker.id == RunLog.TRACKER) {
        // A sync or a trim changes the entries, and may have changed the workouts too.
        LaunchedEffect(day, logged) { model.loadWorkouts(day) }
    }
    val editable = workouts?.list?.firstOrNull { it.id == editing }
    val log = editable?.let { RunLog.of(it, state.miles) }
    if (editable != null && log != null) {
        StepsScreen(
            editable,
            log,
            saving = state.foodSaving,
            onSave = { steps, every -> model.saveSteps(day, editable, steps, every) { editing = null } },
            onDone = { editing = null },
        )
        return
    }
    BackHandler(onBack = onDone)

    Column(
        Modifier.safeDrawingPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(tracker.name, style = MaterialTheme.typography.headlineMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { model.openDay(day.minusDays(1)) }) { Text("‹ Earlier") }
            Text(Day.name(day, today), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(enabled = day.isBefore(today), onClick = { model.openDay(day.plusDays(1)) }) { Text("Later ›") }
        }
        Text(
            when {
                past != null && past.entries == null -> past.problem ?: "Loading…"
                logged.isEmpty() -> "Nothing logged."
                else -> "Total: ${Day.totals(logged, tracker, text)}"
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        past?.problem?.takeIf { past.entries != null }?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (tracker.id == Meals.TRACKER) {
            for ((meal, eaten) in Day.meals(logged, zone)) {
                Text(
                    "${meal.label} · ${Day.totals(eaten, tracker, text)}",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                for (item in eaten) LoggedRow(item, tracker, text, zone) { open = item }
            }
            if (logged.isNotEmpty()) {
                Text(
                    "Food goes in a meal by the time it was logged, unless you pick one. Tap it to move it.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        } else {
            for (item in logged) LoggedRow(item, tracker, text, zone) { open = item }
        }
        workouts?.let { found ->
            for (workout in found.list) {
                RunLog.of(workout, state.miles)?.let { WorkoutCard(workout, it, zone) { editing = workout.id } }
            }
            found.problem?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { logging = true }) { Text("Log") }
            if (tracker.id == Meals.TRACKER) OutlinedButton(onClick = { onAgain(day) }) { Text("Again") }
            if (Exercises.offered(tracker)) OutlinedButton(onClick = { onExercises(day) }) { Text("Exercises") }
        }
        TextButton(onClick = onDone) { Text("Back") }
    }

    if (logging) {
        // Names this entry, so tapping Log again after a failure counts a named food once.
        val id = remember { UUID.randomUUID().toString() }
        LogDialog(tracker, text, day = day, onDismiss = { logging = false }) { amounts, activity, name, meal, at ->
            val calories = amounts.toMap()["calories"]
            if (name.isNotEmpty() && calories != null && meal != null) {
                model.logNamedFood(id, name, calories, amounts.toMap()["protein"], meal, at) { logging = false }
            } else {
                model.log(tracker.id, amounts, activity, meal, at)
                logging = false
            }
        }
    }

    open?.let { item ->
        // The list moves under an open dialog, so it keeps the newest copy of what it shows.
        val ids = item.entries.map { it.id }
        val current = logged.firstOrNull { now -> now.entries.map { it.id }.containsAll(ids) }
        if (current == null) {
            open = null
        } else {
            LoggedDialog(
                current,
                tracker,
                text,
                zone,
                saving = state.foodSaving,
                onDismiss = { open = null },
                onMove = { meal -> model.moveToMeal(current.entries, meal) { open = null } },
                onEdit = { old, new -> model.replace(old, new) { open = null } },
                onRemove = { model.remove(current.entries) { open = null } },
            )
        }
    }
}

@Composable
private fun LoggedRow(item: Logged, tracker: Tracker, text: TrackerText, zone: ZoneId, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(Day.title(item, tracker, text), style = MaterialTheme.typography.titleMedium)
                Text(Day.amounts(item, tracker, text), style = MaterialTheme.typography.bodySmall)
            }
            Text(clock.format(item.at.atZone(zone)), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private enum class Mode { LOOK, EDIT, REMOVE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoggedDialog(
    item: Logged,
    tracker: Tracker,
    text: TrackerText,
    zone: ZoneId,
    saving: Boolean,
    onDismiss: () -> Unit,
    onMove: (Meal) -> Unit,
    onEdit: (old: List<Entry>, new: List<Draft>) -> Unit,
    onRemove: () -> Unit,
) {
    var mode by remember { mutableStateOf(Mode.LOOK) }
    val local = item.at.atZone(zone)
    val clockPicker = rememberTimePickerState(local.hour, local.minute)
    // A named food is changed by how many; anything else, number by number.
    val byServings = item.foodName.isNotEmpty() && item.servings > 0
    var servings by remember { mutableStateOf(Foods.amount(item.servings)) }
    // In the tracker's order, and sets in the order they were done.
    val ordered = item.entries.asReversed().sortedBy { e -> tracker.metricsList.indexOfFirst { it.id == e.metricId } }
    val typed = remember { ordered.map { e -> number(text.shown(metric(tracker, e), e.value)) }.toMutableStateList() }

    // Null while something typed can't be saved.
    val drafts: List<Draft>? = run {
        val time = LocalTime.of(clockPicker.hour, clockPicker.minute)
        val many = if (byServings) servings.toDoubleOrNull()?.takeIf(Entries::usable) ?: return@run null else 0.0
        ordered.mapIndexed { i, e ->
            val at = Day.moved(e, zone, time)
            if (at.isAfter(Instant.now())) return@run null
            val value = if (byServings) {
                Day.scaled(e, many)
            } else {
                typed[i].toDoubleOrNull()?.takeIf(Entries::usable)?.let { text.stored(metric(tracker, e), it) }
            }
            if (value == null || !Entries.usable(value)) return@run null
            val kept = if (byServings) many else e.servings
            Draft(
                Day.editId(e, value, kept, at), e.trackerId, e.metricId, value, at, e.source,
                e.activity, e.foodId, kept, e.meal, e.exerciseId,
            )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Day.title(item, tracker, text)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (mode != Mode.EDIT) {
                    Text("${Day.amounts(item, tracker, text)}, at ${clock.format(local)}")
                }
                when {
                    !item.byHand -> Text(
                        "This came from Health Connect, so change it there.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    mode == Mode.REMOVE -> Text("Remove this from today? It stops counting.")
                    mode == Mode.EDIT -> {
                        if (byServings) {
                            NumberField("How many", servings) { servings = it }
                        } else {
                            ordered.forEachIndexed { i, e ->
                                NumberField(text.label(metric(tracker, e)), typed[i]) { typed[i] = it }
                            }
                        }
                        TimeInput(clockPicker)
                        Text(
                            if (drafts == null) "Type numbers above zero, at a time that has passed." else
                                "The old numbers are kept, but stop counting.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    tracker.id == Meals.TRACKER -> MealChips(item.meal(zone), enabled = !saving, onPick = onMove)
                }
            }
        },
        confirmButton = {
            when (mode) {
                Mode.REMOVE -> TextButton(enabled = !saving, onClick = onRemove) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
                Mode.EDIT -> TextButton(enabled = drafts != null && !saving, onClick = { drafts?.let { onEdit(ordered, it) } }) {
                    Text("Save")
                }
                Mode.LOOK -> TextButton(onClick = onDismiss) { Text("Done") }
            }
        },
        dismissButton = {
            when {
                mode != Mode.LOOK -> TextButton(onClick = { mode = Mode.LOOK }) {
                    Text(if (mode == Mode.REMOVE) "Keep" else "Cancel")
                }
                item.byHand -> Row {
                    TextButton(onClick = { mode = Mode.REMOVE }) {
                        Text("Remove", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { mode = Mode.EDIT }) { Text("Edit") }
                }
            }
        },
    )
}

/** The metric an entry counts toward. The hub refuses entries for metrics a tracker lacks. */
private fun metric(tracker: Tracker, entry: Entry): Metric =
    tracker.metricsList.firstOrNull { it.id == entry.metricId } ?: Metric.getDefaultInstance()

/** A time on [day], starting at [start]. Says each change, as an instant, through [onChange]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeOnDay(day: LocalDate, start: LocalTime, onChange: (Instant) -> Unit) {
    val picker = rememberTimePickerState(start.hour, start.minute)
    val zone = ZoneId.systemDefault()
    LaunchedEffect(picker, day) {
        snapshotFlow { picker.hour to picker.minute }.collect { (h, m) -> onChange(Day.on(day, h, m, zone)) }
    }
    TimeInput(picker)
}

/** Breakfast, lunch, dinner or snack, with [picked] lit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MealChips(picked: Meal, enabled: Boolean = true, onPick: (Meal) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (meal in Meal.entries) {
            FilterChip(
                selected = meal == picked,
                enabled = enabled,
                onClick = { if (meal != picked) onPick(meal) },
                label = { Text(meal.label) },
            )
        }
    }
}
