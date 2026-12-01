package com.flappedear.vbd.cli

import com.flappedear.vbd.bridge.IbtImport
import com.flappedear.vbd.bridge.VboFile
import com.flappedear.vbd.iracing.IbtFile
import com.flappedear.vbd.iracing.LiveTelemetry
import com.flappedear.vbd.iracing.SessionFacts
import com.flappedear.vbd.iracing.Variables
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.nameWithoutExtension
import kotlin.system.exitProcess

/** Variables the app needs; `vars` and `live-vars` say which of them the data has. */
private val Wanted = listOf(
    "Lat", "Lon", "Alt", "Speed", "Throttle", "Brake", "SteeringWheelAngle", "RPM", "Gear",
    "Lap", "LapDist", "LapDistPct", "LongAccel", "LatAccel", "YawNorth", "IsOnTrack", "OnPitRoad", "SessionTime",
)

private const val Usage = """Virtual BetterDriver tools

  vbd live-vars                   List iRacing's live variables (run while iRacing is on track, Windows)
  vbd vars <file.ibt>             List an .ibt file's variables and session
  vbd to-vbo <file.ibt> [out.vbo] [--rate <Hz>]
                                  Convert an .ibt file to a VBO file BetterDriver imports (default 20 Hz)
"""

fun main(args: Array<String>) {
    val code = try {
        when (args.firstOrNull()) {
            "live-vars" -> liveVars()
            "vars" -> vars(Path.of(args.getOrNull(1) ?: usage()))
            "to-vbo" -> toVbo(args.drop(1))
            else -> usage()
        }
    } catch (e: Exception) {
        System.err.println("error: ${e.message}")
        1
    }
    exitProcess(code)
}

private fun usage(): Nothing {
    print(Usage)
    exitProcess(2)
}

private fun printVariables(variables: Variables) {
    for (v in variables.all.sortedBy { it.name.lowercase() }) {
        val array = if (v.count > 1) "[${v.count}]" else ""
        println("  ${v.name}$array (${v.type}, ${v.unit.ifEmpty { "-" }}): ${v.desc}")
    }
    println()
    println("Needed by the app:")
    for (name in Wanted) println("  ${if (name in variables) "yes" else "NO "}  $name")
}

private fun liveVars(): Int {
    if (!LiveTelemetry.supported) {
        System.err.println("live telemetry needs Windows with iRacing running")
        return 1
    }
    val live = LiveTelemetry.open() ?: run {
        System.err.println("iRacing is not running (no shared memory). Start a session and get in the car.")
        return 1
    }
    live.use {
        val header = it.header()
        println("Live telemetry: ${header.tickRate} Hz, ${header.numVars} variables, connected: ${header.connected}")
        val facts = SessionFacts.of(it.sessionInfo(header).second)
        println("Session: ${facts.trackDisplayName} ${facts.trackConfigName.orEmpty()}, ${facts.carName}")
        printVariables(it.variables(header))
        if (!header.connected) println("\nNot on track: values are not live yet, but the list above is what iRacing offers.")
    }
    return 0
}

private fun vars(path: Path): Int {
    IbtFile.open(path).use { ibt ->
        val facts = SessionFacts.of(ibt.sessionInfo)
        println("${path.fileName}: ${ibt.rowCount} rows at ${ibt.header.tickRate} Hz, ${ibt.disk.sessionLapCount} laps")
        println("Session: ${facts.trackDisplayName} ${facts.trackConfigName.orEmpty()}, ${facts.carName}")
        printVariables(ibt.variables)
    }
    return 0
}

private fun toVbo(args: List<String>): Int {
    val rest = args.toMutableList()
    val rate = rest.indexOf("--rate").takeIf { it >= 0 }?.let { i ->
        rest.removeAt(i)
        rest.removeAt(i).toDouble()
    } ?: IbtImport.DefaultRateHz
    val input = Path.of(rest.getOrNull(0) ?: usage())
    val output = rest.getOrNull(1)?.let(Path::of) ?: input.resolveSibling(input.nameWithoutExtension + ".vbo")
    IbtFile.open(input).use { ibt ->
        val result = Files.newBufferedWriter(output).use { VboFile.write(ibt, it, IbtImport(rate)) }
        println("Wrote $output: ${result.points} points from ${result.rows} rows, ${result.segments} on-track part(s).")
    }
    return 0
}
