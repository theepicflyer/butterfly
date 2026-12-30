package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.theepicflyer.butterfly.decoder.GestureDecoder
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Lexicon
import io.github.theepicflyer.butterfly.decoder.NextWords
import io.github.theepicflyer.butterfly.decoder.Respeller
import io.github.theepicflyer.butterfly.decoder.TapCorrector
import io.github.theepicflyer.butterfly.decoder.TouchOffsets
import io.github.theepicflyer.butterfly.decoder.TypoFixer
import java.io.File
import java.util.concurrent.Executors

/** User preferences. */
class Prefs(context: Context) {
    val sp: SharedPreferences = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    val layoutMode: String get() = sp.getString(LAYOUT_MODE, "auto") ?: "auto"
    val splitWidth: Int get() = sp.getInt(SPLIT_WIDTH, 34)
    /** dp between each split half and the side of the screen. */
    val splitEdge: Int get() = sp.getInt(SPLIT_EDGE, 20)
    val keyHeight: Int get() = sp.getInt(KEY_HEIGHT, 54)
    val graceMs: Int get() = sp.getInt(GRACE_MS, 90)
    /** 0 off, 1 light, 2 medium, 3 strong. Older versions stored an on/off switch. */
    val vibration: Int get() = sp.getInt(VIBRATION, if (sp.getBoolean(VIBRATE, true)) 2 else 0)
    val wordTick: Boolean get() = sp.getBoolean(WORD_TICK, true)
    /** Feel a moving swipe (keys passing, corners, turns). */
    val swipeFeel: Boolean get() = sp.getBoolean(SWIPE_FEEL, true)
    val recordSwipes: Boolean get() = sp.getBoolean(RECORD_SWIPES, false)
    val trails: Boolean get() = sp.getBoolean(TRAILS, true)
    val autocorrect: Boolean get() = sp.getBoolean(AUTOCORRECT, true)
    val blockOffensive: Boolean get() = sp.getBoolean(BLOCK_OFFENSIVE, true)
    val learn: Boolean get() = sp.getBoolean(LEARN, true)
    val autoCaps: Boolean get() = sp.getBoolean(AUTO_CAPS, true)
    /** Suggest the next word after a word is finished. */
    val nextWords: Boolean get() = sp.getBoolean(NEXT_WORDS, true)
    val doubleSpacePeriod: Boolean get() = sp.getBoolean(DOUBLE_SPACE, true)
    val keyPreview: Boolean get() = sp.getBoolean(KEY_PREVIEW, true)
    val symbolHints: Boolean get() = sp.getBoolean(SYMBOL_HINTS, true)
    val numberRow: Boolean get() = sp.getBoolean(NUMBER_ROW, false)
    /** Split letter rows step half a key per row, like a regular keyboard. */
    val splitStagger: Boolean get() = sp.getBoolean(SPLIT_STAGGER, true)
    val longPressMs: Int get() = sp.getInt(LONG_PRESS_MS, 350)
    /** An apostrophe key after L on the split layout. */
    val apostropheKey: Boolean get() = sp.getBoolean(APOSTROPHE_KEY, false)

    /** Draw the split halves' seam keys ([KeyboardView.showSeamKeys]); they type either way. */
    val showSeamKeys: Boolean get() = sp.getBoolean(SEAM_KEYS, false)
    /** The intro in settings was finished or skipped. */
    val introSeen: Boolean get() = sp.getBoolean(INTRO_SEEN, false)
    /** A dedicated emoji key. Off: hold comma for emoji. */
    val emojiKey: Boolean get() = sp.getBoolean(EMOJI_KEY, false)
    /** Letters in one row; switched on the fly from the suggestion bar. */
    val oneRow: Boolean get() = sp.getBoolean(ONE_ROW, false)
    /** Height of the one-row letter row, in percent of a regular row. */
    val oneRowHeight: Int get() = sp.getInt(ONE_ROW_HEIGHT, (Layouts.ONE_ROW_HEIGHT * 100).toInt())
    /** With one row, shift and delete sit in the suggestion bar instead of beside ?123 and enter. */
    val oneRowBarKeys: Boolean get() = sp.getBoolean(ONE_ROW_BAR_KEYS, false)

