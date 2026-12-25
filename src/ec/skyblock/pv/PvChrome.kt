package com.engineerclient.skyblock.pv

object PvChrome {
    const val SIDE_W = 92
    const val RIGHT_W = 120
    const val TAB_H = 18
    const val TABS_Y = 40
    const val PILL_GAP = 4

    fun tabAt(rx: Int, ry: Int, h: Int = Int.MAX_VALUE): Tab? {
        if (rx !in 4 until SIDE_W - 4 || ry < TABS_Y) return null
        val d = ry - TABS_Y
        if (d % (TAB_H + 2) >= TAB_H) return null
        val i = d / (TAB_H + 2)
        if (TABS_Y + i * (TAB_H + 2) + TAB_H > h) return null
        return Tab.entries.getOrNull(i)
    }

    fun pillLabel(p: PvProfile) = p.cuteName + when (p.gameMode) {
        "ironman" -> " ♲"
        "island" -> " ☀"
        "bingo" -> " Ⓑ"
        else -> ""
    }

    fun pillW(p: PvProfile, font: (String) -> Int) = font(pillLabel(p)) + 10

    fun pills(profiles: List<PvProfile>, selected: Int, maxW: Int, font: (String) -> Int): List<IntArray> {
        val ws = profiles.map { pillW(it, font) }
        val shown = ArrayList(profiles.indices.toList())
        var total = ws.sum() + PILL_GAP * (ws.size - 1)
        while (total > maxW && shown.size > 1) {
            val drop = shown.first { it != selected }
            shown.remove(drop)
            total -= ws[drop] + PILL_GAP
        }
        var x = 0
        return shown.map { i -> intArrayOf(i, x, ws[i]).also { x += ws[i] + PILL_GAP } }
    }
}
