package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.GeoPoint

/**
 * Where Assetto Corsa layouts really are (FBBD-538). The game gives the car's place in the track's world
 * in metres and no GPS, so live positions are laid out around [AcSamples.DefaultAnchor], in a field in
 * Italy; a VBO file read over satellite images (Circuit Tools, RaceChrono) is written at the real track
 * instead, by where the world's origin really is and how the world is turned.
 */
object AcPlaces {
    /**
     * Zakręt Silesia Ring (zs_silesiaring, layout_1): a whole AC lap fitted to Arek's RaceChrono GPS of
     * 27 Sep 2026, turned and moved only: the world is not turned (0.05°), the origin at 50.527941 N,
     * 18.095713 E; the lap then lies 1.1 m rms (median 0.6 m) from the real laps.
     */
    private val known = mapOf(
        "ac-zs-silesiaring-layout-1" to TrackPlacement(
            anchor = AcSamples.DefaultAnchor,
            rotationRad = 0.0,
            east = 0.0,
            north = 0.0,
            rmsMeters = 1.1,
            source = "Silesia Ring GPS (RaceChrono, 27 Sep 2026)",
            at = GeoPoint(50.527941, 18.095713),
        ),
    )

    /** The layout of an Assetto Corsa track id this knows: "ac-zs-silesiaring-layout-1" for its car's track too. */
    fun layoutOf(trackId: String): String? = known.keys.firstOrNull { trackId == it || trackId.startsWith("$it-") }

    /** Where [trackId]'s layout really is, if known. */
    fun of(trackId: String): TrackPlacement? = layoutOf(trackId)?.let(known::get)
}