    companion object {
        const val NAME = "butterfly"
        const val LAYOUT_MODE = "layout_mode" // auto | split | full
        const val SPLIT_WIDTH = "split_width" // percent of screen width per half
        const val SPLIT_EDGE = "split_edge"
        const val KEY_HEIGHT = "key_height" // dp
        const val GRACE_MS = "grace_ms" // both thumbs may be up this long inside one word
        const val VIBRATE = "vibrate" // old on/off switch, read only for migration
        const val VIBRATION = "vibration"
        const val WORD_TICK = "word_tick"
        const val SWIPE_FEEL = "swipe_feel"
        const val RECORD_SWIPES = "record_swipes"
        const val TRAILS = "trails"
        const val AUTOCORRECT = "autocorrect"
        const val BLOCK_OFFENSIVE = "block_offensive"
        const val LEARN = "learn"
        const val AUTO_CAPS = "auto_caps"
        const val NEXT_WORDS = "next_words"
        const val DOUBLE_SPACE = "double_space_period"
        const val KEY_PREVIEW = "key_preview"
        const val SYMBOL_HINTS = "symbol_hints"
        const val NUMBER_ROW = "number_row"
        const val SPLIT_STAGGER = "split_stagger"
        const val LONG_PRESS_MS = "long_press_ms"
        const val APOSTROPHE_KEY = "apostrophe_key"
        const val SEAM_KEYS = "seam_keys"
        const val INTRO_SEEN = "intro_seen"
        const val EMOJI_KEY = "emoji_key"
        const val ONE_ROW = "one_row"
        const val ONE_ROW_HEIGHT = "one_row_height" // percent of a regular row
        const val ONE_ROW_BAR_KEYS = "one_row_bar_keys"
        const val RECENT_EMOJI = "recent_emoji"
        const val COLLECT_POS = "collect_pos" // next phrase on the collection screen
    }
}

/**
 * Process-wide word data: the dictionary, decoders and the user's learned words. Shared by
 * the keyboard service and the settings screen.
 */
object Core {
    private const val TAG = "Butterfly"
    private const val USER_FILE = "user_words.tsv"
    private const val PAIRS_FILE = "user_pairs.tsv"
    private const val OFFSETS_FILE = "touch_offsets.tsv"

    /** Prior for a word the user taught the keyboard (about zipf 3.2, a fairly common word). */
    private const val NEW_WORD_PRIOR = 3.2f * Lexicon.LN10

    /** How long a word typed once waits for its second use. */
    const val PROBATION_DAYS = 14

    val lexicon = Lexicon()
    val decoder = GestureDecoder(lexicon)
    val corrector = TapCorrector(lexicon)
    val nextWords = NextWords(lexicon)
    val respeller = Respeller(lexicon)
    val typoFixer = TypoFixer(lexicon, corrector, respeller)

    /** Where the user's thumbs land on the keys, learned from kept swipes (main thread only, once [ready]). */
    val touchOffsets = TouchOffsets()

    @Volatile
    var ready = false
        private set

    private var loading = false
    private val waiting = ArrayList<() -> Unit>()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var userFile: File? = null
    private var pairsFile: File? = null
    private var offsetsFile: File? = null

    /**
     * Unknown words typed and kept once: on probation until a second use within
     * [PROBATION_DAYS] teaches them ([learn]), or the time is up. Key: lowercase.
     */
    private val probation = HashMap<String, Probation>()

    /** [word] as typed, last on [day] (days since 1970). */
    private class Probation(val word: String, val day: Long)

    /** The time, for tests to change. */
    internal var clock: () -> Long = System::currentTimeMillis
    private fun today() = clock() / 86_400_000L

    /** Times a word was typed with a deliberate capital (lowercase key). */
    private val capVotes = HashMap<String, Int>()

    /** Times a word with a learned capital was typed out in lowercase (lowercase key). */
    private val lowerVotes = HashMap<String, Int>()
    private var dirty = false
    private var blockOffensive = true

