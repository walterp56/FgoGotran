package com.fgogotran.translation

import io.ktor.client.plugins.HttpRequestTimeoutException
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TranslationApiErrorPolicyTest {

    @Test
    fun `classifies auth quota client rate-limit transient and format failures distinctly`() {
        for (status in listOf(401, 402, 403)) {
            val error = TranslationApiHttpException(status, "auth-$status")
            assertEquals(TranslationApiErrorKind.AUTH_OR_QUOTA, TranslationApiErrorPolicy.classify(error))
            assertTrue(TranslationApiErrorPolicy.isCredentialOrQuotaFailure(error))
            assertFalse(TranslationApiErrorPolicy.canSplitIntoFieldFallbacks(TranslationApiErrorPolicy.classify(error)))
            assertNull(TranslationApiErrorPolicy.retryDelayMillisOrNull(error, attemptsUsed = 1, attemptLimit = 3))
        }

        for (error in listOf(
            TranslationApiHttpException(400, "bad request"),
            TranslationApiHttpException(404, "not found"),
            TranslationApiHttpException(422, "unprocessable"),
            ApiOutputLimitException()
        )) {
            val kind = TranslationApiErrorPolicy.classify(error)
            assertEquals(TranslationApiErrorKind.NON_RETRYABLE_CLIENT, kind)
            assertFalse(TranslationApiErrorPolicy.isCredentialOrQuotaFailure(kind))
            assertFalse(TranslationApiErrorPolicy.canSplitIntoFieldFallbacks(kind))
            assertNull(TranslationApiErrorPolicy.retryDelayMillisOrNull(error, attemptsUsed = 1, attemptLimit = 3))
        }

        val rateLimited = TranslationApiHttpException(429, "too many requests")
        assertEquals(TranslationApiErrorKind.RATE_LIMITED, TranslationApiErrorPolicy.classify(rateLimited))
        assertFalse(TranslationApiErrorPolicy.canSplitIntoFieldFallbacks(TranslationApiErrorKind.RATE_LIMITED))
        assertEquals(
            TranslationApiErrorPolicy.DEFAULT_RATE_LIMIT_DELAY_MS,
            TranslationApiErrorPolicy.retryDelayMillisOrNull(rateLimited, attemptsUsed = 1, attemptLimit = 3)
        )
        assertNull(TranslationApiErrorPolicy.retryDelayMillisOrNull(rateLimited, attemptsUsed = 2, attemptLimit = 3))

        for (error in listOf(
            TranslationApiHttpException(408, "timeout"),
            TranslationApiHttpException(500, "internal"),
            TranslationApiHttpException(502, "bad gateway"),
            TranslationApiHttpException(503, "unavailable"),
            HttpRequestTimeoutException("https://offline.invalid", 20_000L),
            IOException("connection reset")
        )) {
            val kind = TranslationApiErrorPolicy.classify(error)
            assertEquals(TranslationApiErrorKind.TRANSIENT_NETWORK_OR_SERVER, kind)
            assertFalse(TranslationApiErrorPolicy.canSplitIntoFieldFallbacks(kind))
            assertEquals(400L, TranslationApiErrorPolicy.retryDelayMillisOrNull(error, 1, 3, allowMultipleTransientRetries = true))
            assertEquals(1_000L, TranslationApiErrorPolicy.retryDelayMillisOrNull(error, 2, 3, allowMultipleTransientRetries = true))
            assertEquals(400L, TranslationApiErrorPolicy.retryDelayMillisOrNull(error, 1, 3, allowMultipleTransientRetries = false))
            assertNull(TranslationApiErrorPolicy.retryDelayMillisOrNull(error, 2, 3, allowMultipleTransientRetries = false))
        }

        for (error in listOf(
            IllegalArgumentException("Translation response item count 0 != expected 2"),
            Exception("Chat completions API returned non-JSON response"),
            Exception("Chat completions API returned invalid response"),
            Exception("Claude returned empty response")
        )) {
            val kind = TranslationApiErrorPolicy.classify(error)
            assertEquals(TranslationApiErrorKind.FORMAT_OR_CONTRACT, kind)
            assertTrue(TranslationApiErrorPolicy.canSplitIntoFieldFallbacks(kind))
            assertEquals(0L, TranslationApiErrorPolicy.retryDelayMillisOrNull(error, 1, 3))
        }
    }

    @Test
    fun `parses retry-after seconds and http dates and fails fast on long rate-limit waits`() {
        assertEquals(2_000L, TranslationApiErrorPolicy.parseRetryAfterMillis("2"))
        assertEquals(0L, TranslationApiErrorPolicy.parseRetryAfterMillis("0"))
        assertNull(TranslationApiErrorPolicy.parseRetryAfterMillis("-5"))
        assertNull(TranslationApiErrorPolicy.parseRetryAfterMillis("not-a-date"))

        val now = ZonedDateTime.parse("Wed, 30 Dec 2026 04:00:00 GMT", DateTimeFormatter.RFC_1123_DATE_TIME)
        val futureHeader = DateTimeFormatter.RFC_1123_DATE_TIME.format(now.plusSeconds(3))
        assertEquals(3_000L, TranslationApiErrorPolicy.parseRetryAfterMillis(futureHeader, now.toInstant().toEpochMilli()))

        val shortWait = TranslationApiHttpException(429, "slow down", retryAfterMillis = 2_000L)
        assertEquals(2_000L, TranslationApiErrorPolicy.retryDelayMillisOrNull(shortWait, 1, 3))

        val longWait = TranslationApiHttpException(429, "wait 30s", retryAfterMillis = 30_000L)
        assertNull(TranslationApiErrorPolicy.retryDelayMillisOrNull(longWait, 1, 3))
    }
}
