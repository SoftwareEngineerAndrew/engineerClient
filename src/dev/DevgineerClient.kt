package com.devgineerclient

import com.devgineerclient.betterrecorder.BetterRecorder
import com.devgineerclient.bossrecorder.BossRecorder
import com.devgineerclient.maxor.MaxorCrystals
import com.devgineerclient.misc.FastLaunch
import com.devgineerclient.recorder.DungeonRecorder
import com.devgineerclient.splits.DungeonSplits
import com.devgineerclient.splits.PaceTargets
import com.adm.config.ModuleConfig
import com.adm.features.ModuleManager
import net.fabricmc.api.ClientModInitializer
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object DevgineerClient : ClientModInitializer {

    val logger: Logger = LoggerFactory.getLogger("devgineerclient")
    val mc: Minecraft get() = Minecraft.getInstance()

    override fun onInitializeClient() {
        safely("launch timeline") { com.devgineerclient.misc.LaunchTimeline.install() }
        // Odin addon path: own ClickGUI panel + config/odin/addons/devgineerclient.json.
        val modules = arrayOf(DungeonRecorder, BetterRecorder, BossRecorder, MaxorCrystals, DungeonSplits, com.devgineerclient.practice.I4Aims, FastLaunch, com.devgineerclient.misc.RenderTweaks, com.devgineerclient.misc.SoundCollector, com.devgineerclient.misc.SoundRecorder)
        ModuleManager.registerModules(ModuleConfig("devgineerclient.json"), *modules)
        // Module built with toggled=true would start on but unsubscribed from Odin's bus.
        safely("subscribe enabled") { com.engineerclient.EngineerClient.subscribeEnabled(modules.asList()) }
        // Default on incl. existing installs, once (off sticks). After registration so saved settings load.
        safely("fast launch default") { FastLaunch.enableByDefault() }
        safely("perf monitor default") { com.engineerclient.visual.Performance.enableMonitorByDefault() }
        safely("maxor crystals default") { MaxorCrystals.enableByDefault() }
        safely("boss recorder default") { BossRecorder.enableByDefault() }
        safely("better recorder default") { BetterRecorder.enableByDefault() }
        safely("early join") { com.devgineerclient.misc.EarlyJoin.install() }
        safely("f7 control") { com.devgineerclient.misc.F7Control.install() }
        safely("fast exit") { com.devgineerclient.misc.FastExit.install() }
        safely("edt") { com.devgineerclient.misc.Edt.install() }
        safely("sound collector") { com.devgineerclient.misc.SoundCollector.install() }
        safely("sound recorder") { com.devgineerclient.misc.SoundRecorder.install() }
        safely("pace targets") { PaceTargets.install() }
        com.engineerclient.devices.DevArrows.aimsReplaced = { com.devgineerclient.practice.I4Aims.replacesOdinAims() }
    }

    // Handlers on Odin's bus/coroutines must never take Odin down.
    inline fun safely(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            logger.error("[dc] $what failed", t)
        }
    }

    fun chat(msg: String) {
        mc.schedule { mc.gui.hud.chat.addClientSystemMessage(Component.literal(msg)) }
    }

    fun chat(msg: Component) {
        mc.schedule { mc.gui.hud.chat.addClientSystemMessage(msg) }
    }

    const val PREFIX = "§8[§6DC§8] "

    // All mod chat output goes through here.
    fun msg(text: String) = chat(PREFIX + text)

    fun msg(text: Component) = chat(Component.literal(PREFIX).append(text))
}
