package com.engineerclient.performance

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.ModuleManager
import io.github.aeterna.Aeterna

/**
 * Native EngineerClient controls for the integrated Aeterna engine.
 *
 * All lossless caches, GPU batching, GUI caches, and OS/network latency fixes stay automatically ON
 * whenever this module is enabled; only settings a player might want to turn off or tune are exposed.
 */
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

    private val renderingDropdown by DropdownSetting("Visuals", desc = "Animation pacing, HUD caching, and crosshair style.")
    private val refreshRateCap by BooleanSetting("Monitor-Hz Mobs", true, desc = "Updates mob leg, wing, and cape animations at your monitor's refresh rate while keeping movement smooth every frame. Saves CPU at high FPS with no visible difference.").withDependency { renderingDropdown }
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
        // Lossless internals always stay on when Aeterna is enabled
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

        // Player-configurable options
        Aeterna.refreshRateCap = refreshRateCap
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
