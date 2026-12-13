package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.i18n.tr

/** 排序态里删除标签的确认框正文；提示行必须单独占一行。 */
internal object TagDeleteCopy {

    fun body(usageCount: Int): String =
        tr("该标签被 %d 笔账单使用，删除后这些账单不再带此标签").format(usageCount) +
            "\n" +
            tr("也可以到 设置 › 标签管理 里删除。")
}
