package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.vbd.iracing.IbtFile
import com.flappedear.vbd.iracing.SessionFacts

/**
 * A track's [TrackPlacement] measured from an .ibt file of it (FBBD-536): the file's real Lat/Lon by
 * lap distance against the track's kept [TrackPath], driven in the same frame live positions use.
 */
object IbtPlacement {
    /** Placed further from the real positions than this, root mean square, the measure is not used. */
    const val MaxRmsMeters = 15.0

    /**
     * The placement of [path], the kept path of [ibt]'s track, or null when the file has no positions,
     * too few of the lap, or fits badly ([MaxRmsMeters]).
     */
    fun measure(ibt: IbtFile, path: TrackPath, name: String): TrackPlacement? {
        val facts = SessionFacts.of(ibt.sessionInfo)
        val reader = IracingSampleReader(ibt.variables)
        if (!reader.hasPositions) return null
        val real = ArrayList<Pair<Double, GeoPoint>>()
        var i = 0
        for (row in ibt.rows()) {
            if (i++ % Every != 0) continue
            val s = reader.read(row)
            if (s.onTrack && !s.onPitRoad && s.hasPosition && s.lapDist.isFinite() && s.lapDist >= 0) {
                real += s.lapDist to GeoPoint(s.lat, s.lon)
            }
        }
        val placement = TrackPlacement.fit(anchorOf(facts) ?: return null, path, real, source = name) ?: return null
        return placement.takeIf { it.rmsMeters <= MaxRmsMeters }
    }

    /** The anchor live positions are worked out around: the track's own place from the session info. */
    fun anchorOf(facts: SessionFacts): GeoPoint? {
        val lat = facts.trackLatitude ?: return null
        val lon = facts.trackLongitude ?: return null
        return GeoPoint(lat, lon)
    }

    /** One row in this many: 60 Hz rows a few centimetres apart are more than a fit needs. */
    private const val Every = 6
}

/**
 * Keeps each track's [TrackPlacement] (FBBD-536) in [paths]: turned by its north as soon as a drive
 * there says it ([turned]), and measured from an .ibt file of it in [telemetryDir] once its path is
 * kept ([measure]). A measured placement is never replaced.
 */
object TrackPlacements {
    /** iRacing's own folder of .ibt files. */
    val DefaultTelemetryDir = java.io.File(java.io.File(java.io.File(System.getProperty("user.home"), "Documents"), "iRacing"), "telemetry")

    /** Keeps the turn of [facts]' track by its north when nothing better is kept. */
    fun turned(paths: TrackPaths, facts: SessionFacts) {
        val id = SimTracks.id(facts)
        if (paths.placement(id) != null) return
        val anchor = IbtPlacement.anchorOf(facts) ?: return
        val north = facts.trackNorthOffset ?: return
        runCatching { paths.keepPlacement(id, TrackPlacement.fromNorth(anchor, north)) }
    }

    /**
     * Measures the placement of every track with a kept path from the .ibt files in [telemetryDir]
     * (only [layouts], when given) that has no measured one; returns a line for each file read.
     */
    fun measure(paths: TrackPaths, telemetryDir: java.io.File = DefaultTelemetryDir, layouts: Set<String>? = null): List<String> {
        val files = telemetryDir.listFiles { f -> f.isFile && f.name.endsWith(".ibt", ignoreCase = true) }
            ?.sortedByDescending { it.length() } ?: return emptyList()
        val out = ArrayList<String>()
        for (f in files) {
            val line = runCatching {
                com.flappedear.vbd.iracing.IbtFile.open(f.toPath()).use { ibt ->
                    val facts = SessionFacts.of(ibt.sessionInfo)
                    val id = SimTracks.id(facts)
                    when {
                        layouts != null && id !in layouts -> null
                        paths.placement(id)?.measured == true -> null
                        else -> {
                            turned(paths, facts)
                            val path = paths.load(id)
                            val p = path?.let { IbtPlacement.measure(ibt, it, f.name) }
                            if (p != null) paths.keepPlacement(id, p)
                            "$id ${f.name}: " + when {
                                path == null -> "no kept path yet"
                                p == null -> "does not fit the kept path"
                                else -> String.format(
                                    java.util.Locale.ROOT, "placed: turned %.2f deg, moved %.1f m E %.1f m N, %.2f m rms",
                                    Math.toDegrees(p.rotationRad), p.east, p.north, p.rmsMeters,
                                )
                            }
                        }
                    }
                }
            }.getOrElse { "${f.name}: not read: ${it.message}" }
            line?.let(out::add)
        }
        return out
    }
}
