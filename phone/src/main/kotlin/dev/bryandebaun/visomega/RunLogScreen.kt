package dev.bryandebaun.visomega

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.bryandebaun.visomega.v1.SplitEvery
import dev.bryandebaun.visomega.v1.StepKind
import dev.bryandebaun.visomega.v1.Workout
import dev.bryandebaun.visomega.v1.WorkoutStep
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

private fun title(workout: Workout): String = workout.title.ifEmpty { "Workout" }

/** A run, walk or erg piece: what was planned, what was done in it, and its splits. */
@Composable
internal fun WorkoutCard(workout: Workout, log: RunLog, zone: ZoneId, onEdit: () -> Unit) {
    val started = clock.format(Instant.ofEpochSecond(workout.startedAt.seconds).atZone(zone))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "${title(workout)} · $started · ${RunLog.minutes(workout)} min",
                style = MaterialTheme.typography.titleMedium,
            )
            if (workout.plannedStepsCount > 0) {
                Text(
                    "Planned: ${Briefings.total(workout.plannedStepsList, log)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (workout.stepsCount == 0) {
                Text(
                    if (log.erg) {
                        "The watch can't see the erg. Add your splits to log the distance."
                    } else {
                        "On a treadmill, the watch guesses the distance from your steps. Add the speeds to correct it and see splits."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                workout.stepsList.forEachIndexed { i, step ->
                    Text(
                        "${RunLog.name(step.kind)}: ${log.line(step, workout.stepResultsList.getOrNull(i))}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Briefings.compared(workout.plannedStepsList, workout.stepsList, log)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    "Splits ${log.every(workout.splitEvery)}",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                workout.splitsList.forEachIndexed { i, split ->
                    Text("${i + 1}. ${log.line(split)}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            OutlinedButton(onClick = onEdit) { Text(if (workout.stepsCount > 0) "Change" else if (log.erg) "Add splits" else "Add speeds") }
        }
    }
}

/** Keeps what was typed when the phone is turned. */
private val rowsSaver = listSaver<SnapshotStateList<StepRow>, String>(
    save = { rows -> rows.flatMap { listOf(it.kind.name, it.minutes, it.speed, it.effort) } },
    restore = { saved ->
        saved.chunked(4) { (kind, minutes, speed, effort) -> StepRow(StepKind.valueOf(kind), minutes, speed, effort) }
            .toMutableStateList()
    },
)

/** Says what was done in a workout, block by block, and how to split it. */
@Composable
internal fun StepsScreen(
    workout: Workout,
    log: RunLog,
    saving: Boolean,
    onSave: (List<WorkoutStep>, SplitEvery) -> Unit,
    onDone: () -> Unit,
) {
    BackHandler(onBack = onDone)
    val logged = workout.stepsCount > 0
    val rows = rememberSaveable(saver = rowsSaver) {
        (if (logged) log.rows(workout.stepsList) else RunLog.EMPTY).toMutableStateList()
    }
    val before = when {
        logged -> workout.splitEvery
        workout.hasLastSplitEvery() -> workout.lastSplitEvery
        else -> null
    }
    var byTime by rememberSaveable { mutableStateOf(before?.let(log::byTime) ?: false) }
    var every by rememberSaveable { mutableStateOf(before?.let(log::typed) ?: log.usualSplit) }
    var clearing by remember { mutableStateOf(false) }
    val steps = log.steps(rows)?.takeIf { it.isNotEmpty() }
    val split = log.splitEvery(byTime, every)

    Column(
        Modifier.safeDrawingPadding().imePadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title(workout), style = MaterialTheme.typography.headlineMedium)
        Text(
            "Add a block for each ${if (log.erg) "piece" else "speed"}, in order. Effort is how hard it felt, from 1 to 10, and can stay empty. " +
                "If you started the watch early, begin with a rest at 0.",
            style = MaterialTheme.typography.bodySmall,
        )
        val starts = listOf(
            "As planned" to log.planned(workout.plannedStepsList),
            "Same as last time" to log.rows(workout.lastStepsList),
        )
        if (!logged) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((name, start) in starts) {
                    if (start.isEmpty()) continue
                    OutlinedButton(
                        onClick = {
                            rows.clear()
                            rows += start
                        },
                    ) { Text(name) }
                }
            }
        }
        rows.forEachIndexed { i, row ->
            StepCard(row, log.speedUnit, onChange = { rows[i] = it }, onRemove = { rows.removeAt(i) })
        }
        OutlinedButton(onClick = { rows.add(RunLog.nextPlace(rows), StepRow(StepKind.STEP_KIND_WORK)) }) {
            Text("Add a block")
        }
        Text(
            if (steps == null) {
                "Every block needs minutes and ${if (log.erg) "a split, such as 220 for 2:20" else "a speed"}."
            } else {
                "${log.total(steps)}. The watch recorded ${RunLog.minutes(workout)} min."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Splits", style = MaterialTheme.typography.titleSmall)
        Text(
            "From the first Work block to the last, so without the warm-up and cool-down.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = !byTime,
                onClick = {
                    if (byTime) every = log.usualSplit
                    byTime = false
                },
                label = { Text("Distance") },
            )
            FilterChip(
                selected = byTime,
                onClick = {
                    if (!byTime) every = "5"
                    byTime = true
                },
                label = { Text("Time") },
            )
            NumberField(
                "Every (${if (byTime) "min" else log.distanceUnit})",
                every,
                Modifier.weight(1f),
                wrong = split == null,
            ) { every = it }
        }
        Button(
            enabled = !saving && steps != null && split != null,
            onClick = { if (steps != null && split != null) onSave(steps, split) },
        ) { Text("Save") }
        if (logged) {
            TextButton(enabled = !saving, onClick = { clearing = true }) { Text("Use the watch's distance instead") }
        }
        TextButton(onClick = onDone) { Text("Cancel") }
    }

    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Use the watch's distance?") },
            text = { Text("This takes the blocks and splits off this workout.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearing = false
                        onSave(emptyList(), workout.splitEvery)
                    },
                ) { Text("Take them off") }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("Keep them") } },
        )
    }
}

@Composable
private fun StepCard(row: StepRow, speedUnit: String, onChange: (StepRow) -> Unit, onRemove: () -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TextButton(onClick = { choosing = true }) { Text("${RunLog.name(row.kind)} ▾") }
                    DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                        for ((kind, name) in RunLog.KINDS) {
                            DropdownMenuItem(
                                text = { Text(name) },
                                onClick = {
                                    choosing = false
                                    onChange(row.copy(kind = kind))
                                },
                            )
                        }
                    }
                }
                TextButton(onClick = onRemove) { Text("Remove") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Minutes", row.minutes, Modifier.weight(1f)) { onChange(row.copy(minutes = it)) }
                NumberField(speedUnit, row.speed, Modifier.weight(1f)) { onChange(row.copy(speed = it)) }
                NumberField("Effort", row.effort, Modifier.weight(1f)) { onChange(row.copy(effort = it)) }
            }
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    wrong: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.trim()) },
        label = { Text(label, maxLines = 1) },
        singleLine = true,
        isError = wrong,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier,
    )
}
