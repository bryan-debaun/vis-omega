package dev.bryandebaun.visomega

import android.animation.ValueAnimator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bryandebaun.visomega.v1.GetCardResponse
import dev.bryandebaun.visomega.v1.GroupRating
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val ALARM = Color(0xFFFF8A73)
private val DIM = Color(0xFF8A93A6)
private val LABEL = Color(0xFFAEB6C8)

/** The TV's Ω card, small enough to sit above the trackers: the beating Ω, the overall and each group. */
@Composable
fun OmegaHeader(card: GetCardResponse, flags: Map<String, String>) {
    val tier = Tier.of(card.overall)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Omega(card, flags.keys, Modifier.weight(1.25f).aspectRatio(1.05f))
            Column(Modifier.weight(1f)) {
                Text(tier.name, color = Color(tier.color), fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 3.sp)
                Text(
                    card.overall.toString(),
                    color = Color(tier.color),
                    fontWeight = FontWeight.Bold,
                    fontSize = 76.sp,
                    lineHeight = 80.sp,
                )
                Text("Overall, last ${card.windowDays} days", color = DIM, style = MaterialTheme.typography.bodySmall)
                if (card.restingBpm > 0) {
                    Text(
                        "${card.restingBpm.toInt()} bpm resting",
                        color = DIM,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            for (g in card.groupsList) GroupScore(g, flags[g.group], Modifier.weight(1f))
        }
    }
}

@Composable
private fun GroupScore(g: GroupRating, flag: String?, modifier: Modifier) {
    val spoken = "${g.group}: ${g.rating} out of 99" + if (flag == null) "" else ", overdue"
    Column(
        modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            g.rating.toString(),
            color = if (flag == null) Color(Tier.of(g.rating).color) else ALARM,
            fontWeight = FontWeight.Bold,
            fontSize = 24.sp,
        )
        Text(Labels.abbreviation(g.group), color = LABEL, fontSize = 12.sp, letterSpacing = 1.sp)
    }
}

@Composable
private fun Omega(card: GetCardResponse, overdue: Set<String>, modifier: Modifier) {
    // Read only while drawing, so a frame redraws the Ω without recomposing the screen.
    var time by remember { mutableLongStateOf(0L) }
    // Off when "Remove animations" is on in the phone's accessibility settings.
    val moving = remember { ValueAnimator.areAnimatorsEnabled() }
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        val start = withFrameMillis { it }
        while (true) withFrameMillis { time = it - start }
    }
    Canvas(modifier.clearAndSetSemantics { }) {
        // The TV's proportions, in units where the Ω's radius is 340.
        val unit = min(size.width / 750f, size.height / 712f)
        val radius = 340f * unit
        val center = Offset(size.width / 2, 376f * unit)
        drawWedges(card.groupsList, overdue, center, unit, time)

        val beat = Motion.beatMs(card.restingBpm)
        val swell = if (moving) Motion.beat((time % beat).toFloat() / beat) else 1f
        val color = Color(if (moving) Motion.color(time) else Motion.COLORS[2])
        val omega = omega(center, radius, foot = 150f * unit)
        scale(swell, center) {
            for ((width, alpha) in listOf(52f to 0.10f, 34f to 0.22f, 16f to 1f)) {
                drawPath(omega, color, alpha, Stroke(width * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

private fun DrawScope.drawWedges(groups: List<GroupRating>, overdue: Set<String>, center: Offset, unit: Float, time: Long) {
    if (groups.isEmpty()) return
    val full = 296f * unit
    val step = 360f / groups.size
    val pulse = (0.75 + 0.25 * cos(2 * PI * time / 4_800)).toFloat()
    groups.forEachIndexed { i, g ->
        val start = -90f + i * step - step / 2 + 1.5f
        fun wedge(radius: Float, color: Color, alpha: Float, stroke: Stroke? = null) {
            val corner = Offset(center.x - radius, center.y - radius)
            val box = Size(radius * 2, radius * 2)
            if (stroke == null) {
                drawArc(color, start, step - 3f, useCenter = true, corner, box, alpha)
            } else {
                drawArc(color, start, step - 3f, useCenter = true, corner, box, alpha, stroke)
            }
        }
        wedge(full, Color.White, 0.06f)
        val reach = g.rating / 99f * full
        val late = g.group in overdue
        if (g.rating > 0) wedge(reach, Color(Tier.of(g.rating).color), if (late) 0.82f * pulse else 0.82f)
        if (late) wedge(reach.coerceAtLeast(full * 0.15f), ALARM, pulse, Stroke(6f * unit, join = StrokeJoin.Round))
    }
}

private fun omega(center: Offset, radius: Float, foot: Float): Path {
    fun at(degrees: Double) = Math.toRadians(degrees).let {
        Offset(center.x + radius * cos(it).toFloat(), center.y + radius * sin(it).toFloat())
    }
    val left = at(125.0)
    val right = at(55.0)
    return Path().apply {
        moveTo(left.x - foot, left.y)
        lineTo(left.x, left.y)
        arcTo(Rect(center, radius), 125f, 290f, forceMoveTo = false)
        lineTo(right.x + foot, right.y)
    }
}
