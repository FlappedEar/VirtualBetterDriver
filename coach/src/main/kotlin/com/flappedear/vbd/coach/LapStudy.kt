package com.flappedear.vbd.coach

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.analyzeSession
import com.flappedear.betterdriver.analysis.compare.ChartPoint
import com.flappedear.betterdriver.analysis.compare.compareLaps
import com.flappedear.betterdriver.analysis.compare.speedByDistance
import com.flappedear.betterdriver.analysis.corners.CornerTraceLeadMeters
import com.flappedear.betterdriver.analysis.corners.CornerTraceTailMeters
import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.data.lowerBound
import com.flappedear.betterdriver.analysis.data.upperBound
import com.flappedear.betterdriver.analysis.driving.DrivingStateRun
import com.flappedear.betterdriver.analysis.geo.MetricPoint
import com.flappedear.betterdriver.analysis.map.MapCorner
import com.flappedear.betterdriver.analysis.map.MapPoint
import com.flappedear.betterdriver.analysis.map.lapMap
import com.flappedear.betterdriver.analysis.progress.ProgressSegment
import com.flappedear.betterdriver.analysis.progress.progressAtTime
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.analysis.review.trackFor
import com.flappedear.betterdriver.analysis.segments.TrackSegmentType
import com.flappedear.betterdriver.analysis.vehicle.VehicleChannel
import com.flappedear.betterdriver.analysis.vehicle.vehicleChannel
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.timing.track.Track

/** One channel of a lap by distance on the session's axis, in runs: a gap starts a new run. */
typealias Trace = List<List<ChartPoint>>

/**
 * One lap of a [LapStudy]: its line on the map ([line], metres east and north of the axis origin, each
 * point with its distance, speed and, for the studied lap, the time gained or lost there) and its
 * channels by distance: speed (km/h), throttle and brake (%), the steering wheel (degrees, positive left),
 * the engine (rev/min) and the gear (FBBD-543: 0 neutral, -1 reverse; a whole number, to be drawn in steps).
 * A channel the session lacks is empty.
 */
data class StudyLap(
    val index: Int,
    val number: Int,
    val seconds: Double,
    val line: List<List<MapPoint>>,
    val speed: Trace,
    val throttle: Trace,
    val brake: Trace,
    val steering: Trace,
    val states: List<DrivingStateRun>,
    val rpm: Trace = emptyList(),
    val gear: Trace = emptyList(),
)

/** A corner or straight timed on both laps; [mine] and [reference] are null where it is not fully covered. */
data class StudySector(
    val id: String,
    val name: String,
    val corner: Boolean,
    val startMeters: Double,
    val endMeters: Double,
    val mine: Double?,
    val reference: Double?,
    /** The Corner Analyzer's measured minimum on the studied lap, only when it resolved a location. */
    val minimumSpeed: ChartPoint? = null,
) {
    /** Studied lap minus reference (positive: lost); null without both. */
    val diff: Double? get() = if (mine != null && reference != null) mine - reference else null

    /** The window the corner's close-up shows: the braking before it and the drive out of it. */
    fun window(lengthMeters: Double): ClosedFloatingPointRange<Double> {
        val end = if (endMeters >= startMeters) endMeters else endMeters + lengthMeters
        return (startMeters - CornerTraceLeadMeters)..(end + CornerTraceTailMeters)
    }
}

/**
 * Two laps side by side by distance (FBBD-527), from BetterDriver's own analysis as the phone's Compare
 * and Map tabs read it: the studied lap ([mine]) against a [reference] lap, the time delta along the lap
 * ([delta], positive: behind), both lines on the map over the track [outline], the corners, the corner and
 * straight times of both laps, and their pedals and steering wheel, which the phone does not chart.
 */
data class LapStudy(
    val lengthMeters: Double,
    val mine: StudyLap,
    val reference: StudyLap,
    val delta: Trace,
    val outline: List<MetricPoint>,
    val closed: Boolean,
    val mapCorners: List<MapCorner>,
    val sectors: List<StudySector>,
) {
    val corners: List<StudySector> get() = sectors.filter { it.corner }
}

