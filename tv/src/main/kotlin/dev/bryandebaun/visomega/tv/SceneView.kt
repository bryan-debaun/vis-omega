package dev.bryandebaun.visomega.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import dev.bryandebaun.visomega.Labels
import dev.bryandebaun.visomega.Motion
import dev.bryandebaun.visomega.Tier
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * The Ω card (issue #6): a glowing Ω that beats at your resting heart rate and slowly changes
 * colour, wedges inside it sized by each group's rating, a sports-card panel of ratings, and a
 * rotating comparison with people like you, over a field of stars.
 *
 * Drawn in a fixed 1920×1080 layout, scaled to fit the screen. The whole picture drifts a few
 * pixels each minute, so nothing sits on the same pixels for hours.
 */
class SceneView(context: Context) : View(context) {

    /** Set on the main thread; the next frame uses it. */
    var card = Card()
        set(value) {
            if (value.quips != field.quips) quipNumber = -1L
            field = value
        }

    private val started = SystemClock.uptimeMillis()
    private var quipNumber = -1L
    private var quip = ""
    private var quipLines = emptyList<String>()

    private class Star(val x: Float, val y: Float, val r: Float, val alpha: Float, val phase: Float)

    private val stars = Random(7).let { rng ->
        List(160) {
            Star(
                x = rng.nextFloat() * W,
                y = rng.nextFloat() * H,
                r = 0.6f + rng.nextFloat() * rng.nextFloat() * 2.2f,
                alpha = 0.25f + rng.nextFloat() * 0.6f,
                phase = rng.nextFloat() * 6.28f,
            )
        }
    }

    private class Nebula(val x: Float, val y: Float, val rx: Float, val ry: Float, color: Int, alpha: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            val inner = Color.argb((alpha * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
            shader = RadialGradient(0f, 0f, 1f, inner, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
    }

    private val nebulas = listOf(
        Nebula(560f, 380f, 720f, 520f, Color.rgb(59, 42, 107), 0.55f),
        Nebula(1520f, 820f, 760f, 460f, Color.rgb(22, 66, 91), 0.5f),
        Nebula(1650f, 160f, 520f, 320f, Color.rgb(91, 31, 69), 0.35f),
    )

    private val bold = Typeface.create("sans-serif", Typeface.BOLD)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)

    private val omega = Path().apply {
        val (x1, y1) = point(125.0, R)
        val (x2, y2) = point(55.0, R)
        moveTo(x1 - 170f, y1)
        lineTo(x1, y1)
        arcTo(RectF(CX - R, CY - R, CX + R, CY + R), 125f, 290f, false)
        lineTo(x2 + 170f, y2)
    }

    private val heart = Path().apply {
        moveTo(12f, 21f)
        cubicTo(12f, 21f, 3.5f, 15.7f, 1.4f, 10.6f)
        cubicTo(-0.2f, 6.5f, 2.6f, 1.5f, 7f, 1.5f)
        cubicTo(9.2f, 1.5f, 10.8f, 2.7f, 12f, 4.4f)
        cubicTo(13.2f, 2.7f, 14.8f, 1.5f, 17f, 1.5f)
        cubicTo(21.4f, 1.5f, 24.2f, 6.5f, 22.6f, 10.6f)
        cubicTo(20.5f, 15.7f, 12f, 21f, 12f, 21f)
        close()
    }

    private val wedge = Path()
    private val oval = RectF()

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis() - started
        // "Remove animations" in the TV's accessibility settings holds everything still.
        val moving = ValueAnimator.areAnimatorsEnabled()
        val t = if (moving) now else 0L

        canvas.drawColor(BACKGROUND)
        val scale = min(width / W, height / H)
        canvas.save()
        canvas.translate((width - W * scale) / 2, (height - H * scale) / 2)
        canvas.scale(scale, scale)

        drawSky(canvas, t)
        val minute = now / 60_000
        canvas.translate(12f * ((minute % 5) - 2), 8f * ((minute % 3) - 1))
        drawWedges(canvas, t)
        drawOmega(canvas, t, moving)
        drawPanel(canvas, now, t, moving)
        drawQuip(canvas, now)
        canvas.restore()

        postInvalidateOnAnimation()
    }

    private fun drawSky(canvas: Canvas, t: Long) {
        for (n in nebulas) {
            canvas.save()
            canvas.translate(n.x, n.y)
            canvas.scale(n.rx, n.ry)
            canvas.drawCircle(0f, 0f, 1f, n.paint)
            canvas.restore()
        }
        fill.color = Color.WHITE
        val seconds = t / 1000f
        for (s in stars) {
            val twinkle = 0.85f + 0.15f * sin(seconds * 0.6f + s.phase)
            fill.alpha = (s.alpha * twinkle * 255).toInt()
            canvas.drawCircle(s.x, s.y, s.r, fill)
        }
        fill.alpha = 255
    }

    private fun drawWedges(canvas: Canvas, t: Long) {
        stroke.strokeWidth = 2f
        stroke.color = Color.argb(18, 255, 255, 255)
        for (r in listOf(75f, 150f, 225f, 300f)) canvas.drawCircle(CX, CY, r, stroke)

        val groups = card.groups
        if (groups.isEmpty()) return
        val step = 360f / groups.size
        val pulse = (0.75f + 0.25f * cos(2 * PI * t / 4_800.0)).toFloat()
        groups.forEachIndexed { i, g ->
            val mid = -90f + i * step
            val start = mid - step / 2 + GAP / 2
            val sweep = step - GAP
            val flag = card.flags[g.group]
            val tier = Tier.of(g.rating)

            sector(start, sweep, INNER)
            fill.color = Color.argb(9, 255, 255, 255)
            canvas.drawPath(wedge, fill)
            stroke.color = Color.argb(20, 255, 255, 255)
            canvas.drawPath(wedge, stroke)

            if (g.rating > 0) {
                sector(start, sweep, g.rating / 99f * INNER)
                fill.color = tier.color
                fill.alpha = ((if (flag != null) pulse else 1f) * 0.82f * 255).toInt()
                canvas.drawPath(wedge, fill)
                fill.alpha = 255
            }
            if (flag != null) {
                sector(start, sweep, (g.rating / 99f * INNER).coerceAtLeast(INNER * 0.15f))
                stroke.color = ALARM
                stroke.alpha = (pulse * 255).toInt()
                stroke.strokeWidth = 4f
                canvas.drawPath(wedge, stroke)
                stroke.strokeWidth = 2f
            }
            drawWedgeLabel(canvas, mid, g, tier, flag)
        }
    }

    private fun drawWedgeLabel(canvas: Canvas, angle: Float, g: Rating, tier: Tier, flag: String?) {
        val (lx, ly) = point(angle.toDouble(), R + 72f)
        val number = g.rating.toString()
        val abbreviation = Labels.abbreviation(g.group)
        val numberWidth = measure(number, 40f, bold, 0f)
        val abbreviationWidth = measure(abbreviation, 26f, bold, 0.08f)
        val c = cos(Math.toRadians(angle.toDouble()))
        // Labels on the left end at the point, so they grow away from the Ω, never across it.
        val anchor = { width: Float ->
            when {
                c > 0.3 -> lx
                c < -0.3 -> lx - width
                else -> lx - width / 2
            }
        }
        val y = ly + 14f
        var x = anchor(numberWidth + 12f + abbreviationWidth)
        x += draw(canvas, number, x, y, 40f, bold, if (flag != null) ALARM_TEXT else tier.color) + 12f
        draw(canvas, abbreviation, x, y, 26f, bold, LABEL, 0.08f)
        // The warning goes underneath, so a long one can't push the label off the screen.
        if (flag != null) draw(canvas, flag, anchor(measure(flag, 22f, bold, 0.06f)), y + 32f, 22f, bold, ALARM_TEXT, 0.06f)
    }

    private fun drawOmega(canvas: Canvas, t: Long, moving: Boolean) {
        val beat = Motion.beatMs(card.restingBpm)
        val size = if (moving) Motion.beat((t % beat).toFloat() / beat) else 1f
        val color = if (moving) Motion.color(t) else Motion.COLORS[2]
        canvas.save()
        canvas.scale(size, size, CX, CY)
        stroke.color = color
        for ((width, alpha) in listOf(44f to 0.10f, 28f to 0.22f, 12f to 1f)) {
            stroke.strokeWidth = width
            stroke.alpha = (alpha * 255).toInt()
            canvas.drawPath(omega, stroke)
        }
        stroke.alpha = 255
        canvas.restore()
    }

    private fun drawPanel(canvas: Canvas, now: Long, t: Long, moving: Boolean) {
        val x = PANEL_X
        val tier = Tier.of(card.overall)
        val date = Labels.date(card.date) + if (card.live) "" else "  ·  OFFLINE"
        var y = 172f
        if (card.groups.isNotEmpty()) {
            val tierWidth = draw(canvas, tier.name, x, y, 22f, bold, tier.color, 0.24f)
            draw(canvas, date, x + tierWidth + 16f, y, 22f, regular, DIM, 0.14f)

            y = 358f
            val overallWidth = draw(canvas, card.overall.toString(), x, y, 176f, bold, tier.color)
            draw(canvas, "OVR", x + overallWidth + 20f, y - 42f, 30f, bold, TEXT, 0.18f)
            draw(canvas, "last 14 days", x + overallWidth + 20f, y - 8f, 20f, regular, DIM)

            fill.color = Color.argb(31, 255, 255, 255)
            canvas.drawRect(x, 386f, x + PANEL_W, 388f, fill)

            y = 466f
            card.groups.forEachIndexed { i, g ->
                val cx = x + (i % 2) * 300f
                val cy = y + (i / 2) * 70f
                val color = if (card.flags[g.group] != null) ALARM_TEXT else Tier.of(g.rating).color
                draw(canvas, g.rating.toString(), cx, cy, 52f, bold, color)
                draw(canvas, Labels.short(g.group), cx + 86f, cy, 24f, medium, LABEL, 0.12f)
            }
            y += ((card.groups.size + 1) / 2) * 70f + 4f
        } else {
            draw(canvas, date, x, y, 22f, regular, DIM, 0.14f)
            y = 240f
        }

        // The heart beats with the Ω.
        val beat = Motion.beatMs(card.restingBpm)
        val heartScale = if (moving) 1f + (Motion.beat((t % beat).toFloat() / beat) - 1f) * 5f else 1f
        canvas.save()
        canvas.translate(x, y - 36f)
        canvas.scale(44f / 24f * heartScale, 40f / 22f * heartScale, 12f, 11f)
        fill.color = HEART
        canvas.drawPath(heart, fill)
        canvas.restore()
        if (card.restingBpm > 0) {
            val bpmWidth = draw(canvas, card.restingBpm.toInt().toString(), x + 62f, y, 44f, medium, TEXT)
            draw(canvas, "bpm resting · the Ω beats with it", x + 62f + bpmWidth + 18f, y, 22f, regular, DIM)
        } else {
            draw(canvas, "No resting heart rate yet", x + 62f, y, 22f, regular, DIM)
        }

        if (card.facts.isNotEmpty()) drawFact(canvas, now, y + 40f)
    }

    private fun drawFact(canvas: Canvas, now: Long, top: Float) {
        val index = ((now / FACT_MS) % card.facts.size).toInt()
        val fact = card.facts[index]
        val x = PANEL_X + 26f
        val inner = PANEL_W - 52f

        val tagY = top + 40f
        val headlineY = tagY + 66f
        val headlineWidth = measure(fact.headline, 52f, bold, 0f)
        val beside = inner - headlineWidth - 18f
        val stacked = beside < 240f
        val textX = if (stacked) x else x + headlineWidth + 18f
        val lines = Labels.wrap(fact.text, if (stacked) inner else beside) { measure(it, 24f, regular, 0f) }
        val firstLineY = if (stacked) headlineY + 40f else headlineY
        val lastLineY = firstLineY + (lines.size - 1) * 31f
        val sourceY = maxOf(headlineY, lastLineY) + 32f
        val bottom = sourceY + 22f

        fill.color = Color.argb(13, 255, 255, 255)
        canvas.drawRoundRect(PANEL_X, top, PANEL_X + PANEL_W, bottom, 14f, 14f, fill)
        stroke.color = Color.argb(26, 255, 255, 255)
        stroke.strokeWidth = 1.5f
        canvas.drawRoundRect(PANEL_X, top, PANEL_X + PANEL_W, bottom, 14f, 14f, stroke)

        val tag = "VS. ${fact.versus.uppercase()}"
        fitDraw(canvas, tag, x, tagY, 18f, bold, ACCENT, 0.2f, inner - 80f)
        for (i in card.facts.indices) {
            fill.color = if (i == index) ACCENT else Color.argb(51, 255, 255, 255)
            canvas.drawCircle(PANEL_X + PANEL_W - 31f - (card.facts.size - 1 - i) * 18f, tagY - 6f, 5f, fill)
        }

        draw(canvas, fact.headline, x, headlineY, 52f, bold, TEXT)
        lines.forEachIndexed { i, line -> draw(canvas, line, textX, firstLineY + i * 31f, 24f, regular, FACT_TEXT) }
        fitDraw(canvas, fact.source, x, sourceY, 16f, regular, SOURCE, 0f, inner)
    }

    private fun drawQuip(canvas: Canvas, now: Long) {
        val n = now / QUIP_MS
        if (n != quipNumber) {
            quipNumber = n
            // The hub's lines when there are any; the made-up ones only if it has never answered.
            val quips = card.quips
            quip = when {
                quips.isNotEmpty() -> quips[(n % quips.size).toInt()]
                n == 0L -> "Hello from Vis Omega"
                else -> Roast.line(Random(n + started))
            }
            quipLines = emptyList()
        }
        // Two lines at most: a long line gets smaller type rather than a third.
        var lines = quipLines
        if (lines.isEmpty()) {
            var size = 44f
            while (true) {
                lines = Labels.wrap(quip, QUIP_W) { measure(it, size, medium, 0f) }
                if (lines.size <= 2 || size <= 30f) break
                size -= 2f
            }
            quipLines = lines
            quipSize = size
        }
        lines.forEachIndexed { i, line ->
            val width = measure(line, quipSize, medium, 0f)
            draw(canvas, line, QUIP_CENTER - width / 2, 944f + i * quipSize * 1.2f, quipSize, medium, TEXT)
        }
    }

    private var quipSize = 44f

    private fun sector(start: Float, sweep: Float, radius: Float) {
        wedge.rewind()
        wedge.moveTo(CX, CY)
        oval.set(CX - radius, CY - radius, CX + radius, CY + radius)
        wedge.arcTo(oval, start, sweep, false)
        wedge.close()
    }

    private fun style(size: Float, typeface: Typeface, spacing: Float) {
        text.textSize = size
        text.typeface = typeface
        text.letterSpacing = spacing
    }

    private fun measure(s: String, size: Float, typeface: Typeface, spacing: Float): Float {
        style(size, typeface, spacing)
        return text.measureText(s)
    }

    /** Draws [s] with its left end at [x] on baseline [y], and says how wide it was. */
    private fun draw(
        canvas: Canvas,
        s: String,
        x: Float,
        y: Float,
        size: Float,
        typeface: Typeface,
        color: Int,
        spacing: Float = 0f,
    ): Float {
        style(size, typeface, spacing)
        text.color = color
        canvas.drawText(s, x, y, text)
        return text.measureText(s)
    }

    /** As [draw], but smaller if it would be wider than [widest]. */
    private fun fitDraw(
        canvas: Canvas,
        s: String,
        x: Float,
        y: Float,
        size: Float,
        typeface: Typeface,
        color: Int,
        spacing: Float,
        widest: Float,
    ) {
        val measured = measure(s, size, typeface, spacing)
        draw(canvas, s, x, y, if (measured > widest) size * widest / measured else size, typeface, color, spacing)
    }

    private fun point(degrees: Double, radius: Float): Pair<Float, Float> {
        val a = Math.toRadians(degrees)
        return (CX + radius * cos(a)).toFloat() to (CY + radius * sin(a)).toFloat()
    }

    private companion object {
        const val W = 1920f
        const val H = 1080f
        const val CX = 640f
        const val CY = 500f
        const val R = 340f
        const val INNER = 300f
        const val GAP = 3f
        const val PANEL_X = 1300f
        const val PANEL_W = 560f
        const val QUIP_CENTER = 650f
        const val QUIP_W = 1140f
        const val QUIP_MS = 12_000L
        const val FACT_MS = 20_000L

        val BACKGROUND = Color.rgb(7, 8, 18)
        val TEXT = Color.rgb(236, 230, 218)
        val LABEL = Color.rgb(174, 182, 200)
        val DIM = Color.rgb(138, 147, 166)
        val FACT_TEXT = Color.rgb(213, 217, 227)
        val SOURCE = Color.rgb(125, 134, 154)
        val ACCENT = Color.rgb(143, 180, 255)
        val ALARM = Color.rgb(255, 107, 79)
        val ALARM_TEXT = Color.rgb(255, 138, 115)
        val HEART = Color.rgb(240, 103, 158)
    }
}
