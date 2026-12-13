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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.theepicflyer.butterfly.ime.Core
import io.github.theepicflyer.butterfly.ime.Lm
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

    /** Bumped when the language model's state changes, to redraw its group. */
    private var lmTick by mutableIntStateOf(0)
    private val lmListener: () -> Unit = { lmTick++ }
    private var recordedBytes by mutableLongStateOf(0L)

    /** Bumped on every settings change, here or on the keyboard: the previews follow it. */
    private var prefsTick by mutableIntStateOf(0)
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> prefsTick++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        prefs.sp.registerOnSharedPreferenceChangeListener(prefsListener)
        Core.load(this)
        SwipeLog.init(this)
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        setContent { ButterflyTheme { Screen(version) } }
    }

    override fun onResume() {
        super.onResume()
        updateSetup()
        updateRecording()
        Lm.listeners.add(lmListener)
        lmTick++
    }

    override fun onDestroy() {
        prefs.sp.unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onDestroy()
    }

    override fun onPause() {
        Lm.listeners.remove(lmListener)
        super.onPause()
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
                    var introSeen by remember { mutableStateOf(prefs.introSeen) }
                    var introOpen by remember { mutableStateOf(false) }
                    val seen = {
                        introSeen = true
                        prefs.sp.edit().putBoolean(Prefs.INTRO_SEEN, true).apply()
                    }
                    SetupCard()
                    // First visit: the intro sits up top until it is done or skipped, then moves
                    // to "How to swipe" at the bottom.
                    if (!introSeen) IntroCard(onDone = seen)
                    TryIt()
                    var mode by remember { mutableStateOf(prefs.layoutMode) }
                    LayoutGroup(mode) { mode = it }
                    AnimatedVisibility(mode != "full") { Column { SplitGroup(mode) } }
                    OneRowGroup(split = mode != "full")
                    FeedbackGroup()
                    TimingGroup()
                    WordsGroup()
                    ModelGroup()
                    RecordingGroup()
                    if (introSeen) {
                        Group(null) {
                            ActionRow("How to swipe", null, destructive = false) { introOpen = true }
                        }
                    }
                    if (introOpen) {
                        Dialog(onDismissRequest = { introOpen = false }) {
                            Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Intro("Done", onDone = { introOpen = false }, modifier = Modifier.padding(20.dp))
                            }
                        }
                    }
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

    /** Only while Butterfly isn't on or isn't the current keyboard. */
    @Composable
    private fun SetupCard() {
        if (setup == Setup.SELECTED) return
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(
                    "Finish setting up",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (setup == Setup.OFF) "Turn Butterfly on, then switch to it." else "Now switch to Butterfly.",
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
    private fun IntroCard(onDone: () -> Unit) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Intro("Got it", onDone, Modifier.padding(16.dp))
        }
    }

    /** Everywhere: which layout, and what every layout has. */
    @Composable
    private fun LayoutGroup(mode: String, onMode: (String) -> Unit) {
        Group("Layout") {
            Segmented(
                listOf("auto" to "Auto", "split" to "Split", "full" to "Full"),
                mode,
            ) {
                onMode(it)
                prefs.sp.edit().putString(Prefs.LAYOUT_MODE, it).apply()
            }
            Hint(
                when (mode) {
                    "auto" -> "Split when unfolded."
                    "split" -> "Always split."
                    else -> "Never split."
                },
            )
            SliderRow("Key height", null, prefs.keyHeight, 40..72, 1, " dp", Prefs.KEY_HEIGHT)
            SwitchRow("Number row", null, Prefs.NUMBER_ROW, prefs.numberRow)
            SwitchRow("Emoji key", "Otherwise, hold comma.", Prefs.EMOJI_KEY, prefs.emojiKey)
            SwitchRow("Symbol hints", "Show what holding a key types.", Prefs.SYMBOL_HINTS, prefs.symbolHints)
        }
    }

    /** Only the split halves, with a picture of them that follows the settings. Not with Full. */
    @Composable
    private fun SplitGroup(mode: String) {
        Group("Split", if (mode == "auto") "When unfolded" else null) {
            Preview(split = true, oneRow = false)
            SliderRow("Width", null, prefs.splitWidth, 25..45, 1, "%", Prefs.SPLIT_WIDTH)
            SliderRow("Edge margin", null, prefs.splitEdge, 0..40, 1, " dp", Prefs.SPLIT_EDGE)
            SwitchRow("Stagger rows", "Offset rows like a regular keyboard.", Prefs.SPLIT_STAGGER, prefs.splitStagger)
            SwitchRow("Apostrophe key", "Next to L.", Prefs.APOSTROPHE_KEY, prefs.apostropheKey)
            SwitchRow("Show borrowed keys", "Y H B left, T G V right, even hidden.", Prefs.SEAM_KEYS, prefs.showSeamKeys)
        }
    }

    /** One row of letters, switched on from the suggestion bar. Pictured split unless Full. */
    @Composable
    private fun OneRowGroup(split: Boolean) {
        Group("One row", "Switch in the suggestion bar") {
            Preview(split = split, oneRow = true)
            SliderRow("Height", null, prefs.oneRowHeight, 100..250, 5, "%", Prefs.ONE_ROW_HEIGHT)
            SwitchRow("Shift and delete in the bar", null, Prefs.ONE_ROW_BAR_KEYS, prefs.oneRowBarKeys)
        }
    }

    @Composable
    private fun Preview(split: Boolean, oneRow: Boolean) =
        KeyboardPreview(split, oneRow, prefsTick, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp))

    /** What you feel and see as you type. */
    @Composable
    private fun FeedbackGroup() {
        val context = LocalContext.current
        val haptics = remember { Haptics(context) }
        var level by remember { mutableIntStateOf(prefs.vibration) }
        Group("Feedback") {
            Label("Vibration")
            Segmented(listOf(0 to "Off", 1 to "Light", 2 to "Medium", 3 to "Strong"), level) {
                level = it
                prefs.sp.edit().putInt(Prefs.VIBRATION, it).apply()
                haptics.strength = it
                haptics.keyDown()
            }
            Hint("Nothing? Turn on Touch feedback in system settings.")
            SwitchRow("Feel the swipe", "Ticks as you pass keys and corners.", Prefs.SWIPE_FEEL, prefs.swipeFeel)
            SwitchRow("Word tick", "A light buzz when a swipe is read.", Prefs.WORD_TICK, prefs.wordTick)
            SwitchRow("Swipe trails", "Show each thumb's path.", Prefs.TRAILS, prefs.trails)
            SwitchRow("Key popup", "Show the letter above your finger.", Prefs.KEY_PREVIEW, prefs.keyPreview)
        }
    }

    @Composable
    private fun TimingGroup() {
        Group("Timing") {
            SliderRow("Long-press delay", null, prefs.longPressMs, 100..700, 10, " ms", Prefs.LONG_PRESS_MS)
            SliderRow(
                "Pause inside a word",
                "How long both thumbs can lift mid-word.",
                prefs.graceMs, 0..300, 10, " ms", Prefs.GRACE_MS,
            )
            Spacer(Modifier.height(4.dp))
        }
    }

    @Composable
    private fun WordsGroup() {
        var confirm by remember { mutableStateOf(false) }
        Group("Words") {
            SwitchRow("Auto-capitalization", null, Prefs.AUTO_CAPS, prefs.autoCaps)
            SwitchRow("Double-space period", null, Prefs.DOUBLE_SPACE, prefs.doubleSpacePeriod)
            SwitchRow("Autocorrect tapped words", null, Prefs.AUTOCORRECT, prefs.autocorrect)
            SwitchRow("Next-word suggestions", null, Prefs.NEXT_WORDS, prefs.nextWords)
            SwitchRow("Block offensive words", null, Prefs.BLOCK_OFFENSIVE, prefs.blockOffensive)
            SwitchRow("Learn new words", "Words typed twice are added.", Prefs.LEARN, prefs.learn)
            ActionRow("Forget learned words", "Clears added and removed words, and where your thumbs land.") { confirm = true }
        }
        if (confirm) {
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("Forget learned words?") },
                text = { Text("Added words, word counts, word pairs, removed suggestions and where your thumbs land are cleared.") },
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

    /**
     * The language model. The app can't download (no internet permission), so "Download" opens
     * the link in the browser and "Import" takes the downloaded file.
     */
    @Composable
    private fun ModelGroup() {
        @Suppress("UNUSED_VARIABLE") val tick = lmTick // redraw on changes
        var confirm by remember { mutableStateOf(false) }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                Lm.import(this, uri) { err ->
                    Toast.makeText(this, err ?: "Installed", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val latest = Lm.KNOWN.first()
        val installed = Lm.installed
        val status = when (Lm.state) {
            Lm.State.MISSING -> "Not installed · ${latest.bytes / 1_000_000} MB"
            Lm.State.INSTALLING -> "Installing…"
            Lm.State.LOADING -> "Loading…"
            Lm.State.READY -> buildString {
                append(installed?.label ?: "Ready")
                if (Lm.msPerWord > 0f) append(" · %.0f ms per word".format(Lm.msPerWord)) else append(" · ready")
            }
            Lm.State.FAILED -> "Couldn't load: ${Lm.error}"
        }
        val busy = Lm.state == Lm.State.INSTALLING || Lm.state == Lm.State.LOADING
        @Composable
        fun StatusRow(text: String, content: @Composable () -> Unit) = Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            content()
        }
        @Composable
        fun GetButtons() {
            TextButton(onClick = {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(latest.url)))
            }, enabled = !busy) { Text("Download") }
            Spacer(Modifier.width(4.dp))
            OutlinedButton(onClick = { pick.launch(arrayOf("application/zip", "application/octet-stream")) }, enabled = !busy) {
                Text("Import…")
            }
        }
        Group("Language model") {
            Label("Reads what you typed to pick words")
            StatusRow(status) {
                if (installed != null && Lm.state != Lm.State.INSTALLING) {
                    TextButton(onClick = { confirm = true }, enabled = !busy) { Text("Remove") }
                } else {
                    GetButtons()
                }
            }
            if (installed == null) {
                Hint(
                    if (Lm.outdated) "This version needs the new model: download it in your browser, then import the file."
                    else "Download it in your browser, then import the file.",
                )
            } else if (installed.name != latest.name && Lm.state != Lm.State.INSTALLING) {
                // An older package still works; importing the new one replaces it.
                StatusRow("Newer: ${latest.label} · ${latest.bytes / 1_000_000} MB") { GetButtons() }
            }
        }
        if (confirm) {
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("Remove the language model?") },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = false
                        Lm.remove(this)
                    }) { Text("Remove") }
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
            SwitchRow("Record swipes", "Only swipes, only on this phone.", Prefs.RECORD_SWIPES, prefs.recordSwipes)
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
            ActionRow("Collect test swipes", "Swipe set phrases to test the decoder.", destructive = false) {
                startActivity(Intent(this@SettingsActivity, CollectActivity::class.java))
            }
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
    private fun Group(title: String?, note: String? = null, content: @Composable ColumnScope.() -> Unit) {
        if (title != null) {
            Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                if (note != null) {
                    Text(
                        note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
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
        // Follow changes made elsewhere, e.g. on the keyboard open over the test box.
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
    private fun ActionRow(title: String, summary: String?, destructive: Boolean = true, onClick: () -> Unit) {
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
            if (summary != null) {
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
