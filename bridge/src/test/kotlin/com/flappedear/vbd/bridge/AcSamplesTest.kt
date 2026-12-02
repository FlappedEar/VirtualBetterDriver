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
import kotlin.test.assertTrue

class AcSamplesTest {
    private val static = AcStatic("1.7", "1.16", "ks_mazda_mx5_cup", "ks_brands_hatch", "indy", 1929.0)

    private fun frame(x: Double, z: Double, pos: Double, status: AcStatus = AcStatus.Live, pitLane: Boolean = false) = AcFrame(
        AcPhysics(1, gas = 0.8, brake = 0.1, gear = 3, rpm = 7000.0, steerAngle = 0.2, speedKmh = 144.0, lateralG = 1.0, longitudinalG = -0.5, heading = 0.3),
        AcGraphics(1, status, 0, completedLaps = 2, currentLapMillis = 0, isInPit = false, normalizedCarPosition = pos, x = x, y = 12.0, z = z, isInPitLane = pitLane),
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
        assertTrue(s.steeringRad.isNaN(), "steering's unit is not known yet")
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
}
