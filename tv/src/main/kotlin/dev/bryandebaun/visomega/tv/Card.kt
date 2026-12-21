package dev.bryandebaun.visomega.tv

import dev.bryandebaun.visomega.v1.TrackerState
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.PI
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONObject

data class Rating(val group: String, val rating: Int)

/** A comparison with people like you, as the hub words it. */
data class FactLine(val versus: String, val headline: String, val text: String, val source: String)

/** Everything the screen shows. Kept as plain values so the rules can be tested off-device. */
data class Card(
    /** The hub's date, YYYY-MM-DD. */
    val date: String = "",
    val overall: Int = 0,
    /** In the hub's order, which is the order around the Ω, clockwise from the top. */
    val groups: List<Rating> = emptyList(),
    /** Group to a short warning, such as "SLEEP 2D", for the groups with something overdue. */
    val flags: Map<String, String> = emptyMap(),
    val restingBpm: Double = 0.0,
    val facts: List<FactLine> = emptyList(),
    val quips: List<String> = emptyList(),
    /** False when this is the copy saved from the last time the hub answered. */
    val live: Boolean = false,
) {
    fun toJson(): String = JSONObject()
        .put("date", date)
        .put("overall", overall)
        .put("groups", JSONArray(groups.map { JSONObject().put("group", it.group).put("rating", it.rating) }))
        .put("flags", JSONObject(flags))
        .put("restingBpm", restingBpm)
        .put(
            "facts",
            JSONArray(
                facts.map {
                    JSONObject().put("versus", it.versus).put("headline", it.headline)
                        .put("text", it.text).put("source", it.source)
                },
            ),
        )
        .put("quips", JSONArray(quips))
        .toString()

    companion object {
        /** The saved copy, or an empty card if there is none or it can't be read. */
        fun fromJson(text: String?): Card = runCatching {
            val o = JSONObject(text ?: return Card())
            val flags = o.getJSONObject("flags")
            Card(
                date = o.getString("date"),
                overall = o.getInt("overall"),
                groups = o.getJSONArray("groups").objects().map { Rating(it.getString("group"), it.getInt("rating")) },
                flags = flags.keys().asSequence().associateWith { flags.getString(it) },
                restingBpm = o.getDouble("restingBpm"),
                facts = o.getJSONArray("facts").objects().map {
                    FactLine(it.getString("versus"), it.getString("headline"), it.getString("text"), it.getString("source"))
                },
                quips = o.getJSONArray("quips").let { a -> List(a.length()) { a.getString(it) } },
            )
        }.getOrDefault(Card())

        private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
    }
}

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
