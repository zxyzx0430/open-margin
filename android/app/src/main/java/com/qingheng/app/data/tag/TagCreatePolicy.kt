package com.qingheng.app.data.tag

/**
 * Decision for the tag picker's inline "new tag" action.
 *
 * The picker asks the catalog for a name: when the name already exists
 * (case-insensitive, the same identity rule as [TagNames]) it only selects the
 * existing tag instead of writing a duplicate, and at the per-transaction cap
 * it refuses to add anything. Pure so the branch rules are unit-testable
 * without Compose or Room.
 */
internal sealed interface TagCreatePlan {
    /** The name is new; create it through the repository, then select it. */
    data class Create(val name: String) : TagCreatePlan

    /** A tag with the same name already exists; select [name] without writing. */
    data class Select(val name: String) : TagCreatePlan

    /** The tag is already selected; submit is a no-op. */
    data object AlreadySelected : TagCreatePlan

    /** The selection is at its cap; the picker disables creation. */
    data object AtLimit : TagCreatePlan
}

internal object TagCreatePolicy {
    /**
     * Resolves what the picker should do for [rawName].
     *
     * @throws IllegalArgumentException when [rawName] is empty, too long or
     * contains control characters — the same readable errors the dialog shows.
     */
    fun plan(
        rawName: String,
        existingTags: List<String>,
        selected: Set<String>,
        maxSelection: Int = TagNames.MAX_TAGS_PER_TRANSACTION,
    ): TagCreatePlan {
        val name = TagNames.normalizeName(rawName)
        if (selected.any { it.equals(name, ignoreCase = true) }) return TagCreatePlan.AlreadySelected
        if (selected.size >= maxSelection) return TagCreatePlan.AtLimit
        val existing = existingTags.firstOrNull { it.equals(name, ignoreCase = true) }
        return if (existing != null) TagCreatePlan.Select(existing) else TagCreatePlan.Create(name)
    }
}
