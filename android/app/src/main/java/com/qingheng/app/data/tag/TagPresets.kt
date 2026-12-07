package com.qingheng.app.data.tag

/**
 * Built-in tags written once on a fresh/empty tag table.
 *
 * Every [iconKey] must exist in `CategoryIconCatalog`; the row stays editable
 * (rename/delete) and the icon column travels through sync like any other
 * tag field. The list is deliberately small: it seeds a new ledger, it is not
 * a taxonomy the app enforces.
 */
object TagPresets {
    data class Preset(val name: String, val iconKey: String)

    val BUILT_INS: List<Preset> = listOf(
        Preset(name = "日常", iconKey = "shopping"),
        Preset(name = "工作", iconKey = "school"),
        Preset(name = "家庭", iconKey = "home"),
        Preset(name = "旅行", iconKey = "flight"),
        Preset(name = "报销", iconKey = "payments"),
        Preset(name = "礼物", iconKey = "gift"),
    )
}
