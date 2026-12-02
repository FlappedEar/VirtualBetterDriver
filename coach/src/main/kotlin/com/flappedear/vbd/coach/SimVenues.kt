package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.LapCollector
import com.flappedear.betterdriver.coach.savedTrackId
import com.flappedear.betterdriver.coach.toCoachFix
import com.flappedear.betterdriver.recorder.store.SessionState
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.live.LapKind
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.venue.VenuePackage
import com.flappedear.betterdriver.timing.venue.VenueSource
import com.flappedear.betterdriver.timing.venue.VenueSourceKind
import com.flappedear.betterdriver.timing.venue.VenueStore
import com.flappedear.betterdriver.timing.venue.isVenueId
import com.flappedear.betterdriver.timing.venue.map.venueFromLaps
import com.flappedear.betterdriver.timing.venue.map.venueFromTrace
import com.flappedear.vbd.coach.imagery.MapKeyStore
import com.flappedear.vbd.coach.imagery.MapTilerTiles
import com.flappedear.vbd.coach.imagery.SatelliteMap
import com.flappedear.vbd.coach.imagery.SatelliteTiles
import com.flappedear.vbd.coach.imagery.TileId
import java.io.File

/**
 * The venue maps the model line works on in the sim (FBBD-521). iRacing's telemetry has no track
 * edges, so a layout's map is made from every lap driven there, by every car ([venueFromLaps]): the
 * edges are the widest the car has been seen to drive. Laps share one frame at a layout, the
 * track's kept path (FBBD-499), whose places are the .ibt's latitudes and longitudes.
 *
 * With satellite [tiles] (the driver's MapTiler key, FBBD-529) the edges are read from the images
 * of the place along the fastest lap instead ([venueFromTrace]), as the phone reads them from the
 * orthophoto, and kept only when the laps driven fit them ([SatelliteMap.fit]): iRacing's positions
 * and the images may be placed apart. Tiles not yet on this PC are fetched off the drive
 * ([LayoutMap.missing]) and used from the next drive on.
 *
 * Each layout has a folder of its own ([dir]), so the coach finds that layout's map and never the
 * map of another layout at the same place. The map is made again when the store's sessions are not
 * those it was made from: each drive, replay or import can widen it.
 */
