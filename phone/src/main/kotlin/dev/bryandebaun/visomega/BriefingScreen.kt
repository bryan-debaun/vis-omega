package dev.bryandebaun.visomega

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.bryandebaun.visomega.v1.Briefing
import dev.bryandebaun.visomega.v1.Sport
import dev.bryandebaun.visomega.v1.Tip
import dev.bryandebaun.visomega.v1.Training
import dev.bryandebaun.visomega.v1.training

/** Today's workout on the main screen, or a way to plan one. */
@Composable
internal fun BriefingCard(briefing: Briefing?, miles: Boolean, onOpen: () -> Unit) {
    if (briefing == null) {
        OutlinedButton(onClick = onOpen) { Text("Plan a workout") }
        return
    }
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (briefing.saved) "Planned for today" else "Up today",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(briefing.title, style = MaterialTheme.typography.titleMedium)
            Text(
                Briefings.total(briefing.stepsList, Briefings.log(briefing, miles)),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** What to do in a workout, how it should feel, and why. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BriefingScreen(state: UiState, model: AppModel, onDone: () -> Unit) {
    var changingWeek by rememberSaveable { mutableStateOf(false) }
    val training = state.training
    if (changingWeek && training != null) {
        WeekScreen(
            training,
            saving = state.foodSaving,
            onSave = { model.saveTraining(it) { changingWeek = false } },
            onDone = { changingWeek = false },
        )
        return
    }
    BackHandler(onBack = onDone)
    val briefing = state.briefing

    Column(
        Modifier.safeDrawingPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(briefing?.title ?: "Plan a workout", style = MaterialTheme.typography.headlineMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((sport, name) in Briefings.SPORTS) {
                FilterChip(
                    selected = briefing?.sport == sport,
                    onClick = { model.loadBriefing(sport) },
                    label = { Text(name) },
                )
            }
        }
        state.briefingProblem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (briefing != null) Plan(briefing, state, model)
        if (training != null) TextButton(onClick = { changingWeek = true }) { Text("Change my week") }
        TextButton(onClick = onDone) { Text("Back") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Plan(briefing: Briefing, state: UiState, model: AppModel) {
    val log = Briefings.log(briefing, state.miles)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (minutes in Briefings.lengths(briefing.sport)) {
            FilterChip(
                selected = briefing.minutes == minutes,
                onClick = { model.loadBriefing(briefing.sport, minutes) },
                label = { Text("$minutes min") },
            )
        }
    }
    Text(Briefings.total(briefing.stepsList, log), style = MaterialTheme.typography.titleMedium)
    for (part in Briefings.parts(briefing.stepsList)) {
        val step = part.step
        val line = Briefings.line(part, log)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(Briefings.heading(part), style = MaterialTheme.typography.titleSmall)
                if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium)
                if (step.cue.isNotEmpty()) Text(step.cue, style = MaterialTheme.typography.bodySmall)
                part.rest?.cue?.takeIf { it.isNotEmpty() }?.let {
                    Text("In each rest: ${it.replaceFirstChar(Char::lowercase)}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (briefing.mostMeters > 0) {
        Text(
            "Stay under ${log.distance(briefing.mostMeters)} today: that is 10% past your longest run of the last 30 days.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (briefing.usualMeters > 0) {
        Text("Your usual distance is ${log.distance(briefing.usualMeters)}.", style = MaterialTheme.typography.bodyMedium)
    }
    if (briefing.saved) {
        Text(
            "This is your plan for today. Once the workout has synced, compare the two under Workout.",
            style = MaterialTheme.typography.bodySmall,
        )
    } else {
        Button(
            enabled = !state.foodSaving,
            onClick = { model.savePlan(briefing.sport, briefing.minutes) },
        ) { Text("Use this plan") }
    }
    for (tip in briefing.tipsList) TipRow(tip)
}

/** A piece of advice. Tapping it shows where it comes from. */
@Composable
private fun TipRow(tip: Tip) {
    var open by remember(tip) { mutableStateOf(false) }
    val links = LocalUriHandler.current
    Column(Modifier.padding(top = 4.dp)) {
        Text(tip.topic, style = MaterialTheme.typography.titleSmall)
        Text(tip.text, style = MaterialTheme.typography.bodyMedium)
        if (tip.sourcesCount == 0) return@Column
        TextButton(onClick = { open = !open }) {
            Text("${Briefings.evidence(tip)} ${if (open) "▴" else "▾"}")
        }
        if (open) {
            for (source in tip.sourcesList) {
                Text(source.finding, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { links.openUri(source.url) }) { Text(source.title) }
            }
        }
    }
}

/** Which day is for what, and what the plans need to know. */
@Composable
private fun WeekScreen(training: Training, saving: Boolean, onSave: (Training) -> Unit, onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    // By number, because those can be saved while the phone is turned.
    var week by rememberSaveable { mutableStateOf(training.weekList.map { it.number }) }
    var minutes by rememberSaveable { mutableStateOf(training.minutes.toString()) }
    var split by rememberSaveable { mutableStateOf(if (training.ergSplit > 0) Split.show(training.ergSplit) else "") }
    val length = minutes.toIntOrNull()?.takeIf { it in 20..180 }
    val pace = if (split.isEmpty()) 0.0 else Split.read(split)?.takeIf { it <= 240 }

    Column(
        Modifier.safeDrawingPadding().imePadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("My week", style = MaterialTheme.typography.headlineMedium)
        Briefings.DAYS.forEachIndexed { day, name ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f))
                SportPicker(Sport.forNumber(week[day]) ?: Sport.SPORT_UNSPECIFIED) { picked ->
                    week = week.mapIndexed { i, old -> if (i == day) picked.number else old }
                }
            }
        }
        OutlinedTextField(
            value = minutes,
            onValueChange = { minutes = it.trim() },
            label = { Text("Usual run or erg, in minutes") },
            singleLine = true,
            isError = length == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        OutlinedTextField(
            value = split,
            onValueChange = { split = it.trim() },
            label = { Text("Best 2k split on the erg, like 2:05") },
            singleLine = true,
            isError = pace == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            supportingText = {
                val read = if (pace != null && pace > 0) "${Split.show(pace)} for 500 m. " else ""
                Text("${read}Erg paces are worked out from this. A guess is fine; leave it empty to go by feel.")
            },
        )
        Button(
            enabled = !saving && length != null && pace != null,
            onClick = {
                if (length != null && pace != null) {
                    onSave(
                        training {
                            this.week += week.map { Sport.forNumber(it) ?: Sport.SPORT_UNSPECIFIED }
                            this.minutes = length
                            ergSplit = pace
                        },
                    )
                }
            },
        ) { Text("Save") }
        TextButton(onClick = onDone) { Text("Cancel") }
    }
}

@Composable
private fun SportPicker(sport: Sport, onPick: (Sport) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { choosing = true }) { Text("${Briefings.name(sport)} ▾") }
        DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            for (choice in listOf(Sport.SPORT_UNSPECIFIED) + Briefings.SPORTS.map { it.first }) {
                DropdownMenuItem(
                    text = { Text(Briefings.name(choice)) },
                    onClick = {
                        choosing = false
                        onPick(choice)
                    },
                )
            }
        }
    }
}
