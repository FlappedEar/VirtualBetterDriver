package com.flappedear.vbd.coach

import com.flappedear.vbd.iracing.IbtBuilder
import com.flappedear.vbd.iracing.IbtFile
import com.flappedear.vbd.iracing.VarType
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Synthetic iRacing laps for tests, until real recordings are in the repo: an oval of two 300 m
 * straights and two 60 m radius hairpins, driven anticlockwise at 60 Hz. The car accelerates down each
 * straight, brakes for each hairpin and takes it at [cornerMs]. iRacing's lap starts in the middle of
 * the first straight, where the car first is; it starts [garageSeconds] in the garage (not on track).
 */
object OvalLaps {
    const val Straight = 300.0
    const val Radius = 60.0
    val Length = 2 * Straight + 2 * PI * Radius

    private const val Accel = 6.0
    private const val Decel = 12.0
    private const val TopMs = 60.0
    private const val MetersPerDegLat = 111_320.0
    private const val Lat0 = 50.0
    private const val Lon0 = 19.0

    fun yaml(trackId: Int = 4242, place: String = "") = """---
WeekendInfo:
 TrackName: test oval
 TrackID: $trackId
$place TrackDisplayName: Test Oval
 TrackConfigName: Full
DriverInfo:
 DriverCarIdx: 0
 Drivers:
 - CarIdx: 0
   CarScreenName: Test Car
...
"""

    /** East and north metres of the point [s] metres along the lap from the middle of the first straight. */
    fun xy(s: Double): Pair<Double, Double> {
        val half = Straight / 2
        val arc = PI * Radius
        var d = ((s % Length) + Length) % Length
        if (d < half) return d to -Radius
        d -= half
        if (d < arc) {
            val a = -PI / 2 + d / Radius
            return half + Radius * cos(a) to Radius * sin(a)
        }
        d -= arc
        if (d < Straight) return half - d to Radius
        d -= Straight
        if (d < arc) {
            val a = PI / 2 + d / Radius
            return -half + Radius * cos(a) to Radius * sin(a)
        }
        d -= arc
        return -half + d to -Radius
    }

    /** How far the place at [lat], [lon] is from the oval's centre line, in metres. */
    fun fromCentre(lat: Double, lon: Double): Double {
        val y = (lat - Lat0) * MetersPerDegLat
        val x = (lon - Lon0) * MetersPerDegLat * cos(Math.toRadians(Lat0))
        val half = Straight / 2
        if (kotlin.math.abs(x) <= half) return kotlin.math.abs(kotlin.math.abs(y) - Radius)
        val cx = if (x > 0) half else -half
        return kotlin.math.abs(kotlin.math.hypot(x - cx, y) - Radius)
    }

    /** Where along its straight [s] is, or null in a hairpin: metres from its start and to its end. */
    private fun onStraight(s: Double): Pair<Double, Double>? {
        val half = Straight / 2
        val arc = PI * Radius
        val d = ((s % Length) + Length) % Length
        return when {
            d < half -> d + half to half - d
            d < half + arc -> null
            d < half + arc + Straight -> (d - half - arc) to (half + arc + Straight - d)
            d < half + 2 * arc + Straight -> null
            else -> (d - half - 2 * arc - Straight) to (Length - d + half)
        }
    }

    /** The speed the driver goes at [s]: as fast as the straight allows, braking in time for [cornerMs]. */
    private fun speed(s: Double, cornerMs: Double): Double {
        val (from, to) = onStraight(s) ?: return cornerMs
        val up = sqrt(cornerMs * cornerMs + 2 * Accel * from)
        val down = sqrt(cornerMs * cornerMs + 2 * Decel * to)
        return min(min(up, down), TopMs)
    }

    /**
     * [laps] laps and a little more, as an .ibt file starting at [startDate] (Unix seconds). With [yaw], also
     * iRacing's live channels positions are worked out from (Yaw, VelocityX/Y), so replays work them out.
     */
    fun ibt(
        laps: Int,
        startDate: Long,
        cornerMs: Double = 20.0,
        garageSeconds: Double = 2.0,
        trackId: Int = 4242,
        yaw: Boolean = false,
        /**
         * iRacing's TrackNorthOffset (FBBD-536): with it, Yaw is in the track's own frame, turned a
         * quarter turn less than this anticlockwise from the real one, and the session info has it with
         * the track's anchor, [Anchor] (east, north metres from the oval's centre).
         */
        northOffset: Double? = null,
    ): IbtFile = IbtFile.of(bytes(laps, startDate, cornerMs, garageSeconds, trackId, yaw, northOffset))

