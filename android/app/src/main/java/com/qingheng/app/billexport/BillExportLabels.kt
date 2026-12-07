package com.qingheng.app.billexport

import com.qingheng.app.data.local.entity.ReviewStatus

/**
 * Chinese labels shown by the export filter chips. They deliberately match
 * the CSV's `审核状态` column ([BillExport]'s own table), so the chip the user
 * selects and the cell they see in the file cannot disagree.
 */
internal object BillExportLabels {
    val reviewStatuses: Map<String, String> = linkedMapOf(
        ReviewStatus.UNVERIFIED to "未审核",
        ReviewStatus.CONFIRMED to "已确认",
        ReviewStatus.EXCLUDED to "已排除",
        ReviewStatus.TRANSFER to "转账",
        ReviewStatus.REFUND to "退款",
        ReviewStatus.POSSIBLE_DUPLICATE to "疑似重复",
        ReviewStatus.DUPLICATE to "重复",
    )

    fun reviewStatus(status: String): String = reviewStatuses[status] ?: status
}
