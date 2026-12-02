package com.flappedear.vbd.app

import com.flappedear.betterdriver.coach.CoachStatus
import com.flappedear.betterdriver.coach.CoachVoiceOut
import com.flappedear.betterdriver.coach.CueSound
import com.flappedear.betterdriver.coach.CueSoundStart
import com.flappedear.betterdriver.timing.live.placeName
import com.flappedear.betterdriver.transfer.foreign.ImportedSession
import com.flappedear.vbd.bridge.IracingSample
import com.flappedear.vbd.bridge.TrackPlacements
import com.flappedear.vbd.coach.Drive
import com.flappedear.vbd.coach.IbtReplay
import com.flappedear.vbd.coach.LiveLoop
import com.flappedear.vbd.coach.SessionExport
import com.flappedear.vbd.coach.SimStore
import com.flappedear.vbd.coach.voice.JavaSoundPlayer
import com.flappedear.vbd.coach.voice.SapiRenderer
import com.flappedear.vbd.coach.voice.SimVoice
import com.flappedear.vbd.iracing.IbtFile
import com.flappedear.vbd.iracing.LiveTelemetry
import com.flappedear.vbd.iracing.SessionFacts
import java.io.File
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/** What the window shows; every call comes from a background thread. */
interface EngineListener {
    /** iRacing's state, in a few words. */
    fun connection(text: String, connected: Boolean)

    /** A drive started at [track] in [car]; [replay] when it is an .ibt file. */
    fun driveStarted(track: String, car: String, replay: Boolean)

    /** The drive ended, with what became of it. */
    fun driveEnded(text: String)

    /** A lap ended in [lapMicros]; [bestMicros] is the drive's best so far. */
    fun lap(number: Int, lapMicros: Long, bestMicros: Long)

    /** The lap running now, and the car's speed. */
    fun running(lapMicros: Long?, speedKmh: Double, throttlePct: Double, brakePct: Double, gear: Int?)

    /** The coach said [text]. */
    fun cue(text: String)

    fun coachStatus(status: CoachStatus)

    /** About the cue clips or the voice. */
    fun voiceNote(text: String)

    /** The sessions in the store changed. */
    fun sessionsChanged()
}

/**
 * The app's work behind the window (FBBD-494): it follows iRacing ([LiveLoop]) and coaches and records
 * each session, replays and imports .ibt files, and keeps the Windows voice. Settings apply from the
 * next drive.
 */
class Engine(val store: SimStore, private val listener: EngineListener) {
    private val settingsFile = File(store.dir, "settings.properties")

    @Volatile
    var settings: AppSettings = AppSettings.load(settingsFile)
        private set

    @Volatile
    var muted = false

    private val stop = AtomicBoolean(false)
    private val busy = AtomicBoolean(false)

    /** What happened to each drive, and every error (FBBD-500). */
    val log = AppLog(File(store.dir, "app.log"))

    @Volatile
    private var lastStatus: String? = null

    /** The threads that may be saving a session: [close] waits for them. */
    private val workers = java.util.Collections.synchronizedList(ArrayList<Thread>())

    @Volatile
    private var voice: SimVoice? = null

    fun update(s: AppSettings) {
        settings = s
        s.save(settingsFile)
        if (!busy.get()) newVoice()
    }

    fun start() {
        newVoice()
        if (!LiveTelemetry.supported) {
            listener.connection("Na żywo tylko na Windowsie z iRacingiem lub Assetto Corsa", false)
            return
        }
        log.line("start: data ${store.dir}")
        worker("iracing") {
            try {
                runLive()
            } catch (e: Throwable) {
                log.error("live loop stopped", e)
                listener.connection("Błąd: ${e.message} (szczegóły w app.log)", false)
            }
        }
    }

    /**
     * Stops following iRacing and waits for the drive under way to be saved (FBBD-500): the session is
     * written only at its end, so leaving at once, as before, lost a whole drive when the window closed.
     */
    fun close() {
        log.line("closing")
        stop.set(true)
        val deadline = System.nanoTime() + CloseWaitNanos
        for (t in workers.toList()) {
            val left = (deadline - System.nanoTime()) / NanosPerMilli
            if (left > 0) t.join(left)
            if (t.isAlive) log.line("closing: ${t.name} still busy, left behind")
        }
        voice?.close()
        log.line("closed")
    }

    private fun worker(name: String, work: () -> Unit) {
        val t = Thread({
            try {
                work()
            } finally {
                workers.remove(Thread.currentThread())
            }
        }, name)
        t.isDaemon = true
        workers += t
        t.start()
    }

