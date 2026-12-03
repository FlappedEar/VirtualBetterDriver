package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import java.io.File
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where a sim track's worked-out positions ([DeadReckoning]) lie on the real place (FBBD-536). Live
 * positions keep the track's shape, but iRacing's yaw is measured in the track's own frame and the
 * start/finish line is put at the track's anchor (TrackLatitude, TrackLongitude), so the whole track
 * is turned and moved against the map: at the Hungaroring some 35° and a few hundred metres west.
 * VirtualBetterDriver keeps its sessions in that frame (one shape per track id); a VBO file, read by
 * other programs over satellite images, is written placed: each point turned by [rotationRad]
 * (anticlockwise) about [anchor] and moved [east], [north] metres.
 *
 * The turn is known for every track from its TrackNorthOffset ([fromNorth]; measured at the
 * Hungaroring, Silverstone and the Red Bull Ring, all within 0.2°); how far to move it only from an
 * .ibt file of the same track, which has iRacing's real Lat/Lon ([fit]): without one the start/finish
 * line stays at the anchor, up to some 150 m from where it is.
 */
data class TrackPlacement(
    val anchor: GeoPoint,
    val rotationRad: Double,
    val east: Double,
    val north: Double,
    /** How far the track's kept path lay from the real positions once placed, root mean square. */
    val rmsMeters: Double = Double.NaN,
    /** Where it was measured from, for the log. */
    val source: String = "",
    /**
     * Where [anchor] really is, when the track's frame was put somewhere else (FBBD-538): Assetto Corsa's
     * world, with no GPS, is laid out around a fixed place, hundreds of kilometres from the real track,
     * so a placed point is written in metres around this point instead, not moved by an offset that far.
     */
    val at: GeoPoint? = null,
) {
    private val frame = LocalFrame(anchor)
    private val out = at?.let(::LocalFrame) ?: frame
    private val c = cos(rotationRad)
    private val s = sin(rotationRad)

    /** Moved as well as turned: measured from real positions, not only turned by the track's north. */
    val measured: Boolean get() = source != NorthSource

    /** A point of the worked-out frame, in metres around [anchor], placed. */
    fun place(p: Xy) = Xy(p.x * c - p.y * s + east, p.x * s + p.y * c + north)

    /** A worked-out position, placed. */
    fun place(lat: Double, lon: Double): GeoPoint = out.toGeo(place(frame.toXy(lat, lon)))

    /** A heading, degrees clockwise from north, placed: turned against the rotation. */
    fun heading(deg: Double): Double = ((deg - Math.toDegrees(rotationRad)) % FullTurn + FullTurn) % FullTurn

    fun write(file: File) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(
            String.format(
                Locale.ROOT, "anchor %.9f %.9f\nrotation %.9f\noffset %.4f %.4f\nrms %.3f\nsource %s\n",
                anchor.lat, anchor.lon, rotationRad, east, north, rmsMeters, source.replace('\n', ' '),
            ) + (at?.let { String.format(Locale.ROOT, "at %.9f %.9f\n", it.lat, it.lon) } ?: ""),
        )
        file.delete()
        check(tmp.renameTo(file)) { "cannot write ${file.path}" }
    }

    companion object {
        private const val FullTurn = 360.0

        /** [source] of a placement that is only turned, by the track's north ([fromNorth]). */
        const val NorthSource = "TrackNorthOffset"

        /**
         * Turned by the track's [northOffsetRad] (iRacing's TrackNorthOffset) about [anchor], not moved:
         * the worked-out frame's east lies a quarter turn less than that clockwise of north.
         */
        fun fromNorth(anchor: GeoPoint, northOffsetRad: Double) =
            TrackPlacement(anchor, Math.PI / 2 - northOffsetRad, 0.0, 0.0, source = NorthSource)

        fun read(file: File): TrackPlacement? = runCatching {
            if (!file.isFile) return null
            val v = file.readLines().filter { it.isNotBlank() }.associate { line ->
                line.substringBefore(' ') to line.substringAfter(' ', "")
            }
            fun numbers(key: String) = v.getValue(key).trim().split(' ').map(String::toDouble)
            val (lat, lon) = numbers("anchor")
            val (east, north) = numbers("offset")
            TrackPlacement(
                GeoPoint(lat, lon), numbers("rotation").single(), east, north,
                v["rms"]?.trim()?.toDoubleOrNull() ?: Double.NaN, v["source"].orEmpty(),
                v["at"]?.let { numbers("at").let { (la, lo) -> GeoPoint(la, lo) } },
            )
        }.getOrNull()

        /**
         * The placement that puts [path] (worked-out, metres around [anchor]) on [real] (lap distance,
         * real position) best: turned and moved, never mirrored or scaled, matched by lap distance.
         * Null when they share too little of the lap: matched in fewer than [MinCoveredBins] of the lap's
         * [CoverageBins] parts, since a short piece fits a turn that a different line through it makes.
         */
        fun fit(anchor: GeoPoint, path: TrackPath, real: List<Pair<Double, GeoPoint>>, source: String = ""): TrackPlacement? {
            val frame = LocalFrame(anchor)
            val sorted = real.filter { it.first.isFinite() }.sortedBy { it.first }
            if (sorted.size < MinPoints) return null
            val dists = DoubleArray(sorted.size) { sorted[it].first }
            val xy = sorted.map { frame.toXy(it.second) }
            val length = path.dists.last()
            if (!(length > 0)) return null
            val covered = BooleanArray(CoverageBins)
            val a = ArrayList<Xy>()
            val b = ArrayList<Xy>()
            for (i in path.dists.indices) {
                val d = path.dists[i]
                val at = at(dists, xy, d) ?: continue
                a += path.points[i]
                covered[(d / length * CoverageBins).toInt().coerceIn(0, CoverageBins - 1)] = true
                b += at
            }
            if (a.size < MinPoints || covered.count { it } < MinCoveredBins) return null
            val ca = centroid(a)
            val cb = centroid(b)
            var dot = 0.0
            var cross = 0.0
            for (i in a.indices) {
                val p = a[i] - ca
                val q = b[i] - cb
                dot += p.dot(q)
                cross += p.cross(q)
            }
            val angle = atan2(cross, dot)
            val c = cos(angle)
            val s = sin(angle)
            val turned = Xy(ca.x * c - ca.y * s, ca.x * s + ca.y * c)
            val move = cb - turned
            val placement = TrackPlacement(anchor, angle, move.x, move.y, source = source)
            val rms = sqrt(a.indices.sumOf { i -> (placement.place(a[i]) - b[i]).let { it.dot(it) } } / a.size)
            return placement.copy(rmsMeters = rms)
        }

        /** The real position at lap distance [d], between the two nearest, or null past either end or across a gap. */
        private fun at(dists: DoubleArray, xy: List<Xy>, d: Double): Xy? {
            val i = dists.binarySearch(d).let { if (it >= 0) return xy[it] else -it - 1 }
            if (i <= 0 || i >= dists.size) return null
            val span = dists[i] - dists[i - 1]
            if (span <= 0 || span > MaxGapMeters) return null
            val f = (d - dists[i - 1]) / span
            return xy[i - 1] + (xy[i] - xy[i - 1]) * f
        }

        private fun centroid(p: List<Xy>) = Xy(p.sumOf { it.x } / p.size, p.sumOf { it.y } / p.size)

        private const val MinPoints = 20

        /** The lap in this many parts by distance, of which at least [MinCoveredBins] must be matched. */
        const val CoverageBins = 20
        const val MinCoveredBins = 18
        private const val MaxGapMeters = 20.0
    }
}
