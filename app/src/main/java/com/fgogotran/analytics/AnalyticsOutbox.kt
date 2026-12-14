package com.fgogotran.analytics

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** Schema v2 with daily usage facts. No settings selections or scene text belong here. */
object AnalyticsProtocol {
    const val MAX_DATES = 7
    const val MAX_BODY_BYTES = 64 * 1024
    const val MAX_ACK_BYTES = 8 * 1024
    const val MAX_REVISION = 9_007_199_254_740_991L
    val languages = setOf("zh-Hans", "zh-Hant", "en")
    val servers = setOf("jp", "cn", "tw", "en")
    val wireJson = Json { encodeDefaults = false; ignoreUnknownKeys = true }
    // Read old ledgers without persisting or resending retired mode, backend or counter fields.
    val storageJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    fun validInstallId(value: String) = uuid.matches(value)

    fun today(): LocalDate = LocalDate.now(ZoneOffset.UTC)

    /** The previous settings file is consulted only when no isolated ledger exists yet. */
    fun restore(raw: String?, savedId: String?, today: LocalDate = today()): AnalyticsOutbox {
        val previous = if (raw != null) storageJson.decodeFromString<AnalyticsOutbox>(raw)
            else AnalyticsOutbox(savedId ?: UUID.randomUUID().toString())
        check(savedId == null || savedId == previous.installId)
        return previous.retainedThrough(today)
    }

    fun serialize(outbox: AnalyticsOutbox): String = storageJson.encodeToString(outbox).also {
        check(it.encodeToByteArray().size <= MAX_BODY_BYTES)
    }

    private val datePattern = Regex("\\d{4}-\\d{2}-\\d{2}")

    fun validDate(value: String): Boolean = runCatching {
        datePattern.matches(value) && LocalDate.parse(value).toString() == value
    }.getOrDefault(false)

    fun encode(payload: AnalyticsReport): String = wireJson.encodeToString(payload)

    fun fingerprint(payload: AnalyticsReport): String = MessageDigest.getInstance("SHA-256")
        .digest(encode(payload).encodeToByteArray()).joinToString("") { "%02x".format(it) }

    fun validAck(body: String, submitted: AnalyticsReport): Boolean = runCatching {
        if (body.encodeToByteArray().size > MAX_ACK_BYTES) return false
        val response = wireJson.decodeFromString<AnalyticsAcknowledgement>(body)
        response.schemaVersion == 2 && response.ok &&
            response.ack.stateRevision == submitted.state.revision &&
            response.ack.dailyDates.size == submitted.daily.size &&
            response.ack.dailyDates.toSet() == submitted.daily.map { it.date }.toSet()
    }.getOrDefault(false)
}

data class AnalyticsProfile(val appVersion: String, val appVersionCode: Long, val uiLanguage: String) {
    init {
        require(Regex("[A-Za-z0-9][A-Za-z0-9._+\\-]{0,39}").matches(appVersion))
        require(appVersionCode in 0..AnalyticsProtocol.MAX_REVISION)
        require(uiLanguage in AnalyticsProtocol.languages)
    }
}

@Serializable
data class AnalyticsState(
    val revision: Long,
    @SerialName("app_version") val appVersion: String,
    @SerialName("app_version_code") val appVersionCode: Long,
    @SerialName("ui_language") val uiLanguage: String,
    @SerialName("story_library_used") val storyLibraryUsed: Boolean = false,
    @SerialName("first_translation_date") val firstTranslationDate: String? = null
) {
    init {
        require(revision in 0..AnalyticsProtocol.MAX_REVISION)
        AnalyticsProfile(appVersion, appVersionCode, uiLanguage)
        require(firstTranslationDate == null || AnalyticsProtocol.validDate(firstTranslationDate))
    }
}

