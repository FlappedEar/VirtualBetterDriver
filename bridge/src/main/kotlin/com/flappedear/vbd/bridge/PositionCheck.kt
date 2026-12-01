package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How well [DeadReckoning] follows the real path (FBBD-496), on data that has both: an .ibt file's
 * Lat/Lon. Each [DeadReckoning.Heading] is tried; its positions are turned and moved onto the real
 * ones as well as they fit (no mirroring), and what is left is the error. The right way of reading
 * iRacing's yaw leaves a few metres; a wrong one draws the track mirrored and leaves hundreds.
 */
object PositionCheck {
    data class Result(
        val heading: DeadReckoning.Heading,
        val points: Int,
        val rmsMeters: Double,
        val maxMeters: Double,
        /** Half the points are closer than this, and 95 in 100 closer than [p95Meters]. */
        val medianMeters: Double = Double.NaN,
        val p95Meters: Double = Double.NaN,
        /** The session time of the worst point, to find what happened there. */
        val worstAtSeconds: Double = Double.NaN,
    )

    fun run(samples: Sequence<IracingSample>, anchor: GeoPoint): List<Result> {
        val list = samples.toList()
        return DeadReckoning.Heading.entries.map { heading -> check(list, anchor, heading) }.sortedBy { it.rmsMeters }
    }

    private fun check(samples: List<IracingSample>, anchor: GeoPoint, heading: DeadReckoning.Heading): Result {
        val frame = LocalFrame(anchor)
        val dr = DeadReckoning(anchor, heading)
        val real = ArrayList<Xy>()
        val worked = ArrayList<Xy>()
        val times = ArrayList<Double>()
        for (s in samples) {
            val placed = dr.place(s)
            if (s.hasPosition && placed.hasPosition) {
                real += frame.toXy(s.lat, s.lon)
                worked += frame.toXy(placed.lat, placed.lon)
                times += s.sessionTime
            }
        }
        if (real.isEmpty()) return Result(heading, 0, Double.NaN, Double.NaN)
        val errors = fitErrors(real, worked)
        val sorted = errors.sorted()
        return Result(
            heading, real.size, sqrt(errors.sumOf { it * it } / errors.size), sorted.last(),
            medianMeters = sorted[sorted.size / 2],
            p95Meters = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)],
            worstAtSeconds = times[errors.indexOf(sorted.last())],
        )
    }

    /** The distances left between [a] and [b] after [b] is turned and moved to fit [a] best. */
    internal fun fitErrors(a: List<Xy>, b: List<Xy>): List<Double> {
        val ca = centroid(a)
        val cb = centroid(b)
        var dot = 0.0
        var cross = 0.0
        for (i in a.indices) {
            val p = a[i] - ca
            val q = b[i] - cb
            dot += q.dot(p)
            cross += q.cross(p)
        }
        val angle = atan2(cross, dot)
        val c = cos(angle)
        val s = sin(angle)
        return a.indices.map { i ->
            val q = b[i] - cb
            val turned = Xy(q.x * c - q.y * s, q.x * s + q.y * c)
            (a[i] - ca - turned).length()
        }
    }

    private fun centroid(points: List<Xy>): Xy {
        var x = 0.0
        var y = 0.0
        for (p in points) {
            x += p.x
            y += p.y
        }
        return Xy(x / points.size, y / points.size)
    }
}
