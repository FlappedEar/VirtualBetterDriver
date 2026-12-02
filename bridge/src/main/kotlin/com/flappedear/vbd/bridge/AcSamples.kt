package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.track.TrackLine
import com.flappedear.vbd.assettocorsa.AcFrame
import com.flappedear.vbd.assettocorsa.AcStatic
import com.flappedear.vbd.assettocorsa.AcStatus
import com.flappedear.vbd.iracing.SessionFacts
import kotlin.math.floor

/**
 * Assetto Corsa's pages as the bridge's samples (FBBD-535), so the session, the coach and the VBO files
 * take them as they take iRacing's. Unlike iRacing's live data, Assetto Corsa gives the car's place in
 * the track's world, in metres, so positions need no working out ([DeadReckoning]): they are placed
 * around [anchor] as a GNSS receiver would give them, from the first sample.
 */
class AcSamples(
    anchor: GeoPoint = DefaultAnchor,
    private val axes: Axes = Axes.Default,
) {
    /** How AC's world (x, z across the ground, y up) lies on a map, east and north. */
    enum class Axes {
        /** x east, z south: as the track's map.png draws it (image rows grow with z). */
        XEastZSouth,

        /** x east, z north: the mirror image. */
        XEastZNorth,
        ;

        fun of(x: Double, z: Double): Xy = when (this) {
            XEastZSouth -> Xy(x, -z)
            XEastZNorth -> Xy(x, z)
        }

        companion object {
            // Checked on a recording at Silesia Ring (FBBD-535, 2026-12-02): placed so, the lap runs clockwise,
            // as the track's ui_track.json says, and a positive steerAngle turns right. The mirror turns both.
            val Default = XEastZSouth
        }
    }

    private val frame = LocalFrame(anchor)

    /**
     * Where the game's timing line is along its spline (0..1), once it counted a lap (FBBD-538). The spline
     * does not start there: at Silesia Ring a lap begins at 0.203, so lap distance from the spline's 0 put
     * the coach's line some 700 m on, and its laps and lap times were not the game's.
     */
    private var lineAt: Double? = null
    private var lastLaps: Int? = null
    private var previous: IracingSample? = null
    private var previousPos = Double.NaN
    private var line: TrackLine? = null
    private var lineGiven = false

    /** The game's start/finish line, once, when the car first drove over it: for the drive to keep. */
    fun takeLine(): TrackLine? = line?.takeIf { !lineGiven }?.also { lineGiven = true }

    /** [f] at [sessionTime], seconds on the drive's own clock (Assetto Corsa's pages have none). */
    fun sample(f: AcFrame, sessionTime: Double): IracingSample {
        val g = f.graphics
        val counted = lastLaps?.let { g.completedLaps == it + 1 } == true
        lastLaps = g.completedLaps
        if (counted && g.normalizedCarPosition.isFinite()) lineAt = g.normalizedCarPosition
        val s = read(f, sessionTime)
        val before = previous
        val length = f.static.trackSplineLength
        if (counted && line == null && before != null && length > 0) {
            // The sample before, a moment before the line: its distance from the line just found.
            val back = before.copy(lapDist = along(previousPos, length))
            line = SimTracks.crossing(back, s)
        }
        previous = s
        previousPos = g.normalizedCarPosition
        return s
    }

    /** Metres from the game's timing line to spline position [pos] (from the spline's 0 until it is known). */
    private fun along(pos: Double, length: Double): Double {
        val d = pos - (lineAt ?: 0.0)
        return (d - floor(d)) * length
    }

    private fun read(f: AcFrame, sessionTime: Double): IracingSample {
        val g = f.graphics
        val p = f.physics
        val placed = g.x.isFinite() && g.z.isFinite() && !(g.x == 0.0 && g.y == 0.0 && g.z == 0.0)
        val geo = if (placed) frame.toGeo(axes.of(g.x, g.z)) else null
        val splineLength = f.static.trackSplineLength
        return IracingSample(
            sessionTime = sessionTime,
            lat = geo?.lat ?: Double.NaN,
            lon = geo?.lon ?: Double.NaN,
            alt = if (placed) g.y else Double.NaN,
            speedMs = p.speedKmh / KmhPerMs,
            throttle = p.gas,
            brake = p.brake,
            // AC1's steerAngle is the driver's input, positive to the right, not an angle: about 0.5 in a hairpin,
            // 0.25 in a fast corner (FBBD-535, recorded at Silesia Ring). Degrees need the car's lock: left out.
            steeringRad = Double.NaN,
            rpm = p.rpm,
            // AC counts 0 reverse, 1 neutral; iRacing -1 and 0.
            gear = (p.gear - 1).toDouble(),
            lap = g.completedLaps.toDouble(),
            lapDist = if (splineLength > 0) along(g.normalizedCarPosition, splineLength) else Double.NaN,
            longAccel = p.longitudinalG * StandardGravity,
            latAccel = p.lateralG * StandardGravity,
            onTrack = g.status == AcStatus.Live,
            onPitRoad = g.isInPitLane || g.isInPit,
            yaw = p.heading,
        )
    }

    companion object {
        /** Where AC's world is placed: a fixed place, as for an iRacing track without its own. */
        val DefaultAnchor = GeoPoint(45.0, 10.0)

        private const val KmhPerMs = 3.6
        private const val StandardGravity = 9.80665

        /** The session facts of [s]: the track and layout by their folder names, the car by its model. */
        fun facts(s: AcStatic) = SessionFacts(
            trackName = s.track.ifEmpty { null },
            trackDisplayName = s.track.ifEmpty { null },
            trackConfigName = s.trackConfiguration.ifEmpty { null },
            trackId = null,
            trackLatitude = null,
            trackLongitude = null,
            carName = s.carModel.ifEmpty { null },
            sim = SessionFacts.AssettoCorsa,
        )
    }
}
