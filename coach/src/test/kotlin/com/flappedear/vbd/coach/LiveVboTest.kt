package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.vbd.bridge.LiveVbo
import com.flappedear.vbd.iracing.SessionFacts
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** FBBD-508: a live drive written as it is driven, and replayed from that file 1:1. */
class LiveVboTest {
    @TempDir
    lateinit var dir: File

    private fun drive(store: SimStore, replay: (begin: (SessionFacts, (Double) -> Long) -> Drive) -> Drive, live: Boolean): Drive =
        replay { facts, utc ->
            Drive(
                store, facts, utc, CoachSettings(verbosity = Verbosity.Off), null, "clip", "test", realTime = false,
                liveDir = if (live) store.liveDir else null,
            )
        }

    @Test
    fun `a live drive is kept as a VBO file, and replays to the same laps`() {
        val first = SimStore(File(dir, "a"))
        val d = drive(first, { begin -> IbtReplay.replay(OvalLaps.ibt(5, startDate = 1_764_582_000L, yaw = true), 0.0, first.paths, begin) }, live = true)
        val file = assertNotNull(d.liveFile)
        val made = assertNotNull(d.finish())
        assertTrue(LiveVbo.isLive(file))

        val read = LiveVbo.read(file)
        assertEquals(4242, read.facts.trackId)
        assertEquals("Test Oval", read.facts.trackDisplayName)
        assertEquals(OvalLaps.ibt(5, startDate = 1_764_582_000L, yaw = true).rowCount, read.samples.count(), "every sample, at full rate")

        val second = SimStore(File(dir, "b"))
        val again = drive(second, { begin -> IbtReplay.replay(file, 0.0, second.paths, begin) }, live = false)
        val replayed = assertNotNull(again.finish())
        val before = SessionReports.of(first, made.id).report
        val after = SessionReports.of(second, replayed.id).report
        assertTrue(before.laps.isNotEmpty(), "the live drive has timed laps")
        assertEquals(before.laps.size, after.laps.size)
        assertEquals(before.bestLapSeconds!!, after.bestLapSeconds!!, 0.02)
    }
}
