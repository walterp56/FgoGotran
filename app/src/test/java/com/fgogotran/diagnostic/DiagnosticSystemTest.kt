package com.fgogotran.diagnostic

import com.fgogotran.accessibility.AccessibilityConnectionState
import com.fgogotran.data.SettingsRepository
import com.fgogotran.data.TranslationApiProfile
import com.fgogotran.data.TranslationRequestOptions
import com.fgogotran.localization.EnglishUiText
import com.fgogotran.ui.screen.DiagnosticCategoryGroup
import com.fgogotran.ui.screen.categoryGroupFor
import com.fgogotran.ui.screen.matchesDiagnosticSearch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class DiagnosticSystemTest {

    @AfterTest
    fun cleanup() {
        DiagnosticBreadcrumbs.clear()
        val app = RuntimeEnvironment.getApplication()
        File(app.filesDir, "diagnostics").deleteRecursively()
        File(app.cacheDir, "diagnostics").deleteRecursively()
    }

    @Test
    fun `sanitizer redacts credentials, endpoints, LAN IPs, and Master names while keeping official CDN`() {
        val raw = "Failed calling https://private.example.com/v1/chat/completions?key=AIzaSy12345678901234567890 " +
            "Authorization: Bearer abcdef1234567890 key=sk-secret1234567890 at 192.168.1.50:8080 " +
            "for 藤丸立香; manifest https://cdn.fgogotran.com/db/zh-Hans/latest/manifest.json"
        val redacted = DiagnosticSanitizer.redactSecrets(raw, masterName = "藤丸立香")

        assertFalse(redacted.contains("private.example.com"))
        assertFalse(redacted.contains("AIzaSy12345678901234567890"))
        assertFalse(redacted.contains("abcdef1234567890"))
        assertFalse(redacted.contains("sk-secret1234567890"))
        assertFalse(redacted.contains("192.168.1.50"))
        assertFalse(redacted.contains("藤丸立香"))
        assertTrue(redacted.contains("https://cdn.fgogotran.com/db/zh-Hans/latest/manifest.json"))
        assertTrue(redacted.contains("[MASTER]"))
    }

    @Test
    fun `sanitizer normalizes volatile request IDs and round-trips multiline stack traces`() {
        val a = DiagnosticSanitizer.normalizeForDedup(
            "Rate limit (req_abc123456) trace 550e8400-e29b-41d4-a716-446655440000"
        )
        val b = DiagnosticSanitizer.normalizeForDedup(
            "Rate limit (req_xyz987654) trace 11111111-2222-3333-4444-555555555555"
        )
        assertEquals(a, b)

        val trace = "IllegalStateException: boom\\path\nat com.fgogotran.Foo.bar(Foo.kt:12)\nat com.fgogotran.Baz.qux(Baz.kt:34)"
        val encoded = DiagnosticSanitizer.encodeMultilineTsvField(trace)
        assertFalse(encoded.contains('\n'))
        assertFalse(encoded.contains('\t'))
        assertEquals(trace, DiagnosticSanitizer.decodeMultilineTsvField(encoded))

        val nested = IllegalStateException("outer", RuntimeException("Bearer mySecretToken123456"))
        val compact = DiagnosticSanitizer.compactStackTrace(nested)
        assertTrue(compact.contains("IllegalStateException: outer"))
        assertTrue(compact.contains("Caused by: RuntimeException: Bearer [REDACTED]"))
        assertFalse(compact.contains("mySecretToken123456"))
    }

    @Test
    fun `breadcrumbs keep bounded ring buffer and redact secrets`() {
        DiagnosticBreadcrumbs.clear()
        for (i in 1..100) {
            DiagnosticBreadcrumbs.record("Runner", "step=$i token=sk-secretkey1234567890")
        }
        val snap = DiagnosticBreadcrumbs.snapshot()
        assertEquals(80, snap.size)
        assertTrue(snap.first().message.startsWith("step=21"))
        assertTrue(snap.last().message.startsWith("step=100"))
        assertTrue(snap.none { it.message.contains("sk-secretkey1234567890") })
    }

    @Test
    fun `store preserves pre-existing legacy 15-column events even when record races startup`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val now = System.currentTimeMillis()
        val file = File(File(app.filesDir, "diagnostics"), "recent_events.tsv")
        file.parentFile?.mkdirs()
        file.writeText(
            "timestamp_ms\tlevel\tcategory\tevent_id\ttitle\tmessage\tserver\tmode\tspeaker\tdetail\tvoice_type\tvoice_name\tapi_backend\terror_code\ttext_preview\n" +
                "${now - 5000}\terror\tapp_error\tlegacy_event\t旧记录\t旧消息\tJP\tAUTO\t\t旧详情\t\t\tdeepseek\tHTTP_500\t\n",
            Charsets.UTF_8
        )

        val store = DiagnosticEventStore(app)
        // Record immediately without awaiting init to exercise the startup ordering path.
        store.record(
            level = DiagnosticEventStore.LEVEL_WARNING,
            category = DiagnosticEventStore.CATEGORY_SETUP,
            eventId = "fresh_event",
            title = "新记录",
            message = "新消息",
            timestampMs = now
        )
        waitUntil { store.events.value.size == 2 }
        val ids = store.events.value.map { it.eventId }.toSet()
        assertEquals(setOf("legacy_event", "fresh_event"), ids)
    }

    @Test
    fun `store folds duplicate bursts with repeatCount and separates distinct backends`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val store = DiagnosticEventStore(app)
        store.awaitLoaded()
        val base = System.currentTimeMillis() - 10_000L

        store.record(
            level = DiagnosticEventStore.LEVEL_ERROR,
            category = DiagnosticEventStore.CATEGORY_APP_ERROR,
            eventId = "translation_api_failed",
            title = "翻译 API 失败",
            message = "HTTP 429 (req_aaa111222)",
            detail = "context=single model=deepseek-chat",
            apiBackend = "deepseek",
            errorCode = "HTTP_429",
            timestampMs = base
        )
        store.record(
            level = DiagnosticEventStore.LEVEL_ERROR,
            category = DiagnosticEventStore.CATEGORY_APP_ERROR,
            eventId = "translation_api_failed",
            title = "翻译 API 失败",
            message = "HTTP 429 (req_bbb333444)",
            detail = "context=single model=deepseek-chat",
            apiBackend = "deepseek",
            errorCode = "HTTP_429",
            timestampMs = base + 5_000L
        )
        store.record(
            level = DiagnosticEventStore.LEVEL_ERROR,
            category = DiagnosticEventStore.CATEGORY_APP_ERROR,
            eventId = "translation_api_failed",
            title = "翻译 API 失败",
            message = "HTTP 429 (req_ccc555666)",
            detail = "context=single model=gpt-5",
            apiBackend = "gpt",
            errorCode = "HTTP_429",
            timestampMs = base + 6_000L
        )

        waitUntil { store.events.value.size == 2 && store.events.value.any { it.repeatCount == 2 } }
        val deepseekEvent = store.events.value.first { it.apiBackend == "deepseek" }
        assertEquals(2, deepseekEvent.repeatCount)
        assertEquals(base, deepseekEvent.timestampMs)
        assertEquals(base + 5_000L, deepseekEvent.lastTimestampMs)
        val gptEvent = store.events.value.first { it.apiBackend == "gpt" }
        assertEquals(1, gptEvent.repeatCount)
    }

    @Test
    fun `sync crash recording persists immediately and report includes metadata, omits textPreview by default`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val store = DiagnosticEventStore(app)
        val crashEvent = DiagnosticCrashRecorder.buildUncaughtExceptionEvent(
            threadName = "main",
            throwable = IllegalStateException("fatal boom sk-live1234567890123")
        )
        store.recordSyncForCrash(crashEvent)

        // Reload in a fresh store instance to confirm synchronous disk persistence.
        val reloadedStore = DiagnosticEventStore(app)
        val loaded = reloadedStore.awaitLoaded()
        assertEquals(1, loaded.size)
        assertEquals("uncaught_exception", loaded.first().eventId)
        assertEquals(DiagnosticEventStore.CATEGORY_CRASH, loaded.first().category)
        assertFalse(loaded.first().message.contains("sk-live1234567890123"))
        assertTrue(loaded.first().stackTrace.isNotBlank())

        val previewEvent = DiagnosticEvent(
            timestampMs = System.currentTimeMillis(),
            level = DiagnosticEventStore.LEVEL_WARNING,
            category = DiagnosticEventStore.CATEGORY_MISSING_VOICE,
            eventId = "voice_profile_missing",
            title = "找不到语音档案",
            message = "主语音表与临时语音表都未命中",
            speaker = "マシュ",
            textPreview = "藤丸立香先輩、お疲れ様です"
        )
        DiagnosticBreadcrumbs.record("Accessibility", "mode=AUTO")
        val snapshot = DiagnosticHealthSnapshot(
            versionName = "5.1.1",
            versionCode = 25L,
            isDebugBuild = false,
            androidRelease = "14",
            sdkInt = 34,
            deviceLabel = "Google Pixel 8",
            supportedAbis = listOf("arm64-v8a"),
            screenResolution = "1080x2400 (420dpi)",
            memoryClassMb = 256,
            emulatorHint = false,
            accessibilityState = AccessibilityConnectionState.CONNECTED,
            canTakeScreenshots = true,
            canPerformGestures = true,
            overlayGranted = true,
            batteryOptimizationExempt = true,
            recordAudioGranted = false,
            notificationsGranted = true,
            runnerServiceRunning = true,
            debugLoggingEnabled = false,
            foregroundTestOverrideEnabled = false,
            uiLanguage = "zh-Hant",
            targetLanguage = "zh-Hant",
            gameServer = "JP",
            translationMode = "AUTO",
            ocrEngine = "paddle",
            backend = "deepseek",
            apiModel = "deepseek-chat",
            endpointKind = "default",
            apiReady = true,
            samplingMode = "auto",
            cacheEnabled = true,
            showOriginalGameText = false,
            storyPackEnabled = true,
            storyChapterId = "oc4",
            storyChapterVersion = "2026.12",
            storyApiFallback = true,
            aiVoiceEnabled = false,
            liveVoiceEnabled = false,
            azureKeyConfigured = false,
            azureCloudKind = "global(japaneast)",
            glossaryVersion = "2026.12",
            voiceDataVersion = "2026.12",
            translationAssetsVersion = "2026.12",
            masterNameToRedact = "藤丸立香"
        )
        val context = DiagnosticReportBuilder.toReportContext(
            snapshot = snapshot,
            processExitLines = listOf("2026-12-26T00:00:00Z | ANR | status=0"),
            breadcrumbs = DiagnosticBreadcrumbs.snapshot("藤丸立香")
        )

        val defaultReport = reloadedStore.buildReport(
            eventsToExport = listOf(loaded.first(), previewEvent),
            includeTextPreview = false,
            reportContext = context
        )
        assertTrue(defaultReport.contains("[Device & Build]"))
        assertTrue(defaultReport.contains("[Runtime Health]"))
        assertTrue(defaultReport.contains("[App Configuration (Safe)]"))
        assertTrue(defaultReport.contains("[Recent Process Exits]"))
        assertTrue(defaultReport.contains("[Recent Breadcrumbs (1)]"))
        assertTrue(defaultReport.contains("cat=missing_voice"))
        assertTrue(defaultReport.contains("title=找不到语音档案"))
        assertTrue(defaultReport.contains("text_previews_included=false"))
        assertFalse(defaultReport.contains("text="))
        assertFalse(defaultReport.contains("藤丸立香"))

        val withPreviewReport = reloadedStore.buildReport(
            eventsToExport = listOf(previewEvent),
            includeTextPreview = true,
            reportContext = context
        )
        assertTrue(withPreviewReport.contains("text_previews_included=true"))
        assertTrue(withPreviewReport.contains("text=[MASTER]先輩、お疲れ様です"))
        assertFalse(withPreviewReport.contains("藤丸立香"))
    }

    @Test
    fun `exportTextReport prunes old cached export files`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val store = DiagnosticEventStore(app)
        val exportDir = File(app.cacheDir, "diagnostics").apply { mkdirs() }
        for (i in 1..5) {
            File(exportDir, "fgogotran_diagnostic_${1000L + i}.txt").apply {
                writeText("old $i")
                setLastModified(1000L + i)
            }
        }
        store.exportTextReport(emptyList())
        val remaining = exportDir.listFiles { f -> f.name.startsWith("fgogotran_diagnostic_") }.orEmpty()
        assertTrue(remaining.size <= 4, "Expected stale exports pruned, got ${remaining.size}")
    }

    @Test
    fun `endpoint classification never exposes raw custom hosts or IPs`() {
        val defaultDeepSeek = TranslationApiProfile(
            backend = SettingsRepository.BACKEND_DEEPSEEK,
            endpoint = SettingsRepository.DEFAULT_DEEPSEEK_BASE_URL,
            model = SettingsRepository.DEFAULT_DEEPSEEK_MODEL,
            apiKey = "sk-secret",
            qwenSite = SettingsRepository.QWEN_SITE_CHINA,
            sampling = SettingsRepository.defaultApiSamplingSettings(SettingsRepository.BACKEND_DEEPSEEK),
            requestOptions = TranslationRequestOptions()
        )
        assertEquals("default", DiagnosticReportBuilder.classifyEndpointKind(defaultDeepSeek))

        val lanCustom = defaultDeepSeek.copy(
            backend = SettingsRepository.BACKEND_CUSTOM_OPENAI,
            endpoint = "http://192.168.1.99:11434/v1/chat/completions"
        )
        assertEquals("custom_lan_http", DiagnosticReportBuilder.classifyEndpointKind(lanCustom))

        val httpsCustom = defaultDeepSeek.copy(
            backend = SettingsRepository.BACKEND_CUSTOM_OPENAI,
            endpoint = "https://my-private-gateway.example/v1/chat/completions"
        )
        assertEquals("custom_https", DiagnosticReportBuilder.classifyEndpointKind(httpsCustom))
    }

    @Test
    fun `diagnostic screen category grouping, search, and English localization work accurately`() {
        assertEquals(DiagnosticCategoryGroup.CRASH, categoryGroupFor(DiagnosticEventStore.CATEGORY_CRASH))
        assertEquals(DiagnosticCategoryGroup.VOICE, categoryGroupFor(DiagnosticEventStore.CATEGORY_MISSING_VOICE))
        assertEquals(DiagnosticCategoryGroup.STORY, categoryGroupFor(DiagnosticEventStore.CATEGORY_STORY))

        val sample = DiagnosticEvent(
            timestampMs = 1L,
            level = DiagnosticEventStore.LEVEL_ERROR,
            category = DiagnosticEventStore.CATEGORY_APP_ERROR,
            eventId = "translation_api_failed",
            title = "翻译 API 失败",
            message = "Rate limit exceeded",
            apiBackend = "deepseek",
            errorCode = "HTTP_429"
        )
        assertTrue(matchesDiagnosticSearch(sample, "429"))
        assertTrue(matchesDiagnosticSearch(sample, "deepseek"))
        assertTrue(matchesDiagnosticSearch(sample, "translation_api"))
        assertFalse(matchesDiagnosticSearch(sample, "azure"))

        assertEquals(
            "Android/emulator did not return a screenshot: Android internal screenshot failure",
            EnglishUiText.translate("Android/模拟器没有返回截图：Android 内部截屏失败")
        )
        assertEquals(
            "Request timed out; retry later or switch models",
            EnglishUiText.translate("请求超时，请稍后重试或更换模型")
        )
        assertEquals(
            "App crashed unexpectedly",
            EnglishUiText.translate("应用异常闪退")
        )
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(20)
        }
        assertTrue(predicate(), "Condition was not met within ${timeoutMs}ms")
    }
}
