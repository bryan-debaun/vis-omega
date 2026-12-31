package dev.bryandebaun.visomega.watch

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ProgressIndicatorDefaults
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.bryandebaun.visomega.Briefings
import dev.bryandebaun.visomega.RunLog
import dev.bryandebaun.visomega.v1.StepKind
import dev.bryandebaun.visomega.v1.WatchPlan
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** Whether the screen is dimmed, and when it was last allowed to change. */
    private var dimmedAt by mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(
            AmbientLifecycleObserver(
                this,
                object : AmbientLifecycleObserver.AmbientLifecycleCallback {
                    override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
                        dimmedAt = System.currentTimeMillis()
                    }

                    override fun onUpdateAmbient() {
                        dimmedAt = System.currentTimeMillis()
                    }

                    override fun onExitAmbient() {
                        dimmedAt = null
                    }
                },
            ),
        )
        // Goes on with a plan whose countdown Android had stopped.
        if (Runs.run.value != null) RunService.start(this)
        setContent {
            MaterialTheme {
                AppScaffold(Modifier.background(Color.Black)) {
                    val run by Runs.run.collectAsStateWithLifecycle()
                    val current = run
                    when {
                        current == null -> PlanScreen()
                        current.over -> DoneScreen()
                        else -> RunScreen(current, dimmedAt)
                    }
                }
            }
        }
    }
}

/** Today's plan, and the way to start it. */
@Composable
private fun PlanScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved by Plans.plan.collectAsStateWithLifecycle()
    val note by Plans.note.collectAsStateWithLifecycle()
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleStartEffect(Unit) {
        today = LocalDate.now()
        val asking = scope.launch { Plans.refresh(context) }
        onStopOrDispose { asking.cancel() }
    }
    val plan = saved?.takeIf { it.date == today.toString() && it.hasBriefing() }
    // Without the permission it counts all the same, but the watch face has no icon to come back by.
    val askForIcon = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (plan != null) {
            Runs.change { Run.start(plan, System.currentTimeMillis()) }
            RunService.start(context)
        }
    }
    val list = rememberTransformingLazyColumnState()
    ScreenScaffold(
        scrollState = list,
        edgeButton = {
            EdgeButton(onClick = { scope.launch { Plans.refresh(context) } }) {
                Text(if (plan == null) "Ask again" else "Update")
            }
        },
    ) { padding ->
        TransformingLazyColumn(state = list, contentPadding = padding) {
            if (plan == null) {
                item { ListHeader { Text("Vis Omega") } }
                item { Centered("No plan for today. Make one in the phone app.") }
            } else {
                planItems(plan) { askForIcon.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
            note?.let { item { Centered(it) } }
        }
    }
}

private fun TransformingLazyColumnScope.planItems(plan: WatchPlan, onStart: () -> Unit) {
    val briefing = plan.briefing
    val log = Briefings.log(briefing, plan.miles)
    item { ListHeader { Text(briefing.title, textAlign = TextAlign.Center) } }
    item { Centered("${RunLog.trimmed(briefing.stepsList.sumOf { it.seconds } / 60.0)} min") }
    item { Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text("Start", Modifier.fillMaxWidth(), textAlign = TextAlign.Center) } }
    item { Centered("You get 5 minutes to stretch and set up. Start your usual workout app when the plan begins: this one records nothing.") }
    val parts = Briefings.parts(briefing.stepsList)
    items(parts.size) { i ->
        val part = parts[i]
        Card(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
            Text(Briefings.heading(part), color = color(part.step.kind), style = MaterialTheme.typography.titleSmall)
            val each = Briefings.each(part, log)
            val goals = if (each == null) {
                Run.goals(part.step, log)
            } else {
                listOf("${Briefings.goal(part, log)}: $each") + Run.goals(part.step.toBuilder().setMeters(0.0).build(), log)
            }
            if (goals.isNotEmpty()) Text(goals.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Centered(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall,
    )
}

/** The block being done, with the time left. [dimmedAt] is when a dimmed screen was last redrawn. */
@Composable
private fun RunScreen(run: Run, dimmedAt: Long?) {
    if (run.over) return
    val color = run.now?.let { color(it.kind) } ?: Color.White
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(run, dimmedAt) {
        clock = System.currentTimeMillis()
        while (dimmedAt == null && run.pausedAt == null) {
            // Wakes just after the shown second changes.
            delay((run.left(System.currentTimeMillis()) - 1).mod(1000L) + 1)
            clock = System.currentTimeMillis()
        }
    }
    val left = run.left(clock).coerceAtLeast(0)
    val log = Briefings.log(run.plan.briefing, run.plan.miles)
    val dimmed = dimmedAt != null
    ScreenScaffold {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (!dimmed) {
                CircularProgressIndicator(
                    progress = { 1f - left / run.length.toFloat() },
                    modifier = Modifier.fillMaxSize().padding(4.dp),
                    colors = ProgressIndicatorDefaults.colors(indicatorColor = color),
                )
            }
            Column(Modifier.padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (run.pausedAt != null) "Paused" else run.title(),
                    color = if (dimmed) Color.Gray else color,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (dimmed && run.pausedAt == null) {
                    Text(Run.roughly(left), color = Color.LightGray, style = MaterialTheme.typography.titleLarge)
                } else {
                    Text(
                        Run.clock(left),
                        color = if (dimmed) Color.LightGray else Color.White,
                        style = MaterialTheme.typography.numeralMedium,
                    )
                }
                val goals = run.now?.let { Run.goals(it, log) } ?: listOf("Stretch and set up", "Start your other app at 0:00")
                // The speed or split on its own, and the rest smaller, so that the buttons fit too.
                for (line in listOf(goals.take(1), goals.drop(1))) {
                    if (line.isEmpty()) continue
                    Text(
                        line.joinToString(" · "),
                        textAlign = TextAlign.Center,
                        color = if (dimmed) Color.Gray else Color.White,
                        style = if (line.size > 1) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                    )
                }
                if (!dimmed) {
                    Spacer(Modifier.height(6.dp))
                    Controls(run)
                }
            }
        }
    }
}

@Composable
private fun Controls(run: Run) {
    fun change(to: Run.(Long) -> Run?) = Runs.change { it?.to(System.currentTimeMillis()) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (run.pausedAt == null) {
            Round(R.drawable.pause, "Pause") { change { paused(it) } }
            Round(R.drawable.skip, "Next block") { change { skipped(it) } }
        } else {
            Round(R.drawable.play, "Go on") { change { resumed(it) } }
            Round(R.drawable.stop, "End the plan") { change { null } }
        }
    }
}

@Composable
private fun Round(icon: Int, label: String, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick) { Icon(painterResource(icon), contentDescription = label) }
}

@Composable
private fun DoneScreen() {
    val list = rememberTransformingLazyColumnState()
    ScreenScaffold(
        scrollState = list,
        edgeButton = { EdgeButton(onClick = { Runs.change { null } }) { Text("Close") } },
    ) { padding ->
        TransformingLazyColumn(state = list, contentPadding = padding) {
            item { ListHeader { Text("Done") } }
            item { Centered("Now end the workout in your usual app too, so it stops recording.") }
        }
    }
}

private fun color(kind: StepKind): Color = when (kind) {
    StepKind.STEP_KIND_WARM_UP -> Color(0xFFE8B04A)
    StepKind.STEP_KIND_REST -> Color(0xFF7FB4E8)
    StepKind.STEP_KIND_COOL_DOWN -> Color(0xFF7BC6B0)
    else -> Color(0xFFFF8A65)
}
