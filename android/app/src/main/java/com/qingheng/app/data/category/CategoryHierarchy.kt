package com.qingheng.app.data.category

/**
 * Pure helpers for the two-level category catalog.
 *
 * The catalog store owns storage and validation; these functions only answer
 * "which key does this transaction belong to for aggregation" and "which keys
 * does a filter for this category cover". They never read Android state, so
 * ViewModels and unit tests can share exactly one rule.
 *
 * A missing or deleted category always resolves to its own key instead of
 * being dropped: historical rows that point at a category this device no
 * longer knows must still appear in the ledger and in totals.
 */
object CategoryHierarchy {

    /** Active top-level categories, in catalog order (built-ins first, then custom). */
    fun topLevel(categories: List<CategoryDefinition>): List<CategoryDefinition> =
        categories.filter { !it.isDeleted && it.parentId == null }

    /** Active direct children of [parentKey]; empty when it is not a top-level category. */
    fun childrenOf(
        categories: List<CategoryDefinition>,
        parentKey: String,
    ): List<CategoryDefinition> {
        val parent = categories.firstOrNull {
            !it.isDeleted && it.id == parentKey && it.parentId == null
        } ?: return emptyList()
        return categories.filter { !it.isDeleted && it.parentId == parent.id }
    }

    fun hasChildren(categories: List<CategoryDefinition>, categoryKey: String): Boolean =
        childrenOf(categories, categoryKey).isNotEmpty()

    /**
     * Top-level ancestor of [categoryKey]. A top-level category maps to
     * itself, a child to its parent (only one level is allowed), and an
     * unknown/deleted key stays itself.
     */
    fun topLevelKeyOf(categories: List<CategoryDefinition>, categoryKey: String): String {
        val target = categories.firstOrNull { !it.isDeleted && it.id == categoryKey }
            ?: return categoryKey
        val parentId = target.parentId ?: return target.id
        val parent = categories.firstOrNull {
            !it.isDeleted && it.id == parentId && it.parentId == null
        } ?: return target.id
        return parent.id
    }

    /**
     * The exact set of category keys a filter selection covers.
     *
     * Selecting a top-level category means the whole branch (its own rows plus
     * every child), matching the stats donut and the budget rollup. Selecting
     * a child means only that child. `null` means "all categories".
     */
    fun filterKeysFor(
        categories: List<CategoryDefinition>,
        selectedKey: String?,
    ): Set<String>? {
        if (selectedKey == null) return null
        return keysForOne(categories, selectedKey)
    }

    /**
     * Union of [filterKeysFor] for a multi-select. Selecting several parents
     * keeps every branch they cover; selecting a parent together with one of
     * its children is the same set as selecting the parent alone. `null` (or
     * an empty selection) means "all categories".
     */
    fun filterKeysForAll(
        categories: List<CategoryDefinition>,
        selectedKeys: Collection<String>,
    ): Set<String>? {
        if (selectedKeys.isEmpty()) return null
        val keys = linkedSetOf<String>()
        selectedKeys.forEach { key -> keys += keysForOne(categories, key) }
        return keys
    }

    private fun keysForOne(
        categories: List<CategoryDefinition>,
        selectedKey: String,
    ): Set<String> {
        val target = categories.firstOrNull { !it.isDeleted && it.id == selectedKey }
            ?: return setOf(selectedKey)
        if (target.parentId != null) return setOf(target.id)
        return (listOf(target.id) + categories
            .filter { !it.isDeleted && it.parentId == target.id }
            .map { it.id })
            .toSet()
    }

    /**
     * Folds any stored budget that hangs on a child into its top-level parent,
     * so the budget UI never shows a child as an independent budget item. A
     * parent budget and a legacy child budget are summed rather than the child
     * being silently dropped.
     */
    fun foldBudgets(
        perCategory: Map<String, Long>,
        categories: List<CategoryDefinition>,
    ): Map<String, Long> {
        val folded = LinkedHashMap<String, Long>()
        perCategory.forEach { (key, cents) ->
            if (cents <= 0L) return@forEach
            val top = topLevelKeyOf(categories, key)
            folded[top] = (folded[top] ?: 0L) + cents
        }
        return folded
    }
}
