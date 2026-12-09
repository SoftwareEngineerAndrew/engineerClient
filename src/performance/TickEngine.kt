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
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.mappred.MapPrediction
import com.engineerclient.misc.HighlightLook
import com.engineerclient.secretping.SecretPing
import com.engineerclient.splits.SplitsLook
import io.github.aeterna.prof.AeternaProfiler
import java.util.Locale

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
    private val driftCheck by BooleanSetting("Gate Drift Check", true, desc = "Every tick recomputes the gates from the area state and logs any difference (should stay 0).").withDependency { gatesDropdown }
    private val busTiming by BooleanSetting("Bus Timing", false, desc = "Times every event dispatch even while the overlay is hidden (overlay and /aeterna prof always time).").withDependency { gatesDropdown }
    private val chatDispatch by BooleanSetting("Chat Keyword Dispatch", true, desc = "Chat handlers that declare the lines they want are only called for those lines (one keyword scan per line). Off = every chat handler sees every line.").withDependency { gatesDropdown }
    private val chatReuseScratch by BooleanSetting("Reuse Chat Scratch", true, desc = "The keyword scan reuses one small work array per chat handler group instead of building a new one for every chat line. Off = new per line (old).").withDependency { gatesDropdown }
    private val chatShadow by BooleanSetting("Chat Shadow Verify", false, desc = "Calls every chat handler anyway and counts lines a handler's own check would act on that its keywords skipped.").withDependency { gatesDropdown }
    private val chatRing by NumberSetting("Chat Line Ring", 16, 1..256, 1, desc = "Chat lines kept flattened between the network and game thread (one flatten per line). Guessed, not measured: overlay shows the hit rate.").withDependency { gatesDropdown }

    private val entityDropdown by DropdownSetting("Entities", desc = "Shared entity pass and the run recorder's entity diff.")
    private val entityIndex by BooleanSetting("Entity Index", true, desc = "One pass over the world's entities per tick, shared by ADR, BR waypoints, Mimic Finder. Off = each scans on its own.").withDependency { entityDropdown }
    private val adrDirty by BooleanSetting("ADR Changed-Only Diff", true, desc = "ADR re-reads a mob's name, gear and pose only after the server changed them. Off = every mob every tick.").withDependency { entityDropdown }
    private val adrShadow by BooleanSetting("ADR Shadow Verify", true, desc = "Also checks the unchanged mobs and counts/logs any change no event announced (recording stays exact either way). Costs what the old diff did.").withDependency { entityDropdown }
    private val adrShadowLog by NumberSetting("ADR Shadow Log Lines", 20, 0..1000, 1, desc = "How many shadow mismatches are written to the log.").withDependency { entityDropdown }
    private val adrHud by BooleanSetting("ADR HUD On Change", true, desc = "ADR reads the scoreboard and tab list only after a packet changed them. Off = every tick.").withDependency { entityDropdown }
    private val adrHudShadow by BooleanSetting("ADR HUD Shadow", false, desc = "Also reads them every tick and counts changes no packet announced.").withDependency { entityDropdown }
    private val adrFarHalf by NumberSetting("ADR Far Distance", AdrStats.DEF_FAR_HALF, 8..256, 1, desc = "Mobs farther than this are recorded every other tick (applies from the next recording). Guessed: overlay shows the value.", unit = " blocks").withDependency { entityDropdown }
    private val catalogueCap by NumberSetting("ADR Catalogue Cap", 512, 64..4096, 64, desc = "Largest upload catalogue kept in memory between uploads (estimated MB; logged on load). Guessed: tune from the log.", unit = " MB").withDependency { entityDropdown }

    private val pollsDropdown by DropdownSetting("Polls", desc = "Former timed polls now driven by change events, each with an A/B switch and a shadow check.")
    private val secretPingEvents by BooleanSetting("Secret Ping Events", true, desc = "Secret spawn spots and room locating from block/chunk/room changes. Off = old per-tick / 10 tick polls.").withDependency { pollsDropdown }
    private val secretPingShadow by BooleanSetting("Secret Ping Shadow", false, desc = "Runs the old polls too and counts what they catch first.").withDependency { pollsDropdown }
    private val mimicEvents by BooleanSetting("Mimic Chest Events", true, desc = "Mimic chest scan on block/chunk/room changes. Off = every 10 ticks.").withDependency { pollsDropdown }
    private val mimicShadow by BooleanSetting("Mimic Chest Shadow", false, desc = "Runs the old 10 tick scan too and counts what it catches first.").withDependency { pollsDropdown }
    private val mapPredEvents by BooleanSetting("Map Prediction Events", true, desc = "Room prediction reruns on room/door/tab/setting changes. Off = every 20 ticks.").withDependency { pollsDropdown }
    private val mapPredShadow by BooleanSetting("Map Prediction Shadow", false, desc = "Runs the old 20 tick check too and counts what it catches first.").withDependency { pollsDropdown }
    private val highlightShadow by BooleanSetting("Mob Highlight Shadow", false, desc = "Runs Mob Highlight's old 5 tick full rescan and counts mobs it finds that events missed.").withDependency { pollsDropdown }
    private val secretWaypointsEvents by BooleanSetting("Secret Waypoints Events", true, desc = "Secret waypoints recomputed on room/pack/chunk/setting changes. Off = every 10 ticks.").withDependency { pollsDropdown }
    private val secretWaypointsShadow by BooleanSetting("Secret Waypoints Shadow", false, desc = "Runs the old 10 tick refresh too and counts changes it finds first.").withDependency { pollsDropdown }
    private val splitsBusGate by BooleanSetting("Splits Bus Gate", true, desc = "Dungeon Splits joins/leaves the event bus when it or Recore's Paste Last is toggled. Off = checked every tick.").withDependency { pollsDropdown }
    private val splitsBusShadow by BooleanSetting("Splits Bus Shadow", false, desc = "Checks every tick that the bus subscription matches and counts disagreements.").withDependency { pollsDropdown }
    private val splitsOnChange by BooleanSetting("Splits Bests On Change", true, desc = "Split bests recorded when a split finishes. Off = rebuilt every tick.").withDependency { pollsDropdown }
    private val splitsShadow by BooleanSetting("Splits Bests Shadow", false, desc = "Rebuilds every tick too and counts bests the change check missed.").withDependency { pollsDropdown }

    private val renderDropdown by DropdownSetting("Render", desc = "Per-frame allocations.")
    private val frameBoxPool by BooleanSetting("Frame Box Pool", true, desc = "World boxes drawn from two alternating buffers instead of copying them every frame. Off = copy (old).").withDependency { renderDropdown }
    private val textCap by NumberSetting("Text Layout Cache Cap", 512, 64..8192, 64, desc = "World text layouts kept before the cache is cleared. Guessed: overlay shows clears.").withDependency { renderDropdown }

    // -- overlay (2 Hz)
    private var hudBucket = Long.MIN_VALUE
    private var hudLines: List<String> = emptyList()
    private var hudWidth = 0

    private val overlay by HUD(
        "Tick Engine HUD",
        "Debug: event gates, bus cost, entity index, ADR diff, chat dispatch and shadow checks.",
        true,
        10,
        150,
        1f,
    ) { example ->
        val lines = if (example) listOf("Gates on DUNGEON|CLEAR off 41/180 drift 0", "Bus tick 310us/t render 95us/f") else hudLines()
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; if (example) w = maxOf(w, mc.font.width(l)) }
        (if (example) w else hudWidth) to y
    }.withStateHash {
        if (!overlayOn) 0L else (EngineerHudCache.tickToken() / 10L) * 2L + 1L
    }

    @Volatile private var overlayOn = false

    // window for rates
    private var winTick = 0L
    private val prev = LongArray(17)
    private val rate = DoubleArray(17)

    init {
        EventDispatcher.beforeTick = { _ -> EntityIndex.newTick() }
        on<TickEvent.End> {
            sync()
            if (enabled && driftCheck) GateState.checkDrift()
            if (++winTick % 20L == 0L) window()
        }
        SubscribeWhile.watch { sync() }
        AeternaProfiler.tickWaveJson = java.util.function.Supplier { json() }
        AeternaProfiler.tickWaveStart = Runnable { snapshotStart() }
    }

    private fun sync() {
        val on = enabled
        GateState.setEnabled(on && gates)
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
    private fun window() {
        val now = longArrayOf(
            BusStats.ns[BusStats.TICK], BusStats.dispatches[BusStats.TICK],
            BusStats.ns[BusStats.RENDER], BusStats.dispatches[BusStats.RENDER],
            BusStats.ns[BusStats.CHAT], BusStats.dispatches[BusStats.CHAT],
            BusStats.offNs[BusStats.PACKET].sum() + BusStats.ns[BusStats.PACKET], EntityIndex.buildNsTotal,
            EntityIndex.builds, AdrStats.checksRun, AdrStats.checksSkipped, AdrStats.dirtyMarks,
            ChatKeys.lines, ChatKeys.candidates, ChatKeys.skipped, AdrStats.onTickNs,
            ChatKeys.keyedListenerChecks,
        )
        for (i in now.indices) { rate[i] = (now[i] - prev[i]).toDouble(); prev[i] = now[i] }
    }

    private fun per(a: Int, b: Int): Double = if (rate[b] <= 0.0) 0.0 else rate[a] / rate[b]

    private fun hudLines(): List<String> {
        val bucket = EngineerHudCache.tickToken() / 10L
        if (bucket == hudBucket) return hudLines
        hudBucket = bucket
        val f = Locale.ROOT
        val lines = ArrayList<String>(8)
        lines += String.format(f, "Gates %s %s (%s) | off %d/%d listeners | drift %d/%d | slow %d | rebuilds %d",
            if (GateState.enabled) "on" else "OFF", GateState.describe(GateState.computed and ((1L shl GateState.ISLAND_BASE) - 1)), com.adm.utils.skyblock.LocationUtils.currentArea.name,
            BusStats.gatedOff, BusStats.activeListeners, GateState.drifts, GateState.driftChecks, BusStats.slowPaths, BusStats.rebuilds)
        lines += String.format(f, "Bus %s tick %.0fus/t render %.0fus/f chat %.0fus/line packet %.0fus/s",
            if (BusStats.enabled) "timed" else "untimed", per(0, 1) / 1e3, per(2, 3) / 1e3, per(4, 5) / 1e3, rate[6] / 1e3)
        lines += String.format(f, "EntIdx %s %.1fus/t (max %.0fus) | %d ents | %s",
            if (EntityIndex.enabled) "on" else "OFF", per(7, 8) / 1e3, EntityIndex.maxBuildNs / 1e3, EntityIndex.all.size, EntityIndex.categoryCounts())
        lines += String.format(f, "ADR %s %.0fus/t | checked %.0f/s skipped %.0f/s | marks %.0f/s | shadow %s %d | hud reads %d/%d | far %d",
            if (AdrStats.dirtyDiff) "dirty" else "FULL", rate[15] / 20.0 / 1e3, rate[9], rate[10], rate[11],
            if (AdrStats.shadow) "on" else "off", AdrStats.shadowMismatches, HudVersions.sidebarReads, HudVersions.sidebarReads + HudVersions.sidebarSkips, AdrStats.farHalf)
        lines += String.format(f, "Chat %s %.0f lines/s | %.1f of %.1f keyed run/line | ring %d hit %d%% | shadow %s %d | scratch %s reused %d busy %d off %d",
            if (ChatKeys.dispatch) "keys" else "ALL", rate[12], per(13, 12), per(16, 12), ChatLines.ringSize,
            pct(ChatLines.hits, ChatLines.hits + ChatLines.misses), if (ChatKeys.shadow) "on" else "off", ChatKeys.shadowMismatches,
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
        hudLines = lines
        hudWidth = lines.maxOf { mc.font.width(it) }
        return lines
    }

    private fun pct(a: Long, b: Long): Int = if (b <= 0L) 0 else (a * 100 / b).toInt()

    // -- /aeterna prof "tickWave": deltas since session start + current config
    private val counters: List<Pair<String, () -> Long>> = listOf(
        "busTickNs" to { BusStats.ns[BusStats.TICK] }, "busTickDispatches" to { BusStats.dispatches[BusStats.TICK] },
        "busRenderNs" to { BusStats.ns[BusStats.RENDER] }, "busRenderDispatches" to { BusStats.dispatches[BusStats.RENDER] },
        "busChatNs" to { BusStats.ns[BusStats.CHAT] }, "busChatDispatches" to { BusStats.dispatches[BusStats.CHAT] },
        "busPacketNsMain" to { BusStats.ns[BusStats.PACKET] }, "busPacketNsOff" to { BusStats.offNs[BusStats.PACKET].sum() },
        "busPacketDispatchesOff" to { BusStats.offDispatches[BusStats.PACKET].sum() },
        "busOtherNs" to { BusStats.ns[BusStats.OTHER] }, "busOtherDispatches" to { BusStats.dispatches[BusStats.OTHER] },
        "busSlowPaths" to { BusStats.slowPaths }, "busRebuilds" to { BusStats.rebuilds },
        "gateChanges" to { GateState.changes }, "gateDrifts" to { GateState.drifts }, "gateDriftChecks" to { GateState.driftChecks },
        "entityIndexBuilds" to { EntityIndex.builds }, "entityIndexNs" to { EntityIndex.buildNsTotal }, "entityIndexReclassify" to { EntityIndex.nameReclassify },
        "adrTicks" to { AdrStats.ticks }, "adrOnTickNs" to { AdrStats.onTickNs }, "adrEntitiesVisited" to { AdrStats.entitiesVisited },
        "adrChecksRun" to { AdrStats.checksRun }, "adrChecksSkipped" to { AdrStats.checksSkipped }, "adrDirtyMarks" to { AdrStats.dirtyMarks },
        "adrShadowMismatches" to { AdrStats.shadowMismatches }, "adrDeferredLines" to { AdrStats.deferredLines },
        "adrHudSidebarReads" to { HudVersions.sidebarReads }, "adrHudSidebarSkips" to { HudVersions.sidebarSkips },
        "adrHudTabReads" to { HudVersions.tabReads }, "adrHudTabSkips" to { HudVersions.tabSkips }, "adrHudShadowMismatches" to { HudVersions.shadowMismatches },
        "chatLines" to { ChatKeys.lines }, "chatKeyedChecks" to { ChatKeys.keyedListenerChecks }, "chatCandidates" to { ChatKeys.candidates },
        "chatSkipped" to { ChatKeys.skipped }, "chatMatchNs" to { ChatKeys.matchNs }, "chatShadowMismatches" to { ChatKeys.shadowMismatches },
        "chatLineHits" to { ChatLines.hits }, "chatLineMisses" to { ChatLines.misses },
        "chatScratchReused" to { ChatKeys.scratchReused }, "chatScratchBusy" to { ChatKeys.scratchBusy }, "chatScratchOff" to { ChatKeys.scratchOff },
        "secretPingFinds" to { SecretPing.Tw.finds }, "secretPingMismatches" to { SecretPing.Tw.mismatches },
        "secretPingSpawnPollsSkipped" to { SecretPing.Tw.spawnPollsSkipped }, "secretPingSpawnShadowMismatches" to { SecretPing.Tw.spawnShadowMismatches },
        "mimicScans" to { Mimic.Tw.scans }, "mimicSkipped" to { Mimic.Tw.skipped }, "mimicMismatches" to { Mimic.Tw.mismatches },
        "mapPredUpdates" to { MapPrediction.Tw.updates }, "mapPredSkipped" to { MapPrediction.Tw.skipped }, "mapPredMismatches" to { MapPrediction.Tw.mismatches },
        "splitsBestsRuns" to { SplitsLook.Bests.runs }, "splitsBestsSkipped" to { SplitsLook.Bests.skipped }, "splitsBestsMismatches" to { SplitsLook.Bests.mismatches },
        "secretWaypointsRefreshes" to { com.engineerclient.dungeon.SecretWaypoints.Tw.refreshes },
        "secretWaypointsSkipped" to { com.engineerclient.dungeon.SecretWaypoints.Tw.skipped },
        "secretWaypointsMismatches" to { com.engineerclient.dungeon.SecretWaypoints.Tw.mismatches },
        "splitsBusMismatches" to { com.engineerclient.splits.DungeonSplits.Tw.mismatches },
        "splitsBusTickToggles" to { com.engineerclient.splits.DungeonSplits.Tw.tickToggles },
        "highlightGateRescans" to { HighlightLook.Shadow.gateRescans }, "highlightShadowMismatches" to { HighlightLook.Shadow.mismatches },
        "frameBoxFrames" to { FrameBoxPool.frames }, "frameBoxBoxes" to { FrameBoxPool.boxes }, "frameBoxLateExec" to { FrameBoxPool.lateExec },
        "textLayoutClears" to { VisualOrderCache.clears }, "textLayoutMisses" to { VisualOrderCache.misses },
        "catalogueLoads" to { Catalogue.loads.toLong() }, "catalogueHits" to { Catalogue.hits.toLong() },
        "adrPacks" to { com.engineerclient.adr.ADR.packs.toLong() },
    )
    private var start = LongArray(counters.size)

    private fun snapshotStart() {
        sync()
        start = LongArray(counters.size) { i -> runCatching { counters[i].second() }.getOrDefault(0L) }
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
        sb.append(", \"catalogueCapMb\": ").append(Catalogue.cacheCapMb).append(", \"textLayoutCap\": ").append(VisualOrderCache.cap).append("}")
        sb.append(", \"entityIndexMaxBuildUs\": ").append(EntityIndex.maxBuildNs / 1000)
        sb.append(", \"adrOnTickMaxUs\": ").append(AdrStats.onTickMaxNs / 1000)
        sb.append(", \"deltas\": {")
        for (i in counters.indices) {
            if (i > 0) sb.append(", ")
            val v = runCatching { counters[i].second() }.getOrDefault(0L) - start.getOrElse(i) { 0L }
            sb.append('"').append(counters[i].first).append("\": ").append(v)
        }
        sb.append("}}")
        return sb.toString()
    }
}
