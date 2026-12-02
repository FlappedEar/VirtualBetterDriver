package com.flappedear.vbd.cli

import com.flappedear.betterdriver.coach.savedTrackId
import com.flappedear.vbd.bridge.TrackPlacements
import com.flappedear.vbd.coach.SessionExport
import com.flappedear.vbd.coach.SimStore
import java.io.File

/**
 * `vbd export-vbo [--out <folder>] [session id …]`: every kept session (or the ones named) written again
 * as a VBO file, named as the app names them, into Documents\VirtualBetterDriver\VBO unless [--out] says
 * otherwise. For files written before a VBO fix, such as the satellites read as 000 (FBBD-533) or the
 * positions not placed on the real track (FBBD-536): each track is first measured from the .ibt
 * files in [--ibt] (iRacing's telemetry folder unless it says otherwise).
 */
internal fun exportVbo(args: List<String>): Int {
    val rest = args.toMutableList()
    val outAt = rest.indexOf("--out")
    val out = if (outAt >= 0) {
        rest.removeAt(outAt)
        require(outAt < rest.size) { "--out needs a value" }
        File(rest.removeAt(outAt))
    } else {
        File(File(File(System.getProperty("user.home"), "Documents"), "VirtualBetterDriver"), "VBO")
    }
    val ibtAt = rest.indexOf("--ibt")
    val ibt = if (ibtAt >= 0) {
        rest.removeAt(ibtAt)
        require(ibtAt < rest.size) { "--ibt needs a value" }
        File(rest.removeAt(ibtAt))
    } else {
        TrackPlacements.DefaultTelemetryDir
    }
    val o = CoachOptions(rest)
    val store = SimStore(o.data)
    val wanted = o.rest.toSet()
    val sessions = store.sessions.list().filter { wanted.isEmpty() || it.id in wanted }
    require(sessions.isNotEmpty()) { "no sessions in ${store.sessionsDir}" + if (wanted.isEmpty()) "" else " named ${wanted.joinToString()}" }
    TrackPlacements.measure(store.paths, ibt).forEach { println("placement: $it") }
    out.mkdirs()
    var failed = 0
    for (s in sessions.sortedBy { it.info.startUtcMillis }) {
        val track = runCatching { store.sessions.read(s.dir, samples = false).savedTrackId() }.getOrNull()
            ?.let { store.tracks.get(it)?.name }
        val file = File(out, SessionExport.fileName(track, s.id))
        runCatching { SessionExport.vbo(store, s.id, file) }.fold(
            onSuccess = { println("${s.id}: ${file.path}") },
            onFailure = {
                failed++
                System.err.println("${s.id}: not written: ${it.message}")
            },
        )
    }
    return if (failed == 0) 0 else 1
}
