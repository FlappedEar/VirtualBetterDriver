package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.track.TrackLine
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Positions for iRacing's live data, which has no Lat/Lon (FBBD-496, found on the sim PC: only the
 * .ibt files on disk have them). The car's path is worked out from its speed and heading ([Heading])
 * in metres around [anchor] (the track's own place from the session info), so BetterDriver's timing
 * and coach get positions as from a GNSS receiver.
 *
 * Integration drifts, so no position is given until the car has driven one whole lap without a break:
 * that lap, its end pulled onto its start, becomes the reference path by lap distance, kept for the
 * track's later sessions ([TrackPath]), which then have positions from their first sample. From then on the
 * integrated position is drawn gently towards the reference at the same lap distance, so laps line
 * up with each other and cross the same start/finish line; after a break (pits, off track) the car is
 * put back on the reference at its lap distance. Along the track it is drawn within seconds; across
 * it far more slowly (FBBD-521), so a lap driven wider or tighter than the reference keeps its own
 * place across the track, which the model line's corridor and offsets are made of.
 *
 * The positions are true to the track's shape, not to its real place: they are turned against the
 * real map by however iRacing's yaw is measured (the track's TrackNorthOffset), and the line is at the
 * track's anchor. One track always gets the same turn, so its sessions compare with each other; its
 * VBO files are placed on the real track ([TrackPlacement], FBBD-536).
 */
