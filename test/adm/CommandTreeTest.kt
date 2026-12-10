package com.adm.commands

import com.engineerclient.skyblock.RunsLogger
import com.mojang.brigadier.CommandDispatcher
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class CommandTreeTest {
    @Test
    fun mainCommandAndRunsLogHaveNoBrigadierAmbiguities() {
        val dispatcher = CommandDispatcher<FabricClientCommandSource>()
        mainCommand.register(dispatcher)
        RunsLogger.registerCommands(dispatcher)

        val ambiguities = ArrayList<String>()
        dispatcher.findAmbiguities { parent, child, sibling, inputs ->
            ambiguities += "${parent.name}:${child.name}<->${sibling.name}:$inputs"
        }
        assertEquals(emptyList<String>(), ambiguities, "Brigadier command tree has ambiguities: $ambiguities")

        val chathide = dispatcher.root.getChild("adm").getChild("chathide")
        assertNotNull(chathide.getChild("add"))
        assertNotNull(chathide.getChild("list"))
        assertNotNull(chathide.getChild("remove"))

        val runslog = dispatcher.root.getChild("runslog")
        assertNotNull(runslog.getChild("today"))
        assertNotNull(runslog.getChild("floor"))
    }
}
