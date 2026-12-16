package com.fgogotran.ocr

import java.io.File
import java.nio.FloatBuffer
import kotlin.test.Test
import kotlin.test.assertEquals

class PaddleCtcDecoderTest {
    private val dictFile = listOf(
        File("src/main/assets/ppocrv6/ppocrv6_dict.txt"),
        File("app/src/main/assets/ppocrv6/ppocrv6_dict.txt")
    ).first(File::isFile)

    @Test
    fun `ppocrv6 dictionary appends trailing ASCII space to match 18710 model classes`() {
        val rawRows = dictFile.readLines(Charsets.UTF_8)
        val dict = buildPaddleDictionary(rawRows)

        assertEquals(18_708, rawRows.size)
        assertEquals(18_710, dict.size)
        assertEquals("", dict.first())
        assertEquals(" ", dict.last())

        // Control: do not duplicate if a dictionary already contains ASCII space.
        val alreadyHasSpace = buildPaddleDictionary(listOf("A", " ", "B"))
        assertEquals(listOf("", "A", " ", "B"), alreadyHasSpace)
    }

    @Test
    fun `ctc decoder emits ASCII spaces and collapses repeated non-blank steps`() {
        val dict = buildPaddleDictionary(listOf("A", "B")) // 0="", 1="A", 2="B", 3=" "
        val classCount = dict.size
        // Steps: A, A (collapsed), blank, space, B -> "A B"
        val steps = arrayOf(
            floatArrayOf(0.02f, 0.95f, 0.02f, 0.01f),
            floatArrayOf(0.03f, 0.90f, 0.04f, 0.03f),
            floatArrayOf(0.96f, 0.02f, 0.01f, 0.01f),
            floatArrayOf(0.02f, 0.01f, 0.02f, 0.95f),
            floatArrayOf(0.05f, 0.05f, 0.88f, 0.02f)
        )
        val buffer = FloatBuffer.wrap(steps.flatMap { it.asList() }.toFloatArray())
        val tokens = decodeCtcSoftmax(
            outputBuffer = buffer,
            stepValues = FloatArray(classCount),
            sequenceLength = steps.size,
            classCount = classCount,
            imageWidth = 50,
            dictionary = dict
        )

        assertEquals("A B", tokens.joinToString("") { it.text })
        assertEquals(listOf(5f, 35f, 45f), tokens.map { it.centerX })
        assertEquals(listOf(0.95f, 0.95f, 0.88f), tokens.map { it.confidence })
    }

    @Test
    fun `softmax early exit matches brute force argmax including near ties and tail classes`() {
        val dict = buildPaddleDictionary(dictFile.readLines(Charsets.UTF_8))
        val classCount = dict.size // 18710
        val seqLen = 5
        val batchCount = 2
        val data = FloatArray(batchCount * seqLen * classCount)

        fun setStep(batch: Int, step: Int, vararg peaks: Pair<Int, Float>) {
            val base = (batch * seqLen + step) * classCount
            var sum = 0f
            for ((idx, p) in peaks) {
                data[base + idx] = p
                sum += p
            }
            val remainder = (1f - sum).coerceAtLeast(0f)
            val fill = remainder / (classCount - peaks.size)
            for (i in 0 until classCount) {
                if (data[base + i] == 0f) data[base + i] = fill
            }
        }

        // Batch 0: high-confidence blank, early peak, near-tie winner near tail, trailing space at 18709, low-spread peak
        setStep(0, 0, 0 to 0.94f)
        setStep(0, 1, 35 to 0.82f, 0 to 0.10f)
        setStep(0, 2, 100 to 0.49995f, 18_700 to 0.50002f)
        setStep(0, 3, 18_709 to 0.91f, 0 to 0.05f)
        setStep(0, 4, 200 to 0.30f, 5_000 to 0.35f, 12_000 to 0.34f)

        // Batch 1: verify reading second sample sequentially from the same FloatBuffer with reused stepValues
        setStep(1, 0, 500 to 0.60f, 0 to 0.20f)
        setStep(1, 1, 0 to 0.99f)
        setStep(1, 2, 18_709 to 0.51f, 10 to 0.48f)
        setStep(1, 3, 700 to 0.4999f, 18_705 to 0.5000f)
        setStep(1, 4, 0 to 0.80f)

        val buffer = FloatBuffer.wrap(data)
        val stepValues = FloatArray(classCount)
        for (batch in 0 until batchCount) {
            val actual = decodeCtcSoftmax(
                outputBuffer = buffer,
                stepValues = stepValues,
                sequenceLength = seqLen,
                classCount = classCount,
                imageWidth = 100,
                dictionary = dict
            )
            val expected = bruteForceCtcDecode(
                values = data,
                sampleOffset = batch * seqLen * classCount,
                sequenceLength = seqLen,
                classCount = classCount,
                imageWidth = 100,
                dictionary = dict
            )
            assertEquals(expected, actual, "Mismatch in batch $batch")
        }
    }

    @Test
    fun `high confidence blank steps advance buffer without copying full class row`() {
        val dict = buildPaddleDictionary(listOf("A", "B"))
        val classCount = dict.size
        val data = floatArrayOf(
            0.98f, 0.01f, 0.005f, 0.005f,
            0.95f, 0.02f, 0.02f, 0.01f
        )
        val buffer = FloatBuffer.wrap(data)
        val sentinel = -7f
        val stepValues = FloatArray(classCount) { sentinel }

        val tokens = decodeCtcSoftmax(
            outputBuffer = buffer,
            stepValues = stepValues,
            sequenceLength = 2,
            classCount = classCount,
            imageWidth = 40,
            dictionary = dict
        )

        assertEquals(emptyList(), tokens)
        assertEquals(data.size, buffer.position())
        assertEquals(List(classCount) { sentinel }, stepValues.toList())
    }

    private fun bruteForceCtcDecode(
        values: FloatArray,
        sampleOffset: Int,
        sequenceLength: Int,
        classCount: Int,
        imageWidth: Int,
        dictionary: List<String>
    ): List<PaddlePositionedToken> {
        val tokens = mutableListOf<PaddlePositionedToken>()
        var previousIndex = -1
        for (step in 0 until sequenceLength) {
            val offset = sampleOffset + step * classCount
            var bestIndex = 0
            var bestValue = values[offset]
            for (c in 1 until classCount) {
                val v = values[offset + c]
                if (v > bestValue) {
                    bestValue = v
                    bestIndex = c
                }
            }
            if (bestIndex != 0 && bestIndex != previousIndex && bestIndex < dictionary.size) {
                tokens += PaddlePositionedToken(
                    text = dictionary[bestIndex],
                    centerX = (step + 0.5f) * imageWidth.toFloat() / sequenceLength.toFloat(),
                    confidence = bestValue.coerceIn(0f, 1f)
                )
            }
            previousIndex = bestIndex
        }
        return tokens
    }
}
