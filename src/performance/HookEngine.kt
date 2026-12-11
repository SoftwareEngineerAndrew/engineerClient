package com.engineerclient.performance

import com.adm.clickgui.settings.AlwaysActive
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.TickEvent
import com.adm.events.core.PostGuard
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.engineerclient.culling.CullState
import com.engineerclient.culling.ParticleCulling
import com.adm.features.impl.render.Camera
import com.engineerclient.misc.OnScreen
import com.engineerclient.pov.PiecePool
import com.engineerclient.pov.PoseShare
import io.github.aeterna.culling.NameTagVisibility
import io.github.aeterna.prof.AeternaProfiler
import java.util.Locale
import java.util.function.LongSupplier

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
    private val carryRoomPieces by BooleanSetting("Carry Room Pieces To Next Run", true, desc = "Room pieces stay loaded into the next run and are reused if the same room is in the same spot. Off = freed at run end (old).").withDependency { povDropdown }

    private val smallDropdown by DropdownSetting("Small Hooks", desc = "Zoom, sound gain and HUD placement hooks.")
    private val zoomIdleSkip by BooleanSetting("Zoom Idle Skip", true, desc = "While the zoom isn't moving, the camera's field of view is passed through without reading the clock. Off = eased every frame (old).").withDependency { smallDropdown }
    private val gainOnlyWhenBoosted by BooleanSetting("Sound Gain Only When Boosted", true, desc = "A sound's gain cap is only changed when it is boosted past 100% (or put back after). Off = set on every volume update (old).").withDependency { smallDropdown }
    private val hudClampAtDraw by BooleanSetting("HUD Clamp Without Moving", true, desc = "HUDs that would be off screen are drawn clamped inside it without moving their saved positions. Off = moved in, drawn and moved back every draw (old).").withDependency { smallDropdown }

    private val eventsDropdown by DropdownSetting("Events", desc = "Event objects built by game hooks.")
    private val skipUnheard by BooleanSetting("Skip Unheard Events", true, desc = "Game hooks (screens, menus, boss bar, clicks, chat, entities, terminals) only build an event when something listens to it. Off = always built and sent (old).").withDependency { eventsDropdown }
    private val reuseHotEvents by BooleanSetting("Reuse Hot Events", true, desc = "The per-particle and per-boss-bar events are one reused object instead of a new one for every particle / bar drawn. Off = new each time (old).").withDependency { eventsDropdown }
    private val skipUnwantedPackets by BooleanSetting("Skip Unwanted Packet Events", true, desc = "A packet event is only built for packet types something listens to. Off = one per packet (old).").withDependency { eventsDropdown }

    private val errorsDropdown by DropdownSetting("Diagnostics", desc = "Engine hook errors inside packet handlers and the tick: counted and logged, never thrown.")
    private val hookErrorTraces by NumberSetting("Hook Error Stack Traces", io.github.aeterna.Tunables.DEF_HOOK_ERROR_STACK_TRACES, 0..100, 1, desc = "First errors per hook logged with a stack trace. Guessed.").withDependency { errorsDropdown }
    private val hookErrorInterval by NumberSetting("Hook Error Log Interval", (io.github.aeterna.Tunables.DEF_HOOK_ERROR_LOG_INTERVAL_MS / 1000L).toInt(), 1..600, 1, desc = "Then at most one log line per hook this often (all are counted). Guessed.", unit = " s").withDependency { errorsDropdown }
    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed engine numbers (not measured). Defaults are the old built-in values; the engine HUD shows the live values.")
    private val prebuildFill by NumberSetting("Prebuild Pool Fill Limit", (io.github.aeterna.Tunables.DEF_POV_PREBUILD_POOL_FRACTION * 100).toInt(), 10..100, 5, desc = "Prerender stops requesting the whole dungeon once the piece pools are this full. Guessed.", unit = "%").withDependency { tuningDropdown }

    // -- overlay (2 Hz)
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
        val lines = if (example) listOf("Particles lazy | spawn 120/s of 900/s | render 40/s of 300/s") else hudSnap.lines
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; if (example) w = maxOf(w, mc.font.width(l)) }
        (if (example) w else hudWidth) to y
    }.withStateHash {
        // version of the shown text (SnapshotLines): unchanged numbers -> no redraw
        hudSnap.key(overlayOn)
    }

    // -- counters: name -> session-total reader. Overlay shows per-second rates, prof the session deltas.
    private val counters = EngineCounters(
        "particleSpawnChecked" to LongSupplier { CullState.totalParticlesSpawnChecked },
        "particleSpawnCulled" to LongSupplier { CullState.totalParticlesSpawnCulled },
        "particleRenderChecked" to LongSupplier { CullState.totalParticlesRenderChecked },
        "particleRenderCulled" to LongSupplier { CullState.totalParticlesRenderCulled },
        "simBotChecks" to LongSupplier { HookStats.simBotChecks },
        "simBotHidden" to LongSupplier { HookStats.simBotHidden },
        "eventsSkipped" to LongSupplier { PostGuard.skipped() },
        "nametagLosComputed" to LongSupplier { NameTagVisibility.stateLosComputed },
        "nametagLosSkipped" to LongSupplier { NameTagVisibility.stateLosSkipped },
        "povPieceHits" to LongSupplier { PiecePool.hits },
        "povPieceCrossRunHits" to LongSupplier { PiecePool.crossRunHits },
        "povPieceRefetchedAfterFree" to LongSupplier { PiecePool.crossRunRefetches },
        "povPieceRequests" to LongSupplier { PiecePool.asked },
        "povRunsEnded" to LongSupplier { PiecePool.runsEnded },
        "povPiecesFreed" to LongSupplier { PiecePool.piecesFreed },
        "povPiecesKept" to LongSupplier { PiecePool.piecesKept },
        "povBytesFreed" to LongSupplier { PiecePool.bytesFreed },
        "povPoolsClosed" to LongSupplier { PiecePool.poolsClosed },
        "povStaleDecodesDropped" to LongSupplier { PiecePool.staleDecodesDropped },
        "povStaleDecodesAdopted" to LongSupplier { PiecePool.staleDecodesAdopted },
        "poseShareNameCacheHits" to LongSupplier { PoseShare.lowerHits },
        "poseShareNameCacheMisses" to LongSupplier { PoseShare.lowerMisses },
        "poseSharePartyRebuilds" to LongSupplier { PoseShare.partyRebuilds },
        "poseSharePartyReuses" to LongSupplier { PoseShare.partyReuses },
        "zoomIdleFrames" to LongSupplier { Camera.ease.idleCalls },
        "zoomEaseFrames" to LongSupplier { Camera.ease.easeCalls },
        "soundGainSets" to LongSupplier { HookStats.monoGainSets },
        "soundGainSkipped" to LongSupplier { HookStats.monoGainSkipped },
        "hudClampChecks" to LongSupplier { HookStats.hudClampChecks },
        "hudClampMoved" to LongSupplier { HookStats.hudClampMoved },
        "particleGateCalls" to LongSupplier { HookStats.particleGateCalls },
        "bossBarGateCalls" to LongSupplier { HookStats.bossBarGateCalls },
        "eventsReused" to LongSupplier { com.adm.events.core.EventReuse.reused },
        "eventsFreshBusy" to LongSupplier { com.adm.events.core.EventReuse.freshBusy },
        "eventsFreshOff" to LongSupplier { com.adm.events.core.EventReuse.freshOff },
        "packetEventsSkipped" to LongSupplier { com.adm.events.core.BusStats.packetEventsSkipped.sum() },
        "hookErrors" to LongSupplier { io.github.aeterna.HookGuard.total() },
        "povPiecesCarried" to LongSupplier { PiecePool.carried },
        "povCarryAdopted" to LongSupplier { PiecePool.carryAdopted },
        "povCarryFreed" to LongSupplier { PiecePool.carryFreed },
    )
    // -1 = HUD off: the first tick it is on primes the window, so its first rate is a real second
    private var winTick = -1L

    // the HUD's 1 s rate window: on the tick bus only while the HUD is shown
    private object RateWindow

    init {
        // settings, module and HUD toggles and profiler start/stop all signal SubscribeWhile.changed(): nothing is re-read per tick
        SubscribeWhile.watch { sync() }
        RateWindow.listen({ overlayOn }, { winTick = -1L }) {
            on<TickEvent.End> { if (++winTick % 20L == 0L) counters.window() }
        }
        io.github.aeterna.prof.ProfSections.register("hookWave", { json() }, { snapshotStart() })
        // mixin injection audit (MixinGate): every handler applied or missed so far; later class loads log their own [MIXIN] lines
        io.github.aeterna.prof.ProfSections.register("mixinAudit", { io.github.aeterna.MixinGate.json() }, { io.github.aeterna.MixinGate.logSummary("prof start") })
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STARTED.register { io.github.aeterna.MixinGate.logSummary("client started") }
    }

    private fun sync() {
        val on = enabled
        PostGuard.packetClassCheck = on && skipUnwantedPackets
        PiecePool.carryRoomPieces = on && carryRoomPieces
        io.github.aeterna.Tunables.povPrebuildPoolFraction = prebuildFill / 100.0
        io.github.aeterna.Tunables.hookErrorStackTraces = hookErrorTraces
        io.github.aeterna.Tunables.hookErrorLogIntervalMs = hookErrorInterval * 1000L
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
        ParticleCulling.hookHudOn = overlayOn
        PostGuard.counting = overlayOn || AeternaProfiler.active
    }

    private fun r(name: String): Long = counters.rate(counters.index(name))

    // the overlay's text, built by hudSnap on the HUD pass (never inside stateHash)
    private val hudSnap = com.engineerclient.hud.SnapshotLines("Hook Engine HUD", { io.github.aeterna.Tunables.hudStatsSnapshotTicks }) { buildHudLines() }

    private fun buildHudLines(): List<String> {
        val f = Locale.ROOT
        val lines = ArrayList<String>(8)
        lines += String.format(f, "Particles %s | spawn culled %d/s of %d/s | render culled %d/s of %d/s checked",
            if (ParticleCulling.lazyRenderCheck) "lazy" else "ALL", r("particleSpawnCulled"), r("particleSpawnChecked"),
            r("particleRenderCulled"), r("particleRenderChecked"))
        lines += String.format(f, "Entity hide | sim bots %d/s hidden of %d/s checked", r("simBotHidden"), r("simBotChecks"))
        val top = PostGuard.skippedByClass().entries.sortedByDescending { it.value }.take(4).joinToString(" ") { "${it.key} ${it.value}" }
        lines += String.format(f, "Events %s | unheard skipped %d/s | while counted: %s",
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
        lines += String.format(f, "POV decodes in flight at run end: dropped %d adopted %d (%s) | carry %s: carried %d adopted %d freed %d, now %d MB | prebuild <%d%%",
            PiecePool.staleDecodesDropped, PiecePool.staleDecodesAdopted, if (PiecePool.adoptInFlightDecodes) "adopt" else "DROP",
            if (PiecePool.carryRoomPieces) "on" else "OFF", PiecePool.carried, PiecePool.carryAdopted, PiecePool.carryFreed, PiecePool.carryBytes shr 20,
            (io.github.aeterna.Tunables.povPrebuildPoolFraction * 100).toInt())
        lines += String.format(f, "Packet events %s | skipped %d/s (no listener for the type)",
            if (PostGuard.packetClassCheck) "by type" else "ALL", r("packetEventsSkipped"))
        lines += io.github.aeterna.HookGuard.describe()
        lines += io.github.aeterna.MixinGate.describeLines()
        lines += io.github.aeterna.NetTuning.describe()
        lines += String.format(f, "PoseShare names cached %d/s missed %d/s | party rebuilt %d/s reused %d/s",
            r("poseShareNameCacheHits"), r("poseShareNameCacheMisses"), r("poseSharePartyRebuilds"), r("poseSharePartyReuses"))
        lines += String.format(f, "Zoom %s idle %d/s eased %d/s | sound gain %s set %d/s skipped %d/s | HUD clamp %s %d/s drawn, %d/s moved",
            if (Camera.ease.idleSkip) "skip" else "ALWAYS", r("zoomIdleFrames"), r("zoomEaseFrames"),
            if (HookStats.monoGainOnlyWhenBoosted) "boost-only" else "ALWAYS", r("soundGainSets"), r("soundGainSkipped"),
            if (OnScreen.clampAtDraw) "at draw" else "MOVE", r("hudClampChecks"), r("hudClampMoved"))
        // guessed numbers these hooks use (Render Engine > Tuning)
        lines += "Tun " + io.github.aeterna.Tunables.describeHooks()
        lines += String.format(f, "Tun2 %s | read errors %d", io.github.aeterna.Tunables.describeTickHookWave2(), counters.readErrors)
        hudWidth = lines.maxOf { mc.font.width(it) }
        return lines
    }

    private fun snapshotStart() {
        sync()
        PostGuard.counting = true
        counters.snapshotStart()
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
        sb.append(", \"skipUnwantedPacketEvents\": ").append(PostGuard.packetClassCheck)
        sb.append(", \"carryRoomPieces\": ").append(PiecePool.carryRoomPieces)
        sb.append("}")
        sb.append(", \"hookErrors\": ").append(io.github.aeterna.HookGuard.json())
        sb.append(", \"net\": ").append(io.github.aeterna.NetTuning.json())
        sb.append(", \"tunablesWave2\": ").append(io.github.aeterna.Tunables.tickHookWave2Json())
        sb.append(", \"povCarry\": {\"carried\": ").append(PiecePool.carried).append(", \"adopted\": ").append(PiecePool.carryAdopted)
            .append(", \"freed\": ").append(PiecePool.carryFreed).append(", \"carryBytes\": ").append(PiecePool.carryBytes).append("}")
        sb.append(", \"povPools\": {\"pools\": ").append(PiecePool.poolCount).append(", \"heldBytes\": ").append(PiecePool.heldBytes)
        sb.append(", \"usedBytes\": ").append(PiecePool.usedBytes).append(", \"capBytes\": ").append(PiecePool.CAP_BYTES)
        sb.append(", \"resident\": ").append(PiecePool.residentCount).append(", \"runId\": ").append(PiecePool.runId)
        sb.append("}")
        sb.append(", \"eventsSkippedByClassWhileCounted\": {")
        PostGuard.skippedByClass().entries.sortedByDescending { it.value }.forEachIndexed { i, e ->
            if (i > 0) sb.append(", ")
            sb.append('"').append(e.key).append("\": ").append(e.value)
        }
        sb.append("}")
        sb.append(", \"deltas\": {")
        for (i in 0 until counters.size) {
            if (i > 0) sb.append(", ")
            sb.append('"').append(counters.names[i]).append("\": ").append(counters.delta(i))
        }
        sb.append("}}")
        return sb.toString()
    }
}
