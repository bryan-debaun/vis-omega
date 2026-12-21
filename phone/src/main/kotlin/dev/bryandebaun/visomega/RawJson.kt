package dev.bryandebaun.visomega

import androidx.health.connect.client.records.Record
import androidx.health.connect.client.units.BloodGlucose
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Power
import androidx.health.connect.client.units.Pressure
import androidx.health.connect.client.units.Temperature
import androidx.health.connect.client.units.TemperatureDelta
import androidx.health.connect.client.units.Velocity
import androidx.health.connect.client.units.Volume
import java.lang.reflect.Modifier

/**
 * A Health Connect record as JSON, with every field it has. It reads the record's getters instead
 * of listing fields per type, so a field added by a library update is kept too. Amounts carry their
 * unit, as in {"kilograms": 80.0}. Empty fields are left out.
 */
object RawJson {
    fun of(record: Record): String = buildString { write(fields(record)) }

    private fun fields(value: Any): Map<String, Any> =
        value.javaClass.methods
            .filter {
                it.parameterCount == 0 && !Modifier.isStatic(it.modifiers) && '$' !in it.name &&
                    it.name.length > 3 && it.name.startsWith("get") && it.name != "getClass"
            }
            .sortedBy { it.name }
            .mapNotNull { getter ->
                getter.invoke(value)?.let { getter.name.drop(3).replaceFirstChar(Char::lowercase) to it }
            }
            .toMap()

    private fun StringBuilder.write(value: Any?) {
        when (value) {
            null -> append("null")
            is Boolean, is Int, is Long -> append(value)
            is Double -> if (value.isFinite()) append(value) else append("null")
            is Float -> write(value.toDouble())
            is Map<*, *> -> list(value.entries, '{', '}') { (key, item) ->
                quote(key.toString())
                append(':')
                write(item)
            }
            is Collection<*> -> list(value, '[', ']') { write(it) }
            is Mass -> amount("kilograms", value.inKilograms)
            is Length -> amount("meters", value.inMeters)
            is Energy -> amount("kilocalories", value.inKilocalories)
            is Velocity -> amount("metersPerSecond", value.inMetersPerSecond)
            is Temperature -> amount("celsius", value.inCelsius)
            is TemperatureDelta -> amount("celsius", value.inCelsius)
            is Volume -> amount("liters", value.inLiters)
            is Power -> amount("watts", value.inWatts)
            is Pressure -> amount("millimetersOfMercury", value.inMillimetersOfMercury)
            is BloodGlucose -> amount("millimolesPerLiter", value.inMillimolesPerLiter)
            is Percentage -> amount("percent", value.value)
            // Times, offsets, durations and names all have a standard text form.
            is CharSequence, is Enum<*> -> quote(value.toString())
            else -> if (value.javaClass.name.startsWith("java.")) quote(value.toString()) else nested(value)
        }
    }

    /** Something with no fields still says what it is, such as a route that needs permission. */
    private fun StringBuilder.nested(value: Any) {
        val fields = fields(value)
        if (fields.isEmpty()) quote(value.javaClass.simpleName) else write(fields)
    }

    private fun StringBuilder.amount(unit: String, value: Double) = write(mapOf(unit to value))

    private fun <T> StringBuilder.list(items: Collection<T>, open: Char, close: Char, item: (T) -> Unit) {
        append(open)
        items.forEachIndexed { i, it ->
            if (i > 0) append(',')
            item(it)
        }
        append(close)
    }

    private fun StringBuilder.quote(text: String) {
        append('"')
        for (c in text) when {
            c == '"' || c == '\\' -> append('\\').append(c)
            // Postgres can't store this one.
            c == '\u0000' -> Unit
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
