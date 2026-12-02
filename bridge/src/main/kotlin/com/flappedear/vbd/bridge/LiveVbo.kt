package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.recorder.vbo.VboColumn
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.recorder.vbo.VboDocument
import com.flappedear.betterdriver.recorder.vbo.VboWriter
import com.flappedear.vbd.iracing.SessionFacts
import java.io.Closeable
import java.io.File
import java.io.Writer
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A live drive written as it is driven (FBBD-508): every iRacing sample at its full rate, as a VBO file
 * BetterDriver imports, with the raw channels the positions are worked out from (session time, yaw, the
 * car's velocity, lap distance, on track, pit road), so the drive can be replayed 1:1 ([read]). Rows go to
 * the file from a thread of its own and are flushed every [FlushMillis] ms: a crash or a closed window
 * loses at most that much. The session facts are kept as "Key: value" comment lines, read back by
 * [SessionFacts.of].
 */
class LiveVbo(
    file: File,
    facts: SessionFacts,
    startUtcMillis: Long,
    /** Where the track's worked-out positions lie on the real place (FBBD-536): the file's are placed. */
    private val placement: TrackPlacement? = null,
) : Closeable {
    private val queue = LinkedBlockingQueue<DoubleArray>()

    @Volatile
    private var closed = false
    private val out: Writer = file.apply { parentFile?.mkdirs() }.bufferedWriter()
    private val thread = Thread({ write(facts, startUtcMillis) }, "live-vbo").apply {
        isDaemon = true
        start()
    }

    /** Adds [s], driven at [utcMicros]; never blocks the caller. */
    fun sample(s: IracingSample, utcMicros: Long) {
        if (closed) return
        queue.put(row(s, utcMicros, placement))
    }

    /** Writes what is left and closes the file; waits for the writer at most [timeoutMillis]. */
    fun close(timeoutMillis: Long) {
        closed = true
        thread.join(timeoutMillis)
    }

    override fun close() = close(CloseWaitMillis)

    private fun write(facts: SessionFacts, startUtcMillis: Long) {
        var lastFlush = System.nanoTime()
        fun next(): DoubleArray? {
            while (true) {
                val r = queue.poll(PollMillis, TimeUnit.MILLISECONDS)
                if (System.nanoTime() - lastFlush > FlushMillis * NanosPerMilli) {
                    out.flush()
                    lastFlush = System.nanoTime()
                }
                if (r != null) return r
                if (closed && queue.isEmpty()) return null
            }
        }
        val rows = generateSequence(::next)
        out.use {
            runCatching {
                VboWriter(it).write(VboDocument(startUtcMillis, Columns, comments(facts, placement), rows = rows))
            }
        }
    }

    companion object {
        const val FlushMillis = 1_000L
        private const val PollMillis = 200L
        private const val NanosPerMilli = 1_000_000L
        private const val CloseWaitMillis = 10_000L
        private const val MillisPerMicro = 1e-3
        private const val KmhPerMs = 3.6
        private const val Percent = 100.0
        private const val QuarterTurn = 90.0
        private const val FullTurn = 360.0

        private fun extra(name: String, unit: String, decimals: Int) =
            VboColumn(name, name, unit.ifEmpty { "-" }, VboWriter.decimal(decimals))

        /** The columns: BetterDriver's standard ones, the .ibt import's extras, then the raw live channels. */
        val Columns: List<VboColumn> = listOf(
            VboFile.SatellitesColumn,
            VboColumn("time", "time", "", VboWriter::time),
            VboColumn("latitude", "lat", "", VboWriter::latitude),
            VboColumn("longitude", "long", "", VboWriter::longitude),
            VboColumn("velocity kmh", "velocity", "", VboWriter::velocity),
            VboColumn("heading", "heading", "", VboWriter::heading),
            extra("throttle", "%", 1),
            extra("brake", "%", 1),
            extra("steering_angle", "deg", 2),
            extra("rpm", "rpm", 0),
            extra("gear", "", 0),
            extra("lap_dist", "m", 3),
            extra("lap", "", 0),
            extra("on_pit_road", "", 0),
            extra("session_time", "s", 4),
            extra("yaw", "rad", 6),
            extra("velocity_x", "m/s", 4),
            extra("velocity_y", "m/s", 4),
            extra("speed", "m/s", 4),
            extra("on_track", "", 0),
            extra("long_accel", "m/s2", 4),
            extra("lat_accel", "m/s2", 4),
        )

        private fun Double.orZero() = if (isFinite()) this else 0.0

        internal fun row(s: IracingSample, utcMicros: Long, placement: TrackPlacement? = null): DoubleArray {
            val at = if (s.hasPosition) placement?.place(s.lat, s.lon) ?: GeoPoint(s.lat, s.lon) else null
            // VBO's heading is clockwise from north; yaw is anticlockwise from the worked-out frame's east.
            val worked = QuarterTurn - Math.toDegrees(s.yaw)
            val heading = if (worked.isFinite()) placement?.heading(worked) ?: ((worked % FullTurn + FullTurn) % FullTurn) else 0.0
            return values(s, utcMicros, at, heading)
        }

        private fun values(s: IracingSample, utcMicros: Long, at: GeoPoint?, heading: Double) = doubleArrayOf(
            VboFile.SimSatellites.toDouble(),
            utcMicros * MillisPerMicro,
            at?.lat ?: 0.0,
            at?.lon ?: 0.0,
            (s.speedMs * KmhPerMs).orZero(),
            heading,
            (s.throttle * Percent).orZero(),
            (s.brake * Percent).orZero(),
            Math.toDegrees(s.steeringRad).orZero(),
            s.rpm.orZero(),
            s.gear.orZero(),
            s.lapDist.orZero(),
            s.lap.orZero(),
            if (s.onPitRoad) 1.0 else 0.0,
            s.sessionTime.orZero(),
            s.yaw.orZero(),
            s.velocityX.orZero(),
            s.velocityY.orZero(),
            s.speedMs.orZero(),
            if (s.onTrack) 1.0 else 0.0,
            s.longAccel.orZero(),
            s.latAccel.orZero(),
        )

        /** "iRacing", the track and the car, then the facts as "Key: value" lines [SessionFacts.of] reads. */
        fun comments(facts: SessionFacts, placement: TrackPlacement? = null): List<String> = VboFile.comments(facts) + listOfNotNull(
            placement?.let(VboFile::placementComment),
            facts.trackName?.let { "TrackName: $it" },
            facts.trackDisplayName?.let { "TrackDisplayName: $it" },
            facts.trackConfigName?.let { "TrackConfigName: $it" },
            facts.trackId?.let { "TrackID: $it" },
            facts.trackLatitude?.let { String.format(Locale.ROOT, "TrackLatitude: %.6f m", it) },
            facts.trackLongitude?.let { String.format(Locale.ROOT, "TrackLongitude: %.6f m", it) },
            facts.trackNorthOffset?.let { String.format(Locale.ROOT, "TrackNorthOffset: %.4f rad", it) },
        ) + (facts.carName?.let { listOf("DriverCarIdx: 0", "CarIdx: 0", "CarScreenName: $it") } ?: emptyList()) +
            // Another sim than iRacing (FBBD-535), so a replay keeps its track ids.
            listOfNotNull(facts.sim.takeIf { it != SessionFacts.Iracing }?.let { "${SessionFacts.SimKey}: $it" })

        /** Whether [file] is a live drive this app wrote (it has the raw channels to replay). */
        fun isLive(file: File): Boolean = runCatching {
            file.bufferedReader().useLines { lines ->
                lines.take(HeaderLines).any { it.trim() == "session_time" }
            }
        }.getOrDefault(false)

        private const val HeaderLines = 80

        /** A live drive written by [LiveVbo]: its facts and its samples, without positions (worked out again). */
        class Read(val facts: SessionFacts, val startUtcMillis: Long?, val samples: Sequence<IracingSample>)

        /** Reads [file] back; the samples are read lazily, so the file must stay until they are used. */
        fun read(file: File): Read {
            val head = file.bufferedReader().useLines { it.takeWhile { l -> l.trim() != "[data]" }.toList() }
            fun section(name: String) = head.dropWhile { it.trim() != "[$name]" }.drop(1).takeWhile { it.isNotBlank() }
            val comments = section("comments")
            val names = section("column names").firstOrNull()?.trim()?.split(Regex("\\s+")).orEmpty()
            fun at(name: String) = names.indexOf(name).also { require(it >= 0) { "no $name column: not a live drive" } }
            val t = at("session_time")
            val iThrottle = at("throttle")
            val iBrake = at("brake")
            val iSteer = at("steering_angle")
            val iRpm = at("rpm")
            val iGear = at("gear")
            val iLapDist = at("lap_dist")
            val iLap = at("lap")
            val iPit = at("on_pit_road")
            val iYaw = at("yaw")
            val iVx = at("velocity_x")
            val iVy = at("velocity_y")
            val iSpeed = at("speed")
            val iTrack = at("on_track")
            val iLong = at("long_accel")
            val iLat = at("lat_accel")
            val samples = sequence {
                file.bufferedReader().useLines { lines ->
                    var data = false
                    for (line in lines) {
                        if (!data) {
                            data = line.trim() == "[data]"
                            continue
                        }
                        val f = line.trim().split(' ')
                        if (f.size != names.size) continue
                        val v = DoubleArray(f.size) { f[it].toDoubleOrNull() ?: Double.NaN }
                        yield(
                            IracingSample(
                                sessionTime = v[t], lat = Double.NaN, lon = Double.NaN, alt = Double.NaN,
                                speedMs = v[iSpeed], throttle = v[iThrottle] / Percent, brake = v[iBrake] / Percent,
                                steeringRad = Math.toRadians(v[iSteer]), rpm = v[iRpm], gear = v[iGear], lap = v[iLap],
                                lapDist = v[iLapDist], longAccel = v[iLong], latAccel = v[iLat],
                                onTrack = v[iTrack] != 0.0, onPitRoad = v[iPit] != 0.0,
                                yaw = v[iYaw], velocityX = v[iVx], velocityY = v[iVy],
                            ),
                        )
                    }
                }
            }
            val created = head.firstOrNull { it.startsWith("File created on ") }?.let(::createdMillis)
            return Read(SessionFacts.of(comments.joinToString("\n")), created, samples)
        }

        /** "File created on dd/MM/yyyy @ HH:mm:ss", UTC as BetterDriver writes it. */
        private fun createdMillis(line: String): Long? = runCatching {
            val f = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy @ HH:mm:ss").withZone(java.time.ZoneOffset.UTC)
            java.time.Instant.from(f.parse(line.removePrefix("File created on ").trim())).toEpochMilli()
        }.getOrNull()
    }
}
