package com.engineerclient.hud

import com.adm.AdmMod.mc
import com.adm.clickgui.HudManager
import com.adm.features.ModuleManager
import com.adm.features.impl.dungeon.map.DungeonMap
import com.adm.features.impl.dungeon.map.renderPlayers
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.gui.AdmClickGui
import com.engineerclient.lcm.LcmStyle
import com.engineerclient.p3sim.P3Sim
import net.minecraft.client.gui.GuiGraphicsExtractor
import org.joml.Matrix3x2f
import org.joml.Matrix3x2fc

// fingerprints for RetainedHudCache.LAYER_ENGINEER_HUDS. each HUD gives zero-alloc stateHash (HUDSetting.withStateHash);
// 0 when idle -> no redraw. Dungeon Map: static grid cached, live player markers drawn here
object EngineerHudCache {
    private const val LIVE_NONE = 0
    private const val LIVE_ADM = 1
    private const val LIVE_LCM = 2

    private val liveMapPose = Matrix3x2f()
    private var liveMapMode = LIVE_NONE
    private var currentHudTick = 0
    private var currentFrame = 0L
    private const val FRAME_NS = 1_000_000_000L / 60

    @JvmStatic
    fun tickToken(): Long = currentHudTick.toLong()

    fun tickWhile(on: Boolean): Long = if (on) tickToken() else 0L

    // 60/s while counting (hundredths shown); else idle(), changes only w/ shown value
    inline fun countWhile(on: Boolean, idle: () -> Long): Long = if (on) frameToken() else idle()

    fun frameToken(): Long = currentFrame

    fun linesHash(lines: () -> List<String>): () -> Long = oncePerTick { lines().let { if (it.isEmpty()) 0L else it.hashCode().toLong() } }

    // hash computed once/tick for slow hashes
    fun oncePerTick(hash: () -> Long): () -> Long {
        var tick = Int.MIN_VALUE
        var last = 0L
        return {
            if (tick != currentHudTick) {
                tick = currentHudTick
                // map may change under it: redraw then + next tick
                last = try { hash() } catch (_: RuntimeException) { tickToken() }
            }
            last
        }
    }

    private class Overlay(val name: String, val hash: () -> Long, val draw: (GuiGraphicsExtractor) -> Unit)
    private val overlays = ArrayList<Overlay>()

    // fullscreen under HUDs; redrawn on hash change; 0 = nothing
    fun overlay(name: String, hash: () -> Long, draw: (GuiGraphicsExtractor) -> Unit) {
        overlays += Overlay(name, hash, draw)
    }

    fun drawOverlays(g: GuiGraphicsExtractor) {
        if (mc.gui.hud.isHidden) return
        for (i in overlays.indices) {
            val o = overlays[i]
            if (o.hash() != 0L) EngineerClient.safely(o.name) { o.draw(g) }
        }
    }

    @JvmStatic
    fun beginEngineerCapture() {
        liveMapMode = LIVE_NONE
    }

    @JvmStatic
    fun clearLiveMapPlayers() {
        liveMapMode = LIVE_NONE
    }

    @JvmStatic
    fun recordLiveMapPlayersPose(pose: Matrix3x2fc, lcmStyle: Boolean) {
        liveMapPose.set(pose)
        liveMapMode = if (lcmStyle) LIVE_LCM else LIVE_ADM
    }

    @JvmStatic
    fun renderLiveMapPlayers(g: GuiGraphicsExtractor) {
        val mode = liveMapMode
        if (mode == LIVE_NONE) return
        if (!DungeonMap.enabled || !DungeonUtils.inDungeons || DungeonUtils.inBoss ||
            mc.level == null || mc.player == null || HudEditor.isOpen()
        ) {
            liveMapMode = LIVE_NONE
            return
        }
        g.nextStratum()
        g.pose().pushMatrix()
        g.pose().mul(liveMapPose)
        try {
            if (mode == LIVE_LCM) LcmStyle.drawPlayersLive(g) else g.renderPlayers()
        } finally {
            g.pose().popMatrix()
        }
    }

    @JvmStatic
    fun computeFingerprint(hudTick: Int, nowNs: Long): Long {
        currentHudTick = hudTick
        currentFrame = nowNs / FRAME_NS
        var h = 0x517CC1B727220A95L
        val screen = mc.gui.screen()
        val editing = screen is HudEditor
        h = mix(h, if (screen === HudManager) 1 else 0)
        // ClickGUI open -> 20Hz refresh so option tweaks preview behind it
        if (screen is AdmClickGui) h = mix(h, hudTick)
        h = mix(h, if (LocationUtils.isInSkyblock) 1 else 0)
        val inDungeons = DungeonUtils.inDungeons
        val inSim = P3Sim.inSim
        h = mix(h, if (inDungeons) 1 else 0)
        h = mix(h, if (DungeonUtils.inBoss) 1 else 0)
        h = mix(h, if (DungeonUtils.inClear) 1 else 0)
        h = mix(h, if (inSim) 1 else 0)

        val list = ModuleManager.hudSettingsCache
        for (i in list.indices) {
            val setting = list[i]
            val enabled = setting.isEnabled
            h = mix(h, if (enabled) 1 else 0)
            if (!enabled) continue

            val hud = setting.hud
            val gate = if (editing) HudPhaseRules.ALWAYS_PATH else HudPhases.gate(hud)
            if (gate == HudPhaseRules.HIDDEN) { h = mix(h, gate); continue }
            if (gate == HudPhaseRules.SHOWN) h = mix(h, gate)
            h = mix(h, hud.x)
            h = mix(h, hud.y)
            h = mix(h, java.lang.Float.floatToRawIntBits(hud.scale))

            h = mixLong(h, setting.stateHash?.invoke() ?: hudTick.toLong())
        }
        for (i in overlays.indices) h = mixLong(h, overlays[i].hash())
        return h
    }

    @JvmStatic
    fun mix(h: Long, v: Int): Long = (h xor (v.toLong() and 0xFFFFFFFFL)) * 0x100000001B3L

    @JvmStatic
    fun mixLong(h: Long, v: Long): Long = (h xor v) * 0x100000001B3L
}
