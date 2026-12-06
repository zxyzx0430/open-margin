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

/**
 * One flat option for the edit form's single-select category dropdown.
 *
 * [parentName] keeps the two-level catalog readable in a flat list without
 * inventing a second display-name resolver: the UI translates [name] and
 * [parentName] separately, so English mode still shows English labels.
 */
internal data class CategoryChoice(
    val key: String,
    val name: String,
    val parentName: String? = null,
)

/**
 * Builds the edit form's category options from the live catalog.
 *
 * Only active categories are offered (AC-27: a deleted category must disappear
 * from every selector). A top-level category is followed by its children. When
 * [selectedKey] is not an active catalog entry (the bill still points at a
 * deleted/unknown key), it is appended unchanged so opening the editor never
 * rewrites the stored category (AC-35).
 */
internal fun buildCategoryChoices(
    categories: List<CategoryDefinition>,
    selectedKey: String? = null,
    displayNameOf: (String) -> String = { key ->
        categories.firstOrNull { it.id == key }?.name ?: key
    },
): List<CategoryChoice> {
    val choices = buildList {
        for (parent in CategoryHierarchy.topLevel(categories)) {
            add(CategoryChoice(parent.id, displayNameOf(parent.id)))
            CategoryHierarchy.childrenOf(categories, parent.id).forEach { child ->
                add(
                    CategoryChoice(
                        key = child.id,
                        name = displayNameOf(child.id),
                        parentName = displayNameOf(parent.id),
                    ),
                )
            }
        }
    }
    val missing = selectedKey?.takeIf { key ->
        key.isNotBlank() && choices.none { it.key == key }
    }
    return if (missing == null) {
        choices
    } else {
        choices + CategoryChoice(missing, displayNameOf(missing))
    }
}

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
