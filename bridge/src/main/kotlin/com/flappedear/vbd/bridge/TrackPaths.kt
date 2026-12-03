package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.Xy
import java.io.File

/**
 * A track's path for [DeadReckoning] (FBBD-499): positions in metres around the track's anchor, by lap
 * distance, from the first whole lap driven there. Kept between sessions, so a later drive at the same
 * track has positions from its first metre instead of after a whole lap.
 */
class TrackPath(val dists: DoubleArray, val points: List<Xy>) {
    init {
        require(dists.size == points.size && dists.size >= 2) { "a path needs matching points" }
    }
}

/** [TrackPath]s on disk, one text file per track id: "lapDist x y" per line. */
class TrackPaths(private val dir: File) {
    fun load(trackId: String): TrackPath? = runCatching {
        val file = fileOf(trackId)
        if (!file.isFile) return null
        val rows = file.readLines().filter { it.isNotBlank() }.map { line ->
            val (d, x, y) = line.trim().split(' ').map(String::toDouble)
            d to Xy(x, y)
        }
        TrackPath(rows.map { it.first }.toDoubleArray(), rows.map { it.second })
    }.getOrNull()

    fun save(trackId: String, path: TrackPath) {
        dir.mkdirs()
        val tmp = File(dir, "$trackId.path.tmp")
        tmp.writeText(
            buildString {
                for (i in path.dists.indices) append("${path.dists[i]} ${path.points[i].x} ${path.points[i].y}\n")
            },
        )
        val target = fileOf(trackId)
        target.delete()
        tmp.renameTo(target)
    }

    /**
     * Where the track's worked-out positions lie on the real place (FBBD-536), if known: measured and
     * kept here, else known for an Assetto Corsa layout ([AcPlaces], FBBD-538).
     */
    fun placement(trackId: String): TrackPlacement? = TrackPlacement.read(placementFile(trackId)) ?: AcPlaces.of(trackId)

    fun keepPlacement(trackId: String, placement: TrackPlacement) = placement.write(placementFile(trackId))

    private fun fileOf(trackId: String) = File(dir, "$trackId.path")

    private fun placementFile(trackId: String) = File(dir, "$trackId.place")
}
