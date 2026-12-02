package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.vbd.bridge.LiveVbo
import com.flappedear.vbd.bridge.TrackPlacement
import com.flappedear.vbd.bridge.TrackPlacements
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * FBBD-536: a sim track's VBO files lie on the real place. iRacing's Yaw is in the track's own frame
 * (TrackNorthOffset) and live positions start at the track's anchor, so the kept sessions are turned
 * and moved against the map; the files are placed back.
 */
class TrackPlacementTest {
    @TempDir
    lateinit var dir: File

    /** Hungaroring's TrackNorthOffset. */
    private val north = 2.2351

    private fun driven(store: SimStore, live: Boolean = false): Drive =
        IbtReplay.replay(OvalLaps.ibt(4, startDate = 1_764_582_000L, yaw = true, northOffset = north), 0.0, store.paths) { facts, utc ->
            Drive(
                store, facts, utc, CoachSettings(verbosity = Verbosity.Off), null, "clip", "test", realTime = false,
                liveDir = if (live) store.liveDir else null,
            )
        }

    /** The data rows' positions of a VBO file, as degrees north and east. */
    private fun positions(file: File): List<GeoPoint> {
        val lines = file.readLines()
        val names = lines[lines.indexOf("[column names]") + 1].split(' ')
        val lat = names.indexOf("lat")
        val lon = names.indexOf("long")
        return lines.drop(lines.indexOf("[data]") + 1).filter { it.isNotBlank() }.map { row ->
            val v = row.trim().split(Regex(" +"))
            GeoPoint(v[lat].toDouble() / 60, -v[lon].toDouble() / 60)
        }.filter { it.lat != 0.0 }
    }

    @Test
    fun `measured from an ibt file, the VBO file lies on the real track`() {
        val store = SimStore(File(dir, "data"))
        val made = assertNotNull(driven(store).finish())
        val turned = assertNotNull(store.paths.placement("ir-4242"), "turned by the track's north at the drive")
        assertFalse(turned.measured)
        assertEquals(Math.PI / 2 - north, turned.rotationRad, 1e-9)

        val telemetry = File(dir, "telemetry").apply { mkdirs() }
        File(telemetry, "oval.ibt").writeBytes(OvalLaps.bytes(3, startDate = 1_764_000_000L, yaw = true, northOffset = north))
        val said = TrackPlacements.measure(store.paths, telemetry)
        assertTrue(said.single().contains("placed"), "$said")
        val placed = assertNotNull(store.paths.placement("ir-4242"))
        assertTrue(placed.measured)
        assertEquals(Math.toDegrees(Math.PI / 2 - north), Math.toDegrees(placed.rotationRad), 0.5)
        assertTrue(placed.rmsMeters < 2.0, "rms ${placed.rmsMeters}")

        val out = File(dir, "s.vbo")
        SessionExport.vbo(store, made.id, out)
        val points = positions(out)
        assertTrue(points.size > 100)
        val worst = points.maxOf { OvalLaps.fromCentre(it.lat, it.lon) }
        assertTrue(worst < 3.0, "every position on the oval, worst $worst m")
        assertTrue(out.readText().contains("placed on the real track from oval.ibt"))
    }

    @Test
    fun `without an ibt file the track is turned the right way, its line at the anchor`() {
        val store = SimStore(File(dir, "data"))
        val made = assertNotNull(driven(store).finish())
        val out = File(dir, "s.vbo")
        SessionExport.vbo(store, made.id, out)
        // Moved by where the line really is from the anchor, the shape lies on the oval.
        val anchor = GeoPoint(OvalLaps.anchorLat(), OvalLaps.anchorLon())
        val frame = LocalFrame(anchor)
        val line = Xy(-OvalLaps.Anchor.first, -OvalLaps.Radius - OvalLaps.Anchor.second)
        val worst = positions(out).maxOf { p ->
            val g = frame.toGeo(frame.toXy(p) + line)
            OvalLaps.fromCentre(g.lat, g.lon)
        }
        assertTrue(worst < 3.0, "the oval's shape and turn, worst $worst m")
        assertTrue(out.readText().contains("turned -38.1 deg by the track's north"))
    }

