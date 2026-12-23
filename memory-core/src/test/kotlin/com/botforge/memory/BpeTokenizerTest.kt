package com.botforge.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BpeTokenizerTest {

    private val bpe = BpeTokenCounter()

    @Test
    fun emptyTextCountsZero() {
        assertEquals(0, bpe.count(""))
    }

    @Test
    fun nonEmptyTextCountsPositive() {
        val samples = listOf(
            "a",
            " ",
            "\n",
            "   ",
            "hello",
            "the quick brown fox jumps over the lazy dog",
            "我喜欢喝咖啡",
            "1234567890",
            "!!!",
        )
        for (sample in samples) {
            assertTrue(bpe.count(sample) > 0, "expected > 0 for [$sample]")
        }
    }

    @Test
    fun countingIsDeterministicAndRepeatable() {
        val text = "The memory engine packs context under a token budget; 我喜欢喝咖啡 42!"
        val first = bpe.count(text)
        val second = bpe.count(text)
        val third = BpeTokenCounter().count(text)
        assertEquals(first, second)
        assertEquals(first, third)
        assertEquals(1, bpe.count("a"))
    }

    @Test
    fun cjkCountsAreReasonable() {
        val text = "我喜欢喝咖啡"
        val count = bpe.count(text)
        assertTrue(count >= 1)
        assertTrue(count <= text.length)
        val mixed = "我喜欢喝咖啡 and some english words"
        val mixedCount = bpe.count(mixed)
        assertTrue(mixedCount > 0)
        assertTrue(mixedCount <= mixed.length)
    }

    @Test
    fun englishSentenceIsCompressedButNonZero() {
        val sentence = "the quick brown fox jumps over the lazy dog"
        val count = bpe.count(sentence)
        assertTrue(count > 0)
        assertTrue(count <= sentence.length)
        val longer = "understanding international tokenization requires consistent merging rules"
        val longerCount = bpe.count(longer)
        assertTrue(longerCount > 0)
        assertTrue(longerCount <= longer.length)
    }

    @Test
    fun emojiAndSurrogatePairsDoNotThrow() {
        val samples = listOf(
            "\uD83D\uDE00",
            "hello \uD83D\uDE00 world",
            "\uD83D\uDC4D\uD83C\uDFFD family \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67",
            "\uD83C\uDDE8\uD83C\uDDF3",
            "mixed \uD83D\uDD25 text 中文",
        )
        for (sample in samples) {
            val count = bpe.count(sample)
            assertTrue(count > 0, "expected > 0 for [$sample]")
            assertTrue(count <= sample.length, "expected <= length for [$sample]")
        }
    }

    @Test
    fun veryLongTextIsCountedWithoutOverflow() {
        val long = "the quick brown fox jumps over the lazy dog ".repeat(500) + "中文".repeat(500)
        val count = bpe.count(long)
        assertTrue(count > 0)
        assertTrue(count <= long.length)
        assertEquals(count, bpe.count(long))
        val dense = "a".repeat(20_000)
        assertTrue(bpe.count(dense) > 0)
        assertTrue(bpe.count(dense) <= dense.length)
    }

    @Test
    fun registryExposesBpeCounter() {
        try {
            assertTrue(TokenizerRegistry.known("bpe"))
            val resolved = TokenizerRegistry.get("bpe")
            assertTrue(resolved is BpeTokenCounter)
            assertEquals("bpe", resolved.name)
            assertEquals(bpe.count("hello world"), resolved.count("hello world"))
            assertNotNull(TokenizerRegistry.counterFor("any-model", "bpe"))
        } finally {
            TokenizerRegistry.resetCustomizations()
        }
        assertTrue(TokenizerRegistry.known("bpe"))
    }

    @Test
    fun defaultTokenizerStaysConservative() {
        assertEquals("conservative", TokenizerRegistry.DEFAULT)
        val default = TokenizerRegistry.get()
        assertTrue(default is ConservativeTokenCounter)
        assertFalse(default is BpeTokenCounter)
        assertEquals("conservative", TokenizerRegistry.get(TokenizerRegistry.DEFAULT).name)
        assertTrue(TokenizerRegistry.known(TokenizerRegistry.DEFAULT))
    }

    @Test
    fun mergeRulesAreNonTrivialAndUnique() {
        assertTrue(BpeTokenCounter.MERGE_RULES.size >= 50)
        assertEquals(BpeTokenCounter.MERGE_RULES.size, BpeTokenCounter.MERGE_RULES.toSet().size)
    }
}
