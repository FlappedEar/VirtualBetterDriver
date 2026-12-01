package com.flappedear.vbd.coach

import com.flappedear.betterdriver.analysis.recorded.vboAccelerationsOrNone
import com.flappedear.betterdriver.recorder.vbo.VboExporter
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
            check(!out.exists() || out.delete()) { "cannot replace ${out.path}" }
            check(part.renameTo(out)) { "cannot write ${out.path}" }
            return written
        } finally {
            part.delete()
        }
    }

    /** A file name for session [id] at [track]: "Silverstone GP 20261201-1530.vbo", without characters Windows refuses. */
    fun fileName(track: String?, id: String): String {
        val name = listOfNotNull(track?.takeIf { it.isNotBlank() }, id.take(IdStamp)).joinToString(" ")
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "-").trim() + ".vbo"
    }

    private const val IdStamp = 15
}
