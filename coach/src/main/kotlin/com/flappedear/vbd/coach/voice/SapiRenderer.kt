package com.flappedear.vbd.coach.voice

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/** One of Windows' installed voices, as System.Speech lists it: its name and culture ("pl-PL"). */
data class WindowsVoice(val name: String, val culture: String)

/**
 * Windows' own text-to-speech (FBBD-493): System.Speech, the SAPI 5 voices of Settings, Time & language,
 * Speech, through one PowerShell process kept open, so a phrase costs no process start. [voiceName] picks
 * the voice (null: Windows' default); [rate] is SAPI's, -10 to 10.
 *
 * Every phrase and file name crosses the pipe as Base64 of UTF-8, so Polish letters reach the voice
 * whatever the console's code page.
 */
class SapiRenderer(private val voiceName: String? = null, private val rate: Int = 0) : SpeechRenderer {
    init {
        require(rate in MinRate..MaxRate) { "rate must be $MinRate to $MaxRate" }
    }

    override val voice: String = "sapi|${voiceName.orEmpty()}|$rate"

    private var process: Process? = null
    private var input: BufferedWriter? = null
    private var output: BufferedReader? = null

    @Synchronized
    override fun render(text: String, wav: File) {
        val (w, r) = started()
        w.write(b64(wav.absolutePath) + "\t" + b64(text))
        w.newLine()
        w.flush()
        val answer = r.readLine() ?: run {
            close()
            throw IOException("the Windows voice stopped")
        }
        if (answer != "ok") throw IOException("the Windows voice failed: ${answer.removePrefix("error ")}")
    }

    private fun started(): Pair<BufferedWriter, BufferedReader> {
        val w = input
        val r = output
        if (w != null && r != null && process?.isAlive == true) return w to r
        close()
        val p = powershell(script(voiceName, rate)).start()
        process = p
        return p.outputWriter(Charsets.US_ASCII).buffered().also { input = it } to
            p.inputReader(Charsets.US_ASCII).also { output = it }
    }

    @Synchronized
    override fun close() {
        runCatching { input?.close() }
        process?.let { p ->
            if (!p.waitFor(CloseSeconds, TimeUnit.SECONDS)) p.destroyForcibly()
        }
        process = null
        input = null
        output = null
    }

    companion object {
        const val MinRate = -10
        const val MaxRate = 10
        private const val CloseSeconds = 2L

        /** Whether this is Windows, the only place System.Speech is. */
        val supported: Boolean get() = System.getProperty("os.name").orEmpty().startsWith("Windows")

        /** The voices installed for System.Speech. */
        fun voices(): List<WindowsVoice> {
            val p = powershell(
                "Add-Type -AssemblyName System.Speech; " +
                    "\$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; " +
                    "foreach (\$v in \$s.GetInstalledVoices()) { if (\$v.Enabled) { " +
                    "[Console]::Out.WriteLine(\$v.VoiceInfo.Name + \"`t\" + \$v.VoiceInfo.Culture.Name) } }",
            ).start()
            p.outputStream.close()
            val lines = p.inputReader(Charsets.UTF_8).readLines()
            p.waitFor()
            return lines.mapNotNull { line ->
                val parts = line.trim().split('\t')
                if (parts.size == 2 && parts[0].isNotBlank()) WindowsVoice(parts[0], parts[1]) else null
            }
        }

        private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

        private fun powershell(command: String): ProcessBuilder {
            val encoded = Base64.getEncoder().encodeToString(command.toByteArray(Charsets.UTF_16LE))
            return ProcessBuilder("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
        }

        /** The renderer's loop: a line "<path>\t<text>" in, "ok" or "error <why>" out, until the input ends. */
        internal fun script(voiceName: String?, rate: Int): String {
            val select = voiceName?.let { "\$s.SelectVoice([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('${b64(it)}'))); " }
                .orEmpty()
            return "\$ErrorActionPreference = 'Stop'; " +
                "Add-Type -AssemblyName System.Speech; " +
                "\$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; " +
                select +
                "\$s.Rate = $rate; " +
                "\$f = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(${SimVoice.ClipFormat}, " +
                "[System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono); " +
                "while ((\$line = [Console]::In.ReadLine()) -ne \$null) { " +
                "try { \$p = \$line.Split(\"`t\"); " +
                "\$path = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String(\$p[0])); " +
                "\$text = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String(\$p[1])); " +
                "\$s.SetOutputToWaveFile(\$path, \$f); \$s.Speak(\$text); \$s.SetOutputToNull(); " +
                "[Console]::Out.WriteLine('ok') } " +
                "catch { \$s.SetOutputToNull(); [Console]::Out.WriteLine('error ' + (\$_.Exception.Message -replace '\\s+', ' ')) } " +
                "[Console]::Out.Flush() }"
        }
    }
}
