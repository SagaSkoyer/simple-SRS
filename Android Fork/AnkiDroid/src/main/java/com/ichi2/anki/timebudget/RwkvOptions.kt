// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import com.ichi2.anki.libanki.Collection
import org.json.JSONObject

/**
 * RWKV settings that apply outside of time budgets.
 *
 * With [allDecks], the cards due in a deck that no time budget covers are those with a predicted
 * recall below the deck's desired retention, within its usual daily limits. The
 * scheduling is done by the backend (rslib/src/scheduler/rwkv_options.rs); this file only reads
 * and writes the settings, which live in the collection config under [RWKV_OPTIONS_KEY] and so
 * sync with the desktop app. Keep the format in step with qt/aqt/rwkv_options.py.
 */
const val RWKV_OPTIONS_KEY = "rwkvOptions"

/** The cards picked today, if they are only picked once per day. */
const val PULLED_TODAY_KEY = "rwkvPulledToday"

data class RwkvOptions(
    /** Pick every deck's due cards by predicted recall, not only in decks with a time budget. */
    val allDecks: Boolean = false,
    /**
     * Pick them once, at the first session of the day, instead of as cards are answered. Asked in
     * the onboarding.
     */
    val oncePerDay: Boolean = false,
) {
    /**
     * Writes these options into [original], so keys this version does not know about (eg. added
     * by a newer desktop version) are kept.
     */
    fun toJson(original: JSONObject = JSONObject()): JSONObject =
        JSONObject(original.toString()).put("allDecks", allDecks).put("oncePerDay", oncePerDay)

    companion object {
        fun fromJson(data: JSONObject): RwkvOptions =
            RwkvOptions(
                allDecks = data.optBoolean("allDecks", false),
                oncePerDay = data.optBoolean("oncePerDay", false),
            )
    }
}

fun Collection.rwkvOptionsJson(): JSONObject = config.getObject(RWKV_OPTIONS_KEY, JSONObject())

fun Collection.loadRwkvOptions(): RwkvOptions = RwkvOptions.fromJson(rwkvOptionsJson())

fun Collection.saveRwkvOptions(options: RwkvOptions) {
    config.set(RWKV_OPTIONS_KEY, options.toJson(rwkvOptionsJson()))
}
