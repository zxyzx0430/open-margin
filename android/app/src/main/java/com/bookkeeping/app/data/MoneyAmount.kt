package com.bookkeeping.app.data

import java.math.BigDecimal

/** Exact decimal-yuan to integer-cents conversion. Never round via Double. */
object MoneyAmount {
    private val VALID = Regex("""\d{1,12}(?:\.\d{1,2})?""")

    private val GROUPED = Regex("""[0-9]{1,3}(?:,[0-9]{3}){1,3}(?:\.[0-9]{1,2})?""")
    fun groupedCents(raw: String): Long? {
        val input = raw.trim()
        if (',' in input && !GROUPED.matches(input)) return null
        return cents(input.replace(",", ""))
    }

    /** Only normalize well-formed grouping. Currency-shaped malformed tokens are
     * rejected before the legacy regex can read a fragment as another amount. */
    fun normalizeCurrencyGrouping(text: String): String? {
        val token = """([0-9](?:[0-9,]*[0-9])?(?:\.[0-9]+)?)"""
        val currency = Regex("""(?:[¥￥]|CNY|人民币)\s*""" + token, RegexOption.IGNORE_CASE)
        val yuan = Regex("""(?<![\d.,])""" + token + """\s*元""")
        if ((currency.findAll(text) + yuan.findAll(text)).any {
                val raw = it.groupValues[1]
                ',' in raw && !GROUPED.matches(raw)
            }) return null
        return text.replace(Regex("""(?<=\d),(?=\d)"""), "")
    }

    fun cents(raw: String): Long? {
        val input = raw.trim()
        if (!VALID.matches(input)) return null
        return runCatching {
            BigDecimal(input).movePointRight(2).longValueExact()
        }.getOrNull()?.takeIf { it > 0L && it <= 100_000_000_000L }
    }
}
