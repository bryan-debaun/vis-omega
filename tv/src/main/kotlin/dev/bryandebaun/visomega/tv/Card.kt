package dev.bryandebaun.visomega.tv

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