class SimVenues(
    private val store: SimStore,
    private val tiles: SatelliteTiles? = MapKeyStore(File(store.dir, MapKeyStore.FileName)).load()
        ?.let { MapTilerTiles(it, File(File(store.coachDir, "imagery"), "maptiler-satellite")) },
) {
    /**
     * A layout's map: the [venue] the model line uses (null: none), what its edges are from
     * ([edges], for the log), and the satellite tiles it still needs ([missing]).
     */
    class LayoutMap(val venue: VenuePackage?, val edges: String, val missing: Set<TileId> = emptySet())

    /** The venue folder of layout [layoutId] (SimTracks.id), as the coach's CoachFolders.venues. */
    fun dir(layoutId: String) = File(File(store.coachDir, "venues"), layoutId)

    /**
     * The map of layout [layoutId], where [track] (the car's own at the layout) is: the one kept, or
     * made again from the laps of the layout's sessions when sessions were added or deleted since, and kept. Null when the
     * layout has too few whole laps; a kept map that is out of date is then removed, never used.
     * Reads whole sessions: off the drive's thread.
     */
    @Suppress("LongMethod", "ReturnCount") // One making, kept or not.
    fun refresh(layoutId: String, track: Track, nowUtcMillis: Long): LayoutMap {
        val folder = dir(layoutId)
        val venues = VenueStore(folder.path)
        val kept = runCatching { venues.all().singleOrNull() }.getOrNull()
        val tracks = store.tracks.all().filter { it.id == layoutId || it.id.startsWith("$layoutId-") }
        val ids = tracks.map { it.id }.toSet()
        val sessions = store.sessions.list().filter { it.state != SessionState.RECORDING }
        // The sessions the map was made from, by id: a replay or import keeps its own old start time,
        // so times cannot tell a session added since (Codex review of #22); a session deleted counts too.
        val seenFile = File(folder, SeenFile)
        val seen = sessions.map { it.id }.sorted().joinToString("\n")
        val same = runCatching { seenFile.readText() }.getOrNull() == seen
        // A map made before the images could be read is made again once they can.
        val edgesFile = File(folder, EdgesFile)
        val settled = tiles == null || edgesFile.isFile
        val keptEdges = runCatching { edgesFile.readText() }.getOrNull() ?: "driven"
        if (same && settled && kept != null) return LayoutMap(kept, keptEdges)
        if (same && settled && kept == null && seenFile.isFile) return LayoutMap(null, TooFew)
        val origin = track.startFinish?.left ?: return LayoutMap(null, "no start line")
        val frame = LocalFrame(origin)
        val laps = ArrayList<Pair<Long, List<Xy>>>()
        for (s in sessions) {
            val data = runCatching { store.sessions.read(s.id) }.getOrNull() ?: continue
            val at = tracks.firstOrNull { it.id == data.savedTrackId() } ?: continue
            if (at.id !in ids) continue
            val collector = LapCollector(at)
            for (set in data.sampleSets) {
                val fix = set.toCoachFix() ?: continue
                collector.update(fix)
                for (lap in collector.finished) {
                    if (lap.lap.kind != LapKind.Timed || lap.lap.gnssGap) continue
                    val points = lap.trace.points.map { collector.frame.toGeo(it).let { g -> frame.toXy(g) } }
                    laps += lap.lap.timeMicros to points
                }
            }
        }
        val fastest = laps.minByOrNull { it.first }?.second
        val source = VenueSource(
            VenueSourceKind.Driven, Provider, materialDate = null, fetchedUtcMillis = nowUtcMillis,
            resolutionMeters = ResolutionMeters, accuracyMeters = AccuracyMeters,
        )
        val driven = fastest?.let {
            venueFromLaps(idOf(layoutId), track.name, origin, it, laps.map { l -> l.second }, source)
        }
        var made = driven
        var edges = if (driven == null) TooFew else "driven"
        var missing = emptySet<TileId>()
        val t = tiles
        if (driven != null && fastest != null && t != null) {
            missing = SatelliteMap.tilesFor(origin, fastest, t).filter { t.cached(it) == null }.toSet()
            if (missing.isEmpty()) {
                val image = imageVenue(layoutId, track, origin, fastest, t, nowUtcMillis)
                val fit = image?.let { SatelliteMap.fit(it, laps.map { l -> l.second }) }
                if (image != null && fit != null && fit.good) {
                    made = image
                    edges = "image $fit"
                } else {
                    edges = "driven (image ${fit ?: "not readable"})"
                }
            } else {
                edges = "driven (images pending: ${missing.size} tiles)"
            }
        }
        folder.listFiles()?.forEach { it.delete() }
        if (made != null) venues.save(made)
        folder.mkdirs()
        seenFile.writeText(seen)
        if (t != null && missing.isEmpty()) edgesFile.writeText(edges)
        return LayoutMap(made, edges, missing)
    }

    /** Fetches [missing] tiles, one after another; the first that cannot be had stops it. */
    fun fetch(missing: Set<TileId>): Int {
        val t = tiles ?: return 0
        var got = 0
        for (id in missing) {
            t.fetch(id)
            got++
        }
        return got
    }

    /** The venue of [fastest] with its edges read from the satellite images; null when they cannot be read. */
    @Suppress("LongParameterList") // The layout, its place and lap, the images.
    private fun imageVenue(
        layoutId: String,
        track: Track,
        origin: GeoPoint,
        fastest: List<Xy>,
        t: SatelliteTiles,
        nowUtcMillis: Long,
    ): VenuePackage? {
        val raster = SatelliteMap.raster(origin, fastest, t) ?: return null
        val source = VenueSource(
            VenueSourceKind.Orthophoto, t.provider, materialDate = null, fetchedUtcMillis = nowUtcMillis,
            resolutionMeters = raster.metersPerPixel, accuracyMeters = AccuracyMeters,
        )
        return venueFromTrace(idOf(layoutId), track.name, origin, raster, fastest, source)
    }

    private fun idOf(layoutId: String) = "sim-$layoutId".takeIf(::isVenueId) ?: "sim-${layoutId.hashCode().toUInt()}"

    private companion object {
        const val Provider = "driven laps (VirtualBetterDriver)"

        /** The ids of the sessions the map was last made from, one a line. */
        const val SeenFile = "sessions.seen"

        /** What the kept map's edges are from, once images could be tried: for the log. */
        const val EdgesFile = "edges.txt"

        const val TooFew = "too few whole laps at the layout"

        /** The stations of the map: [venueFromLaps]' default spacing. */
        const val ResolutionMeters = 2.0

        /**
         * How far a lap's place across the track may be off, assumed: worked-out positions are drawn to
         * the track's kept path; nothing here has measured it on a real .ibt yet.
         */
        const val AccuracyMeters = 1.0
    }
}
