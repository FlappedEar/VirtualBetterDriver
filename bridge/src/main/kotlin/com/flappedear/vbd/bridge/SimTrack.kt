package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackLine
import com.flappedear.vbd.iracing.SessionFacts

/**
 * BetterDriver tracks for iRacing tracks (FBBD-493). A real track's start/finish line is set by the
 * driver; iRacing knows its own, and says when the car crosses it: the lap distance starts again from
 * zero. The line is placed there, across the car's direction of travel, so BetterDriver times the same
 * laps iRacing does and the coach has a lap to compare.
 */
object SimTracks {
    /** Half the start/finish line's width: wider than any iRacing track, narrower than BetterDriver allows. */
    const val HalfLineMeters = 15.0

    /** How far after the line the lap distance may be at the first sample of a new lap. */
    private const val MaxPastLineMeters = 100.0

    /** How much shorter the lap distance must get to count as a new lap, not noise. */
    private const val MinDropMeters = 200.0

    /** The id of [facts]' track: one per iRacing track id, which iRacing gives each layout of a place. */
    fun id(facts: SessionFacts): String {
        val prefix = facts.sim + "-"
        facts.trackId?.let { return "$prefix$it" }
        // Assetto Corsa names a place and its layout apart (FBBD-535); iRacing's id covers both.
        val layout = facts.trackConfigName?.takeIf { facts.sim != SessionFacts.Iracing && it.isNotBlank() }
        val name = listOfNotNull(facts.trackName ?: facts.trackDisplayName ?: "track", layout).joinToString("-")
            .lowercase().map { if (it.isLetterOrDigit() && it.code < MaxAscii) it else '-' }.joinToString("")
        return prefix + name.take(Track.MaxIdChars - prefix.length).trim('-').ifEmpty { "track" }
    }

    /**
     * The layout ([id]) of a BetterDriver track id: "ir-413" for "ir-413-f4" (FBBD-536), or an Assetto Corsa
     * layout [AcPlaces] knows (FBBD-538). Null for any other id, whose layout cannot be told from the car after it.
     */
    fun layoutOf(trackId: String): String? = LayoutId.find(trackId)?.value ?: AcPlaces.layoutOf(trackId)

    private val LayoutId = Regex("""^ir-\d+(?=-|$)""")

    /**
     * The id of the BetterDriver track the coach learns at: [facts]' track and car (FBBD-499), since
     * braking points and speeds belong to a car. The layout ([id]) is shared by every car.
     */
    fun coachId(facts: SessionFacts): String {
        val car = slug(facts.carName ?: return id(facts))
        return (id(facts) + "-" + car).take(Track.MaxIdChars).trim('-')
    }

    /** The name the driver sees for [coachId]: the track and the car. */
    fun coachName(facts: SessionFacts): String =
        (name(facts) + (facts.carName?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")).take(Track.MaxNameChars)

    private fun slug(text: String) =
        text.lowercase().map { if (it.isLetterOrDigit() && it.code < MaxAscii) it else '-' }.joinToString("")
            .replace(Regex("-+"), "-").trim('-')

    /** The name the driver sees: the track and its layout, as iRacing names them. */
    fun name(facts: SessionFacts): String = listOfNotNull(
        facts.trackDisplayName ?: facts.trackName,
        facts.trackConfigName?.takeIf { it.isNotBlank() },
    ).joinToString(" - ").ifEmpty { if (facts.sim == SessionFacts.Iracing) "iRacing track" else "sim track" }.take(Track.MaxNameChars)

    /**
     * The start/finish line, if the car crossed it between [before] and [after], two consecutive samples
     * on track and off pit road: the lap distance dropped from near the lap's length to near zero. It lies
     * [after]'s lap distance back along the way the car went, so the car crossed it left to right as
     * BetterDriver's [TrackLine] wants.
     */
    fun crossing(before: IracingSample, after: IracingSample): TrackLine? {
        val usable = listOf(before, after).all { it.onTrack && !it.onPitRoad && it.hasPosition && it.lapDist.isFinite() }
        if (!usable) return null
        if (after.lapDist > MaxPastLineMeters || before.lapDist - after.lapDist < MinDropMeters) return null
        val frame = LocalFrame(GeoPoint(after.lat, after.lon))
        val from = frame.toXy(before.lat, before.lon)
        val way = Xy(0.0, 0.0) - from
        val step = way.length()
        if (step == 0.0) return null
        val dir = way * (1.0 / step)
        val at = dir * -after.lapDist.coerceIn(0.0, step)
        // Left of the direction of travel, in east/north metres.
        val left = Xy(-dir.y, dir.x) * HalfLineMeters
        return TrackLine(frame.toGeo(at + left), frame.toGeo(at - left))
    }

    /**
     * A track for [facts] (its car's own, [coachId]) with [line] as its start/finish. It is found by its id, never by place, so its
     * radius is BetterDriver's largest: every corner of a long track, such as the Nordschleife, is in it.
     */
    fun track(facts: SessionFacts, line: TrackLine): Track = Track(
        id = coachId(facts),
        name = coachName(facts),
        center = GeoPoint((line.left.lat + line.right.lat) / 2, (line.left.lon + line.right.lon) / 2),
        layout = facts.trackConfigName.orEmpty().take(Track.MaxNameChars),
        radiusMeters = Track.MaxRadiusMeters,
        startFinish = line,
    )

    private const val MaxAscii = 128
}
