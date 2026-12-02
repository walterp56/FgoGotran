package com.fgogotran.overlay

/** Preserve the Japanese source rows when they fit the panel's row count. */
internal object BilingualOriginalText {
    private val horizontalWhitespace = Regex("[ \\t]+")

    fun candidates(
        source: String,
        maximumLines: Int,
        reflow: (List<String>) -> List<String>
    ): List<String> {
        require(maximumLines > 0)
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').lines()
            .map { it.replace(horizontalWhitespace, " ").trim() }
            .filter(String::isNotBlank)
        // Explicit rows within the panel's limit must never compete with a flattened alternative.
        val candidates = if (lines.size <= maximumLines) listOf(lines.joinToString("\n")) else reflow(lines)
        return candidates.map(String::trim).filter(String::isNotBlank).distinct()
    }
}