/** The analysis a [LapStudy] is read from: worked out once per session, when first needed. */
class LapStudies internal constructor(private val analysis: SessionAnalysis?, private val session: TelemetrySession?) {
    /** Timed lap [mine] against timed lap [reference] (indices as [SessionReport.laps]); null without an axis. */
    fun of(mine: Int, reference: Int): LapStudy? {
        val a = analysis ?: return null
        val s = session ?: return null
        return lapStudy(a, s, mine, reference)
    }

    companion object {
        /**
         * The same analysis [com.flappedear.betterdriver.analysis.review.reviewSession] makes of [data] at
         * its track: the review keeps its analysis to itself, and the pedals need it.
         */
        fun of(data: SessionData, tracks: List<Track>): LapStudies {
            val track = trackFor(data, tracks) ?: return LapStudies(null, null)
            val session = telemetrySessionOf(data, track)
            return LapStudies(analyzeSession(session, identity = track.identity), session)
        }
    }
}

/** Most points kept of one channel of one lap. */
private const val MaxTracePoints = 1500
private const val Percent = 100.0

@Suppress("ReturnCount")
internal fun lapStudy(analysis: SessionAnalysis, session: TelemetrySession, mine: Int, reference: Int): LapStudy? {
    val axis = analysis.axis ?: return null
    val laps = analysis.laps.timedLaps
    if (mine !in laps.indices || reference !in laps.indices) return null
    val comparison = compareLaps(analysis, session, reference, mine) ?: return null
    val mineMap = lapMap(analysis, session, mine, comparison)
    val refMap = lapMap(analysis, session, reference)
    val throttle = session.channel(Aliases.THROTTLE) ?: session.channels["throttle"]
    val brake = session.channel(Aliases.BRAKE) ?: session.channels["brake"]
    val steering = vehicleChannel(session, VehicleChannel.SteeringAngle) ?: session.channels["steering_angle"]
    // Recorded by every sim since FBBD-492 ("rpm", "gear"), so far not charted (FBBD-543).
    val rpm = vehicleChannel(session, VehicleChannel.Rpm) ?: session.channels["rpm"]
    val gear = session.channels["gear"]
    fun lap(i: Int, line: List<List<MapPoint>>) = StudyLap(
        index = i,
        number = laps[i].number,
        seconds = laps[i].durationSeconds,
        line = line,
        speed = speedByDistance(session, analysis.traces[i]),
        throttle = byDistance(throttle, analysis.traces[i], scale = percentScale(throttle)),
        brake = byDistance(brake, analysis.traces[i], scale = percentScale(brake)),
        steering = byDistance(steering, analysis.traces[i]),
        states = analysis.drivingStates.getOrNull(i)?.runs.orEmpty(),
        rpm = byDistance(rpm, analysis.traces[i]),
        gear = gearByDistance(gear, analysis.traces[i]),
    )
    val times = analysis.lapTimes
    val sectors = analysis.segments?.segments.orEmpty().map { seg ->
        val minimum = analysis.cornerMetrics[seg.id]?.getOrNull(mine)?.speeds?.minimum
        StudySector(
            id = seg.id,
            name = seg.name,
            corner = seg.type == TrackSegmentType.Corner,
            startMeters = seg.startProgressMeters,
            endMeters = seg.endProgressMeters,
            mine = times.getOrNull(mine)?.sector(seg.id)?.seconds,
            reference = times.getOrNull(reference)?.sector(seg.id)?.seconds,
            minimumSpeed = minimum?.value?.let { speed -> ChartPoint(minimum.progressMeters, speed) },
        )
    }
    val map = mineMap ?: refMap
    return LapStudy(
        lengthMeters = axis.lengthMeters,
        mine = lap(mine, mineMap?.runs.orEmpty()),
        reference = lap(reference, refMap?.runs.orEmpty()),
        delta = comparison.delta,
        outline = map?.outline.orEmpty(),
        closed = map?.closed ?: true,
        mapCorners = map?.corners.orEmpty(),
        sectors = sectors,
    )
}

