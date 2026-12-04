package com.flappedear.vbd.coach

import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.progress.ProgressSegment
import com.flappedear.betterdriver.analysis.progress.ProjectedSample
import com.flappedear.betterdriver.analysis.compare.ChartPoint
import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.Verbosity
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FBBD-527: two laps side by side on the map and by distance, with their pedals and steering wheel. */
class LapStudyTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `two laps of a session on the map, with the pedals, the wheel and the corner times`() {
        val store = SimStore(dir)
        val drive = IbtReplay.replay(OvalLaps.ibt(5, startDate = 1_764_582_000L), speed = 0.0) { facts, utc ->
            Drive(store, facts, utc, CoachSettings(verbosity = Verbosity.Off), null, "clip", "test", realTime = false)
        }
        val id = assertNotNull(drive.finish()).id
        val reviewed = SessionReports.of(store, id)
        val laps = reviewed.report.laps
        assertTrue(laps.size >= 3, "laps: $laps")
        val best = laps.indexOfFirst { it.fastest }
        val other = laps.indices.first { it != best }

        val study = assertNotNull(reviewed.study(other, best))
        assertEquals(laps[other].number, study.mine.number)
        assertEquals(laps[best].number, study.reference.number)
        assertTrue(study.lengthMeters > 100, "length ${study.lengthMeters}")
        assertTrue(study.delta.flatten().isNotEmpty(), "a time delta by distance")
        for (lap in listOf(study.mine, study.reference)) {
            assertTrue(lap.line.flatten().size > 20, "lap ${lap.number} on the map")
            assertTrue(lap.speed.flatten().isNotEmpty(), "speed")
            // The oval's pedals: full throttle on the straights, 80 % brake before the turns; the wheel at 0.5 rad.
            val throttle = lap.throttle.flatten().map { it.value }
            val brake = lap.brake.flatten().map { it.value }
            val wheel = lap.steering.flatten().map { it.value }
            assertEquals(100.0, throttle.max(), 0.5, "throttle in %")
            assertTrue(throttle.min() < 50.0)
            assertEquals(80.0, brake.max(), 0.5, "brake in %")
            assertEquals(Math.toDegrees(0.5), wheel.max(), 0.5, "steering in degrees")
            // FBBD-543: the engine and the gear, recorded from the start, now in the study too.
            assertTrue(lap.rpm.flatten().all { it.value >= 3000.0 } && lap.rpm.flatten().isNotEmpty(), "rpm")
            assertEquals(setOf(3.0), lap.gear.flatten().map { it.value }.toSet(), "gear")
        }
        if (study.sectors.isNotEmpty()) {
            assertTrue(study.sectors.any { it.diff != null }, "corner times of both laps: ${study.sectors}")
        }
        assertTrue(study.outline.isNotEmpty(), "the track under the laps")
    }

    @Test
    fun `a pedal in percent is never scaled, a pedal recorded as a share is`() {
        fun channel(unit: String, vararg v: Double) =
            com.flappedear.betterdriver.analysis.data.TelemetryChannel("brake", DoubleArray(v.size) { it.toDouble() }, v, unit)
        assertEquals(1.0, percentScale(channel("%", 0.0, 0.8)), "a light brake in % stays 0.8 %")
        assertEquals(100.0, percentScale(channel("", 0.0, 0.8, 1.0)))
        assertEquals(1.0, percentScale(channel("", 0.0, 80.0)))
    }

    @Test
    fun `a trace read at a distance between its points`() {
        val trace = listOf(listOf(ChartPoint(0.0, 0.0), ChartPoint(10.0, 100.0)), listOf(ChartPoint(20.0, 5.0)))
        assertEquals(50.0, assertNotNull(valueAt(trace, 5.0)), 1e-9)
        assertEquals(5.0, assertNotNull(valueAt(trace, 20.0)), 1e-9)
        assertNull(valueAt(trace, 15.0), "a gap has no value")
    }

    @Test
    fun `brief gear changes survive projection and the cursor holds the previous gear`() {
        val fixes = ProgressSegment(mutableListOf(ProjectedSample(0.5, 0.0, true), ProjectedSample(3.5, 300.0, true)))
        val channel = TelemetryChannel("gear", doubleArrayOf(0.0, 1.0, 2.0, 3.0, 4.0), doubleArrayOf(-1.0, 0.0, 2.0, 4.0, 4.0))
        val trace = gearByDistance(channel, listOf(fixes))
        assertEquals(listOf(0.0, 50.0, 150.0, 250.0, 300.0), trace.single().map { it.distanceMeters })
        assertEquals(-1.0, valueAt(trace, 49.9, stepped = true))
        assertEquals(0.0, valueAt(trace, 50.0, stepped = true))
        assertEquals(2.0, valueAt(trace, 249.9, stepped = true))
        assertEquals(4.0, valueAt(trace, 300.0, stepped = true))
        assertNull(valueAt(trace, 301.0, stepped = true))
    }

    @Test
    fun `gear never bridges missing readings or a break in telemetry`() {
        val fixes = ProgressSegment(mutableListOf(ProjectedSample(0.0, 0.0, true), ProjectedSample(20.0, 20.0, true)))
        val channel = TelemetryChannel("gear", doubleArrayOf(0.0, 1.0, 2.0, 3.0, 12.0, 13.0),
            doubleArrayOf(2.0, 2.0, Double.NaN, 3.0, 4.0, 4.0))
        val trace = gearByDistance(channel, listOf(fixes))
        assertEquals(3, trace.size)
        assertNull(valueAt(trace, 2.0, stepped = true))
        assertEquals(3.0, valueAt(trace, 3.0, stepped = true))
        assertNull(valueAt(trace, 8.0, stepped = true))
        assertEquals(4.0, valueAt(trace, 12.5, stepped = true))
        assertTrue(gearByDistance(null, listOf(fixes)).isEmpty())
    }

    @Test
    fun `a corner's close-up starts with the braking and ends after the drive out`() {
        val s = StudySector("c1", "Corner 1", true, 950.0, 30.0, null, null)
        val w = s.window(1000.0)
        assertEquals(830.0, w.start, 1e-9)
        assertEquals(1090.0, w.endInclusive, 1e-9)
    }
}
