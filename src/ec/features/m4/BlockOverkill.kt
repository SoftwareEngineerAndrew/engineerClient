package adm.ec.features.m4

import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.utils.itemId
import adm.ec.utils.loreString
import com.engineerclient.thorn.Thorn
import net.minecraft.world.phys.EntityHitResult

object BlockOverkill : Module(
    name = "Block Overkill",
    category = Category.BOSS,
    description = "Prevents wasting mob kills in F4/M4 while a Spirit Bear is spawning or alive.",
) {
    private val blockMelee by BooleanSetting("Block Melee", true, desc = "Blocks melee attacks on spirit animals while holding kills.")
    private val blockWitherImpact by BooleanSetting("Block Wither Impact", true, desc = "Blocks Wither Impact right-clicks while holding kills.")

    init {
        M4State.ensureInstalled()
    }

    @JvmStatic
    fun blocksAttack(): Boolean {
        if (!enabled || !blockMelee || !M4State.inF4Boss || !Thorn.voids) return false
        val hit = mc.hitResult as? EntityHitResult ?: return false
        return M4State.isSpiritAnimal(hit.entity)
    }

    @JvmStatic
    fun blocksUse(): Boolean {
        if (!enabled || !blockWitherImpact || !M4State.inF4Boss || !Thorn.voids) return false
        val stack = mc.player?.mainHandItem ?: return false
        if (stack.isEmpty) return false
        return isWitherImpactItem(stack.itemId, stack.loreString)
    }

    private fun isWitherImpactItem(id: String, lore: List<String>): Boolean {
        if (id == "HYPERION" || id == "VALKYRIE" || id == "SCYLLA" || id == "ASTRAEA") return true
        return lore.any { it.contains("Wither Impact", ignoreCase = true) }
    }
}