/** [channel] along a lap's projection, thinned evenly to at most [maxPoints], as the core reads the speed. */
@Suppress("NestedBlockDepth")
internal fun byDistance(
    channel: TelemetryChannel?,
    trace: List<ProgressSegment>,
    maxPoints: Int = MaxTracePoints,
    scale: Double = 1.0,
): Trace {
    if (channel == null) return emptyList()
    val total = trace.sumOf { it.samples.size }
    val stride = maxOf(1, (total + maxPoints - 1) / maxPoints)
    val runs = mutableListOf<List<ChartPoint>>()
    var ordinal = 0
    for (segment in trace) {
        var run = mutableListOf<ChartPoint>()
        for (sample in segment.samples) {
            if (ordinal++ % stride != 0 && sample !== segment.samples.last()) continue
            val v = if (sample.valid) channel.valueAt(sample.telemetryTime) else null
            if (v == null || !v.isFinite()) {
                if (run.isNotEmpty()) runs += run
                run = mutableListOf()
            } else {
                run += ChartPoint(sample.progressMeters, v * scale)
            }
        }
        if (run.isNotEmpty()) runs += run
    }
    return runs
}

/** FBBD-543. Project actual shifts, including short neutral selections between two GPS fixes. */
internal fun gearByDistance(channel: TelemetryChannel?, trace: List<ProgressSegment>): Trace {
    if (channel == null || channel.sampleCount == 0) return emptyList()
    val times = channel.timestamps
    val gears = channel.values
    val gap = channel.gapThreshold()
    fun valid(i: Int) = gears[i].isFinite() && gears[i] >= -1 && gears[i] == kotlin.math.floor(gears[i])

    return buildList {
        for (segment in trace) {
            val fixes = segment.samples
            if (fixes.isEmpty()) continue
            val start = fixes.first().telemetryTime
            val end = fixes.last().telemetryTime
            // Include the samples bracketing the lap boundaries, but never extend a gear across a gap.
            var i = (lowerBound(times, start) - 1).coerceAtLeast(0)
            val limit = (lowerBound(times, end) + 1).coerceAtMost(times.size)
            val projection = listOf(segment)
            while (i < limit) {
                val first = i++
                if (!valid(first)) continue
                while (i < limit && valid(i) && times[i] - times[i - 1] <= gap) i++
                val last = i - 1
                val from = maxOf(start, times[first])
                val to = minOf(end, times[last])
                if (to < from) continue
                val run = mutableListOf<ChartPoint>()
                fun append(time: Double, value: Double) {
                    val meters = progressAtTime(projection, time) ?: return
                    val point = ChartPoint(meters, value)
                    if (run.lastOrNull()?.distanceMeters == meters) run[run.lastIndex] = point else run.add(point)
                }
                val held = upperBound(times, from, first, i) - 1
                append(from, gears[held])
                var value = gears[held]
                for (j in held + 1..last) {
                    if (times[j] > to) break
                    if (gears[j] == value) continue
                    value = gears[j]
                    append(times[j], value)
                }
                append(to, value)
                if (run.isNotEmpty()) add(run)
            }
        }
    }
}

/**
 * What a pedal [channel]'s values are multiplied by to read 0..100 %, decided once for the whole channel so
 * both laps share a scale: 1 for a channel in "%" (as VBD records them), else 100 when the whole recording
 * stays within 0..1 (a pedal recorded as a share).
 */
internal fun percentScale(channel: TelemetryChannel?): Double {
    if (channel == null || "%" in channel.unit) return 1.0
    val top = channel.values.filter { it.isFinite() }.maxOrNull() ?: return 1.0
    return if (top <= 1.0 + ShareTolerance) Percent else 1.0
}

private const val ShareTolerance = 1e-6

/** The value at [meters], held until the next sample for a stepped channel and null off its runs. */
@JvmOverloads
fun valueAt(trace: Trace, meters: Double, stepped: Boolean = false): Double? {
    for (run in trace) {
        if (run.isEmpty() || meters < run.first().distanceMeters || meters > run.last().distanceMeters) continue
        val i = run.indexOfFirst { it.distanceMeters >= meters }
        if (i <= 0) return run[0].value
        val a = run[i - 1]
        val b = run[i]
        if (stepped) return if (meters == b.distanceMeters) b.value else a.value
        val span = b.distanceMeters - a.distanceMeters
        return if (span <= 0) b.value else a.value + (b.value - a.value) * (meters - a.distanceMeters) / span
    }
    return null
}
