package com.flappedear.vbd.app

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The app's own log (FBBD-500): what happened to each drive and every error, with its stack trace,
 * in `app.log` in the data folder. Before it, a drive that was not saved left no trace once the window
 * was closed. Each line is written through at once; the file is cut back when it grows past [MaxBytes].
 */
class AppLog(private val file: File) {
    init {
        file.parentFile?.mkdirs()
        if (file.length() > MaxBytes) {
            val old = File(file.parentFile, file.name + ".1")
            old.delete()
            file.renameTo(old)
        }
    }

    @Synchronized
    fun line(text: String) {
        runCatching { file.appendText("${LocalDateTime.now().format(Format)}  $text\n") }
    }

    fun error(text: String, e: Throwable) {
        val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
        line("$text: $e\n$trace".trimEnd())
    }

    private companion object {
        const val MaxBytes = 2_000_000L
        val Format: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    }
}
