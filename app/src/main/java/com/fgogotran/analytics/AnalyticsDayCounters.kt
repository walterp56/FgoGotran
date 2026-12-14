package com.fgogotran.analytics

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Cumulative per-install, per-UTC-day translation counters.
 *
 * These are absolute totals, never additive deltas: a retried report repeats the same
 * totals and the receiver keeps the highest revision. That makes retries idempotent.
 */
@Serializable
data class AnalyticsDayCounters(
    val revision: Long = 0,
    @SerialName("translation_attempts") val translationAttempts: Long = 0,
    @SerialName("translation_successes") val translationSuccesses: Long = 0,
    @SerialName("translation_failures") val translationFailures: Long = 0,
    @SerialName("story_render_events") val storyRenderEvents: Long = 0,
    @SerialName("story_miss_fallback_events") val storyMissFallbackEvents: Long = 0,
    @SerialName("backend_attempts") val backendAttempts: Map<String, Long> = emptyMap(),
    @SerialName("backend_successes") val backendSuccesses: Map<String, Long> = emptyMap()
) {
    init {
        require(revision >= 0)
        require(translationAttempts >= 0 && translationSuccesses >= 0 && translationFailures >= 0)
        require(translationSuccesses + translationFailures == translationAttempts)
        require(storyRenderEvents >= 0 && storyMissFallbackEvents >= 0)
        require(backendAttempts.all { (key, value) -> key in PROVIDER_BACKENDS && value >= 0 })
        require(backendSuccesses.all { (key, value) -> key in PROVIDER_BACKENDS && value >= 0 })
        require(backendSuccesses.all { (key, value) -> value <= (backendAttempts[key] ?: 0) })
    }

    fun plus(
        attempts: Long,
        successes: Long,
        failures: Long,
        storyRenders: Long = 0,
        storyFallbacks: Long = 0,
        backendAttempts: Map<String, Long> = emptyMap(),
        backendSuccesses: Map<String, Long> = emptyMap()
    ): AnalyticsDayCounters {
        require(attempts >= 0 && successes >= 0 && failures >= 0)
        require(successes + failures == attempts)
        require(storyRenders >= 0 && storyFallbacks >= 0)
        require(backendAttempts.all { (key, value) -> key in PROVIDER_BACKENDS && value >= 0 })
        require(backendSuccesses.all { (key, value) -> key in PROVIDER_BACKENDS && value >= 0 })
        require(backendSuccesses.all { (key, value) -> value <= (backendAttempts[key] ?: 0) })
        return copy(
            revision = revision + 1,
            translationAttempts = translationAttempts + attempts,
            translationSuccesses = translationSuccesses + successes,
            translationFailures = translationFailures + failures,
            storyRenderEvents = storyRenderEvents + storyRenders,
            storyMissFallbackEvents = storyMissFallbackEvents + storyFallbacks,
            backendAttempts = merge(this.backendAttempts, backendAttempts),
            backendSuccesses = merge(this.backendSuccesses, backendSuccesses)
        )
    }

    fun hasCounts() = revision > 0

    companion object {
        val PROVIDER_BACKENDS = setOf("deepseek", "zhipu", "qwen", "gpt", "gemini", "claude", "custom_openai")

        private fun merge(current: Map<String, Long>, delta: Map<String, Long>): Map<String, Long> {
            if (delta.isEmpty()) return current
            val merged = current.toMutableMap()
            for ((key, value) in delta) merged[key] = (merged[key] ?: 0) + value
            return merged
        }
    }
}
