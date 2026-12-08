package com.adm

import com.adm.commands.*
import com.adm.events.EventDispatcher
import com.adm.events.core.EventBus
import com.adm.features.ModuleManager
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.utils.IrisCompatability
import com.adm.utils.ServerUtils
import com.adm.utils.handlers.TickTasks
import com.adm.utils.render.ItemStateRenderer
import com.adm.utils.render.NoDepthFeatureRenderer
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.DungeonListener
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.skyblock.pv.PvCommand
import com.adm.utils.ui.widget.CustomGUIImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.rendering.v1.FeatureRendererRegistry
import net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.Version
import net.minecraft.client.Minecraft
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext

object AdmMod : ClientModInitializer {

    val logger: Logger = LogManager.getLogger("ADM")

    @JvmStatic
    val mc: Minecraft = Minecraft.getInstance()

    val configFile: File = File(mc.gameDirectory, "config/adm/").apply {
        try {
            moveOldConfig(this)
            if (isFile) delete() // old bugged file blocks mkdir
            if (!exists()) mkdirs()
        } catch (e: Exception) {
            println("Error initializing module config\n${e.message}")
            logger.error("Error initializing module config", e)
        }
    }

    const val MOD_ID = "engineerclient"

    val version: Version by lazy { FabricLoader.getInstance().getModContainer(MOD_ID).orElseThrow().metadata.version }
    val scope = CoroutineScope(SupervisorJob() + EmptyCoroutineContext)

    // Pre-adm-config.json settings; Odin's imported once by ModTakeover.
    private fun moveOldConfig(dir: File) {
        val file = File(dir, "adm-config.json")
        if (!file.exists()) File(dir, "config.json").takeIf { it.isFile }?.renameTo(file)
    }

    override fun onInitializeClient() {
        FeatureRendererRegistry.register(NoDepthFeatureRenderer.TYPE) { NoDepthFeatureRenderer() }

        val cachedCommandNodes by lazy {
            val temp = com.mojang.brigadier.CommandDispatcher<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource>()
            arrayOf(
                soopyCommand,
                dungeonWaypointsCommand, cataCommand, pfsCommand, *PvCommand.commands.toTypedArray()
            ).forEach { commodore -> commodore.register(temp) }
            temp.root.children.toList()
        }

        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            for (node in cachedCommandNodes) dispatcher.root.addChild(node)
        }

        listOf(
            this, LocationUtils, TickTasks, KuudraUtils,
            ActionBarListener, ServerUtils, EventDispatcher,
            DungeonListener, PartyUtils,
            DungeonUtils, SplitsManager, DungeonScan,
            IrisCompatability,
            ModuleManager, CustomGUIImpl,
        ).forEach { EventBus.subscribe(it) }

        PictureInPictureRendererRegistry.register { ItemStateRenderer() }
    }
}