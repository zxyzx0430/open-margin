package com.qingheng.app.data.entry

/**
 * Applies a locally persisted display order to a list of rows.
 *
 * Stored ids are stable identities (category id/key, tag row id), never display
 * names, so renaming an item cannot move it. Ids missing from [storedIds] keep
 * their incoming relative order after every known id; ids that no longer exist
 * are ignored. Duplicate ids are harmless.
 */
internal fun <T> applyStoredOrder(
    items: List<T>,
    storedIds: List<String>,
    idOf: (T) -> String,
): List<T> {
    if (storedIds.isEmpty() || items.size < 2) return items
    val storedRank = HashMap<String, Int>(storedIds.size)
    storedIds.forEachIndexed { index, id ->
        storedRank.putIfAbsent(id, index)
    }
    val originalRank = HashMap<String, Int>(items.size)
    items.forEachIndexed { index, item ->
        originalRank.putIfAbsent(idOf(item), index)
    }
    return items.sortedWith(
        compareBy(
            { storedRank[idOf(it)] ?: Int.MAX_VALUE },
            { originalRank[idOf(it)] ?: Int.MAX_VALUE },
        ),
    )
}

/** Moves one id to another position; out-of-range indexes leave the list alone. */
internal fun moveStoredId(ids: List<String>, fromIndex: Int, toIndex: Int): List<String> {
    if (fromIndex == toIndex) return ids
    if (fromIndex !in ids.indices || toIndex !in ids.indices) return ids
    return ids.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
}

/**
 * Default order used before the user has ever dragged a row: most-used first,
 * ties broken by the most recent use, then by name so equal inputs always
 * produce the same order (no unstable shuffling between recompositions).
 *
 * A persisted manual order is applied on top of this by [applyStoredOrder];
 * as soon as it exists it wins over usage counts.
 */
internal fun <T> defaultUsageOrder(
    items: List<T>,
    usageCount: (T) -> Int,
    lastUsedAtMs: (T) -> Long,
    nameOf: (T) -> String,
): List<T> = items.sortedWith(
    compareByDescending<T> { usageCount(it) }
        .thenByDescending { lastUsedAtMs(it) }
        .thenBy { nameOf(it).lowercase() },
)
