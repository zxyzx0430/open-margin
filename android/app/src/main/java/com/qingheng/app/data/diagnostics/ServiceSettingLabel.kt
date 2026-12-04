package com.qingheng.app.data.diagnostics

/**
 * Labels for one read of an enabled-services secure setting.
 *
 * A label says only what that read returned. It is never a cause: on some ROMs
 * the settings write is not ordered before the unbind callback, so "still
 * listed" may simply mean the write has not landed yet, and "no longer listed"
 * may still trail a manual toggle. Do not turn these labels into explanations.
 */
internal object ServiceSettingLabel {
    const val STILL_ENABLED = "仍在启用列表"
    const val NO_LONGER_ENABLED = "已不在启用列表"
    const val UNREADABLE = "未能读取"

    /**
     * [raw] is the secure setting value (colon-separated components), [expectedComponent]
     * is the component to look for in `package/class` form.
     *
     * A null or blank setting is a readable "no": the platform leaves the row
     * absent when no accessibility service has ever been enabled, so our
     * component is genuinely not in the list. A value with no usable
     * components is also a "no" for the same reason. Only a read that cannot
     * name the expected component is [UNREADABLE]; a throwing settings read is
     * mapped to it by the caller.
     */
    fun fromEnabledList(raw: String?, expectedComponent: String): String {
        val expected = normalizeComponent(expectedComponent) ?: return UNREADABLE
        if (raw.isNullOrBlank()) return NO_LONGER_ENABLED
        val listed = raw.split(':').mapNotNull(::normalizeComponent)
        return if (listed.any { it.equals(expected, ignoreCase = true) }) {
            STILL_ENABLED
        } else {
            NO_LONGER_ENABLED
        }
    }

    /**
     * Derived, never stored: disconnect records whose label does not prove the
     * component was gone. Both [STILL_ENABLED] and [UNREADABLE] leave the cause
     * unexplained; only [NO_LONGER_ENABLED] is evidence of a removal.
     */
    fun unexplainedCount(labels: List<String>): Int =
        labels.size - labels.count { it == NO_LONGER_ENABLED }

    /** Returns `package/full.Class`, expanding a leading-dot relative class name. */
    private fun normalizeComponent(raw: String): String? {
        val value = raw.trim()
        val slash = value.indexOf('/')
        if (slash <= 0 || slash == value.lastIndex) return null
        val packageName = value.substring(0, slash).trim()
        val className = value.substring(slash + 1).trim()
        if (packageName.isEmpty() || className.isEmpty()) return null
        if (packageName.any(Char::isWhitespace) || className.any(Char::isWhitespace)) return null
        val fullClassName = if (className.startsWith('.')) packageName + className else className
        return "$packageName/$fullClassName"
    }
}
