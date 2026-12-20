package dev.bryandebaun.visomega.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

/**
 * Grass swaying at dusk, with a line of text that changes and moves every [LINE_MS], and today's
 * status from the hub above it. A placeholder look: the redesign is issue #6.
 */
class SceneView(context: Context) : View(context) {

    private class Blade(val x: Float, val height: Float, val phase: Float, val color: Int)

    private val blades = Random(7).let { rng ->
        List(220) {
            Blade(
                x = rng.nextFloat(),
                height = 0.12f + rng.nextFloat() * 0.22f,
                phase = rng.nextFloat() * 6.28f,
                color = Color.rgb(50 + rng.nextInt(50), 90 + rng.nextInt(60), 35 + rng.nextInt(25)),
            )
        }
    }

    private val sky = Paint()
    private val grass = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(235, 225, 205)
        textAlign = Paint.Align.CENTER
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(200, 190, 175)
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()

    /** Set from any thread's callback on the main thread; the next frame uses it. */
    var board = Board(emptyList(), emptyList(), live = false)
        set(value) {
            val quipsChanged = value.quips != field.quips
            field = value
            if (quipsChanged) lineNumber = -1L
        }
    private val started = SystemClock.uptimeMillis()
    private var lineNumber = -1L
    private var line = ""

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        sky.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.rgb(14, 20, 42), Color.rgb(70, 45, 75), Color.rgb(190, 105, 65)),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        grass.strokeWidth = w / 320f
        text.textSize = h / 18f
        small.textSize = h / 34f
    }

    override fun onDraw(canvas: Canvas) {
        val elapsed = SystemClock.uptimeMillis() - started
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, sky)

        val seconds = elapsed / 1000f
        for (b in blades) {
            val x = b.x * w
            val top = h - b.height * h
            val sway = sin(seconds * 0.8f + b.phase + b.x * 4f) * w * 0.012f
            path.rewind()
            path.moveTo(x, h)
            path.quadTo(x, (h + top) / 2, x + sway, top)
            grass.color = b.color
            canvas.drawPath(path, grass)
        }

        val n = elapsed / LINE_MS
        if (n != lineNumber) {
            lineNumber = n
            // The hub's lines when there are any; the made-up ones only if it has never answered.
            val quips = board.quips
            line = when {
                quips.isNotEmpty() -> quips[(n % quips.size).toInt()]
                n == 0L -> "Hello from Vis Omega"
                else -> Roast.line(Random(n + started))
            }
            text.textSize = h / 18f
            val widest = w * 0.85f
            val measured = text.measureText(line)
            if (measured > widest) text.textSize *= widest / measured
        }
        // Moves between lines so nothing sits on the same pixels for long.
        canvas.drawText(line, w / 2, h * (0.2f + 0.08f * (n % 5)), text)

        // Today's status, drifting a little each minute for the same reason.
        val minute = elapsed / 60_000
        val dx = w * 0.02f * ((minute % 5) - 2)
        val dy = h * 0.01f * (minute % 3)
        var y = h * 0.07f + dy
        for (summaryLine in board.summary.ifEmpty { listOf(if (board.live) "Nothing due today." else "") }) {
            if (summaryLine.isEmpty()) continue
            fit(small, summaryLine, w * 0.9f, h / 34f)
            canvas.drawText(summaryLine, w / 2 + dx, y, small)
            y += small.textSize * 1.4f
        }

        postInvalidateOnAnimation()
    }

    private fun fit(paint: Paint, text: String, widest: Float, size: Float) {
        paint.textSize = size
        val measured = paint.measureText(text)
        if (measured > widest) paint.textSize = size * widest / measured
    }

    private companion object {
        const val LINE_MS = 12_000L
    }
}
