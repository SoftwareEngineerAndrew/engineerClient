package com.engineerclient.performance

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.ModuleManager
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.engineerclient.hud.EngineerHudCache
import io.github.aeterna.Aeterna
import io.github.aeterna.LiveStateStats
import java.util.Locale

object AeternaModule : Module(
    name = "Render Engine",
    category = Category.custom("Performance", 10, 230),
    description = "Speeds up 3D rendering, HUD drawing, and menu responsiveness behind the scenes.",
    key = null,
    toggled = true,
) {
    private enum class WallMode(private val label: String, val mode: Int) {
        INSTANT("Hide", Aeterna.NAMETAG_WALL_INSTANT),
        ALWAYS("Show", Aeterna.NAMETAG_WALL_ALWAYS),
        DEFAULT("Vanilla", Aeterna.NAMETAG_WALL_ENTITYCULLING);
        override fun toString() = label
    }

    private enum class MobDelay(private val label: String, val steps: Int) {
        VANILLA("Smooth", 3),
        BALANCED("Balanced", 2),
        LOWEST("Snappy", 1);
        override fun toString() = label
    }

    private enum class MenuCursorMode(private val label: String, val mode: Int) {
        NORMAL("Vanilla", Aeterna.MENU_CURSOR_NORMAL),
        INSTANT("Instant", Aeterna.MENU_CURSOR_INSTANT_OPEN);
        override fun toString() = label
    }

    private val renderingDropdown by DropdownSetting("Visuals", desc = "Entity state reuse, HUD caching, and crosshair style.")
    private val reuseEntityStates by BooleanSetting("Reuse Entity States", true, desc = "Moving mobs and players keep one render state that is refreshed every frame instead of rebuilt from scratch. Off = vanilla (for A/B testing).").withDependency { renderingDropdown }
    private val entityAppearanceCache by BooleanSetting("Entity Appearance Cache", true, desc = "On reused entity states, only re-resolves held/worn items, armor, lighting and name tags when they change. Off = recompute every frame (for A/B testing).").withDependency { renderingDropdown && reuseEntityStates }
    private val entityStateRecheck by NumberSetting("Appearance Recheck", 5, 1..200, 1, desc = "Safety-net recheck for entity lighting and team name formatting, which have no change signal. Lower = fresher, higher = cheaper.", unit = " ticks").withDependency { renderingDropdown && reuseEntityStates && entityAppearanceCache }
    private val coalesceLevelSwaps by BooleanSetting("Fast World Swaps", true, desc = "When Hypixel moves you between servers it swaps worlds 3 times in one moment; this builds the chunk renderer once for the final world instead of 4 times. Off = vanilla (for A/B testing).").withDependency { renderingDropdown }
    private val retainedHud by BooleanSetting("HUD Caching", true, desc = "Saves your HUD on your graphics card and only redraws each part when something changes (swapping slots, taking damage, scoreboard updates). Big FPS boost with no delay.").withDependency { renderingDropdown }
    private val dynamicCrosshair by BooleanSetting("Inverted Crosshair", false, desc = "Uses Minecraft's classic color-inverting crosshair instead of the faster solid crosshair.").withDependency { renderingDropdown }

    private val nametagsDropdown by DropdownSetting("Nametags", desc = "How mob and player nametags behave behind walls.")
    private var nametagWallMode by SelectorSetting("Wall Nametags", WallMode.INSTANT, desc = "Controls whether normal mob and player nametags stay hidden behind solid walls. Hide gives the cleanest screen and best FPS.").withDependency { nametagsDropdown }
    private val alwaysShowStarred by BooleanSetting("Starred Mobs", true, desc = "Always keeps starred (✯) dungeon mob nametags visible through walls so you never lose clear mobs.").withDependency { nametagsDropdown }
    private val partialNametagOcclusion by BooleanSetting("Peeked Edges", false, desc = "Shows a nametag as soon as its side edges peek past a corner even if its center is blocked. Off gives slightly better FPS.").withDependency { nametagsDropdown }

    private val latencyDropdown by DropdownSetting("Input & Feel", desc = "Mob movement smoothing and menu cursor speed.")
    private val mobDelay by SelectorSetting("Mob Smoothness", MobDelay.VANILLA, desc = "Controls how smoothly moving mobs and bosses glide between server updates. Smooth is vanilla (150ms), Balanced is 100ms, Snappy shows real positions fastest (50ms).").withDependency { latencyDropdown }
    private val menuCursor by SelectorSetting("Menu Cursor", MenuCursorMode.NORMAL, desc = "Vanilla uses Minecraft's default cursor release. Instant draws chests and menus immediately on frame 0 and hands off to your real Windows cursor on frame 1.").withDependency { latencyDropdown }

    private var syncingFromEngine = false

    // Debug overlay for live entity states + appearance cache, 2 Hz snapshot (same cadence as Culling HUD).
    private var entityHudBucket = Long.MIN_VALUE
    private var entityHudLine = ""
    private var entityHudWidth = 0

    private val entityStatesHud by HUD(
        "Entity States HUD",
        "Debug: live entity state refreshes per frame, their cost, appearance cache hit rates and fallbacks.",
        true,
        10,
        135,
        1f,
    ) { example ->
        val line = if (example) "Ent: 6.0/f 2.1us 0B max 9us | eq 100% item 97% (dyn 4) light 95% name 99% | fb 2 | recheck 5t" else entityStatesLine()
        if (line.isEmpty()) return@HUD 0 to 0
        text(line, 0, 0, Colors.WHITE, shadow = true)
        (if (example) mc.font.width(line) else entityHudWidth) to mc.font.lineHeight
    }.withStateHash {
        if (!Aeterna.enabled || !Aeterna.reuseEntityStates) 0L else (EngineerHudCache.tickToken() / 10L) * 2L + 1L
    }

    private fun pctText(p: Int) = if (p < 0) "-" else "$p%"

    private fun entityStatesLine(): String {
        val bucket = EngineerHudCache.tickToken() / 10L
        if (bucket == entityHudBucket) return entityHudLine
        entityHudBucket = bucket
        LiveStateStats.window()
        entityHudLine = String.format(
            Locale.ROOT,
            "Ent: %.1f/f %.1fus %.0fB max %.0fus | eq %s item %s (dyn %d) light %s name %s | fb %d | recheck %dt",
            LiveStateStats.winRefreshesPerFrame, LiveStateStats.winUsPerRefresh, LiveStateStats.winBytesPerRefresh, LiveStateStats.winMaxUs,
            pctText(LiveStateStats.winEquipPct), pctText(LiveStateStats.winItemPct), LiveStateStats.winItemDynamic,
            pctText(LiveStateStats.winLightPct), pctText(LiveStateStats.winNamePct), LiveStateStats.winFallbacks,
            Aeterna.entityStateRecheckTicks,
        )
        entityHudWidth = mc.font.width(entityHudLine)
        return entityHudLine
    }

    init {
        Aeterna.onSettingsChanged = Runnable { syncFromEngine() }
        on<TickEvent.End> { syncToEngine() }
    }

    override fun onEnable() {
        super.onEnable()
        if (!syncingFromEngine) {
            Aeterna.setEnabled(true)
            syncToEngine()
        }
    }

    override fun onDisable() {
        super.onDisable()
        if (!syncingFromEngine) {
            Aeterna.setEnabled(false)
            syncToEngine()
        }
    }

    @JvmStatic
    fun syncToEngine() {
        val wasEnabled = Aeterna.enabled
        val wantEnabled = enabled
        if (wasEnabled != wantEnabled) {
            Aeterna.setEnabled(wantEnabled)
        }
        // lossless caches/GPU batching/GUI caches/latency fixes always on while enabled; only tunables exposed
        Aeterna.nameTagLayouts = true
        Aeterna.vertexReplay = true
        Aeterna.nameTagReplay = true
        Aeterna.submitReplay = true
        Aeterna.gpuRetained = true
        Aeterna.hologramFastPath = true
        Aeterna.retainSkullBlocks = true
        Aeterna.guiItemCache = true
        Aeterna.guiTextCache = true
        Aeterna.immediateServerBlockUpdates = true
        Aeterna.cacheWindowTitle = true
        Aeterna.dedupMouseRelease = true
        Aeterna.highPriorityNetworkThread = true
        Aeterna.fastPacketCompression = true

        Aeterna.reuseEntityStates = reuseEntityStates
        Aeterna.entityAppearanceCache = entityAppearanceCache
        Aeterna.entityStateRecheckTicks = entityStateRecheck
        Aeterna.coalesceLevelSwaps = coalesceLevelSwaps
        Aeterna.retainedHud = retainedHud
        Aeterna.dynamicCrosshair = dynamicCrosshair
        Aeterna.nametagWallMode = nametagWallMode.mode
        Aeterna.alwaysShowStarredThroughWalls = alwaysShowStarred
        Aeterna.partialNametagOcclusion = partialNametagOcclusion
        Aeterna.entityInterpolationSteps = mobDelay.steps
        Aeterna.menuCursorMode = menuCursor.mode
    }

    private fun syncFromEngine() {
        syncingFromEngine = true
        try {
            if (enabled != Aeterna.enabled) toggle()
            val wall = WallMode.entries.firstOrNull { it.mode == Aeterna.nametagWallMode } ?: WallMode.INSTANT
            nametagWallMode = wall
            ModuleManager.saveConfigurations()
        } finally {
            syncingFromEngine = false
        }
    }
}