    private fun newVoice() {
        voice?.close()
        voice = null
        if (!SapiRenderer.supported) {
            listener.voiceNote("Głos Windows niedostępny: wskazówki tylko na ekranie")
            return
        }
        val s = settings
        val v = SimVoice(SapiRenderer(s.voice), JavaSoundPlayer(s.output), s.language, store.clipsDir)
        voice = v
        listener.voiceNote("Przygotowuję klipy głosu…")
        v.prepare { r ->
            r.onSuccess { listener.voiceNote("Głos gotowy ($it klipów)") }
                .onFailure { listener.voiceNote("Klipy niegotowe (${it.message}): wskazówki mówione na bieżąco") }
        }
    }

    /** Says a sample cue now, to check the voice and the output. */
    fun testVoice() {
        val v = voice ?: return listener.voiceNote("Głos Windows niedostępny")
        val text = if (settings.language == com.flappedear.betterdriver.coach.CoachLanguage.Polish) {
            "Zakręt 5, hamuj 10 metrów później"
        } else {
            "Turn 5, brake 10 metres later"
        }
        v.say(text, object : CueSound {
            override fun started(start: CueSoundStart) = Unit

            override fun ended(tMicros: Long, end: String) {
                if (end != "done") listener.voiceNote("Próba głosu: $end")
            }
        })
    }

    /** The voice the coach uses: muted, it says nothing; every cue is shown. */
    private inner class Shown(private val v: CoachVoiceOut?) : CoachVoiceOut {
        override val speaking: Boolean get() = v?.speaking ?: false

        override fun say(text: String, sound: CueSound): Boolean {
            listener.cue(text)
            if (muted || v == null) {
                sound.started(CueSoundStart(0, SimVoice.LivePath, SimVoice.Route, "muted"))
                sound.ended(0, "done")
                return true
            }
            return v.say(text, sound)
        }
    }

    private fun drive(facts: SessionFacts, utc: (Double) -> Long, realTime: Boolean, coached: Boolean, replay: Boolean): Drive {
        val s = settings
        val v = voice
        val clips = v?.clipsReady == true
        val laps = LapWatch()
        log.line("drive ${if (replay) "replay" else "live"}: ${facts.trackDisplayName} ${facts.trackConfigName ?: ""} / ${facts.carName}")
        listener.driveStarted(
            listOfNotNull(facts.trackDisplayName, facts.trackConfigName).joinToString(" · ").ifEmpty { "?" },
            facts.carName ?: "?",
            replay,
        )
        return Drive(
            store, facts, utc, s.coach(clips), if (coached) Shown(v) else null,
            if (clips) SimVoice.ClipPath else SimVoice.LivePath, v?.let { JavaSoundPlayer(s.output).output } ?: "none",
            realTime = realTime, onStatus = listener::coachStatus, onSample = laps::sample,
            // A live drive is written as it is driven (FBBD-508): a closed window or a crash keeps it.
            liveDir = if (replay) null else store.liveDir,
        ).also { d -> v?.now = d::now }
    }

    /**
     * Every kept session is also written here as a VBO file at once (FBBD-508), ready for BetterDriver's
     * import, with no export step: Documents\VirtualBetterDriver\VBO.
     */
    val vboDir = File(File(File(System.getProperty("user.home"), "Documents"), "VirtualBetterDriver"), "VBO")

    private fun saveVbo(s: ImportedSession): File? = runCatching {
        vboDir.mkdirs()
        val out = File(vboDir, SessionExport.fileName(s.detection.placeName, s.id))
        // The track's place measured from iRacing's .ibt files, if not yet (FBBD-536).
        SessionExport.layoutOf(store, s.id)?.let { layout ->
            runCatching { TrackPlacements.measure(store.paths, layouts = setOf(layout)) }
                .onSuccess { it.forEach { l -> log.line("placement: $l") } }
        }
        SessionExport.vbo(store, s.id, out)
        log.line("vbo: ${out.path}")
        out
    }.onFailure { log.error("vbo of ${s.id}", it) }.getOrNull()

    private fun describe(made: Result<ImportedSession?>): String {
        made.fold(
            onSuccess = { log.line("drive end: ${it?.let { s -> "saved ${s.id}" } ?: "too short, not saved"}") },
            onFailure = { log.error("drive end: not saved", it) },
        )
        val vbo = made.getOrNull()?.let(::saveVbo)
        return made.fold(
        onSuccess = { s ->
            s?.let {
                "Zapisano sesję: ${it.detection.placeName ?: "bez toru"}" + (if (vbo != null) " · plik VBO w Dokumentach" else "") +
                    " · analiza w zakładce Analiza"
            } ?: "Sesja za krótka, nie zapisano"
        },
        onFailure = { "Nie zapisano: ${it.message}" },
        )
    }

