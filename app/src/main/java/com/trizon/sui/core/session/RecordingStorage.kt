package com.trizon.sui.core.session

import android.content.Context
import com.trizon.sui.core.model.AppSettings
import com.trizon.sui.core.model.OutputFormat
import com.trizon.sui.core.util.NamingTemplate
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime

/** Chooses recording paths in the app's private files folder. */
object RecordingStorage {

    private const val FOLDER = "Sui"

    fun directory(context: Context): File {
        val base = context.filesDir
        return File(base, FOLDER).apply { mkdirs() }
    }

    /// True when [file] is a regular path directly inside the recordings folder.
    fun isManaged(context: Context, file: File): Boolean {
        return runCatching {
            val directory = directory(context).canonicalFile
            if (Files.isSymbolicLink(file.toPath())) return@runCatching false
            val canonical = file.canonicalFile
            if (Files.isSymbolicLink(canonical.toPath())) return@runCatching false
            canonical.parentFile == directory
        }.getOrDefault(false)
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
