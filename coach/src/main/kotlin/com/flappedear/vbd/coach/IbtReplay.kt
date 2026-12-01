package com.flappedear.vbd.coach

import com.flappedear.vbd.bridge.DeadReckoning
import com.flappedear.vbd.bridge.TrackPaths
import com.flappedear.vbd.bridge.IbtImport
import com.flappedear.vbd.bridge.IracingSample
import com.flappedear.vbd.bridge.IracingSampleReader
import com.flappedear.vbd.bridge.LiveVbo
import com.flappedear.vbd.iracing.IbtFile
import com.flappedear.vbd.iracing.SessionFacts

/**
 * Drives an .ibt file again as if live (FBBD-493): its samples go, in order, to the [Drive] [begin]
 * makes, so the coach can be heard and tested without the sim. [speed] 1 replays in real time (the
 * coach's cues come when they would have), 0 as fast as possible. With yaw in the file, positions are
 * worked out as in a live drive ([DeadReckoning]).
 */
object IbtReplay {
    fun replay(
        ibt: IbtFile,
        speed: Double,
        /** Track paths kept between sessions (FBBD-499); none: each replay draws its own. */
        paths: TrackPaths? = null,
        begin: (facts: SessionFacts, utcMicros: (sessionTime: Double) -> Long) -> Drive,
    ): Drive {
        require(speed >= 0) { "speed must not be negative" }
        val reader = IracingSampleReader(ibt.variables)
        if (!reader.hasPositions && !reader.canDeadReckon) throw IbtImport.NoPositionsException()
        val startUtc = ibt.disk.sessionStartDate * MicrosPerSecond
        return drive(
            SessionFacts.of(ibt.sessionInfo), ibt.rows().map(reader::read), reader.canDeadReckon, speed, paths, begin,
        ) { t -> startUtc + ((t - ibt.disk.sessionStartTime) * MicrosPerSecond).toLong() }
    }

    /**
     * Drives a live drive kept as it was driven ([LiveVbo], FBBD-508) again, 1:1: its raw samples, with
     * positions worked out as live.
     */
    fun replay(
        file: java.io.File,
        speed: Double,
        paths: TrackPaths? = null,
        begin: (facts: SessionFacts, utcMicros: (sessionTime: Double) -> Long) -> Drive,
    ): Drive {
        require(speed >= 0) { "speed must not be negative" }
        val read = LiveVbo.read(file)
        val first = read.samples.firstOrNull()?.sessionTime ?: 0.0
        val startUtc = (read.startUtcMillis ?: 0L) * MicrosPerMilli
        return drive(read.facts, read.samples, canDeadReckon = true, speed, paths, begin) { t ->
            startUtc + ((t - first) * MicrosPerSecond).toLong()
        }
    }

    @Suppress("LongParameterList")
    private fun drive(
        facts: SessionFacts,
        samples: Sequence<IracingSample>,
        canDeadReckon: Boolean,
        speed: Double,
        paths: TrackPaths?,
        begin: (facts: SessionFacts, utcMicros: (sessionTime: Double) -> Long) -> Drive,
        utc: (Double) -> Long,
    ): Drive {
        // Positions worked out as live (FBBD-498), not the file's Lat/Lon: one track id must not hold two
        // shapes, and a replay then tests what a live drive does.
        val positions = if (canDeadReckon) LiveLoop.positionsFor(facts, paths) else null
        val drive = begin(facts, utc)
        val wall0 = System.nanoTime()
        var first = Double.NaN
        var lineGiven = false
        for (s in samples) {
            if (speed > 0 && s.sessionTime.isFinite()) {
                if (first.isNaN()) first = s.sessionTime
                val due = wall0 + ((s.sessionTime - first) / speed * NanosPerSecond).toLong()
                val wait = due - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / NanosPerMilli, (wait % NanosPerMilli).toInt())
            }
            val placed = positions?.place(s) ?: s
            // The line from the path as soon as there is one (FBBD-501).
            if (!lineGiven && positions?.ready == true) {
                positions.line?.let(drive::knownLine)
                lineGiven = true
            }
            drive.sample(placed)
        }
        return drive
    }

    private const val MicrosPerMilli = 1_000L
    private const val MicrosPerSecond = 1_000_000L
    private const val NanosPerSecond = 1e9
    private const val NanosPerMilli = 1_000_000L
}
