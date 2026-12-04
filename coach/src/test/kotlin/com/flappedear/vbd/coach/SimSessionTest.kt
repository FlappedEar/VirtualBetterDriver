package com.flappedear.vbd.coach

import com.flappedear.betterdriver.coach.CoachLanguage
import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.CoachVoiceOut
import com.flappedear.betterdriver.coach.CueEngine
import com.flappedear.betterdriver.coach.CueSound
import com.flappedear.betterdriver.coach.CueSoundStart
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.coach.savedTrackId
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.geo.distanceMeters
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackLine
import com.flappedear.betterdriver.timing.map.WebMercator
import com.flappedear.betterdriver.timing.map.WorldPx
import com.flappedear.betterdriver.timing.venue.EdgeBasis
import com.flappedear.vbd.bridge.IracingSample
import com.flappedear.vbd.coach.imagery.SatelliteTiles
import com.flappedear.vbd.coach.imagery.TileId
import com.flappedear.vbd.bridge.SimTracks
import com.flappedear.vbd.iracing.SessionFacts
import com.flappedear.betterdriver.coach.CoachFix
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SimSessionTest {
    @TempDir
    lateinit var dir: File

    /** Says nothing, keeps what it was asked to say. */
    private class Heard : CoachVoiceOut {
        val said: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override val speaking = false

        override fun say(text: String, sound: CueSound): Boolean {
            said += text
            sound.started(CueSoundStart(0, "clip", "headset", "test"))
            sound.ended(0, "done")
            return true
        }
    }

    private fun drive(store: SimStore, laps: Int, day: Int, voice: CoachVoiceOut? = null, verbosity: Verbosity = Verbosity.Full) =
        IbtReplay.replay(OvalLaps.ibt(laps, startDate = 1_764_582_000L + day * 86_400L), speed = 0.0) { facts, utc ->
            Drive(
                store, facts, utc, CoachSettings(verbosity = verbosity, language = CoachLanguage.English), voice,
                "clip", "test", realTime = false,
            )
        }

    private fun sample(t: Double, x: Double, y: Double, lapDist: Double) = IracingSample(
        sessionTime = t, lat = 50.0 + y / 111_320.0, lon = 19.0 + x / (111_320.0 * Math.cos(Math.toRadians(50.0))),
        alt = 0.0, speedMs = 40.0, throttle = 1.0, brake = 0.0, steeringRad = 0.0, rpm = 7000.0, gear = 4.0,
        lap = 1.0, lapDist = lapDist, longAccel = 0.0, latAccel = 0.0, onTrack = true, onPitRoad = false,
    )

    @Test
    fun `the start line is where the lap distance starts again, across the way the car goes`() {
        // Eastwards, 2 m past the line at the second sample.
        val line = assertNotNull(SimTracks.crossing(sample(1.0, -1.0, 0.0, 3997.0), sample(1.1, 2.0, 0.0, 2.0)))
        val middle = GeoPoint((line.left.lat + line.right.lat) / 2, (line.left.lon + line.right.lon) / 2)
        assertTrue(distanceMeters(middle, GeoPoint(50.0, 19.0)) < 0.01, "the line is at x = 0")
        assertEquals(2 * SimTracks.HalfLineMeters, line.widthMeters, 0.01)
        // Going east, left is north.
        assertTrue(line.left.lat > line.right.lat)
        assertEquals(line.left.lon, line.right.lon, 1e-9)
    }

    @Test
    fun `no line without a new lap, or in the pits`() {
        assertNull(SimTracks.crossing(sample(1.0, 0.0, 0.0, 500.0), sample(1.1, 3.0, 0.0, 503.0)))
        assertNull(SimTracks.crossing(sample(1.0, 0.0, 0.0, 3997.0), sample(1.1, 3.0, 0.0, 2.0).copy(onPitRoad = true)))
    }

    @Test
    fun `iRacing track ids name the track, its layout the name`() {
        val facts = SessionFacts.of(OvalLaps.yaml(17))
        assertEquals("ir-17", SimTracks.id(facts))
        assertEquals("Test Oval - Full", SimTracks.name(facts))
        assertEquals("ir-17-test-car", SimTracks.coachId(facts))
        assertEquals("Test Oval - Full (Test Car)", SimTracks.coachName(facts))
    }

    @Test
    fun `a kept drive's VBO file is named by the track it was saved on, as the re-export names it (FBBD-539)`() {
        val store = SimStore(dir)
        val made = assertNotNull(drive(store, laps = 4, day = 0).finish())
        val name = SessionExport.fileName(store, made.id)
        assertEquals(SessionExport.fileName(store.tracks.all().single().name, made.id), name)
        assertEquals(false, " · " in name, "no layout added after the track's own name")
    }

    @Test
    fun `a drive makes the track at the first lap and is kept as a timed session there`() {
        val store = SimStore(dir)
        val d = drive(store, laps = 4, day = 0)
        val track = assertNotNull(d.track)
        assertEquals("ir-4242-test-car", track.id, "the coach learns per track and car")
        val made = assertNotNull(d.finish())
        assertEquals("ir-4242-test-car", store.sessions.read(made.id).savedTrackId())
        assertEquals(listOf(track.id), store.tracks.all().map { it.id })
        val reference = assertNotNull(store.library.reference(track), "the first session is the reference")
        assertEquals(2, reference.corners.size, "two hairpins: ${reference.corners}")
    }

    @Test
    fun `the next drive at the track is coached`() {
        val store = SimStore(dir)
        assertNotNull(drive(store, laps = 4, day = 0).finish())
        val voice = Heard()
        val d = drive(store, laps = 4, day = 1, voice = voice)
        assertNotNull(d.finish())
        assertEquals(2, store.sessions.list().size)
        assertTrue(voice.said.isNotEmpty(), "the coach said something")
        val log = File(store.coachLogDir, "${d.id}.log")
        assertTrue(log.isFile && log.readText().isNotBlank(), "the coach's events are logged")
    }

    @Test
    fun `a drive that makes its track times the first whole lap, as a drive at a known track does (FBBD-542)`() {
        val store = SimStore(dir)
        val first = drive(store, laps = 4, day = 0, voice = Heard())
        assertNotNull(first.finish())
        Thread.sleep(1_100) // Drive ids are to the second.
        val next = drive(store, laps = 4, day = 1, voice = Heard())
        assertNotNull(next.finish())
        fun lapTimes(d: Drive) = File(store.coachLogDir, "${d.id}.log").readLines().count { "kind=LapTime" in it }
        assertTrue(lapTimes(next) > 0, "laps are timed at a known track")
        assertEquals(lapTimes(next), lapTimes(first), "no lap lost to the track being made at the line")
    }

    @Test
    fun `the model line observes at a layout with laps - its map made from them`() {
        val store = SimStore(dir)
        val first = drive(store, laps = 4, day = 0, voice = Heard())
        assertNotNull(first.finish())
        val none = File(store.coachLogDir, "${first.id}.log").readLines().filter { "coach_model_map" in it }
        assertTrue(none.single().endsWith("no venue map: too few whole laps at the layout"), "$none")
        Thread.sleep(1_100) // Drive ids are to the second.
        val d = drive(store, laps = 4, day = 1, voice = Heard())
        assertNotNull(d.finish())
        val map = File(store.coachLogDir, "${d.id}.log").readLines().filter { "coach_model_map" in it }
        assertTrue(map.single().contains("venue=sim-ir-4242 ") && map.single().endsWith("edges=driven"), "$map")
        val venues = SimVenues(store).dir("ir-4242")
        assertEquals(1, venues.listFiles()!!.count { it.name.endsWith(".venue.json") }, "one map, in the layout's own folder")
        // A replay of an older drive, added later, still makes the map again (Codex review of #22).
        val track = store.tracks.all().first()
        val made = assertNotNull(SimVenues(store).refresh("ir-4242", track, 0L).venue)
        assertNotNull(drive(store, laps = 4, day = -5).finish())
        val again = assertNotNull(SimVenues(store).refresh("ir-4242", track, 1L).venue)
        assertEquals(0L, made.createdUtcMillis)
        assertEquals(1L, again.createdUtcMillis, "made again, not the kept map")
    }

    /**
     * Satellite images of the oval (FBBD-529): grey tarmac [halfWidth] either side of its centre line,
     * [shiftNorth] metres north of where iRacing has it, on grass. A tile is on this PC once fetched.
     */
    private class OvalImages(val halfWidth: Double = 6.0, val shiftNorth: Double = 0.0) : SatelliteTiles {
        override val provider = "test images"
        override val zoom = 17
        override val imagePx = 512
        val fetched: MutableSet<TileId> = Collections.synchronizedSet(HashSet())
        private val made = HashMap<TileId, IntArray>()

        override fun cached(id: TileId): IntArray? = if (id !in fetched) null else made.getOrPut(id) {
            IntArray(imagePx * imagePx) { i ->
                val g = WebMercator.toGeo(WorldPx(id.x * imagePx + i % imagePx + 0.5, id.y * imagePx + i / imagePx + 0.5), zoom + 1.0)
                val off = OvalLaps.fromCentre(g.lat - shiftNorth / 111_320.0, g.lon)
                if (off <= halfWidth) 0x555555 else 0x2E6B2E
            }
        }

        override fun fetch(id: TileId) {
            fetched += id
        }
    }

    @Test
    fun `with satellite images the map's edges are read from them - once fetched, and only when the laps fit`() {
        val store = SimStore(dir)
        assertNotNull(drive(store, laps = 4, day = 0).finish())
        assertNotNull(drive(store, laps = 4, day = 1).finish())
        val track = store.tracks.all().first()
        val images = OvalImages()
        val venues = SimVenues(store, images)
        val pending = venues.refresh("ir-4242", track, 0L)
        assertEquals(EdgeBasis.Driven, assertNotNull(pending.venue).corridors.first().edgeBasis, "driven until the images are here")
        assertTrue(pending.edges.startsWith("driven (images pending") && pending.missing.isNotEmpty(), pending.edges)
        assertEquals(pending.missing.size, venues.fetch(pending.missing))
        val read = venues.refresh("ir-4242", track, 1L)
        assertTrue(read.edges.startsWith("image inside="), read.edges)
        val venue = assertNotNull(read.venue)
        assertTrue(venue.corridors.all { it.edgeBasis == EdgeBasis.Image })
        val widths = venue.corridors.flatMap { it.left + it.right }
        assertEquals(6.0, widths.sorted()[widths.size / 2], 1.0, "the painted tarmac's half width")
        // Kept, not read again, while the sessions are the same.
        val kept = venues.refresh("ir-4242", track, 2L)
        assertEquals(1L, assertNotNull(kept.venue).createdUtcMillis)
        assertEquals(read.edges, kept.edges)
        // Images placed 15 m off iRacing's positions: the laps do not fit them, the driven edges stay.
        val off = OvalImages(shiftNorth = 15.0).also { it.fetched += pending.missing }
        val apart = SimVenues(store, off).also { File(it.dir("ir-4242"), "sessions.seen").delete() }.refresh("ir-4242", track, 3L)
        assertTrue(apart.edges.startsWith("driven (image"), apart.edges)
        assertEquals(EdgeBasis.Driven, assertNotNull(apart.venue).corridors.first().edgeBasis)
    }

    @Test
    fun `a kept drive gives the track its corner numbers - the next drive's coach says them`() {
        val store = SimStore(dir)
        val made = assertNotNull(drive(store, laps = 4, day = 0).finish())
        val id = assertNotNull(store.sessions.read(made.id).savedTrackId())
        val identity = assertNotNull(store.tracks.get(id)?.identity, "the analysis made the track's corners (FBBD-503)")
        assertEquals(listOf(1, 2), identity.corners.map { it.number }, "two hairpins: ${identity.segments}")
        assertTrue(identity.corners.all { it.label == null }, "no names unless the driver gives them")
        val voice = Heard()
        assertNotNull(drive(store, laps = 4, day = 1, voice = voice).finish())
        val track = assertNotNull(store.tracks.get(id))
        val coach = CueEngine(track, CoachSettings(Verbosity.Full), assertNotNull(store.library.reference(track))).corners
        assertEquals(listOf("c1", "c2"), coach.map { it.cornerId }, "the coach's corners are the track's")
        assertTrue(coach.all { it.entryAt != null }, "brake points counted to the corner's start: $coach")
        // Every corner the coach named is one of the track's numbers, never its own count.
        val turns = voice.said.mapNotNull { Regex("^Turn (\\d+),").find(it)?.groupValues?.get(1)?.toInt() }
        assertTrue(turns.all { it in 1..2 }, "said: ${voice.said}")
        // The identity is kept, not made again, by the next session.
        assertEquals(identity.number, store.tracks.get(id)?.identity?.number)
    }

    @Test
    fun `another car at the same layout starts with the layout's corner numbers`() {
        val store = SimStore(dir)
        assertNotNull(drive(store, laps = 4, day = 0).finish())
        val first = assertNotNull(store.tracks.all().single().identity)
        val other = SessionFacts.of(OvalLaps.yaml().replace("Test Car", "Other Car"))
        val session = SimSession(store, other, { 0L })
        session.knownLine(store.tracks.all().single().startFinish!!)
        assertEquals("ir-4242-other-car", session.track?.id)
        assertEquals(first, session.track?.identity)
    }

    @Test
    fun `worked-out positions that start just past the line still make the line there`() {
        val session = SimSession(SimStore(dir), SessionFacts.of(OvalLaps.yaml(17)), { 0L })
        // Crossed without a position (the path was not known yet), then placed from the line on.
        session.sample(sample(1.0, -1.0, 0.0, 3997.0).copy(lat = Double.NaN, lon = Double.NaN))
        session.sample(sample(1.1, 2.0, 0.0, 2.0))
        assertNull(session.track, "one sample gives no direction yet")
        session.sample(sample(1.2, 6.0, 0.0, 6.0))
        val line = assertNotNull(session.track).startFinish!!
        val middle = GeoPoint((line.left.lat + line.right.lat) / 2, (line.left.lon + line.right.lon) / 2)
        assertTrue(distanceMeters(middle, GeoPoint(50.0, 19.0)) < 0.01, "the line is at x = 0")
    }

    /** Keeps what the session gives the coach. */
    private class Fed : CoachFeed {
        var track: Track? = null
        val fixes = mutableListOf<CoachFix>()

        override fun start(track: Track) {
            this.track = track
        }

        override fun fix(fix: CoachFix) {
            fixes += fix
        }

        override fun awaitIdle() = Unit
    }

    @Test
    fun `the coach sees the car cross the line when worked-out positions start just past it (FBBD-542)`() {
        for (known in listOf(false, true)) {
            val store = SimStore(File(dir, "known-$known"))
            val facts = SessionFacts.of(OvalLaps.yaml(17))
            val frame = LocalFrame(GeoPoint(50.0, 19.0))
            if (known) SimSession(store, facts, { 0L }).knownLine(TrackLine(frame.toGeo(Xy(0.0, -15.0)), frame.toGeo(Xy(0.0, 15.0))))
            val fed = Fed()
            val session = SimSession(store, facts, { 0L }, fed)
            session.sample(sample(1.0, -1.0, 0.0, 3997.0).copy(lat = Double.NaN, lon = Double.NaN))
            session.sample(sample(1.1, 2.0, 0.0, 2.0))
            session.sample(sample(1.2, 6.0, 0.0, 6.0))
            assertNotNull(fed.track, "known=$known")
            if (known) assertNotNull(store.tracks.get(SimTracks.coachId(facts)), "the known track was saved")
            assertEquals(3, fed.fixes.size, "known=$known: a fix before the line, then the two after it")
            assertTrue(fed.fixes[0].lon < 19.0 && fed.fixes.drop(1).all { it.lon > 19.0 }, "known=$known: ${fed.fixes}")
            assertEquals(fed.fixes.map { it.tMicros }.sorted(), fed.fixes.map { it.tMicros }, "known=$known: in order")
        }
    }

    @Test
    fun `a line known from the path moves a saved line that is beside the track, not one close to it`() {
        val store = SimStore(dir)
        val facts = SessionFacts.of(OvalLaps.yaml(17))
        val frame = LocalFrame(GeoPoint(50.0, 19.0))
        fun lineAt(north: Double) = TrackLine(frame.toGeo(Xy(-15.0, north)), frame.toGeo(Xy(15.0, north)))
        fun middle() = store.tracks.get(SimTracks.coachId(facts))!!.startFinish!!.let {
            frame.toXy(GeoPoint((it.left.lat + it.right.lat) / 2, (it.left.lon + it.right.lon) / 2))
        }
        // Placed on the pit lane, 20 m beside the track (FBBD-501): no lap crosses it.
        store.tracks.save(SimTracks.track(facts, lineAt(20.0)))
        SimSession(store, facts, { 0L }).knownLine(lineAt(0.0))
        assertTrue(middle().length() < 0.1, "moved to the known line: ${middle()}")
        // A line a couple of metres off still times every lap: it stays, and so do the coach's distances.
        SimSession(store, facts, { 0L }).knownLine(lineAt(2.0))
        assertTrue(middle().length() < 0.1, "kept: ${middle()}")
        // No saved track: the known line makes it.
        val other = SessionFacts.of(OvalLaps.yaml(18))
        val session = SimSession(store, other, { 0L })
        session.knownLine(lineAt(0.0))
        assertNotNull(session.track?.startFinish)
    }

    @Test
    fun `the pit lane is a break in the session`() {
        val session = SimSession(SimStore(dir), SessionFacts.of(OvalLaps.yaml(17)), { 0L })
        session.sample(sample(1.0, 0.0, 0.0, 100.0))
        session.sample(sample(1.1, 4.0, 0.0, 104.0).copy(onPitRoad = true))
        session.sample(sample(1.2, 8.0, 0.0, 108.0).copy(onPitRoad = true))
        assertEquals(1, session.size, "nothing kept on the pit lane")
    }
}