@Serializable
data class AnalyticsDailyFacts(
    val date: String,
    @SerialName("app_opened") val appOpened: Boolean = false,
    @SerialName("game_servers") val gameServers: Set<String> = emptySet(),
    @SerialName("translation_targets") val translationTargets: Set<String> = emptySet(),
    @SerialName("voice_servers") val voiceServers: Set<String> = emptySet(),
    @SerialName("story_library_used") val storyLibraryUsed: Boolean = false,
    @SerialName("story_library_targets") val storyLibraryTargets: Set<String> = emptySet()
) {
    init {
        require(AnalyticsProtocol.validDate(date))
        require(gameServers.all { it in AnalyticsProtocol.servers })
        require(translationTargets.all { it in AnalyticsProtocol.languages })
        require(voiceServers.all { it in AnalyticsProtocol.servers })
        require(storyLibraryTargets.all { it in AnalyticsProtocol.languages })
    }

    fun isEmpty() = !appOpened && gameServers.isEmpty() && translationTargets.isEmpty() &&
        voiceServers.isEmpty() && !storyLibraryUsed && storyLibraryTargets.isEmpty()

    fun hasTranslation() = translationTargets.isNotEmpty() || storyLibraryUsed || storyLibraryTargets.isNotEmpty()

    fun union(other: AnalyticsDailyFacts): AnalyticsDailyFacts {
        require(date == other.date)
        return copy(
            appOpened = appOpened || other.appOpened,
            gameServers = (gameServers + other.gameServers).toSortedSet(),
            translationTargets = (translationTargets + other.translationTargets).toSortedSet(),
            voiceServers = (voiceServers + other.voiceServers).toSortedSet(),
            storyLibraryUsed = storyLibraryUsed || other.storyLibraryUsed,
            storyLibraryTargets = (storyLibraryTargets + other.storyLibraryTargets).toSortedSet()
        )
    }

    fun minus(other: AnalyticsDailyFacts): AnalyticsDailyFacts {
        require(date == other.date)
        return copy(
            appOpened = appOpened && !other.appOpened,
            gameServers = (gameServers - other.gameServers).toSortedSet(),
            translationTargets = (translationTargets - other.translationTargets).toSortedSet(),
            voiceServers = (voiceServers - other.voiceServers).toSortedSet(),
            storyLibraryUsed = storyLibraryUsed && !other.storyLibraryUsed,
            storyLibraryTargets = (storyLibraryTargets - other.storyLibraryTargets).toSortedSet()
        )
    }
}

@Serializable
data class AnalyticsDayLedger(
    val known: AnalyticsDailyFacts,
    val acknowledged: AnalyticsDailyFacts = AnalyticsDailyFacts(known.date)
) {
    init { require(known.date == acknowledged.date) }
    fun pending() = known.minus(acknowledged)
}

@Serializable
data class AnalyticsReport(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("install_id") val installId: String,
    val state: AnalyticsState,
    val daily: List<AnalyticsDailyFacts> = emptyList()
)

@Serializable
private data class AnalyticsAcknowledgement(
    @SerialName("schema_version") val schemaVersion: Int,
    val ok: Boolean,
    val ack: AnalyticsAck
)

@Serializable
private data class AnalyticsAck(
    @SerialName("state_revision") val stateRevision: Long,
    @SerialName("daily_dates") val dailyDates: List<String>
)

