package io.github.theepicflyer.butterfly.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.HorizontalScrollView
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import io.github.theepicflyer.butterfly.R
import kotlin.math.roundToInt

/**
 * Logins (and cards, addresses) offered by the phone's autofill service, over the words' part of
 * the suggestion bar. Each chip is drawn by the system for the password manager: the keyboard
 * gives it room but can't see what it says or tap it.
 */
@SuppressLint("ViewConstructor")
class AutofillChips(context: Context) : HorizontalScrollView(context) {
    private val row = Row(context)

    /** The split's empty middle, in this view's coordinates: chips skip it (until scrolled). */
    var gap: Pair<Int, Int>? = null
        set(value) { if (field != value) { field = value; row.requestLayout() } }

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        visibility = GONE
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    val isEmpty: Boolean get() = row.childCount == 0

    fun setChips(chips: List<View>) {
        row.removeAllViews()
        for (c in chips) row.addView(c)
        scrollTo(0, 0)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        clipChips()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        clipChips()
    }

    /** Chips are surfaces above the keyboard's window, so scrolled ones aren't clipped to this view by themselves. */
    private fun clipChips() {
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i)
            c.clipBounds = Rect(scrollX - c.left, -c.top, scrollX + width - c.left, height - c.top)
        }
    }

    private inner class Row(context: Context) : ViewGroup(context) {
        private val space = (6 * resources.displayMetrics.density).roundToInt()
        private var lefts = IntArray(0)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = MeasureSpec.getSize(heightMeasureSpec)
            lefts = IntArray(childCount)
            var x = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                measureChild(c, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
                gap?.let { (from, to) -> if (x + c.measuredWidth > from && x < to) x = to }
                lefts[i] = x
                x += c.measuredWidth + space
            }
            setMeasuredDimension(maxOf(0, x - space), h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val top = (b - t - c.measuredHeight) / 2
                c.layout(lefts[i], top, lefts[i] + c.measuredWidth, top + c.measuredHeight)
            }
        }
    }

    companion object {
        private const val HEIGHT_DP = 32
        private const val MAX_WIDTH_DP = 220
        private const val MAX_CHIPS = 6

        fun heightPx(context: Context) = (HEIGHT_DP * context.resources.displayMetrics.density).roundToInt()

        /** What the keyboard asks the autofill service for; null if the system draws no chips this library can style. */
        @RequiresApi(Build.VERSION_CODES.R)
        fun request(context: Context, theme: KeyboardTheme, uiExtras: Bundle): InlineSuggestionsRequest? {
            if (UiVersions.INLINE_UI_VERSION_1 !in UiVersions.getVersions(uiExtras)) return null
            val density = context.resources.displayMetrics.density
            val h = heightPx(context)
            val spec = InlinePresentationSpec.Builder(Size(h, h), Size((MAX_WIDTH_DP * density).roundToInt(), h))
                .setStyle(UiVersions.newStylesBuilder().addStyle(style(context, theme)).build())
                .build()
            return InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(MAX_CHIPS).build()
        }

        /** Chips like the paste button. */
        @RequiresApi(Build.VERSION_CODES.R)
        internal fun style(context: Context, theme: KeyboardTheme): InlineSuggestionUi.Style {
            fun px(dp: Int) = (dp * context.resources.displayMetrics.density).roundToInt()
            val chip = ViewStyle.Builder()
                .setBackground(Icon.createWithResource(context, R.drawable.chip).setTint(theme.key))
                .setPadding(px(10), 0, px(10), 0)
                .build()
            return InlineSuggestionUi.newStyleBuilder()
                .setChipStyle(chip)
                .setSingleIconChipStyle(chip)
                .setTitleStyle(
                    TextViewStyle.Builder().setTextColor(theme.text).setTextSize(14f).setLayoutMargin(px(4), 0, px(4), 0).build(),
                )
                .setSubtitleStyle(
                    TextViewStyle.Builder().setTextColor(theme.textDim).setTextSize(12f).setLayoutMargin(0, 0, px(4), 0).build(),
                )
                .build()
        }
    }
}
