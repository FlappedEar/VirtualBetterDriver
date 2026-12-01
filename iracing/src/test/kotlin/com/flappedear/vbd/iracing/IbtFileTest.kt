package com.flappedear.vbd.iracing

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IbtFileTest {
    private val yaml = """
        ---
        WeekendInfo:
         TrackName: lagunaseca
         TrackID: 47
         TrackDisplayName: WeatherTech Raceway Laguna Seca
         TrackConfigName: Full Course
         TrackLatitude: 36.584 m
         TrackLongitude: -121.753 m
        DriverInfo:
         DriverCarIdx: 1
         Drivers:
         - CarIdx: 0
           CarScreenName: Pace Car
         - CarIdx: 1
           CarScreenName: Mazda MX-5 Cup
        ...
    """.trimIndent()

    private fun builder() = IbtBuilder(yaml)
        .variable("SessionTime", VarType.Double, "s")
        .variable("Lat", VarType.Double, "deg")
        .variable("Speed", VarType.Float, "m/s")
        .variable("Gear", VarType.Int)
        .variable("IsOnTrack", VarType.Bool)
        .variable("CarIdxLapDistPct", VarType.Float, "%", count = 3)
        .row(mapOf("SessionTime" to 100.0, "Lat" to 36.5841234567, "Speed" to 20.5, "Gear" to 3.0, "IsOnTrack" to 1.0))
        .row(mapOf("SessionTime" to 100.0 + 1.0 / 60, "Lat" to 36.5841, "Speed" to 21.0, "Gear" to -1.0, "IsOnTrack" to 0.0))

    @Test
    fun readsHeaderVariablesAndRows() {
        IbtFile.of(builder().build()).use { ibt ->
            assertEquals(60, ibt.header.tickRate)
            assertEquals(2, ibt.disk.sessionRecordCount)
            assertEquals(2, ibt.rowCount)
            assertEquals(listOf("SessionTime", "Lat", "Speed", "Gear", "IsOnTrack", "CarIdxLapDistPct"), ibt.variables.all.map { it.name })
            val speed = ibt.variables["Speed"]!!
            assertEquals("m/s", speed.unit)
            assertEquals(3, ibt.variables["CarIdxLapDistPct"]!!.count)
            val r0 = ibt.row(0)
            assertEquals(36.5841234567, r0.double(ibt.variables["Lat"]!!), 1e-12)
            assertEquals(20.5, r0.double(speed), 1e-6)
            assertEquals(1.0, r0.double(ibt.variables["IsOnTrack"]!!))
            val r1 = ibt.row(1)
            assertEquals(-1.0, r1.double(ibt.variables["Gear"]!!))
            assertEquals(0.0, r1.double(ibt.variables["IsOnTrack"]!!))
            assertTrue(r1.doubleOrNaN(ibt.variables["Lon"]).isNaN())
        }
    }

    @Test
    fun readsSessionFacts() {
        IbtFile.of(builder().build()).use { ibt ->
            val facts = SessionFacts.of(ibt.sessionInfo)
            assertEquals("lagunaseca", facts.trackName)
            assertEquals(47, facts.trackId)
            assertEquals("Full Course", facts.trackConfigName)
            assertEquals(36.584, facts.trackLatitude)
            assertEquals(-121.753, facts.trackLongitude)
            assertEquals("Mazda MX-5 Cup", facts.carName)
        }
    }

    @Test
    fun aFileCutShortKeepsTheRowsItHas() {
        IbtFile.of(builder().build(cutRows = 1)).use { assertEquals(1, it.rowCount) }
    }

    @Test
    fun opensAFileFromDisk() {
        val path = Files.createTempFile("vbd", ".ibt")
        try {
            Files.write(path, builder().build())
            IbtFile.open(path).use { assertEquals(2, it.rowCount) }
        } finally {
            Files.deleteIfExists(path)
        }
    }

    @Test
    fun refusesWhatIsNotAnIbtFile() {
        assertThrows<IrsdkFormatException> { IbtFile.of(ByteArray(50)) }
        assertThrows<IrsdkFormatException> { IbtFile.of("not telemetry at all, just some text ".repeat(10).toByteArray()) }
    }

    @Test
    fun sessionInfoInCp1252() {
        val raw = "---\nWeekendInfo:\n TrackName: Nürburgring\n".toByteArray(charset("windows-1252")) + ByteArray(4)
        assertEquals("---\nWeekendInfo:\n TrackName: Nürburgring\n", Irsdk.decodeSessionInfo(raw))
        assertNull(SessionFacts.of("").trackName)
    }
}
