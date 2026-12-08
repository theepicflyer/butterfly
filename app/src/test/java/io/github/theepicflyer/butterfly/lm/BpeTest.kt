package io.github.theepicflyer.butterfly.lm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class BpeTest {
    @Before
    fun model() = TestModel.assume()

    /** Ids from the reference tokenizer (Hugging Face `tokenizers`, SmolLM2-135M). */
    @Test
    fun matchesTheReferenceTokenizer() {
        val golden = listOf(
            "Hello world" to intArrayOf(19556, 905),
            " ask claude about it" to intArrayOf(1998, 539, 6155, 85, 563, 357),
            "I'm 25 years old, isn't it?" to intArrayOf(57, 5248, 216, 34, 37, 929, 1573, 28, 3247, 982, 357, 47),
            "  multiple   spaces\n\nnew line " to intArrayOf(216, 2701, 256, 5600, 198, 198, 2241, 1761, 216),
            "café naïve résumé" to intArrayOf(83, 1939, 2756, 15486, 46494, 412, 2756, 5422, 2756),
            "emoji 😀 test" to intArrayOf(391, 33777, 40303, 218, 1028),
            "ChatGPT and iPhone 16 Pro" to intArrayOf(40558, 48474, 284, 22339, 216, 33, 38, 1053),
            "don't you'll we've THEY'RE" to intArrayOf(12420, 982, 346, 3060, 392, 3543, 6462, 73, 23, 3256),
            "123456 x1y2" to intArrayOf(33, 34, 35, 36, 37, 38, 1792, 33, 105, 34),
            "日本語 text" to intArrayOf(23274, 115, 40993, 179, 120, 248, 1694),
            "tab\there\r\nend" to intArrayOf(15999, 197, 1531, 201, 198, 486),
            "e-mail: someone@example.com https://x.io/a?b=1" to
                intArrayOf(85, 29, 8925, 42, 2206, 48, 7434, 30, 824, 5141, 1742, 104, 30, 1119, 31, 81, 47, 82, 45, 33),
            "x²³" to intArrayOf(104, 19133, 39050),
            "١٢ ٣" to intArrayOf(164, 111, 164, 112, 16936, 113),
        )
        val bpe = TestModel.bpe
        for ((text, ids) in golden) assertArrayEquals(text, ids, bpe.encode(text))
        // Tokens that end inside a character don't decode alone, so check whole-character texts.
        for ((text, ids) in golden.take(5)) assertEquals(text, ids.joinToString("") { bpe.decode(it) })
        assertEquals(49152, bpe.size)
    }
}
