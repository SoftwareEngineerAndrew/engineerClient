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
    const val TIER_STATIC = 0
    const val TIER_SLOW = 1
    const val TIER_FAST = 2

    private const val LIVE_NONE = 0
    private const val LIVE_ADM = 1
    private const val LIVE_LCM = 2

    private val liveMapPose = Matrix3x2f()
    private var liveMapMode = LIVE_NONE
    private var currentHudTick = 0
    private var currentFrame = 0L
    private const val FRAME_NS = 1_000_000_000L / 60
    private const val VOLATILE_WINDOW_TICKS = 40
    // Slow-updating widgets (>= 8 ticks between changes, <= 2.5 Hz such as 2 Hz stats/clock) get their own isolated layer.
    private const val SLOW_CADENCE_TICKS = 8

    private var hudLastHash = LongArray(128)
    private var hudLastChangeTick = IntArray(128)
    private var hudLastDecayTick = IntArray(128)
    private var hudVolatile = IntArray(128)
    private var hudSlowStreak = IntArray(128)
    private var hudDynamic = BooleanArray(128)
    private var hudTier = IntArray(128)
    private var cachedStaticFp = 0L
    private var cachedSlowFp = 0L
    private var cachedDynamicFp = 0L
    private var lastFpTick = Int.MIN_VALUE
    private var lastFpFrame = Long.MIN_VALUE
    private var lastFpScreen: Any? = null
    private var lastLayoutEpoch = 0
    private var lastHudCount = -1
    private var lastPovHide = false

    @JvmStatic
    fun lastStaticFp(): Long = cachedStaticFp

    @JvmStatic
    fun lastSlowFp(): Long = cachedSlowFp

    @JvmStatic
    fun lastDynamicFp(): Long = cachedDynamicFp

    @JvmStatic
    fun shouldRenderHudInPass(index: Int, staticPass: Boolean): Boolean {
        val tier = if (index in hudTier.indices) hudTier[index] else TIER_STATIC
        return if (staticPass) tier == TIER_STATIC else tier != TIER_STATIC
    }

    @JvmStatic
    fun shouldRenderHudInTier(index: Int, tier: Int): Boolean {
        val current = if (index in hudTier.indices) hudTier[index] else TIER_STATIC
        return current == tier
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

    // Overlay activity is event-driven: re-evaluated once per gui tick (computeFingerprint's tick branch, or lazily on the
    // first read of a new tick while the retained cache is bypassed) and on HudVersions.markOverlayDirty() (LeapMenu's
    // packet path). Per-frame callers read the cached flags.
    private var overlayFlags = BooleanArray(0)
    private var overlayActive = false
    private var overlayTick = Int.MIN_VALUE
    private var overlaySeenVersion = Int.MIN_VALUE

    // fullscreen under HUDs; drawn live every frame while hash != 0 (tracked on the tick)
    fun overlay(name: String, hash: () -> Long, draw: (GuiGraphicsExtractor) -> Unit) {
        overlays += Overlay(name, hash, draw)
        overlayTick = Int.MIN_VALUE
    }

    private fun refreshOverlays() {
        if (overlayFlags.size != overlays.size) overlayFlags = BooleanArray(overlays.size)
        var any = false
        for (i in overlays.indices) {
            val on = try { overlays[i].hash() != 0L } catch (_: RuntimeException) { false }
            overlayFlags[i] = on
            if (on) any = true
        }
        overlayActive = any
        io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.OVERLAY_RECOMPUTES)
    }

    private fun ensureOverlays() = ensureOverlays(mc.gui.hud.guiTicks)

    // test seam: overlay activity as seen on gui tick `tick`
    internal fun overlayActiveAt(tick: Int): Boolean {
        ensureOverlays(tick)
        return overlayActive
    }

    private fun ensureOverlays(tick: Int) {
        val v = io.github.aeterna.gui.HudVersions.overlay
        if (v != overlaySeenVersion) {
            if (overlaySeenVersion != Int.MIN_VALUE) io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.OVERLAY_DIRTY_MARKS)
            overlaySeenVersion = v
            overlayTick = tick
            refreshOverlays()
        } else if (tick != overlayTick) {
            overlayTick = tick
            refreshOverlays()
        }
    }

    @JvmStatic
    fun hasActiveOverlay(): Boolean {
        if (!io.github.aeterna.gui.HudWaveStats.eventOverlays) {
            for (i in 0 until overlays.size) {
                if (overlays[i].hash() != 0L) return true
            }
            return false
        }
        ensureOverlays()
        return overlayActive
    }

    @JvmStatic
    fun drawOverlays(g: GuiGraphicsExtractor) {
        if (mc.gui.hud.isHidden) return
        if (!io.github.aeterna.gui.HudWaveStats.eventOverlays) {
            for (i in overlays.indices) {
                val o = overlays[i]
                if (o.hash() != 0L) EngineerClient.safely(o.name) { o.draw(g) }
            }
            return
        }
        ensureOverlays()
        if (!overlayActive) return
        for (i in overlays.indices) {
            if (i < overlayFlags.size && overlayFlags[i]) {
                val o = overlays[i]
                EngineerClient.safely(o.name) { o.draw(g) }
            }
        }
    }

    // true when drawOverlays will queue something this frame (callers skip the empty stratum otherwise)
    @JvmStatic
    fun willDrawOverlays(): Boolean = !mc.gui.hud.isHidden && hasActiveOverlay()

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
            mc.level == null || mc.player == null || HudEditor.isOpen() ||
            io.github.aeterna.gui.RetainedHudCache.povHidesVanilla()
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
        // POV Previews (Mod HUDs) hides the Dungeon Map while its views cover the screen: part of every tier's key so no
        // layer keeps a stale shown/hidden map after covering starts/ends
        val povHide = io.github.aeterna.gui.RetainedHudCache.povHidesVanilla()
        if (hudTick == lastFpTick && frame == lastFpFrame && screen === lastFpScreen && list.size == lastHudCount && layout == lastLayoutEpoch && povHide == lastPovHide) {
            return cachedDynamicFp
        }
        val tickChanged = hudTick != lastFpTick || screen !== lastFpScreen || list.size != lastHudCount || layout != lastLayoutEpoch || povHide != lastPovHide
        lastPovHide = povHide
        if (tickChanged && io.github.aeterna.gui.HudWaveStats.eventOverlays) ensureOverlays()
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
        base = mix(base, if (povHide) 1 else 0)

        var sHash = if (tickChanged) base else cachedStaticFp
        var slowHash = if (tickChanged) base else cachedSlowFp
        var dHash = base
        // ClickGUI open -> 20Hz fast preview, 2Hz slow preview, 4Hz static preview
        if (screen is AdmClickGui) {
            dHash = mix(dHash, hudTick)
            if (tickChanged) {
                slowHash = mix(slowHash, hudTick / 10)
                sHash = mix(sHash, hudTick / 5)
            }
        }

        if (list.size > hudLastHash.size) {
            val newSize = maxOf(list.size, hudLastHash.size * 2)
            hudLastHash = hudLastHash.copyOf(newSize)
            hudLastChangeTick = hudLastChangeTick.copyOf(newSize)
            hudLastDecayTick = hudLastDecayTick.copyOf(newSize)
            hudVolatile = hudVolatile.copyOf(newSize)
            hudSlowStreak = hudSlowStreak.copyOf(newSize)
            hudDynamic = hudDynamic.copyOf(newSize)
            hudTier = hudTier.copyOf(newSize)
        }

        for (i in list.indices) {
            val prevTier = hudTier[i]
            // Static & 2 Hz slow HUDs only re-hash on tick/screen changes unless editing in HudEditor
            if (!tickChanged && !editing && prevTier != TIER_FAST) {
                dHash = mix(dHash, i xor 0x1111)
                continue
            }
            val setting = list[i]
            val enabled = setting.isEnabled
            if (!enabled) {
                val tier = if (tickChanged) updateTier(i, hudTick, 0L, false) else prevTier
                when (tier) {
                    TIER_FAST -> {
                        dHash = mix(dHash, 0)
                        if (tickChanged) {
                            sHash = mix(sHash, i xor 0x2222)
                            slowHash = mix(slowHash, i xor 0x3333)
                        }
                    }
                    TIER_SLOW -> {
                        if (tickChanged) {
                            slowHash = mix(slowHash, 0)
                            sHash = mix(sHash, i xor 0x2222)
                        }
                        dHash = mix(dHash, i xor 0x1111)
                    }
                    else -> {
                        if (tickChanged) {
                            sHash = mix(sHash, 0)
                            slowHash = mix(slowHash, i xor 0x3333)
                        }
                        dHash = mix(dHash, i xor 0x1111)
                    }
                }
                continue
            }

            val hud = setting.hud
            val gate = if (editing) HudPhaseRules.ALWAYS_PATH else HudPhases.gate(hud)
            if (gate == HudPhaseRules.HIDDEN) {
                val tier = if (tickChanged) updateTier(i, hudTick, gate.toLong(), false) else prevTier
                when (tier) {
                    TIER_FAST -> {
                        dHash = mix(dHash, gate)
                        if (tickChanged) {
                            sHash = mix(sHash, i xor 0x2222)
                            slowHash = mix(slowHash, i xor 0x3333)
                        }
                    }
                    TIER_SLOW -> {
                        if (tickChanged) {
                            slowHash = mix(slowHash, gate)
                            sHash = mix(sHash, i xor 0x2222)
                        }
                        dHash = mix(dHash, i xor 0x1111)
                    }
                    else -> {
                        if (tickChanged) {
                            sHash = mix(sHash, gate)
                            slowHash = mix(slowHash, i xor 0x3333)
                        }
                        dHash = mix(dHash, i xor 0x1111)
                    }
                }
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
            val tier = if (tickChanged) updateTier(i, hudTick, itemHash, allowDynamic) else prevTier
            when (tier) {
                TIER_FAST -> {
                    dHash = mixLong(dHash, itemHash)
                    if (tickChanged) {
                        sHash = mix(sHash, i xor 0x2222)
                        slowHash = mix(slowHash, i xor 0x3333)
                    }
                }
                TIER_SLOW -> {
                    if (tickChanged) {
                        slowHash = mixLong(slowHash, itemHash)
                        sHash = mix(sHash, i xor 0x2222)
                    }
                    dHash = mix(dHash, i xor 0x1111)
                }
                else -> {
                    if (tickChanged) {
                        sHash = mixLong(sHash, itemHash)
                        slowHash = mix(slowHash, i xor 0x3333)
                    }
                    dHash = mix(dHash, i xor 0x1111)
                }
            }
        }
        val liveActive = liveMapMode != LIVE_NONE && DungeonMap.enabled && DungeonUtils.inDungeons &&
            !DungeonUtils.inBoss && mc.level != null && mc.player != null && !editing
        if (liveMapMode != LIVE_NONE && !liveActive) liveMapMode = LIVE_NONE
        if (tickChanged) {
            cachedStaticFp = sHash
            cachedSlowFp = slowHash
        }
        cachedDynamicFp = dHash
        return dHash
    }

    internal fun resetTiersForTest() {
        hudLastHash.fill(0L)
        hudLastChangeTick.fill(0)
        hudLastDecayTick.fill(0)
        hudVolatile.fill(0)
        hudSlowStreak.fill(0)
        hudDynamic.fill(false)
        hudTier.fill(TIER_STATIC)
    }

    internal fun stepTierForTest(i: Int, hudTick: Int, hash: Long, allowDynamic: Boolean = true): Int =
        updateTier(i, hudTick, hash, allowDynamic)

    private fun updateTier(i: Int, hudTick: Int, hash: Long, allowDynamic: Boolean): Int {
        if (!allowDynamic) {
            hudLastHash[i] = hash
            hudVolatile[i] = 0
            hudSlowStreak[i] = 0
            hudDynamic[i] = false
            hudTier[i] = TIER_STATIC
            return TIER_STATIC
        }
        var fastDelta = false
        if (hash != hudLastHash[i]) {
            hudLastHash[i] = hash
            val prevTick = hudLastChangeTick[i]
            val delta = hudTick - prevTick
            // Ignore 0-tick deltas caused by screen open/close so 2 Hz widgets never falsely promote to TIER_FAST.
            if (prevTick != 0 && delta > 0) {
                if (delta <= VOLATILE_WINDOW_TICKS) {
                    if (hudVolatile[i] < 4) hudVolatile[i]++
                    if (delta < SLOW_CADENCE_TICKS) {
                        fastDelta = true
                        hudSlowStreak[i] = 0
                    } else if (hudSlowStreak[i] < 4) {
                        hudSlowStreak[i]++
                    }
                } else {
                    hudSlowStreak[i] = 4
                }
            } else if (hudVolatile[i] == 0) {
                hudVolatile[i] = 1
            }
            hudLastChangeTick[i] = hudTick
            hudLastDecayTick[i] = hudTick
        } else if (hudVolatile[i] > 0 && hudTick - hudLastDecayTick[i] >= VOLATILE_WINDOW_TICKS) {
            hudVolatile[i]--
            hudLastDecayTick[i] = hudTick
        }
        val tier = when {
            hudVolatile[i] < 2 -> TIER_STATIC
            fastDelta -> TIER_FAST
            hudTier[i] == TIER_FAST && hudSlowStreak[i] < 3 -> TIER_FAST
            else -> TIER_SLOW
        }
        hudDynamic[i] = tier != TIER_STATIC
        hudTier[i] = tier
        return tier
    }

    @JvmStatic
    fun mix(h: Long, v: Int): Long = (h xor (v.toLong() and 0xFFFFFFFFL)) * 0x100000001B3L

    @JvmStatic
    fun mixLong(h: Long, v: Long): Long = (h xor v) * 0x100000001B3L
}
