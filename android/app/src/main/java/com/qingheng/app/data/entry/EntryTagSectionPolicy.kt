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
