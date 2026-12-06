package com.qingheng.app.data.budget

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import com.qingheng.app.data.local.entity.TransactionCategory

/** Keys, legacy fallback and one-time migration rules for month-scoped budgets. */
object BudgetMonthPolicy {
    val MIGRATED = booleanPreferencesKey("month_scope_migrated_v1")

    private const val CATEGORY_PREFIX = "cat_"

    /**
     * Built-in expense categories that existed when legacy (unscoped) budget
     * keys were written. Custom categories never had legacy keys because the
     * old picker only listed the enum.
     */
    private val legacyBudgetCategories: List<TransactionCategory> =
        TransactionCategory.entries.filter {
            it != TransactionCategory.SALARY &&
                it != TransactionCategory.BONUS &&
                it != TransactionCategory.GIFT &&
                it != TransactionCategory.TRANSFER
        }

    fun totalKey(month: String) = longPreferencesKey("monthly_total_$month")

    /**
     * Category id is the catalog key (built-in enum name or custom category
     * name), so the preference spelling is unchanged for every existing
     * built-in row: `cat_FOOD_2026-11`.
     */
    fun categoryKey(month: String, categoryKey: String) =
        longPreferencesKey("$CATEGORY_PREFIX${categoryKey}_$month")

    fun categoryKey(month: String, category: TransactionCategory) =
        categoryKey(month, category.name)

    fun legacyTotalKey() = longPreferencesKey("monthly_total")

    fun legacyCategoryKey(categoryKey: String) =
        longPreferencesKey("$CATEGORY_PREFIX$categoryKey")

    fun legacyCategoryKey(category: TransactionCategory) =
        legacyCategoryKey(category.name)

    /**
     * Category keys with any stored preference for [month]. Scanning the key
     * space is what lets a custom parent category hold a budget: the set is
     * no longer limited to the enum. Values are read through [categoryKey],
     * so a key with a malformed/zero value is simply absent from settings.
     */
    fun storedCategoryKeys(prefs: Preferences, month: String): List<String> {
        val suffix = "_$month"
        return prefs.asMap().keys.mapNotNull { key ->
            val name = key.name
            if (!name.startsWith(CATEGORY_PREFIX) || !name.endsWith(suffix)) {
                null
            } else {
                name.removePrefix(CATEGORY_PREFIX)
                    .removeSuffix(suffix)
                    .takeIf { it.isNotEmpty() }
            }
        }.distinct()
    }

    /**
     * Months that currently store a budget for exactly [categoryKey]. Used when
     * a custom category is renamed or deleted so its month-scoped preferences
     * move/disappear with it instead of becoming invisible orphan keys.
     */
    fun storedMonthsForCategory(prefs: Preferences, categoryKey: String): List<String> {
        val prefix = "$CATEGORY_PREFIX${categoryKey}_"
        return prefs.asMap().keys.mapNotNull { key ->
            val name = key.name
            if (!name.startsWith(prefix)) return@mapNotNull null
            name.removePrefix(prefix).takeIf { BudgetMonth.isValid(it) }
        }.distinct()
    }

    fun settings(prefs: Preferences, month: String): BudgetSettings {
        val total = (prefs[totalKey(month)] ?: 0L).coerceAtLeast(0L)
        val perCategory = storedCategoryKeys(prefs, month).mapNotNull { categoryKey ->
            val value = prefs[categoryKey(month, categoryKey)] ?: 0L
            if (value > 0L) categoryKey to value else null
        }.toMap()
        return BudgetSettings(monthlyTotalCents = total, perCategory = perCategory)
    }

    fun legacySettings(prefs: Preferences): BudgetSettings {
        val total = (prefs[legacyTotalKey()] ?: 0L).coerceAtLeast(0L)
        val perCategory = legacyBudgetCategories.mapNotNull { category ->
            val value = prefs[legacyCategoryKey(category)] ?: 0L
            if (value > 0L) category.name to value else null
        }.toMap()
        return BudgetSettings(monthlyTotalCents = total, perCategory = perCategory)
    }

    /**
     * Before migration is marked, the current month may still be served by the
     * legacy global keys. After the marker is set, an intentionally cleared month
     * must stay empty; it must not resurrect old values.
     */
    fun settingsWithLegacyFallback(
        prefs: Preferences,
        month: String,
        currentMonth: String,
    ): BudgetSettings {
        val scoped = settings(prefs, month)
        if (hasScopedValues(prefs, month)) return scoped
        if (month == currentMonth && prefs[MIGRATED] != true) return legacySettings(prefs)
        return scoped
    }

    /** Distinguishes "never set" from an intentional clear (key present with 0). */
    fun hasScopedValues(prefs: Preferences, month: String): Boolean =
        prefs[totalKey(month)] != null || storedCategoryKeys(prefs, month).isNotEmpty()

    /** Values to copy into the current month; legacy keys are intentionally kept. */
    fun migratedValues(prefs: Preferences, currentMonth: String): Map<Preferences.Key<Long>, Long> {
        if (prefs[MIGRATED] == true) return emptyMap()
        val out = linkedMapOf<Preferences.Key<Long>, Long>()
        val total = prefs[legacyTotalKey()] ?: 0L
        if (total > 0L && prefs[totalKey(currentMonth)] == null) {
            out[totalKey(currentMonth)] = total
        }
        legacyBudgetCategories.forEach { category ->
            val value = prefs[legacyCategoryKey(category)] ?: 0L
            if (value > 0L && prefs[categoryKey(currentMonth, category)] == null) {
                out[categoryKey(currentMonth, category)] = value
            }
        }
        return out
    }
}
