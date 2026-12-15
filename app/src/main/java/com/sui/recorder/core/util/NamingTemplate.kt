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

    /**
     * Checks a template as the user types it, so the settings field can show
     * what is wrong before the value is saved. Null means valid.
     */
    fun issue(template: String): NamingIssue? = when {
        template.isBlank() -> NamingIssue.Blank
        ILLEGAL_CHARS.containsMatchIn(template) -> NamingIssue.IllegalCharacters
        template.length > MAX_TEMPLATE_LENGTH -> NamingIssue.TooLong
        else -> null
    }

    const val MAX_TEMPLATE_LENGTH = 64
}

/** Why a naming template is refused, mapped to a message in the UI. */
enum class NamingIssue {
    Blank,
    IllegalCharacters,
    TooLong,
}
