package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.category.CategoryHierarchy

/**
 * View state for the two-level category picker in the entry form.
 *
 * The picker intentionally allows a parent-only selection: when a parent has
 * children, [selectedChildKey] stays null and the children are offered as an
 * optional refinement. Nothing here ever replaces the user's choice with a
 * child, so the value that gets saved is exactly the key the user tapped.
 */
internal data class CategoryPickerState(
    /** Active top-level categories in catalog order: the first level of the picker. */
    val topLevel: List<CategoryDefinition>,
    /** Top-level category that should look selected, or null for an unknown key. */
    val selectedParentKey: String?,
    /** Selected child key, or null when the parent itself is selected / unknown. */
    val selectedChildKey: String?,
    /** Optional children of [selectedParentKey]; empty when the parent has none. */
    val childOptions: List<CategoryDefinition>,
)

internal fun buildCategoryPickerState(
    categories: List<CategoryDefinition>,
    selectedKey: String?,
): CategoryPickerState {
    val topLevel = CategoryHierarchy.topLevel(categories)
    val selected = categories.firstOrNull { !it.isDeleted && it.id == selectedKey }
    val parentKey = when {
        selected == null -> null
        selected.parentId == null -> selected.id
        else -> selected.parentId
    }?.takeIf { key -> topLevel.any { it.id == key } }
    return CategoryPickerState(
        topLevel = topLevel,
        selectedParentKey = parentKey,
        selectedChildKey = selected?.takeIf { it.parentId != null }?.id,
        childOptions = parentKey
            ?.let { CategoryHierarchy.childrenOf(categories, it) }
            .orEmpty(),
    )
}
