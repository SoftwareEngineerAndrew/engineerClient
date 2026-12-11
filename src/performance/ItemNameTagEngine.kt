package com.engineerclient.performance

import com.adm.clickgui.settings.AlwaysActive
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.engineerclient.EngineerClient
import io.github.aeterna.FreshStateMark
import io.github.aeterna.ItemModelMemo
import io.github.aeterna.LiveStateStats
import io.github.aeterna.NameTagReplay
import io.github.aeterna.Tunables
import io.github.aeterna.gpu.ItemGpuBatchManager
import io.github.aeterna.gpu.RetainedItemEngine
import io.github.aeterna.gpu.RetainedPipelines
import io.github.aeterna.gpu.RetainedTextEngine
import io.github.aeterna.hologram.HologramFastPath
import io.github.aeterna.prof.AeternaProfiler
import java.util.Locale
import java.util.function.LongSupplier

/**
 * Item & name tag engine (project F): A/B + shadow switches for the retained name tag meshes, the retained item engine (held /
 * dropped / displayed items incl. glint), the item-model decision memo and the moving-hologram direct path; every guessed constant
 * of those paths and of NameTagVisibility as a setting; the "Item & Name Tag Engine HUD" debug overlay; the "nameTagsItems" section
 * of /aeterna prof summaries plus a per-second object in each windows.jsonl line.
 * Structured logs: [Retained][Text|Item|Pipelines], [ItemMemo][Vanilla|PathChange|ShadowMismatch], [NameTags][Switch].
 */
