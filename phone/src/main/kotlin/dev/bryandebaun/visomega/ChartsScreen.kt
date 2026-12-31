package dev.bryandebaun.visomega

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.bryandebaun.visomega.v1.Chart
import dev.bryandebaun.visomega.v1.ChartKind
import dev.bryandebaun.visomega.v1.Link
import java.time.LocalDate
import java.time.temporal.ChronoUnit.DAYS
import kotlin.math.abs

// Checked against this app's backgrounds, also for color blindness. The order matters for that.
private val COLORS = Charts.KINDS.zip(
    listOf(0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFD28E05, 0xFFE24D8B, 0xFF0AAC23, 0xFF9C9C9C).map(::Color),
).toMap()
private val BLUE = COLORS.getValue("walking")

/** The past months in charts, from the hub's reports, the same ones Metabase draws from. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChartsScreen(state: UiState, model: AppModel, onDone: () -> Unit) {
    var range by rememberSaveable { mutableStateOf(Charts.Range.QUARTER) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val today = state.today?.date?.let(LocalDate::parse) ?: LocalDate.now()
    val found = state.charts
    // Kept here, so coming back from a link finds the same place.
    val scroll = rememberScrollState()
    LaunchedEffect(Unit) { model.loadCharts() }

    val link = found?.linksList?.find { it.question == open }
    if (link != null) {
        LinkScreen(link, today, onDone = { open = null })
        return
    }
    BackHandler(onBack = onDone)

    Column(
        Modifier.safeDrawingPadding().padding(20.dp).verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Charts", style = MaterialTheme.typography.headlineMedium)
        state.chartsProblem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
            found == null -> if (state.chartsProblem == null) Text("Loading…")
            found.chartsCount == 0 -> Text("Nothing to draw yet. Sync Health Connect first.")
            else -> {
                Note("Data up to ${found.upTo}. Tap a chart, or drag along it, to read a week.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in Charts.Range.entries) {
                        FilterChip(selected = range == choice, onClick = { range = choice }, label = { Text(choice.label) })
                    }
                }
                for (chart in found.chartsList) ChartCard(chart, range, today)

                if (found.linksCount > 0) {
                    Text("What goes with what", style = MaterialTheme.typography.titleLarge)
                    Note(
                        "From -1 to 1: near 0, the two have nothing to do with each other. " +
                            "This never says which one causes the other. Tap one to see its points.",
                    )
                }
                for (item in found.linksList) {
                    Card(onClick = { open = item.question }, enabled = item.count > 0, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text(item.question, style = MaterialTheme.typography.titleSmall)
                            Text(Charts.answer(item), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        TextButton(onClick = onDone) { Text("Back") }
    }
}

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChartCard(chart: Chart, range: Charts.Range, today: LocalDate) {
    val marks = remember(chart, range, today) { Charts.marks(chart, range, today) }
    var picked by remember(chart, range) { mutableStateOf<LocalDate?>(null) }
    var numbers by rememberSaveable(chart.title) { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(chart.title, style = MaterialTheme.typography.titleMedium)
        Note(chart.about)
        if (marks.isEmpty()) {
            Text("Nothing in these months.")
            return@Column
        }
        val mark = marks.find { it.day == picked } ?: marks.last()
        Text(Charts.whenIs(chart, mark, today), style = MaterialTheme.typography.labelMedium)
        Text(Charts.says(chart, mark), style = MaterialTheme.typography.titleMedium)

        val bars = chart.kind == ChartKind.CHART_KIND_BARS
        if (bars) {
            // The legend, with what the picked week had of each.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (kind in Charts.KINDS.filter { kind -> marks.any { kind in it.values } }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(10.dp).background(COLORS.getValue(kind), CircleShape))
                        Text("$kind ${Charts.number(mark.values[kind] ?: 0.0, 0)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Plot(chart, marks, mark, Charts.span(marks, range, today), "${chart.title}. ${Charts.behind(chart, marks)}") { picked = it }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Charts.behind(chart, marks), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { numbers = !numbers }) { Text(if (numbers) "Hide numbers" else "Numbers") }
        }
        if (numbers) {
            for (row in marks.asReversed()) {
                val kinds = Charts.KINDS.filter { it in row.values }.joinToString { "$it ${Charts.number(row.values.getValue(it), 0)}" }
                Text(
                    "${Charts.whenIs(chart, row, today)}: ${Charts.says(chart, row)}" + if (bars) " ($kinds)" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** Where the numbers go: room for labels on the left and below. */
