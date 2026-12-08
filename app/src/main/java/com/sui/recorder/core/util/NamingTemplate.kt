package com.sui.recorder.core.util

import com.sui.recorder.core.model.AppSettings
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Expands recording file naming templates such as
 * `Sui_{YYYY-MM-DD}_{HH-mm-ss}` into a filesystem-safe base name.
 *
 * Tokens are plain literals, deliberately: users can reorder them, add words,
 * and combine them with anything else they like.
 */
object NamingTemplate {

    private val ILLEGAL_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")

    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val HOUR_MINUTE_SECOND = DateTimeFormatter.ofPattern("HH-mm-ss")
    private val HOUR_MINUTE = DateTimeFormatter.ofPattern("HH-mm")

    /**
     * @param template user-supplied template; blank falls back to the default
     * @param now injection point for tests and for stable previews
     */
    fun format(template: String, now: LocalDateTime = LocalDateTime.now()): String {
        val source = template.ifBlank { AppSettings.DEFAULT_NAMING_TEMPLATE }
        // Longest token first: {HH-mm-ss} must not be half-consumed by {HH-mm}.
        val expanded = source
            .replace("{YYYY-MM-DD}", now.format(DATE))
            .replace("{HH-mm-ss}", now.format(HOUR_MINUTE_SECOND))
            .replace("{HH-mm}", now.format(HOUR_MINUTE))
        return sanitize(expanded)
    }

    /** Strips characters no common filesystem accepts and collapses whitespace. */
    fun sanitize(name: String): String {
        val cleaned = ILLEGAL_CHARS.replace(name, "_").trim()
        return cleaned.ifBlank { "Sui_recording" }
    }
}