    private fun runLive() {
        LiveLoop(
            begin = { facts, utc ->
                busy.set(true)
                listener.connection(if (facts.sim == SessionFacts.AssettoCorsa) "Assetto Corsa połączone" else "iRacing połączony", true)
                drive(facts, utc, realTime = true, coached = true, replay = false)
            },
            ended = { _, made ->
                busy.set(false)
                listener.driveEnded(describe(made))
                listener.sessionsChanged()
            },
            status = { text ->
                // Only changes: with the sim closed but its memory still there, the loop says "found" every 200 ms.
                if (text != lastStatus) log.line("sim: $text")
                lastStatus = text
                when (text) {
                    LiveLoop.WaitingStatus -> listener.connection("Czekam na iRacing lub Assetto Corsa", false)
                    LiveLoop.IracingFoundStatus -> listener.connection("iRacing uruchomiony", true)
                    // FBBD-535: Assetto Corsa gives positions itself, so a drive is recorded from the start.
                    LiveLoop.AcFoundStatus -> listener.connection("Assetto Corsa uruchomione", true)
                    LiveLoop.AcPositionsStatus -> listener.connection("Jazda: pozycje z gry, nagrywanie od startu", true)
                    // FBBD-496: no Lat/Lon live, so the first whole lap sets the path.
                    LiveLoop.KnownPathStatus -> listener.connection("Jazda: tor znany, nagrywanie od startu", true)
                    LiveLoop.DeadReckoningStatus -> listener.connection("Jazda: nagrywanie od drugiego pełnego okrążenia", true)
                    else -> listener.connection(text, true)
                }
            },
            paths = store.paths,
        ).run { stop.get() }
    }

    /**
     * Replays [file] in the background: with the coach in real time ([coached]), or as fast as possible
     * without it, which only adds it as a session (import).
     */
    fun replay(file: Path, coached: Boolean, done: (String) -> Unit) {
        if (!busy.compareAndSet(false, true)) return done("Trwa inna sesja")
        log.line("replay ${if (coached) "coached" else "import"}: $file")
        worker("replay") {
            val text = runCatching {
                val begin = { facts: SessionFacts, utc: (Double) -> Long ->
                    drive(facts, utc, realTime = coached, coached = coached, replay = true)
                }
                val speed = if (coached) 1.0 else 0.0
                // A live drive the app kept (FBBD-508) replays 1:1, as an .ibt file does.
                val d = if (file.toString().endsWith(".vbo", ignoreCase = true)) {
                    IbtReplay.replay(file.toFile(), speed, store.paths, begin)
                } else {
                    IbtFile.open(file).use { ibt -> IbtReplay.replay(ibt, speed, store.paths, begin) }
                }
                describe(runCatching { d.finish() })
            }.getOrElse {
                log.error("replay failed", it)
                "Nie udało się: ${it.message}"
            }
            busy.set(false)
            listener.driveEnded(text)
            listener.sessionsChanged()
            done(text)
        }
    }

    /** Lap times from iRacing's lap count, for the screen; the session itself is timed by BetterDriver. */
    private inner class LapWatch {
        private var lap = Double.NaN
        private var lapStart = Double.NaN
        private var best = Long.MAX_VALUE
        private var lastShown = 0L
        private var showedSample = false

        fun sample(s: IracingSample) {
            if (!s.onTrack || !s.sessionTime.isFinite()) {
                if (showedSample) {
                    listener.running(null, Double.NaN, Double.NaN, Double.NaN, null)
                    showedSample = false
                }
                lap = Double.NaN
                lapStart = Double.NaN
                return
            }
            if (s.lap.isFinite() && s.lap != lap) {
                if (!lap.isNaN() && s.lap == lap + 1 && !lapStart.isNaN() && !s.onPitRoad) {
                    val micros = ((s.sessionTime - lapStart) * MicrosPerSecond).toLong()
                    if (micros < best) best = micros
                    listener.lap(lap.toInt(), micros, best)
                }
                // A lap that started anywhere but the line (out of the pits, a reset) is not timed.
                lapStart = if (lap.isNaN()) Double.NaN else s.sessionTime
                lap = s.lap
            }
            val now = System.nanoTime()
            if (now - lastShown > ShowEveryNanos) {
                lastShown = now
                showedSample = true
                listener.running(
                    lapStart.takeIf { !it.isNaN() }?.let { ((s.sessionTime - it) * MicrosPerSecond).toLong() },
                    s.speedMs * KmhPerMs, s.throttle * Percent, s.brake * Percent, s.gear.takeIf { it.isFinite() }?.toInt(),
                )
            }
        }
    }

    private companion object {
        const val MicrosPerSecond = 1_000_000.0
        const val NanosPerMilli = 1_000_000L

        /** How long closing waits for a session to be saved: a long drive takes a few seconds. */
        const val CloseWaitNanos = 60_000_000_000L
        const val ShowEveryNanos = 100_000_000L
        const val KmhPerMs = 3.6
        const val Percent = 100.0
    }
}
