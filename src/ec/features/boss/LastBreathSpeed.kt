package adm.ec.features.boss

import adm.ec.AdmMod.mc
import adm.ec.utils.itemId
import net.minecraft.world.item.BowItem

// Last Breath is a drawn bow at ~2/3 normal arrow speed (FULL * getPowerForTime(draw)).
object LastBreathSpeed {
    const val FULL = 2.0

    fun holding(): Boolean {
        val id = runCatching { mc.player?.mainHandItem?.itemId }.getOrNull() ?: return false
        return id == "LAST_BREATH" || id == "STARRED_LAST_BREATH"
    }

    val speed: Double
        get() {
            val p = runCatching { mc.player }.getOrNull() ?: return FULL
            if (!p.isUsingItem || !holding()) return FULL
            return FULL * BowItem.getPowerForTime(p.ticksUsingItem)
        }
}
