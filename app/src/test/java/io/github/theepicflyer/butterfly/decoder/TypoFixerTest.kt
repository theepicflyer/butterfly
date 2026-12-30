package io.github.theepicflyer.butterfly.decoder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Tapped words the dictionary doesn't have: slips are fixed, names and new words mostly left alone. */
class TypoFixerTest {
    private val lex = DecoderAccuracyTest.lex
    private val corrector = TapCorrector(lex)
    private val fixer = TypoFixer(lex, corrector, Respeller(lex))
    private val rnd = Random(5)

    private class Taps(val letters: String, val x: FloatArray, val y: FloatArray)

    /** [word] tapped with [sd] key widths of scatter, with the letters the keyboard reads. */
    private fun taps(word: String, geo: KeyGeometry, sd: Double = 0.18): Taps {
        val x = FloatArray(word.length) { (geo.cx[word[it] - 'a'] + rnd.nextGaussian() * sd).toFloat() }
        val y = FloatArray(word.length) { (geo.cy[word[it] - 'a'] + rnd.nextGaussian() * sd).toFloat() }
        val row = geo.onRow(y)
        return Taps(String(CharArray(word.length) { i -> 'a' + (0 until 26).minBy { geo.dist(it, x[i], row[i]) } }), x, row)
    }

    /** What autocorrection makes of [t]: a word, or null to leave it. */
    private fun fix(t: Taps, geo: KeyGeometry): String? =
        fixer.fixes(t.letters, t.x, t.y, geo, 1).firstOrNull()?.takeIf { it.score > 0 }?.entry?.display

    private fun fix(word: String) = fix(taps(word, DecoderAccuracyTest.fullGeo, 0.0), DecoderAccuracyTest.fullGeo)

    @Test
    fun commonMisspellings() {
        val wanted = """teh the, adn and, becuase because, thier their, recieve receive, tommorow tomorrow,
            definately definitely, seperate separate, freind friend, somthing something, realy really, untill until,
            wierd weird, knwo know, waht what, jsut just, tihs this, peopel people, thign thing, abotu about,
            woudl would, tonigt tonight, tomorow tomorrow, probaly probably, brithday birthday, hte the, yuo you,
            liek like, taht that, yoru your, thnaks thanks, lookign looking, comign coming, togther together"""
        for ((typed, word) in wanted.split(",").map { it.trim().split(" ") }) assertEquals(typed, word, fix(typed))
    }

    @Test
    fun drawnOutWordsAreMeant() {
        for (w in listOf("yess", "yesss", "nooo", "hellooo", "okayyy")) assertEquals(w, null, fix(w))
    }

    /** Shares of slips fixed right and of unknown names changed, in simulation. */
    @Test
    fun slipsAreFixedAndNamesMostlyLeft() {
        val geo = DecoderAccuracyTest.fullGeo
        val near = (0 until 26).map { k -> (0 until 26).filter { it != k && geo.dist(it, geo.cx[k], geo.cy[k]) < 1.2f } }
        fun beside(c: Char) = 'a' + near[c - 'a'].let { it[rnd.nextInt(it.size)] }
        val words = DecoderAccuracyTest.frequencyWeighted(3000, 3).map { it.lowercase() }
            .filter { w -> w.length >= 4 && w.all { it in 'a'..'z' } }.take(500)
        val slips = listOf<Triple<String, Double, (String, Int) -> String>>(
            Triple("swapped", 0.80) { w, i -> w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2) },
            Triple("left out", 0.40) { w, i -> w.removeRange(i + 1, i + 2) },
            Triple("extra", 0.75) { w, i -> w.substring(0, i + 1) + beside(w[i + 1]) + w.substring(i + 1) },
            Triple("neighbor", 0.90) { w, i -> w.replaceRange(i, i + 1, beside(w[i]).toString()) },
        )
        for ((name, min, slip) in slips) {
            val cases = words.map { it to taps(slip(it, rnd.nextInt(it.length - 1)), geo) }.filter { lex.find(it.second.letters) == null }
            val right = cases.count { (w, t) -> fix(t, geo).equals(w, ignoreCase = true) }.toDouble() / cases.size
            println("%s: %.0f%% fixed of %d".format(name, right * 100, cases.size))
            assertTrue("$name: $right", right >= min)
        }
        val names = NAMES.split(" ").filter { lex.find(it) == null }.map { taps(it, geo) }
        val changed = names.mapNotNull { n -> fix(n, geo)?.let { "${n.letters}>$it" } }
        // Correction before 0.20: any word of the same length near enough, however unlikely.
        val before = names.count { n -> corrector.correct(n.x, n.y, geo, 1).any { it.spatialCost <= 0.5f * n.letters.length + 0.6f } }
        println("names changed: ${changed.size} of ${names.size}, $before before 0.20: $changed")
        assertTrue("$changed of ${names.size}", changed.size <= names.size * 0.35 && changed.size < before)
    }

    private companion object {
        const val NAMES = "aisyah siti priya arjun rohan xinyi zhiwei haoyu weiling jiahui kenji minjun soojin tuan kiran " +
            "siobhan niamh saoirse xiomara thiago joao bjorn kasper ingrid fatimah nurul hafiz faizal rajesh deepak lakshmi " +
            "krishnan muthu jiawei junjie huiling meiling yongsheng boonkeng anjali vikram suresh kavitha zainab khadijah " +
            "tatsuya haruka yuto hinata dmitri oksana svetlana piotr agnieszka zoltan imre szymon"
    }
}
