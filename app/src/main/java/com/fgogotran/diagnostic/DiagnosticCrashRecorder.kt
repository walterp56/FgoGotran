package com.fgogotran.diagnostic

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.fgogotran.util.FgoLogger
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

data class ProcessExitRecord(
    val timestampMs: Long,
    val reason: Int,
    val reasonLabel: String,
    val status: Int,
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    val description: String
)

/**
 * Captures uncaught JVM exceptions synchronously before process termination and imports historical
 * Android 11+ (API 30+) process exit reasons (crashes, native crashes, ANRs, low-memory kills).
 */
object DiagnosticCrashRecorder {
    private const val TAG = "CrashRecorder"
    private const val PREFS_NAME = "fgogotran_diagnostics_meta"
    private const val KEY_LAST_IMPORTED_EXIT_MS = "last_imported_exit_ms"
    private const val UNCAUGHT_MATCH_WINDOW_MS = 10_000L
    private val installed = AtomicBoolean(false)

    fun installUncaughtHandler(diagnosticEventStore: DiagnosticEventStore) {
        if (installed.compareAndSet(false, true)) {
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    val event = buildUncaughtExceptionEvent(thread.name, throwable)
                    diagnosticEventStore.recordSyncForCrash(event)
                }
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    fun install(context: Context, diagnosticEventStore: DiagnosticEventStore) {
        installUncaughtHandler(diagnosticEventStore)
        importHistoricalExits(context.applicationContext, diagnosticEventStore)
    }

    internal fun buildUncaughtExceptionEvent(
        threadName: String,
        throwable: Throwable,
        timestampMs: Long = System.currentTimeMillis()
    ): DiagnosticEvent {
        val errorClass = throwable::class.java.simpleName.ifBlank { throwable::class.java.name }
        val cleanMessage = DiagnosticSanitizer.redactSecrets(
            throwable.message.orEmpty().trim().ifBlank { errorClass }
        )
        return DiagnosticEvent(
            timestampMs = timestampMs,
            level = DiagnosticEventStore.LEVEL_ERROR,
            category = DiagnosticEventStore.CATEGORY_CRASH,
            eventId = "uncaught_exception",
            title = "应用异常闪退",
            message = cleanMessage,
            detail = "thread=$threadName",
            errorCode = errorClass,
            stackTrace = DiagnosticSanitizer.compactStackTrace(throwable, maxFrames = 8)
        )
    }

    fun collectRecentAbnormalExits(context: Context, maxResults: Int = 5): List<ProcessExitRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
            am.getHistoricalProcessExitReasons(context.packageName, 0, maxResults * 2)
                .asSequence()
                .filter { isAbnormalExitReason(it.reason) }
                .take(maxResults)
                .map { info ->
                    ProcessExitRecord(
                        timestampMs = info.timestamp,
                        reason = info.reason,
                        reasonLabel = exitReasonLabel(info.reason),
                        status = info.status,
                        importance = info.importance,
                        pssKb = info.pss,
                        rssKb = info.rss,
                        description = DiagnosticSanitizer.redactSecrets(info.description.orEmpty().trim())
                            .take(180)
                    )
                }
                .toList()
        }.onFailure {
            FgoLogger.warn(TAG, "Unable to read historical process exit reasons", it)
        }.getOrDefault(emptyList())
    }

    fun importHistoricalExits(context: Context, diagnosticEventStore: DiagnosticEventStore) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val prefs = runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return
        val lastImportedAt = prefs.getLong(KEY_LAST_IMPORTED_EXIT_MS, 0L)
        val abnormalExits = collectRecentAbnormalExits(context, maxResults = 5)
            .filter { it.timestampMs > lastImportedAt }
            .sortedBy { it.timestampMs }
        if (abnormalExits.isEmpty()) return

        var newestTimestamp = lastImportedAt
        val existingUncaughtTimestamps = diagnosticEventStore.events.value
            .filter { it.eventId == "uncaught_exception" }
            .map { it.timestampMs }

        for (exit in abnormalExits) {
            if (exit.timestampMs > newestTimestamp) newestTimestamp = exit.timestampMs
            val alreadyCapturedAsUncaught = exit.reason == ApplicationExitInfo.REASON_CRASH &&
                existingUncaughtTimestamps.any { kotlin.math.abs(it - exit.timestampMs) <= UNCAUGHT_MATCH_WINDOW_MS }
            if (alreadyCapturedAsUncaught) continue

            val (eventId, title, level) = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> Triple(
                    "process_exit_native_crash",
                    "应用底层闪退（Native Crash）",
                    DiagnosticEventStore.LEVEL_ERROR
                )
                ApplicationExitInfo.REASON_ANR -> Triple(
                    "process_exit_anr",
                    "应用无响应（ANR）",
                    DiagnosticEventStore.LEVEL_ERROR
                )
                ApplicationExitInfo.REASON_LOW_MEMORY -> Triple(
                    "process_exit_low_memory",
                    "应用因内存不足被系统终止",
                    DiagnosticEventStore.LEVEL_WARNING
                )
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> Triple(
                    "process_exit_resource_limit",
                    "应用因资源限制被系统终止",
                    DiagnosticEventStore.LEVEL_WARNING
                )
                else -> Triple(
                    "process_exit_crash",
                    "应用异常退出",
                    DiagnosticEventStore.LEVEL_ERROR
                )
            }
            val memoryNote = buildString {
                if (exit.pssKb > 0L) append("pss=${exit.pssKb / 1024}MB")
                if (exit.rssKb > 0L) {
                    if (isNotEmpty()) append(' ')
                    append("rss=${exit.rssKb / 1024}MB")
                }
                if (exit.status != 0) {
                    if (isNotEmpty()) append(' ')
                    append("status=${exit.status}")
                }
            }
            diagnosticEventStore.record(
                level = level,
                category = DiagnosticEventStore.CATEGORY_CRASH,
                eventId = eventId,
                title = title,
                message = exit.description.ifBlank { exit.reasonLabel },
                detail = memoryNote,
                errorCode = exit.reasonLabel,
                timestampMs = exit.timestampMs
            )
        }
        prefs.edit().putLong(KEY_LAST_IMPORTED_EXIT_MS, newestTimestamp).apply()
    }

    internal fun isAbnormalExitReason(reason: Int): Boolean {
        return reason == ApplicationExitInfo.REASON_CRASH ||
            reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
            reason == ApplicationExitInfo.REASON_ANR ||
            reason == ApplicationExitInfo.REASON_LOW_MEMORY ||
            reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ||
            reason == ApplicationExitInfo.REASON_SIGNALED
    }

    internal fun exitReasonLabel(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        else -> "REASON_$reason"
    }

    fun formatExitForExport(record: ProcessExitRecord): String {
        val parts = mutableListOf(
            Instant.ofEpochMilli(record.timestampMs).toString(),
            record.reasonLabel,
            "status=${record.status}"
        )
        if (record.pssKb > 0L) parts += "pss=${record.pssKb / 1024}MB"
        if (record.rssKb > 0L) parts += "rss=${record.rssKb / 1024}MB"
        if (record.description.isNotBlank()) parts += "desc=${record.description}"
        return parts.joinToString(" | ")
    }
}
