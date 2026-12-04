package com.flappedear.vbd.coach

import com.flappedear.betterdriver.analysis.corners.CornerPass
import com.flappedear.betterdriver.analysis.focus.FocusChange
import com.flappedear.betterdriver.analysis.focus.FocusMetric
import com.flappedear.betterdriver.analysis.focus.NoChangeReason
import com.flappedear.betterdriver.analysis.takeaways.DriveTakeaways
import com.flappedear.betterdriver.analysis.takeaways.TakeawayLesson
import com.flappedear.betterdriver.analysis.takeaways.cornerTakeaway
import com.flappedear.betterdriver.coach.CoachEvents
import com.flappedear.betterdriver.coach.CoachedTakeaways
import com.flappedear.betterdriver.recorder.RecorderEvent
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** FBBD-531: the drive's takeaways in Polish, from Arek's drive of 2026-12-02 at the Hungaroring. */
class TakeawaysTest {
    private fun pass(lap: Int, seconds: Double, minKmh: Double = 91.0, entry: Double = lap * 110.0) = CornerPass(
        lapIndex = lap - 1, lapNumber = lap, entryTime = entry, exitTime = entry + seconds, seconds = seconds,
        brakingTime = null, brakingBeforeEntryMeters = 50.0, brakingInferred = false, minimumSpeed = minKmh, speedUnit = "km/h",
    )

    private val one = cornerTakeaway(
        "c1", "Corner 1", listOf(9.15, 9.30, 13.53, 13.58, 9.36, 9.25).mapIndexed { i, s -> pass(i + 1, s) },
    )!!
    private val thirteen = cornerTakeaway(
        "c13", "Corner 13",
        listOf(pass(1, 8.95), pass(2, 8.94), pass(3, 8.96), pass(4, 8.63, 96.0), pass(5, 8.90, entry = 795.59)),
    )!!

    private val events = listOf(
        RecorderEvent(
            792_566_667, CoachEvents.CUE,
            "seq=11 lap=7 kind=Corner corner=10 advice=line:4:turn=Left " +
                "before=6,3692.4,3749.5,135.2,95.0,9399233,-3.23,,7252150,64.2,3786.8,3717.9,3812.0,2,0,13.9 " +
                "target=4,3684.9,3757.5,154.6,91.6,7902110,1.24,3747.2,5643057,68.8,3749.5,3723.9,,1,0,15.1 " +
                "zone_m=153.1 turn=10 conf=HIGH lang=pl say_ms=1800 text=Dziesiątka, ciaśniej w apeksie",
        ),
        RecorderEvent(
            801_616_667, CoachEvents.RESULT,
            "seq=11 corner=10 lap=7 improved=true gain_us=1479617 " +
                "after=7,3686.4,3759.6,154.0,91.1,7919616,-0.27,3747.6,5685265,60.2,3812.6,3804.0,,0,0,21.3 conf=HIGH",
        ),
    )

    @Test
    fun `the lessons name the corner first and say what the best pass did`() {
        val t = CoachedTakeaways.of(DriveTakeaways(listOf(one, thirteen)), events, originMicros = 0)
        val l = Takeaways.of(t, bestLapSeconds = 108.75, theoreticalBestSeconds = 106.31)
        assertEquals("Najlepsze 1:48.750, idealne (suma najlepszych odcinków) 1:46.310: 2.44 s w zasięgu.", l.summary[0])
        assertTrue(l.summary[1].startsWith("Incydenty kosztowały ok. 8.56 s: Zakręt 1 (okr. 3, 4)"), l.summary[1])
        assertEquals(
            listOf(
                "Zakręt 1: przejedź bez incydentów (okr. 3, 4); kosztowały ok. 8.56 s.",
                "Zakręt 13: więcej prędkości w szczycie, cel 96 km/h (zwykle 91), jak na okr. 4.",
            ),
            l.lessons,
        )
        val story = l.corners.single { it.name == "Zakręt 13" }
        // The coach called it "Dziesiątka": it is placed where it was driven, and says so (FBBD-527).
        assertEquals(
            listOf("okr. 5: „Dziesiątka, ciaśniej w apeksie” – zrobione; zakręt 8.90 s · coach mówił o zakręcie 10"),
            story.cues,
        )
        assertEquals("Najszybszy przejazd: okr. 4, 8.63 s, zwykle 8.94 s, min. 96 km/h (zwykle 91).", story.fastest)
    }

    @Test
    fun `a lesson names the best pass's difference, or why there is none (FBBD-540)`() {
        val changed = thirteen.copy(
            lesson = TakeawayLesson.Change,
            changes = listOf(
                FocusChange(FocusMetric.EntrySpeed, 126.0, 132.0, "km/h"),
                FocusChange(FocusMetric.ThrottlePickup, 1300.0, 1285.0, "m"),
            ),
        )
        assertEquals(
            "Zakręt 13: więcej prędkości na wejściu (o ok. 6 km/h), wracaj na gaz wcześniej (o ok. 15 m), jak na okr. 4.",
            Takeaways.lesson(changed),
        )
        val line = thirteen.copy(
            lesson = TakeawayLesson.RepeatBest, noChange = NoChangeReason.SameDriving,
            compared = listOf(FocusMetric.BrakingPoint, FocusMetric.MinimumSpeed),
        )
        assertEquals(
            "Zakręt 13: jedź jak na okr. 4; zwykle tracisz tam 0.31 s. Hamowanie i prędkości bez wyraźnej różnicy: czas jest w linii jazdy.",
            Takeaways.lesson(line),
        )
    }
}
