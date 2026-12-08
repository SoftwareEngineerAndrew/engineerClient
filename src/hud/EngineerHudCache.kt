package com.engineerclient.hud

import com.adm.AdmMod.mc
import com.adm.clickgui.HudManager
import com.adm.clickgui.settings.impl.HudElement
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
    private const val VOLATILE_WINDOW_TICKS = 40

    private var hudLastHash = LongArray(128)
    private var hudLastChangeTick = IntArray(128)
    private var hudLastDecayTick = IntArray(128)
    private var hudVolatile = IntArray(128)
    private var hudDynamic = BooleanArray(128)
    private var cachedStaticFp = 0L
    private var cachedDynamicFp = 0L
    private var lastFpTick = Int.MIN_VALUE
    private var lastFpFrame = Long.MIN_VALUE
    private var lastFpScreen: Any? = null
    private var lastLayoutEpoch = 0
    private var lastHudCount = -1

    @JvmStatic
    fun lastStaticFp(): Long = cachedStaticFp

    @JvmStatic
    fun lastDynamicFp(): Long = cachedDynamicFp

    @JvmStatic
    fun shouldRenderHudInPass(index: Int, staticPass: Boolean): Boolean {
        val dyn = index in hudDynamic.indices && hudDynamic[index]
        return if (staticPass) !dyn else dyn
    }

    @JvmStatic
    fun isHudDynamic(index: Int): Boolean = index in hudDynamic.indices && hudDynamic[index]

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

    @JvmStatic
    fun hasActiveOverlay(): Boolean {
        for (i in 0 until overlays.size) {
            if (overlays[i].hash() != 0L) return true
        }
        return false
    }

    @JvmStatic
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
    fun beginEngineerCapture(staticPass: Boolean) {
        if (staticPass) liveMapMode = LIVE_NONE
    }

    @JvmStatic
    fun clearLiveMapPlayers() {
        liveMapMode = LIVE_NONE
    }

    @JvmStatic
    fun hasLiveMapPlayers(): Boolean = liveMapMode != LIVE_NONE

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
        val frame = nowNs / FRAME_NS
        currentFrame = frame
        val screen = mc.gui.screen()
        val list = ModuleManager.hudSettingsCache
        val layout = HudElement.layoutEpoch
        if (hudTick == lastFpTick && frame == lastFpFrame && screen === lastFpScreen && list.size == lastHudCount && layout == lastLayoutEpoch) {
            return cachedDynamicFp
        }
        val tickChanged = hudTick != lastFpTick || screen !== lastFpScreen || list.size != lastHudCount || layout != lastLayoutEpoch
        lastLayoutEpoch = layout
        lastFpTick = hudTick
        lastFpFrame = frame
        lastFpScreen = screen
        lastHudCount = list.size

        var base = 0x517CC1B727220A95L
        val editing = screen is HudEditor
        base = mix(base, if (screen === HudManager) 1 else 0)
        base = mix(base, if (LocationUtils.isInSkyblock) 1 else 0)
        val inDungeons = DungeonUtils.inDungeons
        val inSim = P3Sim.inSim
        base = mix(base, if (inDungeons) 1 else 0)
        base = mix(base, if (DungeonUtils.inBoss) 1 else 0)
        base = mix(base, if (DungeonUtils.inClear) 1 else 0)
        base = mix(base, if (inSim) 1 else 0)

        var sHash = if (tickChanged) base else cachedStaticFp
        var dHash = base
        // ClickGUI open -> 20Hz dynamic preview, 4Hz static preview
        if (screen is AdmClickGui) {
            dHash = mix(dHash, hudTick)
            if (tickChanged) sHash = mix(sHash, hudTick / 5)
        }

        if (list.size > hudLastHash.size) {
            val newSize = maxOf(list.size, hudLastHash.size * 2)
            hudLastHash = hudLastHash.copyOf(newSize)
            hudLastChangeTick = hudLastChangeTick.copyOf(newSize)
            hudLastDecayTick = hudLastDecayTick.copyOf(newSize)
            hudVolatile = hudVolatile.copyOf(newSize)
            hudDynamic = hudDynamic.copyOf(newSize)
        }

        for (i in list.indices) {
            val wasDyn = hudDynamic[i]
            // Static HUDs only re-hash on tick/screen changes unless editing in HudEditor
            if (!tickChanged && !editing && !wasDyn) {
                dHash = mix(dHash, i xor 0x1111)
                continue
            }
            val setting = list[i]
            val enabled = setting.isEnabled
            if (!enabled) {
                val dyn = if (tickChanged) updateVolatility(i, hudTick, 0L, false) else wasDyn
                if (dyn) dHash = mix(dHash, 0) else if (tickChanged) sHash = mix(sHash, 0)
                continue
            }

            val hud = setting.hud
            val gate = if (editing) HudPhaseRules.ALWAYS_PATH else HudPhases.gate(hud)
            if (gate == HudPhaseRules.HIDDEN) {
                val dyn = if (tickChanged) updateVolatility(i, hudTick, gate.toLong(), false) else wasDyn
                if (dyn) dHash = mix(dHash, gate) else if (tickChanged) sHash = mix(sHash, gate)
                continue
            }
            val state = setting.stateHash?.invoke() ?: hudTick.toLong()
            var itemHash = 1L
            if (gate == HudPhaseRules.SHOWN) itemHash = mix(itemHash, gate)
            itemHash = mix(itemHash, hud.x)
            itemHash = mix(itemHash, hud.y)
            itemHash = mix(itemHash, java.lang.Float.floatToRawIntBits(hud.scale))
            itemHash = mix(itemHash, hud.centerOffset)
            itemHash = mixLong(itemHash, state)

            val allowDynamic = setting.name != "Dungeon Map"
            if (io.github.aeterna.prof.AeternaProfiler.active && tickChanged && itemHash != hudLastHash[i]) {
                io.github.aeterna.prof.AeternaProfiler.recordHudWidgetChange(setting.name)
            }
            val dyn = if (tickChanged) updateVolatility(i, hudTick, itemHash, allowDynamic) else wasDyn
            if (dyn) {
                dHash = mixLong(dHash, itemHash)
                if (tickChanged) sHash = mix(sHash, i xor 0x2222)
            } else {
                if (tickChanged) sHash = mixLong(sHash, itemHash)
                dHash = mix(dHash, i xor 0x1111)
            }
        }
        val liveActive = liveMapMode != LIVE_NONE && DungeonMap.enabled && DungeonUtils.inDungeons &&
            !DungeonUtils.inBoss && mc.level != null && mc.player != null && !editing
        if (liveMapMode != LIVE_NONE && !liveActive) liveMapMode = LIVE_NONE
        if (tickChanged) cachedStaticFp = sHash
        cachedDynamicFp = dHash
        return dHash
    }

    private fun updateVolatility(i: Int, hudTick: Int, hash: Long, allowDynamic: Boolean): Boolean {
        if (!allowDynamic) {
            hudLastHash[i] = hash
            hudVolatile[i] = 0
            hudDynamic[i] = false
            return false
        }
        if (hash != hudLastHash[i]) {
            hudLastHash[i] = hash
            val prevTick = hudLastChangeTick[i]
            if (prevTick != 0 && hudTick - prevTick <= VOLATILE_WINDOW_TICKS) {
                if (hudVolatile[i] < 4) hudVolatile[i]++
            } else if (hudVolatile[i] == 0) {
                hudVolatile[i] = 1
            }
            hudLastChangeTick[i] = hudTick
            hudLastDecayTick[i] = hudTick
        } else if (hudVolatile[i] > 0 && hudTick - hudLastDecayTick[i] >= VOLATILE_WINDOW_TICKS) {
            hudVolatile[i]--
            hudLastDecayTick[i] = hudTick
        }
        val dyn = hudVolatile[i] >= 2
        hudDynamic[i] = dyn
        return dyn
    }

    @JvmStatic
    fun mix(h: Long, v: Int): Long = (h xor (v.toLong() and 0xFFFFFFFFL)) * 0x100000001B3L

    @JvmStatic
    fun mixLong(h: Long, v: Long): Long = (h xor v) * 0x100000001B3L
}
