package dev.bryandebaun.visomega

import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Mass
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawJsonTest {
    private val t0 = Instant.parse("2026-12-20T12:00:00Z")
    private val t1 = Instant.parse("2026-12-20T12:01:00Z")
    private val zone = ZoneOffset.ofHours(-6)
    private val meta = Metadata.manualEntryWithId("abc")

    private fun has(json: String, part: String) = assertTrue("$part is not in $json", part in json)

    @Test
    fun `keeps every sample in a series`() {
        val json = RawJson.of(
            HeartRateRecord(t0, zone, t1, zone, listOf(HeartRateRecord.Sample(t0, 61), HeartRateRecord.Sample(t1, 64)), meta),
        )
        has(json, """"samples":[{"beatsPerMinute":61,"time":"2026-12-20T12:00:00Z"},{"beatsPerMinute":64,"time":"2026-12-20T12:01:00Z"}]""")
        has(json, """"startZoneOffset":"-06:00"""")
        has(json, """"id":"abc"""")
    }

    @Test
    fun `says which unit an amount is in, and leaves out what is empty`() {
        val json = RawJson.of(WeightRecord(t0, null, Mass.kilograms(80.5), meta))
        has(json, """"weight":{"kilograms":80.5}""")
        assertFalse("zoneOffset" in json)
    }

    @Test
    fun `keeps sleep stages, and escapes text`() {
        val stage = SleepSessionRecord.Stage(t0, t1, SleepSessionRecord.STAGE_TYPE_REM)
        val json = RawJson.of(SleepSessionRecord(t0, zone, t1, zone, meta, "a \"nap\"\n", null, listOf(stage)))
        has(json, """"stages":[{"endTime":"2026-12-20T12:01:00Z","stage":6,"startTime":"2026-12-20T12:00:00Z"}]""")
        has(json, "\"title\":\"a \\\"nap\\\"\\u000a\"")
    }

    @Test
    fun `dates a single moment by its time`() {
        val raw = HealthArchive.raw(WeightRecord(t0, null, Mass.kilograms(80.5), meta))
        assertEquals(t0 to t0, raw.start to raw.end)
        assertEquals("Weight", HealthArchive.name(WeightRecord::class))
    }
}
