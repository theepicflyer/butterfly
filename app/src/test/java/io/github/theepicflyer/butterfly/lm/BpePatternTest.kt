package io.github.theepicflyer.butterfly.lm

import java.util.regex.Pattern
import org.junit.Assert.assertEquals
import org.junit.Test

/** The pre-tokenizer pattern; needs no model. */
class BpePatternTest {
    /** Android's Pattern throws "Unsupported flags" for anything else (UNICODE_CHARACTER_CLASS broke loading on the phone). */
    @Test
    fun usesOnlyFlagsAndroidSupports() {
        val android = Pattern.CASE_INSENSITIVE or Pattern.COMMENTS or Pattern.DOTALL or Pattern.LITERAL or
            Pattern.MULTILINE or Pattern.UNICODE_CASE or Pattern.UNIX_LINES
        assertEquals(0, Bpe.PATTERN.flags() and android.inv())
    }

    /** Unicode spaces are whitespace, as in the Rust regex crate, not punctuation. */
    @Test
    fun unicodeSpacesAreWhitespace() {
        val m = Bpe.PATTERN.matcher("a　　b c")
        val pieces = ArrayList<String>()
        while (m.find()) pieces.add(m.group())
        assertEquals(listOf("a", "　", "　", "b", " ", "c"), pieces)
    }
}
