package com.sui.recorder.core.session

import android.content.Context
import android.os.Environment
import com.sui.recorder.core.model.AppSettings
import com.sui.recorder.core.model.OutputFormat
import com.sui.recorder.core.util.NamingTemplate
import java.io.File
import java.time.LocalDateTime

/**
 * Resolves where a take is written and what it is called.
 *
 * Phase 3 writes into the app's own external files directory: it needs no
 * storage permission on any supported API level and is visible over MTP/adb for
 * anyone who wants the raw file. Publishing into the shared Music collection
 * through MediaStore arrives with the library in Phase 4, which also owns
 * indexing and deletion.
 */
object RecordingStorage {

    /** Subdirectory inside the app's external Music folder. */
    private const val FOLDER = "Sui"

    fun directory(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
        return File(base, FOLDER).apply { mkdirs() }
    }

    fun extensionFor(format: OutputFormat): String = when (format) {
        OutputFormat.Opus -> "opus"
        OutputFormat.Wav16, OutputFormat.Wav24 -> "wav"
    }

    /**
     * Builds a unique destination for a new take.
     *
     * Two takes started within the same second would otherwise collide, so a
     * numeric suffix is appended until the name is free.
     */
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
