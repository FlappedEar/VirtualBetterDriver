package com.flappedear.vbd.coach

import com.flappedear.betterdriver.analysis.focus.FocusChange
import com.flappedear.betterdriver.analysis.focus.FocusMetric
import com.flappedear.betterdriver.analysis.focus.NoChangeReason
import com.flappedear.betterdriver.coach.CoachLanguage
import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.CoachVoiceOut
import com.flappedear.betterdriver.coach.Cue
import com.flappedear.betterdriver.coach.CueKind
import com.flappedear.betterdriver.coach.CueSound
import com.flappedear.betterdriver.coach.CueSoundStart
import com.flappedear.betterdriver.coach.ReviewedCue
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.transfer.foreign.SessionImport
import com.flappedear.betterdriver.timing.circuits.CircuitList
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FBBD-506: the post-session analysis and the VBO export of a kept sim session. */
class SessionReportTest {
    @TempDir
    lateinit var dir: File

    private object Silent : CoachVoiceOut {
        override val speaking = false

        override fun say(text: String, sound: CueSound): Boolean {
            sound.started(CueSoundStart(0, "clip", "headset", "test"))
            sound.ended(0, "done")
            return true
        }
    }

    private fun drive(store: SimStore, laps: Int, day: Int, cornerMs: Double = 20.0, voice: CoachVoiceOut? = null): Pair<String, Drive> {
        var d: Drive? = null
        val drive = IbtReplay.replay(OvalLaps.ibt(laps, startDate = 1_764_582_000L + day * 86_400L, cornerMs = cornerMs), speed = 0.0) { facts, utc ->
            Drive(
                store, facts, utc, CoachSettings(verbosity = Verbosity.Full, language = CoachLanguage.Polish), voice,
                "clip", "test", realTime = false,
            ).also { d = it }
        }
        return assertNotNull(drive.finish()).id to assertNotNull(d)
    }

    @Test
    fun `a session's laps, best lap and what went well come from BetterDriver's analysis`() {
        val store = SimStore(dir)
        drive(store, laps = 4, day = 0, cornerMs = 18.0)
        val (id, _) = drive(store, laps = 5, day = 1, voice = Silent)
        val report = SessionReports.of(store, id).report
        assertNull(report.note, "a session with laps is analysed")
        assertTrue(report.laps.size >= 4, "laps: ${report.laps}")
        assertNotNull(report.bestLapSeconds)
        assertEquals(1, report.laps.count { it.fastest })
        assertTrue(report.good.any { it.startsWith("Najlepsze okrążenie") }, "good: ${report.good}")
        // Quicker corners than the day before (20 m/s against 18): said as better than the session before.
        assertTrue(report.good.any { "szybciej niż w poprzedniej sesji" in it }, "good: ${report.good}")
        assertTrue(report.cueSummary.isNotBlank())
    }

    @Test
    fun `the coach's cues of a live drive are read from its log`() {
        val log = File(dir, "sim-20261201-120000.log")
        log.writeText("100\tcue\tseq=1 kind=Brake text=Zakręt 1\n200\tproblem\tlate seq=2\n300\tsession\tS1\n")
        File(dir, "sim-20261201-110000.log").writeText("100\tcue\tseq=1\n300\tsession\tS0\n")
        val events = SessionReports.coachEvents(dir, "S1")
        assertEquals(listOf("cue", "problem"), events.map { it.kind })
        assertEquals("seq=1 kind=Brake text=Zakręt 1", events.first().text)
        assertEquals(emptyList(), SessionReports.coachEvents(dir, "S9"))
    }

    @Test
    fun `a log with the corner numbers after its session line is still the session's`() {
        File(dir, "sim-20261202-114423.log").writeText(
            "100\tcue\tseq=1 kind=Brake text=Zakręt 1\n300\tsession\tS2\n300\tidentity\tr1, 14 corners\n",
        )
        assertEquals(listOf("cue"), SessionReports.coachEvents(dir, "S2").map { it.kind })
    }

    @Test
    fun `a cue's corner time is said as quicker or slower, not as a bare sign`() {
        assertEquals("zakręt 1.48 s szybciej", SessionReports.cornerGain(1_480_000))
        assertEquals("zakręt 0.20 s wolniej", SessionReports.cornerGain(-200_000))
    }

    @Test
    fun `a lap time has no verdict and a corner cue not driven again is not checked`() {
        assertEquals("", SessionReports.cueVerdict(ReviewedCue(Cue(1, 0, 2, CueKind.LapTime, "plus 5 sekund"), null)))
        assertEquals("nie sprawdzono", SessionReports.cueVerdict(ReviewedCue(Cue(2, 0, 5, CueKind.Corner, "Piątka"), null)))
    }