@AlwaysActive
object ItemNameTagEngine : Module(
    name = "Item & Name Tag Engine",
    category = Category.custom("Performance", 10, 230),
    description = "Name tags, holograms and held/dropped items are kept on the graphics card once and only moved, lit and tinted per frame, instead of being rebuilt every frame. Held items with moving parts (bows, compasses) only re-check the part that moves. Off = old behaviour (for A/B testing).",
    key = null,
    toggled = true,
) {
    private val retainedTags by BooleanSetting("Retained Name Tags", true, desc = "Name tags and hologram text stored once per text on the graphics card; position and light are sent per tag per frame (no re-upload when the light changes or the tag moves). Off = old name tag path.")
    private val retainedItems by BooleanSetting("Retained Items", true, desc = "Held, dropped and displayed items stored once per model on the graphics card, drawn with their position, light and overlay per frame; identical items share one draw. Off = old item path.")
    private val retainedGlint by BooleanSetting("Retained Enchant Glint", true, desc = "Enchanted items use the same stored model for the glint. Off = enchanted items drawn on the CPU (old way).").withDependency { retainedItems }
    private val groupedTagOrder by BooleanSetting("Grouped Tag Order", true, desc = "Retained name tags are put in draw order by grouping (one pass) instead of a full sort twice per pass. Same order; checked against the sort while Shadow Name Tags is on.").withDependency { retainedTags }
    private val itemMemo by BooleanSetting("Item Model Memo", true, desc = "Held items whose look depends on the holder (bow pull, crossbow, compass, clock, eating) only re-check the deciding values each frame and keep the resolved model when nothing changed. Off = full resolution every frame.")
    private val holoDirect by BooleanSetting("Direct Hologram Tags", true, desc = "Moving hologram tags go straight to the retained name tag engine (vanilla's exact tag placement). Off = through vanilla's submit (old path).")
    private val holoLight by BooleanSetting("Hologram Light On Change", true, desc = "A hologram's light is looked up only when it enters a new block or the world's light changed. Off = every frame.")
    private val holoRecheck by BooleanSetting("Recheck Denied Holograms", true, desc = "Holograms refused by the fast path are rechecked every few ticks (they can become eligible). Off = refused for good (old path).")
    private val legacyQuadLru by BooleanSetting("Item Quad Cache LRU", true, desc = "The old item path's per-model cache drops its least used quarter when full. Off = cleared entirely when full (old behaviour).")

    private val shadowDropdown by DropdownSetting("Shadow Verify", desc = "Debug: every retained draw also built the vanilla way and compared (costly, logs mismatches).")
    private val shadowTags by BooleanSetting("Shadow Name Tags", false, desc = "Each retained name tag is also built on the CPU and compared vertex by vertex.").withDependency { shadowDropdown }
    private val shadowItems by BooleanSetting("Shadow Items", false, desc = "Each retained item is also baked on the CPU and compared vertex by vertex.").withDependency { shadowDropdown }
    private val shadowMemo by BooleanSetting("Shadow Item Memo", false, desc = "Each memo hit is also resolved the vanilla way and compared. Compasses/clocks move their needle twice per frame while on.").withDependency { shadowDropdown }

    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed constants (not derived from data): shown on the Item & Name Tag Engine HUD.")
    private val tNear by NumberSetting("Tag LOS Near", Tunables.DEF_NAMETAG_MIN_CULL_DIST, 0.0..32.0, 0.25, desc = "Behind-Wall Mob Rays: mobs closer than this are never hidden by walls. Guessed.", unit = " blocks").withDependency { tuningDropdown }
    private val tSteps by NumberSetting("Tag LOS Steps", Tunables.DEF_NAMETAG_MAX_STEPS, 8..1024, 8, desc = "Behind-Wall Mob Rays: block steps per ray before it counts as clear. Guessed.").withDependency { tuningDropdown }
    private val tSettle by NumberSetting("Old Tag GPU Settle", Tunables.DEF_NAMETAG_GPU_SETTLE_MS.toInt(), 0..5000, 10, desc = "Old name tag path only: a tag waits this long before going to the graphics card. Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tHoloRecheck by NumberSetting("Hologram Recheck", Tunables.DEF_HOLOGRAM_RECHECK_TICKS, 1..200, 1, desc = "Holograms refused by the fast path retry this often. Guessed.", unit = " ticks").withDependency { tuningDropdown }
    private val tItemFloor by NumberSetting("Old Item GPU Floor", Tunables.DEF_ITEM_LEGACY_MIN_VERTICES, 0..4096, 4, desc = "Old item path only: dropped/held items with fewer vertices stay on the CPU. Guessed.").withDependency { tuningDropdown }
    private val tMeshCap by NumberSetting("Item Mesh Cap", Tunables.DEF_ITEM_MESH_CAP, 16..16384, 16, desc = "Item models kept on the graphics card (least recently drawn dropped first). Guessed.").withDependency { tuningDropdown }
    private val tQuadCap by NumberSetting("Old Item Quad Cache", Tunables.DEF_ITEM_QUAD_LIST_CAP, 16..65536, 16, desc = "Old item path: per-model render type cache size. Guessed.").withDependency { tuningDropdown }

    init {
        on<TickEvent.End> {
            sync()
            if (++winTick % 20L == 0L) window()
        }
        io.github.aeterna.prof.ProfSections.register("nameTagsItems", { json() }, { snapshotStart() }, "nameTagsItems", { windowJson() })
    }

    // client init, before the first resource reload: the twin pipelines must be registered to be precompiled
    fun install() {
        val t0 = System.nanoTime()
        RetainedPipelines.install()
        EngineerClient.logger.info("[Retained][Warmup] twins={} skipped={} us={}", RetainedPipelines.twinCount(), RetainedPipelines.skipped().size, (System.nanoTime() - t0) / 1000)
        sync()
    }

    private var lastTags = true
    private var lastItems = true
    private var lastGlint = true

    private fun sync() {
        val on = enabled
        val tags = on && retainedTags
        val items = on && retainedItems
        val glint = items && retainedGlint
        if (tags != lastTags || items != lastItems || glint != lastGlint) {
            EngineerClient.logger.info("[NameTags][Switch] retainedTags={} retainedItems={} glint={} (meshes freed, rebuilt on next draw)", tags, items, glint)
            if (tags != lastTags) RetainedTextEngine.clearAll()
            if (items != lastItems || glint != lastGlint) RetainedItemEngine.clearAll()
            lastTags = tags; lastItems = items; lastGlint = glint
        }
        // meshes keep their CPU copy only while shadow verify is on: rebuilt when it turns on
        if (tags && shadowTags && !RetainedTextEngine.shadowVerify) RetainedTextEngine.clearAll()
        if (items && shadowItems && !RetainedItemEngine.shadowVerify) RetainedItemEngine.clearAll()
        RetainedTextEngine.enabled = tags
        RetainedTextEngine.shadowVerify = tags && shadowTags
        RetainedTextEngine.groupSort = groupedTagOrder
        RetainedItemEngine.enabled = items
        RetainedItemEngine.glint = glint
        RetainedItemEngine.shadowVerify = items && shadowItems
        ItemModelMemo.enabled = on && itemMemo
        ItemModelMemo.shadowVerify = on && itemMemo && shadowMemo
        HologramFastPath.direct = on && holoDirect
        // master off = old behaviour for every switch (the module's contract). These three were once kept on with the master off
        // because their old paths were wrong (light cached until a periodic recheck); every old path left is vanilla-correct.
        HologramFastPath.lightOnChange = on && holoLight
        HologramFastPath.denyRecheck = on && holoRecheck
        ItemGpuBatchManager.quadListLru = on && legacyQuadLru
        Tunables.nametagMinCullDist = tNear
        Tunables.nametagMaxSteps = tSteps
        Tunables.nametagGpuSettleNs = tSettle.toLong() * 1_000_000L
        Tunables.hologramRecheckTicks = tHoloRecheck
        Tunables.itemLegacyMinVertices = tItemFloor
        Tunables.itemMeshCap = tMeshCap
        Tunables.itemQuadListCap = tQuadCap
        hudOn = on && overlay.enabled
    }

    // -- 1 s windows

    private var winTick = 0L

    // names are the prof dump keys
    private val win = EngineCounters(
        "tagDrawn" to LongSupplier { RetainedTextEngine.REASONS[RetainedTextEngine.R_DRAWN] },
        "tagBuilt" to LongSupplier { RetainedTextEngine.REASONS[RetainedTextEngine.R_BUILT] },
        "tagDrawCalls" to LongSupplier { RetainedTextEngine.drawCalls },
        "tagUploadBytes" to LongSupplier { RetainedTextEngine.meshUploadBytes },
        "tagShadowMiss" to LongSupplier { RetainedTextEngine.shadowMismatches },
        "itemDrawn" to LongSupplier { RetainedItemEngine.REASONS[RetainedItemEngine.R_DRAWN] },
        "itemBuilt" to LongSupplier { RetainedItemEngine.REASONS[RetainedItemEngine.R_BUILT] },
        "itemDrawCalls" to LongSupplier { RetainedItemEngine.drawCalls },
        "itemInstancedDraws" to LongSupplier { RetainedItemEngine.instancedDraws },
        "itemUploadBytes" to LongSupplier { RetainedItemEngine.meshUploadBytes },
        "itemEvict" to LongSupplier { RetainedItemEngine.meshEvictions },
        "itemShadowMiss" to LongSupplier { RetainedItemEngine.shadowMismatches },
        "memoHit" to LongSupplier { ItemModelMemo.hits },
        "memoMiss" to LongSupplier { ItemModelMemo.misses },
        "memoPathChange" to LongSupplier { ItemModelMemo.pathChanges },
        "memoShadowMiss" to LongSupplier { ItemModelMemo.shadowMismatches },
        "legacyTagGpu" to LongSupplier { NameTagReplay.LEGACY_REASONS[NameTagReplay.L_GPU_DRAW] },
        "legacyTagCpu" to LongSupplier { NameTagReplay.LEGACY_REASONS[NameTagReplay.L_CPU_REPLAY] },
        "holoDirect" to LongSupplier { HologramFastPath.directQueued },
        "holoFallback" to LongSupplier { HologramFastPath.directFallbacks },
        "holoLightLookups" to LongSupplier { HologramFastPath.lightLookups },
        "quadListEvict" to LongSupplier { ItemGpuBatchManager.quadListEvictions },
        "instanceBytes" to LongSupplier {
            RetainedTextEngine.INSTANCES.uploadBytes + RetainedItemEngine.LEVEL_INSTANCES.uploadBytes + RetainedItemEngine.HAND_INSTANCES.uploadBytes
        },
        "freshMarks" to LongSupplier { FreshStateMark.marks },
    )
    private val C_TAG_DRAWN = win.col("tagDrawn")
    private val C_TAG_BUILT = win.col("tagBuilt")
    private val C_TAG_CALLS = win.col("tagDrawCalls")
    private val C_TAG_UPLOAD = win.col("tagUploadBytes")
    private val C_TAG_SHADOW = win.col("tagShadowMiss")
    private val C_ITEM_DRAWN = win.col("itemDrawn")
    private val C_ITEM_BUILT = win.col("itemBuilt")
    private val C_ITEM_CALLS = win.col("itemDrawCalls")
    private val C_ITEM_MERGED = win.col("itemInstancedDraws")
    private val C_ITEM_EVICT = win.col("itemEvict")
    private val C_ITEM_SHADOW = win.col("itemShadowMiss")
    private val C_MEMO_HIT = win.col("memoHit")
    private val C_MEMO_MISS = win.col("memoMiss")
    private val C_MEMO_PATH = win.col("memoPathChange")
    private val C_LEGACY_GPU = win.col("legacyTagGpu")
    private val C_LEGACY_CPU = win.col("legacyTagCpu")
    private val C_HOLO_DIRECT = win.col("holoDirect")
    private val C_HOLO_FALLBACK = win.col("holoFallback")
    private val C_HOLO_LIGHT = win.col("holoLightLookups")
    private val C_QUAD_EVICT = win.col("quadListEvict")
    private val C_INSTANCE_BYTES = win.col("instanceBytes")
    private val C_FRESH_MARKS = win.col("freshMarks")

    private fun window() = win.window()

    private fun windowJson(): String {
        val sb = StringBuilder(512).append('{')
        for (i in 0 until win.size) { if (i > 0) sb.append(','); sb.append('"').append(win.names[i]).append("\":").append(win.rate(i)) }
        sb.append(",\"tagMeshes\":").append(RetainedTextEngine.meshesLive).append(",\"itemMeshes\":").append(RetainedItemEngine.meshCount())
        return sb.append('}').toString()
    }

    // -- Item & Name Tag Engine HUD (1 Hz)

    @Volatile private var hudOn = false
    private var hudWidth = 0

    private val overlay by HUD(
        "Item & Name Tag Engine HUD",
        "Debug: retained name tags and items per second: draws, builds, uploads, merged draws, why things stayed on the old path, item memo hits, hologram path, shadow mismatches, tuning.",
        true,
        10,
        300,
        1f,
    ) { example ->
        val lines = if (example) listOf("Tags GPU on | drawn 140/s built 2/s calls 60/s | 41 meshes 96 KB", "Items GPU on | drawn 80/s merged 12/s | memo hit 40 miss 1") else hudSnap.lines
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; w = maxOf(w, mc.font.width(l)) }
        if (!example) hudWidth = w
        w to y
    }.withStateHash {
        // shown text (rebuilt at its own 1 Hz cadence)
        hudSnap.key(hudOn)
    }

    private fun reasons(names: Array<String>, values: LongArray, skip: Int = -1): String {
        val sb = StringBuilder()
        for (i in names.indices) if (i != skip && values[i] > 0) sb.append(' ').append(names[i]).append('=').append(values[i])
        return if (sb.isEmpty()) " -" else sb.toString()
    }

    // the overlay's text, built by hudSnap on the HUD pass (never inside stateHash)
    private val hudSnap = com.engineerclient.hud.SnapshotLines("Item Name Tag HUD", { io.github.aeterna.Tunables.hudDebugSnapshotTicks }) { buildHudLines() }

    private fun buildHudLines(): List<String> {
        val f = Locale.ROOT
        val r = win
        val lines = ArrayList<String>(10)
        lines += String.format(f, "Tags GPU %s | drawn %d/s built %d/s calls %d/s | %d meshes %d KB | up %d KB/s | shadow miss %d/s (%d/%d)",
            if (RetainedTextEngine.enabled) "on" else "OFF", r.rate(C_TAG_DRAWN), r.rate(C_TAG_BUILT), r.rate(C_TAG_CALLS), RetainedTextEngine.meshesLive,
            RetainedTextEngine.meshBytesLive / 1024, r.rate(C_TAG_UPLOAD) / 1024, r.rate(C_TAG_SHADOW), RetainedTextEngine.shadowMismatches, RetainedTextEngine.shadowChecks)
        lines += "Tag not retained (total):" + reasons(RetainedTextEngine.REASON_NAMES, RetainedTextEngine.REASONS, RetainedTextEngine.R_DRAWN) +
            " | old path gpu " + r.rate(C_LEGACY_GPU) + "/s cpu " + r.rate(C_LEGACY_CPU) + "/s"
        lines += "Old tag path (total):" + reasons(NameTagReplay.LEGACY_REASON_NAMES, NameTagReplay.LEGACY_REASONS)
        lines += String.format(f, "Items GPU %s glint %s | drawn %d/s built %d/s calls %d/s merged %d/s | %d meshes %d KB evict %d/s | shadow miss %d/s (%d/%d)",
            if (RetainedItemEngine.enabled) "on" else "OFF", if (RetainedItemEngine.glint) "on" else "OFF", r.rate(C_ITEM_DRAWN), r.rate(C_ITEM_BUILT),
            r.rate(C_ITEM_CALLS), r.rate(C_ITEM_MERGED), RetainedItemEngine.meshCount(), RetainedItemEngine.meshBytesLive / 1024, r.rate(C_ITEM_EVICT),
            r.rate(C_ITEM_SHADOW), RetainedItemEngine.shadowMismatches, RetainedItemEngine.shadowChecks)
        lines += "Item not retained (total):" + reasons(RetainedItemEngine.REASON_NAMES, RetainedItemEngine.REASONS, RetainedItemEngine.R_DRAWN)
        lines += String.format(f, "Item memo %s | hit %d/s miss %d/s path %d/s | in-place edits same %d changed %d | vanilla %s | shadow miss %d | appearance hit %d miss %d dyn %d",
            if (ItemModelMemo.enabled) "on" else "OFF", r.rate(C_MEMO_HIT), r.rate(C_MEMO_MISS), r.rate(C_MEMO_PATH), ItemModelMemo.inPlaceEditHits, ItemModelMemo.inPlaceEditMisses,
            ItemModelMemo.vanillaLine(), ItemModelMemo.shadowMismatches,
            LiveStateStats.itemHits, LiveStateStats.itemMisses, LiveStateStats.itemDynamic)
        lines += String.format(f, "Holograms direct %d/s fallback %d/s light %d/s | deny rechecks %d recovered %d |%s",
            r.rate(C_HOLO_DIRECT), r.rate(C_HOLO_FALLBACK), r.rate(C_HOLO_LIGHT), HologramFastPath.denyRechecks, HologramFastPath.denyRecovered, reasons(HologramFastPath.DENY_NAMES, HologramFastPath.DENIES))
        lines += "Twins " + io.github.aeterna.gpu.TwinShaders.VALUES.joinToString(" | ") { RetainedPipelines.describe(it) }
        lines += String.format(f, "Pipelines twins %d skipped %d | instances %d KB/s | old quad cache %d evict %d/s clears %d | fresh marks %d/s",
            RetainedPipelines.twinCount(), RetainedPipelines.skipped().size, r.rate(C_INSTANCE_BYTES) / 1024, ItemGpuBatchManager.quadListCount(),
            r.rate(C_QUAD_EVICT), ItemGpuBatchManager.quadListClears, r.rate(C_FRESH_MARKS))
        lines += "Cfg " + Tunables.describeNameTagsItems()
        return lines
    }

    // -- /aeterna prof

    private fun snapshotStart() {
        sync()
        win.snapshotStart()
    }

    fun json(): String {
        val sb = StringBuilder(4096).append('{')
        sb.append("\"enabled\": ").append(enabled)
        sb.append(", \"switches\": {\"retainedTags\": ").append(RetainedTextEngine.enabled).append(", \"retainedItems\": ").append(RetainedItemEngine.enabled)
        sb.append(", \"glint\": ").append(RetainedItemEngine.glint).append(", \"itemMemo\": ").append(ItemModelMemo.enabled)
        sb.append(", \"holoDirect\": ").append(HologramFastPath.direct).append(", \"holoLightOnChange\": ").append(HologramFastPath.lightOnChange)
        sb.append(", \"holoDenyRecheck\": ").append(HologramFastPath.denyRecheck).append(", \"quadListLru\": ").append(ItemGpuBatchManager.quadListLru)
        sb.append(", \"shadowTags\": ").append(RetainedTextEngine.shadowVerify).append(", \"shadowItems\": ").append(RetainedItemEngine.shadowVerify)
        sb.append(", \"shadowMemo\": ").append(ItemModelMemo.shadowVerify).append('}')
        sb.append(", \"tunables\": ").append(Tunables.nameTagsItemsJson())
        sb.append(", \"deltas\": {")
        for (i in 0 until win.size) { if (i > 0) sb.append(", "); sb.append('"').append(win.names[i]).append("\": ").append(win.delta(i)) }
        sb.append('}')
        fun obj(name: String, names: Array<String>, values: LongArray) {
            sb.append(", \"").append(name).append("\": {")
            for (i in names.indices) { if (i > 0) sb.append(", "); sb.append('"').append(names[i]).append("\": ").append(values[i]) }
            sb.append('}')
        }
        obj("tagReasons", RetainedTextEngine.REASON_NAMES, RetainedTextEngine.REASONS)
        obj("legacyTagReasons", NameTagReplay.LEGACY_REASON_NAMES, NameTagReplay.LEGACY_REASONS)
        obj("itemReasons", RetainedItemEngine.REASON_NAMES, RetainedItemEngine.REASONS)
        obj("memoVanilla", ItemModelMemo.VANILLA_NAMES, ItemModelMemo.VANILLA)
        obj("hologramDenies", HologramFastPath.DENY_NAMES, HologramFastPath.DENIES)
        sb.append(", \"memoPathChangesByProperty\": {")
        var first = true
        for ((k, v) in ItemModelMemo.CHANGES_BY_PROPERTY) { if (!first) sb.append(", "); first = false; sb.append('"').append(k).append("\": ").append(v[0]) }
        sb.append('}')
        sb.append(", \"text\": \"").append(RetainedTextEngine.summary()).append('"')
        sb.append(", \"items\": \"").append(RetainedItemEngine.summary()).append('"')
        sb.append(", \"memo\": \"").append(ItemModelMemo.summary()).append('"')
        sb.append(", \"itemRoots\": \"").append(io.github.aeterna.ItemRoots.summary()).append('"')
        sb.append(", \"timingsUs\": {\"tagBuild\": ").append(RetainedTextEngine.buildNs / 1000).append(", \"tagBuildMax\": ").append(RetainedTextEngine.buildNsMax / 1000)
        sb.append(", \"tagPrepare\": ").append(RetainedTextEngine.prepareNs / 1000).append(", \"tagExecute\": ").append(RetainedTextEngine.executeNs / 1000)
        sb.append(", \"itemBuild\": ").append(RetainedItemEngine.buildNs / 1000).append(", \"itemBuildMax\": ").append(RetainedItemEngine.buildNsMax / 1000)
        sb.append(", \"itemExecute\": ").append(RetainedItemEngine.executeNs / 1000)
        sb.append(", \"memoWalk\": ").append(ItemModelMemo.walkNs / 1000).append(", \"memoResolve\": ").append(ItemModelMemo.resolveNs / 1000).append('}')
        sb.append(", \"tripwires\": {\"tagMissingPipeline\": ").append(RetainedTextEngine.missingPipelineAtDraw).append(", \"tagStaleAtDraw\": ").append(RetainedTextEngine.staleAtDraw)
        sb.append(", \"itemMissingPipeline\": ").append(RetainedItemEngine.missingPipelineAtDraw).append(", \"itemStaleAtDraw\": ").append(RetainedItemEngine.staleAtDraw).append('}')
        sb.append(", \"pipelines\": {\"twins\": ").append(RetainedPipelines.twinCount()).append(", \"skipped\": ").append(RetainedPipelines.skipped().size).append('}')
        sb.append(", \"twinShaders\": ").append(RetainedPipelines.json())
        return sb.append('}').toString()
    }
}
