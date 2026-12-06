package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.utils.itemId
import net.minecraft.world.item.BowItem

// Last Breath is a drawn bow at 2/3 a bow's speed: FULL x getPowerForTime(draw). ADR M7: from the P2 archer corner (87.9, 169,
// 75.1) LB shots reach Storm in ~10t vs Terminator (3.0) ~6t -> ~2.0 full; dragon shots are mostly short draws lobbed from under
// the spawn (~0.9). Not drawing: assume a full draw.
object LastBreathSpeed {
    fun holding(): Boolean = mc.player?.mainHandItem?.itemId.let { it == "LAST_BREATH" || it == "STARRED_LAST_BREATH" }

    val speed: Double get() {
        val p = mc.player ?: return FULL
        if (!p.isUsingItem || !holding()) return FULL
        return FULL * BowItem.getPowerForTime(p.ticksUsingItem)
    }

    const val FULL = 2.0
}
