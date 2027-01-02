package io.github.theepicflyer.butterfly.ime

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.annotation.RequiresApi
import io.github.theepicflyer.butterfly.R
import io.github.theepicflyer.butterfly.SettingsActivity
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Lexicon
import io.github.theepicflyer.butterfly.decoder.Stroke
import io.github.theepicflyer.butterfly.decoder.TouchOffsets

/**
 * The keyboard service: turns key presses, taps and swipes into text edits.
 *
 * The word being typed is kept as "composing" text (underlined in the editor) so it can be
 * replaced by a suggestion. A swiped word stays composing until the next input; tapped
 * letters build up composing text letter by letter.
 */
open class ButterflyIME : InputMethodService(), KeyboardView.Listener, SuggestionStrip.Listener,
    EmojiPanel.Listener, SharedPreferences.OnSharedPreferenceChangeListener {

    private lateinit var prefs: Prefs
    private var root: LinearLayout? = null
    private var keyboard: KeyboardView? = null
    private var strip: SuggestionStrip? = null
    private var emoji: EmojiPanel? = null

    // What the current field allows.
    private var gesturesAllowed = true
    private var suggestionsAllowed = true
    private var autocorrectAllowed = true
    private var learnAllowed = true

    /** A web or email address: punctuation joins words here, so it gets no spaces of its own. */
    private var addressField = false

    /** The field is the collection screen's: swipes go to [CollectLog], nothing is learned. */
    private var collecting = false
    private var multiLine = false
    private var enterAction = EditorInfo.IME_ACTION_NONE
    private var privacy = Privacy.NONE

    // The word being typed.
    private val composing = StringBuilder()
    private val tapX = ArrayList<Float>()
    private val tapY = ArrayList<Float>()
    private var tapGeometry: KeyGeometry? = null
    private var fromGesture = false

    /** The swiped word was swapped for one of its alternatives: the strip shows next words now. */
    private var swipePicked = false

    /** A space was inserted before the current swiped word (removed again if the word is deleted). */
    private var autoSpaced = false
    private var candidates: List<String> = emptyList()
    private var userCapitalized = false
    private var suppressAutocorrect = false

    /**
     * The word as it stood when it was picked back up from the text ([resumeWord]), or null.
     * Until letters are added to it, it isn't autocorrected or learned again.
     */
    private var resumed: String? = null

    /** The current word moved the collection screen on a word (deleting it steps back). */
    private var collected = false

    /** The tap session in progress began a new word (not more letters for the one being typed). */
    private var tapsStartWord = false

    /** A space is owed before the next word (after picking a suggestion). */
    private var phantomSpace = false

    /** [typed] was just autocorrected to [corrected], followed by [after]: a space, punctuation or a line break. */
    private class Undo(val typed: String, val corrected: String, val after: String)

    /** Right after an autocorrection, so delete can undo it. */
    private var undoAutocorrect: Undo? = null

    /**
     * The word the user put the cursor in or on (tapping in the text, or sliding the space bar),
     * while nothing is being typed: the strip offers other spellings for it, and picking one
     * replaces the whole word. Cleared by any edit of ours ([markEdit]).
     */
    private var cursorWord: CursorWord? = null

    /** [cursorWord]'s suggestions, for the word they were worked out for. */
    private var cursorWordShown: Pair<String, List<String>>? = null

    /** The last edit was the space bar moving the cursor: the selection changes that follow are the user's. */
    private var cursorMoving = false

    /** The last edit was a delete: a word it left the cursor at the end of offers its suggestions again. */
    private var afterDelete = false

    /**
     * What recently swiped words could also have been, by the word as it went into the text, oldest
     * first: the strip offers them again when the user is back on one. Kept while the field is open.
     */
    private val swipedAlternatives = LinkedHashMap<String, List<String>>()

    /** Key of the slot whose scores the strip is waiting for ([waitForLm]), if any. */
    private var lmWaiting: String? = null

    /** A slot the strip stopped waiting for: it shows words without the model until they come. */
    private var lmGaveUp: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lmGiveUp = Runnable {
        lmGaveUp = lmWaiting
        lmWaiting = null
        updateSuggestions()
    }

    private var chips: AutofillChips? = null

    /** Counts autofill responses, so chips arriving late for an older one are dropped. */
    private var chipsAsked = 0

    /** Something was typed in this field since it opened. */
    private var fieldEdited = false

    private val clipboard by lazy { getSystemService(ClipboardManager::class.java) }
    private val clipChanged = ClipboardManager.OnPrimaryClipChangedListener {
        readClip()
        updateSuggestions()
    }

    /** When the text in the clipboard was copied (0 without text there), and the one already pasted or flicked away. */
    private var clipTime = 0L
    private var clipDone = 0L
    private val pasteExpired = Runnable { updatePaste() }

    private var shift = SHIFT_OFF
    private var lastShiftTime = 0L
    private var autoCaps = false
    private var lastSpaceTime = 0L
    private var lastEditTime = 0L

    /** State before the first live tap of a word session, so a swipe can roll the taps back. */
    private class Snapshot(
        val text: String,
        val xs: List<Float>,
        val ys: List<Float>,
        val shift: Int,
        val autoCaps: Boolean,
        val userCap: Boolean,
    )

    private var snapshot: Snapshot? = null
    private var plainTapsCommitted = 0

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        prefs.sp.registerOnSharedPreferenceChangeListener(this)
        clipboard.addPrimaryClipChangedListener(clipChanged)
        Core.load(this) { updateSuggestions() }
        SwipeLog.init(this)
        CollectLog.init(this)
    }

    override fun onDestroy() {
        prefs.sp.unregisterOnSharedPreferenceChangeListener(this)
        clipboard.removePrimaryClipChangedListener(clipChanged)
        mainHandler.removeCallbacks(pasteExpired)
        Core.saveIfDirty()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        val kv = KeyboardView(this, this)
        val st = SuggestionStrip(this, this)
        val ep = EmojiPanel(this, this, kv.haptics).apply { visibility = View.GONE }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false // key previews and popups reach over the suggestion strip
            addView(st, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(kv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(ep, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))
            // Keep the keys clear of the navigation bar and of the hide/switch buttons the system
            // draws under a keyboard with gesture navigation. Start with the expected height so
            // the first measurement already includes it.
            setPadding(0, 0, 0, imeNavButtonsHeight())
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.tappableElement() or
                        WindowInsets.Type.displayCutout(),
                )
                val bottom = maxOf(bars.bottom, imeNavButtonsHeight())
                if (v.paddingLeft != bars.left || v.paddingRight != bars.right || v.paddingBottom != bottom) {
                    v.setPadding(bars.left, 0, bars.right, bottom)
                    // Insets often arrive after the window was sized. Android then re-measures
                    // inside the old window height and drops this layout request, so the window
                    // never grows and the bottom row is clipped. Ask again once that pass is over.
                    v.post { v.requestLayout() }
                }
                insets
            }
        }
        // Keep suggestions off the middle gap of a split layout, which thumbs can't reach, and off
        // shift and delete when the one-row layout puts them in the bar.
        kv.onLayoutDone = {
            st.gap = kv.centerGap
            st.barZones = kv.barZones()
        }
        st.onBarTouch = { e -> kv.touchFromBar(e, (st.top - kv.top).toFloat()) }
        keyboard = kv
        strip = st
        emoji = ep
        root = layout
        applyPrefs()
        applyTheme()
        val ch = AutofillChips(this)
        chips = ch
        st.onRoomChanged = { updateChips() }
        return KeyboardFrame(this, kv, st, ch, layout)
    }

    /**
     * The insets start at the top of the keyboard, not of its window: with the letters in one
     * row, or while switching, the window has empty space above it ([KeyboardFrame]). The app
     * keeps that space, and touches there reach the app.
     */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val content = root ?: return
        if (isFullscreenMode || !content.isShown) return
        val loc = IntArray(2)
        content.getLocationInWindow(loc)
        if (loc[1] > outInsets.contentTopInsets) {
            outInsets.contentTopInsets = loc[1]
            outInsets.visibleTopInsets = loc[1]
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyTheme()
        keyboard?.rebuild()
    }

    private fun applyTheme() {
        val t = KeyboardTheme.from(this, privacy)
        keyboard?.theme = t
        strip?.theme = t
        emoji?.theme = t
        root?.setBackgroundColor(t.background)
        keyboard?.spaceLabel = privacy.label.takeIf { privacy != Privacy.NONE }?.lowercase()
        strip?.privacy = privacy
        strip?.recording = recording
        emoji?.saveRecents = privacy == Privacy.NONE
        setNavigationBarInk(light = t.isLight)
    }

    /**
     * Tells Android whether the keyboard's background is light, so the buttons it draws below
     * the keys (hide keyboard, switch keyboard, or the 3-button bar) use dark icons on a light
     * keyboard and white icons on a dark one.
     */
    private fun setNavigationBarInk(light: Boolean) {
        val w = window?.window ?: return
        val decor = w.decorView
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val flag = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            decor.windowInsetsController?.setSystemBarsAppearance(if (light) flag else 0, flag)
        } else {
            @Suppress("DEPRECATION")
            val flag = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            @Suppress("DEPRECATION")
            decor.systemUiVisibility = if (light) decor.systemUiVisibility or flag else decor.systemUiVisibility and flag.inv()
        }
    }

    private fun applyPrefs() {
        val kv = keyboard ?: return
        kv.applyPrefs(prefs)
        kv.rebuild()
        strip?.recording = recording
        strip?.compact = prefs.oneRow
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        if (key == Prefs.BLOCK_OFFENSIVE) Core.setBlockOffensive(prefs.blockOffensive)
        if (key == Prefs.RECORD_SWIPES && !prefs.recordSwipes) SwipeLog.discard()
        applyPrefs()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * Height of the strip with the hide-keyboard and switch-keyboard buttons that Android 13+
     * draws under a keyboard when gesture navigation is on (0 otherwise). Newer versions also
     * report it as an inset; this covers versions that report only the thin gesture bar.
     */
    private fun imeNavButtonsHeight(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return 0
        val gestural = try {
            Settings.Secure.getInt(contentResolver, "navigation_mode", 0) == 2
        } catch (e: Exception) {
            false
        }
        if (!gestural) return 0
        val res = android.content.res.Resources.getSystem()
        @SuppressLint("DiscouragedApi")
        val id = res.getIdentifier("navigation_bar_frame_height", "dimen", "android")
        return if (id != 0) res.getDimensionPixelSize(id) else (48 * resources.displayMetrics.density).toInt()
    }

    /** The number pad the field asks for, or null. */
    private var pad: Page? = null

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        readField(info)
        applyTheme()
        resetWord()
        if (!restarting) {
            swipedAlternatives.clear()
            fieldEdited = false
        }
        cursorWord = null
        afterDelete = false
        cursorWordShown = null
        readClip()
        phantomSpace = false
        undoAutocorrect = null
        shift = SHIFT_OFF
        showEmoji(false)
        deleteBefore = null
        val kv = keyboard ?: return
        kv.cancelSession()
        kv.gesturesEnabled = gesturesAllowed
        pad = when (info.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER -> Page.NUMBERS
            InputType.TYPE_CLASS_PHONE -> Page.PHONE
            InputType.TYPE_CLASS_DATETIME -> Page.DATE_TIME
            else -> null
        }
        kv.page = pad ?: Page.LETTERS
        kv.enterIcon = enterIcon()
        updateAutoCaps()
        strip?.setSuggestions(emptyList()) // not the last field's words while waiting for the model
        updateSuggestions()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        keyboard?.cancelSession()
        currentInputConnection?.finishComposingText()
        if (fromGesture) settleTouch(composing.toString())
        resetWord()
        swipedAlternatives.clear()
        cursorWord = null
        stopLmWait()
        lmGaveUp = null
        Lm.clearCache()
        Core.saveIfDirty()
        SwipeLog.flush()
        super.onFinishInputView(finishingInput)
    }

    override fun onFinishInput() {
        showChips(emptyList())
        super.onFinishInput()
    }

    private fun privacyOf(info: EditorInfo): Privacy {
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        return when {
            cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                ) -> Privacy.PASSWORD
            cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD -> Privacy.PASSWORD
            (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0 -> Privacy.INCOGNITO
            else -> Privacy.NONE
        }
    }

    private fun readField(info: EditorInfo) {
        val type = info.inputType
        val cls = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        privacy = privacyOf(info)
        val password = privacy == Privacy.PASSWORD
        val text = cls == InputType.TYPE_CLASS_TEXT
        val noSuggest = (type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        val urlOrEmail = variation == InputType.TYPE_TEXT_VARIATION_URI ||
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        addressField = text && urlOrEmail
        gesturesAllowed = text && !password
        suggestionsAllowed = text && !password
        autocorrectAllowed = text && !password && !noSuggest && !urlOrEmail
        learnAllowed = text && !password && !noSuggest &&
            (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0
        // Only our own app can be the collection screen; its phrases aren't the user's words.
        collecting = text && !password && CollectLog.phrase != null && info.packageName == packageName
        if (collecting) learnAllowed = false
        multiLine = text && (type and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        // A multi-line field can still ask for an action (Google's search box is multi-line
        // with Search); it then wins over a new line. Plain multi-line EditTexts set
        // IME_FLAG_NO_ENTER_ACTION, so they keep the new line.
        val action = if ((info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) {
            EditorInfo.IME_ACTION_NONE
        } else {
            info.imeOptions and EditorInfo.IME_MASK_ACTION
        }
        val explicit = action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        enterAction = action
        if (explicit) multiLine = false
    }

    private fun enterIcon(): Int = if (multiLine) R.drawable.key_enter else when (enterAction) {
        EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> R.drawable.key_go
        EditorInfo.IME_ACTION_SEARCH -> R.drawable.key_search
        EditorInfo.IME_ACTION_SEND -> R.drawable.key_send
        EditorInfo.IME_ACTION_DONE -> R.drawable.key_done
        EditorInfo.IME_ACTION_PREVIOUS -> R.drawable.key_prev
        else -> R.drawable.key_enter
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val ours = SystemClock.uptimeMillis() - lastEditTime < 300
        if (composing.isNotEmpty() && snapshot == null) {
            val moved = newSelStart != newSelEnd ||
                (candidatesEnd >= 0 && newSelEnd != candidatesEnd) ||
                (candidatesEnd < 0 && !ours)
            if (moved) {
                currentInputConnection?.finishComposingText()
                resetWord()
                updateSuggestions()
            }
        }
        if (!ours) {
            phantomSpace = false
            undoAutocorrect = null
        }
        // The user put the cursor somewhere (a tap in the text, or the space bar): if it is in or
        // on a word, the strip offers other spellings for it, as Gboard does.
        val userMove = !ours || cursorMoving
        if (userMove) {
            afterDelete = false
            val ic = currentInputConnection
            cursorWord = if (composing.isEmpty() && newSelStart == newSelEnd && ic != null) wordAtCursor(ic) else null
        } else if (afterDelete) {
            // The delete has reached the editor: some answer reads with the old text until then.
            cursorWord = if (composing.isEmpty() && newSelStart == newSelEnd) wordEndingAtCursor() else null
        }
        if (composing.isEmpty()) {
            updateAutoCaps()
            // Next words for where the cursor is now, also after our own edits: some editors
            // (Compose text fields, WebView) apply an edit after answering the reads right
            // behind it, so the strip was worked out from the text before it. After a word
            // picked at a sentence start that meant the sentence start's capitalized words
            // again ("You" after "Thanks. I"), the model's scores for it being cached.
            updateSuggestions()
        }
    }

    // ---- keyboard callbacks ----

    override fun onTaps(taps: List<KeyboardView.Tap>, sessionDone: Boolean) {
        val ic = currentInputConnection ?: return
        if (taps.isEmpty()) {
            if (sessionDone) {
                snapshot = null
                plainTapsCommitted = 0
            }
            return
        }
        markEdit()
        undoAutocorrect = null
        if (!suggestionsAllowed) {
            // Password and similar fields: plain letters, committed immediately.
            for (t in taps.drop(plainTapsCommitted)) {
                val upper = shift != SHIFT_OFF
                ic.commitText((if (upper) t.ch.uppercaseChar() else t.ch).toString(), 1)
                if (shift == SHIFT_ON) shift = SHIFT_OFF
            }
            plainTapsCommitted = if (sessionDone) 0 else taps.size
            updateKeyboardState()
            return
        }
        if (snapshot == null) {
            ic.beginBatchEdit()
            startTypingWord(ic)
            ic.endBatchEdit()
            snapshot = Snapshot(composing.toString(), ArrayList(tapX), ArrayList(tapY), shift, autoCaps, userCapitalized)
            tapsStartWord = composing.isEmpty()
        }
        val s = snapshot!!
        composing.setLength(0)
        composing.append(s.text)
        tapX.clear(); tapX.addAll(s.xs)
        tapY.clear(); tapY.addAll(s.ys)
        var userCap = s.userCap
        for ((i, t) in taps.withIndex()) {
            val wordStart = composing.isEmpty()
            val upper = s.shift == SHIFT_LOCKED || (i == 0 && s.shift == SHIFT_ON) ||
                (wordStart && s.autoCaps && s.shift == SHIFT_OFF)
            if (wordStart) userCap = i == 0 && s.shift == SHIFT_ON && !s.autoCaps
            composing.append(if (upper) t.ch.uppercaseChar() else t.ch)
            tapX.add(t.ux)
            tapY.add(t.uy)
        }
        tapGeometry = keyboard?.geometry
        fromGesture = false
        userCapitalized = userCap
        shift = if (s.shift == SHIFT_LOCKED) SHIFT_LOCKED else SHIFT_OFF
        autoCaps = false
        ic.setComposingText(composing, 1)
        if (sessionDone) {
            snapshot = null
            // On the collection screen a tapped word counts as a word too (two thumbs often
            // tap short words like "of" instead of sliding). It isn't saved: there is no swipe.
            if (tapsStartWord && collecting && CollectLog.phrase != null && CollectLog.label != null) {
                CollectLog.advance()
                collected = true
            }
        }
        updateSuggestions()
        updateKeyboardState()
    }

    /** Before the first letter of a new word: settle a swiped word and any owed space. */
    private fun startTypingWord(ic: InputConnection) {
        if (composing.isNotEmpty() && fromGesture) {
            commitWord(ic, autocorrect = false)
            ic.commitText(" ", 1)
            updateAutoCaps()
        } else if (composing.isEmpty() && phantomSpace) {
            ic.commitText(" ", 1)
            updateAutoCaps()
        } else if (composing.isEmpty()) {
            // Typing right after a word carries on that word, so suggestions and autocorrect
            // see all of it, not just the new letters.
            val word = wordBeforeCursor(ic)
            if (word != null) {
                resumeWord(ic, word, word.length)
            } else if (ic.getTextAfterCursor(1, 0)?.firstOrNull()?.let(::isWordChar) == true) {
                // Inside or at the start of a word, the composing text would be only a piece
                // of it: leave those letters as typed.
                suppressAutocorrect = true
            }
        }
        phantomSpace = false
    }

    private fun isWordChar(c: Char) = c.isLetter() || c == '\'' || c == '’'

    /**
     * The word that ends at the cursor, when the cursor is at its end (no letter follows) and
     * it can be picked back up as the word being typed; else null.
     */
    private fun wordBeforeCursor(ic: InputConnection): String? {
        if (!suggestionsAllowed || !ic.getSelectedText(0).isNullOrEmpty()) return null
        if (ic.getTextAfterCursor(1, 0)?.firstOrNull()?.let(::isWordChar) == true) return null
        val before = ic.getTextBeforeCursor(RESUME_MAX, 0) ?: return null
        var start = before.length
        while (start > 0 && isWordChar(before[start - 1])) start--
        if (start == 0 && before.length == RESUME_MAX) return null
        while (start < before.length && !before[start].isLetter()) start++ // an opening quote
        val word = before.substring(start)
        return word.takeIf { it.isNotEmpty() && Lexicon.lettersOf(it) != null }
    }

    /**
     * Makes [word], which ends at the cursor, the word being typed again, keeping its first
     * [keep] characters. Its letters count as taps on the key centers.
     */
    private fun resumeWord(ic: InputConnection, word: String, keep: Int) {
        val text = word.substring(0, keep)
        ic.deleteSurroundingText(word.length, 0)
        resetWord()
        if (text.isEmpty()) return
        composing.append(text)
        val geo = keyboard?.geometry
        if (geo != null) {
            for (c in Lexicon.lettersOf(text) ?: "") {
                tapX.add(geo.cx[c - 'a'])
                tapY.add(geo.cy[c - 'a'])
            }
            tapGeometry = geo
        }
        resumed = word
        ic.setComposingText(composing, 1)
    }

    override fun onGesture(strokes: List<Stroke>, geometry: KeyGeometry) {
        val ic = currentInputConnection ?: return
        markEdit()
        undoAutocorrect = null
        // Undo letters this session showed as taps before it turned out to be a swipe.
        snapshot?.let { s ->
            composing.setLength(0)
            composing.append(s.text)
            tapX.clear(); tapX.addAll(s.xs)
            tapY.clear(); tapY.addAll(s.ys)
            shift = s.shift
            autoCaps = s.autoCaps
            userCapitalized = s.userCap
            ic.setComposingText(composing, 1)
            if (composing.isEmpty()) ic.finishComposingText()
            snapshot = null
        }
        if (!Core.ready || !gesturesAllowed) return
        val collectPhrase = if (collecting) CollectLog.phrase else null
        val label = if (collectPhrase != null) CollectLog.label else null
        // The word being composed, if any, is committed before this one: the model reads it too.
        val context = lmResult(afterComposing = true, use = "swipe")?.priors
        val results = Core.decoder.decode(strokes, Core.touchOffsets.apply(geometry), 8, context)
        if (results.isEmpty()) {
            updateSuggestions()
            return
        }
        ic.beginBatchEdit()
        if (composing.isNotEmpty()) commitWord(ic, autocorrect = false)
        phantomSpace = false
        val before = ic.getTextBeforeCursor(2, 0)
        val spaced = !before.isNullOrEmpty() && needsSpaceAfter(before)
        if (spaced) ic.commitText(" ", 1)
        updateAutoCaps()
        val mode = caseMode()
        candidates = results.map { applyCase(it.entry.display, mode) }.distinct()
        val lm = if (Lm.state == Lm.State.READY) Lm.installed?.name else null
        if (recording) SwipeLog.gesture(strokes, geometry, keyboard?.isSplit == true, candidates, lm, context != null)
        // Every swipe on the collection screen is the next word of its phrase, right or wrong.
        collected = collectPhrase != null && label != null
        if (collectPhrase != null && label != null) {
            CollectLog.gesture(strokes, geometry, keyboard?.isSplit == true, candidates, collectPhrase, label, CollectLog.word, lm, context != null)
            CollectLog.advance()
        }
        if (prefs.wordTick) keyboard?.haptics?.wordDone()
        composing.setLength(0)
        composing.append(candidates[0])
        tapX.clear(); tapY.clear()
        touchPending = if (learnAllowed) TouchPending(strokes, geometry, candidates[0]) else null
        fromGesture = true
        swipePicked = false
        autoSpaced = spaced
        userCapitalized = false
        ic.setComposingText(composing, 1)
        ic.endBatchEdit()
        if (shift == SHIFT_ON) shift = SHIFT_OFF
        autoCaps = false
        updateSuggestions()
        updateKeyboardState()
    }

    override fun onKey(code: Int) {
        val ic = currentInputConnection ?: return
        // Shift and page keys change no text: the word at the cursor keeps its suggestions.
        if (code !in NO_EDIT_KEYS) markEdit()
        val undo = undoAutocorrect
        if (code != Codes.DELETE) undoAutocorrect = null
        when (code) {
            Codes.SHIFT -> onShift()
            Codes.DELETE -> onDelete(ic, undo)
            Codes.SPACE -> onSpace(ic)
            Codes.ENTER -> onEnter(ic)
            // In a number field ?123 on the letters goes back to the number pad.
            Codes.SYMBOLS -> keyboard?.let { kv -> kv.switchPage(pad?.takeIf { kv.page == Page.LETTERS } ?: Page.SYMBOLS) }
            Codes.SYMBOLS2 -> keyboard?.switchPage(Page.SYMBOLS2)
            Codes.LETTERS -> keyboard?.switchPage(Page.LETTERS)
            Codes.EMOJI -> showEmoji(true)
            else -> if (code > 0) onCharacter(ic, code)
        }
        if (code != Codes.SPACE) lastSpaceTime = 0
    }

    override fun onKeyLongPress(code: Int) {
        when (code) {
            Codes.SPACE -> (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            // Holding comma opens emoji, or settings when there is a dedicated emoji key.
            ','.code -> if (prefs.emojiKey) onOpenSettings() else showEmoji(true)
        }
    }

    override fun onCursorMove(steps: Int) {
        val ic = currentInputConnection ?: return
        markEdit()
        cursorMoving = true
        if (composing.isNotEmpty()) commitWord(ic, autocorrect = false)
        phantomSpace = false
        undoAutocorrect = null
        val keyCode = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(steps)) { sendDownUpKeyEvents(keyCode) }
        updateSuggestions()
    }

    private fun onShift() {
        val now = SystemClock.uptimeMillis()
        shift = when {
            shift == SHIFT_OFF && autoCaps -> { autoCaps = false; SHIFT_OFF }
            shift == SHIFT_OFF -> SHIFT_ON
            shift == SHIFT_ON && now - lastShiftTime < 400 -> SHIFT_LOCKED
            else -> SHIFT_OFF
        }
        lastShiftTime = now
        updateKeyboardState()
        if (composing.isEmpty() || swipePicked) updateSuggestions() // next words follow the shift
    }

    private fun onDelete(ic: InputConnection, undo: Undo?) {
        undoAutocorrect = null
        if (undo != null && composing.isEmpty()) {
            // Backspace right after an autocorrection takes back what set it off (the space, say)
            // and restores what was typed.
            val fixed = undo.corrected + undo.after
            if (ic.getTextBeforeCursor(fixed.length, 0)?.toString() == fixed) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(fixed.length, 0)
                composing.append(undo.typed)
                fromGesture = false
                suppressAutocorrect = true
                tapX.clear(); tapY.clear()
                ic.setComposingText(composing, 1)
                ic.endBatchEdit()
                updateSuggestions()
                return
            }
        }
        phantomSpace = false
        if (composing.isNotEmpty()) {
            if (fromGesture) {
                if (recording) SwipeLog.deleted()
                touchPending = null
                if (collected) CollectLog.back() // to be swiped again
                ic.beginBatchEdit()
                ic.setComposingText("", 1)
                ic.finishComposingText()
                val spaced = autoSpaced && ic.getTextBeforeCursor(1, 0)?.toString() == " "
                if (spaced) ic.deleteSurroundingText(1, 0)
                ic.endBatchEdit()
                composing.setLength(0) // deleted: its alternatives aren't kept
                resetWord()
                // The space comes back if another word follows, but not before punctuation.
                phantomSpace = spaced
            } else {
                composing.setLength(composing.length - 1)
                if (tapX.size > Lexicon.lettersOf(composing.toString())?.length ?: 0) {
                    tapX.removeAt(tapX.size - 1)
                    tapY.removeAt(tapY.size - 1)
                }
                if (composing.isEmpty()) {
                    if (collected) CollectLog.back()
                    ic.setComposingText("", 1)
                    ic.finishComposingText()
                    resetWord()
                } else {
                    ic.setComposingText(composing, 1)
                }
            }
        } else {
            // Backspacing into a word, or onto its end, picks it back up as the word being
            // typed, so its suggestions show.
            val word = wordBeforeCursor(ic)
            if (word != null) {
                ic.beginBatchEdit()
                resumeWord(ic, word, word.length - 1)
                ic.endBatchEdit()
            } else {
                // A space or other simple character is deleted here, so the word before it can
                // be read straight away (a key event is handled later). Emoji, combining marks
                // and selections go by key event, which deletes whole characters.
                val before = if (suggestionsAllowed) ic.getTextBeforeCursor(1, 0) else null
                if (before?.length == 1 && before[0].code < 0x300 && ic.getSelectedText(0).isNullOrEmpty()) {
                    ic.beginBatchEdit()
                    ic.deleteSurroundingText(1, 0)
                    wordBeforeCursor(ic)?.let { w -> resumeWord(ic, w, w.length) }
                    ic.endBatchEdit()
                } else {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                }
            }
        }
        // Back at the end of the word before (a swiped word deleted whole, say): offer its
        // suggestions again, so a mistake noticed one word late is still a tap to fix.
        afterDelete = composing.isEmpty()
        if (afterDelete) cursorWord = wordEndingAtCursor()
        updateSuggestions()
        if (composing.isEmpty()) updateAutoCaps()
    }

    /** The word the cursor is right at the end of, or null. */
    private fun wordEndingAtCursor(): CursorWord? =
        currentInputConnection?.let(::wordAtCursor)?.takeIf { it.after == 0 }

    private fun onSpace(ic: InputConnection) {
        val now = SystemClock.uptimeMillis()
        ic.beginBatchEdit()
        if (composing.isNotEmpty()) {
            commitWord(ic, autocorrect = true, after = " ")
            ic.commitText(" ", 1)
            lastSpaceTime = now
        } else if (phantomSpace) {
            ic.commitText(" ", 1)
            lastSpaceTime = now
        } else {
            val before = ic.getTextBeforeCursor(2, 0)
            // Not in passwords, numbers and addresses, where two spaces are two spaces.
            val sentences = suggestionsAllowed && !addressField
            if (prefs.doubleSpacePeriod && sentences && now - lastSpaceTime < 600 && before != null && before.length == 2 && before[1] == ' ' &&
                before[0].isLetterOrDigit()
            ) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                lastSpaceTime = 0
            } else {
                ic.commitText(" ", 1)
                lastSpaceTime = now
            }
        }
        ic.endBatchEdit()
        phantomSpace = false
        updateAutoCaps()
        updateSuggestions()
    }

    private fun onEnter(ic: InputConnection) {
        if (composing.isNotEmpty()) commitWord(ic, autocorrect = true, after = if (multiLine) "\n" else null)
        phantomSpace = false
        when {
            multiLine -> ic.commitText("\n", 1)
            enterAction != EditorInfo.IME_ACTION_NONE && enterAction != EditorInfo.IME_ACTION_UNSPECIFIED ->
                ic.performEditorAction(enterAction)
            else -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        updateAutoCaps()
        updateSuggestions()
    }

    private fun onCharacter(ic: InputConnection, code: Int) {
        val ch = String(Character.toChars(code))
        if (ch == "'" && composing.isNotEmpty() && !fromGesture) {
            composing.append(ch)
            ic.setComposingText(composing, 1)
            updateSuggestions()
            return
        }
        ic.beginBatchEdit()
        val punctuation = ch in ".,!?;:)"
        // A swiped or picked word is still owed its space before a digit or symbol ("hello 5"),
        // but not before punctuation that ends the word ("hello!").
        val owed = (if (composing.isNotEmpty()) fromGesture else phantomSpace) && !attachesToWord(ic, code)
        if (composing.isNotEmpty()) commitWord(ic, autocorrect = punctuation, after = ch)
        phantomSpace = false
        if (owed) ic.commitText(" ", 1)
        ic.commitText(ch, 1)
        ic.endBatchEdit()
        if (shift == SHIFT_ON) shift = SHIFT_OFF
        updateAutoCaps()
        updateSuggestions()
    }

    /**
     * Characters typed straight after a word, with no space: closing punctuation and joiners, a
     * quote that closes one opened earlier in the line, and in addresses every symbol ("name@").
     */
    private fun attachesToWord(ic: InputConnection, code: Int): Boolean = when {
        code == '"'.code -> {
            val line = ic.getTextBeforeCursor(LM_CHARS, 0)?.toString()?.substringAfterLast('\n') ?: ""
            line.count { it == '"' } % 2 == 1
        }
        addressField && !Character.isLetterOrDigit(code) -> true
        else -> Character.charCount(code) == 1 && code.toChar() in ATTACHED
    }

    /** A character chosen from a long-press popup. */
    override fun onText(text: String) {
        val ic = currentInputConnection ?: return
        markEdit()
        undoAutocorrect = null
        val cp = text.codePointAt(0)
        if (text.codePointCount(0, text.length) == 1 && Character.isLetter(cp) && suggestionsAllowed) {
            // An accented letter: part of the word being typed.
            ic.beginBatchEdit()
            startTypingWord(ic)
            if (composing.isEmpty()) {
                tapX.clear(); tapY.clear()
                userCapitalized = false
            }
            composing.append(text)
            ic.setComposingText(composing, 1)
            ic.endBatchEdit()
            if (shift == SHIFT_ON) shift = SHIFT_OFF
            autoCaps = false
            updateSuggestions()
            updateKeyboardState()
        } else if (text.codePointCount(0, text.length) == 1) {
            onKey(cp)
        } else {
            if (composing.isNotEmpty()) commitWord(ic, autocorrect = false)
            ic.commitText(text, 1)
            updateAutoCaps()
            updateSuggestions()
        }
    }

    // Sliding left from delete: the text before the cursor when it began, the cursor's absolute
    // position (-1 if the editor doesn't say), and how many characters are selected for deletion.
    private var deleteBefore: String? = null
    private var deleteBase = -1
    private var deleteCount = 0

    override fun onDeleteSelect(words: Int) {
        val ic = currentInputConnection ?: return
        markEdit()
        if (deleteBefore == null) {
            if (composing.isNotEmpty()) {
                ic.finishComposingText()
                resetWord()
            }
            phantomSpace = false
            undoAutocorrect = null
            deleteBefore = ic.getTextBeforeCursor(2000, 0)?.toString() ?: ""
            val et = ic.getExtractedText(ExtractedTextRequest(), 0)
            deleteBase = if (et != null && et.selectionStart >= 0) et.startOffset + maxOf(et.selectionStart, et.selectionEnd) else -1
        }
        val before = deleteBefore ?: return
        var i = before.length
        repeat(words) {
            while (i > 0 && before[i - 1].isWhitespace()) i--
            while (i > 0 && !before[i - 1].isWhitespace()) i--
        }
        deleteCount = before.length - i
        if (deleteBase >= 0) ic.setSelection(deleteBase - deleteCount, deleteBase)
    }

    override fun onDeleteSelectEnd() {
        val ic = currentInputConnection ?: return
        markEdit()
        if (deleteBefore != null && deleteCount > 0) {
            ic.beginBatchEdit()
            if (deleteBase >= 0) ic.setSelection(deleteBase, deleteBase)
            ic.deleteSurroundingText(deleteCount, 0)
            ic.endBatchEdit()
        }
        deleteBefore = null
        deleteBase = -1
        deleteCount = 0
        updateAutoCaps()
        updateSuggestions()
    }

    // ---- emoji ----

    private fun showEmoji(show: Boolean) {
        val kv = keyboard ?: return
        val st = strip ?: return
        val ep = emoji ?: return
        if (show) {
            kv.cancelSession()
            // Full size even when the letters are in one row: a one-row-high emoji grid is too small.
            ep.layoutParams = ep.layoutParams.apply { height = kv.fullHeight(kv.width) + st.height }
            ep.open()
        }
        ep.visibility = if (show) View.VISIBLE else View.GONE
        kv.visibility = if (show) View.GONE else View.VISIBLE
        st.visibility = if (show) View.GONE else View.VISIBLE
        updateChips()
    }

    override fun onEmoji(text: String) {
        val ic = currentInputConnection ?: return
        markEdit()
        undoAutocorrect = null
        ic.beginBatchEdit()
        if (composing.isNotEmpty() && !fromGesture) commitWord(ic, autocorrect = true)
        startTypingWord(ic) // settles a swiped word and any owed space
        ic.commitText(text, 1)
        ic.endBatchEdit()
        updateAutoCaps()
        updateSuggestions()
    }

    override fun onEmojiKey(code: Int) {
        if (code == Codes.LETTERS) {
            keyboard?.page = Page.LETTERS
            showEmoji(false)
        } else {
            onKey(code)
        }
    }

    // ---- suggestions ----

    override fun onSuggestionPicked(word: String) {
        if (lmWaiting != null) return // the strip still shows words for before the last change
        val ic = currentInputConnection ?: return
        val atCursor = cursorWord
        val deletedBack = afterDelete
        markEdit()
        undoAutocorrect = null
        if (atCursor != null && composing.isEmpty()) {
            replaceCursorWord(ic, atCursor, word, deletedBack)
        } else if (composing.isEmpty() || swipePicked) {
            pickNextWord(ic, word)
        } else if (fromGesture) {
            if (recording) SwipeLog.picked(word)
            touchPending?.word = word
            composing.setLength(0)
            composing.append(word)
            ic.setComposingText(composing, 1)
            swipePicked = true
            if (learnAllowed && prefs.learn) Core.learn(word, typed = false, userCapitalized = false)
            updateSuggestions()
        } else {
            val capitalVote = userCapitalized && midSentence(ic)
            resumed?.let { if (it != word) Core.endProbation(it) }
            if (resumed == composing.toString()) keepAlternatives(from = composing.toString(), to = word)
            ic.commitText(word, 1)
            if (recording) SwipeLog.typed(word)
            if (learnAllowed && prefs.learn) {
                Core.learn(word, typed = word == composing.toString(), capitalVote)
                learnPair(ic, word)
            }
            resetWord()
            phantomSpace = true
            updateAutoCaps()
            updateSuggestions()
        }
    }

    /** A next-word suggestion was picked: it goes after the word before it, with a space between. */
    private fun pickNextWord(ic: InputConnection, word: String) {
        ic.beginBatchEdit()
        if (composing.isNotEmpty()) {
            commitWord(ic, autocorrect = false) // the swiped word, as picked
            ic.commitText(" ", 1)
        } else if (phantomSpace) {
            ic.commitText(" ", 1)
        }
        ic.commitText(word, 1)
        ic.endBatchEdit()
        if (recording) SwipeLog.typed(word)
        if (learnAllowed && prefs.learn) {
            Core.learn(word, typed = false, userCapitalized = false)
            learnPair(ic, word)
        }
        phantomSpace = true
        if (shift == SHIFT_ON) shift = SHIFT_OFF
        updateAutoCaps()
        updateSuggestions()
    }

    /**
     * A suggestion for the word at the cursor ([cursorWord]) was picked: it replaces the whole
     * word, wherever the cursor is in it, and the cursor goes to its end. Nothing else changes:
     * no space is added, the text around it stays as it was. But after backspacing onto the word
     * at the end of the text ([deletedBack]), the next word typed is owed a space, as after any pick.
     */
    private fun replaceCursorWord(ic: InputConnection, at: CursorWord, word: String, deletedBack: Boolean) {
        // The text may have changed since the strip was filled.
        if (wordAtCursor(ic) != at) {
            updateSuggestions()
            return
        }
        if (word != at.word) {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(at.before, at.after)
            ic.commitText(word, 1)
            ic.endBatchEdit()
            if (recording) SwipeLog.typed(word)
            if (learnAllowed && prefs.learn) Core.learn(word, typed = false, userCapitalized = false)
            Core.endProbation(at.word)
            cursorWordShown = null // the word was learned
            keepAlternatives(from = at.word, to = word)
        }
        phantomSpace = deletedBack && ic.getTextAfterCursor(1, 0).isNullOrEmpty()
        if (shift == SHIFT_ON) shift = SHIFT_OFF
        updateAutoCaps()
        updateSuggestions()
    }

    override fun onSuggestionLongPress(word: String) {
        if (!Core.ready) return
        Core.block(word)
        Toast.makeText(this, "Won't suggest “$word” again", Toast.LENGTH_SHORT).show()
        swipedAlternatives.replaceAll { _, list -> list - word }
        cursorWordShown = null
        if (fromGesture) candidates = candidates.filter { it != word }
        updateSuggestions()
    }

    override fun onSuggestionFlickedUp(word: String) {
        val forgot = Core.forget(word) ?: return
        keyboard?.haptics?.keyDown(SystemClock.uptimeMillis())
        val message = when (forgot) {
            Core.Forgot.CAPITAL -> {
                val plain = Core.lexicon.find(word)?.display ?: word.lowercase()
                if (fromGesture) {
                    candidates = candidates.map { if (it == word) plain else it }.distinct()
                    // The swiped word itself, as the bar now offers it.
                    if (composing.toString() == word) currentInputConnection?.let { ic ->
                        composing.setLength(0)
                        composing.append(plain)
                        ic.setComposingText(composing, 1)
                    }
                }
                swipedAlternatives.replaceAll { _, list -> list.map { if (it == word) plain else it }.distinct() }
                "“$word” is “$plain” again"
            }
            Core.Forgot.WORD -> "Forgot “$word”"
            Core.Forgot.SUGGESTION -> "Won't suggest “$word” again"
        }
        if (forgot != Core.Forgot.CAPITAL) {
            if (fromGesture) candidates = candidates.filter { it != word }
            swipedAlternatives.replaceAll { _, list -> list - word }
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        cursorWordShown = null
        updateSuggestions()
    }

    /** Letters in one row, or back to all rows. Saved, so it stays that way. */
    override fun onToggleCompact() {
        keyboard?.haptics?.keyDown(SystemClock.uptimeMillis())
        prefs.sp.edit().putBoolean(Prefs.ONE_ROW, !prefs.oneRow).apply() // applied in onSharedPreferenceChanged
    }

    override fun onOpenSettings() {
        startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---- autofill ----

    /** The system asks what chips to have the password manager's suggestions drawn as. */
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        val info = currentInputEditorInfo ?: return null // may come before onStartInputView read it
        return AutofillChips.request(this, KeyboardTheme.from(this, privacyOf(info)), uiExtras)
    }

    /** Comes for a new field, and again as what is typed narrows them down; empty: none (any more). */
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        // Pinned ones (the password manager's own button) go last.
        val offered = response.inlineSuggestions.sortedBy { it.info.isPinned }
        if (offered.isEmpty()) {
            showChips(emptyList())
            return true
        }
        val asked = ++chipsAsked
        val views = arrayOfNulls<View>(offered.size)
        var left = offered.size
        val size = Size(ViewGroup.LayoutParams.WRAP_CONTENT, AutofillChips.heightPx(this))
        for ((i, s) in offered.withIndex()) {
            s.inflate(this, size, mainExecutor) { view ->
                views[i] = view // null if it couldn't be drawn
                if (--left == 0 && asked == chipsAsked) showChips(views.filterNotNull())
            }
        }
        return true
    }

    internal fun showChips(views: List<View>) {
        chipsAsked++
        chips?.setChips(views)
        updateChips()
    }

    /** Chips cover the words until something is typed, then only while there are no words. */
    private fun updateChips() {
        val ch = chips ?: return
        val st = strip ?: return
        val show = !ch.isEmpty && st.visibility == View.VISIBLE && !(fieldEdited && st.hasWords)
        st.covered = show
        ch.visibility = if (show) View.VISIBLE else View.GONE
        (ch.parent as? KeyboardFrame)?.placeChips()
    }

    // ---- clipboard ----

    /**
     * Notes whether there is text in the clipboard and since when. Only its description is read:
     * the text itself isn't touched until the paste button is tapped ([onPaste]).
     */
    private fun readClip() {
        val clip = try {
            clipboard.primaryClipDescription
        } catch (e: Exception) {
            null
        }
        clipTime = if (clip?.hasMimeType("text/*") == true) clip.timestamp else 0
    }

    /** Shows the paste button for a while after something was copied, between words. */
    private fun updatePaste() {
        mainHandler.removeCallbacks(pasteExpired)
        val left = clipTime + PASTE_MS - System.currentTimeMillis()
        val offer = clipTime != 0L && clipTime != clipDone && left in 1..PASTE_MS && !collecting
        strip?.paste = offer && (composing.isEmpty() || swipePicked)
        if (offer) mainHandler.postDelayed(pasteExpired, left)
    }

    override fun onPaste() {
        val ic = currentInputConnection ?: return
        markEdit()
        undoAutocorrect = null
        clipDone = clipTime
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
        val owed = composing.isNotEmpty() || phantomSpace
        ic.beginBatchEdit()
        if (composing.isNotEmpty()) commitWord(ic, autocorrect = false)
        phantomSpace = false
        if (text.isNullOrEmpty()) {
            ic.endBatchEdit()
            ic.performContextMenuAction(android.R.id.paste) // the app may make something of it
        } else {
            if (owed && !text[0].isWhitespace()) ic.commitText(" ", 1)
            ic.commitText(text, 1)
            ic.endBatchEdit()
        }
        updateAutoCaps()
        updateSuggestions()
    }

    override fun onPasteDismissed() {
        clipDone = clipTime
        updatePaste()
    }

    private fun updateSuggestions() {
        val st = strip ?: return
        updatePaste()
        if (!suggestionsAllowed || !Core.ready) {
            stopLmWait()
            st.setSuggestions(emptyList())
            return
        }
        cursorWord?.takeIf { composing.isEmpty() }?.let { at ->
            stopLmWait()
            st.setSuggestions(cursorWordSuggestions(at.word), boldBest = false)
            return
        }
        if (composing.isEmpty() || swipePicked) {
            if (waitForLm(afterComposing = true)) return
            st.setSuggestions(nextWords(), boldBest = false)
            return
        }
        if (fromGesture) {
            stopLmWait()
            // Only the alternatives: the swiped word is already in the text.
            val cur = composing.toString()
            st.setSuggestions(candidates.filter { it != cur }, boldBest = false)
            lmResult(afterComposing = true) // have the next word's scores ready
            return
        }
        val typed = composing.toString()
        // Back on a swiped word, nothing changed: what else the swipe could have been.
        val swiped = if (typed == resumed) alternativesTo(typed) else emptyList()
        if (swiped.isNotEmpty()) {
            stopLmWait()
            st.setSuggestions(swiped, boldBest = false)
            return
        }
        if (waitForLm(afterComposing = false)) return
        val context = lmResult(afterComposing = false)?.priors
        val out = LinkedHashSet<String>()
        val correction = autocorrection(typed, context)
        if (correction != null) out.add(correction)
        out.add(typed)
        val letters = Lexicon.lettersOf(typed)
        if (letters != null) {
            // Fixes for what is typed and longer words it may become, the likeliest first.
            val others = ArrayList<Pair<String, Float>>()
            val geo = tapGeometry
            val tapped = geo != null && tapX.size == letters.length && geo === keyboard?.geometry
            if (tapped) for (f in Core.typoFixer.fixes(letters, tapX.toFloatArray(), tapY.toFloatArray(), geo, 4, context)) {
                others.add(f.entry.display to f.score)
            }
            val unknown = if (tapped) Core.typoFixer.unknownPrior(letters.length, geo) else 0f
            for (e in Core.lexicon.completions(letters, 4, context = context)) {
                others.add(e.display to Core.lexicon.prior(e.index, context) - unknown)
            }
            others.sortByDescending { it.second }
            for ((w, _) in others) out.add(matchCase(w, typed))
        }
        st.setSuggestions(out.toList())
    }

    /**
     * Words likely to come next: after the picked swiped word, or at the cursor. With the
     * language model, from everything before the cursor, also at the start of a sentence (and
     * of the field, if the model knows how messages start). Without it, from the word before
     * the cursor when a space follows it (or is owed), so none at a sentence start. None in the
     * middle of a word, or in fields that want no corrections (addresses, codes).
     */
    private fun nextWords(): List<String> {
        if (!autocorrectAllowed || collecting || !prefs.nextWords) return emptyList()
        val ic = currentInputConnection ?: return emptyList()
        val prev = if (composing.isNotEmpty()) {
            composing.toString()
        } else {
            if (!ic.getSelectedText(0).isNullOrEmpty()) return emptyList()
            if (ic.getTextAfterCursor(1, 0)?.firstOrNull()?.let(::isWordChar) == true) return emptyList()
            previousWord(ic, skip = 0, spaced = !phantomSpace)
        }
        val model = lmResult(afterComposing = true)?.probs
        if (prev == null) {
            if (model == null) return emptyList()
            // Right after a word with no space, the word may go on.
            if (!phantomSpace && ic.getTextBeforeCursor(1, 0)?.firstOrNull()?.let(::isWordChar) == true) return emptyList()
        }
        val mode = caseMode()
        return Core.nextWords.predict(prev, NEXT_WORDS, model).map { applyCase(it.display, mode) }.distinct()
    }

    /**
     * Other spellings for [word], which the cursor is in: the word itself first when the
     * dictionary knows it, then words a slip or two away ([Core.respeller]), then longer words it
     * starts. In the word's own case pattern. Kept for the last word, as the space bar moves the
     * cursor letter by letter through it.
     */
    private fun cursorWordSuggestions(word: String): List<String> {
        // A swiped word offers what else the swipe could have been, as it did right after it.
        alternativesTo(word).takeIf { it.isNotEmpty() }?.let { return it }
        cursorWordShown?.let { (w, list) -> if (w == word) return list }
        val out = LinkedHashSet<String>()
        Core.lexicon.find(word)?.takeIf { !it.blocked }?.let { e ->
            out.add(word)
            out.add(matchCase(e.display, word)) // "iphone": "iPhone"
        }
        for (r in Core.respeller.suggest(word, NEXT_WORDS)) out.add(matchCase(r.entry.display, word))
        Lexicon.lettersOf(word)?.let { letters ->
            for (e in Core.lexicon.completions(letters, 3)) if (e.letters != letters) out.add(matchCase(e.display, word))
        }
        val list = out.take(NEXT_WORDS)
        cursorWordShown = word to list
        return list
    }

    /** What else the swipe that gave [word] could have been; empty if it wasn't swiped lately. */
    private fun alternativesTo(word: String): List<String> = swipedAlternatives[word]?.filter { it != word }.orEmpty()

    private fun rememberAlternatives(word: String, list: List<String>) {
        swipedAlternatives.remove(word) // to the newest end
        swipedAlternatives[word] = list
        if (swipedAlternatives.size > SWIPED_KEPT) swipedAlternatives.remove(swipedAlternatives.keys.first())
    }

    /** [from] was swapped for [to]: [to] offers the same alternatives, [from] among them. */
    private fun keepAlternatives(from: String, to: String) {
        swipedAlternatives[from]?.let { rememberAlternatives(to, (listOf(from) + it).distinct()) }
    }

    /**
     * The word the cursor is in, at the start of, or at the end of, with how many of its
     * characters are before and after the cursor; null when the cursor isn't on a word, or in a
     * field without corrections. A word joined to digits or symbols ("abc123", "@name") is no word
     * here: changing a part of it would break it.
     */
    private fun wordAtCursor(ic: InputConnection): CursorWord? {
        // Fields without corrections (addresses, say) still show a swipe's alternatives.
        if (!suggestionsAllowed || (!autocorrectAllowed && swipedAlternatives.isEmpty()) || collecting || !Core.ready) return null
        if (!ic.getSelectedText(0).isNullOrEmpty()) return null
        val before = ic.getTextBeforeCursor(RESUME_MAX + 1, 0) ?: return null
        val after = ic.getTextAfterCursor(RESUME_MAX + 1, 0) ?: return null
        var a = before.length
        while (a > 0 && isWordChar(before[a - 1])) a--
        if (a == 0 && before.length > RESUME_MAX) return null // may be longer than what was read
        var b = 0
        while (b < after.length && isWordChar(after[b])) b++
        if (b == after.length && after.length > RESUME_MAX) return null
        if (a > 0 && joinsWord(before[a - 1])) return null
        if (b < after.length && joinsWord(after[b])) return null
        val s = before.substring(a) + after.substring(0, b)
        val cursor = before.length - a
        // Quotes around it aren't part of it.
        var start = 0
        while (start < s.length && !s[start].isLetter()) start++
        var end = s.length
        while (end > start && !s[end - 1].isLetter()) end--
        if (start >= end || cursor < start || cursor > end) return null
        val word = s.substring(start, end)
        if (Lexicon.lettersOf(word) == null) return null
        if (!autocorrectAllowed && word !in swipedAlternatives) return null
        return CursorWord(word, cursor - start, end - cursor)
    }

    private fun joinsWord(c: Char) = c.isLetterOrDigit() || c in "_@#"

    /** [word], with [before] of its characters before the cursor and [after] after it. */
    private data class CursorWord(val word: String, val before: Int, val after: Int)

    // ---- language model ----

    /**
     * The text before the word slot being typed or about to be, and whether a space comes
     * between, as the language model reads it; null where it doesn't run. [afterComposing]: the
     * composing word is finished (swiped, picked, or about to be committed) and comes before
     * the slot; otherwise the slot is the composing word itself.
     */
    private fun lmSlot(afterComposing: Boolean): Pair<String, Boolean>? {
        if (!suggestionsAllowed || !autocorrectAllowed || Lm.state != Lm.State.READY) return null
        val ic = currentInputConnection ?: return null
        var text = ic.getTextBeforeCursor(LM_CHARS, 0)?.toString() ?: return null
        val whole = text.length < LM_CHARS
        val cut = if (!afterComposing && composing.isNotEmpty() && text.endsWith(composing)) composing.length else 0
        text = text.substring(0, text.length - cut)
        if (!whole) {
            // Start at a fixed place in the field that moves on in steps, so the start stays
            // put while typing and the model can keep what it already read.
            val end = cursorOffset(ic).let { if (it >= 0) it - cut else -1 }
            var from = if (end >= 0) (end - LM_KEEP) / LM_STEP * LM_STEP - (end - text.length) else text.length - LM_KEEP
            from = from.coerceIn(0, text.length)
            val space = text.indexOf(' ', from)
            text = if (space >= 0) text.substring(space + 1) else text.substring(from)
        }
        val owed = afterComposing && composing.isNotEmpty() || phantomSpace
        if (text.isEmpty() && whole && !Lm.startsText) return null
        return when {
            text.endsWith(" ") -> text.dropLast(1) to true
            owed && text.isNotEmpty() -> text to true
            text.isEmpty() || text.last() == '\n' || text.last() in "([{\"“‘'" -> text to false
            else -> text to true
        }
    }

    /**
     * The language model's scores for the slot (see [lmSlot]) if they are ready. Otherwise they
     * are asked for, and the suggestions are shown again when they arrive. [use]: what needs them
     * now, logged with whether they were ready (see [Lm.debug]).
     */
    private fun lmResult(afterComposing: Boolean, use: String? = null): Lm.Result? {
        val (text, spaced) = lmSlot(afterComposing) ?: return null
        val key = Lm.key(text, spaced)
        val cached = Lm.cached(key)
        if (use != null && Lm.debug) Log.d(Lm.TAG, "lm: $use, scores ${if (cached != null) "ready" else "not ready"}")
        cached?.let { return it }
        Lm.request(text, spaced) {
            val now = lmSlot(afterComposing) ?: return@request
            if (Lm.key(now.first, now.second) == key) updateSuggestions()
        }
        return null
    }

    /**
     * Whether the strip should keep what it shows until the language model has scored the slot
     * (see [lmSlot]): showing words without the model and then with it made them flash. Asks for
     * the scores; [updateSuggestions] runs again when they arrive, or after [LM_WAIT_MS].
     */
    private fun waitForLm(afterComposing: Boolean): Boolean {
        val slot = lmSlot(afterComposing)
        val key = slot?.let { Lm.key(it.first, it.second) }
        if (key == null || key == lmGaveUp || Lm.cached(key) != null) {
            stopLmWait()
            return false
        }
        lmResult(afterComposing)
        if (key != lmWaiting) {
            lmWaiting = key
            mainHandler.removeCallbacks(lmGiveUp)
            mainHandler.postDelayed(lmGiveUp, LM_WAIT_MS)
        }
        return true
    }

    private fun stopLmWait() {
        lmWaiting = null
        mainHandler.removeCallbacks(lmGiveUp)
    }

    /**
     * The word that ends [skip] characters before the cursor, followed by one space when
     * [spaced]; null if anything else is there (punctuation, a line break, nothing).
     */
    private fun previousWord(ic: InputConnection, skip: Int, spaced: Boolean): String? {
        val want = skip + (if (spaced) 1 else 0) + RESUME_MAX + 1
        val before = ic.getTextBeforeCursor(want, 0) ?: return null
        var end = before.length - skip
        if (spaced) {
            if (end < 1 || before[end - 1] != ' ') return null
            end--
        }
        if (end <= 0) return null
        var start = end
        while (start > 0 && isWordChar(before[start - 1])) start--
        if (start == 0 && before.length == want) return null // may be longer than what was read
        while (start < end && !before[start].isLetter()) start++ // an opening quote
        val word = before.substring(start, end)
        return word.takeIf { it.isNotEmpty() && Lexicon.lettersOf(it) != null }
    }

    /** Learns that [word], just committed, followed the word before it. */
    private fun learnPair(ic: InputConnection, word: String) {
        previousWord(ic, skip = word.length, spaced = true)?.let { Core.learnPair(it, word) }
    }

    /** A better word for what was tapped, or null to keep it as typed. [context]: see [lmResult]. */
    private fun autocorrection(typed: String, context: FloatArray? = lmResult(afterComposing = false)?.priors): String? {
        if (!autocorrectAllowed || !prefs.autocorrect || suppressAutocorrect || !Core.ready) return null
        if (resumed?.startsWith(typed) == true) return null // picked back up, nothing added
        if (Core.onProbation(typed)) return null
        if (prefs.autoCaps && typed == typed.lowercase()) Core.capitalizedForm(typed)?.let { return it }
        val letters = Lexicon.lettersOf(typed) ?: return null
        if (letters.length < 2 || tapX.size != letters.length) return null
        val geo = tapGeometry ?: return null
        if (geo !== keyboard?.geometry) return null
        val known = Core.realWord(typed)
        // On one row a tap easily lands on the next letter, which can spell another real word,
        // so a known word is replaced too, but only by a clearly better one.
        val oneRow = geo.rowY != null
        if (known != null && !oneRow) return null
        // Letters that spell a word exactly once apostrophes are added ("im" -> "I'm", "dont" -> "don't").
        var exact: Lexicon.Entry? = null
        if (known == null) for (i in Core.lexicon.withLetterCount(letters.length)) {
            val e = Core.lexicon[i]
            if (e.letters == letters && !e.blocked &&
                (exact == null || Core.lexicon.prior(i, context) > Core.lexicon.prior(exact.index, context))
            ) exact = e
        }
        exact?.let { e ->
            val fixed = matchCase(e.display, typed)
            return if (fixed == typed) null else fixed
        }
        val xs = tapX.toFloatArray()
        val ys = tapY.toFloatArray()
        val best = if (known == null) {
            Core.typoFixer.fixes(letters, xs, ys, geo, 1, context).firstOrNull()?.takeIf { it.score > 0 }?.entry
        } else {
            Core.corrector.correct(xs, ys, geo, 1, context).firstOrNull()?.takeIf {
                it.entry !== known && it.spatialCost <= 0.5f * letters.length + 0.6f &&
                    it.score - Core.corrector.score(known, xs, ys, geo, context) >= ONE_ROW_MARGIN
            }?.entry
        } ?: return null
        val fixed = matchCase(best.display, typed)
        return if (fixed == typed) null else fixed
    }

    // ---- helpers ----

    /**
     * Commits the composing word (optionally autocorrected) and returns what was committed.
     * [after]: what the caller puts right behind it, if delete can take an autocorrection back.
     */
    private fun commitWord(ic: InputConnection, autocorrect: Boolean, after: String? = null): String {
        val typed = composing.toString()
        val word = (if (autocorrect && !fromGesture) autocorrection(typed, lmResult(afterComposing = false, use = "autocorrect")?.priors) else null) ?: typed
        val capitalVote = userCapitalized && word == typed && midSentence(ic)
        ic.commitText(word, 1)
        if (word != typed) flashCorrection(ic, typed, word)
        if (word != typed && after != null) undoAutocorrect = Undo(typed, word, after)
        resumed?.let { if (it != word) Core.endProbation(it) }
        if (recording && !fromGesture) SwipeLog.typed(word)
        if (fromGesture) settleTouch(word)
        if (learnAllowed && prefs.learn && resumed?.startsWith(word) != true) {
            Core.learn(word, typed = !fromGesture && word == typed, userCapitalized = capitalVote)
            learnPair(ic, word)
        }
        resetWord()
        return word
    }

    /**
     * Whether the word being typed follows other words of its sentence, going by the editor's own
     * text rather than [autoCaps]: shift at a sentence start that auto-capitals missed (a field
     * without them, or an editor whose text lagged behind) is no wish for a capital mid-sentence.
     */
    private fun midSentence(ic: InputConnection): Boolean {
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: return false
        // The word itself, however much of it the editor shows yet.
        val text = before.trimEnd { it.isLetterOrDigit() || it == '\'' || it == '’' }
        val trimmed = text.trimEnd()
        if ('\n' in text.substring(trimmed.length)) return false
        val last = trimmed.trimEnd { it in "\"'“‘([{" }.lastOrNull() ?: return false
        return last !in ".?!…"
    }

    /**
     * Tells the editor that [word], just committed, replaced [typed]. EditText then flashes it
     * with its highlight color, fading out (as with Gboard). Other editors may show nothing.
     */
    private fun flashCorrection(ic: InputConnection, typed: String, word: String) {
        val end = cursorOffset(ic)
        if (end >= word.length) ic.commitCorrection(CorrectionInfo(end - word.length, typed, word))
    }

    /** Where the cursor is in the field, or -1 if the editor doesn't say. */
    private fun cursorOffset(ic: InputConnection): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val st = ic.getSurroundingText(0, 0, 0) ?: return -1
            return if (st.offset >= 0) st.offset + st.selectionEnd else -1
        }
        val et = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return -1
        return if (et.selectionEnd >= 0) et.startOffset + et.selectionEnd else -1
    }

    /** Swipes are recorded only when the user turned it on, and never in private fields. */
    private val recording: Boolean get() = learnAllowed && prefs.recordSwipes

    /** The last swiped word, until it is kept (learned from, [settleTouch]) or deleted. */
    private class TouchPending(val strokes: List<Stroke>, val geometry: KeyGeometry, var word: String)

    private var touchPending: TouchPending? = null

    /**
     * The swiped word was committed as [word]: if that is the word the swipe gave or the one
     * picked for it, the swipe shows where the thumbs land ([TouchOffsets]).
     */
    private fun settleTouch(word: String) {
        val p = touchPending ?: return
        touchPending = null
        if (word.equals(p.word, ignoreCase = true)) Core.touchOffsets.learn(p.strokes, p.geometry, word)
    }

    private fun resetWord() {
        if (fromGesture && composing.isNotEmpty()) rememberAlternatives(composing.toString(), candidates)
        composing.setLength(0)
        tapX.clear()
        tapY.clear()
        tapGeometry = null
        fromGesture = false
        swipePicked = false
        autoSpaced = false
        candidates = emptyList()
        userCapitalized = false
        suppressAutocorrect = false
        resumed = null
        collected = false
        snapshot = null
    }

    private fun markEdit() {
        lastEditTime = SystemClock.uptimeMillis()
        fieldEdited = true
        cursorWord = null
        cursorMoving = false
        afterDelete = false
    }

    private fun updateAutoCaps() {
        val ic = currentInputConnection
        val info = currentInputEditorInfo
        autoCaps = prefs.autoCaps && shift == SHIFT_OFF && composing.isEmpty() && ic != null && info != null &&
            info.inputType != InputType.TYPE_NULL && ic.getCursorCapsMode(info.inputType) != 0
        updateKeyboardState()
    }

    private fun updateKeyboardState() {
        keyboard?.shiftState = shift
        keyboard?.autoCaps = autoCaps
    }

    private fun caseMode(): Int = when {
        shift == SHIFT_LOCKED -> CASE_ALL
        shift == SHIFT_ON || autoCaps -> CASE_FIRST
        else -> CASE_NONE
    }

    /** Whether a swiped word gets a space before it after [before], the last two characters there. */
    private fun needsSpaceAfter(before: CharSequence): Boolean {
        val c = before[before.length - 1]
        return when {
            c.isWhitespace() -> false
            addressField -> c.isLetterOrDigit() // "name.", "name@": the next word joins on
            // A straight quote right after a word closes it; after a space it opens the next.
            c == '"' || c == '\'' -> before.length > 1 && !before[0].isWhitespace() && before[0] !in OPENING
            else -> c !in OPENING
        }
    }

    private fun applyCase(word: String, mode: Int): String = when (mode) {
        CASE_ALL -> word.uppercase()
        CASE_FIRST -> capitalize(word)
        else -> word
    }

    /** Gives [word] the capitalization pattern of what the user typed. */
    private fun matchCase(word: String, typed: String): String = when {
        typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> word.uppercase()
        typed.firstOrNull()?.isUpperCase() == true -> capitalize(word)
        else -> word
    }

    /** First letter capitalized, except in words with their own inner capitals ("iPhone", "eBay"). */
    private fun capitalize(word: String): String =
        if (word.drop(1).any { it.isUpperCase() }) word else word.replaceFirstChar { it.uppercaseChar() }

    companion object {
        const val SHIFT_OFF = 0
        const val SHIFT_ON = 1
        const val SHIFT_LOCKED = 2
        private const val CASE_NONE = 0
        private const val CASE_FIRST = 1
        private const val CASE_ALL = 2

        /** How many swiped words keep their alternatives. */
        private const val SWIPED_KEPT = 32

        /** Longest word picked back up from the text. */
        private const val RESUME_MAX = 48

        /** Keys that change no text (see [onKey]). */
        private val NO_EDIT_KEYS = setOf(Codes.SHIFT, Codes.SYMBOLS, Codes.SYMBOLS2, Codes.LETTERS, Codes.EMOJI)

        /** Next-word suggestions shown (the strip has up to five slots). */
        private const val NEXT_WORDS = 5

        /**
         * Text before the cursor the language model reads: the whole field up to [LM_CHARS],
         * else from a point [LM_KEEP] to [LM_KEEP] + [LM_STEP] characters back that moves on in
         * steps of [LM_STEP], so the model keeps what it read for a while.
         */
        private const val LM_CHARS = 400
        private const val LM_KEEP = 256
        private const val LM_STEP = 128

        /** Longest the strip waits for the language model before showing words without it. */
        private const val LM_WAIT_MS = 300L

        /** How long after copying something the bar offers to paste it. */
        internal const val PASTE_MS = 3 * 60_000L

        /** Typed right after a word without the space it would otherwise get. */
        private const val ATTACHED = ".,!?;:)]}>%'’”…-–—_/\\"

        /** A swiped word goes straight after these, with no space. */
        private const val OPENING = "([{“‘/@#-_—"

        /**
         * On one row, how much better (log-probability) a correction must score than the tapped
         * word when that is a real word too. Measured on simulated taps with
         * [io.github.theepicflyer.butterfly.decoder.TapCorrector.rowSigma] 0.3: sloppy taps of
         * common words came out right 96.5% of the time (93.5% when real words are never
         * replaced), and careful taps of rarer words survived 97% of the time (99%). Margin 1
         * fixed no more and lost more rare words; 3 fixed fewer.
         */
        private const val ONE_ROW_MARGIN = 2f
    }
}

