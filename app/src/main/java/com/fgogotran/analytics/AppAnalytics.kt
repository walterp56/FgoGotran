package com.fgogotran.analytics

import android.content.Context
import com.fgogotran.BuildConfig
import com.fgogotran.data.SettingsRepository
import com.fgogotran.localization.AppLanguageManager
import com.fgogotran.translation.TranslateResult
import com.fgogotran.util.FgoLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.utils.io.core.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppAnalytics @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository
) {
    // OWNER-CONTROLLED build flag. AI must never enable, disable, reset or bypass it.
    // OFF must not initialize HTTP/workers, collect facts or touch an existing outbox.
    private val httpClient by lazy {
        HttpClient {
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = REQUEST_TIMEOUT_MS
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
                socketTimeoutMillis = REQUEST_TIMEOUT_MS
            }
        }
    }
    private val tag = "Analytics"
    private val reportingScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    private val v2Uploader by lazy {
        AnalyticsUploader(
            reportingScope,
            AnalyticsUploadSession(
                store = settingsRepository,
                send = { payload ->
                    httpClient.preparePost(ANALYTICS_ENDPOINT) {
                        contentType(ContentType.Application.Json)
                        setBody(AnalyticsProtocol.encode(payload))
                    }.execute { response ->
                        val body = if (response.status.value in 200..299) {
                            response.bodyAsChannel().readRemaining(AnalyticsProtocol.MAX_ACK_BYTES.toLong() + 1).readText()
                        } else ""
                        AnalyticsHttpResponse(response.status.value, body)
                    }
                },
                log = { message -> FgoLogger.debug(tag, message) }
            )
        )
    }
    private val recordings by lazy {
        AnalyticsRecorder(
            scope = reportingScope,
            save = { batch ->
                val profile = AnalyticsProfile(
                    BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(),
                    batch.uiLanguage ?: AppLanguageManager.effectiveLanguageTag(context)
                )
                settingsRepository.updateAnalyticsOutbox { current -> batch.applyTo(current, profile) }
                v2Uploader.requestFlush()
            },
            retryUpload = { v2Uploader.retryIfDue() },
            onFailure = { FgoLogger.debug(tag, "Analytics storage unavailable") }
        )
    }

    /** Called only by the app Activity, not accessibility-service connection. */
    fun reportAppForeground(uiLanguage: String) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        record(uiLanguage) { date -> AnalyticsDailyFacts(date, appOpened = true) }
    }

    fun reportAppProfile(uiLanguage: String) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        record(uiLanguage) { null }
    }

    /** Only the existing accepted-display and started-playback callbacks can record usage. */
    fun reportTranslationDisplayed(origin: AnalyticsUsageOrigin, displayed: List<TranslateResult>) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        record { date -> AnalyticsSuccess.translation(date, origin, displayed)?.daily }
    }

    fun reportStoryLibraryDisplayed(targetLanguage: String) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        record { date -> AnalyticsSuccess.storyLibrary(date, targetLanguage).daily }
    }

    fun reportVoicePlaybackStarted(origin: AnalyticsUsageOrigin) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        record { date -> AnalyticsSuccess.voice(date, origin).daily }
    }

    private inline fun record(uiLanguage: String? = null, facts: (String) -> AnalyticsDailyFacts?) {
        try {
            val today = AnalyticsProtocol.today()
            val daily = facts(today.toString())
            if (daily != null || uiLanguage != null) recordings.offer(today, uiLanguage, daily)
        } catch (_: Exception) {
            // The caller may be committing a render or playback. Never undo delivery for telemetry.
            FgoLogger.debug(tag, "Analytics delivery fact unavailable")
        }
    }

    private companion object {
        private const val ANALYTICS_ENDPOINT = "https://cdn.fgogotran.com/api/app-events"
        private const val REQUEST_TIMEOUT_MS = 3_000L
    }
}
