package com.qingheng.app.data.merchant

import com.qingheng.app.data.repository.TransactionRepository

/**
 * 选中某个联想商户时该带出的分类。
 *
 * 用户要求「强制覆盖，但是用户可以改」：调用方拿到结果就直接写进分类字段，不判断
 * 当前是不是默认值、不弹确认。所以这个对象唯一的责任是**只在确定时才给值**——
 * 两条来源都拿不到就返回 null，调用方保持原分类不动。
 */
object MerchantCategorySuggestion {

    /**
     * 优先用户手动纠正过的规则（[MerchantRules]，同步、进程内缓存）；
     * 没有规则时才回退到历史交易里出现最多的分类。
     *
     * 规则比统计更可信：一个是用户亲手改的，一个可能只是历史上自动分类的残留。
     */
    suspend fun categoryFor(
        merchant: String,
        repository: TransactionRepository,
    ): String? {
        val name = merchant.trim()
        if (name.isEmpty()) return null

        MerchantRules.categoryFor(name)?.takeIf { it.isNotBlank() }?.let { return it }

        // 历史交易里的分类字段就是分类 key（内置枚举名或自定义分类 id）；
        // 原样返回，不再用 valueOf 把自定义分类判成「确定不了」。
        return repository.dominantCategoryForMerchant(name)?.takeIf { it.isNotBlank() }
    }
}
