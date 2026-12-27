package adm.ec.features.player

import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.modMessage
import com.engineerclient.skyblock.ItemProtection
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.InteractionHand

/**
 * Provides a dedicated keybind to quickly trigger a dungeon class ability or held item ability.
 */
object AbilityKeybind : Module(
    name = "AbilityKeybind",
    category = Category.SKYBLOCK,
    description = "Triggers your dungeon class ability or held item right-click ability with a single key.",
) {
    enum class TriggerMode { CLASS_ABILITY, USE_ITEM }

    val abilityKey by KeybindSetting("Ability Key", InputConstants.UNKNOWN, desc = "Key pressed to trigger the ability.")
    val mode by SelectorSetting("Mode", TriggerMode.CLASS_ABILITY, desc = "Whether to trigger dungeon class ability (drop) or use held item.")
    val showFeedback by BooleanSetting("Show Feedback", false, desc = "Log a brief chat notice each time the keybind triggers.")

    private var wasDown = false

    init {
        on<TickEvent.End> {
            val code = abilityKey.value
            if (code == InputConstants.UNKNOWN.value || !abilityKey.name.startsWith("key.keyboard.") || mc.gui.screen() != null) {
                wasDown = false
                return@on
            }
            val down = runCatching { InputConstants.isKeyDown(code) }.getOrDefault(false)
            if (down && !wasDown) {
                trigger()
            }
            wasDown = down
        }
    }

    /** Executes the configured ability action on the local player. */
    fun trigger() {
        val player = mc.player ?: return
        val gm = mc.gameMode ?: return
        if (player.isSpectator || player.isHandsBusy) return
        when (mode) {
            TriggerMode.CLASS_ABILITY -> {
                if (!DungeonUtils.inDungeons && ItemProtection.blocksDrop(player)) return
                mc.connection?.send(
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.DROP_ITEM,
                        BlockPos.ZERO,
                        Direction.DOWN,
                    )
                )
                if (showFeedback) modMessage("§7Triggered class ability.")
            }
            TriggerMode.USE_ITEM -> {
                if (gm.isDestroying) return
                val res = gm.useItem(player, InteractionHand.MAIN_HAND)
                if (res.consumesAction()) player.swing(InteractionHand.MAIN_HAND, player.mainHandItem.interactAnimation, true)
                if (showFeedback) modMessage("§7Used main-hand item ability.")
            }
        }
    }
}
