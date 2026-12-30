package com.fgogotran.translation

import io.ktor.client.plugins.HttpRequestTimeoutException
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal class TranslationApiHttpException(
    val statusCode: Int,
    message: String,
    val retryAfterMillis: Long? = null
) : Exception(message)

internal enum class TranslationApiErrorKind {
    /** 401, 402, 403 — invalid key, forbidden, or insufficient balance/quota. */
    AUTH_OR_QUOTA,
    /** 400, 404, 422, ApiOutputLimitException, or other permanent client/model failures. */
    NON_RETRYABLE_CLIENT,
    /** 429 — rate limit; bounded backoff only, never split/fan-out into per-item requests. */
    RATE_LIMITED,
    /** 408, 500..599, timeouts, IO failures; bounded backoff only, never split/fan-out. */
    TRANSIENT_NETWORK_OR_SERVER,
    /** Malformed JSON, wrong item count, placeholder echo, or empty model response; safe to split/repair. */
    FORMAT_OR_CONTRACT
}

internal object TranslationApiErrorPolicy {
    const val DEFAULT_RATE_LIMIT_DELAY_MS = 1_500L
    const val MAX_BLOCKING_RATE_LIMIT_DELAY_MS = 5_000L
    private const val MAX_PARSED_RETRY_AFTER_SECONDS = 3_600L
    private val TRANSIENT_BACKOFF_DELAYS_MS = longArrayOf(400L, 1_000L)

    fun classify(error: Throwable): TranslationApiErrorKind {
        if (error is TranslationApiHttpException) {
            return when (error.statusCode) {
                401, 402, 403 -> TranslationApiErrorKind.AUTH_OR_QUOTA
                429 -> TranslationApiErrorKind.RATE_LIMITED
                408, in 500..599 -> TranslationApiErrorKind.TRANSIENT_NETWORK_OR_SERVER
                else -> TranslationApiErrorKind.NON_RETRYABLE_CLIENT
            }
        }
        if (error is ApiOutputLimitException) {
            return TranslationApiErrorKind.NON_RETRYABLE_CLIENT
        }
        if (error is HttpRequestTimeoutException || error is IOException) {
            return TranslationApiErrorKind.TRANSIENT_NETWORK_OR_SERVER
        }
        if (error is IllegalArgumentException) {
            return TranslationApiErrorKind.FORMAT_OR_CONTRACT
        }
        val message = error.message.orEmpty()
        return when {
            message.contains("timeout", ignoreCase = true) ->
                TranslationApiErrorKind.TRANSIENT_NETWORK_OR_SERVER
            message.contains("returned non-JSON", ignoreCase = true) ||
                message.contains("returned invalid response", ignoreCase = true) ||
                message.contains("returned empty", ignoreCase = true) ->
                TranslationApiErrorKind.FORMAT_OR_CONTRACT
            else -> TranslationApiErrorKind.NON_RETRYABLE_CLIENT
        }
    }

    fun isCredentialOrQuotaFailure(kind: TranslationApiErrorKind): Boolean =
        kind == TranslationApiErrorKind.AUTH_OR_QUOTA

    fun isCredentialOrQuotaFailure(error: Throwable): Boolean =
        isCredentialOrQuotaFailure(classify(error))

    fun canSplitIntoFieldFallbacks(kind: TranslationApiErrorKind): Boolean =
        kind == TranslationApiErrorKind.FORMAT_OR_CONTRACT

    /**
     * Delay in milliseconds before retrying the SAME request after [attemptsUsed] failed attempts,
     * or `null` when the request must stop immediately without another retry.
     */
    fun retryDelayMillisOrNull(
        error: Throwable,
        attemptsUsed: Int,
        attemptLimit: Int,
        allowMultipleTransientRetries: Boolean = true
    ): Long? {
        if (attemptsUsed >= attemptLimit) return null
        return when (classify(error)) {
            TranslationApiErrorKind.AUTH_OR_QUOTA,
            TranslationApiErrorKind.NON_RETRYABLE_CLIENT -> null

            TranslationApiErrorKind.FORMAT_OR_CONTRACT -> 0L

            TranslationApiErrorKind.RATE_LIMITED -> {
                if (attemptsUsed >= 2) return null
                val requested = (error as? TranslationApiHttpException)?.retryAfterMillis
                val delayMs = requested ?: DEFAULT_RATE_LIMIT_DELAY_MS
                delayMs.takeIf { it in 0L..MAX_BLOCKING_RATE_LIMIT_DELAY_MS }
            }

            TranslationApiErrorKind.TRANSIENT_NETWORK_OR_SERVER -> {
                val maxAttempts = if (allowMultipleTransientRetries) attemptLimit else minOf(attemptLimit, 2)
                if (attemptsUsed >= maxAttempts) return null
                val index = (attemptsUsed - 1).coerceIn(0, TRANSIENT_BACKOFF_DELAYS_MS.lastIndex)
                TRANSIENT_BACKOFF_DELAYS_MS[index]
            }
        }
    }

    fun parseRetryAfterMillis(headerValue: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
        val raw = headerValue?.trim()?.takeIf(String::isNotEmpty) ?: return null
        raw.toLongOrNull()?.let { seconds ->
            return if (seconds >= 0L) {
                seconds.coerceAtMost(MAX_PARSED_RETRY_AFTER_SECONDS) * 1_000L
            } else {
                null
            }
        }
        return runCatching {
            val targetMillis = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant()
                .toEpochMilli()
            (targetMillis - nowMillis).coerceAtLeast(0L)
        }.getOrNull()
    }
}
