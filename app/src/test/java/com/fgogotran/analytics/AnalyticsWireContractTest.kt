package com.fgogotran.analytics

import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import java.time.LocalDate
import kotlin.test.*

class AnalyticsWireContractTest {
    private val today = LocalDate.parse("2026-12-14")
    private val fact = AnalyticsDailyFacts(today.toString(), gameServers = setOf("jp"), translationTargets = setOf("en"))

    @Test fun sharedFixtureMatchesAndroidEncoding() {
        val box = AnalyticsOutbox(ANALYTICS_TEST_ID)
            .onForeground(AnalyticsProfile("5.0.2", 23, "en"), today.toString())
            .withSuccess(AnalyticsSuccess(fact))
            .withSuccess(AnalyticsSuccess.voice(today.toString(), AnalyticsUsageOrigin("jp")))
            .withSuccess(AnalyticsSuccess.storyLibrary(today.toString(), "zh-Hant"))
        val fixture = requireNotNull(javaClass.getResource("/qa/analytics-v2.json")).readText()
        assertEquals(Json.parseToJsonElement(fixture), Json.parseToJsonElement(AnalyticsProtocol.encode(box.nextReport()!!)))
    }

    @Test fun storageFailureAndBurstNeverBlockDelivery() = runBlocking<Unit> {
        var time = 0L
        val saved = CompletableDeferred<AnalyticsBatch>()
        var failures = 0
        val recorder = AnalyticsRecorder(this, save = {
            if (time == 0L) error("unavailable")
            saved.complete(it)
        }, retryUpload = {}, onFailure = { failures++ }, clock = { time })
        try {
            recorder.offer(today, "en", fact)
            yield()
            assertEquals(1, failures)
            coroutineScope {
                repeat(20) { launch(Dispatchers.Default) {
                    repeat(50) { recorder.offer(today, null, fact) }
                    recorder.offer(today, null, AnalyticsSuccess.storyLibrary(today.toString(), "zh-Hant").daily)
                } }
            }
            assertEquals(1, failures)
            time = 61_000L
            recorder.offer(today, null, fact)
            val batch = withTimeout(2000) { saved.await() }
            assertEquals("en", batch.uiLanguage)
            assertEquals(setOf("en"), batch.days.values.single().translationTargets)
            assertTrue(batch.days.values.single().storyLibraryUsed)
        } finally { recorder.close() }
    }

    @Test fun stalledStorageDoesNotQueueEveryRender() = runBlocking<Unit> {
        val wait = CompletableDeferred<Unit>()
        val batches = mutableListOf<AnalyticsBatch>()
        val recorder = AnalyticsRecorder(this, { batches += it; wait.await() }, {}, { fail() })
        try {
            recorder.offer(today, "en", fact)
            yield()
            repeat(1000) { recorder.offer(today, null, fact) }
            repeat(30) {
                val date = today.plusDays(it.toLong())
                recorder.offer(date, null, fact.copy(date = date.toString()))
            }
            wait.complete(Unit)
            yield()
            assertEquals(listOf(1, 7), batches.map { it.days.size })
        } finally { recorder.close() }
    }
}
