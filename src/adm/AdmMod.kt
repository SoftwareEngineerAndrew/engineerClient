package com.adm

import com.adm.commands.*
import com.adm.events.EventDispatcher
import com.adm.events.core.EventBus
import com.adm.features.ModuleManager
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.utils.*
import com.adm.utils.handlers.TickTasks
import com.adm.utils.render.*
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.*
import com.adm.utils.ui.widget.CustomGUIImpl
import com.engineerclient.skyblock.pv.PvCommand
import kotlinx.coroutines.*
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.rendering.v1.*
import net.fabricmc.loader.api.*
import net.minecraft.client.Minecraft
import org.apache.logging.log4j.LogManager
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext

object AdmMod : ClientModInitializer {
    val logger = LogManager.getLogger("ADM"); @JvmStatic val mc: Minecraft = Minecraft.getInstance(); const val MOD_ID = "engineerclient"
    val version: Version by lazy { FabricLoader.getInstance().getModContainer(MOD_ID).orElseThrow().metadata.version }
    val scope = CoroutineScope(SupervisorJob() + EmptyCoroutineContext)
    val configFile: File = File(mc.gameDirectory, "config/adm/").apply {
        runCatching { val f = File(this, "adm-config.json"); if (!f.exists()) File(this, "config.json").takeIf { it.isFile }?.renameTo(f); if (isFile) delete(); if (!exists()) mkdirs() }.onFailure { logger.error("Error initializing module config", it) }
    }
    override fun onInitializeClient() {
        FeatureRendererRegistry.register(NoDepthFeatureRenderer.TYPE) { NoDepthFeatureRenderer() }
        val cachedCommandNodes by lazy {
            val temp = com.mojang.brigadier.CommandDispatcher<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource>()
            arrayOf(soopyCommand, dungeonWaypointsCommand, cataCommand, *PvCommand.commands.toTypedArray()).forEach { it.register(temp) }
            temp.root.children.toList()
        }
        ClientCommandRegistrationCallback.EVENT.register { d, _ -> for (node in cachedCommandNodes) d.root.addChild(node) }
        listOf(this, LocationUtils, TickTasks, KuudraUtils, ActionBarListener, ServerUtils, EventDispatcher, DungeonListener, PartyUtils, DungeonUtils, SplitsManager, DungeonScan, IrisCompatability, ModuleManager, CustomGUIImpl).forEach(EventBus::subscribe)
        PictureInPictureRendererRegistry.register { ItemStateRenderer() }
    }
}
