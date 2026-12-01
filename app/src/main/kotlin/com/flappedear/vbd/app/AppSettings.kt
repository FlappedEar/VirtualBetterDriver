package com.flappedear.vbd.app

import com.flappedear.betterdriver.coach.CoachLanguage
import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.coach.VoiceMode
import java.io.File
import java.util.Properties

/** The app's settings (FBBD-494), kept in settings.properties in the data folder. */
data class AppSettings(
    val language: CoachLanguage = CoachLanguage.Polish,
    val verbosity: Verbosity = Verbosity.Focus,
    /** Windows voice by name; null: Windows' default. */
    val voice: String? = null,
    /** Audio output by name; null: Windows' default. */
    val output: String? = null,
    val delayMillis: Int = 0,
    val learningLaps: Int = CoachSettings.DefaultLearningLaps,
) {
    fun coach(clips: Boolean) = CoachSettings(
        verbosity = verbosity,
        audioDelayMillis = delayMillis.coerceIn(0, CoachSettings.MaxAudioDelayMillis),
        learningLaps = learningLaps.coerceIn(1, CoachSettings.MaxLearningLaps),
        voice = if (clips) VoiceMode.PreRendered else VoiceMode.Live,
        language = language,
    )

    fun save(file: File) {
        val p = Properties()
        p["language"] = language.name
        p["verbosity"] = verbosity.name
        voice?.let { p["voice"] = it }
        output?.let { p["output"] = it }
        p["delayMillis"] = delayMillis.toString()
        p["learningLaps"] = learningLaps.toString()
        file.parentFile?.mkdirs()
        file.outputStream().use { p.store(it, "Virtual BetterDriver") }
    }

    companion object {
        fun load(file: File): AppSettings {
            if (!file.isFile) return AppSettings()
            val p = Properties()
            runCatching { file.inputStream().use(p::load) }
            val d = AppSettings()
            return AppSettings(
                language = runCatching { CoachLanguage.valueOf(p.getProperty("language")) }.getOrDefault(d.language),
                verbosity = runCatching { Verbosity.valueOf(p.getProperty("verbosity")) }.getOrDefault(d.verbosity),
                voice = p.getProperty("voice")?.takeIf { it.isNotBlank() },
                output = p.getProperty("output")?.takeIf { it.isNotBlank() },
                delayMillis = p.getProperty("delayMillis")?.toIntOrNull() ?: d.delayMillis,
                learningLaps = p.getProperty("learningLaps")?.toIntOrNull() ?: d.learningLaps,
            )
        }
    }
}
