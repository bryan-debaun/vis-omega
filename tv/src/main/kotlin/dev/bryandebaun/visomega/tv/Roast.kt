package dev.bryandebaun.visomega.tv

import kotlin.random.Random

/**
 * Builds a rude line from templates. Add words to any list and they mix with the rest.
 * The jokes are about skipping the work, never about weight, food or looks.
 */
object Roast {
    private val templates = listOf(
        "{opener}, you {adjective} {noun}. The {gear} misses you.",
        "Skipped again? {verdict}, you {adjective} {noun}.",
        "Even the dog went outside today, you {noun}.",
        "Your {gear} filed a missing person report, you {adjective} {noun}.",
        "{opener}. The couch has a damn dent shaped like you.",
        "{verdict}. Get up, you {adjective} {noun}.",
    )

    private val words = mapOf(
        "opener" to listOf("Holy shit", "Well, damn", "Oh, for fuck's sake", "Look at this", "Hell of an effort"),
        "adjective" to listOf("half-assed", "horizontal", "magnificently lazy", "decorative", "goddamn", "unplugged"),
        "noun" to listOf("couch barnacle", "throw pillow", "bench ornament", "sack of excuses", "houseplant", "jackass"),
        "gear" to listOf("erg", "bike", "soccer ball", "pull-up bar", "running shoes"),
        "verdict" to listOf("Bold strategy", "Pathetic", "Absolute bullshit", "Truly inspiring crap"),
    )

    private val slot = Regex("\\{(\\w+)\\}")

    fun line(rng: Random): String =
        slot.replace(templates.random(rng)) { match -> words.getValue(match.groupValues[1]).random(rng) }
            .replaceFirstChar { it.uppercase() }
            .replace("shoes misses", "shoes miss")
}