private class Frame(size: Size, density: Density, val ticks: List<Double>) {
    val area = with(density) { Rect(44.dp.toPx(), 8.dp.toPx(), size.width - 8.dp.toPx(), size.height - 22.dp.toPx()) }

    fun y(value: Double) = area.bottom - ((value - ticks.first()) / (ticks.last() - ticks.first())).toFloat() * area.height
}

private class Ink(val measurer: TextMeasurer, val label: TextStyle, val grid: Color, val picked: Color, val surface: Color)

@Composable
private fun ink() = Ink(
    rememberTextMeasurer(),
    MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
    MaterialTheme.colorScheme.onSurface,
    MaterialTheme.colorScheme.surface,
)

/** Lines across, with their numbers. */
private fun DrawScope.grid(frame: Frame, ink: Ink) {
    for (tick in frame.ticks) {
        val y = frame.y(tick)
        drawLine(ink.grid, Offset(frame.area.left, y), Offset(frame.area.right, y), 1.dp.toPx())
        val text = ink.measurer.measure(Charts.tick(tick, frame.ticks), ink.label)
        drawText(text, topLeft = Offset(frame.area.left - text.size.width - 6.dp.toPx(), y - text.size.height / 2f))
    }
}

/** A word below the chart, kept inside it. */
private fun DrawScope.below(text: String, x: Float, frame: Frame, ink: Ink) {
    val label = ink.measurer.measure(text, ink.label)
    val left = (x - label.size.width / 2f).coerceIn(0f, size.width - label.size.width)
    drawText(label, topLeft = Offset(left, frame.area.bottom + 5.dp.toPx()))
}

/** A dot with a ring in the background's color, so it stands apart from what is under it. */
private fun DrawScope.dot(at: Offset, color: Color, ink: Ink, radius: Float = 4.dp.toPx()) {
    drawCircle(ink.surface, radius + 2.dp.toPx(), at)
    drawCircle(color, radius, at)
}

/** Calls [onTouch] for a tap, and all along a drag to the side. Up and down still scrolls. */
private fun Modifier.touched(key: Any, onTouch: Density.(Offset, Size) -> Unit) = this
    .pointerInput(key) { detectTapGestures { onTouch(it, Size(size.width.toFloat(), size.height.toFloat())) } }
    .pointerInput(key) {
        detectHorizontalDragGestures { change, _ ->
            change.consume()
            onTouch(change.position, Size(size.width.toFloat(), size.height.toFloat()))
        }
    }