    /** Loads the dictionary in the background; [onReady] runs on the main thread. */
    fun load(context: Context, onReady: () -> Unit = {}) {
        if (ready) {
            onReady()
            return
        }
        waiting.add(onReady)
        if (loading) return
        loading = true
        val app = context.applicationContext
        val file = File(app.filesDir, USER_FILE)
        userFile = file
        val pairs = File(app.filesDir, PAIRS_FILE)
        pairsFile = pairs
        val offsets = File(app.filesDir, OFFSETS_FILE)
        offsetsFile = offsets
        blockOffensive = Prefs(app).blockOffensive
        io.execute {
            val t = System.currentTimeMillis()
            app.assets.open("words_en.txt").reader().use { lexicon.loadBase(it) }
            for (display in DISPLAY_FIXES) lexicon.find(display)?.let { it.display = display; it.baseDisplay = display }
            readUserFile(file)
            applyBlocking()
            app.assets.open("bigrams_en.txt").reader().use { nextWords.loadBase(it) }
            readPairsFile(pairs)
            readOffsetsFile(offsets)
            decoder.decode(emptyList(), DUMMY_GEOMETRY) // builds pruning tables
            Log.i(TAG, "dictionary: ${lexicon.size} words in ${System.currentTimeMillis() - t} ms")
            main.post {
                ready = true
                loading = false
                waiting.forEach { it() }
                waiting.clear()
                Lm.load(app)
            }
        }
    }

    fun setBlockOffensive(enabled: Boolean) {
        blockOffensive = enabled
        if (ready) applyBlocking()
    }

    private fun applyBlocking() {
        for (w in OFFENSIVE) {
            val e = lexicon.find(w) ?: continue
            e.blocked = e.userBlocked || blockOffensive
        }
    }

    /**
     * Records that [word] was committed. Known words get a frequency boost. An unknown word typed
     * letter by letter goes on probation: once may be a mistake. A second use within
     * [PROBATION_DAYS] days teaches it.
     *
     * @param typed the word was tapped out (not swiped or corrected)
     * @param userCapitalized the first letter was capitalized with the shift key mid-sentence
     *   (a word typed in lowercase undoes a capital learned this way)
     */
    fun learn(word: String, typed: Boolean, userCapitalized: Boolean) {
        if (!ready) return
        val w = word.trim('\'', '’')
        val letters = Lexicon.lettersOf(w) ?: return
        val lower = w.lowercase()
        val e = lexicon.find(w)
        // A forgotten word (still in the lexicon, hidden) is new again: two uses bring it back.
        if (e != null && !isForgotten(e)) {
            if (e.userBlocked) return
            e.userCount = minOf(e.userCount + 1, 10_000)
            if (userCapitalized && e.display == lower && w.length > 1 && w.substring(1) == lower.substring(1)) {
                val votes = (capVotes[lower] ?: 0) + 1
                capVotes[lower] = votes
                if (votes >= 2) {
                    e.display = w
                    lowerVotes.remove(lower)
                }
            } else if (typed && w == lower && e.display != e.baseDisplay) {
                // Typed out in lowercase twice: a learned capital goes again, also one learned by
                // mistake ("You" from shift at sentence starts the keyboard didn't see as such).
                val votes = (lowerVotes[lower] ?: 0) + 1
                lowerVotes[lower] = votes
                if (votes >= 2) {
                    e.display = e.baseDisplay
                    capVotes.remove(lower)
                    lowerVotes.remove(lower)
                }
            }
            dirty = true
            return
        }
        if (!typed || letters.length < 2) return
        if (onProbation(w)) {
            probation.remove(lower)
            lexicon.add(w, NEW_WORD_PRIOR, learned = true)?.let {
                it.display = w
                it.baseDisplay = w
                it.blocked = false
                it.userCount = 2
            }
        } else {
            probation[lower] = Probation(w, today())
        }
        dirty = true
    }

    /**
     * Whether unknown [word] was typed and kept lately: autocorrection leaves it alone then, so
     * the second use that teaches it can happen. It isn't offered or swiped until it is learned.
     */
    fun onProbation(word: String): Boolean = probation[word.lowercase()]?.let(::current) == true

