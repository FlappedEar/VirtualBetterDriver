package com.flappedear.vbd.cli

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.vbd.assettocorsa.AcLive
import com.flappedear.vbd.bridge.AcSamples
import com.flappedear.vbd.bridge.IbtImport
import com.flappedear.vbd.bridge.IracingSampleReader
import com.flappedear.vbd.bridge.PositionCheck
import com.flappedear.vbd.bridge.SimTracks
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
  vbd ac-live [seconds]           Print Assetto Corsa's live pages twice a second (Windows; default 10 s):
                                  to check positions, steering and pedals while driving
  vbd vars <file.ibt>             List an .ibt file's variables and session
  vbd to-vbo <file.ibt> [out.vbo] [--rate <Hz>]
                                  Convert an .ibt file to a VBO file BetterDriver imports (default 20 Hz)
  vbd coach [options]             Coach live in iRacing or Assetto Corsa and record each session (Windows);
                                  Enter stops
  vbd replay <file.ibt|.vbo> [options]
                                  Drive an .ibt file, or a live drive from the data folder's live\ (.vbo),
                                  again with the coach and keep it as a session
  vbd export-vbo [--out <folder>] [--ibt <folder>] [session id ...]
                                  Write the kept sessions (all, or those named) again as VBO files
                                  (default folder Documents\VirtualBetterDriver\VBO), placed on the
                                  real tracks measured from the .ibt files in --ibt
                                  (default Documents\iRacing\telemetry)
  vbd voices                      List Windows' voices and audio outputs (Windows)
  vbd check-positions <file.ibt>  How well positions from speed and heading follow the file's Lat/Lon

Coach options:
  --lang pl|en                    Language of the cues (default pl)
  --verbosity off|laps|focus|full What the coach says (default focus: three corners and lap times)
  --voice <name>                  Windows voice (see vbd voices; default: Windows' own)
  --output <name>                 Audio output (see vbd voices; default: Windows' own)
  --delay <ms>                    Audio delay the cues are timed for (default 0)
  --learning-laps <n>             Laps before the first cue at a new track (default 3)
  --data <folder>                 Where sessions and tracks are kept (default %LOCALAPPDATA%\VirtualBetterDriver)
  --speed <x>                     replay: 1 real time with the voice (default), 0 as fast as possible
  --quiet                         Print the cues instead of saying them
"""

fun main(args: Array<String>) {
    val code = try {
        when (args.firstOrNull()) {
            "live-vars" -> liveVars()
            "ac-live" -> acLive(args.getOrNull(1)?.toIntOrNull() ?: AcLiveSeconds)
            "vars" -> vars(Path.of(args.getOrNull(1) ?: usage()))
            "to-vbo" -> toVbo(args.drop(1))
            "export-vbo" -> exportVbo(args.drop(1))
            "coach" -> coach(args.drop(1))
            "replay" -> replay(args.drop(1))
            "voices" -> voices()
            "check-positions" -> checkPositions(Path.of(args.getOrNull(1) ?: usage()))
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
        val header = it.headerOrNull() ?: run {
            // FBBD-495: the sim is running but has not loaded a session yet.
            System.err.println("iRacing is running but has no telemetry yet. Load a session (e.g. Test Drive) and get in the car.")
            return 1
        }
        println("Live telemetry: ${header.tickRate} Hz, ${header.numVars} variables, connected: ${header.connected}")
        val facts = SessionFacts.of(it.sessionInfo(header).second)
        println("Session: ${facts.trackDisplayName} ${facts.trackConfigName.orEmpty()}, ${facts.carName}")
        printVariables(it.variables(header))
        if (!header.connected) println("\nNot on track: values are not live yet, but the list above is what iRacing offers.")
    }
    return 0
}

private const val AcLiveSeconds = 10
private const val AcLiveEveryMillis = 500L

/**
 * `vbd ac-live`: Assetto Corsa's pages as the app reads them (FBBD-535), raw and as a sample, to check
 * on the sim PC what is not documented: which way the world's axes lie, and the steering's unit.
 */
private fun acLive(seconds: Int): Int {
    if (!AcLive.supported) {
        System.err.println("live telemetry needs Windows with Assetto Corsa running")
        return 1
    }
    val ac = AcLive.open() ?: run {
        System.err.println("Assetto Corsa is not running (no shared memory). Start a session and get in the car.")
        return 1
    }
    ac.use {
        val samples = AcSamples()
        val end = System.nanoTime() + seconds * 1_000_000_000L
        var first = true
        while (System.nanoTime() < end) {
            val f = it.read()
            if (f == null) {
                Thread.sleep(AcLiveEveryMillis)
                continue
            }
            if (first) {
                val st = f.static
                println("Assetto Corsa ${st.acVersion} (shared memory ${st.smVersion}): ${st.track} ${st.trackConfiguration}, ${st.carModel}, spline ${st.trackSplineLength} m")
                println("Track id: ${SimTracks.id(AcSamples.facts(st))}")
                first = false
            }
            val g = f.graphics
            val p = f.physics
            val s = samples.sample(f, 0.0)
            println(
                String.format(
                    java.util.Locale.ROOT,
                    "%s lap %d pos %.4f  x %.1f y %.1f z %.1f  heading %.3f  steer %.3f  gas %.2f brake %.2f  gear %d  %.0f km/h  latG %.2f longG %.2f  pit %b/%b  -> lat %.6f lon %.6f dist %.0f m",
                    g.status, g.completedLaps, g.normalizedCarPosition, g.x, g.y, g.z, p.heading, p.steerAngle,
                    p.gas, p.brake, p.gear, p.speedKmh, p.lateralG, p.longitudinalG, g.isInPit, g.isInPitLane,
                    s.lat, s.lon, s.lapDist,
                ),
            )
            Thread.sleep(AcLiveEveryMillis)
        }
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

/** `vbd check-positions`: each way of reading iRacing's yaw against the file's real positions (FBBD-496). */
private fun checkPositions(path: Path): Int {
    IbtFile.open(path).use { ibt ->
        val reader = IracingSampleReader(ibt.variables)
        if (!reader.hasPositions || !reader.canDeadReckon) {
            System.err.println("the file needs Lat, Lon, Yaw, Speed and LapDist")
            return 1
        }
        val first = ibt.rows().map(reader::read).firstOrNull { it.hasPosition } ?: run {
            System.err.println("no positions in the file")
            return 1
        }
        val anchor = GeoPoint(first.lat, first.lon)
        println("${path.fileName}: ${ibt.rowCount} rows, ${ibt.disk.sessionLapCount} laps")
        for (r in PositionCheck.run(ibt.rows().map(reader::read), anchor)) {
            println(
                "  %-22s %7d points   error median %7.1f m  95%% %7.1f m  rms %7.1f m  max %7.1f m at %.1f s".format(
                    r.heading, r.points, r.medianMeters, r.p95Meters, r.rmsMeters, r.maxMeters, r.worstAtSeconds,
                ),
            )
        }
    }
    return 0
}
