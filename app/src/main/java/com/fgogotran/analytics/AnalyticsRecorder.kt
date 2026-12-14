package com.fgogotran.analytics

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.time.LocalDate

/** At most seven unions of whitelisted flags. Never queue a render, text or HTTP body. */
internal data class AnalyticsBatch(
    val uiLanguage: String? = null,
    val days: Map<String, AnalyticsDailyFacts> = emptyMap()
) {
    fun merge(today: LocalDate, ui: String?, fact: AnalyticsDailyFacts?): AnalyticsBatch {
        val window = today.minusDays(AnalyticsProtocol.MAX_DATES - 1L).toString()..today.toString()
        val retained = days.filterKeys { it in window }
        val merged = if (fact == null || fact.date !in window) retained
            else retained + (fact.date to (retained[fact.date]?.union(fact) ?: fact))
        return AnalyticsBatch(ui ?: uiLanguage, merged)
    }

    fun applyTo(current: AnalyticsOutbox, profile: AnalyticsProfile): AnalyticsOutbox =
        days.toSortedMap().values.fold(current.withProfile(profile)) { box, day ->
            box.withSuccess(AnalyticsSuccess(day))
        }
}

internal class AnalyticsRecorder(
    scope: CoroutineScope,
    private val save: suspend (AnalyticsBatch) -> Unit,
    private val retryUpload: () -> Unit,
    private val onFailure: () -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private var pending = AnalyticsBatch()
    private var dirty = false
    private var retryAfter: Long? = null

    private val worker = scope.launch {
        for (ignored in signal) {
            val batch = synchronized(lock) {
                if (!dirty || retryAfter?.let { clock() < it } == true) null
                else pending.also { dirty = false }
            } ?: continue
            try {
                save(batch)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    dirty = true
                    retryAfter = clock() + 60_000L
                }
                onFailure()
            }
        }
    }

    fun offer(today: LocalDate, ui: String?, day: AnalyticsDailyFacts?) {
        val write = synchronized(lock) {
            val next = pending.merge(today, ui, day)
            if (pending != next) {
                pending = next
                dirty = true
            }
            dirty && retryAfter?.let { clock() < it } != true
        }
        if (write) signal.trySend(Unit) else retryUpload()
    }

    internal fun close() = worker.cancel()
}
