package com.flappedear.vbd.bridge

import com.flappedear.betterdriver.recorder.vbo.VboColumn
import com.flappedear.betterdriver.recorder.vbo.VboDocument
import com.flappedear.betterdriver.recorder.vbo.VboWriter
import com.flappedear.betterdriver.transfer.foreign.ExtraColumn
import com.flappedear.betterdriver.transfer.foreign.ImportPoint
import com.flappedear.betterdriver.transfer.foreign.ImportSink
import com.flappedear.vbd.iracing.IbtFile
import com.flappedear.vbd.iracing.SessionFacts

/**
 * An .ibt file as a VBO file BetterDriver imports (Sessions, Import), so sim sessions can be analysed in
 * BetterDriver on the phone or tablet now (FBBD-492). Written with BetterDriver's own [VboWriter].
 */
object VboFile {
    private fun Double.orZero() = if (isFinite()) this else 0.0

    private const val MillisPerMicro = 1e-3
    private const val Decimals = 3
    private const val MillisPerSecond = 1_000L

    /**
     * The satellite count every row of a sim VBO file gives (FBBD-533). Racelogic's VBO format starts each row
     * with the satellites used ("007" in its example); iRacing has no GPS, so there is no count, and a row with
     * 000 reads as one without a fix. The file's comments say the count is not measured ([SatellitesComment]).
     */
    const val SimSatellites = 12

    /** The comment line that says [SimSatellites] is not a measured count. */
    const val SatellitesComment = "Satellites: 12 in every row, not measured (simulator, no GPS)"

    /** The standard satellites column, first in every VBO file. */
    val SatellitesColumn = VboColumn("satellites", "sats", "", VboWriter::sats)

    fun write(ibt: IbtFile, out: Appendable, import: IbtImport = IbtImport()): IbtImport.Result {
        val points = mutableListOf<ImportPoint>()
        var extras: List<ExtraColumn> = emptyList()
        val result = import.read(ibt, object : ImportSink {
            override fun extras(columns: List<ExtraColumn>) {
                extras = columns
            }

            override fun point(p: ImportPoint) {
                points += p
            }

            override fun skipped() = Unit
        })
        val facts = SessionFacts.of(ibt.sessionInfo)
        write(points, extras, comments(facts), ibt.disk.sessionStartDate * MillisPerSecond, out)
        return result
    }

    /** The VBO comment lines of a session at [facts]: the sim ("iRacing"), the track and the car. */
    fun comments(facts: SessionFacts): List<String> = listOfNotNull(
        if (facts.sim == SessionFacts.AssettoCorsa) "Assetto Corsa" else "iRacing",
        SatellitesComment,
        listOfNotNull(facts.trackDisplayName, facts.trackConfigName).joinToString(" - ").ifEmpty { null },
        facts.carName,
    )

    /**
     * [points], whose extras are [extras], as a VBO file with [comments]; dated by the first point, or
     * [fallbackCreatedMillis] when there is none. The live recording (FBBD-493) writes its session so.
     */
    fun write(
        points: List<ImportPoint>,
        extras: List<ExtraColumn>,
        comments: List<String>,
        fallbackCreatedMillis: Long,
        out: Appendable,
    ) {
        // Only the channels the file has: a column of NaN would not read back.
        val kept = extras.indices.filter { i -> points.any { it.extras[i].isFinite() } }
        val columns = listOf(
            SatellitesColumn,
            VboColumn("time", "time", "", VboWriter::time),
            VboColumn("latitude", "lat", "", VboWriter::latitude),
            VboColumn("longitude", "long", "", VboWriter::longitude),
            VboColumn("velocity kmh", "velocity", "", VboWriter::velocity),
            VboColumn("heading", "heading", "", VboWriter::heading),
            VboColumn("height", "height", "", VboWriter::height),
        ) + kept.map { i -> extras[i].let { VboColumn(it.name, it.name, it.unit.ifEmpty { "-" }, VboWriter.decimal(Decimals)) } }
        val rows = points.asSequence().map { p ->
            doubleArrayOf(
                SimSatellites.toDouble(),
                p.utcMicros * MillisPerMicro,
                p.lat,
                p.lon,
                p.speedKmh.orZero(),
                p.headingDeg.orZero(),
                p.altM.orZero(),
                *DoubleArray(kept.size) { p.extras[kept[it]].orZero() },
            )
        }
        VboWriter(out).write(
            VboDocument(
                createdUtcMillis = points.firstOrNull()?.let { (it.utcMicros * MillisPerMicro).toLong() }
                    ?: fallbackCreatedMillis,
                columns = columns,
                comments = comments,
                rows = rows,
            ),
        )
    }

    /** What the file's comments say about its positions, placed by [p]. */
    fun placementComment(p: TrackPlacement): String = if (p.measured) {
        String.format(
            java.util.Locale.ROOT, "Positions: simulator, placed on the real track from %s (turned %.1f deg, moved %.0f m E %.0f m N, %.1f m rms)",
            p.source, Math.toDegrees(p.rotationRad), p.east, p.north, p.rmsMeters,
        )
    } else {
        String.format(
            java.util.Locale.ROOT, "Positions: simulator, turned %.1f deg by the track's north; the start/finish line at iRacing's track centre, not measured",
            Math.toDegrees(p.rotationRad),
        )
    }
}
