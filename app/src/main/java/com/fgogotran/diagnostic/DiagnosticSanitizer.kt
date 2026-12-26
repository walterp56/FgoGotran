package com.fgogotran.diagnostic

/**
 * Redacts credentials, custom endpoints, and user-identifying strings before diagnostic text is
 * persisted or exported, and extracts compact app-focused stack traces for debugging.
 */
object DiagnosticSanitizer {
    private val bearerRegex = Regex("""(?i)\b(Bearer\s+)[A-Za-z0-9._~+/=-]{8,}""")
    private val keyPrefixRegex = Regex("""\b(?:sk-ant-[A-Za-z0-9_-]{12,}|sk-[A-Za-z0-9_-]{12,}|AIza[0-9A-Za-z_-]{20,}|gsk_[A-Za-z0-9]{16,})""")
    private val kvSecretRegex = Regex("""(?i)\b(api[_-]?key|x-api-key|ocp-apim-subscription-key|authorization|access[_-]?token|secret)\s*([:=])\s*([^\s,;'"&}\]]+)""")
    private val querySecretRegex = Regex("""(?i)([?&](?:key|api_key|apikey|token|access_token)=)[^&\s"'<>]+""")
    private val urlRegex = Regex("""https?://[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val ipv4Regex = Regex("""\b(?:10\.\d{1,3}|127\.\d{1,3}|192\.168|172\.(?:1[6-9]|2\d|3[01]))\.\d{1,3}\.\d{1,3}(?::\d{1,5})?\b""")

    private val uuidRegex = Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""")
    private val requestIdRegex = Regex("""(?i)\b(?:req|chatcmpl|msg|trace|resp|call)_[A-Za-z0-9_-]{6,}\b""")
    private val longHexRegex = Regex("""\b[0-9a-fA-F]{16,}\b""")

    private const val ALLOWED_PUBLIC_HOST_PREFIX = "https://cdn.fgogotran.com"
    private const val ALLOWED_SITE_HOST_PREFIX = "https://fgogotran.com"
    private const val APP_PACKAGE_PREFIX = "com.fgogotran."
    private const val MAX_STACK_TRACE_CHARS = 700

    fun redactSecrets(text: String, masterName: String = ""): String {
        if (text.isEmpty()) return text
        var result = text
        result = bearerRegex.replace(result, "$1[REDACTED]")
        result = keyPrefixRegex.replace(result, "[REDACTED_KEY]")
        result = kvSecretRegex.replace(result) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[REDACTED]"
        }
        result = querySecretRegex.replace(result, "$1[REDACTED]")
        result = urlRegex.replace(result) { match ->
            val raw = match.value
            if (raw.startsWith(ALLOWED_PUBLIC_HOST_PREFIX, ignoreCase = true) ||
                raw.startsWith(ALLOWED_SITE_HOST_PREFIX, ignoreCase = true)
            ) {
                raw
            } else {
                val scheme = raw.substringBefore("://").lowercase()
                "$scheme://[ENDPOINT_REDACTED]"
            }
        }
        result = ipv4Regex.replace(result, "[LAN_IP_REDACTED]")
        val cleanMaster = masterName.trim()
        if (cleanMaster.length >= 2) {
            result = result.replace(cleanMaster, "[MASTER]")
        }
        return result
    }

    /** Normalizes volatile request/trace IDs so identical error bursts fold together cleanly. */
    fun normalizeForDedup(text: String): String {
        if (text.isBlank()) return ""
        return text
            .replace(uuidRegex, "<uuid>")
            .replace(requestIdRegex, "<req_id>")
            .replace(longHexRegex, "<hex>")
            .trim()
    }

    /**
     * Extracts a compact, redacted cause chain and top stack frames (preferring app frames)
     * suitable for single-entry persistence and plain-text export.
     */
    fun compactStackTrace(
        throwable: Throwable?,
        maxFrames: Int = 5,
        masterName: String = ""
    ): String {
        if (throwable == null) return ""
        val lines = mutableListOf<String>()
        val outerHeader = formatThrowableHeader(throwable, masterName)
        lines += outerHeader

        val causes = mutableListOf<Throwable>()
        var cursor = throwable.cause
        var guard = 0
        while (cursor != null && cursor !== throwable && guard < 4) {
            causes += cursor
            cursor = cursor.cause
            guard++
        }
        causes.lastOrNull()?.let { root ->
            val rootHeader = "Caused by: ${formatThrowableHeader(root, masterName)}"
            if (rootHeader != "Caused by: $outerHeader") {
                lines += rootHeader
            }
        }

        val targetThrowable = causes.lastOrNull() ?: throwable
        val allFrames = targetThrowable.stackTrace.orEmpty()
        val appFrames = allFrames.filter { it.className.startsWith(APP_PACKAGE_PREFIX) }
        val selectedFrames = when {
            appFrames.isNotEmpty() -> {
                val combined = mutableListOf<StackTraceElement>()
                allFrames.firstOrNull()?.takeIf { !it.className.startsWith(APP_PACKAGE_PREFIX) }
                    ?.let { combined += it }
                for (frame in appFrames) {
                    if (combined.size >= maxFrames) break
                    combined += frame
                }
                combined
            }
            else -> allFrames.take(maxFrames)
        }
        selectedFrames.forEach { frame ->
            val location = when {
                frame.fileName != null && frame.lineNumber >= 0 -> "${frame.fileName}:${frame.lineNumber}"
                frame.fileName != null -> frame.fileName
                else -> "unknown"
            }
            lines += "at ${frame.className}.${frame.methodName}($location)"
        }
        return lines.joinToString("\n").take(MAX_STACK_TRACE_CHARS)
    }

    private fun formatThrowableHeader(throwable: Throwable, masterName: String): String {
        val name = throwable::class.java.simpleName.ifBlank { throwable::class.java.name }
        val message = throwable.message?.trim().orEmpty()
            .let { redactSecrets(it, masterName) }
            .replace('\r', ' ')
            .replace('\n', ' ')
            .take(160)
        return if (message.isBlank()) name else "$name: $message"
    }

    internal fun encodeMultilineTsvField(value: String): String {
        if (value.isEmpty()) return ""
        return value
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\t', ' ')
            .replace("\\", "\\\\")
            .replace("\n", "\\n")
            .trim()
    }

    internal fun decodeMultilineTsvField(value: String): String {
        if (value.isEmpty()) return ""
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                when (value[i + 1]) {
                    'n' -> {
                        sb.append('\n')
                        i += 2
                        continue
                    }
                    '\\' -> {
                        sb.append('\\')
                        i += 2
                        continue
                    }
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }
}