    @Test
    fun `the new corner changes of FBBD-540 say what to do, with the core's sign and unit`() {
        fun t(m: FocusMetric, other: Double, faster: Double, unit: String) = SessionReports.changeText(FocusChange(m, other, faster, unit))
        assertEquals("Więcej prędkości na wejściu (o ok. 6 km/h)", t(FocusMetric.EntrySpeed, 126.0, 132.0, "km/h"))
        assertEquals("Więcej prędkości w szczycie (o ok. 6 km/h)", t(FocusMetric.MinimumSpeed, 126.0, 132.0, "km/h"))
        assertEquals("Puszczaj hamulec później (o ok. 9 m)", t(FocusMetric.BrakeRelease, 1200.0, 1209.0, "m"))
        assertEquals("Hamuj lżej (o ok. 8%)", t(FocusMetric.BrakePressure, 90.0, 82.0, "%"))
        assertEquals("Hamuj mocniej (o ok. 0.2 g)", t(FocusMetric.PeakDeceleration, 1.1, 1.3, "g"))
        assertEquals("Krócej tocz się bez gazu i hamulca (o ok. 0.3 s)", t(FocusMetric.Coasting, 0.6, 0.3, "s"))
        assertEquals("Wracaj na gaz wcześniej (o ok. 15 m)", t(FocusMetric.ThrottlePickup, 1300.0, 1285.0, "m"))
        // No unit (a brake channel without one): said without a number.
        assertEquals("Hamuj mocniej", t(FocusMetric.BrakePressure, 0.8, 0.9, ""))
    }

    @Test
    fun `a corner with no change says why, never a generic sentence`() {
        assertEquals(
            "Za mało przejazdów, żeby wskazać różnicę: przejedź go jeszcze kilka razy",
            SessionReports.focusText(emptyList(), NoChangeReason.TooFewPasses, emptyList()),
        )
        assertEquals(
            "Hamowanie, prędkości i gaz bez wyraźnej różnicy: czas jest w linii jazdy",
            SessionReports.focusText(
                emptyList(), NoChangeReason.SameDriving,
                listOf(FocusMetric.BrakingPoint, FocusMetric.MinimumSpeed, FocusMetric.ThrottlePickup),
            ),
        )
        // GPS only (a real track without OBD): speeds alone compared.
        assertEquals(
            "Prędkości bez wyraźnej różnicy: czas jest w linii jazdy",
            SessionReports.noChangeText(NoChangeReason.SameDriving, listOf(FocusMetric.MinimumSpeed, FocusMetric.ExitSpeed)),
        )
        assertEquals(
            "Hamuj później (o ok. 12 m); Więcej prędkości w szczycie (o ok. 4 km/h)",
            SessionReports.focusText(
                listOf(FocusChange(FocusMetric.BrakingPoint, 100.0, 112.0, "m"), FocusChange(FocusMetric.MinimumSpeed, 80.0, 84.0, "km/h")),
                null, emptyList(),
            ),
        )
    }

    @Test
    fun `focus changes and segment names in Polish`() {
        assertEquals("Hamuj później (o ok. 12 m)", SessionReports.changeText(FocusChange(FocusMetric.BrakingPoint, 100.0, 112.0, "m")))
        assertEquals(
            "Więcej prędkości w szczycie",
            SessionReports.changeText(FocusChange(FocusMetric.MinimumSpeed, 80.0, 84.0, "km/h", confidence = Confidence.MEDIUM)),
        )
        assertEquals("Zakręt 3", SessionReports.polishName("Corner 3"))
        assertEquals("Zakręty 2–3", SessionReports.polishName("Corners 2–3"))
        assertEquals("Prosta 1", SessionReports.polishName("Straight 1"))
    }

    @Test
    fun `an exported VBO file is a session BetterDriver imports again, with its laps`() {
        val store = SimStore(dir)
        val (id, _) = drive(store, laps = 4, day = 0)
        val out = File(dir, SessionExport.fileName("Test Oval: Full", id))
        assertTrue(out.name.endsWith(".vbo") && ':' !in out.name, out.name)
        val written = SessionExport.vbo(store, id, out)
        assertTrue(written.rows > 100, "rows: ${written.rows}")
        // Racelogic's format (FBBD-533): CRLF lines, every row with satellites (a sim has none to count, said so).
        val text = out.readText()
        assertTrue(text.contains("\r\n") && !text.replace("\r\n", "").contains('\n'), "CRLF line endings")
        assertTrue(com.flappedear.vbd.bridge.VboFile.SatellitesComment in text)
        val rows = text.substringAfter("[data]").lines().filter { it.isNotBlank() }
        assertTrue(rows.all { it.startsWith("012 ") }, "row without satellites: ${rows.firstOrNull { !it.startsWith("012 ") }}")
        val other = SimStore(File(dir, "phone"))
        other.stagingDir.mkdirs()
        val again = out.inputStream().use {
            SessionImport(other.sessions, other.stagingDir).import(it, out.name, store.tracks.all(), CircuitList.Empty)
        }
        val before = SessionReports.of(store, id).report
        val after = SessionReports.of(other.also { s -> store.tracks.all().forEach { t -> s.tracks.save(t) } }, again.id).report
        assertEquals(before.laps.size, after.laps.size)
        assertEquals(before.bestLapSeconds!!, after.bestLapSeconds!!, 0.05)
    }
}
