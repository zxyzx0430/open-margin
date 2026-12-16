package com.qingheng.app.data.entry

/**
 * Whether the entry form renders the tag section.
 *
 * A brand-new user has no tags at all; hiding the whole section also hides the
 * only "更多" tile, and with it the "管理标签" → "新建标签" path. As long as a
 * manager is reachable, the section therefore stays visible even at zero tags.
 * Without a manager there is nothing useful behind the tile, so the section
 * keeps its historical behavior (only shown once tags exist).
 */
internal fun shouldShowTagSection(tagCount: Int, hasTagManager: Boolean): Boolean =
    tagCount > 0 || hasTagManager

/** The two groups of the shared tag "更多" sheet, in display order. */
internal data class TagMoreOrder<T>(
    val selected: List<T>,
    val rest: List<T>,
)

/**
 * Splits tags into the "已选" group and the remaining "全部标签" group without
 * reordering either side: the sheet mirrors the inline row's display order.
 * Each tag lands in exactly one group, so the sheet never duplicates a tile.
 */
internal fun <T> tagMoreOrder(tags: List<T>, isSelected: (T) -> Boolean): TagMoreOrder<T> =
    TagMoreOrder(
        selected = tags.filter(isSelected),
        rest = tags.filterNot(isSelected),
    )

/**
 * Whether the entry form can open the tag manager from its tag "更多" sheet.
 *
 * All four callbacks are required: opening a shell that cannot create, rename,
 * delete or count usage would strand the user, so a missing callback keeps the
 * manager entry hidden instead. Shared by the new-bill and edit-bill forms.
 */
internal fun canManageTags(
    hasCreate: Boolean,
    hasRename: Boolean,
    hasDelete: Boolean,
    hasUsageCount: Boolean,
): Boolean = hasCreate && hasRename && hasDelete && hasUsageCount

/**
 * Keeps a form's selected tag names in step with a rename in the tag manager.
 * Names compare case-insensitively (the same rule used when saving), otherwise
 * saving would recreate the old tag name next to the renamed row.
 */
internal fun syncSelectedTagOnRename(
    selectedTags: List<String>,
    previousName: String,
    newName: String,
): List<String> = selectedTags.map {
    if (it.equals(previousName, ignoreCase = true)) newName else it
}

/**
 * Drops a tag deleted in the tag manager from the form's selected names so
 * saving cannot revive it (same rule as the inline tag delete).
 */
internal fun syncSelectedTagsOnDelete(
    selectedTags: List<String>,
    deletedName: String,
): List<String> = selectedTags.filterNot {
    it.equals(deletedName, ignoreCase = true)
}
