package com.flappedear.vbd.coach.voice

import com.flappedear.betterdriver.coach.CoachLanguage
import com.flappedear.betterdriver.coach.CueSound
import com.flappedear.betterdriver.coach.CueSoundStart
import com.flappedear.betterdriver.coach.Pcm
import com.flappedear.betterdriver.coach.Wav
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SimVoiceTest {
    @TempDir
    lateinit var dir: File

    /** Renders every phrase as a short tone, and counts them. */
    private class Tones : SpeechRenderer {
        val rendered = mutableListOf<String>()
        override val voice = "tones"

        override fun render(text: String, wav: File) {
            rendered += text
            val rate = SimVoice.ClipFormat
            val samples = ShortArray(rate / 10) { i -> (sin(2 * PI * 440 * i / rate) * 8000).toInt().toShort() }
            wav.writeBytes(Wav.write(Pcm(rate, samples)))
        }
    }

    private class Played : PcmPlayer {
        val played = mutableListOf<Pcm>()
        override val output = "test"

        override fun play(pcm: Pcm) {
            played += pcm
        }
    }

    private class Sound : CueSound {
        val start = CompletableFuture<CueSoundStart>()
        val end = CompletableFuture<String>()

        override fun started(start: CueSoundStart) {
            this.start.complete(start)
        }

        override fun ended(tMicros: Long, end: String) {
            this.end.complete(end)
        }
    }

    @Test
    fun `cues are joined from clips rendered once, and said live before they are ready`() {
        val tones = Tones()
        val player = Played()
        val voice = SimVoice(tones, player, CoachLanguage.English, dir, now = { 42L })

        val early = Sound()
        assertTrue(voice.say("Turn 5, brake 10 metres later", early))
        assertEquals("live", early.start.get(5, TimeUnit.SECONDS).path)
        assertEquals("done", early.end.get(5, TimeUnit.SECONDS))

        val ready = CompletableFuture<Result<Int>>()
        voice.prepare { ready.complete(it) }
        val clips = ready.get(30, TimeUnit.SECONDS).getOrThrow()
        assertTrue(clips > 50, "the whole vocabulary: $clips")
        assertTrue(voice.clipsReady)

        val later = Sound()
        while (voice.speaking) Thread.sleep(5)
        assertTrue(voice.say("Turn 5, brake 10 metres later", later))
        val start = later.start.get(5, TimeUnit.SECONDS)
        assertEquals("clip", start.path)
        assertEquals(42L, start.tMicros)
        assertEquals("done", later.end.get(5, TimeUnit.SECONDS))
        assertEquals(2, player.played.size)

        // A second voice over the same folder renders nothing again.
        val again = Tones()
        val second = SimVoice(again, Played(), CoachLanguage.English, dir)
        val loaded = CompletableFuture<Result<Int>>()
        second.prepare { loaded.complete(it) }
        assertEquals(clips, loaded.get(30, TimeUnit.SECONDS).getOrThrow())
        assertTrue(again.rendered.isEmpty())
        voice.close()
        second.close()
    }

    @Test
    fun `a cue that cannot be rendered ends as an error and frees the voice`() {
        val broken = object : SpeechRenderer {
            override val voice = "broken"

            override fun render(text: String, wav: File) = throw java.io.IOException("no voice")
        }
        val voice = SimVoice(broken, Played(), CoachLanguage.Polish, dir)
        val sound = Sound()
        assertTrue(voice.say("Zakręt 5", sound))
        assertEquals("error", sound.end.get(5, TimeUnit.SECONDS))
        assertFalse(sound.start.isDone)
        while (voice.speaking) Thread.sleep(5)
        voice.close()
    }

    /** Windows' own voice, on Windows only (CI's Windows runner): a Polish phrase becomes sound. */
    @Test
    fun `Windows renders a phrase to a WAV file`() {
        assumeTrue(SapiRenderer.supported, "Windows only")
        val voices = SapiRenderer.voices()
        assumeTrue(voices.isNotEmpty(), "no System.Speech voice installed")
        println("Windows voices: $voices")
        SapiRenderer().use { r ->
            val wav = File(dir, "cue.wav")
            r.render("Zakręt 5, hamuj 10 metrów później", wav)
            val pcm = assertNotNull(Wav.read(wav.readBytes()))
            assertEquals(SimVoice.ClipFormat, pcm.sampleRate)
            assertTrue(pcm.durationMillis > 500, "${pcm.durationMillis} ms")
            // The process is kept: a second phrase needs no new one.
            r.render("Turn 5", wav)
            assertNotNull(Wav.read(wav.readBytes()))
        }
    }
}
