package adm.features.commands

import adm.kit.Alert
import adm.kit.Feature
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource

object Commands : Feature("commands") {
    val floorShortcuts by toggle("Floor shortcuts (/f1-/f7, /m1-/m7)", true)
    val partyShortcuts by toggle("Party shortcuts (/warpdh, /pt, /rep)", true)

    private val FLOOR_NAMES = listOf("ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX", "SEVEN")

    fun register(d: CommandDispatcher<FabricClientCommandSource>) {
        for (i in 1..7) {
            val word = FLOOR_NAMES[i - 1]
            d.register(
                literal("f$i").executes {
                    if (enabled && floorShortcuts) Alert.sendCommand("joininstance CATACOMBS_FLOOR_$word")
                    1
                }
            )
            d.register(
                literal("m$i").executes {
                    if (enabled && floorShortcuts) Alert.sendCommand("joininstance MASTER_CATACOMBS_FLOOR_$word")
                    1
                }
            )
        }
        d.register(
            literal("warpdh").executes {
                if (enabled && partyShortcuts) Alert.sendCommand("warp dungeon_hub")
                1
            }
        )
        d.register(
            literal("pt").then(
                argument("player", StringArgumentType.word()).executes { ctx ->
                    if (enabled && partyShortcuts) {
                        Alert.sendCommand("party transfer ${StringArgumentType.getString(ctx, "player")}")
                    }
                    1
                }
            )
        )
        d.register(
            literal("rep").executes {
                if (enabled && partyShortcuts) Alert.sendCommand("p warp")
                1
            }
        )
    }
}
