package io.github.theepicflyer.butterfly.ime

import android.app.Activity
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.LinearLayout
import io.github.theepicflyer.butterfly.decoder.GestureSimulator
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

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
        val root = ime.onCreateInputView() as LinearLayout
        root.measure(View.MeasureSpec.makeMeasureSpec(2076, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        root.layout(0, 0, 2076, root.measuredHeight)
        keyboard = (0 until root.childCount).map { root.getChildAt(it) }.filterIsInstance<KeyboardView>().single()
        geo = keyboard.geometry!!
        val deadline = System.currentTimeMillis() + 30_000
        while (!Core.ready && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        ime.onStartInputView(info, false)
    }

    private val text: String get() = edit.text.toString()

    private fun swipe(word: String) {
        val sim = GestureSimulator(geo, seed++).apply { posSd = 0.08; timeJitterMs = 5.0 }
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
    }

    @Test
    fun doubleSpaceMakesAPeriod() {
        tap("hi")
        ime.onKey(Codes.SPACE)
        ime.onKey(Codes.SPACE)
        assertEquals("Hi. ", text)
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
