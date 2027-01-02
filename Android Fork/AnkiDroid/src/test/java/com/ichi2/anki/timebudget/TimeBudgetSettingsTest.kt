// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The time budget settings format, which is shared with the desktop fork: the counterpart of
 * test_deck_overrides_round_trip in qt/tests/test_time_budget.py.
 */
class TimeBudgetSettingsTest {
    private val deckId = 1L

    private fun TimeBudgetSettings.deckJson(): JSONObject =
        toJson()
            .getJSONObject("decks")
            .getJSONObject(deckId.toString())

    /** The settings as they come back after being written and read again. */
    private fun TimeBudgetSettings.saved(): DeckBudget = TimeBudgetSettings.fromJson(toJson()).decks.getValue(deckId)

    private fun settingsWith(overrides: DeckOverrides) = TimeBudgetSettings(decks = mapOf(deckId to DeckBudget(overrides = overrides)))

    private fun JSONArray.toList(): List<Any> = (0 until length()).map { get(it) }

    @Test
    fun `a deck that overrides nothing is written without an overrides key`() {
        val settings = TimeBudgetSettings(decks = mapOf(deckId to DeckBudget()))
        assertFalse(settings.deckJson().has("overrides"), "no overrides key")
        assertEquals(DeckOverrides(), settings.saved().overrides)
    }

    @Test
    fun `only the overrides that are set are written`() {
        val overrides =
            DeckOverrides(
                minDr = 50,
                idealMax = 85,
                order = listOf(CardGroup.NEW_CARDS, CardGroup.RE_REVIEW, CardGroup.FIRST_REVIEW, CardGroup.RE_PASSED),
                weekdays = listOf(false, true, true, true, true, true, false),
            )
        val written = settingsWith(overrides).deckJson().getJSONObject("overrides")

        assertEquals(5, written.length(), "the settings that follow the shared ones are left out")
        assertEquals(50, written.getInt("minDr"))
        assertEquals(85, written.getInt("idealMax"))
        assertFalse(written.has("idealMin"), "the deck follows the shared ideal minimum")
        assertEquals(listOf("new", "reReview", "firstReview"), written.getJSONArray("order").toList())
        assertEquals(
            listOf("new", "reReview", "firstReview", "rePassed"),
            written.getJSONArray("orderWithPassed").toList(),
        )
        assertEquals(listOf(0, 30, 30, 30, 30, 30, 0), written.getJSONArray("weekdayMinutes").toList())
    }

    @Test
    fun `overrides survive a round trip`() {
        val overrides =
            DeckOverrides(
                maxPassesPerCard = 5,
                minDr = 50,
                maxDr = 90,
                idealMin = 75,
                idealMax = 85,
                order = listOf(CardGroup.NEW_CARDS, CardGroup.RE_REVIEW, CardGroup.FIRST_REVIEW, CardGroup.RE_PASSED),
                weekdays = listOf(false, true, true, true, true, true, false),
            )
        val stored = settingsWith(overrides).saved().overrides

        assertEquals(overrides, stored)
    }

    @Test
    fun `the shared ideal band defaults to 80-90 and round-trips`() {
        val defaults = TimeBudgetSettings()
        assertEquals(80 to 90, defaults.idealMin to defaults.idealMax)

        val written = TimeBudgetSettings(idealMin = 70, idealMax = 85).toJson()
        assertEquals(70, written.getInt("idealMin"))
        assertEquals(85, written.getInt("idealMax"))

        val stored = TimeBudgetSettings.fromJson(written)
        assertEquals(70 to 85, stored.idealMin to stored.idealMax)

        // a collection saved before the ideal band existed takes the defaults
        val older = TimeBudgetSettings.fromJson(JSONObject("""{"decks": {}, "minDr": 65}"""))
        assertEquals(80 to 90, older.idealMin to older.idealMax)
        assertEquals(65, older.minDr)
    }

