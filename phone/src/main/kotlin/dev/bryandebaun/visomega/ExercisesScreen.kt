package dev.bryandebaun.visomega

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.bryandebaun.visomega.v1.Exercise
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/** Find an exercise by its name, by what it looks like, or by muscle, and log sets of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExercisesScreen(state: UiState, model: AppModel, day: LocalDate? = null, onDone: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf("") }
    var bodyweight by rememberSaveable { mutableStateOf(true) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val today = state.today?.date?.let(LocalDate::parse) ?: LocalDate.now()
    val find = { model.findExercises(query.trim(), group, bodyweight) }
    LaunchedEffect(query, group, bodyweight) { find() }

    val found = state.exercises
    val exercise = found?.exercisesList?.find { it.id == open }
    if (exercise != null) {
        ExerciseScreen(exercise, model, today, day, onLogged = find, onDone = { open = null })
        return
    }
    BackHandler(onBack = onDone)

    Column(
        Modifier.safeDrawingPadding().imePadding().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Exercises", style = MaterialTheme.typography.headlineMedium)
        day?.takeIf { it != today }?.let { Text("For ${Day.name(it, today)}, at a time you pick.") }
        OutlinedTextField(
            value = query,
            // The hub takes no more than this.
            onValueChange = { query = it.take(200) },
            label = { Text("Name, or what it looks like") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val groups = found?.groupsList.orEmpty()
            val picked = Exercises.path(groups, group)
            for (choice in Exercises.choices(groups, group)) {
                FilterChip(
                    selected = choice in picked,
                    onClick = { group = Exercises.afterTap(groups, group, choice) },
                    label = { Text(choice.name) },
                )
            }
            FilterChip(selected = bodyweight, onClick = { bodyweight = !bodyweight }, label = { Text("No weights") })
        }
        state.exercisesProblem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(found?.exercisesList.orEmpty(), key = { it.id }) { item ->
                Card(onClick = { open = item.id }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(item.name, style = MaterialTheme.typography.titleMedium)
                        Text(item.mainGroupsList.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        Exercises.last(item, today)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            when {
                found == null -> if (state.exercisesProblem == null) item { Text("Loading…") }
                found.exercisesCount == 0 -> item { Text("Nothing found. Try other words, or fewer.") }
                found.more -> item {
                    Text("There are more. Type or pick a group to narrow it down.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        TextButton(onClick = onDone) { Text("Back") }
    }
}

@Composable
private fun ExerciseScreen(
    exercise: Exercise,
    model: AppModel,
    today: LocalDate,
    day: LocalDate?,
    onLogged: () -> Unit,
    onDone: () -> Unit,
) {
    BackHandler(onBack = onDone)
    var sets by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<Instant?>(null) }
    var saving by remember { mutableStateOf(false) }
    val amounts = TrackerText.eachSet(sets, amount)
    val links = LocalUriHandler.current

    Column(
        Modifier.safeDrawingPadding().imePadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(exercise.name, style = MaterialTheme.typography.headlineMedium)
        if (exercise.aliasesCount > 0) Text("Also called ${exercise.aliasesList.joinToString()}")
        Text(exercise.mainGroupsList.joinToString("\n"), style = MaterialTheme.typography.titleSmall)
        if (exercise.otherGroupsCount > 0) {
            Text("Also works: ${exercise.otherGroupsList.joinToString()}", style = MaterialTheme.typography.bodySmall)
        }
        Text(Exercises.needs(exercise), style = MaterialTheme.typography.bodySmall)

        Exercises.last(exercise, today)?.let { Text(it) }
        if (day != null && day != today) TimeOnDay(day, LocalTime.NOON) { picked = it }
        SetsRow(
            "You did",
            sets,
            amount,
            onSets = { sets = it },
            onReps = { amount = it },
            unit = if (exercise.held) "Seconds" else "Reps",
        )
        Button(
            enabled = !amounts.isNullOrEmpty() && !saving && picked?.isAfter(Instant.now()) != true,
            onClick = {
                saving = true
                model.log(
                    exercise.trackerId,
                    amounts.orEmpty().map { exercise.metricId to it },
                    at = picked ?: Instant.now(),
                    exerciseId = exercise.id,
                ) {
                    saving = false
                    onLogged()
                }
            },
        ) { Text(if (saving) "Logging…" else "Log") }
        Text(
            "No sets means one, so you can log each as you finish it.",
            style = MaterialTheme.typography.bodySmall,
        )

        // Some start with what it is good for, so they are not numbered.
        for (step in exercise.stepsList) Text(step)

        Text(Exercises.credit(exercise.source), style = MaterialTheme.typography.bodySmall)
        Row {
            if (exercise.source.url.isNotEmpty()) {
                TextButton(onClick = { links.openUri(exercise.source.url) }) { Text("Source") }
            }
            TextButton(onClick = { links.openUri(exercise.source.licenseUrl) }) { Text("License") }
        }
        TextButton(onClick = onDone) { Text("Back") }
    }
}
