package adm.ec.features.m4

import adm.ec.events.PacketEvent
import adm.ec.events.core.onSend
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.utils.itemId
import adm.ec.utils.loreString
import com.engineerclient.thorn.Thorn
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket

object BlockOverkill : Module(
    name = "Block Overkill",
    category = Category.BOSS,
    description = "Prevents wasting mob kills in F4/M4 while a Spirit Bear is spawning or alive.",
) {
    private val blockMelee by BooleanSetting("Block Melee", true, desc = "Blocks melee attacks on spirit animals while holding kills.")
    private val blockWitherImpact by BooleanSetting("Block Wither Impact", true, desc = "Blocks Wither Impact right-clicks while holding kills.")

    init {
        M4State.ensureInstalled()

        onSend<ServerboundAttackPacket> {
            if (!blockMelee || !M4State.inF4Boss || !Thorn.voids) return@onSend
            val entity = mc.level?.getEntity(entityId) ?: return@onSend
            if (M4State.isSpiritAnimal(entity)) {
                it.cancel()
            }
        }

        onSend<ServerboundUseItemPacket> {
            if (!blockWitherImpact || !M4State.inF4Boss || !Thorn.voids) return@onSend
            val stack = mc.player?.getItemInHand(hand) ?: return@onSend
            if (isWitherImpactItem(stack.itemId, stack.loreString)) {
                it.cancel()
            }
        }
    }

    private fun isWitherImpactItem(id: String, lore: List<String>): Boolean {
        if (id == "HYPERION" || id == "VALKYRIE" || id == "SCYLLA" || id == "ASTRAEA") return true
        return lore.any { it.contains("Wither Impact", ignoreCase = true) }
    }
}
