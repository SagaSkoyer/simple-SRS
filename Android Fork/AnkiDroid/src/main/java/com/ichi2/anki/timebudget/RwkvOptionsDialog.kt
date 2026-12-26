// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.R
import com.ichi2.anki.common.utils.dp
import com.ichi2.anki.launchCatchingTask

/**
 * The RWKV settings that are not part of a time budget. The Android counterpart of
 * RwkvOptionsDialog in qt/aqt/rwkv_options.py.
 *
 * @param onSaved called after the options were saved, eg. to refresh the deck list
 */
fun FragmentActivity.showRwkvOptionsDialog(onSaved: () -> Unit) {
    launchCatchingTask {
        val options = withCol { loadRwkvOptions() }
        val padding = 16.dp.toPx(this@showRwkvOptionsDialog)
        // the value of allDecks for each entry of the dropdown
        val choices = listOf(true to R.string.rwkv_due_cards_rwkv, false to R.string.rwkv_due_cards_fsrs)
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
        val content =
            LinearLayout(this@showRwkvOptionsDialog).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(padding, padding / 2, padding, 0)
                addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(dueCards, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
        AlertDialog
            .Builder(this@showRwkvOptionsDialog)
            .setTitle(R.string.rwkv_options_title)
            .setView(content)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val allDecks = choices[dueCards.selectedItemPosition].first
                launchCatchingTask {
                    withCol { saveRwkvOptions(RwkvOptions(allDecks = allDecks)) }
                    onSaved()
                }
            }.setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
