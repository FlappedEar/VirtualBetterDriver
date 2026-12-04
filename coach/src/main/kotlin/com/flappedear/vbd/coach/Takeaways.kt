package com.flappedear.vbd.coach

import com.flappedear.betterdriver.analysis.takeaways.CornerTakeaway
import com.flappedear.betterdriver.analysis.takeaways.TakeawayLesson
import com.flappedear.betterdriver.analysis.takeaways.TakeawayPass
import com.flappedear.betterdriver.coach.CoachedCorner
import com.flappedear.betterdriver.coach.CoachedTakeaways
import com.flappedear.betterdriver.coach.CornerCue
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One corner's story in the drive (FBBD-531): [problem] what went wrong first, [cues] what the coach said
 * about it and what the pass after did, [after] whether the problem came back, [fastest] the fastest pass
 * and how it differed from the usual one, [lesson] the one thing to take to the next drive.
 */
data class CornerStory(
    val name: String,
    /** Whether a pass went wrong at all; else [problem] says it did not. */
    val troubled: Boolean,
    val problem: String,
    val cues: List<String>,
    val after: String?,
    val fastest: String,
    val lesson: String,
)

/**
 * What to take away from the drive (FBBD-531): [summary] the drive in a few lines (time in reach,
 * incidents), [lessons] at most three things for the next drive, and the [corners] with something to say.
 */
data class DriveLessons(val summary: List<String>, val lessons: List<String>, val corners: List<CornerStory>)

/**
 * BetterDriver's takeaways of a drive ([CoachedTakeaways], worked out by the core) in Polish. Names are the
 * analysis's ("Corner 5"), as [SessionReports.polishName] writes them, so a line opens the corner on the map.
 */
object Takeaways {
    private val Number = Regex("""\d+""")

    fun of(t: CoachedTakeaways, bestLapSeconds: Double?, theoreticalBestSeconds: Double?): DriveLessons {
        val drive = t.drive
        val summary = mutableListOf<String>()
        if (bestLapSeconds != null && theoreticalBestSeconds != null && bestLapSeconds > theoreticalBestSeconds) {
            summary += "Najlepsze ${SessionReports.lapTime(bestLapSeconds)}, idealne (suma najlepszych odcinków) " +
                "${SessionReports.lapTime(theoreticalBestSeconds)}: ${s(bestLapSeconds - theoreticalBestSeconds)} w zasięgu."
        }
        val hit = drive.corners.filter { it.incidents.isNotEmpty() }
        if (hit.isNotEmpty()) {
            summary += "Incydenty kosztowały ok. ${s(drive.incidentLossSeconds)}: " + hit.joinToString("; ") { c ->
                "${name(c)} (${laps(c.incidents)})"
            } + "."
        }
        val clean = drive.corners.filter { (it.cleanLossSeconds ?: 0.0) >= 0.1 }
            .sortedByDescending { it.cleanLossSeconds }.take(3)
        if (clean.isNotEmpty()) {
            summary += "Strata na czystych przejazdach (zwykle vs najlepiej): " +
                clean.joinToString("; ") { "${name(it)} ${s(it.cleanLossSeconds!!)}" } + "."
        }
        if (t.unplaced > 0) {
            summary += "Wskazówek coacha nie przypisanych do zakrętu: ${t.unplaced}."
        }
        val lessons = drive.lessons.map(::lesson)
        val told = drive.lessons.map { it.cornerId }.toSet()
        val corners = t.corners
            .filter { it.corner.lesson != TakeawayLesson.Steady || it.cues.isNotEmpty() }
            .sortedWith(compareBy<CoachedCorner> { it.corner.cornerId !in told }.thenBy { told.indexOf(it.corner.cornerId) })
            .map(::story)
        return DriveLessons(summary, lessons, corners)
    }

    private fun story(k: CoachedCorner): CornerStory {
        val c = k.corner
        val first = c.firstProblem
        val problem = if (first == null) {
            "Bez wyraźnego problemu: zwykle ${c.typicalSeconds?.let(::s) ?: "–"}, najlepiej ${s(c.best.seconds)}."
        } else {
            val what = if (first.incident) "incydent" else "wolniej"
            val from = k.cues.firstOrNull { it.before?.lapIndex == first.lapIndex }
            "okr. ${first.lapNumber}: $what, ${s(first.seconds)} (${s(first.lossSeconds)} straty do najlepszego przejazdu)" +
                (from?.let { "; coach: „${it.cue.cue.text}”" } ?: "") + "."
        }
        val after = when (c.recurred) {
            true -> "Problem wrócił: ${laps(c.passes.filter { it.problem && it.lapIndex > first!!.lapIndex })}."
            false -> {
                val n = c.passes.count { it.lapIndex > first!!.lapIndex }
                "Problem nie wrócił (kolejne przejazdy: $n)."
            }
            null -> null
        }
        return CornerStory(
            name = name(c),
            troubled = first != null,
            problem = problem,
            cues = k.cues.map { cue(c, it) },
            after = after,
            fastest = fastest(c),
            lesson = lesson(c),
        )
    }

