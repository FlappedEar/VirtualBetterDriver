package com.flappedear.vbd.coach

import com.flappedear.betterdriver.analysis.focus.FocusChange
import com.flappedear.betterdriver.analysis.focus.FocusMetric
import com.flappedear.betterdriver.analysis.focus.FocusRole
import com.flappedear.betterdriver.analysis.focus.NextSessionPlan
import com.flappedear.betterdriver.analysis.focus.NoChangeReason
import com.flappedear.betterdriver.analysis.review.ReviewCompare
import com.flappedear.betterdriver.analysis.review.ReviewLap
import com.flappedear.betterdriver.analysis.review.ReviewedSession
import com.flappedear.betterdriver.analysis.review.reviewSession
import com.flappedear.betterdriver.analysis.summary.SessionProgress
import com.flappedear.betterdriver.analysis.summary.quicker
import com.flappedear.betterdriver.analysis.summary.readEarlierSessions
import com.flappedear.betterdriver.analysis.summary.slower
import com.flappedear.betterdriver.coach.CoachedTakeaways
import com.flappedear.betterdriver.coach.CueKind
import com.flappedear.betterdriver.coach.CueReview
import com.flappedear.betterdriver.coach.ReviewedCue
import com.flappedear.betterdriver.feature.analysis.AnalysisUi
import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.recorder.RecorderEvent
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.recorder.store.StoredSession
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** One thing to work on next time: the corner, the change to make and the time it is worth. */
data class NextStep(val name: String, val what: String, val time: String?, val primary: Boolean)

/**
 * One cue the coach said, and what the next pass through its corner did: [improved] whether the driver did
 * what the cue asked (null: not checked), [gain] how much quicker or slower that corner was ("zakręt 0.20 s
 * wolniej"), and [verdict] both in words for the list, empty for a lap time or praise (FBBD-530).
 */
data class SaidCue(val lap: Int, val text: String, val improved: Boolean?, val gain: String?, val verdict: String = "")

/**
 * What went well and what did not in one sim session (FBBD-506), in Polish, worked out by BetterDriver's
 * own analysis as the phone shows it: the review ([reviewSession]), the next-session focus
 * ([NextSessionPlan]), the session against the earlier ones at the track ([SessionProgress]) and what
 * came of the coach's cues ([CueReview]). VBD only says it in words.
 */
data class SessionReport(
    val id: String,
    val startUtcMillis: Long,
    val track: String?,
    val car: String?,
    val laps: List<ReviewLap>,
    val bestLapSeconds: Double?,
    val theoreticalBestSeconds: Double?,
    val typicalLapSeconds: Double?,
    val lapSpreadSeconds: Double?,
    val good: List<String>,
    val bad: List<String>,
    val next: List<NextStep>,
    val cues: List<SaidCue>,
    val cueSummary: String,
    /** Why there is no analysis of laps (no track, no whole lap), or null. */
    val note: String?,
    /** What to take away from the drive, corner by corner (FBBD-531); null without corners. */
    val lessons: DriveLessons? = null,
)

/** A session's [report], with its analysis kept for lap comparisons. */
class ReviewedReport internal constructor(
    val report: SessionReport,
    private val reviewed: ReviewedSession,
    studies: () -> LapStudies = { LapStudies(null, null) },
) {
    private val studies by lazy(studies)

    /** The best lap against timed lap [index] (as [SessionReport.laps]) by distance; null without. */
    fun compare(index: Int): ReviewCompare? = runCatching { reviewed.compare(index) }.getOrNull()

    /**
     * Timed lap [mine] against timed lap [reference] (FBBD-527): the map, the corner times, the pedals and
     * the steering wheel. The first call analyses the session again (seconds): never on the UI thread.
     */
    fun study(mine: Int, reference: Int): LapStudy? = runCatching { studies.of(mine, reference) }.getOrNull()
}

object SessionReports {
    /** Lines of a drive's log that are no coach events: the session it was saved as, the corner numbers kept. */
    private val LogOnly = setOf("session", "identity")

    private const val MaxListed = 3
    private const val MillisPerSecond = 1000.0

