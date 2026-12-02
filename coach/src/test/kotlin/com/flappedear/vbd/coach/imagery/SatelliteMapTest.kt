package com.flappedear.vbd.coach.imagery

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.Xy
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SatelliteMapTest {
    /** One grey tile, the one under the origin; every other is not on this PC. Counts each look. */
    private class OneTile(val home: TileId) : SatelliteTiles {
        override val provider = "test"
        override val zoom = home.z
        override val imagePx = 512
        val looks = HashMap<TileId, Int>()

        override fun cached(id: TileId): IntArray? {
            looks.merge(id, 1, Int::plus)
            return if (id == home) IntArray(imagePx * imagePx) { 0x555555 } else null
        }

        override fun fetch(id: TileId) = Unit
    }

    @Test
    fun `each tile is looked for once, there or not`() {
        val origin = GeoPoint(50.0, 19.0)
        // A square 600 m a side: far more tiles in its box than on its line.
        val trace = listOf(Xy(0.0, 0.0), Xy(600.0, 0.0), Xy(600.0, 600.0), Xy(0.0, 600.0))
        val probe = OneTile(TileId(17, 0, 0))
        val home = SatelliteMap.tilesFor(origin, listOf(Xy(0.0, 0.0)), probe, margin = 0.0).single()
        val tiles = OneTile(home)
        val raster = assertNotNull(SatelliteMap.raster(origin, trace, tiles))
        assertTrue(tiles.looks.size > 4, "the box spans many tiles: ${tiles.looks.size}")
        assertEquals(setOf(1), tiles.looks.values.toSet(), "once each")
        assertEquals(0x555555, raster.at(0.0, 0.0))
    }
}
