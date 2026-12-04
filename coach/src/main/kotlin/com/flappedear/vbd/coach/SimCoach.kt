package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachFix
import com.flappedear.betterdriver.coach.CoachFolders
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
 *
 * The model line (FBBD-509, FBBD-521) runs at layout [layoutId] (SimTracks.id) when there is one: its
 * sums on a thread of their own, its venue map made from the layout's laps ([SimVenues]) when the
 * track is known. It observes: its events go to [report] and nothing is said (CoachSettings.modelVoice
 * is off), until real laps have shown its advice holds.
 */
@Suppress("LongParameterList") // What one coached session needs, one parameter each.
class SimCoach(
    sessionId: String,
    settings: CoachSettings,
    store: SimStore,
    voice: CoachVoiceOut,
    private val now: () -> Long,
    path: String,
    output: String,
    private val report: (tMicros: Long, kind: String, text: String) -> Unit,
    onStatus: (CoachStatus) -> Unit = {},
    private val layoutId: String? = null,
) : AutoCloseable, CoachFeed {
    private val thread: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "coach").apply { isDaemon = true } }

    /** The model line's sums, one lap after another, never on the coach's thread (FBBD-514). */
    private val model: ExecutorService? = layoutId?.let {
        Executors.newSingleThreadExecutor { r -> Thread(r, "model").apply { isDaemon = true } }
    }

    private val venues = SimVenues(store)

    private val run = CoachRun(
        sessionId, settings, folders(store, layoutId), store.references, voice, now, System::currentTimeMillis,
        { queued(it) }, report, background = model?.let { m -> { work: () -> Unit -> m.execute(work) } },
        onStatus = onStatus,
    )

    /** Whether the track has been handed over: one track per session. */
    @Volatile
    private var started = false

    init {
        queued { run.begin(path, output) }
    }

    /** The session is at [track]; called once, on the session's thread. */
    override fun start(track: Track) {
        if (started) return
        started = true
        queued {
            mapLayout(track)
            run.start(track)
        }
    }

    /** A fix of the session, in order; never blocks. Fixes before [start] are not the coach's business. */
    override fun fix(fix: CoachFix) {
        if (started) queued { run.fix(fix) }
    }

    /** Waits until the work queued so far is done: for the end of a session, and for tests. */
    override fun awaitIdle() {
        thread.submit {}.get()
    }

    override fun close() {
        thread.shutdown()
        thread.awaitTermination(CloseSeconds, TimeUnit.SECONDS)
        model?.shutdownNow()
    }

    /**
     * The layout's venue map, made again from its laps when a drive is newer (FBBD-521), before the
     * coach starts so that the model line finds it. A map that cannot be made leaves the model line
     * off for this drive; the coach goes on.
     */
    @Suppress("TooGenericExceptionCaught") // Whatever the making throws, the coach starts without the map.
    private fun mapLayout(track: Track) {
        val layout = layoutId ?: return
        try {
            val map = venues.refresh(layout, track, System.currentTimeMillis())
            val venue = map.venue
            val text = if (venue == null) {
                "no venue map: ${map.edges}"
            } else {
                "venue=${venue.id} geometry=${venue.geometryVersion} edges=${map.edges}"
            }
            report(now(), ModelMapEvent, text)
            // Satellite tiles for the next drive's map, off the coach's thread (FBBD-529).
            val m = model
            if (map.missing.isNotEmpty() && m != null) m.execute { fetchTiles(map) }
        } catch (e: Exception) {
            report(now(), ModelMapEvent, "venue map not made: ${e.message}")
        }
    }

    @Suppress("TooGenericExceptionCaught") // A tile that cannot be had leaves the driven edges; the coach goes on.
    private fun fetchTiles(map: SimVenues.LayoutMap) {
        val text = try {
            "fetched ${venues.fetch(map.missing)} of ${map.missing.size} tiles, used from the next drive"
        } catch (e: Exception) {
            "tiles not fetched: ${e.message}"
        }
        queued { report(now(), ModelImageryEvent, text) }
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

        /** The coach event that says which venue map the model line has in this drive. */
        const val ModelMapEvent = "coach_model_map"

        /** The coach event that says how the satellite tiles for the layout's map were fetched. */
        const val ModelImageryEvent = "coach_model_imagery"

        /** The store's coach folders, with layout [layoutId]'s own venue folder ([SimVenues.dir]). */
        fun folders(store: SimStore, layoutId: String?): CoachFolders {
            val f = store.folders
            val venues = layoutId?.let { SimVenues(store).dir(it).path }.orEmpty()
            return CoachFolders(f.sessions, f.picks, f.focus, f.lines, f.days, venues)
        }
    }
}