class DeadReckoning(
    anchor: GeoPoint,
    private val heading: Heading = Heading.Default,
    /** The track's path from an earlier session, if any (FBBD-499): positions from the first sample. */
    known: TrackPath? = null,
    /** Hears the path once the first whole lap has made it, to keep it for later sessions. */
    private val onPath: (TrackPath) -> Unit = {},
) {
    /** How the direction of travel is worked out from iRacing's yaw and velocity, angles anticlockwise from east. */
    enum class Heading {
        /** Yaw anticlockwise, velocity Y to the car's left (a right-handed frame, z up). */
        YawLeft,

        /** The mirror image: yaw clockwise, velocity Y to the right. */
        YawRight,

        /** Yaw anticlockwise, velocity Y to the right. */
        YawLeftVelocityRight,

        /** Yaw clockwise, velocity Y to the left. */
        YawRightVelocityLeft,
        ;

        /** The direction of travel of [s], or NaN. Slip is left out at walking pace, where it is noise. */
        fun of(s: IracingSample): Double {
            val slip = if (s.velocityX.isFinite() && s.velocityY.isFinite() && abs(s.velocityX) > MinSlipSpeed) {
                atan2(s.velocityY, s.velocityX)
            } else {
                0.0
            }
            return when (this) {
                YawLeft -> s.yaw + slip
                YawRight -> -s.yaw - slip
                YawLeftVelocityRight -> s.yaw - slip
                YawRightVelocityLeft -> -s.yaw + slip
            }
        }

        companion object {
            // Confirmed with `vbd check-positions` on an .ibt from Silverstone (FBBD-497): the mirror image
            // is off by hundreds of metres everywhere; velocity Y's sign hardly matters.
            val Default = YawLeft
        }
    }

    private val frame = LocalFrame(anchor)
    private var at = Xy(0.0, 0.0)
    private var previous: IracingSample? = null

    /** The lap being recorded towards the reference: lap distance, position. */
    private var lapDists = ArrayList<Double>()
    private var lapPoints = ArrayList<Xy>()
    private var recording = false

    private var refDists: DoubleArray? = known?.dists
    private var refPoints: List<Xy> = known?.points ?: emptyList()
    private var onReference = false

    /** The longest lap distance seen: about the lap's length once the car has been round. */
    private var longestLapDist = 0.0

    /** True once a reference lap is known and positions are given. */
    val ready: Boolean get() = refDists != null

    /**
     * iRacing's start/finish line on the reference path, once [ready] (FBBD-501): where its lap distance
     * is zero, across the way the path goes there. The same for every car at the track, unlike a line
     * placed where a car first crossed it, which out of the pits could lie on the pit lane, beside the
     * track, so that no lap was ever timed.
     */
    val line: TrackLine?
        get() {
            if (refDists == null) return null
            val at = reference(0.0)
            val way = reference(LineDirectionMeters) - at
            val step = way.length()
            if (step == 0.0) return null
            val dir = way * (1.0 / step)
            val left = Xy(-dir.y, dir.x) * SimTracks.HalfLineMeters
            return TrackLine(frame.toGeo(at + left), frame.toGeo(at - left))
        }

    /** [s] with its worked-out position in lat/lon, or none (NaN) while there is none to give. */
    fun place(s: IracingSample): IracingSample {
        val p = previous
        previous = s
        val dt = if (p != null) s.sessionTime - p.sessionTime else Double.NaN
        val theta = heading.of(s)
        val usable = s.onTrack && s.sessionTime.isFinite() && s.speedMs.isFinite() && theta.isFinite() &&
            s.lapDist.isFinite() && p != null && p.onTrack && dt > 0 && dt < MaxGapSeconds
        if (!usable) {
            breakOff()
            return s.withoutPosition()
        }
        p!!
        val step = (p.speedMs + s.speedMs) / 2 * dt
        at += Xy(cos(theta), sin(theta)) * step
        val dropped = p.lapDist.isFinite() && p.lapDist - s.lapDist > MinDropMeters && s.lapDist < MaxPastLineMeters
        // Driven over the line, from the lap's end, not put near it mid-lap by a reset (FBBD-507: at the
        // Hungaroring a reset half way round closed the reference lap, a half lap bent into a loop).
        val crossed = dropped && longestLapDist - p.lapDist + s.lapDist <= step + MaxJumpMeters
        longestLapDist = maxOf(longestLapDist, s.lapDist)
        // The lap distance moved far more than the car drove: a reset or a tow, not driving (FBBD-497).
        if (!crossed && p.lapDist.isFinite() && abs(s.lapDist - p.lapDist - step) > MaxJumpMeters) {
            breakOff()
            if (refDists == null) return s.withoutPosition()
        }

        val ref = refDists
        if (ref == null) {
            // The reference is a lap of the track (FBBD-507): one that starts on the pit lane, or goes
            // through it, has the line beside the track, where no later lap crosses it.
            if (recording && (s.onPitRoad || p.onPitRoad)) recording = false
            if (crossed && !s.onPitRoad && !p.onPitRoad) {
                if (recording) closeReference(s, theta) else startRecording(s, theta)
            } else if (recording && s.lapDist > lapDists.last()) {
                // Lap distance only grows along a lap; a sample that goes back is noise, left out.
                lapDists += s.lapDist
                lapPoints += at
            }
            return if (refDists != null) s.at(at) else s.withoutPosition()
        }
        if (!onReference) {
            at = reference(s.lapDist)
            onReference = true
        } else {
            at += pull(reference(s.lapDist) - at, s.lapDist, dt)
        }
        return s.at(at)
    }

    private fun startRecording(s: IracingSample, theta: Double) {
        recording = true
        lapDists = arrayListOf(0.0)
        lapPoints = arrayListOf(lineFrom(s, theta))
        lapDists += s.lapDist
        lapPoints += at
    }

    /** The lap is whole: its end is pulled onto its start, spread along the lap by distance. */
    private fun closeReference(s: IracingSample, theta: Double) {
        val length = lapDists.last()
        val end = lineFrom(s, theta)
        val gap = end - lapPoints.first()
        if (length < MinDropMeters) {
            startRecording(s, theta)
            return
        }
        refDists = lapDists.toDoubleArray()
        // Moved so the start/finish line is at the anchor (FBBD-499): yaw is the track's own, so every
        // session at a track then draws it in the same place, and a kept path fits the kept track line.
        val shift = Xy(0.0, 0.0) - lapPoints.first()
        refPoints = lapPoints.mapIndexed { i, xy -> xy - gap * (lapDists[i] / length) + shift }
        recording = false
        onPath(TrackPath(refDists!!, refPoints))
        // The car is on the next lap: put it on the reference now.
        at = reference(s.lapDist)
        onReference = true
    }

    /**
     * How far to move towards the reference, [gap] away at [lapDist], in [dt] seconds: the part along
     * the reference path at [PullSeconds], the part across it at [CrossPullSeconds].
     */
    private fun pull(gap: Xy, lapDist: Double, dt: Double): Xy {
        val k = (dt / PullSeconds).coerceAtMost(1.0)
        val way = reference(lapDist + TangentMeters) - reference(lapDist - TangentMeters)
        val step = way.length()
        if (step == 0.0) return gap * k
        val dir = way * (1.0 / step)
        val along = dir * (gap.x * dir.x + gap.y * dir.y)
        return along * k + (gap - along) * (dt / CrossPullSeconds).coerceAtMost(1.0)
    }

    /** Where the start/finish line is, from [s] just past it: its lap distance back along [theta]. */
    private fun lineFrom(s: IracingSample, theta: Double) = at - Xy(cos(theta), sin(theta)) * s.lapDist

    /** The reference position at [lapDist], between the two nearest recorded points. */
    private fun reference(lapDist: Double): Xy {
        val d = refDists!!
        val i = d.binarySearch(lapDist).let { if (it >= 0) it else -it - 1 }
        if (i <= 0) return refPoints.first()
        if (i >= d.size) return refPoints.last()
        val span = d[i] - d[i - 1]
        val f = if (span > 0) (lapDist - d[i - 1]) / span else 0.0
        return refPoints[i - 1] + (refPoints[i] - refPoints[i - 1]) * f
    }

    private fun breakOff() {
        recording = false
        onReference = false
    }

    private fun IracingSample.at(xy: Xy): IracingSample {
        val g = frame.toGeo(xy)
        return copy(lat = g.lat, lon = g.lon)
    }

    private fun IracingSample.withoutPosition() = copy(lat = Double.NaN, lon = Double.NaN)

    private companion object {
        const val MinSlipSpeed = 2.0
        const val MaxGapSeconds = 0.5
        const val MinDropMeters = 200.0
        const val MaxPastLineMeters = 100.0
        const val MaxJumpMeters = 30.0

        /** How far along the path its direction at the line is taken from. */
        const val LineDirectionMeters = 10.0

        /** How quickly the position is drawn to the reference: about this many seconds to close a gap. */
        const val PullSeconds = 4.0

        /**
         * How quickly the position is drawn to the reference across the track (FBBD-521): slowly enough
         * to keep a line a corner long, quickly enough that integration never drifts it off the track.
         */
        const val CrossPullSeconds = 30.0

        /** How far either way along the path its direction is taken from, for the pull. */
        const val TangentMeters = 5.0
    }
}
