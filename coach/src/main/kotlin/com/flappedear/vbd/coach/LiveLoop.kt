package com.flappedear.vbd.coach

import com.flappedear.betterdriver.transfer.foreign.ImportedSession
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.vbd.assettocorsa.AcLive
import com.flappedear.vbd.assettocorsa.AcStatus
import com.flappedear.vbd.bridge.AcSamples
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
 * Follows iRacing, or Assetto Corsa (FBBD-535, [AcFollow]), while it runs (FBBD-493): each iRacing session (practice, qualifying, race, or the
 * same one joined again) is one [Drive], made by [begin] at its first sample and ended, with [ended],
 * when iRacing moves to another session, its clock goes back (a reset), it stops sending, or it closes.
 * Waits for a sim to start, and for one again after it closes, until [stop].
 */
class LiveLoop(
    private val begin: (facts: SessionFacts, utcMicros: (sessionTime: Double) -> Long) -> Drive,
    private val ended: (Drive, Result<ImportedSession?>) -> Unit,
    private val status: (String) -> Unit = {},
    /** Track paths kept between sessions (FBBD-499): at a known track, positions from the first metre. */
    private val paths: TrackPaths? = null,
    /** Follow Assetto Corsa too (FBBD-535), whichever of the two runs. */
    private val assettoCorsa: Boolean = true,
) {
    private var drive: Drive? = null
    private var positions: DeadReckoning? = null
    private var lineGiven = false

    fun run(stop: () -> Boolean) {
        var waiting = false
        while (!stop()) {
            var found = false
            val live = LiveTelemetry.open()
            if (live != null) {
                found = true
                waiting = false
                // A header that makes no sense must not end the loop (FBBD-495): say so and open it again.
                try {
                    live.use { follow(it, stop) }
                } catch (e: IrsdkFormatException) {
                    status("iRacing telemetry unreadable: ${e.message}")
                    Thread.sleep(RetryMillis)
                }
            }
            // iRacing's memory can outlive the sim, so Assetto Corsa is looked for whatever iRacing said (FBBD-535).
            val ac = if (assettoCorsa && !stop()) AcLive.open() else null
            if (ac != null) {
                found = true
                waiting = false
                status(AcFoundStatus)
                ac.use { AcFollow(it).run(stop) }
            }
            if (!found) {
                if (!waiting) status(WaitingStatus)
                waiting = true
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
        // Said once the sim is there, not for the memory alone: iRacing's service keeps it while Assetto
        // Corsa runs, and the status went back and forth between the two every few seconds (FBBD-538).
        var said = false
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
                if (!said) {
                    status(IracingFoundStatus)
                    said = true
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

    /**
     * Follows Assetto Corsa (FBBD-535) until it closes: its pages have no data-ready event, so they are
     * read [AcPollMillis] apart and a sample is taken when the physics moved on. One drive lasts while the
     * game keeps the same track, car and session type and the lap count does not go back (a restart);
     * leaving to the menu ends it, a pause or a replay does not.
     */
    private inner class AcFollow(private val ac: AcLive) {
        /** Made again for every drive, so each finds the game's line again (FBBD-538). */
        private var samples = AcSamples()
        private var key: Triple<String, String, Int>? = null
        private var laps = -1
        private var t0 = 0L
        private var lastPacket = Int.MIN_VALUE
        private var movedAt = System.nanoTime()

        /**
         * When the drive was paused or replayed (FBBD-537). The drive's clock runs on through it, as the coach's
         * and the voice's real-time clock does ([Drive.now]); the gap in the session marks it as not driven.
         */
        private var stoppedAt: Long? = null
        private var checkedAt = 0L

        /** The drive's clock: seconds since it began. */
        private fun clock(now: Long) = (now - t0) / NanosPerSecond

        fun run(stop: () -> Boolean) {
            try {
                while (!stop()) {
                    Thread.sleep(AcPollMillis)
                    val f = ac.read() ?: continue
                    val g = f.graphics
                    val now = System.nanoTime()
                    val moved = f.physics.packetId != lastPacket
                    if (moved) {
                        lastPacket = f.physics.packetId
                        movedAt = now
                    }
                    // Still for long, live or in the menu: the game closed (its memory stays while it is open here).
                    // Paused or in a replay it is still too, so there the game's process says (FBBD-537).
                    val gone = now - movedAt > QuietNanos
                    if (g.status == AcStatus.Off) {
                        end()
                        key = null
                        if (gone) return
                        continue
                    }
                    if (g.status != AcStatus.Live) {
                        // A pause or a replay breaks the drive where it stopped (FBBD-537): an off-track sample,
                        // so the session and the coach see a gap, not the car standing on the track.
                        val d = drive
                        if (d != null && stoppedAt == null) {
                            stoppedAt = now
                            d.sample(samples.sample(f, clock(now)))
                        }
                        if (gone && now - checkedAt > ProcessCheckNanos) {
                            checkedAt = now
                            if (!AcLive.gameRunning()) return
                        }
                        continue
                    }
                    if (!moved) {
                        if (gone) return
                        continue
                    }
                    stoppedAt = null
                    val k = Triple(f.static.track + "/" + f.static.trackConfiguration, f.static.carModel, g.session)
                    if (drive != null && (k != key || g.completedLaps < laps)) end()
                    laps = g.completedLaps
                    if (drive == null) {
                        key = k
                        t0 = now
                        samples = AcSamples()
                        val facts = AcSamples.facts(f.static)
                        val utc0 = System.currentTimeMillis() * MicrosPerMilli
                        drive = begin(facts) { t -> utc0 + (t * MicrosPerSecond).toLong() }
                        status(AcPositionsStatus)
                    }
                    val sample = samples.sample(f, clock(now))
                    // The game's own start/finish line, before the sample past it (FBBD-538).
                    samples.takeLine()?.let { drive?.knownLine(it) }
                    drive?.sample(sample)
                }
            } finally {
                end()
            }
        }
    }

    private fun end() {
        val d = drive ?: return
        drive = null
        ended(d, runCatching { d.finish() })
    }

    companion object {
        /** Said while no sim runs. */
        const val WaitingStatus = "waiting for iRacing or Assetto Corsa"
        const val IracingFoundStatus = "iRacing found"
        const val AcFoundStatus = "Assetto Corsa found"

        /** Said when an Assetto Corsa drive starts: its positions are the game's own, recorded from the start. */
        const val AcPositionsStatus = "Assetto Corsa: positions from the game, recording from the start"

        /** Said when positions are worked out: nothing is recorded or coached until a whole lap is driven. */
        const val DeadReckoningStatus = "positions from speed and heading: recording starts after one whole lap"

        /** Said when the track's path is kept from an earlier session (FBBD-499): recording from the start. */
        const val KnownPathStatus = "positions from speed and heading on the track's kept path"

        /** Where worked-out positions are placed: the track's own place, or a fixed one without it. */
        fun anchorOf(facts: SessionFacts) = GeoPoint(facts.trackLatitude ?: DefaultLat, facts.trackLongitude ?: DefaultLon)

        /** Worked-out positions at [facts]' track, starting from its kept path when there is one. */
        fun positionsFor(facts: SessionFacts, paths: TrackPaths?): DeadReckoning {
            val id = SimTracks.id(facts)
            // Where the track lies on the real place, for its VBO files (FBBD-537).
            paths?.let { TrackPlacements.turned(it, facts) }
            return DeadReckoning(anchorOf(facts), known = paths?.load(id), onPath = { paths?.save(id, it) })
        }

        private const val DefaultLat = 45.0
        private const val DefaultLon = 10.0
        private const val RetryMillis = 2_000L
        private const val AcPollMillis = 16L
        private const val ProcessCheckNanos = 1_000_000_000L
        private const val NanosPerSecond = 1_000_000_000.0
        private const val WaitMillis = 200
        private const val QuietNanos = 10_000_000_000L
        private const val MicrosPerMilli = 1_000L
        private const val MicrosPerSecond = 1_000_000.0
    }
}