    /** Reads and analyses session [id] of [store]; slow (seconds), never on the UI thread. */
    fun of(store: SimStore, id: String): ReviewedReport {
        val listed = store.sessions.list()
        val summary = requireNotNull(listed.firstOrNull { it.id == id }) { "no session $id" }
        val data = store.sessions.read(summary.dir, samples = true)
        val tracks = store.tracks.all()
        val reviewed = reviewSession(data, tracks)
        val track = reviewed.review.track
        val progress = track?.let { t ->
            val earlier = readEarlierSessions(
                listed.map { StoredSession(it.id, it.dir.path, it.info, it.state, it.durationMicros) },
                id, data.info.startUtcMillis, t, tracks,
                read = { s, samples -> store.sessions.read(File(s.dir), samples) },
                label = ::sessionLabel,
            )
            runCatching { reviewed.progress(earlier) }.getOrNull()
        }
        val events = data.events + coachEvents(store.coachLogDir, id)
        val screen = runCatching { reviewed.defaultScreen() }.getOrNull()
        val made = report(data, reviewed, screen, progress, reviewed.focusPlan, CueReview.of(events))
        // The coach's cues on the corners they were about, by when each was driven (FBBD-531): the
        // events and the samples share the session clock, the analysis counts from the first sample.
        val lessons = runCatching {
            reviewed.takeaways?.let { t ->
                val origin = data.sampleSets.minOfOrNull { it.tMicros } ?: 0L
                Takeaways.of(CoachedTakeaways.of(t, events, origin), made.bestLapSeconds, made.theoreticalBestSeconds)
            }
        }.getOrNull()
        return ReviewedReport(made.copy(lessons = lessons), reviewed) {
            LapStudies.of(data, tracks)
        }
    }

