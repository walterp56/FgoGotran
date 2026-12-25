package com.fgogotran.storylibrary

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Read-only reader for a downloaded Story Library chapter database.
 *
 * Schema (`PRAGMA user_version = 1`) is produced by
 * `story_builder/build-story-db.mjs`: `meta`, `scripts`, `entries`,
 * `script_openings`, and the optional `entry_variants` table, with indexes on
 * `jp_hash`, `jp_norm`, `(script_id, position)`, and the variant hash.
 *
 * Matching order mirrors the published contract: exact normalized hash first, then
 * the stored story flow (`script_id` + `position`), with speaker and sequence used
 * to disambiguate repeated lines. A line with a `[%1]` player-name slot cannot hash
 * to its rendered capture, so it is also matched on the slot-free template; see
 * [slotRows]. `[&male:female]` rows have two legal renderings; the masculine side
 * is the stored `jp_norm`/`jp_hash`, and the variant index adds the other side to
 * the exact, slot, fuzzy, window, and opening indexes. `script_openings` supports
 * the wrong-chapter warning. The approximate index is built on the first miss and
 * folds OCR-only damage; see [StoryFuzzyMatcher].
 */
internal class StoryChapterDatabase private constructor(
    private val db: SQLiteDatabase,
    val chapterId: String,
    val contentVersion: String,
    /** `fgogotran-ocr-v3` for packs whose key drops the emphasis marks; empty on legacy packs. */
    val normalization: String,
    val status: String,
    val entryCount: Int,
    private val names: Map<String, NameTargets>
) {
    data class NameTargets(val cn: String, val tw: String, val en: String)

    /** One line that names the exact pack a lookup is reading; logs only, never matched. */
    fun describe(): String = "$chapterId@$contentVersion entries=$entryCount " +
        "normalization=${normalization.ifBlank { "legacy" }}"

    /** Built on the first approximate miss; exact lookups never pay for it. */
    private val fuzzyIndex: FuzzyIndex by lazy { buildFuzzyIndex() }

    /** Rows whose line carries a `[%1]` slot; see [StoryOcrNormalizer.slotKey]. */
    private val slotIndex: SlotIndex by lazy { buildSlotIndex() }

    /**
     * Non-base renderings of `[&male:female]` rows, keyed the same way as the exact
     * and approximate indexes. Built on the first miss that needs it; a pack whose
     * rows carry no gender control builds an empty index once and never pays again.
     */
    private val variantIndex: VariantIndex by lazy { buildVariantIndex() }

    /**
     * First line of every script, keyed like the fuzzy index.
     *
     * A scene opens with a line almost no other scene shares, so when no flow is
     * confirmed this is the only place that can say which script is on screen.
     */
    private val openings: List<Opening> by lazy { buildOpenings() }

    private val nameEntries: List<StoryFuzzyMatcher.Entry> by lazy {
        names.entries.mapIndexed { index, (key, targets) ->
            StoryFuzzyMatcher.Entry(index, key, key, "", -1, targets.cn, targets.tw, targets.en)
        }
    }

    private class FuzzyIndex(
        val dialogue: List<StoryFuzzyMatcher.Entry>,
        val choices: List<StoryFuzzyMatcher.Entry>
    )

    private class SlotIndex(
        val dialogue: List<StoryFuzzyMatcher.Entry>,
        val choices: List<StoryFuzzyMatcher.Entry>
    )

    /**
     * One non-base rendering of a gender-controlled row. [row] always carries the
     * pack's stored (masculine) hash and translations; [gender] is the side this
     * variant represents, or [StoryOcrNormalizer.GENDER_MIXED].
     */
    private data class Variant(
        val row: Row,
        val gender: String,
        val hash: String,
        val norm: String
    )

    private class VariantIndex(
        val byHash: Map<String, List<Variant>>,
        val fuzzyDialogue: List<StoryFuzzyMatcher.Entry>,
        val fuzzyChoices: List<StoryFuzzyMatcher.Entry>,
        val slotDialogue: List<StoryFuzzyMatcher.Entry>,
        val slotChoices: List<StoryFuzzyMatcher.Entry>,
        val openings: List<Opening>,
        val openingHashes: List<String>
    ) {
        val isEmpty: Boolean
            get() = byHash.isEmpty() && fuzzyDialogue.isEmpty() && fuzzyChoices.isEmpty() &&
                slotDialogue.isEmpty() && slotChoices.isEmpty() && openings.isEmpty()

        companion object {
            val EMPTY = VariantIndex(
                byHash = emptyMap(),
                fuzzyDialogue = emptyList(),
                fuzzyChoices = emptyList(),
                slotDialogue = emptyList(),
                slotChoices = emptyList(),
                openings = emptyList(),
                openingHashes = emptyList()
            )
        }
    }

    /** One `script_openings` row: the script's first line, already folded for matching. */
    data class Opening(val scriptId: String, val seq: Int, val key: String)

    data class Row(
        val seq: Int,
        val scriptId: String,
        val position: Int,
        val type: String,
        val jpName: String,
        val jpHash: String,
        val jpDialog: String,
        val choiceGroup: String?,
        val cnName: String,
        val cnDialog: String,
        val twName: String,
        val twDialog: String,
        val enName: String,
        val enDialog: String
    ) {
        /** Render size the pack attached to this line; [DialogueSize.NORMAL] without a marker. */
        val dialogueSize: DialogueSize = DialogueSize.of(jpDialog)

        /** [jpDialog] without the leading size marker, for display and history. */
        val jpText: String = DialogueSize.strip(jpDialog)

        fun name(targetLocale: String): String = when (StoryLocale.of(targetLocale)) {
            StoryLocale.CN -> cnName
            StoryLocale.TW -> twName
            StoryLocale.EN -> enName
        }

        fun dialog(targetLocale: String): String = when (StoryLocale.of(targetLocale)) {
            StoryLocale.CN -> cnDialog
            StoryLocale.TW -> twDialog
            StoryLocale.EN -> enDialog
        }

        val isChoice: Boolean get() = type == "choice"
    }

    /**
     * Dialogue rows for an exact hash.
     *
     * The frame carries its own kind, so a dialogue box never answers with a
     * button's row. Punctuation is not part of the key, which makes short lines
     * collide across kinds: the pilot pack normalizes `だって……、` (dialogue) and
     * `だって……！` (choice) to the same hash.
     */
    fun dialogueRowsForHash(hash: String): List<Row> {
        if (hash.isEmpty()) return emptyList()
        val rows = query(
            "WHERE jp_hash = ? AND type <> 'choice' ORDER BY seq LIMIT $MAX_CANDIDATES",
            arrayOf(hash)
        )
        if (rows.isNotEmpty()) return rows
        return variantRowsForHash(hash, choice = false)
    }

    fun choiceRowsForHash(hash: String): List<Row> {
        if (hash.isEmpty()) return emptyList()
        val rows = query(
            "WHERE jp_hash = ? AND type = 'choice' ORDER BY seq LIMIT $MAX_CANDIDATES",
            arrayOf(hash)
        )
        if (rows.isNotEmpty()) return rows
        return variantRowsForHash(hash, choice = true)
    }

    /** Every choice row of one group, in story order; empty for a blank group. */
    fun choiceRowsForGroup(group: String): List<Row> {
        if (group.isBlank()) return emptyList()
        return query(
            "WHERE choice_group = ? AND type = 'choice' ORDER BY seq",
            arrayOf(group)
        )
    }

    /**
     * Exact lookup for the rendered side of a `[&male:female]` row. The stored
     * `jp_hash` only describes the masculine side, so a female capture reaches the
     * same row through this index.
     */
    private fun variantRowsForHash(hash: String, choice: Boolean): List<Row> {
        val variants = variantIndex.byHash[hash] ?: return emptyList()
        val rows = ArrayList<Row>(variants.size)
        val seen = HashSet<Int>(variants.size)
        for (variant in variants) {
            val row = variant.row
            if (row.isChoice != choice) continue
            if (!seen.add(row.seq)) continue
            rows.add(row)
            if (rows.size >= MAX_CANDIDATES) break
        }
        return rows
    }

    /**
     * Gender side that produced an exact variant [hash] for [seq], or null when the
     * row has no gender control or the hash came from a fuzzy match.
     */
    fun variantGender(seq: Int, hash: String): String? {
        if (hash.isEmpty()) return null
        return variantIndex.byHash[hash]?.firstOrNull { it.row.seq == seq }?.gender
    }

    /**
     * Rows whose line is punctuation only (`……`, `！？`).
     *
     * `jp_hash` is empty exactly when normalization removed every character, which is
     * the same set the builder stores, so the hash column alone finds the candidates.
     * The capture keeps its punctuation, so the raw dialog decides after both sides
     * fold their dash widths; see [StoryOcrNormalizer.visualKey].
     */
    fun punctuationRows(visualKey: String, choice: Boolean): List<Row> {
        if (visualKey.isEmpty()) return emptyList()
        val rows = ArrayList<Row>(4)
        db.rawQuery(
            "SELECT seq, script_id, position, type, jp_name, jp_hash, choice_group, jp_dialog, " +
                "cn_name, cn_dialog, tw_name, tw_dialog, en_name, en_dialog FROM entries " +
                "WHERE jp_hash = '' AND jp_dialog <> '' AND type " +
                (if (choice) "= 'choice'" else "<> 'choice'"),
            null
        ).use { cursor ->
            while (cursor.moveToNext() && rows.size < MAX_CANDIDATES) {
                val dialog = cursor.getString(7) ?: ""
                if (StoryOcrNormalizer.visualKey(dialog) != visualKey) continue
                rows.add(
                    Row(
                        seq = cursor.getInt(0),
                        scriptId = cursor.getString(1) ?: "",
                        position = cursor.getInt(2),
                        type = cursor.getString(3) ?: "",
                        jpName = cursor.getString(4) ?: "",
                        jpHash = cursor.getString(5) ?: "",
                        jpDialog = dialog,
                        choiceGroup = cursor.getString(6),
                        cnName = cursor.getString(8) ?: "",
                        cnDialog = cursor.getString(9) ?: "",
                        twName = cursor.getString(10) ?: "",
                        twDialog = cursor.getString(11) ?: "",
                        enName = cursor.getString(12) ?: "",
                        enDialog = cursor.getString(13) ?: ""
                    )
                )
            }
        }
        return rows
    }

    /**
     * Exact template lookup for a line whose `[%1]` slot the game rendered as the
     * player's name; [key] must come from [StoryOcrNormalizer.slotKey].
     */
    fun slotRows(key: String, choice: Boolean): List<Row> {
        if (key.isEmpty()) return emptyList()
        val entries = if (choice) slotIndex.choices else slotIndex.dialogue
        val rows = ArrayList<Row>(2)
        for (entry in entries) {
            if (entry.key != key) continue
            rowBySeq(entry.seq)?.let { rows.add(it) }
            if (rows.size >= MAX_CANDIDATES) break
        }
        return rows
    }

    /** Approximate template lookup; same ambiguity rule as [fuzzyChoice]. */
    fun fuzzySlot(
        key: String,
        locale: StoryLocale,
        flowScriptId: String?,
        flowSeq: Int,
        speakerKey: String,
        choice: Boolean,
        scriptId: String? = null
    ): Row? {
        if (key.isEmpty()) return null
        val pool = if (choice) slotIndex.choices else slotIndex.dialogue
        val candidates = if (scriptId == null) pool else pool.filter { it.scriptId == scriptId }
        if (candidates.isEmpty()) return null
        val match = StoryFuzzyMatcher.select(
            query = StoryFuzzyMatcher.query(key, speakerKey),
            candidates = candidates,
            threshold = if (choice) StoryFuzzyMatcher.CHOICE_THRESHOLD
            else StoryFuzzyMatcher.DIALOGUE_THRESHOLD,
            locale = locale,
            flowScriptId = flowScriptId,
            flowSeq = flowSeq
        ) ?: return null
        return rowBySeq(match.entry.seq)
    }

    fun nameTargets(speaker: String): NameTargets? {
        val key = StoryOcrNormalizer.nameKey(speaker)
        if (key.isEmpty()) return null
        return names[key]
    }

    /**
     * Name lookup for a capture with an extra plate glyph after the name.
     *
     * The name plate sometimes OCRs a decoration (`壱与A`). A two-character name
     * carries too few bigrams for [fuzzyNameTargets], so the stored name that
     * starts the capture wins when it is the longest such name and the capture
     * adds at most [MAX_NAME_SUFFIX] characters.
     */
    fun prefixNameTargets(key: String): NameTargets? {
        if (key.isEmpty()) return null
        var bestKey: String? = null
        var best: NameTargets? = null
        for ((name, targets) in names) {
            if (name.length >= key.length) continue
            if (key.length - name.length > MAX_NAME_SUFFIX) continue
            if (!key.startsWith(name)) continue
            val current = bestKey
            if (current == null || name.length > current.length) {
                bestKey = name
                best = targets
            } else if (name.length == current.length && targets != best) {
                return null
            }
        }
        return best
    }

    /**
     * Approximate speaker-name lookup; only used after the exact lookup misses.
     * Returns null when two different names are close enough to be confused.
     */
    fun fuzzyNameTargets(
        key: String,
        locale: StoryLocale,
        flowScriptId: String?,
        flowSeq: Int
    ): NameTargets? {
        if (key.isEmpty()) return null
        val match = StoryFuzzyMatcher.select(
            query = StoryFuzzyMatcher.query(key),
            candidates = nameEntries,
            threshold = StoryFuzzyMatcher.NAME_THRESHOLD,
            locale = locale,
            flowScriptId = flowScriptId,
            flowSeq = flowSeq
        ) ?: return null
        return NameTargets(
            cn = match.entry.text(StoryLocale.CN),
            tw = match.entry.text(StoryLocale.TW),
            en = match.entry.text(StoryLocale.EN)
        )
    }

    /** Approximate dialogue lookup; null when nothing clears the ambiguity rule. */
    fun fuzzyDialogue(
        key: String,
        locale: StoryLocale,
        flowScriptId: String?,
        flowSeq: Int,
        speakerKey: String = ""
    ): Row? {
        if (key.isEmpty()) return null
        val match = StoryFuzzyMatcher.select(
            query = StoryFuzzyMatcher.query(key, speakerKey),
            candidates = fuzzyIndex.dialogue,
            threshold = StoryFuzzyMatcher.DIALOGUE_THRESHOLD,
            locale = locale,
            flowScriptId = flowScriptId,
            flowSeq = flowSeq
        ) ?: return null
        return rowBySeq(match.entry.id)
    }

    /**
     * Approximate choice lookup; null when nothing clears the ambiguity rule.
     *
     * [scriptId] restricts the candidates to one scene. A choice is short and has no
     * speaker, so a hit outside the confirmed scene is another button's wording far
     * more often than an OCR slip; callers pass the confirmed script and never search
     * the whole pack for a button.
     */
    fun fuzzyChoice(
        key: String,
        locale: StoryLocale,
        flowScriptId: String?,
        flowSeq: Int,
        scriptId: String? = null
    ): Row? {
        if (key.isEmpty()) return null
        val candidates = if (scriptId == null) fuzzyIndex.choices
        else fuzzyIndex.choices.filter { it.scriptId == scriptId }
        if (candidates.isEmpty()) return null
        val match = StoryFuzzyMatcher.select(
            query = StoryFuzzyMatcher.query(key),
            candidates = candidates,
            threshold = StoryFuzzyMatcher.CHOICE_THRESHOLD,
            locale = locale,
            flowScriptId = flowScriptId,
            flowSeq = flowSeq
        ) ?: return null
        return rowBySeq(match.entry.id)
    }

    fun rowBySeq(seq: Int): Row? =
        query("WHERE seq = ? LIMIT 1", arrayOf(seq.toString())).firstOrNull()

    /**
     * The next dialogue lines after [position] inside [scriptId], in story order.
     * Choices are excluded because they are rendered as buttons, not dialogue.
     */
    fun windowEntries(scriptId: String, position: Int, limit: Int): List<StoryFuzzyMatcher.Entry> {
        val entries = ArrayList<StoryFuzzyMatcher.Entry>(limit)
        db.rawQuery(
            "SELECT seq, script_id, jp_name, jp_norm, jp_dialog, cn_dialog, tw_dialog, en_dialog " +
                "FROM entries WHERE script_id = ? AND position > ? AND type <> 'choice' " +
                "AND (jp_norm <> '' OR instr(jp_dialog, '[&') > 0) " +
                "ORDER BY position LIMIT ?",
            arrayOf(scriptId, position.toString(), limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val seq = cursor.getInt(0)
                val script = cursor.getString(1) ?: ""
                val speaker = cursor.getString(2) ?: ""
                val norm = cursor.getString(3) ?: ""
                val dialog = cursor.getString(4) ?: ""
                val cn = cursor.getString(5) ?: ""
                val tw = cursor.getString(6) ?: ""
                val en = cursor.getString(7) ?: ""
                val variants = if (dialog.contains("[&")) {
                    StoryOcrNormalizer.genderVariants(dialog)
                } else {
                    emptyList()
                }
                val addedKeys = HashSet<String>(4)
                if (variants.isEmpty()) {
                    if (norm.isNotEmpty()) {
                        val key = StoryOcrNormalizer.foldKey(norm)
                        if (key.isNotEmpty() && addedKeys.add(key)) {
                            addWindowEntry(entries, seq, script, speaker, key, cn, tw, en)
                        }
                    }
                } else {
                    for (variant in variants) {
                        val key = StoryOcrNormalizer.foldKey(variant.norm)
                        if (key.isNotEmpty() && addedKeys.add(key)) {
                            addWindowEntry(entries, seq, script, speaker, key, cn, tw, en)
                        }
                    }
                }
                for (barKey in StoryOcrNormalizer.barPreservedFuzzyKeys(dialog)) {
                    if (addedKeys.add(barKey)) {
                        addWindowEntry(entries, seq, script, speaker, barKey, cn, tw, en)
                    }
                }
            }
        }
        return entries
    }

    private fun addWindowEntry(
        entries: MutableList<StoryFuzzyMatcher.Entry>,
        seq: Int,
        scriptId: String,
        speaker: String,
        key: String,
        cn: String,
        tw: String,
        en: String
    ) {
        if (key.isEmpty()) return
        entries.add(
            StoryFuzzyMatcher.Entry(
                id = seq,
                key = key,
                speakerKey = StoryOcrNormalizer.nameKey(speaker),
                scriptId = scriptId,
                seq = seq,
                cn = cn,
                tw = tw,
                en = en
            )
        )
    }

    private fun buildSlotIndex(): SlotIndex {
        val dialogue = ArrayList<StoryFuzzyMatcher.Entry>(16)
        val choices = ArrayList<StoryFuzzyMatcher.Entry>(4)
        db.rawQuery(
            "SELECT seq, script_id, jp_name, jp_norm, cn_dialog, tw_dialog, en_dialog, type " +
                "FROM entries WHERE instr(jp_norm, '%') > 0 ORDER BY seq",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val template = StoryOcrNormalizer.slotTemplateKey(cursor.getString(3) ?: "")
                if (template.isEmpty()) continue
                val entry = StoryFuzzyMatcher.Entry(
                    id = cursor.getInt(0),
                    key = template,
                    speakerKey = StoryOcrNormalizer.nameKey(cursor.getString(2) ?: ""),
                    scriptId = cursor.getString(1) ?: "",
                    seq = cursor.getInt(0),
                    cn = cursor.getString(4) ?: "",
                    tw = cursor.getString(5) ?: "",
                    en = cursor.getString(6) ?: ""
                )
                if (cursor.getString(7) == "choice") choices.add(entry) else dialogue.add(entry)
            }
        }
        if (!variantIndex.isEmpty) {
            dialogue.addAll(variantIndex.slotDialogue)
            choices.addAll(variantIndex.slotChoices)
        }
        return SlotIndex(dialogue, choices)
    }

    private fun buildFuzzyIndex(): FuzzyIndex {
        val dialogue = ArrayList<StoryFuzzyMatcher.Entry>(entryCount)
        val choices = ArrayList<StoryFuzzyMatcher.Entry>(32)
        db.rawQuery(
            "SELECT seq, script_id, jp_name, jp_norm, cn_dialog, tw_dialog, en_dialog, type " +
                "FROM entries WHERE jp_norm <> '' ORDER BY seq",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val entry = StoryFuzzyMatcher.Entry(
                    id = cursor.getInt(0),
                    key = StoryOcrNormalizer.foldKey(cursor.getString(3) ?: ""),
                    speakerKey = StoryOcrNormalizer.nameKey(cursor.getString(2) ?: ""),
                    scriptId = cursor.getString(1) ?: "",
                    seq = cursor.getInt(0),
                    cn = cursor.getString(4) ?: "",
                    tw = cursor.getString(5) ?: "",
                    en = cursor.getString(6) ?: ""
                )
                if (entry.key.isEmpty()) continue
                if (cursor.getString(7) == "choice") choices.add(entry) else dialogue.add(entry)
            }
        }
        if (!variantIndex.isEmpty) {
            dialogue.addAll(variantIndex.fuzzyDialogue)
            choices.addAll(variantIndex.fuzzyChoices)
        }
        return FuzzyIndex(dialogue, choices)
    }

    private fun buildVariantIndex(): VariantIndex {
        val genderRows = count("SELECT COUNT(*) FROM entries WHERE instr(jp_dialog, '[&') > 0")
        if (genderRows == 0) return VariantIndex.EMPTY

        // A new pack may ship the variants the builder already computed. Older packs
        // carry only the masculine side in `jp_norm`/`jp_hash`, so the app expands
        // `jp_dialog` itself. A partial or malformed table falls back to that path.
        val hasTable = tableExists(db, "entry_variants")
        val tableRows = if (hasTable) {
            count("SELECT COUNT(DISTINCT seq) FROM entry_variants")
        } else {
            0
        }
        val useTable = hasTable && tableRows == genderRows

        val openingSeqs = HashSet<Int>()
        if (tableExists(db, "script_openings")) {
            db.rawQuery("SELECT seq FROM script_openings", null).use { cursor ->
                while (cursor.moveToNext()) openingSeqs.add(cursor.getInt(0))
            }
        }

        val byHash = HashMap<String, MutableList<Variant>>(genderRows * 2)
        val fuzzyDialogue = ArrayList<StoryFuzzyMatcher.Entry>(genderRows * 2)
        val fuzzyChoices = ArrayList<StoryFuzzyMatcher.Entry>(4)
        val slotDialogue = ArrayList<StoryFuzzyMatcher.Entry>(4)
        val slotChoices = ArrayList<StoryFuzzyMatcher.Entry>(2)
        val openings = ArrayList<Opening>(4)
        val openingHashes = ArrayList<String>(4)

        fun addVariant(row: Row, baseNorm: String, gender: String, norm: String, hash: String) {
            if (norm.isEmpty()) return
            if (hash.isNotEmpty()) {
                byHash.getOrPut(hash) { ArrayList(1) }.add(Variant(row, gender, hash, norm))
            }
            // The base index already holds the stored masculine rendering; variants
            // only add the other sides (and any side whose base key was empty).
            if (norm == baseNorm) return
            val folded = StoryOcrNormalizer.foldKey(norm)
            if (folded.isNotEmpty()) {
                val entry = fuzzyEntry(row, folded)
                if (row.isChoice) fuzzyChoices.add(entry) else fuzzyDialogue.add(entry)
            }
            if (norm.contains('%')) {
                val template = StoryOcrNormalizer.slotTemplateKey(norm)
                if (template.isNotEmpty()) {
                    val entry = fuzzyEntry(row, template)
                    if (row.isChoice) slotChoices.add(entry) else slotDialogue.add(entry)
                }
            }
            if (row.seq in openingSeqs && folded.isNotEmpty()) {
                openings.add(Opening(scriptId = row.scriptId, seq = row.seq, key = folded))
                if (hash.isNotEmpty()) openingHashes.add(hash)
            }
        }

        if (useTable) {
            db.rawQuery(
                "SELECT e.seq, e.script_id, e.position, e.type, e.jp_name, e.jp_hash, e.jp_dialog, " +
                    "e.choice_group, e.cn_name, e.cn_dialog, e.tw_name, e.tw_dialog, e.en_name, " +
                    "e.en_dialog, e.jp_norm, v.gender, v.jp_norm, v.jp_hash " +
                    "FROM entry_variants v JOIN entries e ON e.seq = v.seq " +
                    "ORDER BY e.seq, v.variant",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val row = readRow(cursor)
                    addVariant(
                        row = row,
                        baseNorm = cursor.getString(14) ?: "",
                        gender = cursor.getString(15) ?: "",
                        norm = cursor.getString(16) ?: "",
                        hash = cursor.getString(17) ?: ""
                    )
                }
            }
        } else {
            db.rawQuery(
                "SELECT seq, script_id, position, type, jp_name, jp_hash, jp_dialog, choice_group, " +
                    "cn_name, cn_dialog, tw_name, tw_dialog, en_name, en_dialog, jp_norm " +
                    "FROM entries WHERE instr(jp_dialog, '[&') > 0 ORDER BY seq",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val row = readRow(cursor)
                    val baseNorm = cursor.getString(14) ?: ""
                    for (variant in StoryOcrNormalizer.genderVariants(row.jpDialog)) {
                        addVariant(
                            row = row,
                            baseNorm = baseNorm,
                            gender = variant.gender,
                            norm = variant.norm,
                            hash = StoryOcrNormalizer.sha1(variant.norm)
                        )
                    }
                }
            }
        }

        return VariantIndex(
            byHash = byHash,
            fuzzyDialogue = fuzzyDialogue,
            fuzzyChoices = fuzzyChoices,
            slotDialogue = slotDialogue,
            slotChoices = slotChoices,
            openings = openings,
            openingHashes = openingHashes
        )
    }

    private fun fuzzyEntry(row: Row, key: String): StoryFuzzyMatcher.Entry =
        StoryFuzzyMatcher.Entry(
            id = row.seq,
            key = key,
            speakerKey = StoryOcrNormalizer.nameKey(row.jpName),
            scriptId = row.scriptId,
            seq = row.seq,
            cn = row.cnDialog,
            tw = row.twDialog,
            en = row.enDialog
        )

    private fun count(sql: String): Int =
        db.rawQuery(sql, null).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    private fun readRow(cursor: Cursor): Row = Row(
        seq = cursor.getInt(0),
        scriptId = cursor.getString(1) ?: "",
        position = cursor.getInt(2),
        type = cursor.getString(3) ?: "",
        jpName = cursor.getString(4) ?: "",
        jpHash = cursor.getString(5) ?: "",
        jpDialog = cursor.getString(6) ?: "",
        choiceGroup = cursor.getString(7),
        cnName = cursor.getString(8) ?: "",
        cnDialog = cursor.getString(9) ?: "",
        twName = cursor.getString(10) ?: "",
        twDialog = cursor.getString(11) ?: "",
        enName = cursor.getString(12) ?: "",
        enDialog = cursor.getString(13) ?: ""
    )

    private fun buildOpenings(): List<Opening> {
        // Older packs predate the table; a missing one disables the opening lookup instead
        // of failing every miss that reaches it.
        val present = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'script_openings'",
            null
        ).use { it.moveToNext() }
        if (!present) return emptyList()
        val result = ArrayList<Opening>(64)
        db.rawQuery(
            "SELECT script_id, seq, jp_norm FROM script_openings ORDER BY seq",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val normalized = cursor.getString(2) ?: ""
                if (normalized.isEmpty()) continue
                result.add(
                    Opening(
                        scriptId = cursor.getString(0) ?: "",
                        seq = cursor.getInt(1),
                        key = StoryOcrNormalizer.foldKey(normalized)
                    )
                )
            }
        }
        if (!variantIndex.isEmpty) result.addAll(variantIndex.openings)
        return result
    }

    fun nextAfter(scriptId: String, position: Int): Row? {
        return query(
            "WHERE script_id = ? AND position > ? ORDER BY position LIMIT 1",
            arrayOf(scriptId, position.toString())
        ).firstOrNull()
    }

    /** Scene openings, in pack order; see [Opening]. */
    fun openingRows(): List<Opening> = openings

    /** True when [row] is the first line of its own script. */
    fun isScriptOpening(row: Row): Boolean =
        openings.any { it.seq == row.seq && it.scriptId == row.scriptId }

    /**
     * Normalized source text for one entry, used to weigh a failed read against the line
     * the flow expected. Null when the pack holds no such seq.
     */
    fun normalizedDialog(seq: Int): String? {
        db.rawQuery("SELECT jp_norm FROM entries WHERE seq = ?", arrayOf(seq.toString())).use { cursor ->
            return if (cursor.moveToNext()) cursor.getString(0) ?: "" else null
        }
    }

    /**
     * True when any row of either kind hashes to [hash]. The flow inference in
     * [StoryChapterResolver] may only stand in for a read the pack cannot explain anywhere,
     * so a line that does exist always wins over it.
     */
    fun hasAnyRow(hash: String): Boolean {
        if (hash.isEmpty()) return false
        db.rawQuery("SELECT 1 FROM entries WHERE jp_hash = ? LIMIT 1", arrayOf(hash)).use { cursor ->
            if (cursor.moveToNext()) return true
        }
        return variantIndex.byHash.containsKey(hash)
    }

    fun openingHashes(): List<String> {
        val result = ArrayList<String>()
        db.rawQuery("SELECT jp_norm FROM script_openings", null).use { cursor ->
            while (cursor.moveToNext()) {
                val normalized = cursor.getString(0) ?: continue
                if (normalized.isNotEmpty()) result.add(StoryOcrNormalizer.sha1(normalized))
            }
        }
        if (!variantIndex.isEmpty) result.addAll(variantIndex.openingHashes)
        return result
    }

    fun close() {
        runCatching { db.close() }
    }

    private fun query(where: String, args: Array<String>): List<Row> {
        val sql = "SELECT seq, script_id, position, type, jp_name, jp_hash, jp_dialog, choice_group, " +
            "cn_name, cn_dialog, tw_name, tw_dialog, en_name, en_dialog FROM entries $where"
        val rows = ArrayList<Row>()
        db.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(readRow(cursor))
            }
        }
        return rows
    }

    companion object {
        private const val MAX_CANDIDATES = 24
        private const val SCHEMA_VERSION = 1

        /** Extra plate glyphs a name capture may carry and still match. */
        private const val MAX_NAME_SUFFIX = 2

        /** Opens and validates [file]; throws [IllegalStateException] when unusable. */
        fun open(file: File, expectedChapterId: String?): StoryChapterDatabase {
            require(file.isFile && file.length() > 0L) { "Chapter database is missing or empty" }
            val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            try {
                val schema = db.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) else 0
                }
                check(schema == SCHEMA_VERSION) { "Unsupported chapter schema: $schema" }
                check(tableExists(db, "entries")) { "Chapter database has no entries table" }
                check(tableExists(db, "meta")) { "Chapter database has no meta table" }
                val chapterId = meta(db, "chapter_id")
                check(chapterId.isNotBlank()) { "Chapter database has no chapter_id" }
                if (expectedChapterId != null) {
                    check(chapterId == expectedChapterId) {
                        "Chapter database belongs to $chapterId, expected $expectedChapterId"
                    }
                }
                val entryCount = db.rawQuery("SELECT COUNT(*) FROM entries", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) else 0
                }
                val expiring = entriesCount(db)
                check(entryCount > 0 && entryCount == expiring) { "Chapter database entry count mismatch" }
                return StoryChapterDatabase(
                    db = db,
                    chapterId = chapterId,
                    contentVersion = meta(db, "content_version"),
                    normalization = meta(db, "normalization"),
                    status = meta(db, "status"),
                    entryCount = entryCount,
                    names = loadNames(db)
                )
            } catch (error: Throwable) {
                runCatching { db.close() }
                throw error
            }
        }

        private fun entriesCount(db: SQLiteDatabase): Int = db.rawQuery(
            "SELECT COALESCE(CAST(value AS INTEGER), 0) FROM meta WHERE key = 'entry_count'", null
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

        private fun meta(db: SQLiteDatabase, key: String): String = db.rawQuery(
            "SELECT value FROM meta WHERE key = ?", arrayOf(key)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) ?: "" else "" }

        private fun tableExists(db: SQLiteDatabase, name: String): Boolean = db.rawQuery(
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(name)
        ).use { cursor -> cursor.moveToFirst() && cursor.getInt(0) > 0 }

        private fun loadNames(db: SQLiteDatabase): Map<String, NameTargets> {
            val names = HashMap<String, NameTargets>()
            db.rawQuery(
                "SELECT jp_name, cn_name, tw_name, en_name FROM entries WHERE jp_name <> '' GROUP BY jp_name",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val key = StoryOcrNormalizer.nameKey(cursor.getString(0) ?: "")
                    if (key.isEmpty() || names.containsKey(key)) continue
                    names[key] = NameTargets(
                        cn = cursor.getString(1) ?: "",
                        tw = cursor.getString(2) ?: "",
                        en = cursor.getString(3) ?: ""
                    )
                }
            }
            return names
        }
    }
}

internal enum class StoryLocale {
    CN, TW, EN;

    fun name(targets: StoryChapterDatabase.NameTargets): String = when (this) {
        CN -> targets.cn
        TW -> targets.tw
        EN -> targets.en
    }

    companion object {
        fun of(targetLocale: String): StoryLocale =
            when (com.fgogotran.data.SettingsRepository.normalizeTargetLanguage(targetLocale)) {
                com.fgogotran.data.SettingsRepository.TARGET_LANGUAGE_TRADITIONAL -> TW
                com.fgogotran.data.SettingsRepository.TARGET_LANGUAGE_ENGLISH -> EN
                else -> CN
            }
    }
}
