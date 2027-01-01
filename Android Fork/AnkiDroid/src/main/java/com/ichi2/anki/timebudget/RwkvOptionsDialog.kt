// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.content.Context
import android.text.InputFilter
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.text.buildSpannedString
import androidx.core.text.inSpans
import androidx.fragment.app.FragmentActivity
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.R
import com.ichi2.anki.common.utils.dp
import com.ichi2.anki.launchCatchingTask

/**
 * The RWKV settings that are not part of a time budget, and a link to the first-use questions. The Android counterpart of
 * RwkvOptionsDialog in qt/aqt/rwkv_options.py.
 *
 * @param onSaved called after the options were saved, eg. to refresh the deck list
 */
fun FragmentActivity.showRwkvOptionsDialog(onSaved: () -> Unit) {
    launchCatchingTask {
        val (options, endless, caps) = withCol { Triple(loadRwkvOptions(), endlessMode(), endlessCaps()) }
        val showsRecall = withCol { showRetrievability() }
        val padding = 16.dp.toPx(this@showRwkvOptionsDialog)
        // the value of allDecks for each entry of the dropdown
        val choices = listOf(true to R.string.rwkv_due_cards_rwkv, false to R.string.onboarding_fsrs)
        val dueCards =
            Spinner(this@showRwkvOptionsDialog).apply {
                id = View.generateViewId()
                adapter =
                    ArrayAdapter(
                        this@showRwkvOptionsDialog,
                        android.R.layout.simple_spinner_item,
                        choices.map { (_, label) -> getString(label) },
                    ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
                setSelection(choices.indexOfFirst { (allDecks, _) -> allDecks == options.allDecks })
            }
        val label =
            TextView(this@showRwkvOptionsDialog).apply {
                setText(R.string.rwkv_due_cards)
                labelFor = dueCards.id
            }
        val row =
            LinearLayout(this@showRwkvOptionsDialog).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(dueCards, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
        lateinit var dialog: AlertDialog
        val redoOnboarding =
            object : ClickableSpan() {
                override fun onClick(widget: View) {
                    // closed first, as the answers replace the settings shown here
                    dialog.dismiss()
                    OnboardingDialog.show(this@showRwkvOptionsDialog)
                }
            }
        val link =
            TextView(this@showRwkvOptionsDialog).apply {
                text = buildSpannedString { inSpans(redoOnboarding) { append(getString(R.string.onboarding_redo)) } }
                movementMethod = LinkMovementMethod.getInstance()
                gravity = Gravity.CENTER_VERTICAL
                minHeight = 48.dp.toPx(this@showRwkvOptionsDialog)
            }
        val showRecall =
            CheckBox(this@showRwkvOptionsDialog).apply {
                text = TR.qtMiscRwkvShowRetrievability()
                isChecked = showsRecall
            }
        val endlessMode =
            CheckBox(this@showRwkvOptionsDialog).apply {
                text = TR.qtMiscRwkvEndlessMode()
                isChecked = endless
            }
        val firstDayCap = capField(caps.firstDay)
        val laterDaysCap = capField(caps.laterDays)
        val capLines =
            column().apply {
                // indented below the checkbox
                setPaddingRelative(2 * padding, 0, 0, 0)
                addView(capLine(firstDayCap, TR.qtMiscRwkvEndlessCapFirstDay()))
                addView(capLine(laterDaysCap, TR.qtMiscRwkvEndlessCapLaterDays()))
            }

        // faded while they don't apply, but they can still be set
        fun updateCapLines() {
            capLines.alpha = if (endlessMode.isChecked) 1f else DISABLED_ROW_ALPHA
        }
        updateCapLines()
        endlessMode.setOnCheckedChangeListener { _, _ -> updateCapLines() }
        val content =
            LinearLayout(this@showRwkvOptionsDialog).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padding, padding / 2, padding, 0)
                addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(link, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(showRecall, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(endlessMode, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(capLines, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        dialog =
            AlertDialog
                .Builder(this@showRwkvOptionsDialog)
                .setTitle(R.string.rwkv_options_title)
                .setView(ScrollView(this@showRwkvOptionsDialog).apply { addView(content) })
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        // set here rather than above, so the dialog stays open if a cap can't be used
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val newCaps =
                EndlessCaps(
                    firstDay = firstDayCap.cap() ?: return@setOnClickListener,
                    laterDays = laterDaysCap.cap() ?: return@setOnClickListener,
                )
            val allDecks = choices[dueCards.selectedItemPosition].first
            val newShowRecall = showRecall.isChecked
            val newEndless = endlessMode.isChecked
            dialog.dismiss()
            launchCatchingTask {
                withCol {
                    saveRwkvOptions(loadRwkvOptions().copy(allDecks = allDecks))
                    setShowRetrievability(newShowRecall)
                    setEndlessMode(newEndless)
                    setEndlessCaps(newCaps)
                }
                onSaved()
            }
        }
    }
}

/** A number field that shows ∞ while it is empty, which is no cap. */
private fun Context.capField(cap: Int): EditText =
    numberField(cap).apply {
        id = View.generateViewId()
        if (cap >= NO_ENDLESS_CAP) setText("")
        hint = "∞"
        // ∞ is a value here, so it is not faded as hints are
        setHintTextColor(currentTextColor)
        gravity = Gravity.CENTER
        filters = arrayOf(InputFilter.LengthFilter(MAX_ENDLESS_CAP.toString().length))
    }

/** The cap, or null after flagging the field if what was entered is not one. */
private fun EditText.cap(): Int? {
    val entered = text.toString().trim()
    val cap = if (entered.isEmpty()) NO_ENDLESS_CAP else entered.toIntOrNull()?.takeIf { it in 1..MAX_ENDLESS_CAP }
    error = if (cap == null) TR.qtMiscRwkvEndlessCapInvalid(MAX_ENDLESS_CAP.toString()) else null
    if (cap == null) requestFocus()
    return cap
}

/** "In ∞ mode, cap cards at [  ] reviews on …", with the field inside the sentence. */
private fun Context.capLine(
    field: EditText,
    suffix: String,
): View =
    column().apply {
        val prefix = paragraph(TR.qtMiscRwkvEndlessCap())
        prefix.labelFor = field.id
        val row = row()
        row.addView(prefix, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        row.addView(field, LinearLayout.LayoutParams(numberFieldWidth, WRAP_CONTENT))
        addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(paragraph(suffix), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
