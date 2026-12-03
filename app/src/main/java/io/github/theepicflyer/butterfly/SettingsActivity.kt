package io.github.theepicflyer.butterfly

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.theepicflyer.butterfly.ime.Core
import io.github.theepicflyer.butterfly.ime.Prefs

/** Setup steps, a test field and keyboard options. */
class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var col: LinearLayout
    private val dp: Float get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Core.load(this)

        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * dp).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val scroll = ScrollView(this).apply {
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(scroll)

        text(getString(R.string.app_name), 28f, bold = true)
        text("Two-thumb swipe typing for foldables. Unfolded, the keyboard splits in half: swipe the left half with your left thumb and the right half with your right thumb, at the same time.", 15f)

        section("Set up")
        status = text("", 15f)
        button("1. Turn on Butterfly") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        button("2. Switch to Butterfly") {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }

        section("Try it")
        col.addView(EditText(this).apply {
            hint = "Tap here and swipe"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            minLines = 3
            gravity = Gravity.TOP
        }, matchWrap())

        section("How to swipe with two thumbs")
        text(
            "• Each thumb traces only the letters on its own half, in order. For \"the\": left thumb lands on T, " +
                "right thumb taps H, left thumb slides to E.\n" +
                "• Which thumb reaches its next letter first decides the order, so \"from\" and \"form\" come out right.\n" +
                "• The word ends when both thumbs are off the screen. A space is added for you.\n" +
                "• A thumb can rest on a key while the other one works (\"see\", \"people\").\n" +
                "• Folded, it is a normal keyboard: swipe with one finger, or with two thumbs.\n" +
                "• Tap a suggestion to swap the word; long-press it to never see it again.\n" +
                "• Backspace right after a swipe deletes the whole word.\n" +
                "• Slide on the space bar to move the cursor. Long-press space to switch keyboards; long-press comma for these settings.",
            14f,
        )

        section("Layout")
        val modes = listOf("auto" to "Split when unfolded", "split" to "Always split", "full" to "Never split")
        col.addView(RadioGroup(this).apply {
            for ((i, m) in modes.withIndex()) {
                addView(RadioButton(context).apply {
                    id = 1000 + i
                    text = m.second
                    isChecked = prefs.layoutMode == m.first
                })
            }
            setOnCheckedChangeListener { _, checkedId ->
                prefs.sp.edit().putString(Prefs.LAYOUT_MODE, modes[checkedId - 1000].first).apply()
            }
        }, matchWrap())
        slider("Width of each half", 25, 45, 1, prefs.splitWidth, "% of screen", Prefs.SPLIT_WIDTH)
        slider("Key height", 40, 72, 1, prefs.keyHeight, " dp", Prefs.KEY_HEIGHT)
        slider("Gap allowed with both thumbs up", 0, 300, 10, prefs.graceMs, " ms", Prefs.GRACE_MS)
        text("Within a word, both thumbs may be off the screen for this long before the word ends.", 13f)

        section("Typing")
        switch("Vibrate on key press", Prefs.VIBRATE, prefs.vibrate)
        switch("Show swipe trails", Prefs.TRAILS, prefs.trails)
        switch("Autocorrect tapped words", Prefs.AUTOCORRECT, prefs.autocorrect)
        switch("Block offensive words", Prefs.BLOCK_OFFENSIVE, prefs.blockOffensive)
        switch("Learn new words", Prefs.LEARN, prefs.learn)
        button("Forget learned words") {
            AlertDialog.Builder(this)
                .setMessage("Forget all learned words, word counts and removed suggestions?")
                .setPositiveButton("Forget") { _, _ ->
                    Core.forgetLearned(this)
                    Toast.makeText(this, "Forgotten", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        text("\nVersion ${packageManager.getPackageInfo(packageName, 0).versionName}", 12f)
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateStatus()
    }

    private fun updateStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val selected = current.startsWith("$packageName/")
        status.text = when {
            selected -> "✓ Butterfly is on and selected."
            enabled -> "✓ Butterfly is on. Now switch to it (step 2)."
            else -> "Butterfly is not turned on yet (step 1)."
        }
    }

    // ---- small view helpers ----

    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun text(s: String, sizeSp: Float, bold: Boolean = false): TextView {
        val tv = TextView(this).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        }
        col.addView(tv, matchWrap())
        return tv
    }

    private fun section(title: String) {
        text("", 6f)
        text(title, 18f, bold = true)
    }

    private fun button(label: String, onClick: () -> Unit) {
        col.addView(Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }, matchWrap())
    }

    private fun switch(label: String, key: String, value: Boolean) {
        col.addView(Switch(this).apply {
            text = label
            isChecked = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
            setOnCheckedChangeListener { _, checked -> prefs.sp.edit().putBoolean(key, checked).apply() }
        }, matchWrap())
    }

    private fun slider(label: String, min: Int, max: Int, step: Int, value: Int, unit: String, key: String) {
        val tv = text("", 15f)
        fun show(v: Int) { tv.text = "$label: $v$unit" }
        show(value)
        col.addView(SeekBar(this).apply {
            this.max = (max - min) / step
            progress = ((value - min) / step).coerceIn(0, this.max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) = show(min + p * step)
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    prefs.sp.edit().putInt(key, min + (sb?.progress ?: 0) * step).apply()
                }
            })
        }, matchWrap())
        col.addView(View(this), LinearLayout.LayoutParams(1, (6 * dp).toInt()))
    }
}
