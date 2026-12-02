package com.flappedear.vbd.coach

import com.flappedear.betterdriver.analysis.recorded.vboAccelerationsOrNone
import com.flappedear.betterdriver.recorder.vbo.VboExporter
import com.flappedear.vbd.bridge.VboFile
import java.io.File

/**
 * A kept sim session as a VBO file BetterDriver imports (FBBD-506), written as the Android app exports a
 * session ([VboExporter], with the accelerations it adds), so a live drive goes to the phone as it is.
 */
object SessionExport {
    /** Writes session [id] of [store] to [out]; returns the rows written. */
    fun vbo(store: SimStore, id: String, out: File): VboExporter.Written {
        val data = store.sessions.read(store.sessions.dir(id), samples = true)
        val part = File(out.parentFile, out.name + ".part")
        try {
            val written = part.outputStream().buffered().use { VboExporter.export(data, it, derived = vboAccelerationsOrNone(data)) }
            val sats = File(out.parentFile, out.name + ".sats")
            try {
                withSatellites(part, sats)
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
    internal fun withSatellites(from: File, to: File) {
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
                    }
                }
            }
        }
    }

    /** A file name for session [id] at [track]: "Silverstone GP 20261201-1530.vbo", without characters Windows refuses. */
    fun fileName(track: String?, id: String): String {
        val name = listOfNotNull(track?.takeIf { it.isNotBlank() }, id.take(IdStamp)).joinToString(" ")
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "-").trim() + ".vbo"
    }

    private const val IdStamp = 15
}
