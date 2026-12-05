package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.utils.itemId
import net.minecraft.world.item.BowItem

// Last Breath is a vanilla drawn bow: speed 3 x getPowerForTime(draw). ADR M7: shots into the dragon box from LB holders
// fly 1.8's path at their launch (end within 0.43 median); most are short draws (~0.9 a tick, ~8t) lobbed from under the
// spawn, full draws 3.0. Not drawing: assume a full draw.
object LastBreathSpeed {
    fun holding(): Boolean = mc.player?.mainHandItem?.itemId.let { it == "LAST_BREATH" || it == "STARRED_LAST_BREATH" }

    val speed: Double get() {
        val p = mc.player ?: return ArrowFlight.SPEED
        if (!p.isUsingItem || !holding()) return ArrowFlight.SPEED
        return ArrowFlight.SPEED * BowItem.getPowerForTime(p.ticksUsingItem)
    }
}
