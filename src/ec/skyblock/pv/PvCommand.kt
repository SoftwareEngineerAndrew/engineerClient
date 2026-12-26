package com.engineerclient.skyblock.pv

import adm.ec.AdmMod.mc
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.loader.api.FabricLoader

object PvCommand {
    fun register() {
        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            register(dispatcher)
        }
    }

    fun register(dispatcher: CommandDispatcher<FabricClientCommandSource>) {
        dispatcher.register(buildNode("admpv"))
        dispatcher.register(buildNode("ecpv"))
        if (!FabricLoader.getInstance().isModLoaded("skyblockpv")) {
            dispatcher.register(buildNode("pv"))
        }
    }

    private fun buildNode(name: String) = literal(name)
        .executes {
            open(null)
            1
        }
        .then(
            argument("player", StringArgumentType.greedyString())
                .executes { ctx ->
                    open(StringArgumentType.getString(ctx, "player"))
                    1
                }
        )

    private fun open(arg: String?) {
        val name = arg?.trim()?.takeIf { it.isNotEmpty() } ?: mc.user.name
        mc.schedule { mc.gui.setScreen(PvScreen(name)) }
    }
}
