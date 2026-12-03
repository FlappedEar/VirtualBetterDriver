package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AcPlacesTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `an AC lap at Silesia Ring is written at the real track, not in Italy`() {
        val p = assertNotNull(AcPlaces.of("ac-zs-silesiaring-layout-1-ks-ferrari-sf70h"))
        val origin = p.place(AcSamples.DefaultAnchor.lat, AcSamples.DefaultAnchor.lon)
        assertEquals(50.527941, origin.lat, 1e-6)
        assertEquals(18.095713, origin.lon, 1e-6)
        // The start/finish of the AC lap (x 147.6, z -70.2): east = x, north = -z, kept in metres.
        val game = LocalFrame(AcSamples.DefaultAnchor).toGeo(Xy(147.6, 70.2))
        val placed = LocalFrame(GeoPoint(50.527941, 18.095713)).toXy(p.place(game.lat, game.lon))
        assertEquals(147.6, placed.x, 0.01)
        assertEquals(70.2, placed.y, 0.01)
    }

    @Test
    fun `its layout is the place's, for every car, and other AC tracks have none`() {
        assertEquals("ac-zs-silesiaring-layout-1", SimTracks.layoutOf("ac-zs-silesiaring-layout-1-ks-toyota-gt86"))
        assertNull(AcPlaces.of("ac-ks-brands-hatch-indy"))
        assertEquals("ir-413", SimTracks.layoutOf("ir-413-fia-f4"))
    }

    @Test
    fun `a placement kept on disk keeps where its anchor really is`() {
        val p = assertNotNull(AcPlaces.of("ac-zs-silesiaring-layout-1"))
        val file = File(dir, "x.place")
        p.write(file)
        assertEquals(p, TrackPlacement.read(file))
        assertEquals(p, TrackPaths(dir).placement("ac-zs-silesiaring-layout-1"))
    }
}
