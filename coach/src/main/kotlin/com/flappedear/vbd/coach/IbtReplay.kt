package com.flappedear.vbd.coach

import com.flappedear.vbd.bridge.DeadReckoning
import com.flappedear.vbd.bridge.TrackPaths
import com.flappedear.vbd.bridge.IbtImport
import com.flappedear.vbd.bridge.IracingSampleReader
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
        val facts = SessionFacts.of(ibt.sessionInfo)
        // Positions worked out as live (FBBD-498), not the file's Lat/Lon: one track id must not hold two
        // shapes, and a replay then tests what a live drive does.
        val positions = if (reader.canDeadReckon) LiveLoop.positionsFor(facts, paths) else null
        val startUtc = ibt.disk.sessionStartDate * MicrosPerSecond
        val drive = begin(facts) { t ->
            startUtc + ((t - ibt.disk.sessionStartTime) * MicrosPerSecond).toLong()
        }
        val wall0 = System.nanoTime()
        var first = Double.NaN
        var lineGiven = false
        for (row in ibt.rows()) {
            val s = reader.read(row)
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

    private const val MicrosPerSecond = 1_000_000L
    private const val NanosPerSecond = 1e9
    private const val NanosPerMilli = 1_000_000L
}
