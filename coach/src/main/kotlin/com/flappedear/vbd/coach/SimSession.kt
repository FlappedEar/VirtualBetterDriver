package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachFix
import com.flappedear.betterdriver.timing.circuits.CircuitList
import com.flappedear.betterdriver.timing.track.Track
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
    private val coach: SimCoach? = null,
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

    /** The track, once known: saved before, or made at the first crossing of the line. */
    var track: Track? = store.tracks.get(SimTracks.coachId(facts))?.takeIf { it.timeable }
        private set

    /** Samples kept so far. */
    val size: Int get() = points.size

    /** The session clock of the last kept sample, in microseconds. */
    var lastMicros: Long = 0
        private set

    fun sample(s: IracingSample) {
        val raw = previousRaw
        previousRaw = s
        if (!s.onTrack || !s.hasPosition || !s.sessionTime.isFinite()) {
            lastUnplaced = s
            if (!inGap) segment++
            inGap = true
            previousKept = null
            previousRaw = null
            return
        }
        if (track == null) {
            val line = if (raw != null) SimTracks.crossing(raw, s) ?: lineAfterGap(s) else lineAfterGap(s)
            line?.let { track = store.tracks.save(SimTracks.track(facts, it)) }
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
        coach?.let { c ->
            track?.let(c::start)
            c.fix(fix(t, s))
        }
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
            val u = lastUnplaced
            if (u != null && u.onTrack && s.sessionTime - u.sessionTime < MaxStepSeconds &&
                u.lapDist - s.lapDist > MinDropMeters && s.lapDist < LineAfterGapMeters
            ) {
                firstAfterGap = s
            }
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
