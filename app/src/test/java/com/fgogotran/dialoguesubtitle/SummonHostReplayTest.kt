package com.fgogotran.dialoguesubtitle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic OCR input and API completions, using the production row IDs and a deterministic clock. */
class SummonHostReplayTest {
    @Test fun lateReplyCannotReplaceCurrentRows() {
        val assembler = DialogueSubtitleAssembler()
        val delivery = DialogueSubtitleDeliveryQueue()
        val display = DialogueSubtitlePresentationState<Long>()

        fun frame(at: Long, top: String = "", bottom: String = "") {
            val lines = if (top.isEmpty()) emptyList() else listOf(
                DialogueSubtitleTextLine(bottom, 10f, 130f, 450f, 172f, 0.98f),
                DialogueSubtitleTextLine(top, 10f, 50f, 450f, 92f, 0.98f)
            )
            val events = assembler.observe(DialogueSubtitleText.extract(lines), lines.isNotEmpty(), at)
            display.observe(assembler.visibleSnapshot, at, assembler.observedSnapshot, assembler.endingSnapshot)
            events.forEach(delivery::enqueue)
        }
        fun request(source: String) = assertNotNull(delivery.nextTranslation()).also {
            assertEquals(source, it.source)
        }
        fun reply(event: DialogueSubtitleEvent, text: String, at: Long) {
            display.complete(event, listOf(text), event.id, at)
            assertTrue(delivery.complete(event.id))
        }
        fun expect(at: Long, vararg rows: Pair<Int, String>) {
            val drawn = display.candidate(at)
            assertEquals(rows.toList(), drawn.map { it.slot to it.text }, "caption at ${at}ms")
            if (drawn.isNotEmpty()) assertTrue(display.markDrawn(drawn, at))
        }

        // A/B → B/C. B finishes first and moves to the upper slot without another request.
        frame(0, "マスター！", "聞こえますか？")
        frame(700, "マスター！", "聞こえますか？")
        val a = request("マスター！")
        val b = request("聞こえますか？")
        reply(b, "聽得見嗎？", 800)
        expect(800, 1 to "聽得見嗎？")
        frame(1000, "聞こえますか？", "こちらです。")
        frame(1700, "聞こえますか？", "こちらです。")
        val c = request("こちらです。")
        expect(1700, 0 to "聽得見嗎？")
        assertEquals(b.id, display.candidate(1700).single().id)

        // D repeats A verbatim. The stale A and C results must not occupy either slot.
        frame(2000, "マスター！", "行きましょう。")
        frame(2700, "マスター！", "行きましょう。")
        reply(a, "御主！", 2710)
        expect(2710)
        val d = request("マスター！")
        assertNotEquals(a.id, d.id)
        reply(d, "御主大人！", 2800)
        val e = request("行きましょう。")
        reply(c, "在這邊。", 2900)
        expect(2900, 0 to "御主大人！")

        // E arrives after confirmed panel exit. Its first draw starts the short reading window.
        frame(3000)
        frame(3700)
        assertTrue(assembler.playbackEnded)
        reply(e, "走吧。", 3900)
        expect(3900, 0 to "御主大人！", 1 to "走吧。")
        expect(5899, 0 to "御主大人！", 1 to "走吧。")
        expect(5900)
        assertNull(delivery.nextTranslation())
        assertEquals(0, delivery.size)
    }
}
