@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.theepicflyer.butterfly

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.theepicflyer.butterfly.ime.Core
import io.github.theepicflyer.butterfly.ime.Haptics
import io.github.theepicflyer.butterfly.ime.Prefs
import io.github.theepicflyer.butterfly.ime.SwipeLog
import kotlin.math.roundToInt

/** Setup steps, a test field and keyboard options. */
class SettingsActivity : ComponentActivity() {
    private lateinit var prefs: Prefs

    private enum class Setup { OFF, ENABLED, SELECTED }

    private var setup by mutableStateOf(Setup.OFF)
    private var recordedCount by mutableIntStateOf(0)
    private var recordedBytes by mutableLongStateOf(0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Core.load(this)
        SwipeLog.init(this)
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        setContent { ButterflyTheme { Screen(version) } }
    }

    override fun onResume() {
        super.onResume()
        updateSetup()
        updateRecording()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateSetup() // the keyboard picker is a dialog over this screen
    }

    private fun updateSetup() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        setup = when {
            current.startsWith("$packageName/") -> Setup.SELECTED
            enabled -> Setup.ENABLED
            else -> Setup.OFF
        }
    }

    private fun updateRecording() {
        SwipeLog.flush()
        SwipeLog.stats(this) { count, bytes ->
            runOnUiThread {
                recordedCount = count
                recordedBytes = bytes
            }
        }
    }

    private fun exportRecording(uri: Uri) {
        val src = SwipeLog.file(this)
        SwipeLog.afterWrites {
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

    private fun showKeyboardPicker() =
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()

    // ---- screen ----

    @Composable
    private fun Screen(version: String) {
        val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
        Scaffold(
            modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                LargeTopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                painterResource(R.drawable.ic_butterfly),
                                contentDescription = null,
                                tint = Color.Unspecified,
                                modifier = Modifier.size(44.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Butterfly")
                        }
                    },
                    scrollBehavior = scroll,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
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
                Column(
                    Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 32.dp),
                ) {
                    Text(
                        "Two-thumb swipe typing for foldables.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, bottom = 16.dp),
                    )
                    SetupCard()
                    TryIt()
                    HowTo()
                    LayoutGroup()
                    KeysGroup()
                    FeelGroup()
                    WordsGroup()
                    RecordingGroup()
                    Text(
                        "Version $version",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                    )
                }
            }
        }
    }

    @Composable
    private fun SetupCard() {
        if (setup == Setup.SELECTED) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Butterfly is your keyboard",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = ::showKeyboardPicker) { Text("Change") }
                }
            }
            return
        }
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(
                    "Finish setting up",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (setup == Setup.OFF) "Turn Butterfly on in your keyboard list, then switch to it."
                    else "Butterfly is on. Now switch to it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (setup == Setup.OFF) {
                        Button(onClick = { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }) {
                            Text("1. Turn on")
                        }
                        FilledTonalButton(onClick = ::showKeyboardPicker) { Text("2. Switch") }
                    } else {
                        Button(onClick = ::showKeyboardPicker) { Text("Switch to Butterfly") }
                    }
                }
            }
        }
    }

    @Composable
    private fun TryIt() {
        var text by remember { mutableStateOf("") }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Try it") },
            placeholder = { Text("Tap here and swipe") },
            minLines = 3,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        )
    }

    @Composable
    private fun HowTo() {
        var open by remember { mutableStateOf(false) }
        val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
        Group(null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { open = !open }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("How to swipe with two thumbs", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.rotate(turn))
            }
            AnimatedVisibility(open) {
                Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (tip in TIPS) {
                        Row {
                            Text("•", color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(16.dp))
                            Text(tip, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun LayoutGroup() {
        var mode by remember { mutableStateOf(prefs.layoutMode) }
        Group("Layout") {
            Segmented(
                listOf("auto" to "Auto", "split" to "Split", "full" to "Full"),
                mode,
            ) {
                mode = it
                prefs.sp.edit().putString(Prefs.LAYOUT_MODE, it).apply()
            }
            Hint(
                when (mode) {
                    "auto" -> "Split in half when unfolded, one piece when folded."
                    "split" -> "Always split in half."
                    else -> "Never split."
                },
            )
            SwitchRow(
                "One-row letters",
                "All letters in one row, in QWERTY's columns (q a z, w s x, …): a shorter keyboard. " +
                    "The arrows at the right of the suggestion bar switch it on the fly.",
                Prefs.ONE_ROW,
                prefs.oneRow,
            )
            SliderRow(
                "One-row letter height",
                "Height of the one-row letters, compared with a regular row of keys.",
                prefs.oneRowHeight, 100..250, 5, "%", Prefs.ONE_ROW_HEIGHT,
            )
            SliderRow("Width of each half", null, prefs.splitWidth, 25..45, 1, "%", Prefs.SPLIT_WIDTH)
            SliderRow(
                "Space at the screen edges",
                "Between each half and the side of the screen.",
                prefs.splitEdge, 0..40, 1, " dp", Prefs.SPLIT_EDGE,
            )
            SwitchRow(
                "Stagger split rows",
                "Each row half a key right of the one above, like a regular keyboard. Off: rows line up.",
                Prefs.SPLIT_STAGGER,
                prefs.splitStagger,
            )
            SliderRow("Key height", null, prefs.keyHeight, 40..72, 1, " dp", Prefs.KEY_HEIGHT)
            SliderRow(
                "Pause allowed inside a word",
                "How long both thumbs may be off the screen before the word ends.",
                prefs.graceMs, 0..300, 10, " ms", Prefs.GRACE_MS,
            )
        }
    }

    @Composable
    private fun KeysGroup() {
        Group("Keys") {
            SwitchRow("Number row", "A row of digits above the letters.", Prefs.NUMBER_ROW, prefs.numberRow)
            SwitchRow(
                "Emoji key",
                "A ☺ key next to the space bar. When off, hold comma for emoji.",
                Prefs.EMOJI_KEY,
                prefs.emojiKey,
            )
            SwitchRow("Long-press for symbols", "Show the symbol each letter types when held.", Prefs.SYMBOL_HINTS, prefs.symbolHints)
            SwitchRow("Popup on key press", "Show the letter above your finger.", Prefs.KEY_PREVIEW, prefs.keyPreview)
            SliderRow("Long-press delay", null, prefs.longPressMs, 100..700, 10, " ms", Prefs.LONG_PRESS_MS)
        }
    }

    @Composable
    private fun FeelGroup() {
        val context = LocalContext.current
        val haptics = remember { Haptics(context) }
        var level by remember { mutableIntStateOf(prefs.vibration) }
        Group("Feel") {
            Label("Vibration")
            Segmented(listOf(0 to "Off", 1 to "Light", 2 to "Medium", 3 to "Strong"), level) {
                level = it
                prefs.sp.edit().putInt(Prefs.VIBRATION, it).apply()
                haptics.strength = it
                haptics.keyDown()
            }
            Hint("Nothing? Check Settings › Sound & vibration › Vibration & haptics › Touch feedback.")
            SwitchRow(
                "Feel the swipe",
                "Soft ticks as your thumb passes keys (quicker when you move faster), a firmer tick at corners and a click where you turn back.",
                Prefs.SWIPE_FEEL,
                prefs.swipeFeel,
            )
            SwitchRow("Double tick after a swiped word", "A light confirmation that the word was read.", Prefs.WORD_TICK, prefs.wordTick)
            SwitchRow("Swipe trails", "Show the path each thumb draws.", Prefs.TRAILS, prefs.trails)
        }
    }

    @Composable
    private fun WordsGroup() {
        var confirm by remember { mutableStateOf(false) }
        Group("Words") {
            SwitchRow("Auto-capitalization", "Capitalize the first word of each sentence, and \"I\".", Prefs.AUTO_CAPS, prefs.autoCaps)
            SwitchRow("Double-space period", "Two spaces type a period and a space.", Prefs.DOUBLE_SPACE, prefs.doubleSpacePeriod)
            SwitchRow("Autocorrect tapped words", null, Prefs.AUTOCORRECT, prefs.autocorrect)
            SwitchRow("Block offensive words", "Keep swear words out of swipes and corrections.", Prefs.BLOCK_OFFENSIVE, prefs.blockOffensive)
            SwitchRow("Learn new words", "Words you type twice are added to the dictionary.", Prefs.LEARN, prefs.learn)
            ActionRow("Forget learned words", "Clears added words, word counts and removed suggestions.") { confirm = true }
        }
        if (confirm) {
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("Forget learned words?") },
                text = { Text("Added words, word counts and removed suggestions are cleared.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = false
                        Core.forgetLearned(this)
                        Toast.makeText(this, "Forgotten", Toast.LENGTH_SHORT).show()
                    }) { Text("Forget") }
                },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
            )
        }
    }

    @Composable
    private fun RecordingGroup() {
        var confirm by remember { mutableStateOf(false) }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) exportRecording(uri)
        }
        Group("Help improve swiping") {
            SwitchRow(
                "Record swipes on this phone",
                "Off unless you turn it on.",
                Prefs.RECORD_SWIPES,
                prefs.recordSwipes,
            )
            Hint(
                "While it's on, a red dot shows on the left of the suggestion bar. " +
                    "Saves each swiped word: the path your thumbs drew, the suggestions shown, and whether you kept it, " +
                    "picked another, or deleted it and wrote something else (that word too). Nothing else you type is " +
                    "saved. Password, incognito and no-learning fields are skipped. Butterfly has no internet access; " +
                    "the file only leaves the phone if you save and share it.",
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "$recordedCount swipes · ${(recordedBytes + 1023) / 1024} KB",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { confirm = true }, enabled = recordedCount > 0) { Text("Delete") }
                Spacer(Modifier.width(4.dp))
                OutlinedButton(
                    onClick = {
                        SwipeLog.flush()
                        save.launch("butterfly-swipes.jsonl")
                    },
                    enabled = recordedCount > 0,
                ) { Text("Save…") }
            }
            ActionRow(
                "Collect test swipes",
                "Swipe ready-made phrases. Each swipe is saved with the word it was meant to be, so it can test the " +
                    "decoder. Nothing you write yourself is saved.",
                destructive = false,
            ) { startActivity(Intent(this@SettingsActivity, CollectActivity::class.java)) }
        }
        if (confirm) {
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("Delete recorded swipes?") },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = false
                        SwipeLog.delete(this)
                        updateRecording()
                    }) { Text("Delete") }
                },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
            )
        }
    }

    // ---- building blocks ----

    @Composable
    private fun Group(title: String?, content: @Composable ColumnScope.() -> Unit) {
        if (title != null) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 20.dp, top = 28.dp, bottom = 8.dp),
            )
        } else {
            Spacer(Modifier.height(16.dp))
        }
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(vertical = 6.dp), content = content)
        }
    }

    @Composable
    private fun Label(text: String) = Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp),
    )

    @Composable
    private fun Hint(text: String) = Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )

    @Composable
    private fun <T> Segmented(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            options.forEachIndexed { i, (value, label) ->
                SegmentedButton(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                ) { Text(label, maxLines = 1) }
            }
        }
    }

    @Composable
    private fun SwitchRow(title: String, summary: String?, key: String, initial: Boolean) {
        var on by remember { mutableStateOf(initial) }
        // Follow changes made elsewhere, e.g. the one-row button on the keyboard in the test box.
        DisposableEffect(key) {
            val l = SharedPreferences.OnSharedPreferenceChangeListener { sp, k -> if (k == key) on = sp.getBoolean(key, on) }
            prefs.sp.registerOnSharedPreferenceChangeListener(l)
            onDispose { prefs.sp.unregisterOnSharedPreferenceChangeListener(l) }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = on, role = Role.Switch) {
                    on = it
                    prefs.sp.edit().putBoolean(key, it).apply()
                    if (key == Prefs.RECORD_SWIPES) updateRecording()
                }
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (summary != null) {
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(16.dp))
            Switch(checked = on, onCheckedChange = null)
        }
    }

    @Composable
    private fun ActionRow(title: String, summary: String, destructive: Boolean = true, onClick: () -> Unit) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    @Composable
    private fun SliderRow(title: String, summary: String?, initial: Int, range: IntRange, step: Int, unit: String, key: String) {
        var value by remember { mutableFloatStateOf(initial.toFloat()) }
        fun snapped() = ((value / step).roundToInt() * step).coerceIn(range)
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text("${snapped()}$unit", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (summary != null) {
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Saved as it moves, so the keyboard (open over "Try it") changes live.
            var saved by remember { mutableIntStateOf(initial) }
            Slider(
                value = value,
                onValueChange = {
                    value = it
                    val s = snapped()
                    if (s != saved) {
                        saved = s
                        prefs.sp.edit().putInt(key, s).apply()
                    }
                },
                valueRange = range.first.toFloat()..range.last.toFloat(),
            )
        }
    }

    private companion object {
        val TIPS = listOf(
            "Each thumb traces only the letters on its own half, in order. For \"the\": left thumb lands on T, right thumb taps H, left thumb slides to E.",
            "Which thumb reaches its next letter first decides the order, so \"from\" and \"form\" come out right.",
            "The word ends when both thumbs are off the screen. A space is added for you.",
            "A thumb can rest on a key while the other one works (\"see\", \"people\").",
            "Folded, it is a normal keyboard: swipe with one finger, or with two thumbs.",
            "Tap a suggestion to swap the word; long-press it to never see it again.",
            "Backspace right after a swipe deletes the whole word.",
            "Hold a key for the symbol in its corner and accented letters; slide to pick one.",
            "Slide left from backspace to delete whole words.",
            "Hold comma for emoji, or turn on the emoji key below.",
            "Slide on the space bar to move the cursor; long-press it to switch keyboards. The gear above the keys opens these settings.",
            "In password and incognito fields the keyboard turns dark gray with a lock or incognito icon. Nothing typed there is learned or recorded.",
        )
    }
}

/** Material 3 with the wallpaper's colors (Android 12+), or Butterfly's own colors before that. */
@Composable
fun ButterflyTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFFC9BEFF), secondary = Color(0xFF7FD8C9))
        else -> lightColorScheme(primary = Color(0xFF5B4CB0), secondary = Color(0xFF00897B))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
