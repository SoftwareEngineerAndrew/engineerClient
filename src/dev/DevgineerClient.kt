package com.devgineerclient

import com.adm.config.ModuleConfig; import com.adm.features.ModuleManager
import com.devgineerclient.betterrecorder.BetterRecorder; import com.devgineerclient.bossrecorder.BossRecorder
import com.devgineerclient.maxor.MaxorCrystals; import com.devgineerclient.misc.*
import com.devgineerclient.practice.I4Aims; import com.devgineerclient.recorder.DungeonRecorder; import com.devgineerclient.splits.*
import net.fabricmc.api.ClientModInitializer; import net.minecraft.client.Minecraft; import net.minecraft.network.chat.Component; import org.slf4j.*

object DevgineerClient : ClientModInitializer {
    val logger: Logger = LoggerFactory.getLogger("devgineerclient"); val mc: Minecraft get() = Minecraft.getInstance(); const val PREFIX = "§8[§6DC§8] "
    override fun onInitializeClient() {
        safely("launch timeline") { LaunchTimeline.install() }
        val modules = arrayOf(DungeonRecorder, BetterRecorder, BossRecorder, MaxorCrystals, DungeonSplits, I4Aims, FastLaunch, RenderTweaks, SoundCollector, SoundRecorder)
        ModuleManager.registerModules(ModuleConfig("devgineerclient.json"), *modules)
        safely("subscribe enabled") { com.engineerclient.EngineerClient.subscribeEnabled(modules.asList()) }
        arrayOf("fast launch default" to { FastLaunch.enableByDefault() }, "perf monitor default" to { com.engineerclient.visual.Performance.enableMonitorByDefault() },
            "maxor crystals default" to { MaxorCrystals.enableByDefault() }, "boss recorder default" to { BossRecorder.enableByDefault() },
            "better recorder default" to { BetterRecorder.enableByDefault() }, "early join" to { EarlyJoin.install() }, "f7 control" to { F7Control.install() },
            "fast exit" to { FastExit.install() }, "edt" to { Edt.install() }, "sound collector" to { SoundCollector.install() }, "sound recorder" to { SoundRecorder.install() }, "pace targets" to { PaceTargets.install() }
        ).forEach { (w, fn) -> safely(w, fn) }
        com.engineerclient.devices.DevArrows.aimsReplaced = { I4Aims.replacesOdinAims() }
    }
    inline fun safely(what: String, block: () -> Unit) { try { block() } catch (t: Throwable) { logger.error("[dc] $what failed", t) } }
    fun chat(msg: String) = chat(Component.literal(msg)); fun chat(msg: Component) { mc.schedule { mc.gui.hud.chat.addClientSystemMessage(msg) } }
    fun msg(text: String) = chat(PREFIX + text); fun msg(text: Component) = chat(Component.literal(PREFIX).append(text))
}
