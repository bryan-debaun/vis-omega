package dev.bryandebaun.visomega

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.protobuf.Timestamp
import dev.bryandebaun.visomega.v1.WorkoutCheck
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The words for a workout that looks left running. Plain functions, so they can be tested. */
object WorkoutChecks {
    private val DAY = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
    private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun title(check: WorkoutCheck, zone: ZoneId): String =
        "${check.title.ifEmpty { "Workout" }}, ${DAY.format(instant(check.startedAt).atZone(zone))}"

    fun question(check: WorkoutCheck, zone: ZoneId): String {
        val end = TIME.format(instant(check.suggestedEnd).atZone(zone))
        val sign = if (check.fromSteps) "You seem to have stopped moving" else "Your heart rate stopped being read"
        return "Was this left running? $sign at $end, after ${minutes(check, check.suggestedEnd)} minutes."
    }

    fun trim(check: WorkoutCheck): String = "Trim to ${minutes(check, check.suggestedEnd)} min"

    fun keep(check: WorkoutCheck): String = "Keep ${minutes(check, check.recordedEnd)} min"

    /** Whole minutes from the start, rounded down as the hub does. */
    private fun minutes(check: WorkoutCheck, end: Timestamp): Long =
        Duration.between(instant(check.startedAt), instant(end)).toMinutes()

    private fun instant(time: Timestamp): Instant = Instant.ofEpochSecond(time.seconds, time.nanos.toLong())
}

/** Asks about a workout that looks left running. Nothing changes until one of the buttons is tapped. */
@Composable
internal fun WorkoutCheckCard(check: WorkoutCheck, saving: Boolean, onEnd: (Timestamp) -> Unit) {
    val zone = ZoneId.systemDefault()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(WorkoutChecks.title(check, zone), style = MaterialTheme.typography.titleMedium)
            Text(WorkoutChecks.question(check, zone), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !saving, onClick = { onEnd(check.suggestedEnd) }) { Text(WorkoutChecks.trim(check)) }
                OutlinedButton(enabled = !saving, onClick = { onEnd(check.recordedEnd) }) {
                    Text(WorkoutChecks.keep(check))
                }
            }
        }
    }
}
