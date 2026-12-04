package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachFix
import com.flappedear.betterdriver.timing.circuits.CircuitList
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.track.TrackLine
import com.flappedear.betterdriver.transfer.foreign.ImportPoint
import com.flappedear.betterdriver.transfer.foreign.ImportedSession
import com.flappedear.betterdriver.transfer.foreign.SessionImport
import com.flappedear.vbd.bridge.IbtImport
import com.flappedear.vbd.bridge.IracingSample
import com.flappedear.vbd.bridge.SimTracks
import com.flappedear.vbd.bridge.VboFile
import com.flappedear.vbd.iracing.SessionFacts
import java.io.File
import kotlin.math.roundToLong

/**
 * One sim session as it is driven (FBBD-493): iRacing's samples, in order, from the live telemetry or
 * a replayed .ibt file. It
 *
 * - keeps them at [rateHz], as the .ibt import does, and at [finish] adds them to [store] as an
 *   ordinary BetterDriver session at the track, by way of BetterDriver's own VBO import;
 * - knows the track: the one saved for this iRacing track, else a new one made where the car first
 *   crosses iRacing's start/finish line ([SimTracks]), saved in [store];
 * - hands the coach ([coach], when there is one) the track, then every kept sample as a fix.
 *
 * [utcMicros] gives the wall-clock time of an iRacing session time (live: now; replay: the file's date).
 * Not thread-safe: one thread gives it samples.
 */
