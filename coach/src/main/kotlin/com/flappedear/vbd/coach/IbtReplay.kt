package com.flappedear.vbd.coach

import com.flappedear.vbd.bridge.IbtImport
import com.flappedear.vbd.bridge.IracingSampleReader
import com.flappedear.vbd.iracing.IbtFile
import com.flappedear.vbd.iracing.SessionFacts

/**
 * Drives an .ibt file again as if live (FBBD-493): its samples go, in order, to the [Drive] [begin]
 * makes, so the coach can be heard and tested without the sim. [speed] 1 replays in real time (the
 * coach's cues come when they would have), 0 as fast as possible.
 */
object IbtReplay {
    fun replay(
        ibt: IbtFile,
        speed: Double,
        begin: (facts: SessionFacts, utcMicros: (sessionTime: Double) -> Long) -> Drive,
    ): Drive {
        require(speed >= 0) { "speed must not be negative" }
        val reader = IracingSampleReader(ibt.variables)
        if (!reader.hasPositions) throw IbtImport.NoPositionsException()
        val startUtc = ibt.disk.sessionStartDate * MicrosPerSecond
        val drive = begin(SessionFacts.of(ibt.sessionInfo)) { t ->
            startUtc + ((t - ibt.disk.sessionStartTime) * MicrosPerSecond).toLong()
        }
        val wall0 = System.nanoTime()
        var first = Double.NaN
        for (row in ibt.rows()) {
            val s = reader.read(row)
            if (speed > 0 && s.sessionTime.isFinite()) {
                if (first.isNaN()) first = s.sessionTime
                val due = wall0 + ((s.sessionTime - first) / speed * NanosPerSecond).toLong()
                val wait = due - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / NanosPerMilli, (wait % NanosPerMilli).toInt())
            }
            drive.sample(s)
        }
        return drive
    }

    private const val MicrosPerSecond = 1_000_000L
    private const val NanosPerSecond = 1e9
    private const val NanosPerMilli = 1_000_000L
}
