package com.adm.features.impl.dungeon

import com.adm.clickgui.settings.impl.KeybindSetting
import com.adm.features.Module
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket

object AbilityKeybind : Module(
    name = "Ability Keybind",
    description = "Keybinds for your class ability and ultimate.",
    key = null
) {
    // Hypixel reads the drop packets as abilities in dungeons: Q is the ability, Ctrl+Q the ultimate
    private fun bind(name: String, desc: String, action: ServerboundPlayerActionPacket.Action) =
        KeybindSetting(name, InputConstants.UNKNOWN, desc = desc).onPress {
            if (enabled && DungeonUtils.inDungeons) mc.connection?.send(ServerboundPlayerActionPacket(action, BlockPos.ZERO, Direction.DOWN))
        }

    private val ability by bind("Ability", "Uses your class ability (Q).", ServerboundPlayerActionPacket.Action.DROP_ITEM)
    private val ultimate by bind("Ultimate", "Uses your ultimate (Ctrl Q).", ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS)
}
