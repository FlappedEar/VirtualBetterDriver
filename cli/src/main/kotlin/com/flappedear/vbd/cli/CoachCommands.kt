package com.flappedear.vbd.cli

import com.flappedear.betterdriver.coach.CoachLanguage
import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.CoachStatus
import com.flappedear.betterdriver.coach.CoachVoiceOut
import com.flappedear.betterdriver.coach.CueSound
import com.flappedear.betterdriver.coach.CueSoundStart
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.coach.VoiceMode
import com.flappedear.betterdriver.timing.live.placeName
import com.flappedear.betterdriver.transfer.foreign.ImportedSession
import com.flappedear.vbd.coach.Drive
import com.flappedear.vbd.coach.IbtReplay
import com.flappedear.vbd.coach.LiveLoop
import com.flappedear.vbd.coach.SimStore
import com.flappedear.vbd.coach.voice.JavaSoundPlayer
import com.flappedear.vbd.coach.voice.SapiRenderer
import com.flappedear.vbd.coach.voice.SimVoice
import com.flappedear.vbd.iracing.IbtFile
import com.flappedear.vbd.iracing.LiveTelemetry
import com.flappedear.vbd.iracing.SessionFacts
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/** The options the coach commands share (FBBD-493). */
internal class CoachOptions(args: List<String>) {
    val rest = args.toMutableList()

    private fun option(name: String): String? = rest.indexOf(name).takeIf { it >= 0 }?.let { i ->
        rest.removeAt(i)
        require(i < rest.size) { "$name needs a value" }
        rest.removeAt(i)
    }

    private fun flag(name: String): Boolean = rest.remove(name)

    val data: File = option("--data")?.let(::File) ?: SimStore.defaultDir()
    val language: CoachLanguage = when (option("--lang")?.lowercase() ?: "pl") {
        "pl" -> CoachLanguage.Polish
        "en" -> CoachLanguage.English
        else -> throw IllegalArgumentException("--lang is pl or en")
    }
    val verbosity: Verbosity = when (option("--verbosity")?.lowercase() ?: "focus") {
        "off" -> Verbosity.Off
        "laps" -> Verbosity.LapTimes
        "focus" -> Verbosity.Focus
        "full" -> Verbosity.Full
        else -> throw IllegalArgumentException("--verbosity is off, laps, focus or full")
    }
    val voiceName: String? = option("--voice")
    val output: String? = option("--output")
    val delayMillis: Int = option("--delay")?.toInt() ?: 0
    val learningLaps: Int = option("--learning-laps")?.toInt() ?: CoachSettings.DefaultLearningLaps
    val speed: Double = option("--speed")?.toDouble() ?: 1.0
    val quiet: Boolean = flag("--quiet")

    fun settings(clips: Boolean) = CoachSettings(
        verbosity = verbosity,
        audioDelayMillis = delayMillis.coerceIn(0, CoachSettings.MaxAudioDelayMillis),
        learningLaps = learningLaps.coerceIn(1, CoachSettings.MaxLearningLaps),
        voice = if (clips) VoiceMode.PreRendered else VoiceMode.Live,
        language = language,
    )
}

/** A voice that only prints: for a replay faster than real time, or a PC with no Windows voice. */
private class PrintedVoice : CoachVoiceOut {
    override val speaking = false

    override fun say(text: String, sound: CueSound): Boolean {
        println("  >> $text")
        sound.started(CueSoundStart(0, "live", "headset", "console"))
        sound.ended(0, "done")
        return true
    }
}

/** The Windows voice, its clips prepared in the background; null when there is none. */
private fun windowsVoice(o: CoachOptions, store: SimStore): SimVoice? {
    if (o.quiet || !SapiRenderer.supported) return null
    val voice = SimVoice(SapiRenderer(o.voiceName), JavaSoundPlayer(o.output), o.language, store.clipsDir)
    voice.prepare { r ->
        r.onSuccess { println("Cue clips ready: $it") }
            .onFailure { println("Cue clips not ready (${it.message}): cues are rendered as they come") }
    }
    return voice
}

private fun describe(made: Result<ImportedSession?>): String = made.fold(
    onSuccess = { s ->
        s?.let { "saved session ${it.id}, ${it.points} points, ${it.detection.placeName ?: "no track"}" } ?: "too short to keep"
    },
    onFailure = { "not saved: ${it.message}" },
)

