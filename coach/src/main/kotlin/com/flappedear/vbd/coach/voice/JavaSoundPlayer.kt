package com.flappedear.vbd.coach.voice

import com.flappedear.betterdriver.coach.Pcm
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine

/**
 * Plays cues to the PC's audio output with Java Sound (FBBD-493): the default output, or the one named
 * [outputName] (as [outputs] lists them), for a headset that is not the default.
 */
class JavaSoundPlayer(private val outputName: String? = null) : PcmPlayer {
    private val mixer: Mixer.Info? = outputName?.let { name -> AudioSystem.getMixerInfo().firstOrNull { it.name == name } }

    override val output: String = mixer?.name ?: "default"

    override fun play(pcm: Pcm) {
        val format = AudioFormat(pcm.sampleRate.toFloat(), BitsPerSample, 1, true, false)
        val line: SourceDataLine = if (mixer != null) AudioSystem.getSourceDataLine(format, mixer) else AudioSystem.getSourceDataLine(format)
        val bytes = ByteArray(pcm.samples.size * 2)
        pcm.samples.forEachIndexed { i, s ->
            bytes[2 * i] = (s.toInt() and ByteMask).toByte()
            bytes[2 * i + 1] = (s.toInt() shr Byte.SIZE_BITS and ByteMask).toByte()
        }
        line.open(format)
        try {
            line.start()
            line.write(bytes, 0, bytes.size)
            line.drain()
        } finally {
            line.close()
        }
    }

    companion object {
        private const val BitsPerSample = 16
        private const val ByteMask = 0xFF

        /** The outputs that can play the coach's sound, by name. */
        fun outputs(): List<String> {
            val format = AudioFormat(SimVoice.ClipFormat.toFloat(), BitsPerSample, 1, true, false)
            val info = javax.sound.sampled.DataLine.Info(SourceDataLine::class.java, format)
            return AudioSystem.getMixerInfo()
                .filter { runCatching { AudioSystem.getMixer(it).isLineSupported(info) }.getOrDefault(false) }
                .map { it.name }
        }
    }
}
