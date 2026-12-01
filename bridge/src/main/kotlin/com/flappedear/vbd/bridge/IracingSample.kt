package com.flappedear.vbd.bridge

import com.flappedear.vbd.iracing.Row
import com.flappedear.vbd.iracing.Variables

/**
 * One tick of iRacing telemetry in the values the bridge uses (FBBD-492). Values the data lacks are NaN.
 * Units are iRacing's: s, deg, m, m/s, 0..1 pedals, rad, rev/min, m/s² including gravity.
 */
data class IracingSample(
    val sessionTime: Double,
    val lat: Double,
    val lon: Double,
    val alt: Double,
    val speedMs: Double,
    val throttle: Double,
    val brake: Double,
    val steeringRad: Double,
    val rpm: Double,
    val gear: Double,
    val lap: Double,
    val lapDist: Double,
    val longAccel: Double,
    val latAccel: Double,
    val onTrack: Boolean,
    val onPitRoad: Boolean,
    /** Heading in the track's frame, rad (FBBD-496: live positions are worked out from it). */
    val yaw: Double = Double.NaN,
    /** Velocity along and across the car, m/s. */
    val velocityX: Double = Double.NaN,
    val velocityY: Double = Double.NaN,
) {
    /** A usable position: both values present and not 0, 0 (no position yet). */
    val hasPosition: Boolean get() = lat.isFinite() && lon.isFinite() && !(lat == 0.0 && lon == 0.0)
}

/** Reads [IracingSample]s from rows that share one set of [variables]. */
class IracingSampleReader(variables: Variables) {
    private val sessionTime = variables["SessionTime"]
    private val lat = variables["Lat"]
    private val lon = variables["Lon"]
    private val alt = variables["Alt"]
    private val speed = variables["Speed"]
    private val throttle = variables["Throttle"]
    private val brake = variables["Brake"]
    private val steering = variables["SteeringWheelAngle"]
    private val rpm = variables["RPM"]
    private val gear = variables["Gear"]
    private val lap = variables["Lap"]
    private val lapDist = variables["LapDist"]
    private val longAccel = variables["LongAccel"]
    private val latAccel = variables["LatAccel"]
    private val isOnTrack = variables["IsOnTrack"]
    private val onPitRoad = variables["OnPitRoad"]
    private val yaw = variables["Yaw"]
    private val velocityX = variables["VelocityX"]
    private val velocityY = variables["VelocityY"]

    /** The data has positions to make a session from. */
    val hasPositions: Boolean = lat != null && lon != null

    /** Positions can be worked out instead ([DeadReckoning]): iRacing's live data has no Lat/Lon. */
    val canDeadReckon: Boolean = yaw != null && speed != null && lapDist != null && sessionTime != null

    fun read(row: Row) = IracingSample(
        sessionTime = row.doubleOrNaN(sessionTime),
        lat = row.doubleOrNaN(lat),
        lon = row.doubleOrNaN(lon),
        alt = row.doubleOrNaN(alt),
        speedMs = row.doubleOrNaN(speed),
        throttle = row.doubleOrNaN(throttle),
        brake = row.doubleOrNaN(brake),
        steeringRad = row.doubleOrNaN(steering),
        rpm = row.doubleOrNaN(rpm),
        gear = row.doubleOrNaN(gear),
        lap = row.doubleOrNaN(lap),
        lapDist = row.doubleOrNaN(lapDist),
        longAccel = row.doubleOrNaN(longAccel),
        latAccel = row.doubleOrNaN(latAccel),
        // Without the flag (an old file), every row counts as driving.
        onTrack = isOnTrack == null || row.double(isOnTrack) != 0.0,
        onPitRoad = onPitRoad != null && row.double(onPitRoad) != 0.0,
        yaw = row.doubleOrNaN(yaw),
        velocityX = row.doubleOrNaN(velocityX),
        velocityY = row.doubleOrNaN(velocityY),
    )
}
