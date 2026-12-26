package com.fgogotran.diagnostic

import java.time.Instant

data class DiagnosticBreadcrumb(
    val timestampMs: Long,
    val tag: String,
    val message: String
)

/**
 * Lightweight in-memory ring buffer of sanitized operational breadcrumbs.
 *
 * Breadcrumbs are appended only to exported/copied diagnostic reports to provide context leading
 * up to a bug without cluttering the user-facing diagnostic event list. Never pass raw dialogue
 * text, API keys, custom endpoints, or Master names here.
 */
object DiagnosticBreadcrumbs {
    private const val MAX_BREADCRUMBS = 80
    private const val MAX_TAG_CHARS = 32
    private const val MAX_MESSAGE_CHARS = 180

    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticBreadcrumb>(MAX_BREADCRUMBS)

    fun record(tag: String, message: String, timestampMs: Long = System.currentTimeMillis()) {
        val cleanTag = tag.trim().replace(Regex("[^A-Za-z0-9_.-]+"), "_").take(MAX_TAG_CHARS)
        val cleanMessage = DiagnosticSanitizer.redactSecrets(message)
            .replace('\t', ' ')
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
            .take(MAX_MESSAGE_CHARS)
        if (cleanTag.isEmpty() || cleanMessage.isEmpty()) return
        synchronized(lock) {
            if (buffer.size >= MAX_BREADCRUMBS) {
                buffer.removeFirst()
            }
            buffer.addLast(DiagnosticBreadcrumb(timestampMs, cleanTag, cleanMessage))
        }
    }

    fun snapshot(masterName: String = ""): List<DiagnosticBreadcrumb> {
        val items = synchronized(lock) { buffer.toList() }
        if (masterName.trim().length < 2) return items
        return items.map { entry ->
            entry.copy(message = DiagnosticSanitizer.redactSecrets(entry.message, masterName))
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
        }
    }

    fun formatForExport(entry: DiagnosticBreadcrumb): String {
        return "${Instant.ofEpochMilli(entry.timestampMs)} | ${entry.tag} | ${entry.message}"
    }
}
