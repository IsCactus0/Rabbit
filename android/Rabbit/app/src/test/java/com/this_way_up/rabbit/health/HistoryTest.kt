package com.this_way_up.rabbit.health

import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class HistoryTest {
    private val start = Instant.parse("2026-10-01T00:00:00Z")

    @Test fun heartRateMappingPreservesAllSamplesAndOffsetsButRangeViewIsHalfOpen() {
        val offset = ZoneOffset.ofHours(8)
        val record = HeartRateRecord(
            startTime = start, endTime = start.plusSeconds(120),
            startZoneOffset = offset, endZoneOffset = null,
            metadata = Metadata.manualEntryWithId("heart-1", Device(manufacturer = "Samsung", model = "Watch", type = Device.TYPE_WATCH)),
            samples = listOf(
                HeartRateRecord.Sample(start, 60),
                HeartRateRecord.Sample(start.plusSeconds(30), 70),
                HeartRateRecord.Sample(start.plusSeconds(60), 80),
            ),
        ).toMeasurement()
        assertEquals(3, record.samples.size)
        assertEquals("heart-1", record.source.recordId)
        assertEquals("Samsung", record.source.device?.manufacturer)
        assertEquals(offset, record.startZoneOffset)
        assertNull(record.endZoneOffset)
        assertEquals(Metadata.RECORDING_METHOD_MANUAL_ENTRY, record.source.recordingMethod)
        val history = MeasurementHistory(MeasurementRange(start.plusSeconds(30), start.plusSeconds(60)), listOf(record), emptyList(), false)
        assertEquals(listOf(HeartRateSample(start.plusSeconds(30), 70)), history.samplesInRange)
    }

    @Test fun stepsPreserveWholeIntervalAndCount() {
        val record = StepsRecord(start, ZoneOffset.UTC, start.plusSeconds(3600), ZoneOffset.ofHours(1),
            1234, Metadata.manualEntryWithId("steps-1")).toMeasurement()
        assertEquals(start, record.start)
        assertEquals(start.plusSeconds(3600), record.end)
        assertEquals(1234L, record.count)
        assertEquals("steps-1", record.source.recordId)
        assertEquals(ZoneOffset.ofHours(1), record.endZoneOffset)
    }

    @Test fun measurementTypeIdsAreStableAndUnique() {
        // These ids are stored in the database; changing one would orphan saved records.
        assertEquals(listOf("heart", "steps", "sleep", "exercise", "hydration", "distance", "calories"), MeasurementType.entries.map { it.id })
        assertEquals(MeasurementType.STEPS, MeasurementType.fromId("steps"))
        assertNull(MeasurementType.fromId("unknown"))
    }

    @Test fun sleepStageTypesMatchHealthConnect() {
        assertEquals(SleepSessionRecord.STAGE_TYPE_UNKNOWN, SleepStageType.UNKNOWN)
        assertEquals(SleepSessionRecord.STAGE_TYPE_AWAKE, SleepStageType.AWAKE)
        assertEquals(SleepSessionRecord.STAGE_TYPE_SLEEPING, SleepStageType.SLEEPING)
        assertEquals(SleepSessionRecord.STAGE_TYPE_OUT_OF_BED, SleepStageType.OUT_OF_BED)
        assertEquals(SleepSessionRecord.STAGE_TYPE_LIGHT, SleepStageType.LIGHT)
        assertEquals(SleepSessionRecord.STAGE_TYPE_DEEP, SleepStageType.DEEP)
        assertEquals(SleepSessionRecord.STAGE_TYPE_REM, SleepStageType.REM)
        assertEquals(SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED, SleepStageType.AWAKE_IN_BED)
    }

    @Test fun sleepMappingKeepsStagesAndAsleepTimeExcludesAwakeStages() {
        val end = start.plusSeconds(3600)
        val record = SleepSessionRecord(
            startTime = start, startZoneOffset = ZoneOffset.UTC, endTime = end, endZoneOffset = null,
            metadata = Metadata.manualEntryWithId("sleep-1"), title = "Night", notes = null,
            stages = listOf(
                SleepSessionRecord.Stage(start, start.plusSeconds(1200), SleepSessionRecord.STAGE_TYPE_LIGHT),
                SleepSessionRecord.Stage(start.plusSeconds(1200), start.plusSeconds(1800), SleepSessionRecord.STAGE_TYPE_AWAKE),
                SleepSessionRecord.Stage(start.plusSeconds(1800), end, SleepSessionRecord.STAGE_TYPE_DEEP),
            ),
        ).toMeasurement()
        assertEquals("sleep-1", record.source.recordId)
        assertEquals("Night", record.title)
        assertEquals(3, record.stages.size)
        assertEquals(java.time.Duration.ofMinutes(50), record.asleepDuration)
        assertEquals(java.time.Duration.ofHours(1), record.copy(stages = emptyList()).asleepDuration)
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyRangeIsRejected() { MeasurementRange(start, start) }

    @Test(expected = IllegalArgumentException::class)
    fun reversedRangeIsRejected() { MeasurementRange(start.plusSeconds(1), start) }
}
