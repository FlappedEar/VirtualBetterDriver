package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.CoachStatus
import com.flappedear.betterdriver.coach.CoachVoiceOut
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.timing.track.TrackRevision
import com.flappedear.betterdriver.transfer.foreign.ImportedSession
import com.flappedear.vbd.bridge.IracingSample
import com.flappedear.vbd.bridge.LiveVbo
import com.flappedear.vbd.bridge.SimTracks
import com.flappedear.vbd.iracing.SessionFacts
import java.io.File
import java.io.PrintWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * One drive, live or replayed (FBBD-493): a [SimSession] with its [SimCoach] when the coach is on
 * ([CoachSettings.verbosity] not off and a [voice]). The coach's events go to a log file of the drive
 * in [SimStore.coachLogDir] and to [events].
 *
 * [realTime]: samples come as they are driven, so the coach's clock runs on between them; in a replay
 * faster than real time it is the last sample's time.
 */
@Suppress("LongParameterList") // What one drive needs, one parameter each.
class Drive(
    private val store: SimStore,
    private val facts: SessionFacts,
    private val utcMicros: (sessionTime: Double) -> Long,
    settings: CoachSettings,
    voice: CoachVoiceOut?,
    path: String,
    output: String,
    private val realTime: Boolean,
    private val events: (tMicros: Long, kind: String, text: String) -> Unit = { _, _, _ -> },
    onStatus: (CoachStatus) -> Unit = {},
    /** Hears every sample, kept or not: for a screen. */
    private val onSample: (IracingSample) -> Unit = {},
    /**
     * Where the drive is written as it is driven, every sample at full rate with the raw channels
     * ([LiveVbo], FBBD-508), as "<id>.vbo"; null: not written (replays).
     */
    private val liveDir: File? = null,
) {
    /** The drive's id: its start time, as the coach and its log name it. */
    val id: String = "sim-" + LocalDateTime.now().format(IdFormat)

    private val log: PrintWriter? = voice?.let {
        store.coachLogDir.mkdirs()
        PrintWriter(File(store.coachLogDir, "$id.log").bufferedWriter(), true)
    }

    /** The drive as it is driven, from its first sample on; null without [liveDir]. */
    var liveFile: File? = null
        private set
    private var live: LiveVbo? = null

    @Volatile
    private var lastNanos = System.nanoTime()
    private var session: SimSession? = null

    private val coach: SimCoach? = voice?.takeIf { settings.verbosity != Verbosity.Off }?.let { v ->
        SimCoach(id, settings, store, v, ::now, path, output, ::report, onStatus, SimTracks.id(facts))
    }

    init {
        session = SimSession(store, facts, utcMicros, coach)
    }

    /** The track, once known. */
    val track get() = session?.track

    /** Samples kept so far. */
    val size: Int get() = session?.size ?: 0

    /** The start/finish line is known exactly, from the track's path ([SimSession.knownLine], FBBD-501). */
    fun knownLine(line: com.flappedear.betterdriver.timing.track.TrackLine) {
        session?.knownLine(line)
    }

    fun sample(s: IracingSample) {
        if (liveDir != null && s.sessionTime.isFinite()) {
            val l = live ?: runCatching {
                val f = File(liveDir, "$id.vbo")
                // Placed on the real track when its placement is known (FBBD-536).
                val placement = runCatching { store.paths.placement(SimTracks.id(facts)) }.getOrNull()
                LiveVbo(f, facts, utcMicros(s.sessionTime) / MicrosPerMilli, placement).also { liveFile = f }
            }.getOrNull()?.also { live = it }
            l?.sample(s, utcMicros(s.sessionTime))
        }
        session?.sample(s)
        lastNanos = System.nanoTime()
        onSample(s)
    }

    /** Ends the drive: the coach stops, and the session is added to the store (null: too short to keep). */
    fun finish(): ImportedSession? {
        val made = try {
            session?.finish().also { s ->
                // Ties the log to the session it coached, for the review of the cues.
                log?.println("${lastMicros()}\tsession\t${s?.id ?: "not kept"}")
                // The track's corner numbers for the next drive's coach (FBBD-503); a failure costs only them.
                s?.let { kept ->
                    val identity = runCatching { store.keepIdentity(kept.id) }
                    log?.println("${lastMicros()}\tidentity\t" + identity.fold({ describe(it) }, { "failed: $it" }))
                }
            }
        } finally {
            coach?.close()
            log?.close()
            live?.close()
        }
        session = null
        return made
    }

    private fun describe(r: TrackRevision?) =
        r?.let { "r${it.number}, ${it.corners.size} corners" } ?: "none"

    private fun lastMicros() = session?.lastMicros ?: 0L

    /** The session clock, in microseconds. */
    fun now(): Long {
        val last = session?.lastMicros ?: 0L
        return if (realTime) last + (System.nanoTime() - lastNanos) / NanosPerMicro else last
    }

    private fun report(tMicros: Long, kind: String, text: String) {
        log?.println("$tMicros\t$kind\t${text.replace('\n', ' ')}")
        events(tMicros, kind, text)
    }

    private companion object {
        const val NanosPerMicro = 1_000L
        const val MicrosPerMilli = 1_000L
        val IdFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}
