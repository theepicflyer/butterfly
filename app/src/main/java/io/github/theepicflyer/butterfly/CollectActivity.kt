@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.theepicflyer.butterfly

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.theepicflyer.butterfly.ime.CollectLog
import io.github.theepicflyer.butterfly.ime.Haptics
import io.github.theepicflyer.butterfly.ime.Prefs
import java.util.Random

/**
 * Shows ready-made phrases to swipe. While it's in front, the keyboard saves each swipe in this
 * field as the next word of the phrase ([CollectLog]), right or wrong, for testing the decoder on
 * real thumbs. Once every word has had a swipe, the next phrase slides in.
 */
class CollectActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var phrases: List<String>
    private lateinit var haptics: Haptics

    private var pos by mutableIntStateOf(0)

    /** Words of the phrase swiped so far ([CollectLog.word]). */
    private var word by mutableIntStateOf(0)

    /** How far the previous phrase got, for drawing it as it slides out. */
    private var previousWords = 0
    private var text by mutableStateOf("")
    private var count by mutableIntStateOf(0)
    private var bytes by mutableLongStateOf(0L)

    private val phrase: String get() = phrases[pos % phrases.size]

    private val handler = Handler(Looper.getMainLooper())
    private val moveOn = Runnable { next() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        haptics = Haptics(this)
        CollectLog.init(this)
        // A fixed shuffle, so phrases come in a varied but repeatable order across sessions.
        phrases = assets.open(PHRASES).bufferedReader().readLines().filter { it.isNotBlank() }
            .shuffled(Random(SHUFFLE_SEED))
        pos = prefs.sp.getInt(Prefs.COLLECT_POS, 0) % phrases.size
        // Before the field takes focus and the keyboard reads it.
        CollectLog.show(phrase)
        // Opening the screen starts the phrase over; folding or unfolding (which recreates
        // the screen) carries on where it was.
        if (savedInstanceState == null) CollectLog.restart() else text = savedInstanceState.getString(TEXT, "")
        word = CollectLog.word
        setContent { ButterflyTheme { Screen() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(TEXT, text)
    }

    override fun onResume() {
        super.onResume()
        CollectLog.show(phrase)
        CollectLog.onProgress = ::progress
        haptics.strength = prefs.vibration
        progress()
        updateStats()
    }

    override fun onPause() {
        CollectLog.hide()
        CollectLog.onProgress = null
        handler.removeCallbacks(moveOn)
        super.onPause()
    }

    /** A word was swiped or tapped (or deleted). Every word done: show it finished for a moment, then move on. */
    private fun progress() {
        word = CollectLog.word
        handler.removeCallbacks(moveOn)
        if (word >= CollectLog.words(phrase).size) handler.postDelayed(moveOn, FINISHED_MS)
        updateStats()
    }

    /** On to the next phrase, with a rising buzz when this one was finished. */
    private fun next() {
        handler.removeCallbacks(moveOn)
        val finished = word >= CollectLog.words(phrase).size
        if (finished) haptics.phraseDone() else haptics.keyDown()
        previousWords = word
        pos = (pos + 1) % phrases.size
        prefs.sp.edit().putInt(Prefs.COLLECT_POS, pos).apply()
        CollectLog.show(phrase)
        word = CollectLog.word
        text = ""
        updateStats()
    }

    private fun updateStats() {
        CollectLog.stats(this) { n, b ->
            runOnUiThread {
                count = n
                bytes = b
            }
        }
    }

    private fun export(uri: Uri) {
        val src = CollectLog.file(this)
        CollectLog.afterWrites {
            val ok = try {
                contentResolver.openOutputStream(uri, "wt")?.use { out ->
                    if (src.exists()) src.inputStream().use { it.copyTo(out) }
                } != null
            } catch (e: Exception) {
                false
            }
            runOnUiThread { Toast.makeText(this, if (ok) "Saved" else "Could not save", Toast.LENGTH_SHORT).show() }
        }
    }

    @Composable
    private fun Screen() {
        var confirm by remember { mutableStateOf(false) }
        val focus = remember { FocusRequester() }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) export(uri)
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text("Collect test swipes") },
                    navigationIcon = {
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                )
            },
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
                    Text(
                        "Swipe the highlighted word with Butterfly. Each swipe moves on to the next word, " +
                            "right or wrong. Do some phrases folded and some unfolded.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 16.dp),
                    )
                    AnimatedContent(
                        targetState = pos,
                        transitionSpec = {
                            (slideInHorizontally(tween(SLIDE_MS)) { it / 2 } + fadeIn(tween(SLIDE_MS))) togetherWith
                                (slideOutHorizontally(tween(SLIDE_MS)) { -it / 2 } + fadeOut(tween(SLIDE_MS / 2))) using
                                SizeTransform(clip = false)
                        },
                        label = "phrase",
                    ) { p ->
                        PhraseCard(p, if (p == pos) word else previousWords)
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        placeholder = { Text("Swipe here") },
                        // No action on enter: "Done" would close the keyboard.
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.None),
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp).focusRequester(focus),
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { next() }) { Text("Skip phrase") }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 24.dp, start = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "$count swipes · ${(bytes + 1023) / 1024} KB",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { confirm = true }, enabled = count > 0) { Text("Delete") }
                        Spacer(Modifier.width(4.dp))
                        OutlinedButton(onClick = { save.launch("butterfly-collected.jsonl") }, enabled = count > 0) {
                            Text("Save…")
                        }
                    }
                }
            }
        }
        if (confirm) {
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("Delete collected swipes?") },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = false
                        CollectLog.delete(this)
                        updateStats()
                    }) { Text("Delete") }
                },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
            )
        }
    }

    /** Phrase [index] with [done] words swiped. A finished phrase turns the accent color and pops. */
    @Composable
    private fun PhraseCard(index: Int, done: Int) {
        val phrase = phrases[index % phrases.size]
        val words = CollectLog.words(phrase)
        val finished = done >= words.size
        val colors = MaterialTheme.colorScheme
        val container by animateColorAsState(if (finished) colors.primaryContainer else colors.surfaceContainer, label = "card")
        val scale by animateFloatAsState(
            if (finished) 1.03f else 1f,
            spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
            label = "pop",
        )
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = container,
            modifier = Modifier.fillMaxWidth().graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Phrase ${index + 1} of ${phrases.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (finished) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    AnimatedVisibility(
                        finished,
                        enter = scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)) + fadeIn(),
                        exit = fadeOut(),
                    ) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = "Done", tint = colors.primary, modifier = Modifier.size(20.dp))
                    }
                }
                PhraseText(words, done, finished)
            }
        }
    }

    /** The phrase, with the word to swipe next in bold. */
    @Composable
    private fun PhraseText(words: List<String>, done: Int, finished: Boolean) {
        val colors = MaterialTheme.colorScheme
        val past = if (finished) colors.onPrimaryContainer else colors.onSurfaceVariant
        Text(
            buildAnnotatedString {
                words.forEachIndexed { i, w ->
                    if (i > 0) append(' ')
                    when {
                        i < done -> withStyle(SpanStyle(color = past)) { append(w) }
                        i == done -> withStyle(SpanStyle(color = colors.primary, fontWeight = FontWeight.Bold)) { append(w) }
                        else -> append(w)
                    }
                }
            },
            style = MaterialTheme.typography.headlineSmall,
            color = colors.onSurface,
            modifier = Modifier.padding(top = 8.dp),
        )
    }

    companion object {
        const val PHRASES = "phrases_en.txt"
        private const val SHUFFLE_SEED = 7L
        private const val TEXT = "text"

        /** How long a finished phrase stays before the next one slides in. */
        const val FINISHED_MS = 450L
        private const val SLIDE_MS = 320
    }
}
