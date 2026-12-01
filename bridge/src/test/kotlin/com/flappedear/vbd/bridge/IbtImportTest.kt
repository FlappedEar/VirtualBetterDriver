package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.transfer.foreign.ExtraColumn
import com.flappedear.betterdriver.transfer.foreign.ForeignFormat
import com.flappedear.betterdriver.transfer.foreign.ImportPoint
import com.flappedear.betterdriver.transfer.foreign.ImportSink
import com.flappedear.vbd.iracing.IbtBuilder
import com.flappedear.vbd.iracing.IbtFile
import com.flappedear.vbd.iracing.VarType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IbtImportTest {
    private class Collect : ImportSink {
        val points = mutableListOf<ImportPoint>()
        var extras: List<ExtraColumn> = emptyList()
        var receiver = ""

        override fun extras(columns: List<ExtraColumn>) {
            extras = columns
        }

        override fun point(p: ImportPoint) {
            points += p
        }

        override fun skipped() = Unit

        override fun receiver(name: String) {
            receiver = name
        }
    }

    private val yaml = "---\nWeekendInfo:\n TrackDisplayName: Test Ring\n TrackConfigName: Full\n...\n"

    /** 4 s at 60 Hz on a 200 m circle, off track (in the garage) for 1 s in the middle. */
    private fun circle(withPositions: Boolean = true): IbtFile {
        val b = IbtBuilder(yaml)
            .variable("SessionTime", VarType.Double, "s")
            .variable("Speed", VarType.Float, "m/s")
            .variable("Throttle", VarType.Float, "%")
            .variable("Brake", VarType.Float, "%")
            .variable("SteeringWheelAngle", VarType.Float, "rad")
            .variable("Gear", VarType.Int)
            .variable("LongAccel", VarType.Float, "m/s^2")
            .variable("IsOnTrack", VarType.Bool)
        if (withPositions) b.variable("Lat", VarType.Double, "deg").variable("Lon", VarType.Double, "deg")
        val radiusDeg = 200.0 / 111_320
        for (i in 0 until 240) {
            val t = i / 60.0
            val a = t * 0.2
            b.row(
                mapOf(
                    "SessionTime" to 100.0 + t,
                    "Lat" to 50.0 + radiusDeg * cos(a),
                    "Lon" to 19.0 + radiusDeg * sin(a) / cos(Math.toRadians(50.0)),
                    "Speed" to 40.0,
                    "Throttle" to 0.75,
                    "Brake" to 0.1,
                    "SteeringWheelAngle" to Math.PI / 6,
                    "Gear" to 4.0,
                    "LongAccel" to -9.80665,
                    "IsOnTrack" to if (i in 120 until 180) 0.0 else 1.0,
                ),
            )
        }
        return IbtFile.of(b.build())
    }

    @Test
    fun decimatesTo20HzAndSplitsAtGaps() {
        val sink = Collect()
        val result = IbtImport().read(circle(), sink)
        assertEquals(240, result.rows)
        // 2 s on track before the gap and 1 s after, at 20 Hz.
        assertEquals(60, result.points)
        assertEquals(2, result.segments)
        assertEquals(setOf(0, 1), sink.points.map { it.segment }.toSet())
        val times = sink.points.map { it.utcMicros }
        assertTrue(times.zipWithNext().all { (a, b) -> b > a })
        assertEquals(50_000L, times[1] - times[0], "20 Hz")
        assertEquals("iRacing", sink.receiver)
    }

    @Test
    fun convertsUnitsAndNamesChannelsForTheCoach() {
        val sink = Collect()
        IbtImport().read(circle(), sink)
        val names = sink.extras.map { it.name }
        assertTrue("throttle" in names && "steering_angle" in names)
        val p = sink.points[5]
        assertEquals(144.0, p.speedKmh, 1e-3)
        assertEquals(-1.0, p.accelForwardG, 1e-6)
        assertEquals(75.0, p.extras[names.indexOf("throttle")], 1e-3)
        assertEquals(10.0, p.extras[names.indexOf("brake")], 1e-3)
        assertEquals(30.0, p.extras[names.indexOf("steering_angle")], 1e-3)
        assertEquals(4.0, p.extras[names.indexOf("gear")])
        assertTrue(p.extras[names.indexOf("lap_dist")].isNaN(), "absent in this file")
        assertTrue(sink.points[0].headingDeg.isNaN(), "first point has no heading")
        assertTrue(p.headingDeg in 0.0..360.0)
    }

    @Test
    fun startsAtTheSessionDate() {
        val sink = Collect()
        IbtImport().read(circle(), sink)
        assertEquals(1_764_582_000L * 1_000_000, sink.points[0].utcMicros)
    }

    @Test
    fun refusesTelemetryWithoutPositions() {
        assertThrows<IbtImport.NoPositionsException> { IbtImport().read(circle(withPositions = false), Collect()) }
    }

    @Test
    fun bearing() {
        assertEquals(0.0, IbtImport.bearingDeg(50.0, 19.0, 50.001, 19.0), 1e-6)
        assertEquals(90.0, IbtImport.bearingDeg(0.0, 19.0, 0.0, 19.001), 1e-6)
        assertEquals(270.0, IbtImport.bearingDeg(0.0, 19.0, 0.0, 18.999), 1e-6)
    }

    @Test
    fun writesAVboBetterDriverRecognises() {
        val text = StringBuilder()
        val result = VboFile.write(circle(), text)
        val vbo = text.toString()
        assertEquals(ForeignFormat.VBO, ForeignFormat.detect(vbo.toByteArray()))
        val data = vbo.substringAfter("[data]\r\n").trim().lines()
        assertEquals(result.points, data.size)
        val header = vbo.substringAfter("[column names]\r\n").substringBefore("\r\n").split(' ')
        assertEquals(data[0].split(' ').size, header.size)
        assertTrue("lap_dist" !in header, "a channel the file lacks is left out")
        assertTrue("throttle" in header)
        assertTrue("Test Ring - Full" in vbo)
    }
}
