package com.bookkeeping.app.ui.components

import java.util.Locale

fun formatCny(cents: Long): String {
    // Keep the existing Double/Formatter output for large legacy values.
    if (cents !in -100_000_000_000_000L..100_000_000_000_000L) {
        return "¥" + "%,.2f".format(Locale.CHINA, cents / 100.0)
    }
    val magnitude = if (cents < 0L) -cents else cents
    val whole = (magnitude / 100L).toString()
    val fraction = (magnitude % 100L).toInt()
    return buildString(whole.length + whole.length / 3 + 5) {
        append('¥')
        if (cents < 0L) append('-')
        whole.forEachIndexed { index, digit ->
            if (index > 0 && (whole.length - index) % 3 == 0) append(',')
            append(digit)
        }
        append('.')
        if (fraction < 10) append('0')
        append(fraction)
    }
}

fun formatSignedCny(cents: Long, income: Boolean): String =
    (if (income) "+" else "−") + formatCny(kotlin.math.abs(cents))
