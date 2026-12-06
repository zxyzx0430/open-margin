package com.qingheng.app.data.settings

import com.qingheng.app.data.local.entity.TransactionCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C5: corrupt rule JSON used to degrade to an empty map with no signal. The
 * pure parsers must distinguish "nothing stored" from "could not parse".
 */
class SettingsPreferencesParseTest {

    @Test
    fun corruptMerchantRulesAreFlaggedInsteadOfLookingEmpty() {
        val parsed = parseMerchantRulesJson("""{"星巴克":""")

        assertTrue(parsed.corrupt)
        assertTrue(parsed.rules.isEmpty())
    }

    @Test
    fun corruptLearningJsonIsFlagged() {
        val parsed = parseCategoryLearningJson("""{"counts": [1, 2]""")

        assertTrue(parsed.corrupt)
        assertTrue(parsed.counts.isEmpty())
        assertTrue(parsed.disabled.isEmpty())
    }

    @Test
    fun validRulesStillParseWithoutACorruptionFlag() {
        val parsed = parseMerchantRulesJson("""{"星巴克":"FOOD"}""")

        assertFalse(parsed.corrupt)
        assertEquals(TransactionCategory.FOOD, parsed.rules["星巴克"])
    }

    @Test
    fun validLearningDataStillParsesWithoutACorruptionFlag() {
        val parsed = parseCategoryLearningJson(
            """{"counts":{"星巴克":{"FOOD":3}},"disabled":["瑞幸"]}""",
        )

        assertFalse(parsed.corrupt)
        assertEquals(3, parsed.counts["星巴克"]?.get(TransactionCategory.FOOD))
        assertEquals(setOf("瑞幸"), parsed.disabled)
    }

    @Test
    fun absentValueIsNotCorruption() {
        assertFalse(parseMerchantRulesJson(null).corrupt)
        assertFalse(parseMerchantRulesJson("").corrupt)
        assertFalse(parseCategoryLearningJson(null).corrupt)
    }

    @Test
    fun unknownCategoryIsSkippedButJsonIsStillReadable() {
        val parsed = parseMerchantRulesJson("""{"星巴克":"NOT_A_CATEGORY","瑞幸":"FOOD"}""")

        assertFalse(parsed.corrupt)
        assertEquals(mapOf("瑞幸" to TransactionCategory.FOOD), parsed.rules)
    }
}