/** One latest state and merged daily facts, never a scene/event history. */
@Serializable
data class AnalyticsOutbox(
    val installId: String,
    val state: AnalyticsState? = null,
    val acknowledgedRevision: Long = -1,
    val days: Map<String, AnalyticsDayLedger> = emptyMap(),
    val rejectedSnapshotHash: String? = null,
    val rejectedHttpStatus: Int? = null
) {
    init {
        require(AnalyticsProtocol.validInstallId(installId))
        require(acknowledgedRevision in -1..(state?.revision ?: -1))
        require(days.all { (date, ledger) -> date == ledger.known.date })
    }

    fun withProfile(profile: AnalyticsProfile): AnalyticsOutbox {
        val previous = state
        if (previous?.appVersion == profile.appVersion && previous.appVersionCode == profile.appVersionCode &&
            previous.uiLanguage == profile.uiLanguage) return this
        val revision = (previous?.revision ?: 0) + 1
        require(revision <= AnalyticsProtocol.MAX_REVISION)
        return copy(state = AnalyticsState(
            revision, profile.appVersion, profile.appVersionCode, profile.uiLanguage,
            previous?.storyLibraryUsed ?: false,
            previous?.firstTranslationDate
        ))
    }

    fun withDaily(facts: AnalyticsDailyFacts): AnalyticsOutbox {
        if (facts.isEmpty()) return this
        val previous = days[facts.date] ?: AnalyticsDayLedger(AnalyticsDailyFacts(facts.date))
        val merged = days + (facts.date to previous.copy(known = previous.known.union(facts)))
        return copy(days = merged).retainedThrough(LocalDate.parse(merged.keys.max()))
    }

    /** Include today and the preceding six UTC dates, even across offline gaps. */
    fun retainedThrough(today: LocalDate): AnalyticsOutbox {
        val window = today.minusDays(AnalyticsProtocol.MAX_DATES - 1L).toString()..today.toString()
        return copy(days = days.filter { (date, ledger) -> date in window && !ledger.known.isEmpty() })
    }

    fun withSuccess(success: AnalyticsSuccess): AnalyticsOutbox {
        val previous = checkNotNull(state) { "Profile must exist before success recording" }
        val storyLibraryUsed = previous.storyLibraryUsed || success.daily.storyLibraryUsed
        val firstTranslationDate = previous.firstTranslationDate ?: success.daily.date.takeIf { success.daily.hasTranslation() }
        val changed = storyLibraryUsed != previous.storyLibraryUsed ||
            firstTranslationDate != previous.firstTranslationDate
        val recorded = if (!changed) this
        else copy(state = previous.copy(
            revision = previous.revision + 1,
            storyLibraryUsed = storyLibraryUsed,
            firstTranslationDate = firstTranslationDate
        ))
        return recorded.withDaily(success.daily)
    }

    fun onForeground(profile: AnalyticsProfile, date: String): AnalyticsOutbox {
        return withProfile(profile).withDaily(AnalyticsDailyFacts(date, appOpened = true))
    }

    fun nextReport(maxDates: Int = AnalyticsProtocol.MAX_DATES, maxBytes: Int = AnalyticsProtocol.MAX_BODY_BYTES): AnalyticsReport? {
        require(maxDates in 1..AnalyticsProtocol.MAX_DATES)
        val latest = state ?: return null
        val pending = days.toSortedMap().values.map { it.pending() }.filterNot { it.isEmpty() }
        if (latest.revision <= acknowledgedRevision && pending.isEmpty()) return null
        var report = AnalyticsReport(2, installId, latest)
        require(AnalyticsProtocol.encode(report).encodeToByteArray().size <= maxBytes)
        for (day in pending.take(maxDates)) {
            val expanded = report.copy(daily = report.daily + day)
            if (AnalyticsProtocol.encode(expanded).encodeToByteArray().size > maxBytes) {
                require(report.daily.isNotEmpty()) { "Analytics day exceeds request size" }
                break
            }
            report = expanded
        }
        return report
    }

    fun isQuarantined(report: AnalyticsReport) = rejectedSnapshotHash == AnalyticsProtocol.fingerprint(report)

    fun quarantine(report: AnalyticsReport, status: Int): AnalyticsOutbox = copy(
        rejectedSnapshotHash = AnalyticsProtocol.fingerprint(report), rejectedHttpStatus = status
    )

    fun acknowledge(report: AnalyticsReport): AnalyticsOutbox {
        require(report.installId == installId && report.state.revision <= (state?.revision ?: -1))
        val updated = days.toMutableMap()
        for (submitted in report.daily) {
            val current = updated[submitted.date] ?: continue
            updated[submitted.date] = current.copy(
                acknowledged = current.acknowledged.union(submitted)
            )
        }
        return copy(
            acknowledgedRevision = maxOf(acknowledgedRevision, report.state.revision),
            days = updated, rejectedSnapshotHash = null, rejectedHttpStatus = null
        )
    }
}

/** Implementations must apply read-modify-write atomically, without holding a lock during HTTP. */
interface AnalyticsOutboxStore {
    suspend fun readAnalyticsOutbox(): AnalyticsOutbox
    suspend fun updateAnalyticsOutbox(change: (AnalyticsOutbox) -> AnalyticsOutbox): AnalyticsOutbox
}
