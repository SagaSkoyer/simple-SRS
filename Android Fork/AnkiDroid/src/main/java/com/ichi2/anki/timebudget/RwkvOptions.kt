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

/** Whether the study screen shows each card's predicted recall. */
const val SHOW_RETRIEVABILITY_KEY = "showRetrievability"

/** A switch that overrides how every deck is studied while it is on; see rslib/src/scheduler/time_budget. */
const val ENDLESS_MODE_KEY = "endlessMode"

const val ENDLESS_CAPS_KEY = "endlessReviewCaps"

/** The highest cap that can be entered. */
const val MAX_ENDLESS_CAP = 99

/** Stored for no limit, which is shown as ∞. */
const val NO_ENDLESS_CAP = 99_999

/** How many times a card may be answered per day in the endless (∞) mode. [NO_ENDLESS_CAP] is no limit. */
data class EndlessCaps(
    /** On the day the card was introduced, counting its introduction. */
    val firstDay: Int = NO_ENDLESS_CAP,
    /** On every day after that. */
    val laterDays: Int = NO_ENDLESS_CAP,
)

fun Collection.showRetrievability(): Boolean = config.get<Boolean>(SHOW_RETRIEVABILITY_KEY) ?: false

fun Collection.setShowRetrievability(show: Boolean) {
    config.set(SHOW_RETRIEVABILITY_KEY, show)
}

fun Collection.endlessMode(): Boolean = config.get<Boolean>(ENDLESS_MODE_KEY) ?: false

fun Collection.setEndlessMode(on: Boolean) {
    config.set(ENDLESS_MODE_KEY, on)
}

fun Collection.endlessCaps(): EndlessCaps {
    val data = config.getObject(ENDLESS_CAPS_KEY, JSONObject())

    // older versions stored 0 for no limit
    fun cap(key: String) = data.optInt(key, 0).let { if (it == 0) NO_ENDLESS_CAP else it }
    return EndlessCaps(firstDay = cap("firstDay"), laterDays = cap("laterDays"))
}

fun Collection.setEndlessCaps(caps: EndlessCaps) {
    config.set(ENDLESS_CAPS_KEY, JSONObject().put("firstDay", caps.firstDay).put("laterDays", caps.laterDays))
}

fun Collection.rwkvOptionsJson(): JSONObject = config.getObject(RWKV_OPTIONS_KEY, JSONObject())

fun Collection.loadRwkvOptions(): RwkvOptions = RwkvOptions.fromJson(rwkvOptionsJson())

fun Collection.saveRwkvOptions(options: RwkvOptions) {
    config.set(RWKV_OPTIONS_KEY, options.toJson(rwkvOptionsJson()))
}
