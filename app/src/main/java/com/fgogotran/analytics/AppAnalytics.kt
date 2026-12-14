package com.fgogotran.analytics

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import com.fgogotran.BuildConfig
import com.fgogotran.data.SettingsRepository
import com.fgogotran.localization.AppLanguageManager
import com.fgogotran.translation.TranslateResult
import com.fgogotran.util.FgoLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.utils.io.core.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneOffset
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
                    val response = httpClient.post(ANALYTICS_ENDPOINT) {
                        contentType(ContentType.Application.Json)
                        setBody(AnalyticsProtocol.encode(payload))
                    }
                    val body = if (response.status.value in 200..299) {
                        response.bodyAsChannel().readRemaining(AnalyticsProtocol.MAX_ACK_BYTES.toLong() + 1).readText()
                    } else ""
                    AnalyticsHttpResponse(response.status.value, body)
                },
                log = { message -> FgoLogger.debug(tag, message) }
            )
        )
    }
    private sealed interface Recording {
        data class Profile(val uiLanguage: String, val foregroundDate: String?) : Recording
        data class Success(val facts: AnalyticsSuccess, val uiLanguage: String) : Recording
        data class Counter(
            val date: String,
            val attempts: Long,
            val successes: Long,
            val failures: Long,
            val storyRenders: Long = 0,
            val storyFallbacks: Long = 0,
            val backendAttempts: Map<String, Long> = emptyMap(),
            val backendSuccesses: Map<String, Long> = emptyMap()
        ) : Recording
    }
    private val recordings by lazy { Channel<Recording>(Channel.UNLIMITED) }

    init {
        // One FIFO recorder preserves profile and A -> B -> A success order without UI/HTTP waits.
        if (BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) {
            reportingScope.launch {
                for (recording in recordings) {
                    try {
                        if (recording is Recording.Counter) {
                            settingsRepository.updateAnalyticsOutbox { current ->
                                current.withCounters(
                                    recording.date,
                                    recording.attempts,
                                    recording.successes,
                                    recording.failures,
                                    recording.storyRenders,
                                    recording.storyFallbacks,
                                    recording.backendAttempts,
                                    recording.backendSuccesses
                                )
                            }
                            v2Uploader.requestFlush()
                            continue
                        }
                        val uiLanguage = when (recording) {
                            is Recording.Profile -> recording.uiLanguage
                            is Recording.Success -> recording.uiLanguage
                            is Recording.Counter -> error("handled above")
                        }
                        val profile = AnalyticsProfile(currentVersionName(), currentVersionCode(), uiLanguage)
                        settingsRepository.updateAnalyticsOutbox { current ->
                            when (recording) {
                                is Recording.Profile -> if (recording.foregroundDate == null) current.withProfile(profile)
                                    else current.onForeground(profile, recording.foregroundDate)
                                is Recording.Success -> current.withProfile(profile).withSuccess(recording.facts)
                                is Recording.Counter -> current
                            }
                        }
                        v2Uploader.requestFlush()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        FgoLogger.debug(tag, "Analytics v2 persistence unavailable; existing facts retained")
                    }
                }
            }
        }
    }

    /** Called only by the app Activity, not accessibility-service connection. */
    fun reportAppForeground(uiLanguage: String) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        recordings.trySend(Recording.Profile(uiLanguage, currentUtcDate()))
    }

    fun reportAppProfile(uiLanguage: String) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        recordings.trySend(Recording.Profile(uiLanguage, foregroundDate = null))
    }

    /** Call after the existing valid-display decision, never after OCR/API completion alone. */
    fun reportTranslationDisplayed(origin: AnalyticsUsageOrigin, displayed: List<TranslateResult>) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        recordSuccess { AnalyticsSuccess.translation(currentUtcDate(), origin, displayed) }
    }

    /**
     * Call only after a dialogue/choice was actually painted from the chapter DB.
     * A pack hit proves the DB was downloaded and verified; a download alone does not count.
     */
    fun reportStoryLibraryDisplayed(targetLanguage: String) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        recordSuccess { AnalyticsSuccess.storyLibrary(currentUtcDate(), targetLanguage) }
        reportStoryRender()
    }
    /** Call immediately after actual playback starts, including cached audio. */
    fun reportVoicePlaybackStarted(origin: AnalyticsUsageOrigin) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        recordSuccess { AnalyticsSuccess.voice(currentUtcDate(), origin) }
    }

    /**
     * Best-effort translation outcome counters. Only countable results are attempts;
     * warnings, punctuation-only paths and non-translation rows are excluded.
     * Analytics failure never affects the translation result.
     */
    fun reportTranslationOutcome(results: List<TranslateResult>) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        try {
            // Cached/chapter-DB results are delivered from local data, not a new
            // translation attempt; keep them out of the success-rate denominator.
            val countable = results.filter { it.countsAsUsage && !it.cached }
            if (countable.isEmpty()) return
            val successes = countable.count {
                !it.isFailure && it.backend != "none" && it.translatedText.isNotBlank()
            }
            val backendAttempts = mutableMapOf<String, Long>()
            val backendSuccesses = mutableMapOf<String, Long>()
            for (result in countable) {
                if (result.cached || result.backend !in AnalyticsDayCounters.PROVIDER_BACKENDS) continue
                backendAttempts[result.backend] = (backendAttempts[result.backend] ?: 0) + 1
                if (!result.isFailure && result.translatedText.isNotBlank()) {
                    backendSuccesses[result.backend] = (backendSuccesses[result.backend] ?: 0) + 1
                }
            }
            recordings.trySend(Recording.Counter(
                date = currentUtcDate(),
                attempts = countable.size.toLong(),
                successes = successes.toLong(),
                failures = (countable.size - successes).toLong(),
                backendAttempts = backendAttempts,
                backendSuccesses = backendSuccesses
            ))
        } catch (_: Exception) {
            FgoLogger.debug(tag, "Translation outcome counters unavailable; output unaffected")
        }
    }

    /** Record a failed attempt that produced no TranslateResult (timeout/exception). */
    fun reportTranslationFailure(count: Int = 1, backend: String? = null) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED || count <= 0) return
        try {
            val backendAttempts = if (backend in AnalyticsDayCounters.PROVIDER_BACKENDS) {
                mapOf(backend!! to count.toLong())
            } else {
                emptyMap()
            }
            recordings.trySend(Recording.Counter(
                date = currentUtcDate(),
                attempts = count.toLong(),
                successes = 0,
                failures = count.toLong(),
                backendAttempts = backendAttempts
            ))
        } catch (_: Exception) {
            FgoLogger.debug(tag, "Translation failure counters unavailable; output unaffected")
        }
    }

    /** One counted scene that actually painted a rendered Story Library line. */
    fun reportStoryRender() {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        try {
            recordings.trySend(Recording.Counter(
                date = currentUtcDate(),
                attempts = 0,
                successes = 0,
                failures = 0,
                storyRenders = 1
            ))
        } catch (_: Exception) {
            FgoLogger.debug(tag, "Story render counters unavailable; output unaffected")
        }
    }

    /** A Story pack miss that actually used the API fallback for the scene. */
    fun reportStoryFallback() {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        try {
            recordings.trySend(Recording.Counter(
                date = currentUtcDate(),
                attempts = 0,
                successes = 0,
                failures = 0,
                storyFallbacks = 1
            ))
        } catch (_: Exception) {
            FgoLogger.debug(tag, "Story fallback counters unavailable; output unaffected")
        }
    }

    private fun recordSuccess(create: () -> AnalyticsSuccess?) {
        if (!BuildConfig.AWS_USAGE_ANALYTICS_ENABLED) return
        try {
            val success = create() ?: return
            // Only compact facts enter IO; analytics failure must not undo display/playback.
            recordings.trySend(Recording.Success(success, AppLanguageManager.effectiveLanguageTag(context)))
        } catch (_: Exception) {
            FgoLogger.debug(tag, "Analytics v2 delivery fact unavailable; output unaffected")
        }
    }

    private fun currentVersionName(): String {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        return packageInfo.versionName ?: "unknown"
    }

    private fun currentVersionCode(): Long {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        return PackageInfoCompat.getLongVersionCode(packageInfo)
    }

    private fun currentUtcDate(): String = Instant.now().atZone(ZoneOffset.UTC).toLocalDate().toString()

    private companion object {
        private const val ANALYTICS_ENDPOINT = "https://cdn.fgogotran.com/api/app-events"
        private const val REQUEST_TIMEOUT_MS = 3_000L
    }
}