    private fun current(p: Probation) = today() - p.day <= PROBATION_DAYS

    /** The user went back and changed [word]: it was a mistake, not a new word. */
    fun endProbation(word: String) {
        if (probation.remove(word.lowercase()) != null) dirty = true
    }

    /**
     * A learned word that was forgotten ([forget], [forgetLearned]): entries can't be removed, so
     * it stays in the lexicon, hidden, with no uses.
     */
    private fun isForgotten(e: Lexicon.Entry) = e.learned && e.blocked && !e.userBlocked && e.userCount == 0

    /**
     * [word]'s entry if autocorrection should take it for a real word: also an offensive one, which
     * is only kept from being offered, but not one the user removed or that was forgotten.
     */
    fun realWord(word: String): Lexicon.Entry? =
        lexicon.find(word)?.takeIf { !it.blocked || (!it.userBlocked && !isForgotten(it)) }

    /** Records that [next] was typed right after [prev] in the same sentence. */
    fun learnPair(prev: String, next: String) {
        if (ready && nextWords.learn(prev.trim('\'', '’'), next.trim('\'', '’'))) dirty = true
    }

    /** Hides a word from suggestions and swipe results. */
    fun block(word: String) {
        val e = lexicon.find(word) ?: return
        e.userBlocked = true
        e.blocked = true
        dirty = true
        save()
    }

    /** What [forget] did. */
    enum class Forgot { CAPITAL, WORD, SUGGESTION }

    /**
     * Forgets what was learned about [word]: a learned capital goes back to the dictionary's case
     * ("You" -> "you"), a learned word is forgotten, and any other word is no longer suggested.
     */
    fun forget(word: String): Forgot? {
        if (!ready) return null
        val e = lexicon.find(word) ?: return null
        val lower = e.display.lowercase()
        val result = when {
            !e.learned && e.display != e.baseDisplay -> {
                e.display = e.baseDisplay
                Forgot.CAPITAL
            }
            e.learned -> {
                // Entries cannot be removed: hidden now, and left out of the saved file.
                e.blocked = true
                e.userCount = 0
                Forgot.WORD
            }
            else -> {
                e.userBlocked = true
                e.blocked = true
                Forgot.SUGGESTION
            }
        }
        capVotes.remove(lower)
        lowerVotes.remove(lower)
        dirty = true
        save()
        return result
    }

    /** Forgets everything learned (usage counts, new words, removed words, where thumbs land). */
    fun forgetLearned(context: Context) {
        val file = userFile ?: File(context.applicationContext.filesDir, USER_FILE)
        val pairs = pairsFile ?: File(context.applicationContext.filesDir, PAIRS_FILE)
        val offsets = offsetsFile ?: File(context.applicationContext.filesDir, OFFSETS_FILE)
        probation.clear()
        capVotes.clear()
        lowerVotes.clear()
        if (ready) {
            for (i in 0 until lexicon.size) {
                val e = lexicon[i]
                e.userCount = 0
                e.userBlocked = false
                if (e.learned) {
                    e.blocked = true // entries cannot be removed; hide learned ones
                } else {
                    e.blocked = false
                    e.display = e.baseDisplay
                }
            }
            applyBlocking()
            nextWords.forgetLearned()
            touchOffsets.clear() // its file is deleted below
        }
        dirty = false
        io.execute {
            file.delete()
            pairs.delete()
            offsets.delete()
        }
    }

    fun saveIfDirty() {
        if (dirty || touchOffsets.dirty) save()
    }

