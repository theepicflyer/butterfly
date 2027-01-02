package io.github.theepicflyer.butterfly.ime

import android.app.Activity
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.SurroundingText
import android.widget.EditText
import android.widget.LinearLayout
import androidx.autofill.inline.Renderer
import androidx.autofill.inline.v1.InlineSuggestionUi
import io.github.theepicflyer.butterfly.BuildConfig
import io.github.theepicflyer.butterfly.decoder.GestureSimulator
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.lm.TestModel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs the keyboard service against a real EditText to check the text it produces. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w790dp-h820dp-420dpi")
class EditingTest {

    class TestIME : ButterflyIME() {
        var ic: InputConnection? = null
        var info: EditorInfo? = null
        override fun getCurrentInputConnection(): InputConnection? = ic
        override fun getCurrentInputEditorInfo(): EditorInfo? = info
    }

    private lateinit var ime: TestIME
    private lateinit var edit: EditText
    private lateinit var keyboard: KeyboardView
    private lateinit var frame: View
    private lateinit var root: LinearLayout
    private lateinit var geo: KeyGeometry
    private var clock = 10_000L
    private var seed = 1L

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        edit = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        activity.setContentView(edit)
        edit.requestFocus()
        ime = Robolectric.buildService(TestIME::class.java).create().get()
        val info = EditorInfo()
        ime.ic = edit.onCreateInputConnection(info)
        info.inputType = edit.inputType
        ime.info = info
        frame = ime.onCreateInputView()
        root = (frame as ViewGroup).getChildAt(0) as LinearLayout
        frame.measure(View.MeasureSpec.makeMeasureSpec(2076, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        frame.layout(0, 0, 2076, frame.measuredHeight)
        keyboard = (0 until root.childCount).map { root.getChildAt(it) }.filterIsInstance<KeyboardView>().single()
        geo = keyboard.geometry!!
        val deadline = System.currentTimeMillis() + 30_000
        while (!Core.ready && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        Core.touchOffsets.clear() // learned in earlier tests
        ime.onStartInputView(info, false)
    }

    private val text: String get() = edit.text.toString()

    private fun swipe(word: String, posSd: Double = 0.08) {
        val sim = GestureSimulator(geo, seed++).apply { this.posSd = posSd; timeJitterMs = 5.0 }
        ime.onGesture(sim.twoThumbs(word), geo)
    }

    private fun tap(word: String) {
        val taps = ArrayList<KeyboardView.Tap>()
        for (c in word) {
            val k = c.lowercaseChar() - 'a'
            taps.add(KeyboardView.Tap(c.lowercaseChar(), geo.cx[k], geo.cy[k], clock))
            clock += 150
            ime.onTaps(taps.toList(), sessionDone = false)
        }
        ime.onTaps(taps, sessionDone = true)
    }

    private fun key(c: Char) = ime.onKey(c.code)

    private var touchTime = 100_000L

    /** Lays the input view out again, as Android does after the keyboard changes. */
    private var width = 2076

    private fun relayout() {
        frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        frame.layout(0, 0, width, frame.measuredHeight)
    }

    /**
     * Taps the key with [code] (on [half] when there are two) with a real touch: on the keys, or
     * on the suggestion bar for a key that sits there. Then lets the word session end.
     */
    private fun press(code: Int, half: Int = 0) {
        relayout()
        val k = keyboard.keyFor(code, half) ?: throw AssertionError("no key $code")
        val (view, y) = if (k.spec.inBar) child<SuggestionStrip>() to k.cy + child<SuggestionStrip>().height else keyboard to k.cy
        val t = touchTime
        touchTime += 300
        for ((action, time) in listOf(android.view.MotionEvent.ACTION_DOWN to t, android.view.MotionEvent.ACTION_UP to t + 60)) {
            val e = android.view.MotionEvent.obtain(t, time, action, k.cx, y, 0)
            view.dispatchTouchEvent(e)
            e.recycle()
        }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
    }

    private fun press(c: Char) = press(c.code)

    /**
     * The same typing on every layout gives the same text: all rows, one row, and one row with
     * shift and delete in the suggestion bar, unfolded (split) and folded. Touches land on the keys where each layout has
     * them, so a key one row moves or drops shows up here.
     */
    @Test
    fun oneRowTypesLikeAllRows() {
        val flashes = ArrayList<CorrectionInfo>()
        ime.ic = object : InputConnectionWrapper(ime.ic, true) {
            override fun commitCorrection(info: CorrectionInfo): Boolean {
                flashes.add(info)
                return super.commitCorrection(info)
            }
        }
        for (w in listOf(2076, 1080)) for ((oneRow, bar) in listOf(false to false, true to false, true to true)) {
            width = w
            val case = "width $w, one row $oneRow, bar keys $bar"
            Prefs(ime).sp.edit().putBoolean(Prefs.ONE_ROW, oneRow).putBoolean(Prefs.ONE_ROW_BAR_KEYS, bar).commit()
            shadowOf(Looper.getMainLooper()).idle()
            setField("")
            flashes.clear()
            for (c in "helko") press(c) // k for l
            press(Codes.SPACE, 1) // the right thumb's space
            assertEquals(case, "Hello ", text)
            assertEquals(case, listOf("helko>hello"), flashes.map { "${it.oldText}>${it.newText}".lowercase() })
            press(Codes.SYMBOLS)
            press('5')
            press(',')
            press(Codes.LETTERS)
            press(Codes.SPACE, 0)
            press(Codes.SHIFT)
            for (c in "ok") press(c)
            press('.')
            assertEquals(case, "Hello 5, Ok.", text)
            press(Codes.DELETE)
            press(Codes.DELETE)
            assertEquals(case, "Hello 5, O", text)
            press(Codes.ENTER)
            assertEquals(case, "Hello 5, O\n", text)
        }
    }

    @Test
    fun swipedWordsGetSpacesAndCapitals() {
        swipe("the")
        swipe("quick")
        assertEquals("The quick", text)
        key('.')
        swipe("brown")
        assertEquals("The quick. Brown", text)
        ime.onKey(Codes.SPACE)
        swipe("fox")
        assertEquals("The quick. Brown fox", text)
    }

    @Test
    fun deleteRemovesWholeSwipedWord() {
        swipe("hello")
        swipe("world")
        ime.onKey(Codes.DELETE)
        assertEquals("Hello", text)
        swipe("there")
        assertEquals("Hello there", text)
        ime.onKey(Codes.DELETE)
        tap("ok")
        assertEquals("Hello ok", text)
        swipe("go")
        ime.onKey(Codes.DELETE)
        key('.')
        assertEquals("Hello ok.", text)
    }

    @Test
    fun longPressCharacters() {
        tap("caf")
        ime.onText("é")
        ime.onKey(Codes.SPACE)
        assertEquals("Café ", text)
        tap("ok")
        ime.onText("!")
        assertEquals("Café ok!", text)
    }

    @Test
    fun loneIIsCapitalized() {
        tap("hi")
        ime.onKey(Codes.SPACE)
        tap("i")
        ime.onKey(Codes.SPACE)
        tap("im")
        ime.onKey(Codes.SPACE)
        assertEquals("Hi I I'm ", text)
    }

    @Test
    fun keptSwipesTeachWhereThumbsLand() {
        swipe("hello")
        ime.onKey(Codes.DELETE) // deleted: nothing is learned from it
        swipe("world")
        assertSame(geo, Core.touchOffsets.apply(geo))
        swipe("again") // "world" stays
        assertNotSame(geo, Core.touchOffsets.apply(geo))
    }

    @Test
    fun slidingFromDeleteRemovesWholeWords() {
        swipe("hello")
        swipe("world")
        swipe("today")
        ime.onDeleteSelect(1)
        ime.onDeleteSelect(2)
        ime.onDeleteSelectEnd()
        assertEquals("Hello ", text)
    }

    private inline fun <reified T : View> child(): T =
        (0 until root.childCount).map { root.getChildAt(it) }.filterIsInstance<T>().single()

    @Test
    fun holdingCommaOpensEmojiUnlessThereIsAnEmojiKey() {
        ime.onKeyLongPress(','.code)
        assertEquals(View.VISIBLE, child<EmojiPanel>().visibility)
        assertEquals(View.GONE, keyboard.visibility)
        ime.onEmojiKey(Codes.LETTERS)
        assertEquals(View.VISIBLE, keyboard.visibility)

        ime.getSharedPreferences(Prefs.NAME, 0).edit().putBoolean(Prefs.EMOJI_KEY, true).commit()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(keyboard.emojiKey)
        ime.onKeyLongPress(','.code) // opens settings instead
        assertEquals(View.GONE, child<EmojiPanel>().visibility)
        ime.getSharedPreferences(Prefs.NAME, 0).edit().putBoolean(Prefs.EMOJI_KEY, false).commit()
    }

    @Test
    fun splitSuggestionsStayOffTheMiddle() {
        val strip = child<SuggestionStrip>()
        val gap = strip.gap!!
        assertEquals(keyboard.centerGap, gap)
        // A sloppy swipe, so that enough real words fit it to fill every slot.
        swipe("hello", posSd = 0.35)
        val shown = strip.shownSlots()
        assertEquals(4, shown.size)
        for ((_, from, to) in shown) assertTrue(to <= gap.first || from >= gap.second)
        // The best alternative sits right next to the gap on the left.
        assertEquals(1, shown.count { it.third == gap.first })
    }

    @Test
    fun barShowsOnlyAlternativesToTheSwipedWord() {
        val strip = child<SuggestionStrip>()
        swipe("hello")
        assertEquals("Hello", text)
        val alternatives = strip.shownSlots().map { it.first }
        assertTrue(alternatives.isNotEmpty())
        assertFalse("Hello" in alternatives)
        // Picking one swaps it in; the bar then shows words that could come next.
        val other = alternatives.first()
        ime.onSuggestionPicked(other)
        assertEquals(other, text)
        val after = strip.shownSlots().map { it.first }
        val next = Core.nextWords.predict(other, 5).map { it.display }
        assertTrue(after.all { it in next })
        assertFalse("Hello" in after)
        // Picking one of those settles the swapped word and adds the next with a space.
        ime.onSuggestionPicked("there")
        assertEquals("$other there", text)
        swipe("you")
        assertEquals("$other there you", text)
    }

    @Test
    fun pickedWordsAreFollowedByNextWords() {
        val strip = child<SuggestionStrip>()
        tap("thank")
        ime.onSuggestionPicked("Thank")
        assertEquals("Thank", text)
        assertTrue("you" in strip.shownSlots().map { it.first })
        ime.onSuggestionPicked("you")
        assertEquals("Thank you", text)
        assertTrue(strip.shownSlots().isNotEmpty()) // and again after that one
        tap("so")
        assertEquals("Thank you so", text)
    }

    @Test
    fun nextWordsAfterASpaceButNotAfterASentence() {
        val strip = child<SuggestionStrip>()
        swipe("going")
        ime.onKey(Codes.SPACE)
        assertTrue("to" in strip.shownSlots().map { it.first })
        ime.onSuggestionPicked("to")
        assertEquals("Going to", text)
        key('.')
        assertEquals("Going to.", text)
        assertTrue(strip.shownSlots().isEmpty())
        ime.onKey(Codes.SPACE)
        assertTrue(strip.shownSlots().isEmpty())
    }

    @Test
    fun typedPairsAreSuggestedNext() {
        val strip = child<SuggestionStrip>()
        tap("purple")
        ime.onKey(Codes.SPACE)
        tap("circle")
        ime.onKey(Codes.SPACE)
        tap("purple")
        ime.onKey(Codes.SPACE)
        assertTrue("circle" in strip.shownSlots().map { it.first })
    }

    @Test
    fun noNextWordsInAddressFieldsOrWhenTurnedOff() {
        val strip = child<SuggestionStrip>()
        val sp = ime.getSharedPreferences(Prefs.NAME, 0)
        setField("thank ")
        assertTrue(strip.shownSlots().isNotEmpty())
        sp.edit().putBoolean(Prefs.NEXT_WORDS, false).commit()
        shadowOf(Looper.getMainLooper()).idle()
        setField("thank ")
        assertTrue(strip.shownSlots().isEmpty())
        sp.edit().putBoolean(Prefs.NEXT_WORDS, true).commit()
        shadowOf(Looper.getMainLooper()).idle()
        ime.info!!.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        setField("thank ")
        assertTrue(strip.shownSlots().isEmpty())
    }

    @Test
    fun heldSymbolsAfterASwipeKeepTheSpace() {
        swipe("hello")
        ime.onText("5") // held T
        assertEquals("Hello 5", text)
        swipe("world")
        ime.onText("!") // held N: ends the word, no space
        assertEquals("Hello 5 world!", text)
        swipe("see")
        ime.onText("(")
        assertEquals("Hello 5 world! See (", text)
        setField("")
        swipe("well")
        key('-') // from the symbols page; joins words
        swipe("known")
        assertEquals("Well-known", text)
        // After a picked word too.
        tap("wor")
        ime.onSuggestionPicked("world")
        ime.onText("2")
        assertEquals("Well-known world 2", text)
    }

    @Test
    fun autocorrectionFlashesTheWord() {
        val flashes = ArrayList<CorrectionInfo>()
        ime.ic = object : InputConnectionWrapper(ime.ic, true) {
            override fun commitCorrection(info: CorrectionInfo): Boolean {
                flashes.add(info)
                return super.commitCorrection(info)
            }
        }
        tap("so")
        ime.onKey(Codes.SPACE)
        tap("helko") // 'k' typed where 'l' was meant
        ime.onKey(Codes.SPACE)
        assertEquals("So hello ", text)
        assertEquals(1, flashes.size)
        assertEquals(3, flashes[0].offset)
        assertEquals("helko", flashes[0].oldText)
        assertEquals("hello", flashes[0].newText)
    }

    @Test
    fun suggestionsDontMoveForTheRecordingDot() {
        val strip = child<SuggestionStrip>()
        swipe("hello")
        strip.recording = false
        val before = strip.shownSlots()
        strip.recording = true
        assertEquals(before, strip.shownSlots())
        strip.recording = false
    }

    @Test
    fun recordingShowsADotExceptInPrivateFields() {
        val strip = child<SuggestionStrip>()
        val sp = ime.getSharedPreferences(Prefs.NAME, 0)
        assertFalse(strip.recording)
        sp.edit().putBoolean(Prefs.RECORD_SWIPES, true).commit()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(strip.recording)

        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        ime.onStartInputView(info, false)
        assertFalse(strip.recording) // nothing is recorded here
        info.inputType = InputType.TYPE_CLASS_TEXT
        info.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        ime.onStartInputView(info, false)
        assertFalse(strip.recording)
        info.imeOptions = 0
        ime.onStartInputView(info, false)
        assertTrue(strip.recording)

        sp.edit().putBoolean(Prefs.RECORD_SWIPES, false).commit()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(strip.recording)
    }

    @Test
    fun multiLineFieldWithSearchActionShowsSearch() {
        // Google's search box: multi-line, but it asks for Search.
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        ime.onStartInputView(info, false)
        assertEquals(io.github.theepicflyer.butterfly.R.drawable.key_search, keyboard.enterIcon)

        // A plain multi-line field (EditText adds NO_ENTER_ACTION) keeps the new line.
        info.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        ime.onStartInputView(info, false)
        assertEquals(io.github.theepicflyer.butterfly.R.drawable.key_enter, keyboard.enterIcon)
        info.imeOptions = EditorInfo.IME_ACTION_UNSPECIFIED
        ime.onStartInputView(info, false)
        assertEquals(io.github.theepicflyer.butterfly.R.drawable.key_enter, keyboard.enterIcon)
    }

    @Test
    fun passwordAndIncognitoFieldsLookDifferent() {
        val strip = child<SuggestionStrip>()
        assertEquals(Privacy.NONE, strip.privacy)
        assertEquals(null, keyboard.spaceLabel)

        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        ime.onStartInputView(info, false)
        assertEquals(Privacy.PASSWORD, strip.privacy)
        assertEquals("password", keyboard.spaceLabel)
        assertFalse(keyboard.theme.isLight)

        info.inputType = InputType.TYPE_CLASS_TEXT
        info.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        ime.onStartInputView(info, false)
        assertEquals(Privacy.INCOGNITO, strip.privacy)
        assertEquals("incognito", keyboard.spaceLabel)

        info.imeOptions = 0
        ime.onStartInputView(info, false)
        assertEquals(Privacy.NONE, strip.privacy)
        assertEquals(null, keyboard.spaceLabel)
    }

    @Test
    fun emojiAfterASwipedWordGetsASpace() {
        swipe("hello")
        ime.onEmoji("😀")
        assertEquals("Hello 😀", text)
    }

    @Test
    fun recordsSwipesOnlyWhenTurnedOn() {
        val file = SwipeLog.file(ime)
        SwipeLog.delete(ime)
        waitForWrites()
        swipe("hello")
        ime.onFinishInputView(false)
        waitForWrites()
        assertFalse(file.exists())
        edit.setText("")

        ime.getSharedPreferences(Prefs.NAME, 0).edit().putBoolean(Prefs.RECORD_SWIPES, true).commit()
        ime.onStartInputView(ime.info!!, false)
        swipe("hello") // kept
        swipe("world")
        ime.onKey(Codes.DELETE) // deleted, then typed instead
        tap("earth")
        ime.onKey(Codes.SPACE)
        swipe("good")
        ime.onSuggestionPicked("food") // another word picked
        swipe("bye") // deleted, then swiped again
        ime.onKey(Codes.DELETE)
        swipe("by")
        ime.onFinishInputView(false)
        waitForWrites()
        assertEquals("Hello earth food by", text)

        val recs = file.readLines().map { JSONObject(it) }
        assertEquals(listOf("kept", "deleted", "picked", "deleted", "kept"), recs.map { it.getString("out") })
        assertEquals("Hello", recs[0].getString("word"))
        assertEquals("earth", recs[1].getString("retyped"))
        assertEquals("food", recs[2].getString("word"))
        assertEquals("by", recs[3].getString("retyped"))
        assertEquals(26, recs[0].getJSONArray("keys").length())
        assertTrue(recs[0].getJSONArray("strokes").length() >= 1)
        assertEquals(BuildConfig.VERSION_NAME, recs[0].getString("app"))
        assertFalse(recs[0].has("lm")) // no model installed
        ime.getSharedPreferences(Prefs.NAME, 0).edit().putBoolean(Prefs.RECORD_SWIPES, false).commit()
        SwipeLog.delete(ime)
        waitForWrites()
    }

    private fun waitForWrites() {
        val latch = CountDownLatch(1)
        SwipeLog.afterWrites { latch.countDown() }
        latch.await(5, TimeUnit.SECONDS)
    }

    private fun waitForCollected() {
        val latch = CountDownLatch(1)
        CollectLog.afterWrites { latch.countDown() }
        latch.await(5, TimeUnit.SECONDS)
    }

    @Test
    fun collectionScreenLabelsEachSwipe() {
        val file = CollectLog.file(ime)
        CollectLog.delete(ime)
        waitForCollected()
        val info = ime.info!!
        try {
            // Our own field, but no phrase on screen: nothing saved.
            CollectLog.hide()
            info.packageName = ime.packageName
            ime.onStartInputView(info, false)
            swipe("hello")
            waitForCollected()
            assertFalse(file.exists())
            edit.setText("")

            // A phrase on screen, but another app's field: nothing saved.
            CollectLog.show("the kids are asleep")
            CollectLog.restart()
            info.packageName = "com.example.other"
            ime.onStartInputView(info, false)
            swipe("hello")
            waitForCollected()
            assertFalse(file.exists())
            assertEquals(0, CollectLog.word)
            edit.setText("")

            // Each swipe is the next word, whatever it was read as and whatever is in the field.
            info.packageName = ime.packageName
            ime.onStartInputView(info, false)
            swipe("the")
            swipe("kids")
            ime.onKey(Codes.DELETE) // deleted: that word again
            swipe("kids")
            assertEquals(2, CollectLog.word)
            edit.setText("") // the field can lose its text (the screen is recreated when unfolding)
            ime.onStartInputView(info, true)
            // A tapped word (two thumbs tap short words) counts as a word but isn't saved.
            tap("are")
            assertEquals(3, CollectLog.word)
            ime.onKey(Codes.SPACE)
            tap("x")
            assertEquals(4, CollectLog.word)
            ime.onKey(Codes.DELETE) // deleted: back to "asleep"
            assertEquals(3, CollectLog.word)
            swipe("kitchen") // a wrong word still counts as "asleep"
            assertEquals(4, CollectLog.word)
            swipe("now") // past the end of the phrase: not saved
            waitForCollected()
            val recs = file.readLines().map { JSONObject(it) }
            assertEquals(listOf("the", "kids", "kids", "asleep"), recs.map { it.getString("label") })
            assertTrue(recs.all { it.getString("phrase") == "the kids are asleep" })
            assertEquals(listOf(0, 1, 1, 3), recs.map { it.getInt("pos") })
            assertEquals(26, recs[0].getJSONArray("keys").length())
            assertTrue(recs[0].getJSONArray("cand").length() >= 1)
            assertEquals("kitchen", recs[3].getJSONArray("cand").getString(0))
        } finally {
            CollectLog.hide()
            CollectLog.delete(ime)
            waitForCollected()
        }
    }

    @Test
    fun tappedLetterAfterSwipeStartsNewWord() {
        swipe("good")
        tap("ok")
        ime.onKey(Codes.SPACE)
        assertEquals("Good ok ", text)
    }

    @Test
    fun pickingAnotherCandidateReplacesTheWord() {
        swipe("from")
        ime.onSuggestionPicked("form")
        swipe("letter")
        assertEquals("form letter", text.lowercase())
    }

    /** Taps the one-row button and lays the keyboard out again, as Android would. */
    private fun toggleOneRow() {
        ime.onToggleCompact()
        shadowOf(Looper.getMainLooper()).idle()
        frame.measure(View.MeasureSpec.makeMeasureSpec(2076, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        frame.layout(0, 0, 2076, frame.measuredHeight)
        geo = keyboard.geometry!!
    }

    @Test
    fun oneRowButtonSwitchesLettersAndSwipingStillWorks() {
        val strip = child<SuggestionStrip>()
        val tall = keyboard.height
        val window = frame.height
        toggleOneRow()
        assertTrue(Prefs(ime).oneRow)
        assertTrue(strip.compact)
        assertTrue(keyboard.isOneRow)
        assertTrue(keyboard.height < tall * 0.75)
        // The window keeps its height, with the keyboard at its bottom.
        assertEquals(window, frame.height)
        assertEquals(window, root.bottom)
        assertEquals(tall - keyboard.height, root.top)
        swipe("hello")
        swipe("world")
        assertEquals("Hello world", text)
        // The emoji panel keeps its usual size.
        ime.onKeyLongPress(','.code)
        assertEquals(tall + strip.height, child<EmojiPanel>().layoutParams.height)
        ime.onEmojiKey(Codes.LETTERS)
        toggleOneRow()
        assertFalse(Prefs(ime).oneRow)
        assertFalse(keyboard.isOneRow)
        assertEquals(tall, keyboard.height)
        assertEquals(window, frame.height)
        assertEquals(0, root.top)
    }

    @Test
    fun oneRowAutocorrectFixesTapsThatSpellAnotherWord() {
        // On one row H sits next to N, so "on" tapped a letter off reads "oh", a real word.
        // (One row first: typing "oh" teaches it, and then it is no longer replaced.)
        toggleOneRow()
        tap("oh")
        ime.onKey(Codes.SPACE)
        assertEquals("On ", text)
        // A real word is kept when the other is not clearly more likely ("but" is 3 letters away).
        tap("nut")
        ime.onKey(Codes.SPACE)
        assertEquals("On nut ", text)
        toggleOneRow()
        tap("oh")
        ime.onKey(Codes.SPACE)
        assertEquals("On nut oh ", text) // all rows: a real word is left alone
    }

    @Test
    fun autocorrectAndUndo() {
        // 'k' typed where 'l' was meant.
        tap("helko")
        ime.onKey(Codes.SPACE)
        assertEquals("Hello ", text)
        ime.onKey(Codes.DELETE)
        assertEquals("Helko", text)
        ime.onKey(Codes.SPACE)
        assertEquals("Helko ", text)
        // Set off by punctuation or a new line.
        for (c in listOf('.', '?')) {
            Core.forgetLearned(ime) // "helko" is on probation
            setField("")
            tap("helko")
            key(c)
            assertEquals("Hello$c", text)
            ime.onKey(Codes.DELETE)
            assertEquals("Helko", text)
            key(c)
            assertEquals("Helko$c", text)
            ime.onKey(Codes.DELETE)
            assertEquals("only right after the correction", "Helko", text)
        }
        Core.forgetLearned(ime)
        setField("")
        tap("helko")
        ime.onKey(Codes.ENTER)
        assertEquals("Hello\n", text)
        ime.onKey(Codes.DELETE)
        assertEquals("Helko", text)
        // Something typed since: delete just deletes.
        Core.forgetLearned(ime)
        setField("")
        tap("helko")
        key('.')
        key(')')
        ime.onKey(Codes.DELETE)
        ime.onKey(Codes.DELETE)
        assertEquals("Hello", text)
        Core.forgetLearned(ime)
    }

    /** Puts [s] in the field with the cursor at the end, as if the user had tapped there. */
    private fun setField(s: String) {
        edit.setText(s)
        edit.setSelection(s.length)
        ime.onStartInputView(ime.info!!, true)
    }

    private val composingText: String
        get() {
            val e = edit.text
            val a = android.view.inputmethod.BaseInputConnection.getComposingSpanStart(e)
            val b = android.view.inputmethod.BaseInputConnection.getComposingSpanEnd(e)
            return if (a < 0 || b < 0) "" else e.substring(a, b)
        }

    @Test
    fun fixingTheEndOfAWordCorrectsTheWholeWord() {
        setField("what a beautifyl")
        ime.onKey(Codes.DELETE)
        // Backspacing into the word picks it up again, with suggestions for it.
        assertEquals("beautify", composingText)
        assertTrue(child<SuggestionStrip>().shownSlots().isNotEmpty())
        ime.onKey(Codes.DELETE)
        assertEquals("what a beautif", text)
        tap("uk") // 'k' for 'l'
        assertEquals("beautifuk", composingText)
        ime.onKey(Codes.SPACE)
        assertEquals("what a beautiful ", text)
    }

    @Test
    fun typingRightAfterAWordCarriesItOn() {
        setField("see you tomor")
        tap("row")
        assertEquals("tomorrow", composingText)
        ime.onKey(Codes.SPACE)
        assertEquals("see you tomorrow ", text)
    }

    @Test
    fun backspaceOntoAWordShowsItsSuggestionsButLeavesItAlone() {
        setField("we use Kubernetez ")
        ime.onKey(Codes.DELETE)
        assertEquals("we use Kubernetez", text)
        assertEquals("Kubernetez", composingText)
        assertTrue(child<SuggestionStrip>().shownSlots().isNotEmpty())
        // Nothing was added to it, so a space doesn't autocorrect it.
        ime.onKey(Codes.SPACE)
        assertEquals("we use Kubernetez ", text)
    }

    /** The alternatives the bar shows right after swiping [word]: at least one. */
    private fun swipeAlternatives(word: String): List<String> {
        swipe(word)
        return shown().also { assertTrue("no alternatives for $word", it.isNotEmpty()) }
    }

    @Test
    fun backspaceOntoASwipedWordShowsItsAlternativesAgain() {
        val alternatives = swipeAlternatives("hello")
        val word = text
        ime.onKey(Codes.SPACE)
        ime.onKey(Codes.DELETE)
        assertEquals(word, text)
        assertEquals(alternatives, shown())
        ime.onSuggestionPicked(alternatives[0])
        assertEquals(alternatives[0], text)
        // The next word is spaced, and the swap can be taken back from there too.
        tap("go")
        assertEquals("${alternatives[0]} go", text)
        repeat(3) { ime.onKey(Codes.DELETE) }
        assertEquals(alternatives[0], text)
        assertTrue(shown().toString(), word in shown())
    }

    @Test
    fun deletingTheNextSwipedWordShowsThePreviousWordsAlternatives() {
        val alternatives = swipeAlternatives("hello")
        val word = text
        swipe("world")
        ime.onKey(Codes.DELETE)
        assertEquals(word, text)
        assertEquals(alternatives, shown())
        ime.onSuggestionPicked(alternatives[0])
        swipe("world")
        assertTrue(text, text.startsWith("${alternatives[0]} "))
        assertEquals(2, text.split(' ').size)
    }

    @Test
    fun alternativesComeBackAcrossPunctuation() {
        val alternatives = swipeAlternatives("hello")
        val word = text
        key(',')
        swipe("world")
        ime.onKey(Codes.DELETE) // the whole word
        ime.onKey(Codes.DELETE) // the comma
        assertEquals(word, text)
        assertEquals(alternatives, shown())
    }

    @Test
    fun alternativesComeBackSeveralWordsLater() {
        val alternatives = swipeAlternatives("hello")
        val word = text
        swipe("quick")
        swipe("world")
        val all = text
        // A tap in the first word, without deleting what follows.
        tapTextAt(2)
        assertEquals(alternatives, shown())
        ime.onSuggestionPicked(alternatives[0])
        assertEquals(all.replaceFirst(word, alternatives[0]), text)
        // And by backspacing all the way to it.
        edit.setSelection(text.length)
        ime.onStartInputView(ime.info!!, true)
        var presses = 0
        while (text != alternatives[0] && presses++ < 40) ime.onKey(Codes.DELETE)
        assertEquals(alternatives[0], text)
        assertTrue(shown().toString(), word in shown())
    }

    @Test
    fun alternativesComeBackInAnEditorThatAppliesDeletesLate() {
        val lagging = LaggingConnection(edit, ime.ic!!)
        ime.ic = lagging
        val alternatives = swipeAlternatives("hello")
        val word = text
        ime.onKey(Codes.SPACE)
        lagging.lag()
        ime.onKey(Codes.DELETE)
        lagging.catchUp(ime)
        assertEquals(word, text)
        assertEquals(alternatives, shown())
        ime.onSuggestionPicked(alternatives[0])
        assertEquals(alternatives[0], text)
    }

    /** Puts the cursor at [at] as a tap in the text does, well after the keyboard's last edit. */
    private fun tapTextAt(at: Int) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        val old = edit.selectionStart
        edit.setSelection(at)
        ime.onUpdateSelection(old, old, at, at, -1, -1)
    }

    private fun shown(): List<String> = child<SuggestionStrip>().shownSlots().map { it.first }

    @Test
    fun cursorInAWordSuggestsSpellingsAndAPickReplacesTheWholeWord() {
        setField("especiallly with many subagents")
        tapTextAt(4) // espe|ciallly
        assertEquals("especially", child<SuggestionStrip>().bestShown())
        ime.onSuggestionPicked("especially")
        assertEquals("especially with many subagents", text)
        assertEquals("especially".length, edit.selectionStart)
        // At the start of a sentence the capital stays.
        setField("Especiallly so")
        tapTextAt(11) // at its end
        assertEquals("Especially", child<SuggestionStrip>().bestShown())
        ime.onSuggestionPicked("Especially")
        assertEquals("Especially so", text)
    }

    @Test
    fun cursorInAKnownWordShowsItFirst() {
        setField("with many subagents")
        tapTextAt(6) // m|any
        assertEquals(shown().toString(), "many", child<SuggestionStrip>().bestShown())
        // Picking the word itself changes nothing.
        ime.onSuggestionPicked("many")
        assertEquals("with many subagents", text)
        assertEquals(6, edit.selectionStart)
    }

    @Test
    fun spaceBarMovingIntoAWordSuggestsSpellings() {
        setField("see you tomorow")
        // The space bar moves the cursor with arrow keys; its selection changes come right after
        // the keyboard's own edit, and still count as the user's.
        val old = edit.selectionStart
        ime.onCursorMove(-2)
        ime.onUpdateSelection(old, old, edit.selectionStart, edit.selectionEnd, -1, -1)
        assertEquals("tomorrow", child<SuggestionStrip>().bestShown())
        ime.onSuggestionPicked("tomorrow")
        assertEquals("see you tomorrow", text)
    }

    @Test
    fun typingInsideAWordStillTypesThere() {
        setField("helo there")
        tapTextAt(3) // hel|o
        assertTrue(shown().isNotEmpty())
        tap("l")
        assertEquals("hello there", text)
        // The bar no longer offers spellings for the old word: picking now doesn't replace it.
        assertFalse("helo" in shown())
    }

    @Test
    fun noSpellingsForWordsJoinedToDigitsOrInAddressFields() {
        setField("abc123 x")
        tapTextAt(1)
        assertTrue(shown().isEmpty())
        setField("tomorow, ")
        tapTextAt(9) // after the comma and space: not on a word
        assertFalse("tomorrow" in shown())
        ime.info!!.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        setField("tomorow")
        tapTextAt(3)
        assertTrue(shown().isEmpty())
    }

    /**
     * Frames of putting the cursor in a misspelled word and picking the bar's spelling (folded
     * width), for the PR description. Written to `cursor-word/`.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real drawing, as in KeyboardViewTest
    fun cursorWordFrames() {
        width = 1080
        relayout()
        setField("especiallly with many subagents")
        shadowOf(Looper.getMainLooper()).idle()
        val strip = child<SuggestionStrip>()
        val out = File("build/screenshots/cursor-word").apply { deleteRecursively(); mkdirs() }
        File(out, "fps.txt").writeText("30")
        val sh = strip.height.toFloat()
        val w = strip.width
        val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF202124.toInt()
            textSize = sh * 0.42f
        }
        val caret = android.graphics.Paint().apply {
            color = 0xFF1A73E8.toInt()
            strokeWidth = sh * 0.04f
        }
        val thumb = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
        var frame = 0
        var finger: Pair<Float, Float>? = null
        fun shot(times: Int = 1) {
            repeat(times) {
                val bmp = android.graphics.Bitmap.createBitmap(w, (sh * 3).toInt(), android.graphics.Bitmap.Config.ARGB_8888)
                val c = android.graphics.Canvas(bmp)
                c.drawColor(0xFFFFFFFF.toInt())
                val x0 = sh * 0.4f
                val base = sh * 1.1f
                c.drawText(text, x0, base, textPaint)
                val cx = x0 + textPaint.measureText(text, 0, edit.selectionStart)
                c.drawLine(cx, base - textPaint.textSize, cx, base + textPaint.textSize * 0.25f, caret)
                c.save()
                c.translate(0f, sh * 2)
                strip.draw(c)
                c.restore()
                finger?.let { (fx, fy) -> c.drawCircle(fx, fy + sh * 2, sh * 0.42f, thumb) }
                File(out, "%03d.png".format(frame++)).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
        }
        fun touch(action: Int, x: Float, y: Float) {
            val e = android.view.MotionEvent.obtain(1000, 1000, action, x, y, 0)
            strip.dispatchTouchEvent(e)
            e.recycle()
            finger = if (action == android.view.MotionEvent.ACTION_UP) null else x to y
        }

        shot(20)
        tapTextAt(4)
        assertEquals("especially", child<SuggestionStrip>().bestShown())
        shot(30)
        val x = strip.shownSlots().first { it.first == "especially" }.let { (it.second + it.third) / 2 }
        touch(android.view.MotionEvent.ACTION_DOWN, x, sh / 2)
        shot(6)
        touch(android.view.MotionEvent.ACTION_UP, x, sh / 2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("especially with many subagents", text)
        shot(30)
    }

    /**
     * Frames of swiping two words, backspacing the second, and swapping the first for one of its
     * alternatives (folded width), for the PR description. Written to `backspace-word/`.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real drawing, as in KeyboardViewTest
    fun backspaceWordFrames() {
        width = 1080
        relayout()
        geo = keyboard.geometry!!
        val strip = child<SuggestionStrip>()
        val out = File("build/screenshots/backspace-word").apply { deleteRecursively(); mkdirs() }
        File(out, "fps.txt").writeText("30")
        val sh = strip.height.toFloat()
        val w = strip.width
        val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF202124.toInt()
            textSize = sh * 0.42f
        }
        val labelPaint = android.graphics.Paint(textPaint).apply {
            color = 0xFF5F6368.toInt()
            textSize = sh * 0.32f
        }
        val caret = android.graphics.Paint().apply {
            color = 0xFF1A73E8.toInt()
            strokeWidth = sh * 0.04f
        }
        val thumb = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
        var frame = 0
        var finger: Pair<Float, Float>? = null
        var label = ""
        fun shot(times: Int) {
            shadowOf(Looper.getMainLooper()).idle()
            repeat(times) {
                val bmp = android.graphics.Bitmap.createBitmap(w, (sh * 3).toInt(), android.graphics.Bitmap.Config.ARGB_8888)
                val c = android.graphics.Canvas(bmp)
                c.drawColor(0xFFFFFFFF.toInt())
                val x0 = sh * 0.4f
                val base = sh * 1.1f
                c.drawText(label, x0, sh * 0.45f, labelPaint)
                c.drawText(text, x0, base, textPaint)
                val cx = x0 + textPaint.measureText(text, 0, edit.selectionStart)
                c.drawLine(cx, base - textPaint.textSize, cx, base + textPaint.textSize * 0.25f, caret)
                c.save()
                c.translate(0f, sh * 2)
                strip.draw(c)
                c.restore()
                finger?.let { (fx, fy) -> c.drawCircle(fx, fy + sh * 2, sh * 0.42f, thumb) }
                File(out, "%03d.png".format(frame++)).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
        }
        fun touch(action: Int, x: Float, y: Float) {
            val e = android.view.MotionEvent.obtain(1000, 1000, action, x, y, 0)
            strip.dispatchTouchEvent(e)
            e.recycle()
            finger = if (action == android.view.MotionEvent.ACTION_UP) null else x to y
        }

        label = "swipe"
        val alternatives = swipeAlternatives("hello")
        shot(30)
        label = "swipe the next word"
        swipe("world")
        shot(30)
        label = "backspace"
        ime.onKey(Codes.DELETE)
        assertEquals(alternatives, shown())
        shot(45)
        label = "tap an alternative"
        val x = strip.shownSlots().first { it.first == alternatives[0] }.let { (it.second + it.third) / 2 }
        touch(android.view.MotionEvent.ACTION_DOWN, x, sh / 2)
        shot(8)
        touch(android.view.MotionEvent.ACTION_UP, x, sh / 2)
        assertEquals(alternatives[0], text)
        shot(45)
    }

    private fun passTime(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    @Test
    fun doubleSpaceMakesAPeriod() {
        passTime(3_600_000) // a phone that has been on for a while, not a clock near zero
        tap("hi")
        ime.onKey(Codes.SPACE)
        passTime(150)
        ime.onKey(Codes.SPACE)
        assertEquals("Hi. ", text)
        swipe("there")
        ime.onKey(Codes.SPACE)
        passTime(150)
        ime.onKey(Codes.SPACE)
        assertEquals("Hi. There. ", text)
        tap("ok")
        ime.onKey(Codes.SPACE)
        passTime(2000)
        ime.onKey(Codes.SPACE)
        assertEquals("two slow spaces stay two spaces", "Hi. There. Ok  ", text)
    }

    /** Starts over in an empty field of [type], whose editor knows its type too. */
    private fun openField(type: Int) {
        edit.inputType = type
        val info = EditorInfo()
        ime.ic = edit.onCreateInputConnection(info)
        info.inputType = type
        ime.info = info
        setField("")
    }

    @Test
    fun numberFieldsOpenTheNumberPad() {
        for ((type, page) in listOf(
            InputType.TYPE_CLASS_NUMBER to Page.NUMBERS,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD to Page.NUMBERS,
            InputType.TYPE_CLASS_PHONE to Page.PHONE,
            InputType.TYPE_CLASS_DATETIME to Page.DATE_TIME,
        )) {
            openField(type)
            ime.onStartInputView(ime.info!!, false)
            assertEquals(page, keyboard.page)
            key('4'); key('2'); key('0')
            assertEquals("420", text)
            // Letters and symbols can be reached, and the letters lead back to the pad.
            ime.onKey(Codes.SYMBOLS)
            assertEquals(Page.SYMBOLS, keyboard.page)
            ime.onKey(Codes.LETTERS)
            assertEquals(Page.LETTERS, keyboard.page)
            ime.onKey(Codes.SYMBOLS)
            assertEquals(page, keyboard.page)
        }
        openField(InputType.TYPE_CLASS_TEXT)
        ime.onStartInputView(ime.info!!, false)
        assertEquals(Page.LETTERS, keyboard.page)
        ime.onKey(Codes.SYMBOLS)
        assertEquals(Page.SYMBOLS, keyboard.page)
    }

    @Test
    fun twoSpacesStayTwoSpacesInPasswordsAndAddresses() {
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        )) {
            openField(InputType.TYPE_CLASS_TEXT or variation)
            passTime(3_600_000)
            tap("ab")
            ime.onKey(Codes.SPACE)
            passTime(150)
            ime.onKey(Codes.SPACE)
            tap("c")
            assertEquals("variation $variation", "ab  c", text)
        }
    }

    @Test
    fun swipedAddressesHaveNoSpaces() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)) {
            openField(InputType.TYPE_CLASS_TEXT or variation)
            swipe("happy")
            key('.')
            swipe("garden")
            ime.onText("@") // held
            swipe("example")
            key('.')
            swipe("com")
            assertEquals("variation $variation", "happy.garden@example.com", text)
        }
    }

    @Test
    fun straightQuotesOpenAndClose() {
        swipe("they")
        swipe("said")
        key('"')
        swipe("hello")
        key('"')
        swipe("then")
        swipe("left")
        assertEquals("They said \"hello\" then left", text)
        setField("")
        key('"')
        swipe("hello")
        key(',')
        key('"')
        swipe("they")
        swipe("said")
        assertEquals("\"Hello,\" they said", text)
        // An apostrophe inside or after a word still joins it.
        setField("the dogs")
        key('\'')
        swipe("house")
        assertEquals("the dogs' house", text)
    }

    /** Types [word] after "see " and keeps it, undoing an autocorrection. True if there was one. */
    private fun typeAndKeep(word: String): Boolean {
        setField("see ")
        tap(word)
        ime.onKey(Codes.SPACE)
        val corrected = text != "see $word "
        if (corrected) {
            ime.onKey(Codes.DELETE)
            ime.onKey(Codes.SPACE)
        }
        assertEquals("see $word ", text)
        return corrected
    }

    @Test
    fun aForgottenWordCanBeLearnedAgain() {
        Core.forgetLearned(ime)
        try {
            for (forget in listOf({ Core.forget("ruan") }, { Core.forgetLearned(ime) })) {
                assertTrue("not a word yet", typeAndKeep("ruan"))
                assertFalse("on probation", typeAndKeep("ruan"))
                assertFalse("learned", typeAndKeep("ruan"))
                assertFalse(Core.lexicon.find("ruan")!!.blocked)
                forget()
                assertTrue(Core.lexicon.find("ruan")!!.blocked)
            }
            assertTrue("forgotten", typeAndKeep("ruan"))
        } finally {
            Core.forgetLearned(ime)
        }
    }

    @Test
    fun aWordTypedOnceIsOnProbation() {
        Core.forgetLearned(ime)
        try {
            assertTrue(typeAndKeep("ruan"))
            assertTrue(Core.onProbation("Ruan"))
            assertEquals("not a word yet", null, Core.lexicon.find("ruan")?.takeIf { !it.blocked })
            setField("see ")
            tap("rua")
            assertFalse("not offered yet", "ruan" in shown())

            // Not used again in time: it starts over, corrected again.
            val now = System.currentTimeMillis()
            Core.clock = { now + Core.PROBATION_MS + 60_000 }
            assertFalse(Core.onProbation("ruan"))
            assertTrue(typeAndKeep("ruan"))
            assertEquals(null, Core.lexicon.find("ruan")?.takeIf { !it.blocked })

            // Used again in time: learned.
            Core.clock = { now + 2 * Core.PROBATION_MS }
            assertFalse(typeAndKeep("ruan"))
            assertFalse(Core.lexicon.find("ruan")!!.blocked)
        } finally {
            Core.clock = System::currentTimeMillis
            Core.forgetLearned(ime)
        }
    }

    @Test
    fun goingBackToFixAWordEndsItsProbation() {
        Core.forgetLearned(ime)
        try {
            typeAndKeep("helko")
            assertTrue(Core.onProbation("helko"))
            repeat(3) { ime.onKey(Codes.DELETE) } // the space, o, k
            tap("lo")
            ime.onKey(Codes.SPACE)
            assertEquals("see hello ", text)
            assertFalse(Core.onProbation("helko"))
            // By a pick for the word at the cursor.
            typeAndKeep("helko")
            assertTrue(Core.onProbation("helko"))
            tapTextAt(7)
            ime.onSuggestionPicked("hello")
            assertEquals("see hello ", text)
            assertFalse(Core.onProbation("helko"))
        } finally {
            Core.forgetLearned(ime)
        }
    }

    @Test
    fun swappedMissingAndExtraLettersAreFixed() {
        for ((typed, word) in listOf("becuase" to "because", "tonigt" to "tonight", "somethimng" to "something", "teh" to "the")) {
            setField("ok ")
            tap(typed)
            assertEquals(typed, word, child<SuggestionStrip>().bestShown())
            ime.onKey(Codes.SPACE)
            assertEquals("ok $word ", text)
            ime.onKey(Codes.DELETE)
            assertEquals("ok $typed", text)
        }
        setField("ok ")
        tap("tomorr")
        assertTrue("${shown()}", "tomorrow" in shown().take(4))
        Core.forgetLearned(ime)
    }

    private fun copy(text: String, at: Long = System.currentTimeMillis(), mime: String = "text/plain") {
        val clip = ClipData(ClipDescription("", arrayOf(mime)), ClipData.Item(text))
        ime.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        ClipDescription::class.java.getMethod("setTimestamp", Long::class.java).invoke(clip.description, at)
        shadowOf(Looper.getMainLooper()).idle()
        setField(this.text)
    }

    @Test
    fun pasteButtonForSomethingJustCopied() {
        val strip = child<SuggestionStrip>()
        assertFalse(strip.paste)
        copy("https://example.com")
        assertTrue(strip.paste)
        tap("see")
        assertFalse("not while a word is typed", strip.paste)
        ime.onKey(Codes.SPACE)
        assertTrue(strip.paste)
        val words = shown()
        ime.onPaste()
        assertEquals("See https://example.com", text)
        assertFalse("only once", strip.paste)
        assertTrue("$words", words.isNotEmpty()) // next words, beside the button

        // After a swiped word, whose space is still owed.
        setField("")
        copy("Block 12")
        swipe("at")
        assertFalse(strip.paste)
        ime.onSuggestionPicked(shown().first())
        val word = text
        assertTrue(strip.paste)
        ime.onPaste()
        assertEquals("$word Block 12", text)

        // Flicked away; old; not text.
        copy("again")
        assertTrue(strip.paste)
        ime.onPasteDismissed()
        assertFalse(strip.paste)
        copy("old", at = System.currentTimeMillis() - ButterflyIME.PASTE_MS - 1000)
        assertFalse(strip.paste)
        copy("a picture", mime = "image/png")
        assertFalse(strip.paste)
        // Passwords are pasted too.
        openField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        copy("secret")
        assertTrue(strip.paste)
        ime.onPaste()
        assertEquals("secret", text)
    }

    /** A password manager's chips, drawn here by the library the system draws them with. */
    private fun chips(vararg names: Pair<String, String?>): List<View> {
        val extras = Renderer.getSupportedInlineUiVersionsAsBundle()
        val request = ime.onCreateInlineSuggestionsRequest(extras)!!
        val spec = request.inlinePresentationSpecs.single()
        assertEquals(spec.minSize.height, spec.maxSize.height)
        val style = AutofillChips.style(ime, KeyboardTheme.from(ime, Privacy.PASSWORD))
        val intent = PendingIntent.getActivity(ime, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        return names.map { (title, subtitle) ->
            val content = InlineSuggestionUi.newContentBuilder(intent).setTitle(title)
            subtitle?.let { content.setSubtitle(it) }
            InlineSuggestionUi.render(ime, content.build(), style).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, spec.maxSize.height)
            }
        }
    }

    private fun draw(name: String) {
        relayout()
        val bmp = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
        frame.draw(Canvas(bmp))
        File(File("build/screenshots").apply { mkdirs() }, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real drawing, as in KeyboardViewTest
    fun passwordManagerChipsCoverTheWords() {
        val row = (frame as ViewGroup).getChildAt(1) as AutofillChips
        assertEquals(View.GONE, row.visibility)
        assertEquals("no style it knows", null, ime.onCreateInlineSuggestionsRequest(Bundle()))

        openField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        ime.showChips(chips("kopi@example.com" to "••••••••", "teh.peng" to null, "Passwords" to null))
        relayout()
        assertEquals(View.VISIBLE, row.visibility)
        // Over the bar, and on the halves rather than the empty middle.
        val strip = child<SuggestionStrip>()
        assertEquals(root.top + strip.top, row.top)
        assertEquals(strip.height, row.height)
        val gap = keyboard.centerGap!!
        val holder = row.getChildAt(0) as ViewGroup
        val spans = (0 until holder.childCount).map { holder.getChildAt(it) }.map { row.left + it.left to row.left + it.right }
        assertEquals(3, spans.size)
        for ((a, b) in spans) assertTrue("$spans $gap", b > a && (b <= gap.first || a >= gap.second - 1))
        draw("keyboard-unfolded-autofill")
        // Still there while a password is typed: there are no words to cover.
        key('x')
        assertEquals(View.VISIBLE, row.visibility)
        ime.showChips(emptyList())
        assertEquals(View.GONE, row.visibility)

        // Elsewhere they make way for words once something is typed.
        openField(InputType.TYPE_CLASS_TEXT)
        ime.showChips(chips("Block 12" to "Home"))
        assertEquals(View.VISIBLE, row.visibility)
        tap("he")
        assertEquals(View.GONE, row.visibility)
        assertTrue(shown().isNotEmpty())
        // Not over the emoji, and gone with the field.
        openField(InputType.TYPE_CLASS_TEXT)
        assertEquals(View.VISIBLE, row.visibility)
        ime.onKey(Codes.EMOJI)
        assertEquals(View.GONE, row.visibility)
        ime.onEmojiKey(Codes.LETTERS)
        assertEquals(View.VISIBLE, row.visibility)
        ime.onFinishInput()
        assertEquals(View.GONE, row.visibility)
        assertTrue(row.isEmpty)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real drawing, as in KeyboardViewTest
    fun chipsLeaveRoomForThePasteButton() {
        val row = (frame as ViewGroup).getChildAt(1) as AutofillChips
        for ((w, name) in listOf(2076 to "unfolded", 1080 to "folded")) {
            width = w
            relayout()
            openField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            copy("secret")
            ime.showChips(chips("kopi@example.com" to "••••••••", "teh.peng" to null, "Passwords" to null))
            relayout()
            val strip = child<SuggestionStrip>()
            assertTrue(strip.paste)
            assertEquals(strip.room().first.toInt(), row.left)
            assertTrue(row.left > strip.width / 8)
            draw("keyboard-$name-autofill-paste")
            ime.showChips(emptyList())
        }
    }

    @Test
    fun offensiveWordsAreKeptWhenTypedButNotOffered() {
        for (w in listOf("shit", "fuck", "bitch", "dick", "cum")) {
            setField("oh ")
            tap(w.dropLast(1))
            assertFalse(w, w in shown())
            tap(w.takeLast(1))
            ime.onKey(Codes.SPACE)
            assertEquals("oh $w ", text)
        }
        setField("oh ")
        swipe("duck")
        assertFalse("fuck" in shown())
        // A word the user removed is not taken for a word, as before.
        Core.forget("shot")
        try {
            assertEquals(null, Core.realWord("shot"))
        } finally {
            Core.lexicon.find("shot")!!.apply { blocked = false; userBlocked = false }
        }
    }

    @Test
    fun shiftCapitalizesSwipedWord() {
        tap("hi")
        ime.onKey(Codes.SPACE)
        ime.onKey(Codes.SHIFT)
        swipe("world")
        assertEquals("Hi World", text)
    }

    @Test
    fun wordsKeepTheirDictionaryCase() {
        tap("ask")
        ime.onKey(Codes.SPACE)
        swipe("claude")
        swipe("about")
        swipe("tiktok")
        assertEquals("Ask Claude about TikTok", text)
        key('.')
        // A sentence start doesn't make "iPhone" "IPhone".
        swipe("iphone")
        assertEquals("Ask Claude about TikTok. iPhone", text)
        ime.onKey(Codes.SPACE)
        ime.onKey(Codes.SHIFT)
        swipe("iphone")
        assertEquals("Ask Claude about TikTok. iPhone iPhone", text)
    }

    @Test
    fun tappedLowercaseNamesAreCapitalized() {
        tap("on")
        ime.onKey(Codes.SPACE)
        tap("monday")
        ime.onKey(Codes.SPACE)
        tap("my")
        ime.onKey(Codes.SPACE)
        tap("iphone")
        ime.onKey(Codes.SPACE)
        tap("may")
        ime.onKey(Codes.SPACE)
        assertEquals("On Monday my iPhone may ", text)
    }

    @Test
    fun forgettingRestoresTheDictionaryCase() {
        val e = Core.lexicon.find("claude")!!
        assertEquals("Claude", e.baseDisplay)
        e.display = "CLAUDE"
        Core.forgetLearned(ime)
        assertEquals("Claude", e.display)
        assertEquals("the", Core.lexicon.find("the")!!.display)
    }

    /** Shift then "you" tapped out and a space, [times] times, each after [field]. */
    private fun shiftTapYou(field: String, times: Int = 2) {
        repeat(times) {
            setField(field)
            ime.onKey(Codes.SHIFT)
            tap("you")
            ime.onKey(Codes.SPACE)
            assertEquals("${field}You ", text)
        }
    }

    @Test
    fun shiftAtASentenceStartIsNoLearnedCapital() {
        Core.forgetLearned(ime)
        // A field without automatic capitals: shift at a sentence start is the user's own capital,
        // but no wish for "You" mid-sentence.
        edit.inputType = InputType.TYPE_CLASS_TEXT
        val info = EditorInfo()
        ime.ic = edit.onCreateInputConnection(info)
        info.inputType = edit.inputType
        ime.info = info
        try {
            shiftTapYou("Thanks. ")
            shiftTapYou("")
            assertEquals("you", Core.lexicon.find("you")!!.display)
            setField("can ")
            swipe("you")
            assertEquals("can you", text)
        } finally {
            Core.forgetLearned(ime)
        }
    }

    @Test
    fun typingAWordInLowercaseUndoesALearnedCapital() {
        Core.forgetLearned(ime)
        try {
            // Mid-sentence, twice: learned.
            shiftTapYou("Thank ")
            assertEquals("You", Core.lexicon.find("you")!!.display)
            // Tapped out in lowercase twice: back to the dictionary's "you".
            repeat(2) {
                setField("can ")
                tap("you")
                ime.onKey(Codes.SPACE)
                assertEquals("can you ", text)
            }
            assertEquals("you", Core.lexicon.find("you")!!.display)
            setField("can ")
            swipe("you")
            assertEquals("can you", text)
        } finally {
            Core.forgetLearned(ime)
        }
    }

    @Test
    fun flickingALearnedCapitalUpPutsTheDictionaryCaseBack() {
        Core.forgetLearned(ime)
        try {
            shiftTapYou("Thank ")
            assertEquals("You", Core.lexicon.find("you")!!.display)
            ime.onSuggestionFlickedUp("You")
            val e = Core.lexicon.find("you")!!
            assertEquals("you", e.display)
            assertTrue("a learned capital is undone, not the word hidden", !e.blocked)
            setField("can ")
            swipe("you")
            assertEquals("can you", text)
        } finally {
            Core.forgetLearned(ime)
        }
    }

    /**
     * Frames of flicking a learned "You" up off the bar (folded width), for the PR description:
     * the bar offers "You" after "Thank", the thumb drags it up until it is struck through and lets
     * go, the bar offers "you", and a tap puts it in. Written to `flick-to-forget/`.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real drawing, as in KeyboardViewTest; the rest of this class doesn't draw
    fun flickToForgetFrames() {
        Core.forgetLearned(ime)
        try {
            shiftTapYou("Thank ") // learns "You", and the pair "thank you"
            width = 1080
            relayout()
            setField("Thanks for the help. Thank ")
            shadowOf(Looper.getMainLooper()).idle()
            val strip = child<SuggestionStrip>()
            assertTrue("the bar offers the learned capital", strip.shownSlots().any { it.first == "You" })

            val out = File("build/screenshots/flick-to-forget").apply { deleteRecursively(); mkdirs() }
            File(out, "fps.txt").writeText("30")
            val sh = strip.height.toFloat()
            val w = strip.width
            val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF202124.toInt()
                textSize = sh * 0.42f
            }
            val thumb = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
            var frame = 0
            var finger: Pair<Float, Float>? = null
            fun shot(times: Int = 1) {
                repeat(times) {
                    val bmp = android.graphics.Bitmap.createBitmap(w, (sh * 3).toInt(), android.graphics.Bitmap.Config.ARGB_8888)
                    val c = android.graphics.Canvas(bmp)
                    c.drawColor(0xFFFFFFFF.toInt())
                    c.drawText(text + "|", sh * 0.4f, sh * 1.1f, textPaint)
                    c.save()
                    c.translate(0f, sh * 2)
                    strip.draw(c)
                    c.restore()
                    finger?.let { (fx, fy) -> c.drawCircle(fx, fy + sh * 2, sh * 0.42f, thumb) }
                    File(out, "%03d.png".format(frame++)).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bmp.recycle()
                }
            }
            fun touch(action: Int, x: Float, y: Float) {
                val e = android.view.MotionEvent.obtain(1000, 1000, action, x, y, 0)
                strip.dispatchTouchEvent(e)
                e.recycle()
                finger = if (action == android.view.MotionEvent.ACTION_UP) null else x to y
            }
            fun slotX(word: String): Float = strip.shownSlots().first { it.first == word }.let { (it.second + it.third) / 2 }

            shot(20)
            val x = slotX("You")
            touch(android.view.MotionEvent.ACTION_DOWN, x, sh / 2)
            shot(6)
            val steps = 18
            for (i in 1..steps) {
                touch(android.view.MotionEvent.ACTION_MOVE, x, sh / 2 - sh * 1.8f * i / steps)
                shot()
            }
            shot(10)
            touch(android.view.MotionEvent.ACTION_UP, x, sh / 2 - sh * 1.8f)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("you", Core.lexicon.find("you")!!.display)
            assertTrue("the bar offers lowercase \"you\"", strip.shownSlots().any { it.first == "you" })
            shot(20)
            val y = slotX("you")
            touch(android.view.MotionEvent.ACTION_DOWN, y, sh / 2)
            shot(5)
            touch(android.view.MotionEvent.ACTION_UP, y, sh / 2)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Thanks for the help. Thank you", text)
            shot(30)
        } finally {
            Core.forgetLearned(ime)
        }
    }

    // ---- language model ----

    /** Installs the model package as "Import…" does (skipped without it) and waits until it is loaded. */
    private fun installModel() {
        TestModel.assume()
        val zip = File(System.getProperty("lm.zip")!!)
        assertEquals(null, zip.inputStream().use { Lm.install(ime, it) })
        Lm.load(ime)
        waitFor { Lm.state == Lm.State.READY }
    }

    @After
    fun removeModel() {
        if (Lm.state == Lm.State.MISSING) return
        Lm.remove(ime)
        waitFor { Lm.state == Lm.State.MISSING }
    }

    /** Runs the main looper until [done], giving the model's thread time to work. */
    private fun waitFor(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 60_000
        while (!done()) {
            check(System.currentTimeMillis() < deadline) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /** Lets the model score what the keyboard asked for, and the keyboard show it. */
    private fun settle() {
        do {
            waitFor { Lm.idle }
            shadowOf(Looper.getMainLooper()).idle()
        } while (!Lm.idle)
    }

    /** A swipe whose letters come so close together that their order can't tell "from" from "form". */
    private fun quickSwipe(word: String) {
        val sim = GestureSimulator(geo, seed++).apply { posSd = 0.05; timeJitterMs = 0.0; msPerLetter = 5.0 }
        ime.onGesture(sim.twoThumbs(word), geo)
    }

    @Test
    fun modelPicksTheWordThatFitsTheText() {
        // Without the model, the more common word wins.
        setField("Please fill out the ")
        quickSwipe("form")
        assertEquals("Please fill out the from", text)
        installModel()
        setField("Please fill out the ")
        settle()
        quickSwipe("form")
        assertEquals("Please fill out the form", text)
        setField("I got it ")
        settle()
        quickSwipe("form")
        assertEquals("I got it from", text)
    }

    @Test
    fun modelSuggestsNextWords() {
        val strip = child<SuggestionStrip>()
        installModel()
        setField("Please fill out the ")
        settle()
        assertTrue(strip.shownSlots().toString(), "form" in strip.shownSlots().map { it.first })
        // After a sentence too, capitalized; the table of pairs has nothing to go on there.
        setField("Thanks for coming. ")
        settle()
        val next = strip.shownSlots().map { it.first }
        assertTrue(next.isNotEmpty())
        assertTrue(next.toString(), next.all { it[0].isUpperCase() })
        // In an empty field only from a model that knows how messages start.
        setField("")
        settle()
        val first = strip.shownSlots().map { it.first }
        if (Lm.startsText) assertTrue(first.toString(), first.isNotEmpty() && first.all { it[0].isUpperCase() })
        else assertTrue(first.toString(), first.isEmpty())
    }

    @Test
    fun modelNextWordsComeWithoutTheTableFirst() {
        val strip = child<SuggestionStrip>()
        installModel()
        setField("Please fill out ")
        settle()
        tap("the")
        val typing = strip.shownSlots()
        key(' ')
        // Until the model has read "the", the strip keeps what it showed, and a pick from it does nothing.
        assertEquals(typing, strip.shownSlots())
        ime.onSuggestionPicked(typing.first().first)
        assertEquals("Please fill out the ", text)
        settle()
        assertTrue(strip.shownSlots().toString(), "form" in strip.shownSlots().map { it.first })
    }

    /**
     * An editor that applies the keyboard's edits but, until [catchUp], answers reads with the
     * text as it was at [lag], as Compose text fields and WebView do right after an edit. It
     * then reports the new selection, as editors do once an edit is applied.
     */
    private class LaggingConnection(private val edit: EditText, target: InputConnection) : InputConnectionWrapper(target, true) {
        private var seen: String? = null
        private var cursor = 0

        fun lag() {
            seen = edit.text.toString()
            cursor = edit.selectionEnd
        }

        fun catchUp(ime: ButterflyIME) {
            val old = cursor
            seen = null
            val e = edit.text
            ime.onUpdateSelection(
                old, old, edit.selectionStart, edit.selectionEnd,
                android.view.inputmethod.BaseInputConnection.getComposingSpanStart(e),
                android.view.inputmethod.BaseInputConnection.getComposingSpanEnd(e),
            )
        }

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? =
            seen?.let { it.substring(maxOf(0, cursor - n), cursor) } ?: super.getTextBeforeCursor(n, flags)

        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? =
            seen?.let { it.substring(cursor, minOf(it.length, cursor + n)) } ?: super.getTextAfterCursor(n, flags)

        override fun getSelectedText(flags: Int): CharSequence? = if (seen != null) null else super.getSelectedText(flags)

        override fun getCursorCapsMode(reqModes: Int): Int =
            seen?.let { TextUtils.getCapsMode(it, cursor, reqModes) } ?: super.getCursorCapsMode(reqModes)

        override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): SurroundingText? = seen?.let {
            val start = maxOf(0, cursor - beforeLength)
            SurroundingText(it.substring(start, minOf(it.length, cursor + afterLength)), cursor - start, cursor - start, start)
        } ?: super.getSurroundingText(beforeLength, afterLength, flags)

        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = seen?.let {
            ExtractedText().apply { text = it; startOffset = 0; selectionStart = cursor; selectionEnd = cursor }
        } ?: super.getExtractedText(request, flags)
    }

    @Test
    fun modelNextWordsAfterAPickFollowTheEditor() {
        val strip = child<SuggestionStrip>()
        installModel()
        val lagging = LaggingConnection(edit, ime.ic!!)
        ime.ic = lagging
        setField("Thanks. ")
        settle()
        val start = strip.shownSlots().map { it.first }
        assertTrue(start.toString(), start.isNotEmpty() && start.all { it[0].isUpperCase() })
        // A word picked at the sentence start; the editor answers with "Thanks. " until it catches up.
        lagging.lag()
        ime.onSuggestionPicked("Do")
        lagging.catchUp(ime)
        settle()
        assertEquals("Thanks. Do", text)
        // Words for after "Do", mid-sentence: lowercase (but "I"), not the sentence start's again.
        val next = strip.shownSlots().map { it.first }
        assertTrue(next.toString(), next.isNotEmpty() && next != start)
        assertTrue(next.toString(), next.all { it[0].isLowerCase() || it == "I" || it.startsWith("I'") })
        // Mid-sentence too: after "Can " and a picked "you", the words for after "you".
        setField("Can ")
        settle()
        val before = strip.shownSlots().map { it.first }
        lagging.lag()
        ime.onSuggestionPicked("you")
        lagging.catchUp(ime)
        settle()
        assertEquals("Can you", text)
        assertTrue(strip.shownSlots().toString(), strip.shownSlots().map { it.first } != before)
    }

    @Test
    fun recordingSaysWhichModelDecodedTheSwipe() {
        installModel()
        val file = SwipeLog.file(ime)
        SwipeLog.delete(ime)
        waitForWrites()
        ime.getSharedPreferences(Prefs.NAME, 0).edit().putBoolean(Prefs.RECORD_SWIPES, true).commit()
        try {
            setField("Please fill out the ")
            settle()
            quickSwipe("form")
            ime.onFinishInputView(false)
            waitForWrites()
            val rec = JSONObject(file.readLines().single())
            assertEquals(Lm.installed!!.name, rec.getString("lm"))
            assertTrue(rec.getBoolean("ctx"))
        } finally {
            ime.getSharedPreferences(Prefs.NAME, 0).edit().putBoolean(Prefs.RECORD_SWIPES, false).commit()
            SwipeLog.delete(ime)
            waitForWrites()
        }
    }

    @Test
    fun anOldModelIsDeletedAndTheNewOneAskedFor() {
        val dir = Lm.dir(ime)
        dir.mkdirs()
        File(dir, "model.onnx").writeText("an ONNX model")
        File(dir, "installed.txt").writeText("butterfly-lm-2")
        try {
            Lm.load(ime)
            waitFor { Lm.outdated }
            assertEquals(Lm.State.MISSING, Lm.state)
            assertEquals(listOf("outdated.txt"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
            Lm.load(ime)
            waitFor { !Lm.outdated }
        }
    }

    @Test
    fun importTakesOnlyTheKnownFile() {
        assertEquals("Not a Butterfly model file", Lm.install(ime, "not a model".byteInputStream()))
        assertFalse(Lm.dir(ime).exists())
    }

    @Test
    fun suggestionPickAfterTypingOwesASpace() {
        tap("wor")
        ime.onSuggestionPicked("World")
        assertEquals("World", text)
        tap("is")
        assertEquals("World is", text)
        key(',')
        assertEquals("World is,", text)
    }
}
