package dev.bryandebaun.visomega

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.bryandebaun.visomega.v1.Tracker
import dev.bryandebaun.visomega.v1.TrackerState
import dev.bryandebaun.visomega.v1.TrackerStatus
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The TV's night sky. */
private val SPACE = Color(0xFF070812)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Settings(this).configured) {
            SyncWorker.schedule(this)
            NightlySync.schedule(this)
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = SPACE, surface = SPACE)) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

@Composable
private fun App(model: AppModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    var showSettings by remember { mutableStateOf(false) }
    // Saved, because Android may close this app while the camera is open.
    var showMeal by rememberSaveable { mutableStateOf(false) }
    var showFoods by rememberSaveable { mutableStateOf(false) }
    // The tracker whose day is open, by id.
    var showDay by rememberSaveable { mutableStateOf<String?>(null) }
    var showBriefing by rememberSaveable { mutableStateOf(false) }
    // The day foods are logged again for, as YYYY-MM-DD, or null for now.
    var foodsDay by rememberSaveable { mutableStateOf<String?>(null) }
    var showCharts by rememberSaveable { mutableStateOf(false) }
    var showExercises by rememberSaveable { mutableStateOf(false) }
    // The same for exercises.
    var exercisesDay by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    LaunchedEffect(state.message) {
        state.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            model.clearMessage()
        }
    }
    // Opening the app, or coming back to it, brings in whatever the phone has recorded since.
    LifecycleStartEffect(state.configured) {
        if (state.configured) {
            model.syncNow()
            model.checkForUpdate()
        }
        onStopOrDispose { }
    }
    BackHandler(enabled = showSettings && state.configured) { showSettings = false }

    if (showSettings || !state.configured) {
        SettingsScreen(state, model, onDone = { showSettings = false })
    } else if (showMeal) {
        MealScreen(state, model, onDone = { showMeal = false })
    } else if (showFoods) {
        FoodsScreen(state, model, day = foodsDay?.let(LocalDate::parse), onDone = { showFoods = false })
    } else if (showExercises) {
        ExercisesScreen(state, model, day = exercisesDay?.let(LocalDate::parse), onDone = { showExercises = false })
    } else if (showCharts) {
        ChartsScreen(state, model, onDone = { showCharts = false })
    } else if (showBriefing) {
        BriefingScreen(
            state,
            model,
            onDone = {
                showBriefing = false
                // Back to today's own, after looking at others.
                model.loadBriefing()
            },
        )
    } else if (showDay != null && state.trackers.any { it.id == showDay }) {
        DayScreen(
            state,
            model,
            state.trackers.first { it.id == showDay },
            onAgain = {
                foodsDay = it.toString()
                showFoods = true
            },
            onExercises = {
                exercisesDay = it.toString()
                showExercises = true
            },
            onDone = {
                showDay = null
                model.openDay(null)
            },
        )
    } else {
        TodayScreen(
            state,
            model,
            onSettings = { showSettings = true },
            onMeal = { showMeal = true },
            onAgain = {
                foodsDay = null
                showFoods = true
            },
            onExercises = {
                exercisesDay = null
                showExercises = true
            },
            onDay = { showDay = it.id },
            onBriefing = { showBriefing = true },
            onCharts = { showCharts = true },
        )
    }
}

