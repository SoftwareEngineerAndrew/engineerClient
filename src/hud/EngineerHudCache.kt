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
    // HudVersions.packets at this frame (0 = Packet-Fresh HUD Hashes off)
    private var currentPackets = 0

    private var hudLastHash = LongArray(128)
    private var hudLastChangeTick = IntArray(128)
    private var hudLastDecayTick = IntArray(128)
    private var hudVolatile = IntArray(128)
    private var hudSlowStreak = IntArray(128)
    private var hudDynamic = BooleanArray(128)
    private var hudTier = IntArray(128)
    // last stateHash-derived hash per widget, and whether that evaluation read frameToken (rehashed every frame then)
    private var hudItemHash = LongArray(128)
    private var hudFrameDep = BooleanArray(128)
    // Q11: widgets hashed on epoch-reuse frames (fast tier or read frameToken at the last epoch frame), in index order, and each
    // tier's fold of everything else (non-live items + every widget's tier markers) at that frame. A tier key = mixLong(const, live).
    private var liveIdx = IntArray(128)
    private var liveCount = 0
    private var constS = 0L
    private var constSlow = 0L
    private var constD = 0L
    private var constBase = 0L
    private var frameTokenRead = false
    private var cachedStaticFp = 0L
    private var cachedSlowFp = 0L
    private var cachedDynamicFp = 0L
    private var lastFpTick = Int.MIN_VALUE
    private var lastFpScreen: Any? = null
    private var lastLayoutEpoch = 0
    private var lastSettingsVersion = 0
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

    // A value that moves on server ticks (countdowns in server ticks): the server tick the client thread has handled, which
    // changes in the frame that tick's packets are handled. tickWhile would show it up to a client tick (50 ms) late, by a
    // fixed phase per session. Never 0, so a running timer is never mistaken for idle.
    @JvmStatic
    fun serverTickToken(): Long = (com.adm.utils.ServerUtils.clientServerTick.toLong() shl 1) or 1L

    fun serverTickWhile(on: Boolean): Long = if (on) serverTickToken() else 0L

    // A value that moves on both (a bow's draw in client ticks plus a server-tick countdown)
    fun anyTickWhile(on: Boolean): Long = if (on) mixLong(serverTickToken(), tickToken()) or 1L else 0L

    // Tunables.hudCountFrameNs (60/s; every frame with Uncapped Timers) while counting (hundredths shown); else idle(), changes only w/ shown value
    inline fun countWhile(on: Boolean, idle: () -> Long): Long = if (on) frameToken() else idle()

    fun countWhile(on: Boolean, idle: StateHash): Long = if (on) frameToken() else idle.hash()

    fun frameToken(): Long {
        frameTokenRead = true
        return currentFrame
    }

    // the only wall clocks a stateHash may read: mark the widget frame-dependent, so epoch reuse rehashes it every frame
    fun wallMillis(): Long {
        frameTokenRead = true
        return System.currentTimeMillis()
    }

    fun nanoTime(): Long {
        frameTokenRead = true
        return System.nanoTime()
    }

    fun linesHash(lines: () -> List<String>): OncePerTick = oncePerTick { lines().let { if (it.isEmpty()) 0L else it.hashCode().toLong() } }

    // hash computed once per tick, and again in a frame where a packet was handled (mod state changes in packet handlers)
    fun oncePerTick(hash: () -> Long): OncePerTick = OncePerTick(hash)

    class OncePerTick(private val compute: () -> Long) : StateHash {
        private var tick = Int.MIN_VALUE
        private var packets = Int.MIN_VALUE
        private var screenVersion = Int.MIN_VALUE
        private var last = 0L

        override fun hash(): Long {
            val s = io.github.aeterna.gui.HudVersions.screen
            if (tick != currentHudTick || packets != currentPackets || screenVersion != s) {
                tick = currentHudTick
                packets = currentPackets
                screenVersion = s
                // map may change under it: redraw then + next tick
                last = try { compute() } catch (_: RuntimeException) { tickToken() }
            }
            return last
        }

        operator fun invoke(): Long = hash()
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
    private var overlayPackets = Int.MIN_VALUE
    private var overlayScreen = Int.MIN_VALUE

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

    // Also re-evaluated in any frame that handled packets: an overlay turned on by a packet (room alert, relic leap, EE highlight,
    // recore) shows in that frame, not at the next gui tick (up to 50 ms later; latency audit #7). Owners need not mark it.
    private fun ensureOverlays(tick: Int) {
        val v = io.github.aeterna.gui.HudVersions.overlay
        val p = io.github.aeterna.gui.HudVersions.packets
        val s = io.github.aeterna.gui.HudVersions.screen
        if (v != overlaySeenVersion) {
            if (overlaySeenVersion != Int.MIN_VALUE) io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.OVERLAY_DIRTY_MARKS)
            overlaySeenVersion = v
            overlayTick = tick
            overlayPackets = p
            overlayScreen = s
            refreshOverlays()
        } else if (tick != overlayTick) {
            overlayTick = tick
            overlayPackets = p
            overlayScreen = s
            refreshOverlays()
        } else if (p != overlayPackets || s != overlayScreen) {
            overlayPackets = p
            overlayScreen = s
            io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.OVERLAY_PACKET_RECHECKS)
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
        // Uncapped Timers: a fresh token every engineer HUD pass (once per frame), else the Split Redraw Rate bucket
        currentFrame = if (io.github.aeterna.Tunables.hudCountUncapped) currentFrame + 1 else nowNs / io.github.aeterna.Tunables.hudCountFrameNs
        currentPackets = if (io.github.aeterna.gui.HudWaveStats.oncePerTickPackets) io.github.aeterna.gui.HudVersions.packets else 0
        val screen = mc.gui.screen()
        val list = ModuleManager.hudSettingsCache
        val layout = HudElement.layoutEpoch
        // every setting type bumps it on a real change (R4): a HUD that draws a setting redraws once, on the next HUD pass
        val settingsVersion = io.github.aeterna.gui.HudVersions.settings
        // POV Previews (Mod HUDs) hides the Dungeon Map while its views cover the screen: part of every tier's key so no
        // layer keeps a stale shown/hidden map after covering starts/ends
        val povHide = io.github.aeterna.gui.RetainedHudCache.povHidesVanilla()
        val tickChanged = hudTick != lastFpTick
        val structural = screen !== lastFpScreen || list.size != lastHudCount || layout != lastLayoutEpoch || povHide != lastPovHide ||
            settingsVersion != lastSettingsVersion
        if (!io.github.aeterna.gui.HudWaveStats.perFrameKeys && !tickChanged && !structural) return cachedDynamicFp
        // stateHash reads only tick, packet, setting or input-driven state (AGENTS.md rule 7) plus frameToken: between epochs
        // a widget's hash can only move if it read frameToken. Any open screen re-reads every frame (mouse-driven editors).
        val versionsMoved = HudEpochGate.moved(
            io.github.aeterna.gui.HudVersions.packets, io.github.aeterna.gui.HudVersions.settings, io.github.aeterna.gui.HudVersions.input,
            io.github.aeterna.gui.HudVersions.data, mc.window.guiScaledWidth, mc.window.guiScaledHeight,
        )
        val epochMoved = tickChanged || structural || screen != null || versionsMoved
        val reuse = io.github.aeterna.gui.HudWaveStats.epochKeys && !epochMoved
        val shadow = reuse && io.github.aeterna.gui.HudWaveStats.epochKeysShadow
        if (reuse) io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.EPOCH_REUSED_FRAMES)
        if (shadow) io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.EPOCH_SHADOW_CHECKS)
        if (tickChanged && io.github.aeterna.gui.HudWaveStats.eventOverlays) ensureOverlays()
        // debug-HUD text for this tick, before any widget's stateHash reads its version
        if (tickChanged) SnapshotLines.tickAll(hudTick)
        lastPovHide = povHide
        lastLayoutEpoch = layout
        lastSettingsVersion = settingsVersion
        lastFpTick = hudTick
        lastFpScreen = screen
        lastHudCount = list.size

        var base = 0x517CC1B727220A95L
        base = mix(base, if (screen === HudManager) 1 else 0)
        base = mix(base, if (LocationUtils.isInSkyblock) 1 else 0)
        base = mix(base, if (DungeonUtils.inDungeons) 1 else 0)
        base = mix(base, if (DungeonUtils.inBoss) 1 else 0)
        base = mix(base, if (DungeonUtils.inClear) 1 else 0)
        base = mix(base, if (P3Sim.inSim) 1 else 0)
        base = mix(base, if (povHide) 1 else 0)
        // a setting edit (Click GUI preview included) re-keys every tier once; nothing redraws while settings stand still
        base = mix(base, settingsVersion)

        var sHash = base
        var slowHash = base
        var dHash = base

        if (list.size > hudLastHash.size) {
            val newSize = maxOf(list.size, hudLastHash.size * 2)
            hudLastHash = hudLastHash.copyOf(newSize)
            hudLastChangeTick = hudLastChangeTick.copyOf(newSize)
            hudLastDecayTick = hudLastDecayTick.copyOf(newSize)
            hudVolatile = hudVolatile.copyOf(newSize)
            hudSlowStreak = hudSlowStreak.copyOf(newSize)
            hudDynamic = hudDynamic.copyOf(newSize)
            hudTier = hudTier.copyOf(newSize)
            hudItemHash = hudItemHash.copyOf(newSize)
            hudFrameDep = hudFrameDep.copyOf(newSize)
        }

        // Every widget is hashed in every frame an epoch moved (its own oncePerTick wrappers keep costly state at tick / packet
        // cadence); on reuse frames only the live list (fast tier + frame-token readers) is hashed and the rest comes from the
        // const folds of the last epoch frame (stateHash inputs move only with an epoch: AGENTS.md rule 7; Epoch Keys Shadow
        // re-walks everything and counts misses). Tiers are reclassified once per tick. A widget mixes its hash into its own tier
        // and a fixed marker into the others, so a tier change moves both layers in the same frame (recaptured together).
        // base reads area / sim flags directly: a change between epochs takes the full fold (old code re-read them every frame)
        if (reuse && !shadow && base == constBase) {
            io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.ENG_LIVE_FOLD_FRAMES)
            io.github.aeterna.gui.HudWaveStats.add(io.github.aeterna.gui.HudWaveStats.ENG_LIVE_WIDGETS, liveCount.toLong())
            var ls = 0L; var lslow = 0L; var ld = 0L
            for (j in 0 until liveCount) {
                val i = liveIdx[j]
                val h = hashWidget(i, list[i], hudTick)
                when (hudTier[i]) {
                    TIER_FAST -> ld = mixLong(ld, h)
                    TIER_SLOW -> lslow = mixLong(lslow, h)
                    else -> ls = mixLong(ls, h)
                }
            }
            sHash = mixLong(constS, ls)
            slowHash = mixLong(constSlow, lslow)
            dHash = mixLong(constD, ld)
        } else {
            io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.ENG_FULL_FOLD_FRAMES)
            var cs = sHash; var cslow = slowHash; var cd = dHash
            var ls = 0L; var lslow = 0L; var ld = 0L
            var n = 0
            if (liveIdx.size < list.size) liveIdx = IntArray(maxOf(list.size, liveIdx.size * 2))
            for (i in list.indices) {
                val setting = list[i]
                val itemHash = if (reuse && !hudFrameDep[i] && hudTier[i] != TIER_FAST) {
                    val kept = hudItemHash[i]
                    // shadow: reuse is true here only with Epoch Keys Shadow on
                    val full = hashWidget(i, setting, hudTick)
                    if (full != kept) {
                        io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.EPOCH_WIDGET_MISMATCH)
                        // a stateHash input that moves with no tick, packet, setting or input event (AGENTS.md rule 7)
                        if (mismatchLogs++ < 32) io.github.aeterna.Aeterna.LOG.warn("[HUD][EPOCH_MISMATCH] widget={}", setting.name)
                    }
                    full
                } else {
                    hashWidget(i, setting, hudTick)
                }
                val allowDynamic = widgetAllowDynamic
                val tier = if (tickChanged) {
                    if (io.github.aeterna.prof.AeternaProfiler.active && itemHash != hudLastHash[i]) {
                        io.github.aeterna.prof.AeternaProfiler.recordHudWidgetChange(setting.name)
                    }
                    updateTier(i, hudTick, itemHash, allowDynamic)
                } else {
                    hudTier[i]
                }
                val live = tier == TIER_FAST || hudFrameDep[i]
                if (live) liveIdx[n++] = i
                when (tier) {
                    TIER_FAST -> {
                        ld = mixLong(ld, itemHash)
                        cs = mix(cs, i xor 0x2222)
                        cslow = mix(cslow, i xor 0x3333)
                    }
                    TIER_SLOW -> {
                        if (live) lslow = mixLong(lslow, itemHash) else cslow = mixLong(cslow, itemHash)
                        cs = mix(cs, i xor 0x2222)
                        cd = mix(cd, i xor 0x1111)
                    }
                    else -> {
                        if (live) ls = mixLong(ls, itemHash) else cs = mixLong(cs, itemHash)
                        cslow = mix(cslow, i xor 0x3333)
                        cd = mix(cd, i xor 0x1111)
                    }
                }
            }
            liveCount = n
            constBase = base
            constS = cs; constSlow = cslow; constD = cd
            sHash = mixLong(cs, ls)
            slowHash = mixLong(cslow, lslow)
            dHash = mixLong(cd, ld)
        }
        val liveActive = liveMapMode != LIVE_NONE && DungeonMap.enabled && DungeonUtils.inDungeons &&
            !DungeonUtils.inBoss && mc.level != null && mc.player != null
        if (liveMapMode != LIVE_NONE && !liveActive) liveMapMode = LIVE_NONE
        cachedStaticFp = sHash
        cachedSlowFp = slowHash
        cachedDynamicFp = dHash
        return dHash
    }

    private var mismatchLogs = 0
    // allowDynamic of the last hashWidget call
    private var widgetAllowDynamic = false

    private fun hashWidget(i: Int, setting: com.adm.clickgui.settings.impl.HUDSetting, hudTick: Int): Long {
        io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.WIDGET_HASHES)
        frameTokenRead = false
        widgetAllowDynamic = false
        val itemHash: Long = if (!setting.isEnabled) {
            0L
        } else {
            val hud = setting.hud
            val gate = HudPhases.gate(hud)
            if (gate == HudPhaseRules.HIDDEN) {
                gate.toLong()
            } else {
                val sh = setting.stateHash
                val state = if (sh != null) sh.hash() else hudTick.toLong()
                var h = 1L
                if (gate == HudPhaseRules.SHOWN) h = mix(h, gate)
                h = mix(h, hud.x)
                h = mix(h, hud.y)
                h = mix(h, java.lang.Float.floatToRawIntBits(hud.scale))
                h = mix(h, hud.centerOffset)
                widgetAllowDynamic = !setting.alwaysStatic
                mixLong(h, state)
            }
        }
        hudItemHash[i] = itemHash
        hudFrameDep[i] = frameTokenRead
        return itemHash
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
                if (delta <= io.github.aeterna.Tunables.hudVolatileWindowTicks) {
                    if (hudVolatile[i] < 4) hudVolatile[i]++
                    if (delta < io.github.aeterna.Tunables.hudSlowCadenceTicks) {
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
        } else if (hudVolatile[i] > 0 && hudTick - hudLastDecayTick[i] >= io.github.aeterna.Tunables.hudVolatileWindowTicks) {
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

// The event counters a HUD epoch is made of (EngineerHudCache.computeFingerprint): true when any moved since the last frame.
// Between epochs widget hashes are reused, so state a widget reads must announce itself through one of these counters.
internal object HudEpochGate {
    private var packets = Int.MIN_VALUE
    private var settings = Int.MIN_VALUE
    private var input = Int.MIN_VALUE
    private var data = Int.MIN_VALUE
    private var guiW = -1
    private var guiH = -1

    fun moved(packets: Int, settings: Int, input: Int, data: Int, guiW: Int, guiH: Int): Boolean {
        val moved = packets != this.packets || settings != this.settings || input != this.input || data != this.data ||
            guiW != this.guiW || guiH != this.guiH
        this.packets = packets; this.settings = settings; this.input = input; this.data = data; this.guiW = guiW; this.guiH = guiH
        return moved
    }
}
