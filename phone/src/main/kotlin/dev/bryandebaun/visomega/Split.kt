package dev.bryandebaun.visomega

import java.util.Locale

/** A split on the erg: the time for 500 m, such as 2:05. The hub keeps it in seconds. */
object Split {
    /** One digit of minutes, two of seconds and maybe a tenth, with or without the marks between them. */
    private val TYPED = Regex("""(\d)[:.]?([0-5]\d)(?:\.?(\d))?""")

    /** "2:05", or "2:05.5" when there is a tenth. */
    fun show(seconds: Double): String {
        val tenths = Math.round(seconds * 10)
        val whole = "%d:%02d".format(Locale.US, tenths / 600, tenths / 10 % 60)
        return if (tenths % 10 == 0L) whole else "$whole.${tenths % 10}"
    }

    /** Seconds from "2:05", or from "205" and "2055", which a number keyboard can type. */
    fun read(typed: String): Double? {
        val (minutes, seconds, tenth) = TYPED.matchEntire(typed)?.destructured ?: return null
        return (minutes.toInt() * 60 + seconds.toInt() + (tenth.toIntOrNull() ?: 0) / 10.0).takeIf { it >= FASTEST }
    }

    /** Faster than anyone rows. */
    private const val FASTEST = 75.0
}
