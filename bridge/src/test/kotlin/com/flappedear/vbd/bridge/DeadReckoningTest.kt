package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeadReckoningTest {
    private val anchor = GeoPoint(52.07, -1.016)
    private val frame = LocalFrame(anchor)

    /** A lopsided loop (no mirror symmetry), as points every metre or so. */
    private val shape: List<Xy> = (0 until 4000).map { i ->
        val t = 2 * PI * i / 4000
        val r = 600 * (1 + 0.25 * cos(2 * t) + 0.15 * sin(3 * t))
        Xy(r * cos(t), r * sin(t))
    }
    private val dists: DoubleArray = DoubleArray(shape.size + 1).also { d ->
        for (i in 1..shape.size) d[i] = d[i - 1] + (shape[i % shape.size] - shape[i - 1]).length()
    }
    private val length = dists.last()

    private fun pointAt(dist: Double): Pair<Xy, Double> {
        val d = dist % length
        val i = dists.binarySearch(d).let { if (it >= 0) it else -it - 2 }.coerceIn(0, shape.size - 1)
        val a = shape[i]
        val b = shape[(i + 1) % shape.size]
        val f = (d - dists[i]) / (dists[i + 1] - dists[i])
        return a + (b - a) * f to atan2(b.y - a.y, b.x - a.x)
    }

    /** [laps] laps at 40 m/s and 60 Hz; yaw anticlockwise from east, as [DeadReckoning.Heading.YawLeft] reads it. */
    private fun drive(
        laps: Int,
        yawNoise: Double = 0.0,
        pitAt: Double = Double.NaN,
        jumpAt: Double = Double.NaN,
        /** Seconds on the pit lane, still on track (the line is crossed there out of the pits). */
        pitLane: ClosedFloatingPointRange<Double>? = null,
        /** When a reset puts the car 20 m past the line, mid-lap. */
        resetToLineAt: Double = Double.NaN,
    ): List<IracingSample> {
        val random = Random(7)
        val speed = 40.0
        val dt = 1.0 / 60
        return (0 until (laps * length / speed / dt).toInt()).map { n ->
            val t = n * dt
            // A reset puts the car 500 m further on, without driving there.
            val raw = 300 + speed * t + if (jumpAt.isFinite() && t > jumpAt) 500.0 else 0.0
            val dist = if (resetToLineAt.isFinite() && t > resetToLineAt) {
                raw - (300 + speed * resetToLineAt) % length + 20
            } else {
                raw
            }
            val (xy, heading) = pointAt(dist)
            val g = frame.toGeo(xy)
            val inPit = pitAt.isFinite() && t in pitAt..pitAt + 20
            IracingSample(
                sessionTime = t, lat = g.lat, lon = g.lon, alt = 0.0, speedMs = speed, throttle = 1.0,
                brake = 0.0, steeringRad = 0.0, rpm = 9000.0, gear = 5.0, lap = 1.0 + (dist / length).toInt(),
                lapDist = dist % length, longAccel = 0.0, latAccel = 0.0, onTrack = !inPit,
                onPitRoad = inPit || pitLane?.contains(t) == true,
                yaw = heading + (random.nextDouble() * 2 - 1) * yawNoise, velocityX = speed, velocityY = 0.0,
            )
        }
    }

    /**
     * [laps] laps at 40 m/s along the middle and 60 Hz, the car [offset] metres left of the middle at
     * each lap distance; speed and yaw are those of the path the car really drives.
     */
    private fun driveOffset(laps: Int, offset: (lap: Int, dist: Double) -> Double): List<IracingSample> {
        val dt = 1.0 / 60
        fun at(n: Int): Xy {
            val dist = 300 + 40.0 * n * dt
            val (xy, heading) = pointAt(dist)
            val off = offset((dist / length).toInt(), dist % length)
            return xy + Xy(-sin(heading), cos(heading)) * off
        }
        return (0 until (laps * length / 40.0 / dt).toInt()).map { n ->
            val dist = 300 + 40.0 * n * dt
            val way = at(n + 1) - at(n)
            val g = frame.toGeo(at(n))
            IracingSample(
                sessionTime = n * dt, lat = g.lat, lon = g.lon, alt = 0.0, speedMs = way.length() / dt, throttle = 1.0,
                brake = 0.0, steeringRad = 0.0, rpm = 9000.0, gear = 5.0, lap = 1.0 + (dist / length).toInt(),
                lapDist = dist % length, longAccel = 0.0, latAccel = 0.0, onTrack = true, onPitRoad = false,
                yaw = atan2(way.y, way.x), velocityX = way.length() / dt, velocityY = 0.0,
            )
        }
    }

    @Test
    fun `a lap driven wider than the reference keeps its place across the track`() {
        // Laps 0 to 2 on the middle (the out-lap, the reference, one more); lap 3 moves 4 m left over
        // 100 m at 1000 m and stays there for 400 m, about ten seconds.
        val offset = { lap: Int, d: Double ->
            if (lap == 3 && d < 1500) ((d - 1000) / 100).coerceIn(0.0, 1.0) * 4 else 0.0
        }
        val dr = DeadReckoning(anchor)
        val placed = driveOffset(4, offset).map(dr::place)
        // Worked-out positions are true to the track's shape, not its place: compared with lap 2's.
        val middle = placed.filter { it.lap.toInt() - 1 == 2 && it.hasPosition }
        fun xy(s: IracingSample) = frame.toXy(s.lat, s.lon)
        val wide = placed.filter { it.lap.toInt() - 1 == 3 && it.lapDist in 1150.0..1450.0 }
        assertTrue(wide.isNotEmpty())
        for (s in wide) {
            val m = middle.minBy { abs(it.lapDist - s.lapDist) }
            val apart = (xy(s) - xy(m)).length()
            // Most of the 4 m kept ten seconds on (e^(-10/30) of it), not pulled back onto the middle as
            // the old pull did (under a metre left by here).
            assertTrue(apart in 2.5..4.5, "at ${s.lapDist}: $apart m from the middle")
        }
    }

    @Test
    fun `no positions until a whole lap is driven, then positions on every sample`() {
        val dr = DeadReckoning(anchor)
        val placed = drive(3).map(dr::place)
        val firstLap = placed.takeWhile { !it.hasPosition }
        assertTrue(firstLap.last().sessionTime > (length - 300) / 40, "the out-lap and the first whole lap give none")
        assertTrue(placed.drop(firstLap.size).all { it.hasPosition })
    }

    @Test
    fun `the right reading of yaw follows the track, the mirrored one does not`() {
        val results = PositionCheck.run(drive(4).asSequence(), anchor).associateBy { it.heading }
        assertTrue(results.getValue(DeadReckoning.Heading.YawLeft).rmsMeters < 2.0, "$results")
        assertTrue(results.getValue(DeadReckoning.Heading.YawRight).rmsMeters > 50.0, "$results")
        assertEquals(DeadReckoning.Heading.YawLeft, PositionCheck.run(drive(4).asSequence(), anchor).first().heading)
    }

    @Test
    fun `noise in the yaw stays close to the track`() {
        val result = PositionCheck.run(drive(4, yawNoise = Math.toRadians(1.0)).asSequence(), anchor)
            .single { it.heading == DeadReckoning.Heading.YawLeft }
        assertTrue(result.rmsMeters < 10.0, "$result")
    }

    @Test
    fun `after a stop in the pits the car is put back on the lap`() {
        val dr = DeadReckoning(anchor)
        val samples = drive(5, pitAt = 3.2 * length / 40)
        val placed = samples.map(dr::place)
        val inPit = placed.filter { !it.onTrack }
        assertTrue(inPit.isNotEmpty() && inPit.none { it.hasPosition })
        val after = placed.last()
        assertTrue(after.hasPosition)
        // The same turn as before the stop: the last point lies on the reference path drawn before it.
        val before = placed.filter { it.hasPosition && it.sessionTime < 3.2 * length / 40 }.map { frame.toXy(it.lat, it.lon) }
        val last = frame.toXy(after.lat, after.lon)
        assertTrue(before.minOf { (it - last).length() } < 5.0)
        assertFalse(after.lat.isNaN())
    }

    @Test
    fun `a reset that moves the car puts it back on the lap at once`() {
        val jumpAt = 3.5 * length / 40
        val results = PositionCheck.run(drive(5, jumpAt = jumpAt).asSequence(), anchor)
            .single { it.heading == DeadReckoning.Heading.YawLeft }
        assertTrue(results.maxMeters < 5.0, "$results")
    }

    @Test
    fun `the kept path puts the line at the anchor and gives the next session positions at once`() {
        var kept: TrackPath? = null
        val first = DeadReckoning(anchor, onPath = { kept = it })
        val firstPlaced = drive(3).map(first::place)
        val path = assertNotNull(kept, "the first whole lap made a path")
        assertTrue(path.points.first().length() < 1.0, "the line is at the anchor: ${path.points.first()}")

        val dir = kotlin.io.path.createTempDirectory("paths").toFile()
        TrackPaths(dir).save("ir-1", path)
        val loaded = assertNotNull(TrackPaths(dir).load("ir-1"))
        assertEquals(path.dists.size, loaded.dists.size)

        val second = DeadReckoning(anchor, known = loaded)
        val secondPlaced = drive(2).map(second::place)
        assertTrue(secondPlaced.drop(1).all { it.hasPosition }, "positions from the first sample")
        // Both drives are the same: where both have positions, they are the same place.
        val both = secondPlaced.indices.filter { secondPlaced[it].hasPosition && firstPlaced[it].hasPosition }
        assertTrue(both.size > 100, "both placed for a while")
        for (i in both) {
            val gap = (frame.toXy(firstPlaced[i].lat, firstPlaced[i].lon) - frame.toXy(secondPlaced[i].lat, secondPlaced[i].lon)).length()
            assertTrue(gap < 3.0, "gap $gap m at ${secondPlaced[i].sessionTime} s")
        }
    }

    @Test
    fun `the line is at the anchor, across the way the path goes there`() {
        val dr = DeadReckoning(anchor)
        assertNull(dr.line, "no line before the path")
        drive(2).forEach { dr.place(it) }
        val line = assertNotNull(dr.line)
        val left = frame.toXy(line.left)
        val right = frame.toXy(line.right)
        assertTrue(((left + right) * 0.5).length() < 1.0, "the line's middle is at the anchor: ${(left + right) * 0.5}")
        assertEquals(2 * SimTracks.HalfLineMeters, (left - right).length(), 0.5)
        // Driven left to right: the path's way at the line, turned a quarter to the left, points to the left end.
        val (_, heading) = pointAt(0.0)
        val way = Xy(cos(heading), sin(heading))
        val across = (left - right) * (1.0 / (left - right).length())
        assertTrue(abs(way.x * across.x + way.y * across.y) < 0.05, "across the way: $across vs $way")
        assertTrue(way.x * across.y - way.y * across.x > 0.95, "left is to the left: $across vs $way")
    }

    @Test
    fun `a lap that starts on the pit lane is not the reference`() {
        // The first crossing of the line, (length - 300) / 40 s in, is on the pit lane.
        val first = (length - 300) / 40
        val pitLane = first - 2..first + 2
        val two = DeadReckoning(anchor)
        drive(2, pitLane = pitLane).forEach { two.place(it) }
        assertFalse(two.ready, "the lap from the pit lane is left out")
        val three = DeadReckoning(anchor)
        drive(3, pitLane = pitLane).forEach { three.place(it) }
        assertTrue(three.ready, "the next whole lap on the track is the reference")
    }

    @Test
    fun `a reset to just past the line mid-lap does not end the reference lap`() {
        var kept: TrackPath? = null
        val dr = DeadReckoning(anchor, onPath = { kept = it })
        // 30 s (1200 m) into the lap after the first crossing, the car is put 20 m past the line.
        val first = (length - 300) / 40
        drive(4, resetToLineAt = first + 30).forEach { dr.place(it) }
        val path = assertNotNull(kept, "a whole lap later made the path")
        assertTrue(path.dists.last() > length - 50, "a whole lap: ${path.dists.last()} of $length m")
    }
}