@Composable
private fun TodayScreen(
    state: UiState,
    model: AppModel,
    onSettings: () -> Unit,
    onMeal: () -> Unit,
    onAgain: () -> Unit,
    onExercises: () -> Unit,
    onDay: (Tracker) -> Unit,
    onBriefing: () -> Unit,
    onCharts: () -> Unit,
) {
    var logging by remember { mutableStateOf<Tracker?>(null) }
    val statuses = state.today?.statusesList.orEmpty().associateBy { it.trackerId }
    val text = TrackerText(state.miles)
    val context = LocalContext.current
    var allowedUpdates by remember { mutableStateOf(Updater.allowed(context)) }
    var allowedAsleep by remember { mutableStateOf(BackgroundAccess.allowed(context)) }
    // Checked again on the way back from Android's screens.
    LifecycleResumeEffect(Unit) {
        allowedAsleep = BackgroundAccess.allowed(context)
        allowedUpdates = Updater.allowed(context)
        onPauseOrDispose { }
    }

    Column(
        Modifier.safeDrawingPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val card = state.card
        if (card == null) {
            Text("Vis Omega", style = MaterialTheme.typography.headlineLarge)
        } else {
            val flags = Labels.flags(
                state.trackers.mapNotNull { t ->
                    statuses[t.id]?.let { Item(t.name, t.group, it.state, it.daysOff) }
                },
            )
            OmegaHeader(card, flags)
        }
        state.quip?.let {
            Text("“$it”", style = MaterialTheme.typography.titleMedium, fontStyle = FontStyle.Italic)
        }
        if (!state.connected) {
            Text(state.problem ?: "Connecting…", color = MaterialTheme.colorScheme.error)
        }

        state.release?.let { release ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(state.updating ?: "Version ${release.versionName} is ready.", Modifier.weight(1f))
                if (state.updating == null && allowedUpdates) OutlinedButton(onClick = model::updateApp) { Text("Update") }
            }
            state.updateProblem?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }

        for (check in state.today?.checksList.orEmpty()) {
            WorkoutCheckCard(check, state.foodSaving) { end -> model.endWorkout(check, end) }
        }

        // Nothing until the hub has answered, so an older hub just doesn't offer it.
        if (state.training != null) BriefingCard(state.briefing, state.miles, onBriefing)
        if (state.connected) OutlinedButton(onClick = onCharts) { Text("Charts") }

        for ((group, trackers) in state.trackers.groupBy { it.group }) {
            Text(group, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            for (tracker in trackers) {
                TrackerCard(
                    tracker,
                    statuses[tracker.id],
                    text,
                    state.today?.entriesList.orEmpty().let {
                        text.activities(tracker, it) + text.sets(tracker, it) +
                            if (tracker.id == Meals.TRACKER) Foods.eaten(it) else emptyList()
                    },
                    onLog = { logging = tracker },
                    onOpen = { onDay(tracker) },
                    onPhoto = onMeal.takeIf { tracker.id == Meals.TRACKER },
                    onAgain = onAgain.takeIf { tracker.id == Meals.TRACKER },
                    onExercises = onExercises.takeIf { Exercises.offered(tracker) },
                )
            }
        }

        Comparisons(card?.factsList.orEmpty())

        Text(
            state.syncReport.ifEmpty { "Health Connect has not been synced yet." },
            style = MaterialTheme.typography.bodySmall,
        )
        if (!allowedUpdates) {
            Text(
                "New versions can come straight from the hub, once Android lets this app install them.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = { context.startActivity(Updater.allowScreen(context)) }) {
                Text("Allow updates")
            }
        }
        if (!allowedAsleep) {
            Text(
                "The 9 PM sync can fail while the phone is asleep, because Android blocks this app's network.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = { context.startActivity(BackgroundAccess.request(context)) }) {
                Text("Allow syncing while asleep")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !state.syncing, onClick = model::syncNow) {
                Text(if (state.syncing) "Syncing…" else "Sync Health Connect")
            }
            OutlinedButton(onClick = onSettings) { Text("Settings") }
        }
    }

    logging?.let { tracker ->
        // Names this entry, so tapping Log again after a failure counts a named food once.
        val id = remember(tracker) { UUID.randomUUID().toString() }
        LogDialog(tracker, text, onDismiss = { logging = null }, onLog = { amounts, activity, name, meal, at ->
            val calories = amounts.toMap()["calories"]
            if (name.isNotEmpty() && calories != null && meal != null) {
                model.logNamedFood(id, name, calories, amounts.toMap()["protein"], meal, at) { logging = null }
            } else {
                model.log(tracker.id, amounts, activity, meal, at)
                logging = null
            }
        })
    }
}

