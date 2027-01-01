// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import anki.collection.OpChanges
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.DeckId
import kotlin.math.roundToInt

internal const val MAX_NEW_PER_DAY = 9999

/**
 * The most new cards a deck may introduce per day.
 * The Android counterpart of DeckNewLimit in qt/aqt/time_budget.py.
 *
 * @param preset the limit of the deck's preset
 * @param override the deck's own limit, used in place of the preset's
 * @param today a limit for today alone, used in place of both
 * @param retention the deck's desired retention in percent: its own, or its preset's
 */
data class DeckNewLimit(
    val deckId: DeckId,
    val name: String,
    val preset: Int,
    val override: Int? = null,
    val today: Int? = null,
    val retention: Int? = null,
) {
    /** The regular limit: the deck's own, or its preset's. */
    val limit: Int
        get() = override ?: preset

    val basename: String
        get() = name.substringAfterLast("::")

    /** The names of the decks above this one, outermost first. */
    val parentNames: List<String>
        get() {
            val parts = name.split("::")
            return (1 until parts.size).map { parts.take(it).joinToString("::") }
        }

    /** The deck above this one that holds it below its own limit, if any. */
    fun cappingParent(byName: Map<String, DeckNewLimit>): DeckNewLimit? =
        parentNames
            .mapNotNull { byName[it] }
            .minByOrNull { it.limit }
            ?.takeIf { it.limit < limit }
}

/** The new card limit of every normal deck, each parent directly before its subdecks. */
fun Collection.newCardLimits(): List<DeckNewLimit> {
    val presets = decks.allConfig().associateBy { it.id }
    val decksById = decks.getAllLegacy().associateBy { it.id }
    val day = sched.today
    return decks.allNamesAndIds(skipEmptyDefault = true, includeFiltered = false).map { entry ->
        val deck = decksById.getValue(entry.id)
        // a deck whose preset is missing uses the default one
        val preset = presets[deck.conf] ?: presets.getValue(1)
        DeckNewLimit(
            deckId = entry.id,
            name = entry.name,
            preset = preset.new.perDay,
            override = deck.newLimit,
            today = deck.newLimitOn(day),
            retention = deck.desiredRetention ?: (preset.desiredRetention * 100).roundToInt(),
        )
    }
}

/** Gives a deck a new card limit of its own, or null to use its preset's. */
fun Collection.setNewCardLimit(
    deckId: DeckId,
    limit: Int?,
): OpChanges {
    val deck = requireNotNull(decks.getLegacy(deckId)) { "deck not found" }
    deck.newLimit = limit
    return decks.updateDict(deck)
}
