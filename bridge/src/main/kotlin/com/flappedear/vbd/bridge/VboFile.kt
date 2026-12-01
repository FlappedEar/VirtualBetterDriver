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

    /** The VBO comment lines of a session at [facts]: "iRacing", the track and the car. */
    fun comments(facts: SessionFacts): List<String> = listOfNotNull(
        "iRacing",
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
            VboColumn("time", "time", "", VboWriter::time),
            VboColumn("latitude", "lat", "", VboWriter::latitude),
            VboColumn("longitude", "long", "", VboWriter::longitude),
            VboColumn("velocity kmh", "velocity", "", VboWriter::velocity),
            VboColumn("heading", "heading", "", VboWriter::heading),
            VboColumn("height", "height", "", VboWriter::height),
        ) + kept.map { i -> extras[i].let { VboColumn(it.name, it.name, it.unit.ifEmpty { "-" }, VboWriter.decimal(Decimals)) } }
        val rows = points.asSequence().map { p ->
            doubleArrayOf(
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
}