    /**
     * The coach's events of session [id]: the import keeps none, so they are read from the drive's log in
     * [dir], which names the session it was saved as ("<t>\tsession\t<id>", see [Drive]). That line is
     * not always the last: the track's corner numbers are logged after it (FBBD-503), and the analysis
     * then found no log and said the coach had said nothing (FBBD-526).
     */
    fun coachEvents(dir: File, id: String): List<RecorderEvent> {
        val logs = dir.listFiles { f -> f.name.endsWith(".log") }.orEmpty()
        for (log in logs.sortedByDescending { it.name }) {
            val lines = runCatching { log.readLines() }.getOrNull() ?: continue
            val fields = lines.map { it.split('\t', limit = 3) }
            if (fields.none { it.size == 3 && it[1] == "session" && it[2].trim() == id }) continue
            return fields.mapNotNull { f ->
                val t = f.getOrNull(0)?.toLongOrNull()
                if (t == null || f.size < 3 || f[1] in LogOnly) null else RecorderEvent(t, f[1], f[2])
            }
        }
        return emptyList()
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod") // One summary, read top to bottom.
    internal fun report(
        data: SessionData,
        reviewed: ReviewedSession,
        screen: AnalysisUi?,
        progress: SessionProgress?,
        plan: NextSessionPlan?,
        cues: CueReview,
    ): SessionReport {
        val review = reviewed.review
        val laps = review.laps
        val good = mutableListOf<String>()
        val bad = mutableListOf<String>()

        val fastest = laps.firstOrNull { it.fastest }
        if (fastest != null) good += "Najlepsze okrążenie: ${fastest.number}. – ${lapTime(fastest.seconds)}"
        progress?.let { p ->
            val delta = p.bestDeltaSeconds
            if (p.newBest && delta != null) {
                good += "Nowy rekord toru: o ${seconds(-delta)} szybciej niż dotąd"
            } else if (delta != null && delta > 0 && p.earlierBestSeconds != null) {
                bad += "Najlepsze okrążenie o ${seconds(delta)} wolniejsze od rekordu (${lapTime(p.earlierBestSeconds!!)}, ${p.earlierBestLabel})"
            }
            p.typicalDeltaSeconds?.let {
                if (it < 0) good += "Typowe okrążenie o ${seconds(-it)} szybsze niż w poprzedniej sesji"
                if (it > 0) bad += "Typowe okrążenie o ${seconds(it)} wolniejsze niż w poprzedniej sesji"
            }
            p.spreadDeltaSeconds?.let {
                if (it < -0.05) good += "Równiejsze okrążenia niż poprzednio (rozrzut ${seconds(p.lapSpreadSeconds!!)})"
                if (it > 0.05) bad += "Mniej równe okrążenia niż poprzednio (rozrzut ${seconds(p.lapSpreadSeconds!!)})"
            }
            quicker(p.changes).take(MaxListed).forEach {
                good += "${polishName(it.name)}: o ${seconds(-it.deltaSeconds)} szybciej niż w poprzedniej sesji"
            }
            slower(p.changes).take(MaxListed).forEach {
                bad += "${polishName(it.name)}: o ${seconds(it.deltaSeconds)} wolniej niż w poprzedniej sesji"
            }
        }
        // The steadiest corner: the one the driver can already repeat.
        screen?.sectors?.filter { it.corner && it.spreadSeconds != null }?.minByOrNull { it.spreadSeconds!! }
            ?.takeIf { (screen.sectors.count { it.corner && it.spreadSeconds != null }) >= 2 }
            ?.let { good += "${polishName(it.name)}: najbardziej powtarzalny zakręt (rozrzut ${seconds(it.spreadSeconds!!)})" }
        screen?.gains?.take(MaxListed)?.forEach { g ->
            val time = g.lossText(::seconds).let(::polishTime)
            val from = g.bestLapNumber?.let { " (najlepiej na ${it}. okr.)" }.orEmpty()
            bad += "${polishName(g.name)}: najlepsze okrążenie traci $time do Twojego najlepszego przejazdu$from"
        }

        val judged = cues.cues.filter { it.result != null }
        val worked = judged.filter { it.result!!.improved }
        if (worked.isNotEmpty()) good += "Wskazówki wykonane: ${worked.size} z ${judged.size}"
        if (judged.size > worked.size) bad += "Wskazówki niewykonane: ${judged.size - worked.size} z ${judged.size}"

        val note = when {
            review.track == null -> "Sesja bez toru: brak okrążeń do analizy."
            laps.isEmpty() -> "Brak pełnego okrążenia: nie ma czego analizować."
            else -> null
        }
        return SessionReport(
            id = data.id,
            startUtcMillis = data.info.startUtcMillis,
            track = review.track?.displayName ?: data.info.track.ifBlank { null },
            car = data.info.car.ifBlank { null },
            laps = laps,
            bestLapSeconds = review.bestLapSeconds,
            theoreticalBestSeconds = review.theoreticalBestSeconds,
            typicalLapSeconds = progress?.lapMedianSeconds,
            lapSpreadSeconds = progress?.lapSpreadSeconds,
            good = good,
            bad = bad,
            next = plan?.focuses.orEmpty().map { f ->
                NextStep(
                    name = polishName(f.name),
                    what = focusText(f.changes, f.noChange, f.compared),
                    time = f.timeAvailableSeconds?.let { s ->
                        if (f.timeConfidence == Confidence.HIGH) "do zyskania ${seconds(s)}" else "do zyskania trochę czasu"
                    },
                    primary = f.role == FocusRole.Primary,
                )
            },
            cues = cues.cues.map { c ->
                SaidCue(
                    lap = c.cue.lap,
                    text = c.cue.text,
                    improved = c.result?.improved,
                    gain = c.result?.takeIf { it.confidence == Confidence.HIGH }?.let { cornerGain(it.gainMicros) },
                    verdict = cueVerdict(c),
                )
            },
            cueSummary = when {
                cues.cues.isEmpty() -> "Coach nic nie mówił w tej sesji"
                judged.isEmpty() -> "Wskazówek: ${cues.cues.size}"
                else -> "Wskazówek: ${cues.cues.size} · wykonane ${worked.size} z ${judged.size}"
            },
            note = note,
        )
    }

    /**
     * What a focus corner asks to change (FBBD-540): its changes in words, or, when the core names none,
     * why ([noChangeText]). The core always gives one or the other, so there is no sentence of VBD's own.
     */
    fun focusText(changes: List<FocusChange>, noChange: NoChangeReason?, compared: List<FocusMetric>): String =
        changes.mapNotNull(::changeText).joinToString("; ").ifEmpty { noChangeText(noChange, compared) }

    /**
     * One change of a focus in words, as what to do. The core's sign (FBBD-540): delta = faster − others;
     * points are metres along the lap (+ later), speeds in their unit (+ faster), coasting in seconds
     * (+ longer), brake pressure in the channel's unit and deceleration in g (+ harder). The number only
     * when the core says it may be said ([FocusChange.precise]).
     */
    fun changeText(c: FocusChange): String? {
        val d = c.delta
        if (!d.isFinite() || d == 0.0) return null
        val more = d > 0
        val number = amount(c)?.let { " (o ok. $it)" }.orEmpty()
        val text = when (c.metric) {
            FocusMetric.BrakingPoint -> if (more) "Hamuj później" else "Hamuj wcześniej"
            FocusMetric.BrakeRelease -> if (more) "Puszczaj hamulec później" else "Puszczaj hamulec wcześniej"
            FocusMetric.BrakePressure, FocusMetric.PeakDeceleration -> if (more) "Hamuj mocniej" else "Hamuj lżej"
            FocusMetric.EntrySpeed -> if (more) "Więcej prędkości na wejściu" else "Mniej prędkości na wejściu"
            FocusMetric.MinimumSpeed -> if (more) "Więcej prędkości w szczycie" else "Mniej prędkości w szczycie"
            FocusMetric.Coasting -> if (more) "Dłużej tocz się bez gazu i hamulca" else "Krócej tocz się bez gazu i hamulca"
            FocusMetric.ThrottlePickup -> if (more) "Wracaj na gaz później" else "Wracaj na gaz wcześniej"
            FocusMetric.ExitSpeed -> if (more) "Szybsze wyjście" else "Spokojniejsze wyjście"
        }
        return text + number
    }

    /** "12 m", "6 km/h", "0.3 s", "0.2 g", "8%": seconds and g to a tenth; null when not precise or it rounds to 0. */
    private fun amount(c: FocusChange): String? {
        if (!c.precise) return null
        val unit = c.unit.trim()
        val d = abs(c.delta)
        return when (unit) {
            "s", "g" -> (d * 10).roundToInt().takeIf { it > 0 }?.let { "${it / 10}.${it % 10} $unit" }
            "%" -> d.roundToInt().takeIf { it > 0 }?.let { "$it%" }
            else -> d.roundToInt().takeIf { it > 0 }?.let { "$it $unit" }
        }
    }

    /**
     * Why a corner names no change (FBBD-540): too few passes to compare, or the [compared] braking,
     * speeds and throttle alike, so the time is in the line. Empty without a reason.
     */
    fun noChangeText(reason: NoChangeReason?, compared: List<FocusMetric>): String = when (reason) {
        null -> ""
        NoChangeReason.TooFewPasses -> "Za mało przejazdów, żeby wskazać różnicę: przejedź go jeszcze kilka razy"
        NoChangeReason.SameDriving -> {
            val parts = listOfNotNull(
                "hamowanie".takeIf { compared.any { it in BrakingMetrics } },
                "prędkości".takeIf { compared.any { it in SpeedMetrics } },
                "gaz".takeIf { compared.any { it in ThrottleMetrics } },
            )
            val alike = when (parts.size) {
                0 -> "jazda"
                1 -> parts[0]
                else -> parts.dropLast(1).joinToString(", ") + " i " + parts.last()
            }
            "${alike.replaceFirstChar { it.uppercase() }} bez wyraźnej różnicy: czas jest w linii jazdy"
        }
    }

    private val BrakingMetrics = setOf(
        FocusMetric.BrakingPoint, FocusMetric.BrakeRelease, FocusMetric.BrakePressure, FocusMetric.PeakDeceleration,
    )
    private val SpeedMetrics = setOf(FocusMetric.EntrySpeed, FocusMetric.MinimumSpeed, FocusMetric.ExitSpeed)
    private val ThrottleMetrics = setOf(FocusMetric.Coasting, FocusMetric.ThrottlePickup)

    /** The analysis names segments in English ("Corner 3", "Corners 2–3", "Straight 1"); in Polish. */
    fun polishName(name: String): String = name
        .replace(Regex("^Corners "), "Zakręty ")
        .replace(Regex("^Corner "), "Zakręt ")
        .replace(Regex("^Straight "), "Prosta ")

    /** The core's words for a time it will not give a number for. */
    private fun polishTime(text: String): String = when {
        text.firstOrNull()?.isDigit() == true -> text
        text.contains("unclear", ignoreCase = true) -> "niejasną ilość czasu"
        else -> "trochę czasu"
    }

    fun seconds(s: Double): String = String.format(Locale.ROOT, "%.2f s", s)

    /**
     * The corner's time after a cue against the pass it was said from, [gainMicros] positive when quicker:
     * "zakręt 1.48 s szybciej". A sign alone read as the opposite next to the verdict (FBBD-530).
     */
    internal fun cornerGain(gainMicros: Long): String {
        val s = gainMicros / 1_000_000.0
        return if (s >= 0) "zakręt ${seconds(s)} szybciej" else "zakręt ${seconds(-s)} wolniej"
    }

    /**
     * What the list says about cue [c]: nothing for a lap time or praise, which ask for nothing; "nie
     * sprawdzono" when the corner was not driven again cleanly; else whether the driver did what the cue
     * asked ("zrobione", "nie zrobione"), which is not the same as the corner being quicker (FBBD-530).
     */
    internal fun cueVerdict(c: ReviewedCue): String {
        if (c.cue.kind == CueKind.LapTime || c.cue.kind == CueKind.Praise) return ""
        val r = c.result ?: return "nie sprawdzono"
        val done = if (r.improved) "zrobione" else "nie zrobione"
        return if (r.confidence == Confidence.HIGH) "$done · ${cornerGain(r.gainMicros)}" else done
    }

    fun lapTime(seconds: Double): String {
        val ms = (seconds * MillisPerSecond).roundToInt()
        return String.format(Locale.ROOT, "%d:%02d.%03d", ms / 60_000, ms / 1000 % 60, ms % 1000)
    }

    fun sessionLabel(startUtcMillis: Long): String =
        DateTimeFormatter.ofPattern("dd.MM HH:mm").format(Instant.ofEpochMilli(startUtcMillis).atZone(ZoneId.systemDefault()))
}
