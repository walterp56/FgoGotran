package com.fgogotran.analytics

import com.fgogotran.translation.TranslateResult

/** Captured at the originating workflow, not read back from settings after delivery. */
data class AnalyticsUsageOrigin(val server: String) {
    init {
        require(server in AnalyticsProtocol.servers)
    }
}

/** Small delivery fact; no scene text, audio, model name or credentials enter the recorder. */
data class AnalyticsSuccess(val daily: AnalyticsDailyFacts) {
    companion object {
        fun translation(date: String, origin: AnalyticsUsageOrigin, displayed: List<TranslateResult>): AnalyticsSuccess? {
            val successful = displayed.filter { it.countsAsUsage && !it.isFailure &&
                it.backend != "none" && it.backend != "chapter-db" && it.translatedText.isNotBlank() }
            if (successful.isEmpty()) return null
            return AnalyticsSuccess(
                AnalyticsDailyFacts(date, gameServers = setOf(origin.server),
                    translationTargets = successful.map { it.targetLocale }.toSet())
            )
        }

        fun voice(date: String, origin: AnalyticsUsageOrigin) = AnalyticsSuccess(
            AnalyticsDailyFacts(date, gameServers = setOf(origin.server), voiceServers = setOf(origin.server))
        )

        /** A dialogue or choice was painted from a downloaded chapter pack. */
        fun storyLibrary(date: String, targetLanguage: String): AnalyticsSuccess {
            require(targetLanguage in AnalyticsProtocol.languages)
            return AnalyticsSuccess(
                AnalyticsDailyFacts(
                    date,
                    storyLibraryUsed = true,
                    storyLibraryTargets = setOf(targetLanguage)
                )
            )
        }
    }
}
