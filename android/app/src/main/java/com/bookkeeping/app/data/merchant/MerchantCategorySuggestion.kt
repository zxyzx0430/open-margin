package com.bookkeeping.app.data.merchant

import com.bookkeeping.app.data.local.entity.TransactionCategory
import com.bookkeeping.app.data.repository.TransactionRepository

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
    ): TransactionCategory? {
        val name = merchant.trim()
        if (name.isEmpty()) return null

        MerchantRules.categoryFor(name)?.let { return it }

        val stored = repository.dominantCategoryForMerchant(name) ?: return null
        // 自定义分类的 id 不是 TransactionCategory 的名字，解析失败就当作「确定不了」，
        // 不要把用户的分类覆盖成别的。
        return runCatching { TransactionCategory.valueOf(stored) }.getOrNull()
    }
}
