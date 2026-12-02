package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.savedTrackId
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.vbd.assettocorsa.AcFrame
import com.flappedear.vbd.assettocorsa.AcGraphics
import com.flappedear.vbd.assettocorsa.AcPhysics
import com.flappedear.vbd.assettocorsa.AcStatic
import com.flappedear.vbd.assettocorsa.AcStatus
import com.flappedear.vbd.bridge.AcSamples
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** An Assetto Corsa drive (FBBD-535) goes the same way as an iRacing one: a track, then a timed session. */
class AcDriveTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `an Assetto Corsa drive makes its track at the first lap and is kept as a session there`() {
        val store = SimStore(dir)
        val static = AcStatic("1.7", "1.16", "test_car", "test_oval", "", OvalLaps.Length)
        val samples = AcSamples()
        val facts = AcSamples.facts(static)
        val drive = Drive(store, facts, { t -> 1_764_582_000_000_000L + (t * 1e6).toLong() }, CoachSettings(), null, "clip", "test", realTime = false)
        val rate = 60.0
        val speedMs = 30.0
        // Starts a quarter lap before the line, and drives three laps and a bit.
        var s = OvalLaps.Length * 0.75
        var t = 0.0
        var laps = 0
        while (t < (OvalLaps.Length * 3.2) / speedMs) {
            val along = s % OvalLaps.Length
            val (east, north) = OvalLaps.xy(along)
            val frame = AcFrame(
                AcPhysics((t * rate).toInt(), 1.0, 0.0, 4, 7000.0, 0.0, speedMs * 3.6, 0.0, 0.0, 0.0),
                // AC's z grows southwards (AcSamples.Axes.Default).
                AcGraphics(1, AcStatus.Live, 0, laps, 0, false, along / OvalLaps.Length, east, 0.5, -north, false),
                static,
            )
            drive.sample(samples.sample(frame, t))
            t += 1 / rate
            val next = s + speedMs / rate
            if ((next % OvalLaps.Length) < along) laps++
            s = next
        }
        val track = assertNotNull(drive.track, "the line is crossed")
        assertEquals("ac-test-oval-test-car", track.id)
        val made = assertNotNull(drive.finish())
        assertEquals(track.id, store.sessions.read(made.id).savedTrackId())
        // The positions are the oval's, in its own place around the anchor.
        val line = LocalFrame(AcSamples.DefaultAnchor).toXy(track.startFinish!!.left)
        assertEquals(0.0, line.x, 1.0)
    }
}