/**
 * The input view: [content] (strip, keys, emoji) at the bottom of a window that stays as tall as
 * the letters with all their rows. The space above one-row letters is transparent and left out
 * of the insets. Switching rows then animates without resizing the window: resizing it every
 * frame stuttered on the phone.
 */
private class KeyboardFrame(
    context: Context,
    private val kv: KeyboardView,
    private val strip: SuggestionStrip,
    private val chips: AutofillChips,
    private val content: View,
) : FrameLayout(context) {
    init {
        clipChildren = false // key popups can reach above the strip
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        addView(chips, LayoutParams(0, 0)) // see placeChips
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        placeChips()
    }

    /** Puts [chips] over the strip's room for words. */
    fun placeChips() {
        if (chips.visibility != VISIBLE || strip.height == 0) return
        val (from, to) = strip.room()
        val x = content.left + strip.left
        val y = content.top + strip.top
        val w = (to - from).toInt()
        chips.gap = strip.gap?.takeIf { it.first > from && it.second < to }
            ?.let { (it.first - from).toInt() to (it.second - from).toInt() }
        chips.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(strip.height, MeasureSpec.EXACTLY),
        )
        chips.layout(x + from.toInt(), y, x + from.toInt() + w, y + strip.height)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val spare = if (kv.visibility == VISIBLE) kv.spareHeight() else 0
        if (spare > 0) setMeasuredDimension(measuredWidth, resolveSize(measuredHeight + spare, heightMeasureSpec))
    }
}
