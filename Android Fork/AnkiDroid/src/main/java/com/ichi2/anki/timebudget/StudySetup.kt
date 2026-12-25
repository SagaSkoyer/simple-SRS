// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import com.ichi2.anki.libanki.Collection
import org.json.JSONObject

/**
 * What was chosen in the onboarding, on this or another device. It lives in the collection config
 * under [STUDY_SETUP_KEY] and so syncs with the desktop app. Keep the format in step with
 * StudySetup in qt/aqt/time_budget.py; the backend reads it too (rslib/src/scheduler/time_budget).
 */
const val STUDY_SETUP_KEY = "studySetup"

data class StudySetup(
    /** Null until answered */
    val usedAnki: Boolean? = null,
    /**
     * Keep to standard AnkiDroid, with cards ordered by RWKV. Null until answered, which only
     * someone who has used Anki before does.
     */
    val standardAnki: Boolean? = null,
    /** Predict recall with FSRS instead of RWKV-Instant in time budgets */
    val useFsrs: Boolean = false,
    /** Time of each top-level deck without a budget of its own. Null gives such decks no budget. */
    val defaultMinutes: Int? = null,
) {
    /** Writes this into [original], so keys this version does not know about are kept. */
    fun toJson(original: JSONObject = JSONObject()): JSONObject =
        JSONObject(original.toString())
            .put("usedAnki", usedAnki ?: JSONObject.NULL)
            .put("standardAnki", standardAnki ?: JSONObject.NULL)
            .put("useFsrs", useFsrs)
            .put("defaultMinutes", defaultMinutes ?: JSONObject.NULL)

    companion object {
        fun fromJson(data: JSONObject): StudySetup =
            StudySetup(
                usedAnki = data.opt("usedAnki") as? Boolean,
                standardAnki = data.opt("standardAnki") as? Boolean,
                useFsrs = data.optBoolean("useFsrs", false),
                defaultMinutes = (data.opt("defaultMinutes") as? Number)?.toInt(),
            )
    }
}

private fun Collection.studySetupJson(): JSONObject = config.getObject(STUDY_SETUP_KEY, JSONObject())

fun Collection.loadStudySetup(): StudySetup = StudySetup.fromJson(studySetupJson())

fun Collection.saveStudySetup(setup: StudySetup) {
    config.set(STUDY_SETUP_KEY, setup.toJson(studySetupJson()))
}