@Composable
private fun TrackerCard(
    tracker: Tracker,
    status: TrackerStatus?,
    text: TrackerText,
    details: List<String>,
    onLog: () -> Unit,
    onOpen: () -> Unit,
    onPhoto: (() -> Unit)? = null,
    onAgain: (() -> Unit)? = null,
    onExercises: (() -> Unit)? = null,
) {
    val (label, color) = when (status?.state) {
        TrackerState.TRACKER_STATE_DONE -> "Done" to Color(0xFF7BC67B)
        TrackerState.TRACKER_STATE_RESTING ->
            (if (tracker.optional) "Nothing yet today" else "Resting") to Color(0xFF9E9E9E)
        TrackerState.TRACKER_STATE_DUE -> "Due today" to Color(0xFFE0B040)
        TrackerState.TRACKER_STATE_OVERDUE -> {
            val days = status.daysOff
            "Overdue, $days ${if (days == 1) "day" else "days"} off" to Color(0xFFE57373)
        }
        TrackerState.TRACKER_STATE_NOT_STARTED -> "Not started" to Color(0xFF9E9E9E)
        else -> "…" to Color(0xFF9E9E9E)
    }
    val values = tracker.metricsList.mapNotNull { m ->
        text.today(m, status?.valuesMap?.get(m.id))
    }
    // Tapping the card opens what was logged today.
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tracker.name, style = MaterialTheme.typography.titleMedium)
                Text(label, color = color, style = MaterialTheme.typography.bodyMedium)
                if (values.isNotEmpty()) {
                    Text(values.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
                for (line in details) Text(line, style = MaterialTheme.typography.bodySmall)
            }
            onAgain?.let { TextButton(onClick = it) { Text("Again") } }
            onPhoto?.let { TextButton(onClick = it) { Text("Photo") } }
            onExercises?.let { TextButton(onClick = it) { Text("Exercises") } }
            TextButton(onClick = onLog) { Text("Log") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LogDialog(
    tracker: Tracker,
    text: TrackerText,
    // Set to fill in a day, at a time picked here. Otherwise it is logged now.
    day: LocalDate? = null,
    onDismiss: () -> Unit,
    onLog: (amounts: List<Pair<String, Double>>, activity: String, name: String, meal: Meal?, at: Instant) -> Unit,
) {
    var activity by remember { mutableStateOf("") }
    var meal by remember { mutableStateOf(Meal.now()) }
    var picked by remember { mutableStateOf<Instant?>(null) }
    val food = tracker.id == Meals.TRACKER
    var name by remember { mutableStateOf("") }
    val typed = remember { mutableStateMapOf<String, String>() }
    val sets = remember { mutableStateMapOf<String, String>() }
    // Null while something typed can't be logged.
    val metrics = tracker.metricsList.filter { !it.byExercise }
    val amounts = metrics.map { m ->
        if (m.sets) {
            TrackerText.eachSet(sets[m.id].orEmpty(), typed[m.id].orEmpty())?.map { m.id to it }
        } else {
            listOfNotNull(typed[m.id]?.toDoubleOrNull()?.takeIf { it > 0 }?.let { m.id to text.stored(m, it) })
        }
    }.let { all -> if (null in all) null else all.filterNotNull().flatten() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Log ${tracker.name.lowercase()}") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (name in tracker.activitiesList) {
                        FilterChip(
                            selected = name == activity,
                            onClick = { activity = name },
                            label = { Text(TrackerText.capital(name)) },
                        )
                    }
                }
                if (food) MealChips(meal) { meal = it }
                // Picking a meal starts the clock at its usual time.
                if (day != null) key(meal) { TimeOnDay(day, if (food) meal.usual else LocalTime.NOON) { picked = it } }
                if (food) NameField("Name, to log it again later", name) { name = it }
                for (metric in metrics) {
                    if (metric.sets) {
                        SetsRow(
                            text.label(metric),
                            sets[metric.id].orEmpty(),
                            typed[metric.id].orEmpty(),
                            onSets = { sets[metric.id] = it },
                            onReps = { typed[metric.id] = it },
                        )
                        continue
                    }
                    OutlinedTextField(
                        value = typed[metric.id].orEmpty(),
                        onValueChange = { typed[metric.id] = it },
                        label = { Text(text.label(metric)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
                if (metrics.any { it.sets }) {
                    Text(
                        "Up to ${TrackerText.MAX_SETS} sets. If the reps change between sets, log them separately.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (metrics.size > 1) {
                    Text("Leave a box empty to skip it.", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            val ready = !amounts.isNullOrEmpty() && (activity.isNotEmpty() || tracker.activitiesCount == 0) &&
                (name.isBlank() || amounts.any { it.first == "calories" }) &&
                picked?.isAfter(Instant.now()) != true
            TextButton(enabled = ready, onClick = {
                onLog(amounts.orEmpty(), activity, name.trim(), meal.takeIf { food }, picked ?: Instant.now())
            }) { Text("Log") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** "Pull-ups  [Sets] × [Reps]", or another [unit] than reps. */
@Composable
internal fun SetsRow(
    name: String,
    sets: String,
    reps: String,
    onSets: (String) -> Unit,
    onReps: (String) -> Unit,
    unit: String = "Reps",
) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f))
        for ((label, value, onChange) in listOf(Triple("Sets", sets, onSets), Triple(unit, reps, onReps))) {
            if (label == unit) Text("×")
            OutlinedTextField(
                value = value,
                onValueChange = onChange,
                label = { Text(label) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SettingsScreen(state: UiState, model: AppModel, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(state.address) }
    var token by remember { mutableStateOf("") }
    var exportStatus by remember { mutableStateOf("") }
    val available = remember {
        HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE
    }
    val askPermission = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
    ) { granted ->
        val missing = (HealthSync.PERMISSIONS + HealthArchive.PERMISSIONS).count { it !in granted }
        val text = if (missing == 0) "All allowed." else "$missing permissions are still off."
        if (state.configured) model.syncNow()
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    Column(
        Modifier.safeDrawingPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineLarge)
        Text("The hub", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("Address") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text(if (state.configured) "Token (leave empty to keep it)" else "Token") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "The token is HUB_TOKEN in the hub's .env file. An http address is not encrypted, " +
                "so use one only on the home network. Away from home, use the hub's Tailscale https address.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = address.isNotBlank() && (token.isNotBlank() || state.configured),
                onClick = { model.connect(address, token.ifBlank { Settings(context).token }) },
            ) { Text("Connect") }
            if (state.configured) OutlinedButton(onClick = onDone) { Text("Done") }
        }

        Text(
            "Distance",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 12.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(state.miles, onClick = { model.useMiles(true) }, label = { Text("Miles") })
            FilterChip(!state.miles, onClick = { model.useMiles(false) }, label = { Text("Kilometers") })
        }

        Text(
            "Health Connect",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 12.dp),
        )
        if (!available) {
            Text("Health Connect is not available on this phone.")
        } else {
            Text(
                "Workouts, sleep, weight, steps, resting heart rate and HRV go to the hub about " +
                    "every 15 minutes on Wi-Fi while the phone is in use, when you open the app, " +
                    "and between 9 and 10 PM even if the phone is asleep.",
                style = MaterialTheme.typography.bodySmall,
            )
            val nightly = remember { Settings(context).nightlyReport }
            if (nightly.isNotEmpty()) {
                Text("Last 9 PM sync: $nightly", style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "Every record you allow, such as heart rate through the day and sleep stages, is also " +
                    "kept on the hub in full, in case it's useful later.",
                style = MaterialTheme.typography.bodySmall,
            )
            val archive = remember(state.syncing) { Settings(context).archiveReport }
            if (archive.isNotEmpty()) Text("Archive: $archive", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { askPermission.launch(HealthSync.PERMISSIONS + HealthArchive.PERMISSIONS) }) {
                Text("Allow Health Connect")
            }
            OutlinedButton(onClick = {
                exportStatus = "Reading…"
                scope.launch {
                    exportStatus = try {
                        val dir = context.getExternalFilesDir(null) ?: context.filesDir
                        withContext(Dispatchers.IO) {
                            export(HealthReader(HealthConnectClient.getOrCreate(context)), dir)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        "Failed: ${e.message}"
                    }
                }
            }) { Text("Export the last 30 days to files") }
            if (exportStatus.isNotEmpty()) Text(exportStatus, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            "Version ${model.version}. New versions come from the hub, and show up on the main screen.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

/** Writes coverage.txt, workouts.csv and daily.csv, and says so. */
private suspend fun export(reader: HealthReader, dir: File): String {
    val days = 30L
    val granted = reader.granted()
    val report = reader.coverage(days, granted).joinToString("\n") { c ->
        val from = if (c.sources.isEmpty()) "" else "  (${c.sources.joinToString()})"
        "${c.type}: ${c.count}$from"
    }
    File(dir, "coverage.txt").writeText("Records in the last $days days\n\n$report\n")
    File(dir, "workouts.csv").writeText(reader.workoutsCsv(days, granted))
    File(dir, "daily.csv").writeText(reader.dailyCsv(days, granted))
    return "Saved coverage.txt, workouts.csv and daily.csv."
}

internal fun number(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString() else "%.1f".format(value)
