package com.sui.recorder.core.session

import android.content.Context
import android.os.Environment
import com.sui.recorder.core.model.AppSettings
import com.sui.recorder.core.model.OutputFormat
import com.sui.recorder.core.util.NamingTemplate
import java.io.File
import java.time.LocalDateTime

/** Chooses recording paths in the app's external files folder. */
object RecordingStorage {

    private const val FOLDER = "Sui"

    fun directory(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
        return File(base, FOLDER).apply { mkdirs() }
    }

    fun extensionFor(format: OutputFormat): String = when (format) {
        OutputFormat.Opus -> "opus"
        OutputFormat.Wav16, OutputFormat.Wav24 -> "wav"
    }

    /// Builds a unique destination for a new take.
    fun newRecording(
        context: Context,
        settings: AppSettings,
        now: LocalDateTime = LocalDateTime.now(),
    ): File {
        val directory = directory(context)
        val baseName = NamingTemplate.format(settings.namingTemplate, now)
        val extension = extensionFor(settings.encoding.format)

        var candidate = File(directory, "$baseName.$extension")
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(directory, "$baseName-$suffix.$extension")
            suffix += 1
        }
        return candidate
    }
}
