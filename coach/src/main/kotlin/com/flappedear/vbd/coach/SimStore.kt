package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachFolders
import com.flappedear.betterdriver.coach.CoachLibrary
import com.flappedear.betterdriver.coach.CoachReference
import com.flappedear.betterdriver.coach.CoachReferenceSource
import com.flappedear.betterdriver.coach.PlannedTargets
import com.flappedear.betterdriver.coach.beyondBest
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackStore
import com.flappedear.vbd.bridge.TrackPaths
import java.io.File

/**
 * Where Virtual BetterDriver keeps its data (FBBD-493): BetterDriver's own stores, laid out as the
 * Android app lays them out, under [dir]. Sessions, tracks and coach files are the same files, so a
 * session can be sent to BetterDriver as it is.
 */
class SimStore(val dir: File) {
    val sessionsDir = File(dir, "sessions")
    val sessions = SessionStore(sessionsDir)
    val tracks = TrackStore(File(dir, "tracks").path)
    val coachDir = File(dir, "coach")

    /** Sessions being imported; on the same disk as [sessionsDir], so adding one is a rename. */
    val stagingDir = File(dir, "staging")

    /** The coach's events of each live session, one log file per session (the import keeps no events). */
    val coachLogDir = File(dir, "coach-log")

    /** Each live drive as it was driven, every sample with the raw channels ([com.flappedear.vbd.bridge.LiveVbo], FBBD-508). */
    val liveDir = File(dir, "live")

    /** Each track's path for worked-out positions (FBBD-499). */
    val paths = TrackPaths(File(dir, "paths"))

    /** Pre-rendered cue clips (FBBD-48), one folder per voice and language. */
    val clipsDir = File(dir, "clips")

    val library = CoachLibrary(sessions, File(coachDir, "references"), tracks = { tracks.all() })

    val folders: CoachFolders get() = CoachFolders.under(coachDir.path, sessionsDir.path)

    /** The coach references, as the Android app gives them to the coach (CoachService). */
    val references: CoachReferenceSource = object : CoachReferenceSource {
        // A plan the coach stripped of braking points beyond his best (first day there, FBBD-415) is passed on.
        override fun reference(track: Track, exclude: String, plan: PlannedTargets?) =
            library.reference(track, exclude, drivenOnly = plan?.beyondBest == false)

        // A sim track is the same every day (FBBD-499): no new grip or weather to learn, so a track and car
        // the coach knows already need only BetterDriver's warm-up lap, not the learning laps of a new day.
        override fun drivenSameDay(reference: CoachReference, nowUtcMillis: Long) = true

        override fun firstDay(reference: CoachReference, nowUtcMillis: Long) =
            library.firstDay(reference, nowUtcMillis)
    }

    companion object {
        /** The default folder: %LOCALAPPDATA%\VirtualBetterDriver on Windows, else ~/.virtualbetterdriver. */
        fun defaultDir(): File = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
            ?.let { File(it, "VirtualBetterDriver") }
            ?: File(System.getProperty("user.home"), ".virtualbetterdriver")
    }
}
