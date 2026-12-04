package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.vbd.assettocorsa.AcFrame
import com.flappedear.vbd.assettocorsa.AcGraphics
import com.flappedear.vbd.assettocorsa.AcPhysics
import com.flappedear.vbd.assettocorsa.AcStatic
import com.flappedear.vbd.assettocorsa.AcStatus
import com.flappedear.vbd.iracing.SessionFacts
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AcSamplesTest {
    private val static = AcStatic("1.7", "1.16", "ks_mazda_mx5_cup", "ks_brands_hatch", "indy", 1929.0)

    private fun frame(x: Double, z: Double, pos: Double, status: AcStatus = AcStatus.Live, pitLane: Boolean = false, laps: Int = 2) = AcFrame(
        AcPhysics(1, gas = 0.8, brake = 0.1, gear = 3, rpm = 7000.0, steerAngle = 0.2, speedKmh = 144.0, lateralG = 1.0, longitudinalG = -0.5, heading = 0.3),
        AcGraphics(1, status, 0, completedLaps = laps, currentLapMillis = 0, isInPit = false, normalizedCarPosition = pos, x = x, y = 12.0, z = z, isInPitLane = pitLane),
        static,
    )

    @Test
    fun `positions are the game's own, x east and z south`() {
        val s = AcSamples().sample(frame(100.0, 50.0, 0.5), 3.0)
        val xy = LocalFrame(AcSamples.DefaultAnchor).toXy(s.lat, s.lon)
        assertEquals(100.0, xy.x, 1e-6)
        assertEquals(-50.0, xy.y, 1e-6)
        assertEquals(12.0, s.alt)
        val mirrored = AcSamples(axes = AcSamples.Axes.XEastZNorth).sample(frame(100.0, 50.0, 0.5), 3.0)
        assertEquals(50.0, LocalFrame(AcSamples.DefaultAnchor).toXy(mirrored.lat, mirrored.lon).y, 1e-6)
    }

    @Test
    fun `channels in iRacing's units`() {
        val s = AcSamples().sample(frame(0.0, 1.0, 0.25), 3.0)
        assertEquals(3.0, s.sessionTime)
        assertEquals(40.0, s.speedMs, 1e-9)
        assertEquals(0.8, s.throttle)
        assertEquals(0.1, s.brake)
        assertEquals(2.0, s.gear, "AC's 3 is second gear")
        assertEquals(1929.0 * 0.25, s.lapDist, 1e-9)
        assertEquals(2.0, s.lap)
        assertEquals(9.80665, s.latAccel, 1e-9)
        // A fifth of the lock to the right: 90 degrees of a 900-degree wheel, negative (iRacing's left is positive).
        assertEquals(-90.0, Math.toDegrees(s.steeringRad), 1e-9)
        assertTrue(s.onTrack)
        assertFalse(s.onPitRoad)
        assertTrue(s.hasPosition)
    }

    @Test
    fun `off track while paused or in a replay, in the pits in the pit lane, nowhere at the origin`() {
        assertFalse(AcSamples().sample(frame(5.0, 5.0, 0.1, AcStatus.Pause), 1.0).onTrack)
        assertTrue(AcSamples().sample(frame(5.0, 5.0, 0.1, pitLane = true), 1.0).onPitRoad)
        assertFalse(AcSamples().sample(frame(0.0, 0.0, 0.1).let { it.copy(graphics = it.graphics.copy(y = 0.0)) }, 1.0).hasPosition)
    }

    @Test
    fun `tracks are per place and layout, apart from iRacing's`() {
        val facts = AcSamples.facts(static)
        assertEquals(SessionFacts.AssettoCorsa, facts.sim)
        assertEquals("ac-ks-brands-hatch-indy", SimTracks.id(facts))
        assertEquals("ac-ks-brands-hatch-indy-ks-mazda-mx5-cup", SimTracks.coachId(facts))
        assertEquals("ks_brands_hatch - indy (ks_mazda_mx5_cup)", SimTracks.coachName(facts))
        assertEquals("ac-ks-brands-hatch", SimTracks.id(AcSamples.facts(static.copy(trackConfiguration = ""))))
        assertTrue(VboFile.comments(facts).first() == "Assetto Corsa")
        assertEquals(SessionFacts.AssettoCorsa, SessionFacts.of(LiveVbo.comments(facts).joinToString("\n")).sim, "a live file keeps the sim")
    }

    @Test
    fun `the start line is found where the spline position starts again`() {
        val a = AcSamples()
        val before = a.sample(frame(-1.0, 0.0, 0.9995), 1.0)
        val after = a.sample(frame(2.0, 0.0, 0.001), 1.05)
        assertNotNull(SimTracks.crossing(before, after))
    }

    @Test
    fun `a lap recorded at Silesia Ring runs clockwise, as the track says`() {
        // Every few seconds of a lap Arek drove on 2026-12-02 (layout_1, GT86): carCoordinates x, z.
        val xz = listOf(
            180.1 to -48.9, 320.4 to 44.7, 378.0 to 124.5, 334.5 to 177.6, 262.2 to 157.0, 178.5 to 137.2, 128.4 to 175.2,
            179.0 to 226.6, 278.5 to 256.8, 291.4 to 301.0, 242.7 to 305.0, 147.6 to 263.2, -16.1 to 196.5, -173.9 to 132.3,
            -349.8 to 61.2, -424.5 to 27.5, -416.7 to -5.9, -338.5 to 6.2, -198.0 to 66.6, -92.2 to 103.0, -7.7 to 145.3,
            56.8 to 107.9, 107.3 to 55.1, 118.8 to 26.0, 77.9 to -23.2, -4.4 to -46.1, -133.2 to -61.1, -230.3 to -80.8,
            -331.8 to -75.9, -376.6 to -123.8, -355.0 to -198.5, -295.3 to -270.4, -242.9 to -232.2, -198.6 to -168.5,
            -139.9 to -173.0, -104.1 to -216.6, -41.8 to -199.4, 56.6 to -131.5, 147.5 to -69.8,
        )
        val a = AcSamples()
        val map = LocalFrame(AcSamples.DefaultAnchor)
        val xy = xz.map { (x, z) -> a.sample(frame(x, z, 0.5), 0.0).let { map.toXy(it.lat, it.lon) } }
        val area = xy.indices.sumOf { i -> xy[i].cross(xy[(i + 1) % xy.size]) } / 2
        assertTrue(area < 0, "clockwise on a map with north up: $area")
    }

    @Test
    fun `lap distance and the line are the game's timing line, not the spline's start`() {
        // As at Silesia Ring (FBBD-538): the game counts a lap at spline position 0.2, not at 0.
        val a = AcSamples()
        val before = a.sample(frame(-2.0, 0.0, 0.199, laps = 1), 1.0)
        assertNull(a.takeLine())
        assertEquals(0.199 * 1929.0, before.lapDist, 1e-6)
        val after = a.sample(frame(2.0, 0.0, 0.201, laps = 2), 1.1)
        assertEquals(0.0, after.lapDist, 1e-6)
        val line = assertNotNull(a.takeLine())
        val at = LocalFrame(AcSamples.DefaultAnchor).toXy((line.left.lat + line.right.lat) / 2, (line.left.lon + line.right.lon) / 2)
        assertEquals(2.0, at.x, 0.01)
        assertEquals(0.0, at.y, 0.01)
        assertNull(a.takeLine(), "given once")
        val later = a.sample(frame(10.0, 0.0, 0.701, laps = 2), 1.2)
        assertEquals(0.5 * 1929.0, later.lapDist, 1e-6)
        val past = a.sample(frame(10.0, 0.0, 0.101, laps = 2), 1.3)
        assertEquals(0.9 * 1929.0, past.lapDist, 1e-6)
    }
}
