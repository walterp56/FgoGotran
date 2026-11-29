package com.fgogotran.storylibrary

import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * Gender controls are story-wide, not a one-line exception: the pack stores only
 * the masculine side, while OCR sees the side the game rendered. These fixtures
 * cover both the app-side fallback for published packs and the optional
 * `entry_variants` table emitted by newer builds.
 */
@RunWith(RobolectricTestRunner::class)
class StoryChapterGenderVariantTest {

    private lateinit var file: File
    private lateinit var database: StoryChapterDatabase

    private val choiceTemplate = "なにしてん[&だ:の]、社長"
    private val choiceMale = "なにしてんだ社長"
    private val choiceFemale = "なにしてんの社長"

    @Before
    fun setUp() {
        file = File(RuntimeEnvironment.getApplication().cacheDir, "story-gender-test.db")
        file.delete()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
        file.delete()
    }

    @Test
    fun `published pack matches the rendered female choice without a variant table`() {
        createDatabase(withVariantTable = false)
        database = StoryChapterDatabase.open(file, CHAPTER)

        val rows = database.choiceRowsForHash(StoryOcrNormalizer.sha1(choiceFemale))
        assertEquals(1, rows.size)
        assertEquals(4, rows.single().seq)
        assertEquals(
            StoryOcrNormalizer.GENDER_FEMALE,
            database.variantGender(4, StoryOcrNormalizer.sha1(choiceFemale))
        )
        assertEquals(
            StoryOcrNormalizer.GENDER_MALE,
            database.variantGender(4, StoryOcrNormalizer.sha1(choiceMale))
        )
    }

    @Test
    fun `published pack matches the rendered female line through the fuzzy index`() {
        createDatabase(withVariantTable = false)
        database = StoryChapterDatabase.open(file, CHAPTER)

        val row = database.fuzzyChoice(
            key = StoryOcrNormalizer.fuzzyKey(choiceFemale),
            locale = StoryLocale.CN,
            flowScriptId = null,
            flowSeq = -1,
            scriptId = "s1"
        )
        assertEquals(4, row?.seq)
    }

    @Test
    fun `scene window carries the rendered female side`() {
        createDatabase(withVariantTable = false)
        database = StoryChapterDatabase.open(file, CHAPTER)

        val window = database.windowEntries("s1", 1, 10)
        assertTrue(
            window.any {
                it.key == StoryOcrNormalizer.foldKey("私は%1です")
            }
        )
    }

    @Test
    fun `variant table is used when the builder emitted one`() {
        createDatabase(withVariantTable = true)
        database = StoryChapterDatabase.open(file, CHAPTER)

        val femaleHash = StoryOcrNormalizer.sha1(choiceFemale)
        assertEquals(1, database.choiceRowsForHash(femaleHash).size)
        assertEquals(
            StoryOcrNormalizer.GENDER_FEMALE,
            database.variantGender(4, femaleHash)
        )
        assertEquals(
            5,
            database.slotRows(
                StoryOcrNormalizer.slotKey("私は九条京香です", "九条京香"),
                choice = false
            ).firstOrNull()?.seq
        )
        assertEquals(
            1,
            database.dialogueRowsForHash(StoryOcrNormalizer.sha1("私は%1です")).size
        )
    }

    private fun createDatabase(withVariantTable: Boolean) {
        val raw = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            raw.execSQL("PRAGMA user_version = 1")
            raw.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            raw.execSQL(
                """
                CREATE TABLE entries(
                  entry_id TEXT PRIMARY KEY,
                  seq INTEGER NOT NULL UNIQUE,
                  script_id TEXT NOT NULL,
                  scene_id TEXT NOT NULL,
                  position INTEGER NOT NULL,
                  type TEXT NOT NULL,
                  branch_id TEXT,
                  choice_group TEXT,
                  choice_slot TEXT,
                  jp_name TEXT NOT NULL,
                  jp_dialog TEXT NOT NULL,
                  jp_norm TEXT NOT NULL,
                  jp_hash TEXT NOT NULL,
                  cn_name TEXT NOT NULL,
                  cn_dialog TEXT NOT NULL,
                  tw_name TEXT NOT NULL,
                  tw_dialog TEXT NOT NULL,
                  en_name TEXT NOT NULL,
                  en_dialog TEXT NOT NULL
                )
                """.trimIndent()
            )
            raw.execSQL(
                "CREATE TABLE script_openings(" +
                    "script_id TEXT NOT NULL, seq INTEGER NOT NULL, jp_norm TEXT NOT NULL)"
            )
            if (withVariantTable) {
                raw.execSQL(
                    "CREATE TABLE entry_variants(" +
                        "seq INTEGER NOT NULL, variant INTEGER NOT NULL, gender TEXT NOT NULL, " +
                        "jp_norm TEXT NOT NULL, jp_hash TEXT NOT NULL, PRIMARY KEY(seq, variant))"
                )
            }
            meta(raw, "chapter_id", CHAPTER)
            meta(raw, "content_version", "2026.11.30.1")
            meta(raw, "status", "finished")
            meta(raw, "entry_count", "4")
            insert(
                raw, seq = 1, type = "dialogue", name = "", script = "s1",
                jp = "は～い", cn = "嗨～"
            )
            insert(
                raw, seq = 4, type = "choice", name = "", script = "s1",
                jp = choiceTemplate, cn = "你在说什么啊，社长"
            )
            insert(
                raw, seq = 5, type = "dialogue", name = "", script = "s1",
                jp = "[&僕:私]は[%1]です。", cn = "我是[%1]。"
            )
            insert(
                raw, seq = 6, type = "dialogue", name = "松永弾正", script = "s1",
                jp = "そうか。", cn = "这样啊。"
            )
            if (withVariantTable) {
                variant(raw, 4, 0, "male", choiceMale)
                variant(raw, 4, 1, "female", choiceFemale)
                variant(raw, 5, 0, "male", "僕は%1です")
                variant(raw, 5, 1, "female", "私は%1です")
            }
        } finally {
            raw.close()
        }
    }

    private fun meta(raw: SQLiteDatabase, key: String, value: String) {
        raw.execSQL("INSERT INTO meta(key, value) VALUES (?, ?)", arrayOf(key, value))
    }

    private fun insert(
        raw: SQLiteDatabase,
        seq: Int,
        type: String,
        name: String,
        script: String,
        jp: String,
        cn: String
    ) {
        val norm = StoryOcrNormalizer.normalize(jp)
        val hash = if (norm.isEmpty()) "" else StoryOcrNormalizer.sha1(norm)
        raw.execSQL(
            "INSERT INTO entries(entry_id, seq, script_id, scene_id, position, type, branch_id, " +
                "choice_group, choice_slot, jp_name, jp_dialog, jp_norm, jp_hash, cn_name, " +
                "cn_dialog, tw_name, tw_dialog, en_name, en_dialog) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf(
                "e$seq", seq, script, "scene", seq, type, null, null, null,
                name, jp, norm, hash, "", cn, "", cn, "", cn
            )
        )
    }

    private fun variant(raw: SQLiteDatabase, seq: Int, index: Int, gender: String, norm: String) {
        raw.execSQL(
            "INSERT INTO entry_variants(seq, variant, gender, jp_norm, jp_hash) VALUES (?,?,?,?,?)",
            arrayOf(seq, index, gender, norm, StoryOcrNormalizer.sha1(norm))
        )
    }

    companion object {
        private const val CHAPTER = "event-80639"
    }
}
