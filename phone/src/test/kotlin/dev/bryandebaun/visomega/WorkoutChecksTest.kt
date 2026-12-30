package dev.bryandebaun.visomega

import com.google.protobuf.Timestamp
import dev.bryandebaun.visomega.v1.WorkoutCheck
import dev.bryandebaun.visomega.v1.workoutCheck
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkoutChecksTest {
    private val zone = ZoneId.of("America/Chicago")

    private fun time(text: String): Timestamp =
        Timestamp.newBuilder().setSeconds(Instant.parse(text).epochSecond).build()

    private fun check(name: String = "Timed run", steps: Boolean = true): WorkoutCheck = workoutCheck {
        id = "w"
        title = name
        startedAt = time("2026-01-10T23:00:00Z")
        suggestedEnd = time("2026-01-10T23:40:59Z")
        recordedEnd = time("2026-01-11T00:50:00Z")
        fromSteps = steps
    }

    @Test
    fun `says what looks wrong, in local time`() {
        assertEquals("Timed run, Sat, Jan 10", WorkoutChecks.title(check(), zone))
        assertEquals(
            "Was this left running? You seem to have stopped moving at 5:40 PM, after 40 minutes.",
            WorkoutChecks.question(check(), zone),
        )
        assertEquals("Trim to 40 min", WorkoutChecks.trim(check()))
        assertEquals("Keep 110 min", WorkoutChecks.keep(check()))
    }

    @Test
    fun `says when it went by the heart rate, and copes without a name`() {
        assertEquals("Workout, Sat, Jan 10", WorkoutChecks.title(check(name = ""), zone))
        assertEquals(
            "Was this left running? Your heart rate stopped being read at 5:40 PM, after 40 minutes.",
            WorkoutChecks.question(check(steps = false), zone),
        )
    }
}