class SimSession(
    private val store: SimStore,
    private val facts: SessionFacts,
    private val utcMicros: (sessionTime: Double) -> Long,
    private val coach: CoachFeed? = null,
    private val rateHz: Double = IbtImport.DefaultRateHz,
) {
    private val points = mutableListOf<ImportPoint>()
    private var first: Double? = null
    private var nextTime = Double.NEGATIVE_INFINITY
    private var segment = 0
    private var inGap = true
    private var previousKept: IracingSample? = null
    private var previousRaw: IracingSample? = null
    private var firstAfterGap: IracingSample? = null
    private var lastUnplaced: IracingSample? = null
    private var lastFix: CoachFix? = null
    private var coachStarted = false

    /** The first kept sample after a gap when it is just past the line, and its fix: held for the coach until the next. */
    private var held: Pair<IracingSample, CoachFix>? = null

    /** The track, once known: saved before, or made at the first crossing of the line. */
    var track: Track? = store.tracks.get(SimTracks.coachId(facts))?.takeIf { it.timeable }
        private set

    /** Samples kept so far. */
    val size: Int get() = points.size

    /**
     * The start/finish line is known exactly (FBBD-501): from the track's worked-out path, where iRacing's
     * lap distance is zero. The track is made with it, or a saved track whose line is elsewhere (placed
     * on the pit lane, where no lap crosses it) gets it. Call before the samples it is for.
     */
    fun knownLine(line: TrackLine) {
        val t = track
        val old = t?.startFinish
        if (old != null && centre(old).let { LocalFrame(it).toXy(centre(line)).length() } <= LineMovesMeters) return
        // Deleted first: BetterDriver's TrackStore replaces a track file with File.renameTo, which on
        // Windows fails while the file exists (the core's CoreFiles.move on the JVM).
        store.tracks.delete(SimTracks.coachId(facts))
        track = store.tracks.save(t?.copy(startFinish = line, center = centre(line)) ?: newTrack(line))
    }

    /** A new track for this car, with the corners another car's track at this layout has (FBBD-503). */
    private fun newTrack(line: TrackLine) = SimTracks.track(facts, line)
        .let { t -> t.copy(identity = store.layoutIdentity(SimTracks.id(facts), t.id)) }

    private fun centre(l: TrackLine) = GeoPoint((l.left.lat + l.right.lat) / 2, (l.left.lon + l.right.lon) / 2)

    /** The session clock of the last kept sample, in microseconds. */
    var lastMicros: Long = 0
        private set

    fun sample(s: IracingSample) {
        val raw = previousRaw
        previousRaw = s
        // The pit lane is a break, as off track (FBBD-507): a lap out of the pits or back into them (a
        // reset to the box from the wheel) has a gap in it, so BetterDriver never takes it as a best lap
        // or a reference, and the coach learns nothing from it.
        if (!s.onTrack || s.onPitRoad || !s.hasPosition || !s.sessionTime.isFinite()) {
            lastUnplaced = s
            if (!inGap) segment++
            inGap = true
            previousKept = null
            previousRaw = null
            lastFix = null
            held = null
            return
        }
        // Checked before the line is placed from it: that forgets the crossing.
        val pastLine = inGap && justPastLine(s)
        if (track == null) {
            val line = if (raw != null) SimTracks.crossing(raw, s) ?: lineAfterGap(s) else lineAfterGap(s)
            line?.let { track = store.tracks.save(newTrack(it)) }
        }
        val step = 1.0 / rateHz
        if (!inGap && s.sessionTime < nextTime - step * Tolerance) return
        inGap = false
        nextTime = s.sessionTime + step
        val t0 = first ?: s.sessionTime.also { first = it }
        val t = ((s.sessionTime - t0) * MicrosPerSecond).roundToLong()
        lastMicros = t
        points += IbtImport.pointOf(s, utcMicros(s.sessionTime), previousKept, segment)
        previousKept = s
        val f = fix(t, s)
        coach?.let { c -> feed(c, s, f, pastLine) }
        lastFix = f
    }

    /**
     * Gives the coach kept sample [s] as [f], starting it at the track once known. The coach must see the
     * car cross the line, or the first whole lap is never timed and a slower one after it is called the
     * best (FBBD-542): at a track made at this crossing it also gets the fix before the line; when the
     * first sample after a gap is already just past the line ([pastLine]: worked-out positions start
     * there, or a reset), that sample waits for the next one, and the coach gets a fix as far before the
     * line as the next one is after it.
     */
    private fun feed(c: CoachFeed, s: IracingSample, f: CoachFix, pastLine: Boolean) {
        if (pastLine) {
            held = s to f
            return
        }
        val waiting = held
        held = null
        track?.let { tr ->
            if (!coachStarted) {
                coachStarted = true
                c.start(tr)
                if (waiting == null) lastFix?.let(c::fix)
            }
        }
        if (!coachStarted) return
        waiting?.let { (a, fa) ->
            val before = a.copy(lat = 2 * a.lat - s.lat, lon = 2 * a.lon - s.lon)
            c.fix(fix(2 * fa.tMicros - f.tMicros, before))
            c.fix(fa)
        }
        c.fix(f)
    }

    /**
     * Whether [s], the first sample with a position after a gap, is just past the line: the sample before
     * it was on track a moment earlier, near the end of the lap, without a position (FBBD-499).
     */
    private fun justPastLine(s: IracingSample): Boolean {
        val u = lastUnplaced ?: return false
        return u.onTrack && !u.onPitRoad && !s.onPitRoad && s.sessionTime - u.sessionTime < MaxStepSeconds &&
            u.lapDist - s.lapDist > MinDropMeters && s.lapDist < LineAfterGapMeters
    }

    /**
     * The line when the first sample with a position is already just past it (FBBD-499): worked-out
     * positions start right at the line, with no sample before it, so the line is placed from that sample
     * and the next one. Without this the first timed lap was a whole lap later.
     */
    private fun lineAfterGap(s: IracingSample): TrackLine? {
        val a = firstAfterGap
        firstAfterGap = null
        if (a == null) {
            // Only right after a crossing seen without a position: the sample before was on track, a
            // moment earlier, near the end of the lap.
            if (justPastLine(s)) firstAfterGap = s
            return null
        }
        val before = a.copy(lat = 2 * a.lat - s.lat, lon = 2 * a.lon - s.lon, lapDist = a.lapDist + SyntheticLapMeters)
        return SimTracks.crossing(before, a)
    }

    /**
     * Adds the session to the store, as a session at [track] when there is one; null when it kept
     * fewer than two samples. Waits for the coach to finish what it was given.
     */
    fun finish(): ImportedSession? {
        coach?.awaitIdle()
        if (points.size < 2) return null
        store.stagingDir.mkdirs()
        val vbo = File.createTempFile("live-", ".vbo", store.stagingDir)
        try {
            vbo.bufferedWriter().use { out ->
                VboFile.write(points, IbtImport.Columns, VboFile.comments(facts), points.first().utcMicros / MicrosPerMilli, out)
            }
            return vbo.inputStream().use { input ->
                SessionImport(store.sessions, store.stagingDir)
                    .import(input, SimTracks.name(facts) + ".vbo", listOfNotNull(track), CircuitList.Empty)
            }
        } finally {
            vbo.delete()
        }
    }

    private companion object {
        const val LineAfterGapMeters = 100.0

        /** A saved line further than this from the known one is moved: a car on the track would miss it. */
        const val LineMovesMeters = SimTracks.HalfLineMeters / 2
        const val SyntheticLapMeters = 1_000_000.0
        const val MaxStepSeconds = 0.5
        const val MinDropMeters = 200.0
        const val MicrosPerSecond = 1_000_000.0
        const val MicrosPerMilli = 1_000L
        const val Percent = 100.0
        const val KmhPerMs = 3.6
        const val Tolerance = 0.25

        /** A kept sample as the coach's fix: the pedal, the wheel and the engine, as the analysis reads them. */
        fun fix(t: Long, s: IracingSample) = CoachFix(
            tMicros = t,
            lat = s.lat,
            lon = s.lon,
            speedKmh = (s.speedMs * KmhPerMs).takeIf { it.isFinite() },
            throttlePct = (s.throttle * Percent).takeIf { it.isFinite() },
            steerDeg = Math.toDegrees(s.steeringRad).takeIf { it.isFinite() },
            rpm = s.rpm.takeIf { it.isFinite() },
        )
    }
}
