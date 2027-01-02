// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import com.ichi2.anki.R
import com.ichi2.anki.common.utils.dp

// The widgets the time budget dialogs are built from, shared by the time budget dialog and the
// deck overrides dialog it opens.

/** The padding the dialogs lay out with. */
internal val Context.timeBudgetPadding: Int
    get() = 16.dp.toPx(this)

/** The width of a number field, which holds at most four digits. */
internal val Context.numberFieldWidth: Int
    get() = 72.dp.toPx(this)

internal fun Context.paragraph(value: String) =
    TextView(this).apply {
        text = value
        setPadding(0, timeBudgetPadding / 4, 0, timeBudgetPadding / 4)
    }

/** Faded explanatory text below the setting it describes. */
internal fun Context.helpText(
    @StringRes help: Int,
) = paragraph(getString(help)).apply { alpha = HELP_ALPHA }

internal fun Context.numberField(value: Int) =
    EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        setText(value.toString())
        gravity = Gravity.END
        setSelectAllOnFocus(true)
    }

internal fun Context.row() =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

/** A label and a number field side by side, with [help] below them if given. */
internal fun Context.labelledField(
    label: String,
    @StringRes help: Int?,
    field: View,
): View {
    val column = column()
    val row = row()
    row.addView(paragraph(label), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    row.addView(field, LinearLayout.LayoutParams(numberFieldWidth, WRAP_CONTENT))
    column.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    if (help != null) {
        column.addView(helpText(help))
    }
    return column
}

/** A line of text in the accent colour that shows or hides a section. */
internal fun Context.sectionToggle(onClick: () -> Unit) =
    TextView(this).apply {
        setPadding(0, timeBudgetPadding, 0, timeBudgetPadding / 2)
        setTextColor(
            context.obtainStyledAttributes(intArrayOf(android.R.attr.colorAccent)).let {
                val colour = it.getColor(0, currentTextColor)
                it.recycle()
                colour
            },
        )
        setOnClickListener { onClick() }
    }

/**
 * A [content] that is hidden until the line above it, with [title] and an arrow, is tapped.
 *
 * @param openTitle shown in place of [title] while it is open
 */
internal class CollapsibleSection(
    context: Context,
    private val title: String,
    private val content: View,
    private val openTitle: String = title,
) {
    val toggle: TextView =
        context.sectionToggle { isOpen = !isOpen }.apply {
            gravity = Gravity.CENTER_VERTICAL
            // the arrow is black otherwise, which can't be seen in dark mode
            TextViewCompat.setCompoundDrawableTintList(this, textColors)
        }

    var isOpen: Boolean = false
        set(value) {
            field = value
            content.isVisible = value
            toggle.text = if (value) openTitle else title
            val arrow = if (value) R.drawable.ic_expand_less_black_24dp else R.drawable.ic_expand_more_black_24dp_xml
            toggle.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, arrow, 0)
        }

    init {
        isOpen = false
    }
}

/** A borderless icon button of the minimum touchable size, faded while disabled. */
internal fun Context.iconButton(
    @DrawableRes icon: Int,
    description: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = ImageButton(this).apply {
    setImageResource(icon)
    // several of the icons are black: use the theme's text colour so they show in dark mode
    setColorFilter(TextView(context).currentTextColor)
    contentDescription = description
    background = null
    isEnabled = enabled
    alpha = if (enabled) 1f else FADED_ALPHA
    minimumWidth = 48.dp.toPx(context)
    minimumHeight = 48.dp.toPx(context)
    setOnClickListener { onClick() }
}

/** Explanations and the names of a deck's settings. */
internal const val HELP_ALPHA = 0.7f

/** Settings that do not apply while a switch is off. */
internal const val DISABLED_ROW_ALPHA = 0.5f

/** A desired retention that comes from the deck's preset or the deck above, which can still be changed. */
internal const val INHERITED_ALPHA = 0.5f

/** A button that cannot be used, or the cog of a deck that is studied every day. */
internal const val FADED_ALPHA = 0.3f

/** The field's number held to [[min], [max]], or [fallback] while it holds something else. */
internal fun EditText.intOr(
    fallback: Int,
    min: Int,
    max: Int,
): Int =
    text
        .toString()
        .trim()
        .toIntOrNull()
        ?.coerceIn(min, max) ?: fallback

/** A limit on a card's reviews, which shows ∞ while it is empty: no limit. */
internal fun Context.reviewCapField(cap: Int): EditText =
    numberField(cap).apply {
        if (cap !in 1..MAX_REVIEWS_LIMIT) setText("")
        hint = "∞"
        // ∞ is a value here, so it is not faded as hints are
        setHintTextColor(currentTextColor)
    }

/** The limit in a [reviewCapField], or null after flagging the field. */
internal fun EditText.reviewCap(label: String): Int? {
    if (text.isNotBlank()) return intIn(label, 1, MAX_REVIEWS_LIMIT)
    error = null
    return NO_REVIEW_CAP
}

/** A number in [[min], [max]], or null after flagging the field. */
internal fun EditText.intIn(
    label: String,
    min: Int,
    max: Int,
): Int? {
    val value = text.toString().trim().toIntOrNull()
    if (value == null || value < min || value > max) {
        error = context.getString(R.string.time_budget_out_of_range, label, min, max)
        requestFocus()
        return null
    }
    error = null
    return value
}
