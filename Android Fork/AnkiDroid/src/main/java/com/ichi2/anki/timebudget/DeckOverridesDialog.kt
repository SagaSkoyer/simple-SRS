// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.content.Context
import android.widget.CheckBox
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.R
import java.text.DateFormatSymbols
import java.util.Calendar

/**
 * The days of the week one deck is studied on. The Android counterpart of DeckOverridesPage in
 * qt/aqt/time_budget.py.
 *
 * Nothing is saved here: [onBack] hands the overrides to the time budget dialog, which saves them
 * with the rest. Those that are not shown are kept.
 */
internal fun showDeckOverridesDialog(
    context: Context,
    deckName: String,
    overrides: DeckOverrides,
    onBack: (DeckOverrides) -> Unit,
) {
    val padding = context.timeBudgetPadding
    val studied = overrides.weekdays ?: List(WEEKDAYS) { true }
    val days =
        studied.mapIndexed { day, isStudied ->
            CheckBox(context).apply {
                text = dayName(day)
                isChecked = isStudied
            }
        }
    val content =
        context.column().apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(context.paragraph(TR.qtMiscTimeBudgetWeekdays()))
            days.forEach { addView(it) }
            addView(context.paragraph(TR.qtMiscTimeBudgetHelpWeekdays()).apply { alpha = HELP_ALPHA })
        }
    AlertDialog
        .Builder(context)
        .setTitle(context.getString(R.string.time_budget_overrides_for, deckName))
        .setView(ScrollView(context).apply { addView(content) })
        .setPositiveButton(R.string.time_budget_overrides_back) { _, _ ->
            val week = days.map { it.isChecked }
            onBack(overrides.copy(weekdays = week.takeIf { false in it }))
        }
        // the desktop page has no Cancel, but dismissing a dialog has to mean something:
        // discarding this deck's edits, which the time budget dialog has not been told of
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}

/** The short name of a day of the week, 0 being Monday as in the backend. */
private fun dayName(day: Int): String {
    // shortWeekdays is indexed by Calendar.SUNDAY..SATURDAY (1..7), with 0 unused
    val weekdays = DateFormatSymbols.getInstance().shortWeekdays
    val index = if (day == WEEKDAYS - 1) Calendar.SUNDAY else day + Calendar.MONDAY
    return weekdays.getOrNull(index)?.takeIf { it.isNotEmpty() } ?: (day + 1).toString()
}
