package com.engineerclient.performance

import com.adm.clickgui.settings.AlwaysActive
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.events.TickEvent
import com.adm.events.core.PostGuard
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.engineerclient.culling.CullState
import com.engineerclient.culling.ParticleCulling
import com.engineerclient.hud.EngineerHudCache
import com.adm.features.impl.render.Camera
import com.engineerclient.misc.OnScreen
import com.engineerclient.pov.PiecePool
import com.engineerclient.pov.PoseShare
import io.github.aeterna.culling.NameTagVisibility
import io.github.aeterna.prof.AeternaProfiler
import java.util.Locale

// Hook wave: per-frame / per-entity / per-particle hook costs (A/B switch per change) + "Hook Engine HUD" debug overlay
// and the /aeterna prof "hookWave" section. Module off = every switched path on its old behaviour.
@AlwaysActive
object HookEngine : Module(
    name = "Hook Engine",
    category = Category.custom("Performance", 10, 230),
    description = "Keeps per-frame hooks (particles, entities, events, nametags, zoom, sound, HUD placement) to the work that changes something. Off = old behaviour (for A/B testing).",
    key = null,
    toggled = true,
) {
    private val particlesDropdown by DropdownSetting("Particles", desc = "Particle Culling's per-particle draw hook.")
    private val lazyParticleCull by BooleanSetting("Lazy Particle Cull", true, desc = "The hidden-room check runs only for particles the camera would draw. Off = every particle is checked (old order).").withDependency { particlesDropdown }

    private val nametagsDropdown by DropdownSetting("Nametags", desc = "Nametag wall checks.")
    private val nametagRaysWhenRead by BooleanSetting("Nametag Rays Only When Read", true, desc = "Each named mob's behind-a-wall ray is only traced when Render Engine's Instant Hide will use it. Off = traced for every named mob every frame even with Render Engine off (old).").withDependency { nametagsDropdown }

    private val povDropdown by DropdownSetting("Pose POV", desc = "POV Previews graphics memory and teammate sharing.")
    private val freeRoomPieces by BooleanSetting("Free Room Pieces Each Run", true, desc = "When a run ends, the dungeon room geometry POV Previews uploaded for it is freed and emptied graphics buffers are closed (boss arena kept). Off = kept until Pose POV is turned off (old).").withDependency { povDropdown }
    private val adoptInFlightDecodes by BooleanSetting("Adopt In-Flight Room Decodes", true, desc = "A room piece still being decoded when a run ends is kept if the new run asked for the exact same piece meanwhile (same room in the same spot), instead of being thrown away and decoded again. Off = always thrown away (old).").withDependency { povDropdown }

    private val smallDropdown by DropdownSetting("Small Hooks", desc = "Zoom, sound gain and HUD placement hooks.")
    private val zoomIdleSkip by BooleanSetting("Zoom Idle Skip", true, desc = "While the zoom isn't moving, the camera's field of view is passed through without reading the clock. Off = eased every frame (old).").withDependency { smallDropdown }
    private val gainOnlyWhenBoosted by BooleanSetting("Sound Gain Only When Boosted", true, desc = "A sound's gain cap is only changed when it is boosted past 100% (or put back after). Off = set on every volume update (old).").withDependency { smallDropdown }
    private val hudClampAtDraw by BooleanSetting("HUD Clamp Without Moving", true, desc = "HUDs that would be off screen are drawn clamped inside it without moving their saved positions. Off = moved in, drawn and moved back every draw (old).").withDependency { smallDropdown }

    private val eventsDropdown by DropdownSetting("Events", desc = "Event objects built by game hooks.")
    private val skipUnheard by BooleanSetting("Skip Unheard Events", true, desc = "Game hooks (screens, menus, boss bar, clicks, chat, entities, terminals) only build an event when something listens to it. Off = always built and sent (old).").withDependency { eventsDropdown }
    private val reuseHotEvents by BooleanSetting("Reuse Hot Events", true, desc = "The per-particle and per-boss-bar events are one reused object instead of a new one for every particle / bar drawn. Off = new each time (old).").withDependency { eventsDropdown }

    // -- overlay (2 Hz)
    private var hudBucket = Long.MIN_VALUE
    private var hudLines: List<String> = emptyList()
    private var hudWidth = 0
    @Volatile private var overlayOn = false

    private val overlay by HUD(
        "Hook Engine HUD",
        "Debug: per-frame hook work (particle cull checks, entity hide checks, skipped events, nametag rays, POV pools, zoom/sound/HUD clamp).",
        true,
        10,
        230,
        1f,
    ) { example ->
        val lines = if (example) listOf("Particles lazy | spawn 120/s of 900/s | render 40/s of 300/s") else hudLines()
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; if (example) w = maxOf(w, mc.font.width(l)) }
        (if (example) w else hudWidth) to y
    }.withStateHash {
        if (!overlayOn) 0L else (EngineerHudCache.tickToken() / 10L) * 2L + 1L
    }

    // -- counters: name -> session-total reader. Overlay shows per-second rates, prof the session deltas.
    private val counters: List<Pair<String, () -> Long>> = listOf(
        "particleSpawnChecked" to { CullState.totalParticlesSpawnChecked },
        "particleSpawnCulled" to { CullState.totalParticlesSpawnCulled },
        "particleRenderChecked" to { CullState.totalParticlesRenderChecked },
        "particleRenderCulled" to { CullState.totalParticlesRenderCulled },
        "simBotChecks" to { HookStats.simBotChecks },
        "simBotHidden" to { HookStats.simBotHidden },
        "eventsSkipped" to { PostGuard.skipped() },
        "nametagLosComputed" to { NameTagVisibility.stateLosComputed },
        "nametagLosSkipped" to { NameTagVisibility.stateLosSkipped },
        "povPieceHits" to { PiecePool.hits },
        "povPieceCrossRunHits" to { PiecePool.crossRunHits },
        "povPieceRefetchedAfterFree" to { PiecePool.crossRunRefetches },
        "povPieceRequests" to { PiecePool.asked },
        "povRunsEnded" to { PiecePool.runsEnded },
        "povPiecesFreed" to { PiecePool.piecesFreed },
        "povPiecesKept" to { PiecePool.piecesKept },
        "povBytesFreed" to { PiecePool.bytesFreed },
        "povPoolsClosed" to { PiecePool.poolsClosed },
        "povStaleDecodesDropped" to { PiecePool.staleDecodesDropped },
        "povStaleDecodesAdopted" to { PiecePool.staleDecodesAdopted },
        "poseShareNameCacheHits" to { PoseShare.lowerHits },
        "poseShareNameCacheMisses" to { PoseShare.lowerMisses },
        "poseSharePartyRebuilds" to { PoseShare.partyRebuilds },
        "poseSharePartyReuses" to { PoseShare.partyReuses },
        "zoomIdleFrames" to { Camera.ease.idleCalls },
        "zoomEaseFrames" to { Camera.ease.easeCalls },
        "soundGainSets" to { HookStats.monoGainSets },
        "soundGainSkipped" to { HookStats.monoGainSkipped },
        "hudClampChecks" to { HookStats.hudClampChecks },
        "hudClampMoved" to { HookStats.hudClampMoved },
        "particleGateCalls" to { HookStats.particleGateCalls },
        "bossBarGateCalls" to { HookStats.bossBarGateCalls },
        "eventsReused" to { com.adm.events.core.EventReuse.reused },
        "eventsFreshBusy" to { com.adm.events.core.EventReuse.freshBusy },
        "eventsFreshOff" to { com.adm.events.core.EventReuse.freshOff },
    )
    private var start = LongArray(counters.size)
    private val prev = LongArray(counters.size)
    private val rate = LongArray(counters.size)
    // -1 = HUD off: the first tick it is on primes prev, so its first window is a real second
    private var winTick = -1L

    init {
        on<TickEvent.End> {
            sync()
            if (!overlayOn) winTick = -1L
            else if (++winTick % 20L == 0L) window()
        }
        SubscribeWhile.watch { sync() }
        AeternaProfiler.hookWaveJson = java.util.function.Supplier { json() }
        AeternaProfiler.hookWaveStart = Runnable { snapshotStart() }
    }

    private fun sync() {
        val on = enabled
        ParticleCulling.lazyRenderCheck = on && lazyParticleCull
        PostGuard.enabled = on && skipUnheard
        com.adm.events.core.EventReuse.enabled = on && reuseHotEvents
        NameTagVisibility.losOnlyWhenRead = on && nametagRaysWhenRead
        PiecePool.freeRoomPiecesOnRun = on && freeRoomPieces
        PiecePool.adoptInFlightDecodes = on && adoptInFlightDecodes
        Camera.ease.idleSkip = on && zoomIdleSkip
        HookStats.monoGainOnlyWhenBoosted = on && gainOnlyWhenBoosted
        OnScreen.clampAtDraw = on && hudClampAtDraw
        overlayOn = on && overlay.enabled
    }

    private fun read(i: Int): Long = runCatching { counters[i].second() }.getOrDefault(0L)

    // 1 s window (20 client ticks)
    private fun window() {
        for (i in counters.indices) { val v = read(i); rate[i] = v - prev[i]; prev[i] = v }
    }

    private fun r(name: String): Long = rate[counters.indexOfFirst { it.first == name }]

    private fun hudLines(): List<String> {
        val bucket = EngineerHudCache.tickToken() / 10L
        if (bucket == hudBucket) return hudLines
        hudBucket = bucket
        val f = Locale.ROOT
        val lines = ArrayList<String>(8)
        lines += String.format(f, "Particles %s | spawn culled %d/s of %d/s | render culled %d/s of %d/s checked",
            if (ParticleCulling.lazyRenderCheck) "lazy" else "ALL", r("particleSpawnCulled"), r("particleSpawnChecked"),
            r("particleRenderCulled"), r("particleRenderChecked"))
        lines += String.format(f, "Entity hide | sim bots %d/s hidden of %d/s checked", r("simBotHidden"), r("simBotChecks"))
        val top = PostGuard.skippedByClass().entries.sortedByDescending { it.value }.take(4).joinToString(" ") { "${it.key} ${it.value}" }
        lines += String.format(f, "Events %s | unheard skipped %d/s | since launch: %s",
            if (PostGuard.enabled) "skip" else "ALL BUILT", r("eventsSkipped"), top.ifEmpty { "none" })
        lines += String.format(f, "Hot events %s | reused %d/s fresh %d/s (nested/off-thread) %d/s (off) | particle gate %d/s bar gate %d/s",
            if (com.adm.events.core.EventReuse.enabled) "reuse" else "NEW", r("eventsReused"), r("eventsFreshBusy"), r("eventsFreshOff"),
            r("particleGateCalls"), r("bossBarGateCalls"))
        lines += String.format(f, "Nametag rays %s | render-state LOS computed %d/s, skipped %d/s (Render Engine %s)",
            if (NameTagVisibility.losOnlyWhenRead) "when read" else "ALWAYS", r("nametagLosComputed"), r("nametagLosSkipped"),
            if (io.github.aeterna.Aeterna.enabled) "on" else "off")
        lines += String.format(f, "POV pieces %s | %d in %d pools, %d/%d MB used/held | hits %d/s (%d/s older run) refetched-after-free %d | run ends: freed %d kept %d, %d pools closed",
            if (PiecePool.freeRoomPiecesOnRun) "free/run" else "KEEP", PiecePool.residentCount, PiecePool.poolCount, PiecePool.usedBytes shr 20, PiecePool.heldBytes shr 20,
            r("povPieceHits"), r("povPieceCrossRunHits"), PiecePool.crossRunRefetches, PiecePool.piecesFreed, PiecePool.piecesKept, PiecePool.poolsClosed)
        lines += String.format(f, "POV decodes in flight at run end: dropped %d adopted %d (%s)",
            PiecePool.staleDecodesDropped, PiecePool.staleDecodesAdopted, if (PiecePool.adoptInFlightDecodes) "adopt" else "DROP")
        lines += String.format(f, "PoseShare names cached %d/s missed %d/s | party rebuilt %d/s reused %d/s",
            r("poseShareNameCacheHits"), r("poseShareNameCacheMisses"), r("poseSharePartyRebuilds"), r("poseSharePartyReuses"))
        lines += String.format(f, "Zoom %s idle %d/s eased %d/s | sound gain %s set %d/s skipped %d/s | HUD clamp %s %d/s drawn, %d/s moved",
            if (Camera.ease.idleSkip) "skip" else "ALWAYS", r("zoomIdleFrames"), r("zoomEaseFrames"),
            if (HookStats.monoGainOnlyWhenBoosted) "boost-only" else "ALWAYS", r("soundGainSets"), r("soundGainSkipped"),
            if (OnScreen.clampAtDraw) "at draw" else "MOVE", r("hudClampChecks"), r("hudClampMoved"))
        // guessed numbers these hooks use (Render Engine > Tuning)
        lines += "Tun " + io.github.aeterna.Tunables.describeHooks()
        hudLines = lines
        hudWidth = lines.maxOf { mc.font.width(it) }
        return lines
    }

    private fun snapshotStart() {
        sync()
        start = LongArray(counters.size) { read(it) }
    }

    private fun json(): String {
        val sb = StringBuilder(2048).append("{")
        sb.append("\"enabled\": ").append(enabled)
        sb.append(", \"config\": {")
        sb.append("\"lazyParticleCull\": ").append(ParticleCulling.lazyRenderCheck)
        sb.append(", \"skipUnheardEvents\": ").append(PostGuard.enabled)
        sb.append(", \"reuseHotEvents\": ").append(com.adm.events.core.EventReuse.enabled)
        sb.append(", \"nametagRaysOnlyWhenRead\": ").append(NameTagVisibility.losOnlyWhenRead)
        sb.append(", \"freeRoomPiecesEachRun\": ").append(PiecePool.freeRoomPiecesOnRun)
        sb.append(", \"zoomIdleSkip\": ").append(Camera.ease.idleSkip)
        sb.append(", \"soundGainOnlyWhenBoosted\": ").append(HookStats.monoGainOnlyWhenBoosted)
        sb.append(", \"hudClampWithoutMoving\": ").append(OnScreen.clampAtDraw)
        sb.append("}")
        sb.append(", \"povPools\": {\"pools\": ").append(PiecePool.poolCount).append(", \"heldBytes\": ").append(PiecePool.heldBytes)
        sb.append(", \"usedBytes\": ").append(PiecePool.usedBytes).append(", \"capBytes\": ").append(PiecePool.CAP_BYTES)
        sb.append(", \"resident\": ").append(PiecePool.residentCount).append(", \"runId\": ").append(PiecePool.runId)
        sb.append("}")
        sb.append(", \"eventsSkippedByClassSinceLaunch\": {")
        PostGuard.skippedByClass().entries.sortedByDescending { it.value }.forEachIndexed { i, e ->
            if (i > 0) sb.append(", ")
            sb.append('"').append(e.key).append("\": ").append(e.value)
        }
        sb.append("}")
        sb.append(", \"deltas\": {")
        for (i in counters.indices) {
            if (i > 0) sb.append(", ")
            sb.append('"').append(counters[i].first).append("\": ").append(read(i) - start.getOrElse(i) { 0L })
        }
        sb.append("}}")
        return sb.toString()
    }
}