    private fun save() {
        if (!ready) return
        val file = userFile ?: return
        val sb = StringBuilder()
        for (i in 0 until lexicon.size) {
            val e = lexicon[i]
            val capitalized = !e.learned && e.display != e.baseDisplay
            if (isForgotten(e)) continue
            if (e.userCount == 0 && !e.learned && !e.userBlocked && !capitalized) continue
            val flags = buildString {
                if (e.learned) append('L')
                if (e.userBlocked) append('B')
                if (capitalized) append('U')
            }
            sb.append(e.display).append('\t').append(e.userCount).append('\t').append(flags).append('\n')
        }
        for (p in probation.values) if (current(p)) sb.append(p.word).append("\t1\tP\t").append(p.day).append('\n')
        val pairs = StringBuilder()
        for ((a, b, n) in nextWords.learnedPairs()) pairs.append(a).append('\t').append(b).append('\t').append(n).append('\n')
        dirty = false
        val text = sb.toString()
        val pairsText = pairs.toString()
        val pairsTarget = pairsFile
        val offsetsText = if (touchOffsets.dirty) touchOffsets.save() else null
        val offsetsTarget = offsetsFile
        io.execute {
            write(file, text)
            if (pairsTarget != null) write(pairsTarget, pairsText)
            if (offsetsText != null && offsetsTarget != null) write(offsetsTarget, offsetsText)
        }
    }

    private fun write(file: File, text: String) {
        try {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(text)
            tmp.renameTo(file)
        } catch (e: Exception) {
            Log.w(TAG, "could not save ${file.name}", e)
        }
    }

    private fun readPairsFile(file: File) {
        if (!file.exists()) return
        try {
            file.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size == 3) nextWords.restore(parts[0], parts[1], parts[2].toIntOrNull() ?: 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not read learned pairs", e)
        }
    }

    private fun readOffsetsFile(file: File) {
        if (!file.exists()) return
        try {
            touchOffsets.restore(file.readText())
        } catch (e: Exception) {
            Log.w(TAG, "could not read touch offsets", e)
        }
    }

    private fun readUserFile(file: File) {
        if (!file.exists()) return
        try {
            file.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size < 3) return@forEachLine
                val word = parts[0]
                val count = parts[1].toIntOrNull() ?: 0
                val flags = parts[2]
                if ('P' in flags) {
                    // Before 0.20 there was no day.
                    probation[word.lowercase()] = Probation(word, parts.getOrNull(3)?.toLongOrNull() ?: today())
                    return@forEachLine
                }
                val e = if ('L' in flags) lexicon.add(word, NEW_WORD_PRIOR, learned = true) else lexicon.find(word)
                if (e == null) return@forEachLine
                e.userCount = count
                if ('U' in flags) e.display = word
                if ('B' in flags) {
                    e.userBlocked = true
                    e.blocked = true
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not read user words", e)
        }
    }

    private val DUMMY_GEOMETRY = KeyGeometry(FloatArray(26), FloatArray(26))

    /**
     * The dictionary's cased form of a lowercase [word] ("i" -> "I", "monday" -> "Monday",
     * "iphone" -> "iPhone"), or null if it is written lowercase.
     */
    fun capitalizedForm(word: String): String? {
        val e = lexicon.find(word)?.takeIf { !it.learned && !it.blocked } ?: return null
        val fixed = e.baseDisplay
        return if (fixed != word && fixed.lowercase() == word.lowercase() && fixed !in NOT_AUTO_FIXED) fixed else null
    }

    /** Names that are also everyday words ("google it"), left as typed. */
    private val NOT_AUTO_FIXED = setOf("Google", "Android", "Pixel", "OK")

    /** Always capitalized, whatever the dictionary file says. The file gives every other word's case. */
    private val DISPLAY_FIXES = listOf("I", "I'm", "I'll", "I'd", "I've")

    /** Kept out of swipe results and corrections unless the user turns the filter off. */
    private val OFFENSIVE = listOf(
        "fuck", "fucking", "fucked", "fucker", "fuckers", "fucks", "fuckin", "motherfucker", "motherfucking",
        "shit", "shitty", "shits", "bullshit", "bitch", "bitches", "bitchy", "cunt", "cunts", "dick", "dicks",
        "dickhead", "cock", "cocks", "pussy", "asshole", "assholes", "bastard", "bastards", "slut", "sluts",
        "whore", "whores", "fag", "fags", "faggot", "nigger", "niggers", "nigga", "niggas", "retard", "retards",
        "twat", "wanker", "wank", "dildo", "cum", "jizz", "tits", "titties", "boner",
    )
}