@Composable
private fun Plot(
    chart: Chart,
    marks: List<Charts.Mark>,
    picked: Charts.Mark,
    span: Pair<LocalDate, LocalDate>,
    description: String,
    onPick: (LocalDate) -> Unit,
) {
    val ink = ink()
    val bars = chart.kind == ChartKind.CHART_KIND_BARS
    val (from, until) = span
    val ticks = remember(marks) {
        Charts.ticks(if (bars) 0.0 else marks.minOf { it.total }, marks.maxOf { it.total })
    }
    val onPickNow by rememberUpdatedState(onPick)
    val days = DAYS.between(from, until).toFloat()
    // A week is drawn at its middle.
    val middle = if (chart.kind == ChartKind.CHART_KIND_DOTS) 0.5f else 3.5f
    fun x(frame: Frame, day: LocalDate) = frame.area.left + (DAYS.between(from, day) + middle) / days * frame.area.width

    Canvas(
        Modifier.fillMaxWidth().height(180.dp)
            .semantics { contentDescription = description }
            .touched(listOf(marks, span)) { at, size ->
                val frame = Frame(size, this, ticks)
                onPickNow(marks.minBy { abs(x(frame, it.day) - at.x) }.day)
            },
    ) {
        val frame = Frame(size, this, ticks)
        grid(frame, ink)
        for (month in Charts.months(from, until)) {
            below(Charts.month(month), frame.area.left + DAYS.between(from, month) / days * frame.area.width, frame, ink)
        }
        val at = x(frame, picked.day)
        val slot = 7 / days * frame.area.width
        if (bars) {
            val wide = maxOf(slot, 6.dp.toPx())
            drawRect(ink.picked, Offset(at - wide / 2, frame.area.top), Size(wide, frame.area.height), alpha = 0.18f)
        } else {
            drawLine(ink.label.color, Offset(at, frame.area.top), Offset(at, frame.area.bottom), 1.dp.toPx(), alpha = 0.6f)
        }
        when (chart.kind) {
            ChartKind.CHART_KIND_BARS -> for (mark in marks) bar(mark, x(frame, mark.day), slot, frame)
            ChartKind.CHART_KIND_DOTS -> for (mark in marks) dot(Offset(x(frame, mark.day), frame.y(mark.total)), BLUE, ink)
            else -> for (run in Charts.runs(marks)) {
                val points = run.map { Offset(x(frame, it.day), frame.y(it.total)) }
                if (points.size == 1) dot(points.single(), BLUE, ink)
                val path = Path()
                points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
                drawPath(path, BLUE, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        if (!bars) dot(Offset(at, frame.y(picked.total)), ink.picked, ink, 5.dp.toPx())
    }
}

/** One week's bar, stacked from the bottom, with gaps between. */
private fun DrawScope.bar(mark: Charts.Mark, x: Float, slot: Float, frame: Frame) {
    val gap = 2.dp.toPx()
    val width = (slot - gap).coerceIn(1.dp.toPx(), 24.dp.toPx())
    val shown = Charts.KINDS.filter { (mark.values[it] ?: 0.0) > 0 }
    var below = 0.0
    for (kind in shown) {
        val bottom = frame.y(below)
        below += mark.values.getValue(kind)
        val last = kind == shown.last()
        val top = frame.y(below) + if (last) 0f else gap
        // Too thin to see next to its gap.
        if (bottom - top < 0.5f) continue
        val round = if (last) CornerRadius(minOf(4.dp.toPx(), width / 2, bottom - top)) else CornerRadius.Zero
        val path = Path().apply {
            addRoundRect(RoundRect(Rect(x - width / 2, top, x + width / 2, bottom), topLeft = round, topRight = round))
        }
        drawPath(path, COLORS.getValue(kind))
    }
}

/** The points behind one link. */
@Composable
private fun LinkScreen(link: Link, today: LocalDate, onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    var picked by remember(link) { mutableStateOf(link.pointsList.last()) }
    var numbers by remember { mutableStateOf(false) }
    val ink = ink()
    val across = remember(link) { Charts.ticks(link.pointsList.minOf { it.x }, link.pointsList.maxOf { it.x }) }
    val up = remember(link) { Charts.ticks(link.pointsList.minOf { it.y }, link.pointsList.maxOf { it.y }) }
    fun place(frame: Frame, x: Double, y: Double) =
        Offset(frame.area.left + ((x - across.first()) / (across.last() - across.first())).toFloat() * frame.area.width, frame.y(y))

    fun says(x: Double, y: Double) = "${link.xName} ${Charts.number(x, 1)}, ${link.yName} ${Charts.number(y, 1)}"

    Column(
        Modifier.safeDrawingPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(link.question, style = MaterialTheme.typography.headlineSmall)
        Text(Charts.answer(link))
        Note("Even a strong link doesn't say which one causes the other, or whether something else causes both.")

        Text(Charts.day(picked.day, today), style = MaterialTheme.typography.labelMedium)
        Text(says(picked.x, picked.y), style = MaterialTheme.typography.titleMedium)

        Note("Up: ${link.yName}")
        Canvas(
            Modifier.fillMaxWidth().height(300.dp)
                .semantics { contentDescription = "${link.question}. ${Charts.answer(link)}" }
                .touched(link) { at, size ->
                    val frame = Frame(size, this, up)
                    picked = link.pointsList.minBy { (place(frame, it.x, it.y) - at).getDistanceSquared() }
                },
        ) {
            val frame = Frame(size, this, up)
            grid(frame, ink)
            for (tick in across) below(Charts.tick(tick, across), place(frame, tick, up.first()).x, frame, ink)
            // Seen through, so days on top of each other show.
            for (p in link.pointsList) drawCircle(BLUE, 4.dp.toPx(), place(frame, p.x, p.y), alpha = 0.7f)
            dot(place(frame, picked.x, picked.y), ink.picked, ink, 5.dp.toPx())
        }
        Note("Across: ${link.xName}")

        TextButton(onClick = { numbers = !numbers }) { Text(if (numbers) "Hide numbers" else "Numbers") }
        if (numbers) {
            for (p in link.pointsList.asReversed()) {
                Text("${Charts.day(p.day, today)}: ${says(p.x, p.y)}", style = MaterialTheme.typography.bodySmall)
            }
        }
        TextButton(onClick = onDone) { Text("Back") }
    }
}
