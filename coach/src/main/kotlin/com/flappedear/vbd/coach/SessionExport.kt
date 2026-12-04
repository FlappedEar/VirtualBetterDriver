package com.flappedear.vbd.coach

import com.flappedear.betterdriver.analysis.recorded.vboAccelerationsOrNone
import com.flappedear.betterdriver.coach.savedTrackId
import com.flappedear.betterdriver.recorder.ChannelValue
import com.flappedear.betterdriver.recorder.packedValues
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.recorder.vbo.VboExporter
import com.flappedear.vbd.bridge.SimTracks
import com.flappedear.vbd.bridge.TrackPlacement
import com.flappedear.vbd.bridge.VboFile
import java.io.File

/**
 * A kept sim session as a VBO file BetterDriver imports (FBBD-506), written as the Android app exports a
 * session ([VboExporter], with the accelerations it adds), so a live drive goes to the phone as it is.
 */
object SessionExport {
    /**
     * Writes session [id] of [store] to [out]; returns the rows written. Its positions are placed on the
     * real track when the track's placement is known (FBBD-536): the store keeps them as worked out.
     */
    fun vbo(store: SimStore, id: String, out: File): VboExporter.Written {
        val kept = store.sessions.read(store.sessions.dir(id), samples = true)
        val placement = kept.savedTrackId()?.let(SimTracks::layoutOf)?.let(store.paths::placement)
        val data = placement?.let { placed(kept, it) } ?: kept
        val part = File(out.parentFile, out.name + ".part")
        try {
            val written = part.outputStream().buffered().use { VboExporter.export(data, it, derived = vboAccelerationsOrNone(data)) }
            val sats = File(out.parentFile, out.name + ".sats")
            try {
                withSatellites(part, sats, listOfNotNull(placement?.let(VboFile::placementComment)))
                check(!out.exists() || out.delete()) { "cannot replace ${out.path}" }
                check(sats.renameTo(out)) { "cannot write ${out.path}" }
            } finally {
                sats.delete()
            }
            return written
        } finally {
            part.delete()
        }
    }

    /**
     * Copies VBO [from] to [to] with [VboFile.SimSatellites] in every data row that has none (FBBD-533), CRLF
     * kept. iRacing has no GPS, so a sim session has no satellite count and BetterDriver's export writes 000,
     * which Racelogic's format reads as no fix; the comments say the count written is not measured.
     */
    internal fun withSatellites(from: File, to: File, more: List<String> = emptyList()) {
        val sats = String.format(java.util.Locale.ROOT, "%03d", VboFile.SimSatellites)
        to.bufferedWriter(Charsets.UTF_8).use { w ->
            var section = ""
            from.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    var l = line
                    if (l.startsWith("[")) section = l.trim()
                    if (section == "[data]" && l.startsWith("000 ")) l = sats + l.substring(3)
                    w.write(l)
                    w.write("\r\n")
                    if (l.trim() == "[comments]") {
                        w.write(VboFile.SatellitesComment + "\r\n")
                        more.forEach { w.write(it + "\r\n") }
                    }
                }
            }
        }
    }

    /** The layout (SimTracks.id) session [id] of [store] was driven at, if known. */
    fun layoutOf(store: SimStore, id: String): String? = runCatching {
        store.sessions.read(store.sessions.dir(id), samples = false).savedTrackId()?.let(SimTracks::layoutOf)
    }.getOrNull()

    /**
     * [data] with its positions, headings and start/finish line placed by [placement] (FBBD-536); every
     * other value as it is.
     */
    fun placed(data: SessionData, placement: TrackPlacement): SessionData {
        val ids = data.channels.values.associate { it.name to it.id }
        val lat = ids[LatChannel] ?: return data
        val lon = ids[LonChannel] ?: return data
        val heading = ids[HeadingChannel]
        val sets = data.sampleSets.map { set ->
            var la = Double.NaN
            var lo = Double.NaN
            for (v in set.values) {
                if (v.channelId == lat) la = v.value else if (v.channelId == lon) lo = v.value
            }
            val p = if (la.isFinite() && lo.isFinite() && !(la == 0.0 && lo == 0.0)) placement.place(la, lo) else null
            if (p == null && set.values.none { it.channelId == heading }) return@map set
            set.copy(
                values = packedValues(
                    set.values.map { v ->
                        when {
                            p != null && v.channelId == lat -> ChannelValue(lat, p.lat)
                            p != null && v.channelId == lon -> ChannelValue(lon, p.lon)
                            v.channelId == heading && v.value.isFinite() -> ChannelValue(v.channelId, placement.heading(v.value))
                            else -> v
                        }
                    },
                ),
            )
        }
        val line = data.info.startFinish?.let { g ->
            val a = placement.place(g.lat1, g.lon1)
            val b = placement.place(g.lat2, g.lon2)
            g.copy(lat1 = a.lat, lon1 = a.lon, lat2 = b.lat, lon2 = b.lon)
        }
        return data.copy(info = data.info.copy(startFinish = line), sampleSets = sets)
    }

    private const val LatChannel = "gnss_lat"
    private const val LonChannel = "gnss_lon"
    private const val HeadingChannel = "gnss_heading"

    /**
     * The file name session [id] of [store] is written under, by the app at the end of a drive and by
     * `vbd export-vbo` alike, so a re-export replaces the file instead of adding one beside it: the name
     * of the track it was saved on (FBBD-539).
     */
    fun fileName(store: SimStore, id: String): String = fileName(trackName(store, id), id)

    /** The name of the track session [id] of [store] was saved on, if any. */
    fun trackName(store: SimStore, id: String): String? = runCatching {
        store.sessions.read(store.sessions.dir(id), samples = false).savedTrackId()?.let { store.tracks.get(it)?.name }
    }.getOrNull()

    /** A file name for session [id] at [track]: "Silverstone GP 20261201-1530.vbo", without characters Windows refuses. */
    fun fileName(track: String?, id: String): String {
        val name = listOfNotNull(track?.takeIf { it.isNotBlank() }, id.take(IdStamp)).joinToString(" ")
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "-").trim() + ".vbo"
    }

    private const val IdStamp = 15
}
