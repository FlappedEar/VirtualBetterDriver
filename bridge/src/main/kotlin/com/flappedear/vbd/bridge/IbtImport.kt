package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.transfer.foreign.ExtraColumn
import com.flappedear.betterdriver.transfer.foreign.ImportPoint
import com.flappedear.betterdriver.transfer.foreign.ImportSink
import com.flappedear.vbd.iracing.IbtFile
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * An iRacing .ibt file as BetterDriver import points (FBBD-492): the positions iRacing writes to disk,
 * at [rateHz] (BetterDriver is tuned for 10 to 25 Hz GNSS; iRacing writes 60), with the driver's
 * inputs as extra channels named so the coach and analysis find them. Rows while the car is not on
 * track (garage, replay) are left out, and a new segment starts after each such gap, so no speed or
 * heading is worked out across it.
 */
class IbtImport(private val rateHz: Double = DefaultRateHz) {
    init {
        require(rateHz > 0) { "rate must be positive" }
    }

    /** What an import read. */
    data class Result(val rows: Int, val points: Int, val segments: Int)

    fun read(ibt: IbtFile, sink: ImportSink): Result {
        val reader = IracingSampleReader(ibt.variables)
        if (!reader.hasPositions) throw NoPositionsException()
        sink.receiver("iRacing")
        sink.extras(Columns)

        val startUtcMicros = ibt.disk.sessionStartDate * MicrosPerSecond
        val stepSeconds = 1.0 / rateHz
        var nextTime = Double.NEGATIVE_INFINITY
        var segment = 0
        var inGap = true
        var points = 0
        var previous: IracingSample? = null

        for (row in ibt.rows()) {
            val s = reader.read(row)
            if (!s.onTrack || !s.hasPosition || !s.sessionTime.isFinite()) {
                if (!inGap) segment++
                inGap = true
                previous = null
                continue
            }
            // Within a small tolerance, so 60 Hz rows decimate to an even 20 Hz.
            if (!inGap && s.sessionTime < nextTime - stepSeconds * Tolerance) continue
            inGap = false
            nextTime = s.sessionTime + stepSeconds
            val utc = startUtcMicros + ((s.sessionTime - ibt.disk.sessionStartTime) * MicrosPerSecond).roundToLong()
            sink.point(pointOf(s, utc, previous, segment))
            previous = s
            points++
        }
        return Result(ibt.rowCount, points, if (points == 0) 0 else segment + 1)
    }

    /** The data has no Lat/Lon, so no positions to make a session from. */
    class NoPositionsException : Exception("this telemetry has no Lat and Lon")

    companion object {
        const val DefaultRateHz = 20.0
        private const val MicrosPerSecond = 1_000_000L
        private const val KmhPerMs = 3.6
        private const val Percent = 100.0
        private const val StandardGravity = 9.80665
        private const val Tolerance = 0.25

        /**
         * The extra channels, in [ImportPoint.extras] order. "throttle" and "steering_angle" are the
         * names BetterDriver's coach looks for (pedalChannelId, steeringChannelId).
         */
        val Columns = listOf(
            ExtraColumn("throttle", "%"),
            ExtraColumn("brake", "%"),
            ExtraColumn("steering_angle", "deg"),
            ExtraColumn("rpm", "rpm"),
            ExtraColumn("gear", ""),
            ExtraColumn("lap_dist", "m"),
            ExtraColumn("lap", ""),
            ExtraColumn("on_pit_road", ""),
        )

        /**
         * One sample as an import point at [utcMicros], with [Columns] as its extras; its heading from
         * [previous], the sample before it in the same [segment], if any. Shared by the .ibt import
         * and the live recording (FBBD-493), so both store the same channels.
         */
        fun pointOf(s: IracingSample, utcMicros: Long, previous: IracingSample?, segment: Int) = ImportPoint(
            utcMicros = utcMicros,
            lat = s.lat,
            lon = s.lon,
            speedKmh = s.speedMs * KmhPerMs,
            // From the positions, not YawNorth, whose sign convention is not confirmed yet.
            headingDeg = previous?.let { bearingDeg(it.lat, it.lon, s.lat, s.lon) } ?: Double.NaN,
            altM = s.alt,
            accelForwardG = s.longAccel / StandardGravity,
            accelLateralG = s.latAccel / StandardGravity,
            extras = doubleArrayOf(
                s.throttle * Percent,
                s.brake * Percent,
                Math.toDegrees(s.steeringRad),
                s.rpm,
                s.gear,
                s.lapDist,
                s.lap,
                if (s.onPitRoad) 1.0 else 0.0,
            ),
            segment = segment,
        )

        /** Initial bearing from one point to the next, degrees clockwise from north. */
        fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            if (lat1 == lat2 && lon1 == lon2) return Double.NaN
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dl = Math.toRadians(lon2 - lon1)
            val y = sin(dl) * cos(p2)
            val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
            return (Math.toDegrees(atan2(y, x)) + FullTurn) % FullTurn
        }

        private const val FullTurn = 360.0
    }
}
