package com.engineerclient.performance

import com.adm.clickgui.settings.AlwaysActive
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.ChatLines
import com.adm.events.EventDispatcher
import com.adm.events.TickEvent
import com.adm.events.core.BusStats
import com.adm.events.core.ChatKeys
import com.adm.events.core.GateState
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.impl.dungeon.Mimic
import com.adm.utils.Colors
import com.adm.utils.render.FrameBoxPool
import com.adm.utils.render.VisualOrderCache
import com.adm.utils.render.text
import com.engineerclient.adr.AdrStats
import com.engineerclient.adr.Catalogue
import com.engineerclient.adr.HudVersions
import com.engineerclient.mappred.MapPrediction
import com.engineerclient.misc.HighlightLook
import com.engineerclient.secretping.SecretPing
import com.engineerclient.splits.SplitsLook
import io.github.aeterna.prof.AeternaProfiler
import java.util.Locale
import java.util.function.LongSupplier

// Tick wave switches (A/B per change, shadow verifiers, tuning constants) + its debug overlay and /aeterna prof
// "tickWave" section. Module off = every subsystem on its old path (gates off, full diffs, polls).
@AlwaysActive
object TickEngine : Module(
    name = "Tick Engine",
    category = Category.custom("Performance", 10, 230),
    description = "Keeps per-tick work to what changed: idle area handlers off the event bus, one shared entity pass, recordings and chat matched by change instead of every tick. Off = old behaviour (for A/B testing).",
    key = null,
    toggled = true,
) {
    private val gatesDropdown by DropdownSetting("Event Bus", desc = "Area/phase gates and chat keyword dispatch.")
    private val gates by BooleanSetting("Event Gates", true, desc = "Handlers that only act in one area or phase (dungeon clear, boss, F7 phases, islands) are left off the event bus elsewhere. Off = every handler is called always.").withDependency { gatesDropdown }
    private val busTiming by BooleanSetting("Bus Timing", false, desc = "Times every event dispatch even while the overlay is hidden (overlay and /aeterna prof always time).").withDependency { gatesDropdown }
    private val chatDispatch by BooleanSetting("Chat Keyword Dispatch", true, desc = "Chat handlers that declare the lines they want are only called for those lines (one keyword scan per line). Off = every chat handler sees every line.").withDependency { gatesDropdown }
    private val chatReuseScratch by BooleanSetting("Reuse Chat Scratch", true, desc = "The keyword scan reuses one small work array per chat handler group instead of building a new one for every chat line. Off = new per line (old).").withDependency { gatesDropdown }
    private val chatContentCheck by BooleanSetting("Chat Line Content Check", true, desc = "A kept chat line is reused only if no mod edited the message since. Off = by identity (old).").withDependency { gatesDropdown }
    private val positionalLive by BooleanSetting("Positional Live Checks", true, desc = "F7 phase handlers check the phase as they are called, so phase changes don't rebuild the bus. Off = rebuild (old).").withDependency { gatesDropdown }
    private val positionalOnlyRefresh by BooleanSetting("Positional-Only Refresh", true, desc = "The per-tick and per-frame gate refresh only recomputes F7 phase bits, none outside F7. Off = everything (old).").withDependency { gatesDropdown }

    private val entityDropdown by DropdownSetting("Entities", desc = "Shared entity pass and the run recorder's entity diff.")
    private val entityIndex by BooleanSetting("Entity Index", true, desc = "One pass over the world's entities per tick, shared by ADR, BR waypoints, Mimic Finder. Off = each scans on its own.").withDependency { entityDropdown }
    private val adrDirty by BooleanSetting("ADR Changed-Only Diff", true, desc = "ADR re-reads a mob's name, gear and pose only after the server changed them. Off = every mob every tick.").withDependency { entityDropdown }
    private val adrHud by BooleanSetting("ADR HUD On Change", true, desc = "ADR reads the scoreboard and tab list only after a packet changed them. Off = every tick.").withDependency { entityDropdown }

    private val pollsDropdown by DropdownSetting("Polls", desc = "Former timed polls now driven by change events, each with an A/B switch and a shadow check.")
    private val secretPingEvents by BooleanSetting("Secret Ping Events", true, desc = "Secret spawn spots and room locating from block/chunk/room changes. Off = old per-tick / 10 tick polls.").withDependency { pollsDropdown }
    private val mimicEvents by BooleanSetting("Mimic Chest Events", true, desc = "Mimic chest scan on block/chunk/room changes. Off = every 10 ticks.").withDependency { pollsDropdown }
    private val mapPredEvents by BooleanSetting("Map Prediction Events", true, desc = "Room prediction reruns on room/door/tab/setting changes. Off = every 20 ticks.").withDependency { pollsDropdown }
    private val secretWaypointsEvents by BooleanSetting("Secret Waypoints Events", true, desc = "Secret waypoints recomputed on room/pack/chunk/setting changes. Off = every 10 ticks.").withDependency { pollsDropdown }
    private val splitsBusGate by BooleanSetting("Splits Bus Gate", true, desc = "Dungeon Splits joins/leaves the event bus when it or Recore's Paste Last is toggled. Off = checked every tick.").withDependency { pollsDropdown }
    private val splitsOnChange by BooleanSetting("Splits Bests On Change", true, desc = "Split bests recorded when a split finishes. Off = rebuilt every tick.").withDependency { pollsDropdown }

    private val renderDropdown by DropdownSetting("Render", desc = "Per-frame allocations.")
    private val frameBoxPool by BooleanSetting("Frame Box Pool", true, desc = "World boxes drawn from two alternating buffers instead of copying them every frame. Off = copy (old).").withDependency { renderDropdown }
    private val diagnosticsDropdown by DropdownSetting("Diagnostics", desc = "Verification and debug switches (default off): shadow checks that prove a fast path matches vanilla, tripwires and trace logs. Not performance choices; most cost FPS while on.")
    private val driftCheck by BooleanSetting("Gate Drift Check", com.engineerclient.EngineerClient.devgineer, desc = "Every tick recomputes the gates from the area state and logs any difference (should stay 0).").withDependency { diagnosticsDropdown }
    private val chatShadow by BooleanSetting("Chat Shadow Verify", false, desc = "Calls every chat handler anyway and counts lines a handler's own check would act on that its keywords skipped.").withDependency { diagnosticsDropdown }
    private val adrShadow by BooleanSetting("ADR Shadow Verify", com.engineerclient.EngineerClient.devgineer, desc = "Also checks a rotating share of unchanged mobs each tick and logs any change no event announced; a change found is still recorded, at most ADR Shadow Sample Every ticks late.").withDependency { diagnosticsDropdown }
    private val adrHudShadow by BooleanSetting("ADR HUD Shadow", false, desc = "Also reads them every tick and counts changes no packet announced.").withDependency { diagnosticsDropdown }
    private val secretPingShadow by BooleanSetting("Secret Ping Shadow", false, desc = "Runs the old polls too and counts what they catch first.").withDependency { diagnosticsDropdown }
    private val mimicShadow by BooleanSetting("Mimic Chest Shadow", false, desc = "Runs the old 10 tick scan too and counts what it catches first.").withDependency { diagnosticsDropdown }
    private val mapPredShadow by BooleanSetting("Map Prediction Shadow", false, desc = "Runs the old 20 tick check too and counts what it catches first.").withDependency { diagnosticsDropdown }
    private val highlightShadow by BooleanSetting("Mob Highlight Shadow", false, desc = "Runs Mob Highlight's old 5 tick full rescan and counts mobs it finds that events missed.").withDependency { diagnosticsDropdown }
    private val secretWaypointsShadow by BooleanSetting("Secret Waypoints Shadow", false, desc = "Runs the old 10 tick refresh too and counts changes it finds first.").withDependency { diagnosticsDropdown }
    private val splitsBusShadow by BooleanSetting("Splits Bus Shadow", false, desc = "Checks every tick that the bus subscription matches and counts disagreements.").withDependency { diagnosticsDropdown }
    private val splitsShadow by BooleanSetting("Splits Bests Shadow", false, desc = "Rebuilds every tick too and counts bests the change check missed.").withDependency { diagnosticsDropdown }
    private val adrShadowEvery by NumberSetting("ADR Shadow Sample Every", io.github.aeterna.Tunables.DEF_ADR_SHADOW_SAMPLE_EVERY, 1..256, 1, desc = "Each unchanged mob is shadow-checked once per this many ticks (1 = every mob every tick). Guessed: overlay shows checks/s.", unit = " ticks").withDependency { diagnosticsDropdown }
    private val adrShadowLog by NumberSetting("ADR Shadow Log Lines", 20, 0..1000, 1, desc = "How many shadow mismatches are written to the log.").withDependency { diagnosticsDropdown }
    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed engine numbers (not measured). Defaults are the old built-in values; the engine HUD shows the live values.")
    private val chatRing by NumberSetting("Chat Line Ring", 16, 1..256, 1, desc = "Chat lines kept flattened between the network and game thread (one flatten per line). Guessed, not measured: overlay shows the hit rate.").withDependency { tuningDropdown }
    private val adrFarHalf by NumberSetting("ADR Far Distance", AdrStats.DEF_FAR_HALF, 8..256, 1, desc = "Mobs farther than this are recorded every other tick (applies from the next recording). Guessed: overlay shows the value.", unit = " blocks").withDependency { tuningDropdown }
    private val catalogueCap by NumberSetting("ADR Catalogue Cap", 512, 64..4096, 64, desc = "Largest upload catalogue kept in memory between uploads (estimated MB; logged on load). Guessed: tune from the log.", unit = " MB").withDependency { tuningDropdown }
    private val textCap by NumberSetting("Text Layout Cache Cap", 512, 64..8192, 64, desc = "World text layouts kept before the cache is cleared. Guessed: overlay shows clears.").withDependency { tuningDropdown }

    // -- overlay (2 Hz)
    private var hudWidth = 0

    private val overlay by HUD(
        "Tick Engine HUD",
        "Debug: event gates, bus cost, entity index, ADR diff, chat dispatch and shadow checks.",
        true,
        10,
        150,
        1f,
    ) { example ->
        val lines = if (example) listOf("Gates on DUNGEON|CLEAR off 41/180 drift 0", "Bus tick 310us/t render 95us/f") else hudSnap.lines
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; if (example) w = maxOf(w, mc.font.width(l)) }
        (if (example) w else hudWidth) to y
    }.withStateHash {
        // version of the shown text (SnapshotLines): unchanged numbers -> no redraw
        hudSnap.key(overlayOn)
    }

    @Volatile private var overlayOn = false

    // window for rates; -1 = HUD off: the first tick it is on primes the window
    private var winTick = -1L

    // per-tick work only while it is wanted: the HUD's 1 s rate window, and the gate drift check
    private object RateWindow
    private object Drift

    init {
        EventDispatcher.beforeTick = { _ -> EntityIndex.newTick() }
        // settings, module and HUD toggles and profiler start/stop all signal SubscribeWhile.changed(): nothing is re-read per tick
        SubscribeWhile.watch { sync() }
        RateWindow.listen({ overlayOn }, { winTick = -1L }) {
            on<TickEvent.End> { if (++winTick % 20L == 0L) window() }
        }
        Drift.listen({ enabled && driftCheck }) {
            on<TickEvent.End> { GateState.checkDrift() }
        }
        io.github.aeterna.prof.ProfSections.register("tickWave", { json() }, { snapshotStart() })
    }

    private fun sync() {
        val on = enabled
        GateState.setEnabled(on && gates)
        GateState.setPositionalLive(on && positionalLive)
        GateState.positionalOnlyRefresh = on && positionalOnlyRefresh
        ChatLines.contentCheck = on && chatContentCheck
        io.github.aeterna.Tunables.adrShadowSampleEvery = adrShadowEvery
        AdrStats.shadowSampleEvery = if (on) adrShadowEvery else 1
        ChatKeys.dispatch = on && chatDispatch
        ChatKeys.shadow = on && chatShadow
        ChatKeys.reuseScratch = on && chatReuseScratch
        ChatLines.ringSize = chatRing
        EntityIndex.enabled = on && entityIndex
        AdrStats.dirtyDiff = on && adrDirty
        AdrStats.shadow = on && adrShadow
        AdrStats.shadowLogLimit = adrShadowLog
        AdrStats.farHalf = adrFarHalf
        HudVersions.gate = on && adrHud
        HudVersions.shadow = on && adrHudShadow
        Catalogue.cacheCapMb = catalogueCap
        SecretPing.Tw.events = on && secretPingEvents
        SecretPing.Tw.shadow = on && secretPingShadow
        Mimic.Tw.events = on && mimicEvents
        Mimic.Tw.shadow = on && mimicShadow
        MapPrediction.Tw.events = on && mapPredEvents
        MapPrediction.Tw.shadow = on && mapPredShadow
        HighlightLook.Shadow.on = on && highlightShadow
        SplitsLook.Bests.onChange = on && splitsOnChange
        com.engineerclient.dungeon.SecretWaypoints.Tw.events = on && secretWaypointsEvents
        com.engineerclient.dungeon.SecretWaypoints.Tw.shadow = on && secretWaypointsShadow
        val gate = on && splitsBusGate
        if (com.engineerclient.splits.DungeonSplits.Tw.gate != gate) {
            com.engineerclient.splits.DungeonSplits.Tw.gate = gate
            com.adm.events.core.SubscribeWhile.changed()
        }
        com.engineerclient.splits.DungeonSplits.Tw.shadow = on && splitsBusShadow
        SplitsLook.Bests.shadow = on && splitsShadow
        FrameBoxPool.enabled = on && frameBoxPool
        VisualOrderCache.cap = textCap
        overlayOn = on && overlay.enabled
        BusStats.enabled = overlayOn || busTiming || AeternaProfiler.active
    }

    // 1 s window rates (20 client ticks)
    private fun window() = counters.window()

    private fun per(a: Int, b: Int): Double {
        val d = counters.rate(b)
        return if (d <= 0L) 0.0 else counters.rate(a).toDouble() / d
    }

    // the overlay's text, built by hudSnap on the HUD pass (never inside stateHash)
    private val hudSnap = com.engineerclient.hud.SnapshotLines("Tick Engine HUD", { io.github.aeterna.Tunables.hudStatsSnapshotTicks }) { buildHudLines() }

    private fun buildHudLines(): List<String> {
        val f = Locale.ROOT
        val lines = ArrayList<String>(8)
        lines += String.format(f, "Gates %s %s (%s) | off %d/%d listeners | drift %d/%d | slow %d | rebuilds %d",
            if (GateState.enabled) "on" else "OFF", GateState.describe(GateState.computed and ((1L shl GateState.ISLAND_BASE) - 1)), com.adm.utils.skyblock.LocationUtils.currentArea.name,
            BusStats.gatedOff, BusStats.activeListeners, GateState.drifts, GateState.driftChecks, BusStats.slowPaths, BusStats.rebuilds)
        lines += String.format(f, "Gate truth %d changes | positional %s/%s: phase-only %d (no rebuild) live skips %d/s | refresh-skips %d in-refresh %d pos-drift %d | HL area %d",
            GateState.truthChanges, if (GateState.positionalLive) "live" else "BAKED", if (GateState.positionalOnlyRefresh) "pos-only" else "FULL",
            GateState.positionalOnlyChanges, counters.rate(C_POSITIONAL_LIVE_SKIPS), GateState.positionalSkips,
            GateState.positionalRefreshesInRefresh, GateState.positionalDrifts, HighlightLook.Shadow.areaDrains)
        lines += String.format(f, "Bus %s tick %.0fus/t render %.0fus/f chat %.0fus/line packet %.0fus/s",
            if (BusStats.enabled) "timed" else "untimed", per(C_TICK_NS, C_TICK_N) / 1e3, per(C_RENDER_NS, C_RENDER_N) / 1e3, per(C_CHAT_NS, C_CHAT_N) / 1e3,
            (counters.rate(C_PACKET_NS_MAIN) + counters.rate(C_PACKET_NS_OFF)) / 1e3)
        lines += String.format(f, "EntIdx %s %.1fus/t (max %.0fus) | %d ents | %s",
            if (EntityIndex.enabled) "on" else "OFF", per(C_ENTITY_INDEX_NS, C_ENTITY_INDEX_BUILDS) / 1e3, EntityIndex.maxBuildNs / 1e3, EntityIndex.all.size, EntityIndex.categoryCounts())
        lines += String.format(f, "ADR %s %.0fus/t | checked %d/s skipped %d/s | marks %d/s | shadow %s 1/%dt %d/s miss %d | hud reads %d/%d | far %d",
            if (AdrStats.dirtyDiff) "dirty" else "FULL", counters.rate(C_ADR_TICK_NS) / 20.0 / 1e3, counters.rate(C_ADR_CHECKS_RUN), counters.rate(C_ADR_CHECKS_SKIPPED),
            counters.rate(C_ADR_DIRTY_MARKS), if (AdrStats.shadow) "on" else "off", AdrStats.shadowSampleEvery, counters.rate(C_ADR_SHADOW_SAMPLED), AdrStats.shadowMismatches,
            HudVersions.sidebarReads, HudVersions.sidebarReads + HudVersions.sidebarSkips, AdrStats.farHalf)
        lines += String.format(f, "Chat %s %d lines/s | %.1f of %.1f keyed run/line | ring %d hit %d%% %s stale %d | shadow %s %d | scratch %s reused %d busy %d off %d",
            if (ChatKeys.dispatch) "keys" else "ALL", counters.rate(C_CHAT_LINES), per(C_CHAT_CANDIDATES, C_CHAT_LINES), per(C_CHAT_KEYED, C_CHAT_LINES), ChatLines.ringSize,
            pct(ChatLines.hits, ChatLines.hits + ChatLines.misses), if (ChatLines.contentCheck) "checked" else "ID-ONLY", ChatLines.staleRejects,
            if (ChatKeys.shadow) "on" else "off", ChatKeys.shadowMismatches,
            if (ChatKeys.reuseScratch) "reuse" else "NEW", ChatKeys.scratchReused, ChatKeys.scratchBusy, ChatKeys.scratchOff)
        lines += String.format(f, "Polls->events SP %d/%d spawn %d | Mimic %d/%d | MapPred %d/%d | Splits %d/%d | HL %d/%d | SW %s %d/%d skip %d | SplitBus %s %d tog %d",
            SecretPing.Tw.finds, SecretPing.Tw.mismatches + SecretPing.Tw.spawnShadowMismatches, SecretPing.Tw.spawnsDropped,
            Mimic.Tw.scans, Mimic.Tw.mismatches, MapPrediction.Tw.updates, MapPrediction.Tw.mismatches,
            SplitsLook.Bests.runs, SplitsLook.Bests.mismatches, HighlightLook.Shadow.gateRescans, HighlightLook.Shadow.mismatches,
            if (com.engineerclient.dungeon.SecretWaypoints.Tw.events) "ev" else "POLL", com.engineerclient.dungeon.SecretWaypoints.Tw.refreshes,
            com.engineerclient.dungeon.SecretWaypoints.Tw.mismatches, com.engineerclient.dungeon.SecretWaypoints.Tw.skipped,
            if (com.engineerclient.splits.DungeonSplits.Tw.gate) "gate" else "TICK", com.engineerclient.splits.DungeonSplits.Tw.mismatches,
            com.engineerclient.splits.DungeonSplits.Tw.tickToggles)
        lines += String.format(f, "Old-path boxes %d/f late %d copied %d | text %d/%d clears %d | cat %dMB/%d hits %d loads %d",
            if (FrameBoxPool.frames == 0L) 0 else FrameBoxPool.boxes / FrameBoxPool.frames, FrameBoxPool.lateExec, FrameBoxPool.copiedFrames,
            VisualOrderCache.size, VisualOrderCache.cap, VisualOrderCache.clears,
            Catalogue.cachedBytes shr 20, Catalogue.cacheCapMb, Catalogue.hits, Catalogue.loads)
        lines += String.format(f, "Counter read errors %d | Tun %s", counters.readErrors, io.github.aeterna.Tunables.describeTickHookWave2())
        hudWidth = lines.maxOf { mc.font.width(it) }
        return lines
    }

    private fun pct(a: Long, b: Long): Int = if (b <= 0L) 0 else (a * 100 / b).toInt()

    // -- /aeterna prof "tickWave": deltas since session start + current config
    private val counters = EngineCounters(
        "busTickNs" to LongSupplier { BusStats.ns[BusStats.TICK] }, "busTickDispatches" to LongSupplier { BusStats.dispatches[BusStats.TICK] },
        "busRenderNs" to LongSupplier { BusStats.ns[BusStats.RENDER] }, "busRenderDispatches" to LongSupplier { BusStats.dispatches[BusStats.RENDER] },
        "busChatNs" to LongSupplier { BusStats.ns[BusStats.CHAT] }, "busChatDispatches" to LongSupplier { BusStats.dispatches[BusStats.CHAT] },
        "busPacketNsMain" to LongSupplier { BusStats.ns[BusStats.PACKET] }, "busPacketNsOff" to LongSupplier { BusStats.offNs[BusStats.PACKET].sum() },
        "busPacketDispatchesOff" to LongSupplier { BusStats.offDispatches[BusStats.PACKET].sum() },
        "busOtherNs" to LongSupplier { BusStats.ns[BusStats.OTHER] }, "busOtherDispatches" to LongSupplier { BusStats.dispatches[BusStats.OTHER] },
        "busSlowPaths" to LongSupplier { BusStats.slowPaths }, "busRebuilds" to LongSupplier { BusStats.rebuilds },
        "gateChanges" to LongSupplier { GateState.changes }, "gateDrifts" to LongSupplier { GateState.drifts }, "gateDriftChecks" to LongSupplier { GateState.driftChecks },
        "entityIndexBuilds" to LongSupplier { EntityIndex.builds }, "entityIndexNs" to LongSupplier { EntityIndex.buildNsTotal }, "entityIndexReclassify" to LongSupplier { EntityIndex.nameReclassify },
        "adrTicks" to LongSupplier { AdrStats.ticks }, "adrOnTickNs" to LongSupplier { AdrStats.onTickNs }, "adrEntitiesVisited" to LongSupplier { AdrStats.entitiesVisited },
        "adrChecksRun" to LongSupplier { AdrStats.checksRun }, "adrChecksSkipped" to LongSupplier { AdrStats.checksSkipped }, "adrDirtyMarks" to LongSupplier { AdrStats.dirtyMarks },
        "adrShadowMismatches" to LongSupplier { AdrStats.shadowMismatches }, "adrDeferredLines" to LongSupplier { AdrStats.deferredLines },
        "adrHudSidebarReads" to LongSupplier { HudVersions.sidebarReads }, "adrHudSidebarSkips" to LongSupplier { HudVersions.sidebarSkips },
        "adrHudTabReads" to LongSupplier { HudVersions.tabReads }, "adrHudTabSkips" to LongSupplier { HudVersions.tabSkips }, "adrHudShadowMismatches" to LongSupplier { HudVersions.shadowMismatches },
        "chatLines" to LongSupplier { ChatKeys.lines }, "chatKeyedChecks" to LongSupplier { ChatKeys.keyedListenerChecks }, "chatCandidates" to LongSupplier { ChatKeys.candidates },
        "chatSkipped" to LongSupplier { ChatKeys.skipped }, "chatMatchNs" to LongSupplier { ChatKeys.matchNs }, "chatShadowMismatches" to LongSupplier { ChatKeys.shadowMismatches },
        "chatLineHits" to LongSupplier { ChatLines.hits }, "chatLineMisses" to LongSupplier { ChatLines.misses },
        "chatScratchReused" to LongSupplier { ChatKeys.scratchReused }, "chatScratchBusy" to LongSupplier { ChatKeys.scratchBusy }, "chatScratchOff" to LongSupplier { ChatKeys.scratchOff },
        "secretPingFinds" to LongSupplier { SecretPing.Tw.finds }, "secretPingMismatches" to LongSupplier { SecretPing.Tw.mismatches },
        "secretPingSpawnPollsSkipped" to LongSupplier { SecretPing.Tw.spawnPollsSkipped }, "secretPingSpawnShadowMismatches" to LongSupplier { SecretPing.Tw.spawnShadowMismatches },
        "mimicScans" to LongSupplier { Mimic.Tw.scans }, "mimicSkipped" to LongSupplier { Mimic.Tw.skipped }, "mimicMismatches" to LongSupplier { Mimic.Tw.mismatches },
        "mapPredUpdates" to LongSupplier { MapPrediction.Tw.updates }, "mapPredSkipped" to LongSupplier { MapPrediction.Tw.skipped }, "mapPredMismatches" to LongSupplier { MapPrediction.Tw.mismatches },
        "splitsBestsRuns" to LongSupplier { SplitsLook.Bests.runs }, "splitsBestsSkipped" to LongSupplier { SplitsLook.Bests.skipped }, "splitsBestsMismatches" to LongSupplier { SplitsLook.Bests.mismatches },
        "secretWaypointsRefreshes" to LongSupplier { com.engineerclient.dungeon.SecretWaypoints.Tw.refreshes },
        "secretWaypointsSkipped" to LongSupplier { com.engineerclient.dungeon.SecretWaypoints.Tw.skipped },
        "secretWaypointsMismatches" to LongSupplier { com.engineerclient.dungeon.SecretWaypoints.Tw.mismatches },
        "splitsBusMismatches" to LongSupplier { com.engineerclient.splits.DungeonSplits.Tw.mismatches },
        "splitsBusTickToggles" to LongSupplier { com.engineerclient.splits.DungeonSplits.Tw.tickToggles },
        "highlightGateRescans" to LongSupplier { HighlightLook.Shadow.gateRescans }, "highlightShadowMismatches" to LongSupplier { HighlightLook.Shadow.mismatches },
        "frameBoxFrames" to LongSupplier { FrameBoxPool.frames }, "frameBoxBoxes" to LongSupplier { FrameBoxPool.boxes }, "frameBoxLateExec" to LongSupplier { FrameBoxPool.lateExec },
        "textLayoutClears" to LongSupplier { VisualOrderCache.clears }, "textLayoutMisses" to LongSupplier { VisualOrderCache.misses },
        "catalogueLoads" to LongSupplier { Catalogue.loads.toLong() }, "catalogueHits" to LongSupplier { Catalogue.hits.toLong() },
        "adrPacks" to LongSupplier { com.engineerclient.adr.ADR.packs.toLong() },
        "busPositionalLiveSkips" to LongSupplier { BusStats.positionalLiveSkips },
        "gateTruthChanges" to LongSupplier { GateState.truthChanges }, "gatePositionalOnlyChanges" to LongSupplier { GateState.positionalOnlyChanges },
        "gatePositionalSkips" to LongSupplier { GateState.positionalSkips }, "gatePositionalInRefresh" to LongSupplier { GateState.positionalRefreshesInRefresh },
        "gatePositionalDrifts" to LongSupplier { GateState.positionalDrifts },
        "adrShadowSampled" to LongSupplier { AdrStats.shadowSampled },
        "chatLineStaleRejects" to LongSupplier { ChatLines.staleRejects },
        "highlightAreaDrains" to LongSupplier { HighlightLook.Shadow.areaDrains },
    )
    private val C_TICK_NS = counters.col("busTickNs")
    private val C_TICK_N = counters.col("busTickDispatches")
    private val C_RENDER_NS = counters.col("busRenderNs")
    private val C_RENDER_N = counters.col("busRenderDispatches")
    private val C_CHAT_NS = counters.col("busChatNs")
    private val C_CHAT_N = counters.col("busChatDispatches")
    private val C_PACKET_NS_MAIN = counters.col("busPacketNsMain")
    private val C_PACKET_NS_OFF = counters.col("busPacketNsOff")
    private val C_ENTITY_INDEX_NS = counters.col("entityIndexNs")
    private val C_ENTITY_INDEX_BUILDS = counters.col("entityIndexBuilds")
    private val C_ADR_TICK_NS = counters.col("adrOnTickNs")
    private val C_ADR_CHECKS_RUN = counters.col("adrChecksRun")
    private val C_ADR_CHECKS_SKIPPED = counters.col("adrChecksSkipped")
    private val C_ADR_DIRTY_MARKS = counters.col("adrDirtyMarks")
    private val C_ADR_SHADOW_SAMPLED = counters.col("adrShadowSampled")
    private val C_CHAT_LINES = counters.col("chatLines")
    private val C_CHAT_CANDIDATES = counters.col("chatCandidates")
    private val C_CHAT_KEYED = counters.col("chatKeyedChecks")
    private val C_POSITIONAL_LIVE_SKIPS = counters.col("busPositionalLiveSkips")
    private fun snapshotStart() {
        sync()
        counters.snapshotStart()
    }

    private fun json(): String {
        val sb = StringBuilder(4096).append("{")
        sb.append("\"enabled\": ").append(enabled)
        sb.append(", \"gates\": {\"enabled\": ").append(GateState.enabled).append(", \"mask\": \"").append(GateState.describe(GateState.computed)).append("\"")
        sb.append(", \"gatedOff\": ").append(BusStats.gatedOff).append(", \"activeListeners\": ").append(BusStats.activeListeners)
        sb.append(", \"gatedByClass\": {")
        BusStats.gatedByClass.entries.forEachIndexed { i, e -> if (i > 0) sb.append(", "); sb.append('"').append(e.key).append("\": ").append(e.value) }
        sb.append("}}")
        sb.append(", \"config\": {")
        sb.append("\"entityIndex\": ").append(EntityIndex.enabled).append(", \"adrDirtyDiff\": ").append(AdrStats.dirtyDiff).append(", \"adrShadow\": ").append(AdrStats.shadow)
        sb.append(", \"adrShadowLogLimit\": ").append(AdrStats.shadowLogLimit).append(", \"adrFarHalf\": ").append(AdrStats.farHalf).append(", \"adrHudGate\": ").append(HudVersions.gate).append(", \"adrHudShadow\": ").append(HudVersions.shadow)
        sb.append(", \"chatDispatch\": ").append(ChatKeys.dispatch).append(", \"chatShadow\": ").append(ChatKeys.shadow).append(", \"chatRing\": ").append(ChatLines.ringSize).append(", \"chatReuseScratch\": ").append(ChatKeys.reuseScratch)
        sb.append(", \"secretPingEvents\": ").append(SecretPing.Tw.events).append(", \"mimicEvents\": ").append(Mimic.Tw.events).append(", \"mapPredEvents\": ").append(MapPrediction.Tw.events)
        sb.append(", \"splitsOnChange\": ").append(SplitsLook.Bests.onChange).append(", \"frameBoxPool\": ").append(FrameBoxPool.enabled)
        sb.append(", \"catalogueCapMb\": ").append(Catalogue.cacheCapMb).append(", \"textLayoutCap\": ").append(VisualOrderCache.cap)
        sb.append(", \"positionalLive\": ").append(GateState.positionalLive).append(", \"positionalOnlyRefresh\": ").append(GateState.positionalOnlyRefresh)
        sb.append(", \"chatLineContentCheck\": ").append(ChatLines.contentCheck).append(", \"adrShadowSampleEvery\": ").append(AdrStats.shadowSampleEvery)
        sb.append("}")
        sb.append(", \"tunablesWave2\": ").append(io.github.aeterna.Tunables.tickHookWave2Json())
        sb.append(", \"entityIndexMaxBuildUs\": ").append(EntityIndex.maxBuildNs / 1000)
        sb.append(", \"adrOnTickMaxUs\": ").append(AdrStats.onTickMaxNs / 1000)
        sb.append(", \"deltas\": {")
        for (i in 0 until counters.size) {
            if (i > 0) sb.append(", ")
            sb.append('"').append(counters.names[i]).append("\": ").append(counters.delta(i))
        }
        sb.append("}}")
        return sb.toString()
    }
}