    @Test
    fun `the live file is placed and its heading is clockwise from north`() {
        val store = SimStore(File(dir, "data"))
        assertNotNull(driven(store).finish())
        val telemetry = File(dir, "telemetry").apply { mkdirs() }
        File(telemetry, "oval.ibt").writeBytes(OvalLaps.bytes(3, startDate = 1_764_000_000L, yaw = true, northOffset = north))
        TrackPlacements.measure(store.paths, telemetry)

        val d = driven(store, live = true)
        val file = assertNotNull(d.liveFile)
        d.finish()
        val lines = file.readLines()
        val names = lines[lines.indexOf("[column names]") + 1].split(' ')
        val rows = lines.drop(lines.indexOf("[data]") + 1).filter { it.isNotBlank() }.map { it.trim().split(Regex(" +")) }
            .filter { it[names.indexOf("lat")].toDouble() != 0.0 && it[names.indexOf("velocity")].toDouble() > 30 }
        val worst = positions(file).maxOf { OvalLaps.fromCentre(it.lat, it.lon) }
        assertTrue(worst < 3.0, "live positions on the oval, worst $worst m")
        // Heading against the way the positions go, on rows a second apart.
        val frame = LocalFrame(GeoPoint(50.0, 19.0))
        fun at(r: List<String>) = frame.toXy(r[names.indexOf("lat")].toDouble() / 60, -r[names.indexOf("long")].toDouble() / 60)
        var checked = 0
        for (i in 0 until rows.size - 60 step 60) {
            val a = at(rows[i])
            val b = at(rows[i + 1])
            if ((b - a).length() < 0.3) continue
            val bearing = (Math.toDegrees(atan2(b.x - a.x, b.y - a.y)) + 360) % 360
            val heading = rows[i][names.indexOf("heading")].toDouble()
            val diff = abs(((bearing - heading + 540) % 360) - 180)
            assertTrue(diff < 3.0, "heading $heading against the way driven $bearing")
            checked++
        }
        assertTrue(checked > 10)
        assertTrue(LiveVbo.comments(com.flappedear.vbd.iracing.SessionFacts.of(OvalLaps.yaml(place = " TrackNorthOffset: 2.2351 rad\n")))
            .contains("TrackNorthOffset: 2.2351 rad"))
    }

    @Test
    fun `a piece of the lap is not enough to place the track`() {
        // Codex review of #29: 40 m of a 1 km lap fits a turn a different line makes.
        val dists = DoubleArray(1001) { it.toDouble() }
        val path = com.flappedear.vbd.bridge.TrackPath(dists, dists.map { Xy(it, 0.0) })
        val anchor = GeoPoint(47.0, 19.0)
        val frame = LocalFrame(anchor)
        fun real(range: IntRange) = range.map { d -> d.toDouble() to frame.toGeo(Xy(d.toDouble(), 2.0 * (d - range.first) / 40)) }
        assertEquals(null, TrackPlacement.fit(anchor, path, real(500..540)))
        val whole = assertNotNull(TrackPlacement.fit(anchor, path, (0..1000).map { it.toDouble() to frame.toGeo(Xy(it.toDouble(), 5.0)) }))
        assertEquals(0.0, whole.rotationRad, 1e-9)
        assertEquals(5.0, whole.north, 1e-6)
    }

    @Test
    fun `a session's layout from its track id`() {
        assertEquals("ir-413", com.flappedear.vbd.bridge.SimTracks.layoutOf("ir-413-superformula-lights"))
        assertEquals("ir-413", com.flappedear.vbd.bridge.SimTracks.layoutOf("ir-413"))
        assertEquals(null, com.flappedear.vbd.bridge.SimTracks.layoutOf("ir-4130x"))
        assertEquals(null, com.flappedear.vbd.bridge.SimTracks.layoutOf("silesia-ring"))
    }

    @Test
    fun `iRacing's north turns a track as measured at three real ones`() {
        // From .ibt files on the sim PC (2026-12-02): the way from the line to 1000 m along the kept
        // path, and the same way in the file's Lat/Lon, in east, north metres.
        data class Real(val north: Double, val path: Xy, val real: Xy)
        val tracks = listOf(
            Real(2.2351, Xy(-325.3277, 126.0793), Xy(-176.3, 298.8)), // Hungaroring
            Real(3.8816, Xy(-779.7020, 290.6648), Xy(737.9, 380.3)), // Silverstone Arena GP
            Real(1.5876, Xy(701.1646, 1.5397), Xy(699.1, -10.0)), // Red Bull Ring North
        )
        for (t in tracks) {
            val p = TrackPlacement.fromNorth(GeoPoint(47.0, 19.0), t.north)
            val placed = p.place(t.path) - p.place(Xy(0.0, 0.0))
            assertTrue((placed - t.real).length() < 6.0, "turned by the north: $placed, real ${t.real}")
        }
    }
}