    @Test
    fun `times for each weekday become days`() {
        fun load(week: String): Pair<Int, List<Boolean>?> {
            val budget = DeckBudget.fromJson(JSONObject("""{"minutes": 25, "overrides": {"weekdayMinutes": $week}}"""))
            return budget.minutes to budget.overrides.weekdays
        }
        assertEquals(15 to listOf(false, true, false, true, false, false, true), load("[0, 15, 0, 15, 0, 0, 15]"))
        // the longest time is kept
        assertEquals(30 to null, load("[13, 20, 20, 20, 20, 30, 30]"))
        assertEquals(25 to List(WEEKDAYS) { false }, load("[0, 0, 0, 0, 0, 0, 0]"))
        assertEquals(25 to (listOf(false) + List(6) { true }), load("[0]"))
        assertEquals(25 to null, load("\"x\""))
    }

    @Test
    fun `a partial order is filled out with the groups it leaves out`() {
        val overrides = DeckOverrides.fromJson(JSONObject().put("order", JSONArray(listOf("reReview"))))
        assertEquals(
            listOf(CardGroup.RE_REVIEW, CardGroup.RE_PASSED, CardGroup.NEW_CARDS, CardGroup.FIRST_REVIEW),
            overrides.order,
        )
    }

    @Test
    fun `the place of passed cards is kept until an older version changes the order`() {
        val order = listOf(CardGroup.RE_PASSED, CardGroup.NEW_CARDS, CardGroup.FIRST_REVIEW, CardGroup.RE_REVIEW)
        val settings = TimeBudgetSettings(order = order, newThenByRecall = true)
        val written = settings.toJson()
        assertEquals(settings, TimeBudgetSettings.fromJson(written))

        written.put("order", JSONArray(listOf("firstReview", "new", "reReview")))
        assertEquals(
            listOf(CardGroup.FIRST_REVIEW, CardGroup.NEW_CARDS, CardGroup.RE_REVIEW, CardGroup.RE_PASSED),
            TimeBudgetSettings.fromJson(written).order,
        )
    }

    @Test
    fun `per-deck keys of the older format are not overrides`() {
        val stored =
            JSONObject(
                """{"decks": {"$deckId": {"enabled": true, "minutes": 30, "minDr": 10}}}""",
            )
        assertEquals(
            DeckOverrides(),
            TimeBudgetSettings
                .fromJson(stored)
                .decks
                .getValue(deckId)
                .overrides,
        )
    }

    @Test
    fun `an override key this version does not know survives a save`() {
        // the desktop fork is where new settings land first, so saving here must not drop them
        val stored =
            JSONObject(
                """{"decks": {"$deckId": {"enabled": true, "minutes": 30,
                   "overrides": {"minDr": 50, "somethingNewer": 7}}}}""",
            )
        val loaded = TimeBudgetSettings.fromJson(stored)
        assertEquals(
            50,
            loaded.decks
                .getValue(deckId)
                .overrides.minDr,
        )

        val written =
            loaded
                .toJson()
                .getJSONObject("decks")
                .getJSONObject(deckId.toString())
                .getJSONObject("overrides")
        assertEquals(7, written.getInt("somethingNewer"), "an unknown override key is kept")
        assertEquals(50, written.getInt("minDr"))
    }

    @Test
    fun `an unknown key alone keeps the overrides object but overrides nothing`() {
        val overrides = DeckOverrides.fromJson(JSONObject().put("somethingNewer", 7))
        assertEquals(DeckOverrides(unknown = overrides.unknown), overrides, "nothing this version shows is overridden")
        assertEquals(7, settingsWith(overrides).deckJson().getJSONObject("overrides").getInt("somethingNewer"))
    }

    @Test
    fun `settings of decks that the dialog did not show are kept`() {
        val original = JSONObject("""{"decks": {}, "anUnknownSharedSetting": true}""")
        val written = TimeBudgetSettings().toJson(original)
        assertTrue(written.getBoolean("anUnknownSharedSetting"))
    }
}
