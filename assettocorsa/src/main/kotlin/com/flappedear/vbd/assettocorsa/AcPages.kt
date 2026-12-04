package com.flappedear.vbd.assettocorsa

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Assetto Corsa's shared memory pages (FBBD-535): three C structs, SPageFilePhysics, SPageFileGraphic and
 * SPageFileStatic from Kunos' SharedFileOut.h, packed to 4 bytes, little-endian, strings as UTF-16
 * wchar_t arrays. Only the fields the app uses are read; their offsets follow the field order of the
 * AC1 C# port mdjarv/assettocorsasharedmemory (Physics.cs, Graphics.cs, StaticInfo.cs, Pack = 4).
 *
 * ACC keeps these names and the same start of each page, but its graphics page differs after
 * normalizedCarPosition (it has every car's coordinates there), so ACC needs its own [AcLayout].
 */
data class AcLayout(
    val name: String,
    /** Shared memory names of the physics, graphics and static pages. */
    val physicsMap: String,
    val graphicsMap: String,
    val staticMap: String,
    /** Bytes read from each page: enough for every field below. */
    val physicsBytes: Int,
    val graphicsBytes: Int,
    val staticBytes: Int,
    /** graphics.carCoordinates (float[3]), and graphics.isInPitLane (int); -1: the page has none. */
    val carCoordinatesOffset: Int,
    val isInPitLaneOffset: Int,
) {
    companion object {
        /** Assetto Corsa (AC1, 1.16). */
        val AssettoCorsa = AcLayout(
            name = "Assetto Corsa",
            physicsMap = "Local\\acpmf_physics",
            graphicsMap = "Local\\acpmf_graphics",
            staticMap = "Local\\acpmf_static",
            physicsBytes = 220,
            graphicsBytes = 284,
            staticBytes = 554,
            carCoordinatesOffset = 252,
            isInPitLaneOffset = 276,
        )
    }
}

/** graphics.status. */
enum class AcStatus {
    Off, Replay, Live, Pause;

    companion object {
        fun of(code: Int): AcStatus = entries.getOrNull(code) ?: Off
    }
}

/** The physics page: the car as the physics sees it, written at the physics rate. */
data class AcPhysics(
    /** Grows with every physics step; unchanged while paused or when the game has gone. */
    val packetId: Int,
    /** Pedals, 0..1. */
    val gas: Double,
    val brake: Double,
    /** AC's gear: 0 reverse, 1 neutral, 2 first. */
    val gear: Int,
    val rpm: Double,
    /** The wheel as a share of the car's lock, positive to the right (about 0.5 in a hairpin; FBBD-535, FBBD-543). */
    val steerAngle: Double,
    val speedKmh: Double,
    /** accG[0]: across the car, g; negative in a right-hand corner (recorded at Silesia Ring). */
    val lateralG: Double,
    /** accG[2]: along the car, g. */
    val longitudinalG: Double,
    /** Heading (yaw), rad: atan2(velocity z, velocity x) - pi/2 when not sliding (recorded). */
    val heading: Double,
) {
    companion object {
        fun read(buf: ByteBuffer): AcPhysics {
            val b = buf.le()
            return AcPhysics(
                packetId = b.getInt(0),
                gas = b.getFloat(4).toDouble(),
                brake = b.getFloat(8).toDouble(),
                gear = b.getInt(16),
                rpm = b.getInt(20).toDouble(),
                steerAngle = b.getFloat(24).toDouble(),
                speedKmh = b.getFloat(28).toDouble(),
                lateralG = b.getFloat(44).toDouble(),
                longitudinalG = b.getFloat(52).toDouble(),
                heading = b.getFloat(208).toDouble(),
            )
        }
    }
}

/** The graphics page: the session as the screen shows it, written once a frame. */
data class AcGraphics(
    val packetId: Int,
    val status: AcStatus,
    /** AC_SESSION_TYPE: -1 unknown, 0 practice, 1 qualifying, 2 race, 3 hotlap, 4 time attack, 5 drift, 6 drag. */
    val session: Int,
    val completedLaps: Int,
    /** The lap running now, ms. */
    val currentLapMillis: Int,
    val isInPit: Boolean,
    /** Where the car is round the lap, 0..1 from the start/finish line. */
    val normalizedCarPosition: Double,
    /** The player's car in AC's world, metres: x and z across the ground, y up. NaN when the layout has none. */
    val x: Double,
    val y: Double,
    val z: Double,
    val isInPitLane: Boolean,
) {
    companion object {
        fun read(buf: ByteBuffer, layout: AcLayout = AcLayout.AssettoCorsa): AcGraphics {
            val b = buf.le()
            val c = layout.carCoordinatesOffset
            fun coord(i: Int) = if (c < 0) Double.NaN else b.getFloat(c + i * 4).toDouble()
            return AcGraphics(
                packetId = b.getInt(0),
                status = AcStatus.of(b.getInt(4)),
                session = b.getInt(8),
                completedLaps = b.getInt(132),
                currentLapMillis = b.getInt(140),
                isInPit = b.getInt(160) != 0,
                normalizedCarPosition = b.getFloat(248).toDouble(),
                x = coord(0),
                y = coord(1),
                z = coord(2),
                isInPitLane = layout.isInPitLaneOffset >= 0 && b.getInt(layout.isInPitLaneOffset) != 0,
            )
        }
    }
}

/** The static page: what does not change during a session. */
data class AcStatic(
    val smVersion: String,
    val acVersion: String,
    /** The car's folder name, e.g. "ks_mazda_mx5_cup". */
    val carModel: String,
    /** The track's folder name, e.g. "ks_brands_hatch". */
    val track: String,
    /** The layout's folder name, e.g. "indy"; empty for a track with one layout. */
    val trackConfiguration: String,
    /** The length of the track's AI spline, metres: normalizedCarPosition times this is the lap distance. */
    val trackSplineLength: Double,
) {
    companion object {
        fun read(buf: ByteBuffer): AcStatic {
            val b = buf.le()
            return AcStatic(
                smVersion = b.wideString(0, ShortString),
                acVersion = b.wideString(30, ShortString),
                carModel = b.wideString(68, LongString),
                track = b.wideString(134, LongString),
                trackSplineLength = b.getFloat(520).toDouble(),
                // wchar_t[15] in the C# port; read no further, whatever follows.
                trackConfiguration = b.wideString(524, ShortString),
            )
        }

        private const val ShortString = 15
        private const val LongString = 33
    }
}

internal fun ByteBuffer.le(): ByteBuffer = duplicate().order(ByteOrder.LITTLE_ENDIAN)

/** A NUL-terminated UTF-16LE string of at most [chars] characters at [offset]. */
internal fun ByteBuffer.wideString(offset: Int, chars: Int): String {
    val sb = StringBuilder()
    for (i in 0 until chars) {
        val c = getChar(offset + i * 2)
        if (c == '\u0000') break
        sb.append(c)
    }
    return sb.toString().trim()
}