    /** Where the track's anchor (TrackLatitude, TrackLongitude) is with a [northOffset]: east, north metres. */
    val Anchor = 40.0 to 90.0

    fun anchorLat() = Lat0 + Anchor.second / MetersPerDegLat

    fun anchorLon() = Lon0 + Anchor.first / (MetersPerDegLat * cos(Math.toRadians(Lat0)))

    @Suppress("LongParameterList", "LongMethod")
    fun bytes(
        laps: Int,
        startDate: Long,
        cornerMs: Double = 20.0,
        garageSeconds: Double = 2.0,
        trackId: Int = 4242,
        yaw: Boolean = false,
        northOffset: Double? = null,
    ): ByteArray {
        val place = northOffset?.let {
            " TrackLatitude: ${anchorLat()} m\n TrackLongitude: ${anchorLon()} m\n TrackNorthOffset: $it rad\n"
        } ?: ""
        val turn = northOffset?.let { PI / 2 - it } ?: 0.0
        val b = IbtBuilder(yaml(trackId, place))
            .variable("SessionTime", VarType.Double, "s")
            .variable("Lat", VarType.Double, "deg")
            .variable("Lon", VarType.Double, "deg")
            .variable("Speed", VarType.Float, "m/s")
            .variable("Throttle", VarType.Float, "%")
            .variable("Brake", VarType.Float, "%")
            .variable("SteeringWheelAngle", VarType.Float, "rad")
            .variable("RPM", VarType.Float, "revs/min")
            .variable("Gear", VarType.Int)
            .variable("Lap", VarType.Int)
            .variable("LapDist", VarType.Float, "m")
            .variable("IsOnTrack", VarType.Bool)
            .variable("OnPitRoad", VarType.Bool)
        if (yaw) {
            b.variable("Yaw", VarType.Float, "rad")
            b.variable("VelocityX", VarType.Float, "m/s")
            b.variable("VelocityY", VarType.Float, "m/s")
        }
        b.startDate = startDate
        val dt = 1.0 / 60
        var t = 0.0
        var s = 0.0
        var v = cornerMs
        // The first sample at s = 0 is the start of lap 1: iRacing has the car on its out lap until then.
        while (s < (laps + 0.2) * Length) {
            val garage = t < garageSeconds
            val target = speed(s, cornerMs)
            val braking = target < v - 0.01
            val (x, y) = xy(s)
            val (ax, ay) = xy(s + 0.5)
            val heading = atan2(ay - y, ax - x)
            b.row(
                (if (yaw) mapOf("Yaw" to heading - turn, "VelocityX" to (if (garage) 0.0 else v), "VelocityY" to 0.0) else emptyMap()) +
                mapOf(
                    "SessionTime" to b.startTime + t,
                    "Lat" to Lat0 + y / MetersPerDegLat,
                    "Lon" to Lon0 + x / (MetersPerDegLat * cos(Math.toRadians(Lat0))),
                    "Speed" to if (garage) 0.0 else v,
                    "Throttle" to if (garage || braking || onStraight(s) == null) 0.3 else 1.0,
                    "Brake" to if (braking) 0.8 else 0.0,
                    "SteeringWheelAngle" to if (onStraight(s) == null) 0.5 else 0.0,
                    "RPM" to 3000 + v * 100,
                    "Gear" to 3.0,
                    "Lap" to (s / Length).toInt().toDouble(),
                    "LapDist" to s % Length,
                    "IsOnTrack" to if (garage) 0.0 else 1.0,
                    "OnPitRoad" to 0.0,
                ),
            )
            t += dt
            if (!garage) {
                v = speed(s, cornerMs).coerceAtMost(v + Accel * dt)
                s += v * dt
            }
        }
        return b.build()
    }
}
