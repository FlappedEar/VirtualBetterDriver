package com.flappedear.vbd.coach

import com.flappedear.betterdriver.transfer.foreign.ImportedSession
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.vbd.bridge.DeadReckoning
import com.flappedear.vbd.bridge.IracingSampleReader
import com.flappedear.vbd.bridge.SimTracks
import com.flappedear.vbd.bridge.TrackPaths
import com.flappedear.vbd.bridge.TrackPlacements
import com.flappedear.vbd.iracing.IrsdkFormatException
import com.flappedear.vbd.iracing.LiveTelemetry
import com.flappedear.vbd.iracing.SessionFacts
import com.flappedear.vbd.iracing.Variables

/**
 * Follows iRacing while it runs (FBBD-493): each iRacing session (practice, qualifying, race, or the
 * same one joined again) is one [Drive], made by [begin] at its first sample and ended, with [ended],
 * when iRacing moves to another session, its clock goes back (a reset), it stops sending, or it closes.
 * Waits for iRacing to start, and for it again after it closes, until [stop].
 */
class LiveLoop(
    private val begin: (facts: SessionFacts, utcMicros: (sessionTime: Double) -> Long) -> Drive,
    private val ended: (Drive, Result<ImportedSession?>) -> Unit,
    private val status: (String) -> Unit = {},
    /** Track paths kept between sessions (FBBD-499): at a known track, positions from the first metre. */
    private val paths: TrackPaths? = null,
) {
    private var drive: Drive? = null
    private var positions: DeadReckoning? = null
    private var lineGiven = false

    fun run(stop: () -> Boolean) {
        var waiting = false
        while (!stop()) {
            val live = LiveTelemetry.open()
            if (live == null) {
                if (!waiting) status("waiting for iRacing")
                waiting = true
                Thread.sleep(RetryMillis)
                continue
            }
            waiting = false
            status("iRacing found")
            // A header that makes no sense must not end the loop (FBBD-495): say so and open it again.
            try {
                live.use { follow(it, stop) }
            } catch (e: IrsdkFormatException) {
                status("iRacing telemetry unreadable: ${e.message}")
                Thread.sleep(RetryMillis)
            }
        }
    }

    private fun follow(live: LiveTelemetry, stop: () -> Boolean) {
        var variables: Variables? = null
        var reader: IracingSampleReader? = null
        var lastTick = -1
        var sessionNum = Double.NaN
        var lastTime = Double.NaN
        var quietSince = System.nanoTime()
        try {
            while (!stop()) {
                val fresh = live.waitForData(WaitMillis)
                // Null while the sim is loading and has not filled in the header yet (FBBD-495).
                val header = live.headerOrNull()
                if (header == null || !header.connected) {
                    end()
                    // The sim closed: the memory may go with it, so open it again.
                    if (!fresh) return
                    continue
                }
                val (tick, row) = live.latest() ?: continue
                if (tick == lastTick) {
                    if (System.nanoTime() - quietSince > QuietNanos) end()
                    continue
                }
                lastTick = tick
                quietSince = System.nanoTime()
                val vars = live.variables(header)
                if (vars !== variables) {
                    variables = vars
                    reader = IracingSampleReader(vars)
                }
                val r = reader ?: continue
                val s = r.read(row)
                val num = row.doubleOrNaN(vars["SessionNum"])
                val current = drive
                if (current != null && (num != sessionNum && !(num.isNaN() && sessionNum.isNaN()) || s.sessionTime < lastTime)) end()
                if (drive == null) {
                    val facts = SessionFacts.of(live.sessionInfo(header).second)
                    // iRacing's live data has no Lat/Lon (FBBD-496): positions are worked out instead.
                    positions = if (!r.hasPositions && r.canDeadReckon) positionsFor(facts, paths) else null
                    when {
                        positions?.ready == true -> status(KnownPathStatus)
                        positions != null -> status(DeadReckoningStatus)
                        !r.hasPositions -> status("this iRacing has no Lat and Lon: no session can be recorded")
                    }
                    val utc0 = System.currentTimeMillis() * MicrosPerMilli - (s.sessionTime * MicrosPerSecond).toLong()
                    drive = begin(facts) { t -> utc0 + (t * MicrosPerSecond).toLong() }
                    lineGiven = false
                    sessionNum = num
                }
                lastTime = s.sessionTime
                val placed = positions?.place(s) ?: s
                // The line from the path as soon as there is one (FBBD-501).
                val p = positions
                if (!lineGiven && p != null && p.ready) {
                    p.line?.let { drive?.knownLine(it) }
                    lineGiven = true
                }
                drive?.sample(placed)
            }
        } finally {
            end()
        }
    }

    private fun end() {
        val d = drive ?: return
        drive = null
        ended(d, runCatching { d.finish() })
    }

    companion object {
        /** Said when positions are worked out: nothing is recorded or coached until a whole lap is driven. */
        const val DeadReckoningStatus = "positions from speed and heading: recording starts after one whole lap"

        /** Said when the track's path is kept from an earlier session (FBBD-499): recording from the start. */
        const val KnownPathStatus = "positions from speed and heading on the track's kept path"

        /** Where worked-out positions are placed: the track's own place, or a fixed one without it. */
        fun anchorOf(facts: SessionFacts) = GeoPoint(facts.trackLatitude ?: DefaultLat, facts.trackLongitude ?: DefaultLon)

        /** Worked-out positions at [facts]' track, starting from its kept path when there is one. */
        fun positionsFor(facts: SessionFacts, paths: TrackPaths?): DeadReckoning {
            val id = SimTracks.id(facts)
            // Where the track lies on the real place, for its VBO files (FBBD-536).
            paths?.let { TrackPlacements.turned(it, facts) }
            return DeadReckoning(anchorOf(facts), known = paths?.load(id), onPath = { paths?.save(id, it) })
        }

        private const val DefaultLat = 45.0
        private const val DefaultLon = 10.0
        private const val RetryMillis = 2_000L
        private const val WaitMillis = 200
        private const val QuietNanos = 10_000_000_000L
        private const val MicrosPerMilli = 1_000L
        private const val MicrosPerSecond = 1_000_000.0
    }
}
