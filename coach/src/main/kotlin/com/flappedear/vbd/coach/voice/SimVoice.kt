package com.flappedear.vbd.coach.voice

import com.flappedear.betterdriver.coach.CoachLanguage
import com.flappedear.betterdriver.coach.CoachVoiceOut
import com.flappedear.betterdriver.coach.CueClipSet
import com.flappedear.betterdriver.coach.CueClips
import com.flappedear.betterdriver.coach.CueSound
import com.flappedear.betterdriver.coach.CueSoundStart
import com.flappedear.betterdriver.coach.Pcm
import com.flappedear.betterdriver.coach.PhraseBook
import com.flappedear.betterdriver.coach.Wav
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Text-to-speech that renders a phrase to a WAV file: Windows' voices ([SapiRenderer]), or one for tests. */
interface SpeechRenderer : AutoCloseable {
    /** The voice, as the clip folder is named by it: a change renders the clips afresh. */
    val voice: String

    /** Renders [text] to [wav] (16-bit PCM); throws [IOException] when it cannot. */
    fun render(text: String, wav: File)

    override fun close() = Unit
}

/** Plays a sound to the end: the PC's audio output ([JavaSoundPlayer]), or one for tests. */
interface PcmPlayer {
    /** The output it plays to, by name. */
    val output: String

    fun play(pcm: Pcm)
}

/**
 * The coach's voice on the PC (FBBD-493), as BetterDriver's apps make theirs (FBBD-48): every word and
 * number the coach can say in [language] is rendered once by [renderer] to a clip in [clipsDir], and a
 * cue is joined from them, so it starts as soon as it is asked for. A cue the clips do not cover, or
 * one asked for before they are ready, is rendered on the spot ("live"). [player] plays each to the end
 * on a thread of its own; [now] is the session clock its start and end are reported on: each drive sets
 * its own.
 */
class SimVoice(
    private val renderer: SpeechRenderer,
    private val player: PcmPlayer,
    private val language: CoachLanguage,
    private val clipsDir: File,
    @Volatile var now: () -> Long = { 0L },
) : CoachVoiceOut, AutoCloseable {
    private val audio: ExecutorService = daemon("voice")
    private val clipWork: ExecutorService = daemon("clips")

    @Volatile
    private var clips: CueClipSet? = null

    @Volatile
    override var speaking: Boolean = false
        private set

    /** Whether cues are joined from clips now. */
    val clipsReady: Boolean get() = clips != null

    /** The folder this voice's clips of [language] are kept in. */
    val folder: File get() = File(clipsDir, CueClipSet.folderName(renderer.voice, language, ClipFormat))

    /**
     * Renders the clips not rendered yet, in the background, then joins cues from them; [done] hears how
     * many clips there are, or the error that stopped it (cues are then said live).
     */
    fun prepare(done: (Result<Int>) -> Unit = {}) {
        clipWork.execute {
            done(runCatching { prepareNow() })
        }
    }

    private fun prepareNow(): Int {
        val dir = folder
        dir.mkdirs()
        val book = PhraseBook.of(language)
        for (key in CueClips.vocabulary(book)) {
            val file = File(dir, CueClips.fileName(key))
            if (!file.isFile) rendered(key, file)
        }
        val loaded = CueClipSet.load(
            language,
            read = { key -> File(dir, CueClips.fileName(key)).takeIf { it.isFile }?.readBytes() },
            delete = { key -> File(dir, CueClips.fileName(key)).delete() },
        )
        val set = loaded.set ?: throw IOException("${loaded.bad} clips could not be rendered")
        clips = set
        return set.size
    }

    override fun say(text: String, sound: CueSound): Boolean {
        if (speaking || audio.isShutdown) return false
        speaking = true
        audio.execute { speak(text, sound) }
        return true
    }

    @Suppress("TooGenericExceptionCaught") // Whatever stops a cue, the coach hears it ended.
    private fun speak(text: String, sound: CueSound) {
        try {
            val joined = clips?.phrase(text, language)
            val pcm = joined ?: live(text)
            sound.started(CueSoundStart(now(), if (joined != null) ClipPath else LivePath, Route, player.output))
            player.play(pcm)
            sound.ended(now(), "done")
        } catch (e: Exception) {
            sound.ended(now(), "error")
        } finally {
            speaking = false
        }
    }

    /** [text] rendered now. */
    private fun live(text: String): Pcm {
        val wav = File.createTempFile("cue-", ".wav")
        try {
            rendered(text, wav)
            return Wav.read(wav.readBytes())?.trimmed() ?: throw IOException("the voice rendered no sound")
        } finally {
            wav.delete()
        }
    }

    /** One renderer, used by one thread at a time: the clips and a live cue may ask at once. */
    private fun rendered(text: String, wav: File) = synchronized(renderer) { renderer.render(text, wav) }

    override fun close() {
        clipWork.shutdownNow()
        audio.shutdown()
        audio.awaitTermination(CloseSeconds, TimeUnit.SECONDS)
        renderer.close()
    }

    companion object {
        /** The ways a cue is said, as BetterDriver names them (FBBD-48). */
        const val LivePath = "live"
        const val ClipPath = "clip"

        /** A sim racer listens on a headset, as a phone's route names it. */
        const val Route = "headset"

        /** The sample rate clips are rendered at; part of the clip folder's name. */
        const val ClipFormat = 22_050

        private const val CloseSeconds = 5L

        private fun daemon(name: String): ExecutorService =
            Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }
    }
}
