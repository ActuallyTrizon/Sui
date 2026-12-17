package com.sui.recorder.core.util

import com.sui.recorder.core.model.AppSettings
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Expands naming templates into safe file names. */
object NamingTemplate {

    private val ILLEGAL_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")

    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val HOUR_MINUTE_SECOND = DateTimeFormatter.ofPattern("HH-mm-ss")
    private val HOUR_MINUTE = DateTimeFormatter.ofPattern("HH-mm")

    fun format(template: String, now: LocalDateTime = LocalDateTime.now()): String {
        val source = template.ifBlank { AppSettings.DEFAULT_NAMING_TEMPLATE }
        val expanded = source
            .replace("{YYYY-MM-DD}", now.format(DATE))
            .replace("{HH-mm-ss}", now.format(HOUR_MINUTE_SECOND))
            .replace("{HH-mm}", now.format(HOUR_MINUTE))
        return sanitize(expanded)
    }

    fun sanitize(name: String): String {
        val cleaned = ILLEGAL_CHARS.replace(name, "_").trim()
        return cleaned.ifBlank { "Sui_recording" }
    }

    /// Returns the problem with a template, or null when it is valid.
    fun issue(template: String): NamingIssue? = when {
        template.isBlank() -> NamingIssue.Blank
        ILLEGAL_CHARS.containsMatchIn(template) -> NamingIssue.IllegalCharacters
        template.length > MAX_TEMPLATE_LENGTH -> NamingIssue.TooLong
        else -> null
    }

    const val MAX_TEMPLATE_LENGTH = 64
}

/** Naming template errors shown by the UI. */
enum class NamingIssue {
    Blank,
    IllegalCharacters,
    TooLong,
}
