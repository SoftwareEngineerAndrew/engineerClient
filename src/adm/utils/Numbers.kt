package com.adm.utils

import java.util.Locale

fun Number.toFixed(decimals: Int = 2): String =
    "%.${decimals}f".format(Locale.US, this)

fun formatNumber(numStr: String): String {
    val num = numStr.replace(",", "").toDoubleOrNull() ?: return numStr
    return when {
        num >= 1_000_000_000 -> "%.2fB".format(Locale.ROOT, num / 1_000_000_000)
        num >= 1_000_000 -> "%.2fM".format(Locale.ROOT, num / 1_000_000)
        num >= 1_000 -> "%.2fK".format(Locale.ROOT, num / 1_000)
        else -> "%.0f".format(Locale.ROOT, num)
    }
}
