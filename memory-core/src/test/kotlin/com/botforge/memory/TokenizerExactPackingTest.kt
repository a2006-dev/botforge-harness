package com.botforge.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenizerExactPackingTest {

    private class ExactFourCounter : TokenCounter {
        override val name: String = "exact4"
        override fun count(text: String): Int = text.length / 4
    }

    @Test
    fun registryResolvesCustomCounter() {
        val counter = ExactFourCounter()
        try {
            TokenizerRegistry.register(counter)
            val resolved = TokenizerRegistry.counterFor("some-model", "exact4")
            assertSame(counter, resolved)
            assertEquals("exact4", resolved.name)
            assertEquals(4, resolved.count("0123456789abcdef"))
            assertTrue(TokenizerRegistry.known("exact4"))
        } finally {
            TokenizerRegistry.resetCustomizations()
        }
        assertTrue(TokenizerRegistry.counterFor("some-model", "exact4") !== counter)
    }

    @Test
    fun conservativeCounterCountsCjkPerCharAndAsciiPerFour() {
        val counter = ConservativeTokenCounter()
        assertEquals(6, counter.count("我喜欢喝咖啡"))
        assertEquals(2, counter.count("abcdefgh"))
        assertEquals(1, counter.count("abc"))
        assertEquals(8, counter.count("我喜欢喝咖啡abcdefgh"))
        assertEquals(0, counter.count(""))
    }
}
