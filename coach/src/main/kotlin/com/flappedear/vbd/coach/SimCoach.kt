package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachFix
import com.flappedear.betterdriver.coach.CoachRun
import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.CoachStatus
import com.flappedear.betterdriver.coach.CoachVoiceOut
import com.flappedear.betterdriver.timing.track.Track
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The live coach of one sim session (FBBD-493): BetterDriver's shared [CoachRun], run as the iPhone's
 * LiveCoach runs it, on one thread of its own. [start] hands it the track once the session knows it;
 * every [fix] after that goes to it, and [voice] says its cues. Cues, results and their sounds go to
 * [report] as the session's coach events. A failure is reported as a coach problem and never reaches
 * the recording (FBBD-69).
 *
 * [path] is the way most cues are said, which they are timed for: "clip" from pre-rendered clips,
 * "live" from text-to-speech; [output] names the audio output.
 */
@Suppress("LongParameterList") // What one coached session needs, one parameter each.
class SimCoach(
    sessionId: String,
    settings: CoachSettings,
    store: SimStore,
    voice: CoachVoiceOut,
    now: () -> Long,
    path: String,
    output: String,
    report: (tMicros: Long, kind: String, text: String) -> Unit,
    onStatus: (CoachStatus) -> Unit = {},
) : AutoCloseable {
    private val thread: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "coach").apply { isDaemon = true } }

    private val run = CoachRun(
        sessionId, settings, store.folders, store.references, voice, now, System::currentTimeMillis,
        { queued(it) }, report, onStatus = onStatus,
    )

    /** Whether the track has been handed over: one track per session. */
    @Volatile
    private var started = false

    init {
        queued { run.begin(path, output) }
    }

    /** The session is at [track]; called once, on the session's thread. */
    fun start(track: Track) {
        if (started) return
        started = true
        queued { run.start(track) }
    }

    /** A fix of the session, in order; never blocks. Fixes before [start] are not the coach's business. */
    fun fix(fix: CoachFix) {
        if (started) queued { run.fix(fix) }
    }

    /** Waits until the work queued so far is done: for the end of a session, and for tests. */
    fun awaitIdle() {
        thread.submit {}.get()
    }

    override fun close() {
        thread.shutdown()
        thread.awaitTermination(CloseSeconds, TimeUnit.SECONDS)
    }

    @Suppress("TooGenericExceptionCaught") // A coach failure is logged in the session and never ends coaching.
    private fun queued(body: () -> Unit) {
        if (thread.isShutdown) return
        thread.execute {
            try {
                body()
            } catch (t: Throwable) {
                run.failed(t)
            }
        }
    }

    private companion object {
        const val CloseSeconds = 5L
    }
}
