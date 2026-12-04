@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.theepicflyer.butterfly

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.theepicflyer.butterfly.ime.CollectLog
import io.github.theepicflyer.butterfly.ime.Prefs
import kotlinx.coroutines.delay
import java.util.Random

/**
 * Shows ready-made phrases to swipe. While it's in front, the keyboard saves each swipe in this
 * field with the word it was meant to be ([CollectLog]), for testing the decoder on real thumbs.
 */
class CollectActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var phrases: List<String>

    private var pos by mutableIntStateOf(0)
    private var count by mutableIntStateOf(0)
    private var bytes by mutableLongStateOf(0L)

    private val phrase: String get() = phrases[pos % phrases.size]

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        CollectLog.init(this)
        // A fixed shuffle, so phrases come in a varied but repeatable order across sessions.
        phrases = assets.open(PHRASES).bufferedReader().readLines().filter { it.isNotBlank() }
            .shuffled(Random(SHUFFLE_SEED))
        pos = prefs.sp.getInt(Prefs.COLLECT_POS, 0)
        CollectLog.phrase = phrase // before the field takes focus and the keyboard reads it
        setContent { ButterflyTheme { Screen() } }
    }

    override fun onResume() {
        super.onResume()
        CollectLog.phrase = phrase
        updateStats()
    }

    override fun onPause() {
        CollectLog.phrase = null
        super.onPause()
    }

    private fun next() {
        pos = (pos + 1) % phrases.size
        prefs.sp.edit().putInt(Prefs.COLLECT_POS, pos).apply()
        CollectLog.phrase = phrase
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
        var text by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        val focus = remember { FocusRequester() }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) export(uri)
        }
        val current = phrase
        fun advance() {
            next()
            text = ""
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
        // Move on by itself once the phrase is written exactly.
        LaunchedEffect(text, current) {
            if (text.isNotBlank() && normalize(text) == normalize(current)) {
                delay(500)
                advance()
            }
        }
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
                        "Swipe the phrase with Butterfly, one word per swipe. Each swipe is saved with the word it " +
                            "should have been. Don't fix wrong words, just carry on; or delete one and swipe it again. " +
                            "Do some phrases folded and some unfolded.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 16.dp),
                    )
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                "Phrase ${pos + 1} of ${phrases.size}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            PhraseText(current, typedWords(text))
                        }
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onNext = { advance() }),
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp).focusRequester(focus),
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { text = "" }) { Text("Clear") }
                        Spacer(Modifier.weight(1f))
                        Button(onClick = { advance() }) { Text("Next phrase") }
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

    /** The phrase, with the word to swipe next in bold. */
    @Composable
    private fun PhraseText(phrase: String, done: Int) {
        val words = phrase.split(' ').filter { it.isNotBlank() }
        val next = MaterialTheme.colorScheme.primary
        val past = MaterialTheme.colorScheme.onSurfaceVariant
        Text(
            buildAnnotatedString {
                words.forEachIndexed { i, w ->
                    if (i > 0) append(' ')
                    when {
                        i < done -> withStyle(SpanStyle(color = past)) { append(w) }
                        i == done -> withStyle(SpanStyle(color = next, fontWeight = FontWeight.Bold)) { append(w) }
                        else -> append(w)
                    }
                }
            },
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = 8.dp),
        )
    }

    companion object {
        const val PHRASES = "phrases_en.txt"
        private const val SHUFFLE_SEED = 7L

        fun typedWords(text: String): Int = text.split(' ').count { it.isNotBlank() }

        /** Lowercase letters and apostrophes, single spaces: what has to match to move on. */
        fun normalize(text: String): String =
            text.lowercase().replace('’', '\'').filter { it in 'a'..'z' || it == '\'' || it == ' ' }
                .split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }
}
