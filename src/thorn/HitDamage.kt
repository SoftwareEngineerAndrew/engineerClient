package com.engineerclient.thorn

import com.adm.utils.itemId
import com.adm.utils.loreString
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap
import net.minecraft.world.item.ItemStack

// Your damage per hit, by held item. Damage numbers have no owner (BR: everyone's show), so a number is yours only when
// it appears on the mob you just hit, within WINDOW ticks; per item the least of the last KEEP is kept (crits read
// higher). Client thread only.
object HitDamage {
    private const val KEEP = 5
    const val WINDOW = 3

    private class Hits { val v = DoubleArray(KEEP); var n = 0; var at = 0; var least = Double.NaN }
    private val byItem = Object2ObjectOpenHashMap<String, Hits>()

    // A damage number's value: "7,814,098", crits "✧22,974,806✧" and "✯8,909,088✯"; NaN for anything else.
    fun parse(text: String): Double {
        var v = 0.0; var digits = 0
        for (c in text) when {
            c in '0'..'9' -> { v = v * 10 + (c - '0'); digits++ }
            c == ',' || c == '✧' || c == '✯' || c == ' ' -> {}
            else -> return Double.NaN
        }
        return if (digits == 0) Double.NaN else v
    }

    fun learned(id: String, damage: Double) {
        val h = byItem.getOrPut(id) { Hits() }
        h.v[h.at] = damage; h.at = (h.at + 1) % KEEP; if (h.n < KEEP) h.n++
        var least = Double.MAX_VALUE
        for (i in 0 until h.n) if (h.v[i] < least) least = h.v[i]
        h.least = least
    }

    fun clear() = byItem.clear()

    // Learned, else (5 + Damage) * (1 + Strength / 100) from the lore: low, as it leaves out your own stats.
    fun of(stack: ItemStack): Double {
        val id = stack.itemId
        if (id.isEmpty()) return Double.NaN
        byItem[id]?.let { return it.least }
        return estimates.getOrPut(id) { estimate(stack) }
    }

    private val estimates = Object2ObjectOpenHashMap<String, Double>()

    private val STAT = Regex("^(Damage|Strength): \\+([\\d,.]+)")

    private fun estimate(stack: ItemStack): Double {
        var damage = 0.0; var strength = 0.0
        for (line in stack.loreString) {
            val m = STAT.find(line) ?: continue
            val v = m.groupValues[2].replace(",", "").toDoubleOrNull() ?: continue
            if (m.groupValues[1] == "Damage") damage = v else strength = v
        }
        return if (damage == 0.0) Double.NaN else (5 + damage) * (1 + strength / 100)
    }
}