private fun printEvent(kind: String, text: String) {
    if (kind.startsWith("coach")) println("  [$kind] $text")
}

private fun printStatus(): (CoachStatus) -> Unit {
    var last: CoachStatus? = null
    return { s ->
        if (s != last) println("Coach: $s")
        last = s
    }
}

/** `vbd coach`: coaches every iRacing or Assetto Corsa session live and records it, until Enter or Ctrl+C. */
internal fun coach(args: List<String>): Int {
    val o = CoachOptions(args)
    if (!LiveTelemetry.supported) {
        System.err.println("the live coach needs Windows with iRacing or Assetto Corsa")
        return 1
    }
    val store = SimStore(o.data)
    val voice = windowsVoice(o, store)
    val stop = AtomicBoolean(false)
    val done = CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            stop.set(true)
            done.await()
        },
    )
    Thread {
        readLine()
        stop.set(true)
    }.apply { isDaemon = true }.start()
    println("Data: ${store.dir}. Press Enter to stop.")
    try {
        LiveLoop(
            begin = { facts: SessionFacts, utc: (Double) -> Long ->
                println("Session at ${facts.trackDisplayName} ${facts.trackConfigName.orEmpty()}, ${facts.carName}")
                Drive(
                    store, facts, utc, o.settings(voice?.clipsReady == true), voice ?: PrintedVoice(),
                    if (voice?.clipsReady == true) SimVoice.ClipPath else SimVoice.LivePath,
                    voice?.let { JavaSoundPlayer(o.output).output } ?: "console", realTime = true,
                    events = { _, kind, text -> printEvent(kind, text) }, onStatus = printStatus(),
                    liveDir = store.liveDir,
                ).also { d -> voice?.now = d::now }
            },
            ended = { _, made -> println("Session ended: ${describe(made)}") },
            status = { println(it) },
            paths = store.paths,
        ).run { stop.get() }
    } finally {
        voice?.close()
        done.countDown()
    }
    return 0
}

/**
 * `vbd replay <file.ibt|live.vbo>`: drives an .ibt file, or a live drive the app kept (FBBD-508), again with
 * the coach, and keeps it as a session.
 */
internal fun replay(args: List<String>): Int {
    val o = CoachOptions(args)
    val path = Path.of(o.rest.firstOrNull() ?: throw IllegalArgumentException("replay needs an .ibt file or a live drive .vbo"))
    val store = SimStore(o.data)
    val realTime = o.speed == 1.0
    val voice = if (realTime) windowsVoice(o, store) else null
    val begin = { facts: SessionFacts, utc: (Double) -> Long ->
        println("Replaying ${path.fileName}: ${facts.trackDisplayName} ${facts.trackConfigName.orEmpty()}, ${facts.carName}")
        Drive(
            store, facts, utc, o.settings(voice?.clipsReady == true), voice ?: PrintedVoice(),
            if (voice?.clipsReady == true) SimVoice.ClipPath else SimVoice.LivePath,
            voice?.let { JavaSoundPlayer(o.output).output } ?: "console", realTime = realTime,
            events = { _, kind, text -> printEvent(kind, text) }, onStatus = printStatus(),
        ).also { d -> voice?.now = d::now }
    }
    val drive = try {
        // A live drive kept as it was driven (FBBD-508) replays 1:1, as an .ibt file does.
        if (path.toString().endsWith(".vbo", ignoreCase = true)) {
            IbtReplay.replay(path.toFile(), o.speed, store.paths, begin)
        } else {
            IbtFile.open(path).use { ibt -> IbtReplay.replay(ibt, o.speed, store.paths, begin) }
        }
    } catch (e: Exception) {
        voice?.close()
        throw e
    }
    println("Track: ${drive.track?.let { "${it.name} (${it.id})" } ?: "none (no lap crossed iRacing's start/finish line)"}")
    println("Replay ended: ${describe(runCatching { drive.finish() })}")
    voice?.close()
    return 0
}

/** `vbd voices`: Windows' voices and the audio outputs, for --voice and --output. */
internal fun voices(): Int {
    if (!SapiRenderer.supported) {
        System.err.println("Windows voices need Windows")
        return 1
    }
    println("Voices (--voice):")
    SapiRenderer.voices().forEach { println("  ${it.name} (${it.culture})") }
    println("Audio outputs (--output):")
    JavaSoundPlayer.outputs().forEach { println("  $it") }
    return 0
}
