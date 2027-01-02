// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import anki.collection.OpChanges
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.DeckId
import kotlin.math.roundToInt

internal const val MAX_NEW_PER_DAY = 9999

/**
 * The most new cards a deck may introduce per day, and its desired retention.
 * The Android counterpart of DeckNewLimit in qt/aqt/time_budget.py.
 *
 * @param preset the limit of the deck's preset
 * @param override the deck's own limit, used in place of the preset's
 * @param today a limit for today alone, used in place of both
 * @param presetRetention the desired retention of the deck's preset in percent
 * @param ownRetention the deck's own desired retention, used in place of the preset's
 */
data class DeckNewLimit(
    val deckId: DeckId,
    val name: String,
    val preset: Int,
    val override: Int? = null,
    val today: Int? = null,
    val presetRetention: Int = 90,
    val ownRetention: Int? = null,
) {
    /** The regular limit: the deck's own, or its preset's. */
    val limit: Int
        get() = override ?: preset

    /** The desired retention: the deck's own, or its preset's. */
    val retention: Int
        get() = ownRetention ?: presetRetention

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

    /** With a new [limit]. A deck with its preset's number follows the preset. */
    fun withLimit(limit: Int) = copy(override = limit.takeIf { it != preset })

    /** With a new desired retention. A deck with its preset's number follows the preset. */
    fun withRetention(percent: Int) = copy(ownRetention = percent.takeIf { it != presetRetention })
}

/**
 * The deck [did] and the subdecks that follow its desired retention: those with the same number as
 * the deck above them.
 */
fun List<DeckNewLimit>.retentionGroup(did: DeckId): Set<DeckId> {
    val edited = first { it.deckId == did }
    val group = mutableMapOf(edited.name to edited.deckId)
    // each parent comes before its subdecks
    for (deck in this) {
        if (deck.parentNames.lastOrNull() in group && deck.retention == edited.retention) {
            group[deck.name] = deck.deckId
        }
    }
    return group.values.toSet()
}

/**
 * How a deck's desired retention is shown.
 *
 * @param span the lowest and highest of the deck and the subdecks that are hidden below it
 * @param inherited whether it comes from the deck's preset or the deck above
 * @param spanIsPreset whether none of the decks in [span] has one of its own
 */
data class ShownRetention(
    val span: Pair<Int, Int>,
    val inherited: Boolean,
    val spanIsPreset: Boolean,
)

/** @param expanded the names of the decks whose subdecks are shown */
fun List<DeckNewLimit>.shownRetentions(expanded: Set<String>): Map<DeckId, ShownRetention> {
    val covered = mutableMapOf<String, MutableList<DeckNewLimit>>()
    for (deck in this) {
        // a deck shows its own only once its subdecks show theirs
        for (name in deck.parentNames.filter { it !in expanded } + deck.name) {
            covered.getOrPut(name) { mutableListOf() }.add(deck)
        }
    }
    val byName = associateBy { it.name }
    return associate { deck ->
        val decks = covered.getValue(deck.name)
        val parent = deck.parentNames.lastOrNull()?.let { byName[it] }
        deck.deckId to
            ShownRetention(
                span = decks.minOf { it.retention } to decks.maxOf { it.retention },
                // a subdeck with the same number as the deck above follows it
                inherited = deck.ownRetention == null || deck.retention == parent?.retention,
                spanIsPreset = decks.all { it.ownRetention == null },
            )
    }
}

/**
 * The new card limit and desired retention of every normal deck, each parent directly before its
 * subdecks.
 */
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
            presetRetention = (preset.desiredRetention * 100).roundToInt(),
            ownRetention = deck.desiredRetention,
        )
    }
}

/**
 * Stores the deck's own new card limit and desired retention, where null uses its preset's. The
 * preset may be used by other decks, so it is left alone.
 */
fun Collection.saveDeckLimits(limits: DeckNewLimit): OpChanges {
    val deck = requireNotNull(decks.getLegacy(limits.deckId)) { "deck not found" }
    deck.newLimit = limits.override
    deck.desiredRetention = limits.ownRetention
    return decks.updateDict(deck)
}