    /** "okr. 5: „Piątka, …” – nie zrobione; zakręt 7.38 s (najlepszy w sesji)". */
    private fun cue(c: CornerTakeaway, k: CornerCue): String {
        val done = when (k.cue.result?.improved) {
            true -> "zrobione"
            false -> "nie zrobione"
            null -> "nie sprawdzono"
        }
        val best = if (k.after.lapIndex == c.best.lapIndex) " (najlepszy w sesji)" else ""
        val heard = k.cue.cue.heardTurn
        val number = Number.findAll(c.name).lastOrNull()?.value?.toIntOrNull()
        // The coach's numbering is not always the track's (FBBD-527): say when it named another corner.
        val other = if (heard != null && number != null && heard != number) " · coach mówił o zakręcie $heard" else ""
        return "okr. ${k.after.lapNumber}: „${k.cue.cue.text}” – $done; zakręt ${s(k.after.seconds)}$best$other"
    }

    private fun fastest(c: CornerTakeaway): String {
        val b = c.best
        val parts = mutableListOf("okr. ${b.lapNumber}, ${s(b.seconds)}")
        c.typicalSeconds?.let { parts += "zwykle ${s(it)}" }
        val unit = c.speedUnit.ifBlank { "km/h" }
        val gain = c.speedGain
        if (gain != null && abs(gain) >= 1 && b.minimumSpeed != null) {
            parts += "min. ${b.minimumSpeed!!.roundToInt()} $unit (zwykle ${c.typicalMinimumSpeed!!.roundToInt()})"
        }
        val later = c.brakingLater
        if (later != null && abs(later) >= 3) {
            parts += "hamowanie ${abs(later).roundToInt()} m ${if (later > 0) "później" else "wcześniej"} niż zwykle"
        }
        return "Najszybszy przejazd: " + parts.joinToString(", ") + "."
    }

    /** The corner's one lesson, its name first: "Zakręt 13: …". */
    fun lesson(c: CornerTakeaway): String {
        val n = name(c)
        val lap = c.best.lapNumber
        val unit = c.speedUnit.ifBlank { "km/h" }
        return when (c.lesson) {
            TakeawayLesson.NoIncidents ->
                "$n: przejedź bez incydentów (${laps(c.incidents)}); kosztowały ok. ${s(c.incidentLossSeconds)}."
            TakeawayLesson.CarrySpeed ->
                "$n: więcej prędkości w szczycie, cel ${c.best.minimumSpeed!!.roundToInt()} $unit " +
                    "(zwykle ${c.typicalMinimumSpeed!!.roundToInt()}), jak na okr. $lap."
            TakeawayLesson.BrakeLater ->
                "$n: hamuj później, o ok. ${c.brakingLater!!.roundToInt()} m, jak na okr. $lap."
            TakeawayLesson.BrakeEarlier ->
                "$n: hamuj wcześniej, o ok. ${(-c.brakingLater!!).roundToInt()} m, jak na okr. $lap."
            TakeawayLesson.OneOff ->
                "$n: problem z okr. ${c.firstProblem!!.lapNumber} był jednorazowy; Twoja szybsza wersja z okr. $lap " +
                    "zadziałała, zostań przy niej."
            TakeawayLesson.Change -> changes(c)?.let { "$n: $it, jak na okr. $lap." } ?: repeatBest(c)
            TakeawayLesson.RepeatBest -> repeatBest(c)
            TakeawayLesson.Steady -> "$n: równo, bez zmian."
        }
    }

    /** What the best pass did differently (FBBD-540), lower case: "więcej prędkości na wejściu (o ok. 6 km/h), …". */
    private fun changes(c: CornerTakeaway): String? =
        c.changes.mapNotNull(SessionReports::changeText).takeIf { it.isNotEmpty() }
            ?.joinToString(", ") { it.replaceFirstChar(Char::lowercase) }

    /** Drive it as the best pass, and why no single difference is named (FBBD-540: the line, or too few passes). */
    private fun repeatBest(c: CornerTakeaway): String {
        val why = SessionReports.noChangeText(c.noChange, c.compared).let { if (it.isEmpty()) "" else " $it." }
        val loss = c.cleanLossSeconds?.let { "; zwykle tracisz tam ${s(it)}" }.orEmpty()
        return "${name(c)}: jedź jak na okr. ${c.best.lapNumber}$loss.$why"
    }

    private fun name(c: CornerTakeaway) = SessionReports.polishName(c.name)

    private fun laps(passes: List<TakeawayPass>) =
        "okr. " + passes.map { it.lapNumber }.distinct().joinToString(", ")

    private fun s(seconds: Double) = String.format(Locale.ROOT, "%.2f s", seconds)
}
