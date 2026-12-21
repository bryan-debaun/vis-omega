package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.TrackerState
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong

// The rules of the Ω card's look, shared so the phone and the TV can't drift apart. Each app does
// its own drawing.

/** One tracker's status today, as the warnings need it. */
data class Item(val name: String, val group: String, val state: TrackerState, val daysOff: Int)

/** Sports-card tiers for a 0–99 rating. */
enum class Tier(val color: Int) {
    BRONZE(0xFFC98A52.toInt()),
    SILVER(0xFFC9D1DC.toInt()),
    GOLD(0xFFE8B04A.toInt());

    companion object {
        fun of(rating: Int): Tier = when {
            rating >= 75 -> GOLD
            rating >= 50 -> SILVER
            else -> BRONZE
        }
    }
}

object Labels {
    private val ABBREVIATIONS =
        mapOf("Engine" to "ENG", "Strength" to "STR", "Body and fuel" to "BOD", "Mind" to "MND", "Recovery" to "REC")

    /** Three letters for the Ω's labels. A group added later gets its first three letters. */
    fun abbreviation(group: String): String =
        ABBREVIATIONS[group] ?: group.filter(Char::isLetter).take(3).uppercase()

    /** One word for the stat list: "Body and fuel" is "BODY". */
    fun short(group: String): String = group.substringBefore(' ').uppercase()

    /** "Sleep" is SLEEP; a long name such as "Heart rate variability" goes by its initials, HRV. */
    fun tag(trackerName: String): String {
        val words = trackerName.split(' ').filter { it.isNotEmpty() }
        return if (words.size >= 3) words.joinToString("") { it.take(1) }.uppercase() else words.first().uppercase()
    }

    /** The groups with something overdue: the one tracker and its days off, or how many there are. */
    fun flags(items: List<Item>): Map<String, String> =
        items.filter { it.state == TrackerState.TRACKER_STATE_OVERDUE }
            .groupBy { it.group }
            .mapValues { (_, overdue) ->
                overdue.singleOrNull()?.let { "${tag(it.name)} ${it.daysOff}D" } ?: "${overdue.size} OVERDUE"
            }

    /** "2026-12-20" as "SUNDAY · DEC 20"; empty if the hub has not said. */
    fun date(iso: String): String = runCatching {
        LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("EEEE · MMM d", Locale.US)).uppercase(Locale.US)
    }.getOrDefault("")

    /** Breaks text into lines no wider than [width], by words. A single long word gets a line to itself. */
    fun wrap(text: String, width: Float, measure: (String) -> Float): List<String> {
        val lines = mutableListOf<String>()
        var line = ""
        for (word in text.split(' ').filter { it.isNotEmpty() }) {
            val longer = if (line.isEmpty()) word else "$line $word"
            if (line.isNotEmpty() && measure(longer) > width) {
                lines += line
                line = word
            } else {
                line = longer
            }
        }
        if (line.isNotEmpty()) lines += line
        return lines
    }
}

/** How the Ω moves. Pure functions of time, so they can be checked without a screen. */
object Motion {
    /** Lub-dub: a big swell, a small one, then rest. Pairs of (share of the beat, scale). */
    private val BEAT = listOf(0f to 1f, 0.10f to 1.035f, 0.22f to 1f, 0.32f to 1.018f, 0.46f to 1f, 1f to 1f)

    /** Red, violet, blue, teal, green. Never next to each other in a way that blends through yellow. */
    val COLORS = intArrayOf(0xFFFF3B5C.toInt(), 0xFFB44BFF.toInt(), 0xFF3D7BFF.toInt(), 0xFF1FC8C0.toInt(), 0xFF2EE57A.toInt())

    /** One sweep from red to green; it then comes back the same way. */
    const val SWEEP_MS = 9_000L

    /** The Ω's scale at [phase], from 0 to 1 through one heartbeat. */
    fun beat(phase: Float): Float {
        val p = phase.coerceIn(0f, 1f)
        val i = BEAT.indexOfFirst { it.first >= p }.coerceAtLeast(1)
        val (p0, s0) = BEAT[i - 1]
        val (p1, s1) = BEAT[i]
        return s0 + (s1 - s0) * ease((p - p0) / (p1 - p0))
    }

    /** How long one beat lasts at a resting heart rate; 60 a minute until the hub has one. */
    fun beatMs(bpm: Double): Long = (60_000 / if (bpm in 30.0..200.0) bpm else 60.0).roundToLong()

    /** The Ω's colour [ms] into the cycle. */
    fun color(ms: Long): Int {
        val sweep = (ms % (2 * SWEEP_MS)).let { if (it < SWEEP_MS) it else 2 * SWEEP_MS - it }
        val position = sweep.toFloat() / SWEEP_MS * (COLORS.size - 1)
        val i = position.toInt().coerceAtMost(COLORS.size - 2)
        return blend(COLORS[i], COLORS[i + 1], ease(position - i))
    }

    private fun ease(t: Float): Float = ((1 - cos(t.coerceIn(0f, 1f) * PI)) / 2).toFloat()

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun channel(shift: Int): Int {
            val x = (a shr shift) and 0xFF
            val y = (b shr shift) and 0xFF
            return (x + (y - x) * t).toInt().coerceIn(0, 255) shl shift
        }
        return (0xFF shl 24) or channel(16) or channel(8) or channel(0)
    }
}
