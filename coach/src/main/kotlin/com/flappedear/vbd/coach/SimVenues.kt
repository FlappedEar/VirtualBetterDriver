package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.LapCollector
import com.flappedear.betterdriver.coach.savedTrackId
import com.flappedear.betterdriver.coach.toCoachFix
import com.flappedear.betterdriver.recorder.store.SessionState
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
import java.io.File

/**
 * The venue maps the model line works on in the sim (FBBD-521). iRacing's telemetry has no track
 * edges and its tracks are outside the national orthophoto, so a layout's map is made from every
 * lap driven there, by every car ([venueFromLaps]): the edges are the widest the car has been seen
 * to drive. Laps share one frame at a layout, the track's kept path (FBBD-499).
 *
 * Each layout has a folder of its own ([dir]), so the coach finds that layout's map and never the
 * map of another layout at the same place. The map is made again when the store's sessions are not
 * those it was made from: each drive, replay or import can widen it.
 */
class SimVenues(private val store: SimStore) {
    /** The venue folder of layout [layoutId] (SimTracks.id), as the coach's CoachFolders.venues. */
    fun dir(layoutId: String) = File(File(store.coachDir, "venues"), layoutId)

    /**
     * The map of layout [layoutId], where [track] (the car's own at the layout) is: the one kept, or
     * made again from the laps of the layout's sessions when sessions were added or deleted since, and kept. Null when the
     * layout has too few whole laps; a kept map that is out of date is then removed, never used.
     * Reads whole sessions: off the drive's thread.
     */
    fun refresh(layoutId: String, track: Track, nowUtcMillis: Long): VenuePackage? {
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
        if (same && kept != null) return kept
        if (same && kept == null && seenFile.isFile) return null
        val origin = track.startFinish?.left ?: return null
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
        val made = fastest?.let {
            venueFromLaps(idOf(layoutId), track.name, origin, it, laps.map { l -> l.second }, source)
        }
        folder.listFiles()?.forEach { it.delete() }
        if (made != null) venues.save(made)
        folder.mkdirs()
        seenFile.writeText(seen)
        return made
    }

    private fun idOf(layoutId: String) = "sim-$layoutId".takeIf(::isVenueId) ?: "sim-${layoutId.hashCode().toUInt()}"

    private companion object {
        const val Provider = "driven laps (VirtualBetterDriver)"

        /** The ids of the sessions the map was last made from, one a line. */
        const val SeenFile = "sessions.seen"

        /** The stations of the map: [venueFromLaps]' default spacing. */
        const val ResolutionMeters = 2.0

        /**
         * How far a lap's place across the track may be off, assumed: worked-out positions are drawn to
         * the track's kept path; nothing here has measured it on a real .ibt yet.
         */
        const val AccuracyMeters = 1.0
    }
}
