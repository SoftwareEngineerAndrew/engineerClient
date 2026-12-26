package com.engineerclient.performance

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.events.core.SubscribeWhile
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.ModuleManager
import adm.ec.utils.Colors
import adm.ec.utils.render.text
import com.engineerclient.hud.EngineerHudCache
import io.github.aeterna.Aeterna
import io.github.aeterna.LiveStateStats
import io.github.aeterna.Tunables
import io.github.aeterna.gpu.StagedBufferWarmPool
import io.github.aeterna.gui.HudWaveStats
import io.github.aeterna.prof.AbHarness
import io.github.aeterna.prof.AeternaProfiler
import io.github.aeterna.prof.DriverStats as D
import java.util.Locale

object AeternaModule : Module(
    name = "Render Engine",
    category = Category.custom("Performance", 10, 230),
    description = "Speeds up 3D rendering, HUD drawing, and menu responsiveness behind the scenes.",
    key = null,
    toggled = true,
) {
    private enum class WallMode(private val label: String, val mode: Int) {
        HIDE("Hide", Aeterna.NAMETAG_WALL_INSTANT),
        ALWAYS("Show", Aeterna.NAMETAG_WALL_ALWAYS),
        DEFAULT("Vanilla", Aeterna.NAMETAG_WALL_VANILLA);
        override fun toString() = label
    }

    private enum class MobDelay(private val label: String, val mode: Int) {
        VANILLA("Smooth", io.github.aeterna.MobInterpolation.MODE_VANILLA),
        SERVER_RATE("Server Rate", io.github.aeterna.MobInterpolation.MODE_SERVER_RATE);
        override fun toString() = label
    }

    private val renderingDropdown by DropdownSetting("Visuals", desc = "Entity state reuse, HUD caching, and crosshair style.")
    private val skinInfoMemo by BooleanSetting("Head Skin Memo", true, desc = "Heads that already show their real skin answer from a per-profile memo instead of re-hashing the whole profile in the skin cache every frame. Same skins; follows vanilla's 5-minute cache expiry.").withDependency { renderingDropdown }
    private val equipmentLayerMemo by BooleanSetting("Armor Layer Memo", true, desc = "Armor layer textures and render types are looked up once per layer instead of rebuilding lookup keys for every armor piece every frame. Same textures.").withDependency { renderingDropdown }
    private val signEmptyMemo by BooleanSetting("Sign Empty Memo", true, desc = "With MoreCulling: whether a sign has any text is remembered per sign text instead of rebuilt from every line every frame. Rechecked after a resource reload (language change).").withDependency { renderingDropdown }
    private val firstPersonAvatar by BooleanSetting("First Person Avatar", true, desc = "In first person the game re-reads your whole player model state every frame only for your hands; this fills just the 14 values the hands and screen effects read. Third person, sleeping or a detached camera use the full read.").withDependency { renderingDropdown }
    private val cullHeadMemo by BooleanSetting("Cull Head Memo", true, desc = "The culling box of every mob asked each frame whether it wears a dragon head (the box grows for one); the answer is kept per head item until the mob's head item changes.").withDependency { renderingDropdown }
    private val skinLookupResolve by BooleanSetting("Skin Lookup Resolve", true, desc = "A player whose skin was still downloading when they appeared keeps re-reading the finished download on every frame; once it finished, the answer is kept.").withDependency { renderingDropdown }
    private val handStackMemo by BooleanSetting("Hand Stack Memo", true, desc = "The every-tick check for a swapped held item reuses its last answer while neither the held item nor its saved copy has changed (no deep compare of the item's lore and data each tick). Same answer as vanilla.").withDependency { renderingDropdown }
    private val invisibleFirst by BooleanSetting("Invisible Check First", true, desc = "Whether a mob is hidden from you is answered from its invisible flag first; the team lookups run only for invisible mobs. Same answer.").withDependency { renderingDropdown }
    private val textFilterMemo by BooleanSetting("Sign Filter Memo", true, desc = "Signs read the account's text-filter flag once instead of waiting on the account lookup again for every sign every frame. Same flag.").withDependency { renderingDropdown }
    private val reuseEntityStates by BooleanSetting("Reuse Entity States", true, desc = "Moving mobs and players keep one render state that is refreshed every frame instead of rebuilt from scratch. Off = vanilla (for A/B testing).").withDependency { renderingDropdown }
    private val reuseDisplayStates by BooleanSetting("Reuse Display States", true, desc = "Only with Reuse Entity States: item, block and text display entities also keep one render state refreshed in place every frame (no new state per frame). Every field is rewritten each frame, same picture.").withDependency { renderingDropdown }
    private val entityAppearanceCache by BooleanSetting("Entity Appearance Cache", true, desc = "On reused entity states, only re-resolves held/worn items, armor, lighting and name tags when they change. Off = recompute every frame (for A/B testing).").withDependency { renderingDropdown && reuseEntityStates }
    private val replayUnchanged by BooleanSetting("Replay Unchanged Entities", true, desc = "An entity whose render data equals last frame's redraws last frame's model. Off = vanilla submits every frame (for A/B testing).").withDependency { renderingDropdown && reuseEntityStates }
    private val replayIdle by BooleanSetting("Replay Through Idle Animation", true, desc = "Replays entities whose only change is an idle animation timer; the model still animates live. Off = replay only fully unchanged entities.").withDependency { renderingDropdown && reuseEntityStates && replayUnchanged }
    private val replayRoute by BooleanSetting("Route Replay By Cost", true, desc = "Per entity kind, measures what checking and replaying costs against drawing it the normal way and only checks kinds where it saves time (re-measured every second). Looks the same either way. Off = check every kind every frame (for A/B testing).").withDependency { renderingDropdown && reuseEntityStates && replayUnchanged }
    private val coalesceLevelSwaps by BooleanSetting("Fast World Swaps", true, desc = "When Hypixel moves you between servers it swaps worlds 3 times in one moment; this builds the chunk renderer once for the final world instead of 4 times. Off = vanilla (for A/B testing).").withDependency { renderingDropdown }
    private val retainedHud by BooleanSetting("HUD Caching", true, desc = "Saves your HUD on your graphics card and only redraws each part when something changes (swapping slots, taking damage, scoreboard updates). Big FPS boost with no delay.").withDependency { renderingDropdown }
    private val beListCache by BooleanSetting("Block Entity List Cache", true, desc = "Which block entities each chunk section draws (room-culled, GPU-kept skulls, cached skulls) is worked out when something changes, not per block entity per frame. Off = rebuilt every frame (for A/B testing).").withDependency { renderingDropdown }
    private val hideChangedSkulls by BooleanSetting("Hide Changed Skulls At Once", true, desc = "A kept skull that is removed or changes texture stops drawing from its GPU copy the same frame; the game draws the new look until the copy is rebuilt. Off = the old way: its old look stays until the rebuild (prof: blockEntityFilter.cellBudget.staleCellDraws).").withDependency { renderingDropdown }
    private val verifierFreshStates by BooleanSetting("Verifier Fresh States", true, desc = "/aeterna verify compares each reused entity state with a newly built one (with Polydium installed the old way got our own state back and compared it with itself). Off = old way (for A/B testing).").withDependency { renderingDropdown }
    private val solidCrosshair by BooleanSetting("Solid Crosshair", false, desc = "Plain white crosshair without the colour-inverting blend (not vanilla). The attack indicator stays.").withDependency { renderingDropdown }

    private val nametagsDropdown by DropdownSetting("Nametags", desc = "How mob and player nametags behave behind walls.")
    private var nametagWallMode by SelectorSetting("Wall Nametags", WallMode.DEFAULT, desc = "Vanilla: as vanilla, through walls. Hide (visible change): walls cover tags, starred and glowing ones excepted. Show: keeps tags of hidden mobs.").withDependency { nametagsDropdown }
    private val alwaysShowStarred by BooleanSetting("Starred Mobs", true, desc = "Always keeps starred (✯) dungeon mob nametags visible through walls so you never lose clear mobs.").withDependency { nametagsDropdown }

    private val latencyDropdown by DropdownSetting("Input & Feel", desc = "Mob movement smoothing, block update speed and network thread.")
    private val mobDelay by SelectorSetting("Mob Smoothness", MobDelay.VANILLA, desc = "Smooth = vanilla. Server Rate = mobs are drawn reaching each new position in the step count measured per mob type instead of vanilla's; drawing only, the real mob (what you hit and bump into) stays vanilla.").withDependency { latencyDropdown }
    private val instantBlockUpdates by BooleanSetting("Instant Block Updates", true, desc = "Blocks changed by the server (doors, secrets, etherwarp landings) are rebuilt on a reserved non-blocking chunk lane ahead of queued chunk work and uploaded with no render-thread wait stall. Off = Sodium's normal timing. Chunk Build HUD shows the lane counters.").withDependency { latencyDropdown }
    private val sameTickCamera by BooleanSetting("Same-Tick Camera Height", true, desc = "Sneaking and unsneaking lower and raise your view in the same tick instead of one tick (50 ms) later: vanilla eases the camera before your pose updates. Same smooth motion, Instant Sneak included; view only, nothing sent to the server changes.").withDependency { latencyDropdown }
    private val framePerspective by BooleanSetting("Instant Perspective Toggle", true, desc = "F5 changes the view on the next frame instead of the next tick (up to 50 ms later, 25 on average). Same order of views, No Front Camera included; view only, nothing sent to the server changes.").withDependency { latencyDropdown }
    private val swingClock by BooleanSetting("Instant Swing", true, desc = "Arm swings (yours and other players') start moving when the swing starts instead of after one still tick (50 ms; others' up to ~75). Same swing shape and length, Item Animations included; visual only, attacks and packets are unchanged.").withDependency { latencyDropdown }
    private val deathClock by BooleanSetting("Instant Death Tilt", true, desc = "Mobs and players start tipping over (and turn red) on the frame their health reaches 0 instead of the next tick (up to 50 ms later). Same fall, removal unchanged; visual only.").withDependency { latencyDropdown }
    private val itemNamePopup by BooleanSetting("Instant Item Name", true, desc = "The held item's name above the hotbar (and the Item Name HUD) appears on the frame you switch items instead of the next tick (up to 50 ms later). Same text and fade as vanilla; HUD only.").withDependency { latencyDropdown }
    private val mouseLateLatch by BooleanSetting("Mouse Late-Latch", true, desc = "Re-reads queued mouse motion right before updating the camera in-game and before drawing menus, so turns and menu hover/drags land on the same frame using your real OS cursor (outgoing server rotation and the crosshair target your clicks act on stay vanilla; works on Windows and Linux).").withDependency { latencyDropdown }
    private val instantBossBar by BooleanSetting("Instant Boss Bar", false, desc = "Boss bars jump to the server's value on the frame it arrives instead of easing over 100 ms. Off = vanilla's ease.").withDependency { latencyDropdown }
    private val commandWalkOffThread by BooleanSetting("Background Command Checks", true, desc = "Fabric's check for ambiguous client commands (log warnings only) runs on a background thread instead of freezing each world join for ~2 ms, and each warning is logged once per session.").withDependency { latencyDropdown }
    private val netThreadPriority by BooleanSetting("High Priority Network Thread", true, desc = "Raises the network thread's OS priority; packets and their order are unchanged. Applies on next connect.").withDependency { latencyDropdown }

    // HUD wave C: every behaviour change has an A/B switch here (on = new architecture, off = previous behaviour)
    private val hudEngineDropdown by DropdownSetting("HUD Engine", desc = "A/B switches for the event-driven HUD/inventory work. Off = previous behaviour.")
    private val hudUncappedTimers by BooleanSetting("Uncapped Timers", false, desc = "Running timers (splits, lag warning, kicked timer, ...) redraw every frame instead of at the Split Redraw Rate (60 fps). Everything else redraws only when what it shows changes either way.").withDependency { hudEngineDropdown }
    private val waveEventOverlays by BooleanSetting("Event Overlay Activity", true, desc = "Full-screen overlays (leap vignette, room alerts) checked once a tick and on leap packets instead of several times a frame.").withDependency { hudEngineDropdown }
    private val waveHotbarVersioning by BooleanSetting("Hotbar Versioning", true, desc = "Hotbar items are only re-hashed when a slot actually changes, not every tick.").withDependency { hudEngineDropdown }
    private val waveSkipThirdParty by BooleanSetting("Skip Empty Mod HUD Layer", true, desc = "Skips capturing the other-mods HUD layer while no other mod has a HUD element there.").withDependency { hudEngineDropdown }
    private val waveTabLayer by BooleanSetting("Cached Tab List", true, desc = "The tab list is drawn once and reused until a player, team, score, skin or header changes.").withDependency { hudEngineDropdown }
    private val waveSlotPlan by BooleanSetting("Planned Slot Highlights", true, desc = "Inventory slot highlights (Croesus, Salvage, Item Protection, mask cooldowns, pet candy) are worked out when a slot changes, not every frame.").withDependency { hudEngineDropdown }
    private val waveTooltipCache by BooleanSetting("Cached Tooltips", true, desc = "The hovered item's tooltip is built once and reused until the item or a modifier key changes.").withDependency { hudEngineDropdown }
    private val waveAtlasBatch by BooleanSetting("Batch Item Atlas", true, desc = "New items in a menu are drawn into the item atlas in one pass instead of one pass per item (smaller spike when opening inventories).").withDependency { hudEngineDropdown }
    private val waveAtlasPresize by BooleanSetting("Presize Item Atlas", true, desc = "The item atlas starts big enough for the largest menu (54 + 36 slots), so opening a big chest never rebuilds it.").withDependency { hudEngineDropdown }
    private val waveWarmPoolPeak by BooleanSetting("Warm Pool Peak Retention", true, desc = "GUI vertex buffers are kept up to the session's recorded peak demand instead of a 10 s timeout and fixed caps.").withDependency { hudEngineDropdown }
    private val waveZeroAllocFrame by BooleanSetting("Zero-Alloc HUD Frame", true, desc = "Reuses the HUD layer draw entries and skips empty draw groups every frame.").withDependency { hudEngineDropdown }
    private val waveCameraPlan by BooleanSetting("Camera Overlay Plan", true, desc = "Pumpkin/spyglass/frost/portal overlays are checked once a tick; when none is active only the vignette is drawn.").withDependency { hudEngineDropdown }
    private val waveVignetteCache by BooleanSetting("Vignette Tick Cache", true, desc = "The vignette's colour and size are worked out once a tick and the same blit is replayed on the other frames (it still draws every frame: it darkens the world under it). Off = vanilla every frame.").withDependency { hudEngineDropdown }
    private val waveContentHash by BooleanSetting("Skip Unchanged Redraws", true, desc = "A HUD part that was re-read but looks exactly the same is not redrawn on the graphics card, and the merged HUD image is not rebuilt.").withDependency { hudEngineDropdown }
    private val wavePartialUnits by BooleanSetting("Partial HUD Redraw", true, desc = "When only part of the vanilla HUD changed (hearts blinking, a new chat line, the title fading), only that part's area is cleared and redrawn instead of the whole hotbar or chat/scoreboard layer. Off = the whole layer is redrawn (old behaviour).").withDependency { hudEngineDropdown }
    private val waveSplitChurn by BooleanSetting("Split Busy HUD Parts", true, desc = "HUD parts that change several times a second are drawn on their own instead of rebuilding the merged HUD image every time.").withDependency { hudEngineDropdown }
    private val waveTileBlit by BooleanSetting("Tiled HUD Blit", true, desc = "Saved HUD pictures are drawn back only over the squares that hold something, instead of one box around everything (scattered HUD parts spanned most of the screen). Off = previous single box.").withDependency { hudEngineDropdown }
    private val waveNoDepth by BooleanSetting("Lean HUD Memory", true, desc = "Saved HUD images skip the unused depth buffer (about half the HUD video memory). Off = previous layout.").withDependency { hudEngineDropdown }
    private val waveFreeWhenOff by BooleanSetting("Free HUD Memory When Off", true, desc = "Releases the saved HUD images while HUD Caching (or the Render Engine) is turned off.").withDependency { hudEngineDropdown }
    private val wavePerFrameKeys by BooleanSetting("Per-Frame HUD Keys", true, desc = "Every HUD part is checked for changes every frame, so it never shows anything later than vanilla. Off = once a tick.").withDependency { hudEngineDropdown }
    private val waveEpochKeys by BooleanSetting("Epoch HUD Keys", true, desc = "With Per-Frame HUD Keys: HUD parts are re-read only in frames where a tick, packet, key press, click, scroll, setting or screen change happened; animations that move between ticks are still re-read every frame. Off = everything every frame.").withDependency { hudEngineDropdown }
    private val waveContentKeyed by BooleanSetting("Per-Frame Mod HUDs", true, desc = "Other mods' HUDs are read every frame and redrawn only when they change. Off = once a tick.").withDependency { hudEngineDropdown }
    private val waveVolatileRecapture by BooleanSetting("Animated HUD Parts", true, desc = "HUD parts with glint, obfuscated text or 3D previews redraw every frame like vanilla. Off = they freeze until something else changes.").withDependency { hudEngineDropdown }
    private val waveExactBlitUv by BooleanSetting("Pixel-Exact HUD Blit", true, desc = "Saved HUD pictures land on screen pixel for pixel at every window size. Off = previous mapping (shifts when the size isn't a multiple of the GUI scale).").withDependency { hudEngineDropdown }
    private val waveOncePerTickPackets by BooleanSetting("Packet-Fresh HUD Hashes", true, desc = "EngineerClient HUDs that compute their state once a tick also recompute right after a packet. Off = once a tick only.").withDependency { hudEngineDropdown }
    private val waveLiveHotbarSlots by BooleanSetting("Live Glint Hotbar Slots", true, desc = "Hotbar slots with glinting items are drawn live on top of the saved hotbar instead of redrawing the whole hotbar every frame.").withDependency { hudEngineDropdown }
    private val wavePassThrough by BooleanSetting("Live Animated HUD Parts", true, desc = "HUD parts that change every frame (obfuscated text, 3D previews) are drawn straight to the screen instead of being saved and redrawn every frame.").withDependency { hudEngineDropdown }

    private val guiEngineDropdown by DropdownSetting("GUI Engine", desc = "A/B switches for menu, tooltip and item caches. Off = previous behaviour.")
    private val guiItemCacheSetting by BooleanSetting("GUI Item Cache", true, desc = "Menu, hotbar and HUD items reuse their resolved model. Off = vanilla every frame.").withDependency { guiEngineDropdown }
    private val guiItemModelInputs by BooleanSetting("Item Model Inputs", true, desc = "Cached items key on everything their model reads (count, cooldown, clock...). Off = components only.").withDependency { guiEngineDropdown && guiItemCacheSetting }
    private val guiTooltipContributors by BooleanSetting("Tooltip Contributor Versions", true, desc = "Cached tooltips rebuild when Party Finder stats or item prices arrive. Off = previous behaviour.").withDependency { guiEngineDropdown }
    private val guiSlotPerProvider by BooleanSetting("Per-Provider Slot Plans", true, desc = "A changed slot highlight re-plans only itself. Off = every highlight re-plans.").withDependency { guiEngineDropdown }
    private val guiHiddenTail by BooleanSetting("Hidden Slot Decorations", true, desc = "Slots a highlight redraws keep Item Protection outlines, labels and Search Bar shading. Off = previous behaviour.").withDependency { guiEngineDropdown }
    private val guiGlintReplay by BooleanSetting("Replay Glint Items", true, desc = "Enchanted 3D items in menus and the hotbar redraw their glint from stored vertices instead of rebuilding the item every frame. Off = previous behaviour.").withDependency { guiEngineDropdown }
    private val guiAsciiObf by BooleanSetting("ASCII-Only Obfuscated Text", false, desc = "Visible change: §k text cycles only ASCII glyphs (cheaper in the M7 boss bar). Off = vanilla look.").withDependency { guiEngineDropdown }
    private val guiInstantCursor by BooleanSetting("Instant Menu Cursor", false, desc = "Defers the blocking OS cursor release until right after the first menu frame is presented (the real OS cursor takes over right after it). Off = vanilla (blocking release).").withDependency { guiEngineDropdown }
    private val guiSkipMenuBlur by BooleanSetting("Skip Menu Blur", false, desc = "Visible change: skips the blurry background shader in menus (Pause, Options, Mods) so they open and draw faster with no extra GPU blur pass. Off = vanilla.").withDependency { guiEngineDropdown }
    private val atlasSweepSkip by BooleanSetting("Atlas Sweep Skip", true, desc = "The GUI item atlas skips its every-frame walk over all stored items when nothing asked to be freed since the last one (the walk could not free anything).").withDependency { guiEngineDropdown }

    private var guiHudLines = arrayOf("", "", "", "")
    // debug HUD text is built on the HUD pass by SnapshotLines, never inside stateHash (AGENTS.md)
    private val guiHudSnap = com.engineerclient.hud.SnapshotLines("GUI Engine HUD", { Tunables.hudDebugSnapshotTicks }) { guiWaveLines().asList() }
    private var guiHudWidth = 0

    private val guiWaveHud by HUD(
        "GUI Engine HUD",
        "Debug: item atlas batching, §k picks, tooltip and item cache counters, slot plans and menu cursor release cost, per second.",
        true,
        10,
        195,
        1f,
    ) { example ->
        val lines = if (example) arrayOf(
            "GUI/s atlas defer 40 passes 2 bounds-fb 0 noext-fb 0 direct 0 | §k vanilla 120 ascii 0 | tip contrib inval 1",
            "Item/s dyn 12 dyn-miss 0 bypass 3 unknown 0 | shadow 0/0 (tot mism 0) | models gen 1: 1500 (stack 1400 path 90 unc 10)",
            "Slot/s prov replan 9 skip 800 hidden-tail 0 | shadow 0/0 (tot mism 0) | screen releases 2",
            "Cursor release: 3 opens, last 0.050 ms, avg 0.060 ms, max 0.090 ms",
        ) else guiHudLines
        var y = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight }
        (if (example) lines.maxOf { mc.font.width(it) } else guiHudWidth) to y
    }.withStateHash {
        guiHudSnap.key(Aeterna.enabled)
    }

    private fun guiWaveLines(): Array<String> {
        io.github.aeterna.gui.GuiWaveStats.rollWindow()
        guiHudLines = arrayOf(io.github.aeterna.gui.GuiWaveStats.line1(), io.github.aeterna.gui.GuiWaveStats.line2(), io.github.aeterna.gui.GuiWaveStats.line3(),
            io.github.aeterna.latency.CursorReleaseTimer.line() + " | " + io.github.aeterna.latency.MouseLateLatch.line() + " | " + io.github.aeterna.latency.SameTickCamera.line() + " | " + io.github.aeterna.latency.FramePerspective.line() + " | " + io.github.aeterna.latency.ItemNamePopup.line() + " | " + io.github.aeterna.latency.SwingClock.line() + " | " + io.github.aeterna.latency.DeathClock.line() + " | " + io.github.aeterna.CommandAmbiguities.line() + " | " + io.github.aeterna.latency.InstantBossBar.line() + " | " + io.github.aeterna.SkinInfoMemo.line() + " | " + io.github.aeterna.TextFilterMemo.line() + " | " + io.github.aeterna.SignTextMemo.line() + " | " + io.github.aeterna.EquipmentLayerMemo.line() + " | " + io.github.aeterna.latency.FrameNesting.line())
        guiHudWidth = guiHudLines.maxOf { mc.font.width(it) }
        return guiHudLines
    }

    private fun syncGuiWave() {
        val on = Aeterna.enabled
        Aeterna.guiItemCache = guiItemCacheSetting
        io.github.aeterna.gui.GuiWaveStats.itemModelInputs = guiItemModelInputs && on
        io.github.aeterna.gui.GuiWaveStats.itemCacheShadow = guiItemCacheSetting && guiItemShadow && on
        io.github.aeterna.gui.GuiWaveStats.tooltipContributors = guiTooltipContributors && on
        io.github.aeterna.gui.GuiWaveStats.slotPlanPerProvider = guiSlotPerProvider && on
        io.github.aeterna.gui.GuiWaveStats.slotPlanShadow = guiSlotShadow && on
        io.github.aeterna.gui.GuiWaveStats.slotHiddenTail = guiHiddenTail && on
        io.github.aeterna.gui.GuiWaveStats.atlasGlintReplay = guiGlintReplay && on
        io.github.aeterna.gui.GuiWaveStats.skipMenuBlur = guiSkipMenuBlur && on
        io.github.aeterna.gui.GuiWaveStats.obfuscatedAsciiOnly = guiAsciiObf && on
        io.github.aeterna.latency.InstantMenuCursor.enabled = guiInstantCursor && on
        if (!io.github.aeterna.latency.InstantMenuCursor.enabled) io.github.aeterna.latency.InstantMenuCursor.flushIfDeferred(false)
        io.github.aeterna.latency.MouseLateLatch.enabled = mouseLateLatch && Aeterna.enabled
        io.github.aeterna.latency.SameTickCamera.enabled = sameTickCamera && Aeterna.enabled
        io.github.aeterna.latency.FramePerspective.enabled = framePerspective && Aeterna.enabled
        io.github.aeterna.latency.ItemNamePopup.enabled = itemNamePopup && Aeterna.enabled
        io.github.aeterna.latency.SwingClock.enabled = swingClock && Aeterna.enabled
        io.github.aeterna.latency.DeathClock.enabled = deathClock && Aeterna.enabled
        io.github.aeterna.CommandAmbiguities.enabled = commandWalkOffThread && Aeterna.enabled
        io.github.aeterna.latency.InstantBossBar.enabled = instantBossBar && Aeterna.enabled
        io.github.aeterna.SkinInfoMemo.enabled = skinInfoMemo && Aeterna.enabled
        io.github.aeterna.TextFilterMemo.enabled = textFilterMemo && Aeterna.enabled
        io.github.aeterna.InvisibleFirst.enabled = invisibleFirst && Aeterna.enabled
        io.github.aeterna.SignTextMemo.enabled = signEmptyMemo && Aeterna.enabled
        io.github.aeterna.HandStackMemo.enabled = handStackMemo && Aeterna.enabled
        io.github.aeterna.AtlasSweepSkip.enabled = atlasSweepSkip && Aeterna.enabled
        io.github.aeterna.SkinLookupResolve.enabled = skinLookupResolve && Aeterna.enabled
        io.github.aeterna.culling.CullHeadMemo.enabled = cullHeadMemo && Aeterna.enabled
        io.github.aeterna.FirstPersonAvatar.enabled = firstPersonAvatar && Aeterna.enabled
        io.github.aeterna.FirstPersonAvatar.shadow = firstPersonAvatarShadow && firstPersonAvatar && Aeterna.enabled
        io.github.aeterna.EquipmentLayerMemo.enabled = equipmentLayerMemo && Aeterna.enabled
        if (!io.github.aeterna.latency.MouseLateLatch.enabled) io.github.aeterna.latency.MouseLateLatch.endPreview()
    }

    // Guessed engine numbers (io.github.aeterna.Tunables). Defaults = the values the code shipped with. Shown on the Entity States
    // HUD (visibility) and HUD Engine HUD (HUD/text/prof) and in /aeterna prof summaries ("tunables").
    private val diagnosticsDropdown by DropdownSetting("Diagnostics", desc = "Verification and debug switches (default off): shadow checks that prove a fast path matches vanilla, tripwires and trace logs. Not performance choices; most cost FPS while on.")
    private val firstPersonAvatarShadow by BooleanSetting("First Person Avatar Check", false, desc = "Debug: also runs the full read every frame and logs any of the 14 values that differ ([FPAVATAR][SHADOW], shadowMismatches in /aeterna prof). Costs FPS.").withDependency { diagnosticsDropdown }
    private val replayShadow by BooleanSetting("Replay Shadow", false, desc = "Debug: compares replayed entities with a vanilla submit every few frames; mismatches on the Entity States HUD.").withDependency { diagnosticsDropdown && reuseEntityStates && replayUnchanged }
    private val beListShadow by BooleanSetting("Block Entity Shadow", false, desc = "Also rebuilds every frame and counts sections whose cached list was stale (should stay 0). Debug.").withDependency { diagnosticsDropdown && beListCache }
    private val beLightShadow by BooleanSetting("Skull Light Shadow", false, desc = "Kept skulls follow light changes the frame they happen (light events). This also re-reads every kept skull's light each tick and counts changes the events missed (should stay 0; fixed when found). Debug.").withDependency { diagnosticsDropdown }
    private val waveEpochShadow by BooleanSetting("Epoch HUD Keys Check", false, desc = "Debug: also re-reads everything every frame and counts any difference (epochVanillaMismatch / epochWidgetMismatch in /aeterna prof).").withDependency { diagnosticsDropdown }
    private val guiItemShadow by BooleanSetting("GUI Item Cache Shadow", false, desc = "Also resolves every cached item the vanilla way and counts differences (should stay 0). Debug.").withDependency { diagnosticsDropdown && guiItemCacheSetting }
    private val guiSlotShadow by BooleanSetting("Slot Plan Shadow", false, desc = "Also re-plans every slot each frame and counts differences (should stay 0). Debug.").withDependency { diagnosticsDropdown }
    private val tSwingTrace by BooleanSetting("Swing Trace Log", false, desc = "Writes [SWING] lines to the log for every left click: press, attack, swing start and the drawn swing value on each frame until it rests. Diagnostic for first-person swing timing (logging only).").withDependency { diagnosticsDropdown }
    private val backendDevLogging by BooleanSetting("Backend Dev Logging", false, desc = "Hidden developer toggle: enables verbose Aeterna render-thread and backend engine info logs in latest.log.").hide()
    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed engine numbers (not measured). Defaults are the old built-in values; overlays show the live values.")
    private val tJump by NumberSetting("Camera Jump", Tunables.DEF_CAMERA_JUMP, 0.25..16.0, 0.25, desc = "Camera move in one frame that counts as a teleport (fresh wall rays). Guessed: shown on the overlay, tune from it.", unit = " blocks").withDependency { tuningDropdown }
    private val tGrace by NumberSetting("Load Grace", Tunables.DEF_LOAD_GRACE_TICKS, 0..200, 1, desc = "After a world load, Sodium's occlusion is ignored this long while chunks mesh. Guessed: shown on the overlay, tune from it.", unit = " ticks").withDependency { tuningDropdown }
    private val tRigidLight by NumberSetting("Retained Mob Light Recheck", Tunables.DEF_RIGID_LIGHT_RECHECK, 1..200, 1, desc = "GPU-kept mobs recheck their lighting this often. Guessed: shown on the overlay, tune from it.", unit = " ticks").withDependency { tuningDropdown }
    private val tHudDebugSnap by NumberSetting("Debug HUD Text Interval", Tunables.DEF_HUD_DEBUG_SNAPSHOT_TICKS, 1..200, 1, desc = "The 1 Hz debug HUDs (GUI Engine, HUD Engine, Driver Sync, Mob Smoothness, Item Name Tags, Entity Engine, Overlay Engine, Terrain Draw) rebuild their text every this many ticks. Guessed: shown on the HUD Engine HUD.", unit = " ticks").withDependency { tuningDropdown }
    private val tHudStatsSnap by NumberSetting("Stats HUD Text Interval", Tunables.DEF_HUD_STATS_SNAPSHOT_TICKS, 1..200, 1, desc = "The 2 Hz debug HUDs (Entity States, Culling, Chunk Build, Hook, Tick) rebuild their text every this many ticks. Guessed: shown on the HUD Engine HUD.", unit = " ticks").withDependency { tuningDropdown }
    private val tSkullCellBuilds by NumberSetting("Skull Cell Builds / Frame", Tunables.DEF_SKULL_CELL_BUILDS_PER_FRAME, 1..256, 1, desc = "Changed skull cells merged per frame. A changed skull is already hidden from its cell and drawn by the game, so this only paces the background merge (prof: blockEntityFilter.cellBudget.deferredBuilds). Guessed: shown on the Entity States HUD.").withDependency { tuningDropdown }
    private val tSkullCellUploadKb by NumberSetting("Skull Cell Upload KB / Frame", Tunables.DEF_SKULL_CELL_UPLOAD_KB_PER_FRAME, 64..65536, 64, desc = "Upload budget per frame for the background merge of changed skull cells. Guessed: shown on the Entity States HUD.", unit = " KB").withDependency { tuningDropdown }
    private val tGuiItemShared by NumberSetting("GUI Item Cache Size", Tunables.DEF_GUI_ITEM_SHARED_MAX, 16..8192, 16, desc = "Most distinct item looks kept ready for menus and HUDs; the least recently drawn go first. No test has filled it yet (largest 302, in the Hub). Guessed: shown on the HUD Engine HUD (prof: caches.guiItem.sharedPeak).").withDependency { tuningDropdown }
    private val tReplayShadow by NumberSetting("Replay Shadow Interval", Tunables.DEF_REPLAY_SHADOW_EVERY_FRAMES, 1..1200, 1, desc = "Replay Shadow compares each replayed entity once per this many frames. Guessed.", unit = " frames").withDependency { tuningDropdown }
    private val tRouteSample by NumberSetting("Replay Cost Sample Interval", Tunables.DEF_REPLAY_ROUTE_SAMPLE_EVERY, 1..1024, 1, desc = "Route Replay By Cost times entity costs on 1 of this many frames (nothing timed on the others). Guessed.", unit = " frames").withDependency { tuningDropdown }
    private val tRouteWindow by NumberSetting("Replay Cost Window", Tunables.DEF_REPLAY_ROUTE_WINDOW, 1..1024, 1, desc = "Route Replay By Cost averages each cost over this many timed frames. Guessed.", unit = " samples").withDependency { tuningDropdown }
    private val tRouteProbeEvery by NumberSetting("Replay Probe Interval", Tunables.DEF_REPLAY_ROUTE_PROBE_EVERY, 16..65536, 16, desc = "An entity kind drawn the normal way is checked again for a few frames once per this many frames, to notice when replaying would pay. Guessed.", unit = " frames").withDependency { tuningDropdown }
    private val tRouteProbeFrames by NumberSetting("Replay Probe Length", Tunables.DEF_REPLAY_ROUTE_PROBE_FRAMES, 3..256, 1, desc = "Frames each probe lasts (the first 2 fill the check and are not timed). Guessed.", unit = " frames").withDependency { tuningDropdown }
    private val tMobShare by NumberSetting("Server Rate Min Share", Tunables.DEF_MOB_INTERVAL_MIN_SHARE * 100.0, 1.0..100.0, 1.0, desc = "Server Rate: a gap counts as a mob type's update rate when this share of its recorded updates had it. Guessed.", unit = "%").withDependency { tuningDropdown }
    private val tMobSamples by NumberSetting("Server Rate Min Samples", Tunables.DEF_MOB_INTERVAL_MIN_SAMPLES, 1..100000, 1, desc = "Server Rate: mob types with fewer recorded updates stay vanilla. Guessed.").withDependency { tuningDropdown }
    private val tMobEpsilon by NumberSetting("Mob Target Arrival Epsilon", Tunables.DEF_MOB_INTERP_EPSILON, 0.01..0.50, 0.01, desc = "Distance threshold (blocks) used by Mob Smoothness telemetry to measure packet-to-drawn arrival latency. Guessed.", unit = " blocks").withDependency { tuningDropdown }
    private val tServerBlockCap by NumberSetting("Server Block Cap / Frame", Tunables.DEF_SERVER_BLOCK_CAP_PER_FRAME, 8..512, 8, desc = "Max server-changed chunk sections pushed onto the reserved non-blocking build lane per frame. Guessed: keeps bulk floor drops smooth while normal doors/secrets submit immediately.", unit = " sections").withDependency { tuningDropdown }
    private val tHudDesignW by NumberSetting("HUD Default Layout Width", Tunables.DEF_HUD_DESIGN_W, 240..3840, 10, desc = "The screen width (GUI pixels) module HUD default positions were laid out for; HUDs you never moved are placed in proportion to it. Inferred from the defaults (all fit 960x540): shown in the HUD editor, tune from it.", unit = " px").withDependency { tuningDropdown }
    private val tHudDesignH by NumberSetting("HUD Default Layout Height", Tunables.DEF_HUD_DESIGN_H, 135..2160, 10, desc = "The screen height (GUI pixels) module HUD default positions were laid out for. Inferred: shown in the HUD editor, tune from it.", unit = " px").withDependency { tuningDropdown }
    private val tHudDefaultGap by NumberSetting("HUD Default Stack Gap", Tunables.DEF_HUD_DEFAULT_GAP, 0..20, 1, desc = "Space between HUDs you never moved that share a default spot (they are stacked instead of overlapping). Guessed: shown in the HUD editor, tune from it.", unit = " px").withDependency { tuningDropdown }
    private val tHudBlitTile by NumberSetting("HUD Blit Tile Size", Tunables.DEF_HUD_BLIT_TILE_PX, 4..256, 4, desc = "Saved HUD pictures are drawn back only over the squares (this many pixels wide) that hold something. Smaller = less empty screen drawn but more pieces. Guessed: shown on the HUD Engine HUD, tune from it.", unit = " px").withDependency { tuningDropdown }
    private val tHudChurn by NumberSetting("Busy HUD Part Limit", Tunables.DEF_HUD_COMPOSITE_CHURN_LIMIT, 1..60, 1, desc = "HUD parts that change this many times a second or more are drawn on their own instead of being merged into one picture. Guessed: shown on the HUD Engine HUD, tune from it.", unit = "/s").withDependency { tuningDropdown }
    private val tHudLayers by NumberSetting("Direct HUD Blit Layers", Tunables.DEF_HUD_DIRECT_BLIT_MAX_LAYERS, 0..8, 1, desc = "Up to this many HUD layers are drawn directly; more are merged into one picture first. Guessed: shown on the overlay, tune from it.").withDependency { tuningDropdown }
    private val tTextTtl by NumberSetting("Text Cache Idle", Tunables.DEF_TEXT_IDLE_TTL_MS.toInt(), 100..60000, 100, desc = "Unused text layouts are dropped after this long. Guessed: shown on the overlay, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tTextPressureTtl by NumberSetting("Text Cache Idle Full", Tunables.DEF_TEXT_PRESSURE_TTL_MS.toInt(), 50..60000, 50, desc = "Same, once the cache holds more than the cap. Guessed: shown on the overlay, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tTextCap by NumberSetting("Text Cache Cap", Tunables.DEF_TEXT_MAX_SLOTS, 256..65536, 256, desc = "Text layouts kept before the shorter idle time applies. Guessed: shown on the overlay, tune from it.").withDependency { tuningDropdown }
    private val tHudSlow by NumberSetting("Slow HUD Rebuild Log", Tunables.DEF_HUD_SLOW_REBUILD_MS, 0.5..50.0, 0.5, desc = "EngineerClient HUD redraws slower than this are logged with the slowest widget. Guessed: shown on the HUD Engine HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tHudRejoin by NumberSetting("Busy HUD Part Rejoin", Tunables.DEF_HUD_COMPOSITE_CHURN_REJOIN, 0..60, 1, desc = "A busy HUD part rejoins the merged picture once it changes this many times a second or fewer. Guessed: shown on the HUD Engine HUD, tune from it.", unit = "/s").withDependency { tuningDropdown }
    private val tHudCountFps by NumberSetting("Split Redraw Rate", (1_000_000_000L / Tunables.DEF_HUD_COUNT_FRAME_NS).toInt(), 10..1000, 10, desc = "How often a running timer (splits, lag warning, kicked timer, ...) redraws while it counts. 60 = owner rule. Ignored with HUD Engine > Uncapped Timers on. Shown on the HUD Engine HUD.", unit = " fps").withDependency { tuningDropdown }
    private val tHudVolWindow by NumberSetting("HUD Moving Window", Tunables.DEF_HUD_VOLATILE_WINDOW_TICKS, 2..400, 1, desc = "EngineerClient HUDs changing at least this often count as moving and leave the still layer. Guessed: shown on the HUD Engine HUD, tune from it.", unit = " ticks").withDependency { tuningDropdown }
    private val tHudSlowCad by NumberSetting("HUD Slow Cadence", Tunables.DEF_HUD_SLOW_CADENCE_TICKS, 1..100, 1, desc = "Moving EngineerClient HUDs changing less often than this go to the slow layer. Guessed: shown on the HUD Engine HUD, tune from it.", unit = " ticks").withDependency { tuningDropdown }
    private val tZoomTau by NumberSetting("Zoom Ease Time", Tunables.DEF_ZOOM_EASE_TIME_CONST_S * 1000.0, 1.0..1000.0, 1.0, desc = "Zoom eases toward its target with this time constant. Guessed: shown on the Hook Engine HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tZoomSnap by NumberSetting("Zoom Snap Gap", Tunables.DEF_ZOOM_SNAP_GAP_S * 1000.0, 10.0..5000.0, 10.0, desc = "A frame gap longer than this (a hitch) makes the zoom jump to its target instead of easing. Guessed: shown on the Hook Engine HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tZoomEps by NumberSetting("Zoom Settle Precision", Tunables.DEF_ZOOM_CONVERGE_EPS * 1000.0, 0.01..100.0, 0.01, desc = "Zoom counts as settled (stops easing) within this many thousandths of its target. Guessed: shown on the Hook Engine HUD, tune from it.", unit = "/1000").withDependency { tuningDropdown }
    private val tZoomStep by NumberSetting("Zoom Scroll Step", Tunables.DEF_ZOOM_SCROLL_STEP, 1.01..4.0, 0.01, desc = "Each scroll step zooms in by this factor (out by its inverse). Guessed: shown on the Hook Engine HUD, tune from it.", unit = "x").withDependency { tuningDropdown }
    private val tZoomMax by NumberSetting("Zoom Scroll Max", Tunables.DEF_ZOOM_SCROLL_MAX, 1.0..500.0, 1.0, desc = "Scrolling can zoom at most this far. Guessed: shown on the Hook Engine HUD, tune from it.", unit = "x").withDependency { tuningDropdown }
    private val tPovPoolKv by NumberSetting("POV Pool Size", Tunables.DEF_POV_POOL_VERTICES / 1024, 64..16384, 64, desc = "POV Previews room geometry buffers hold this many thousand vertices each (applies to new buffers). Guessed: shown on the Hook Engine HUD, tune from it.", unit = "K vertices").withDependency { tuningDropdown }
    private val tPovPools by NumberSetting("POV Max Pools", Tunables.DEF_POV_MAX_POOLS, 1..64, 1, desc = "At most this many POV geometry buffers (memory cap = pools x size). Guessed: shown on the Hook Engine HUD, tune from it.").withDependency { tuningDropdown }
    private val tPovIdle by NumberSetting("POV Piece Idle", Tunables.DEF_POV_IDLE_MS.toInt(), 1000..600000, 1000, desc = "Room geometry nobody looked at for this long is freed. Guessed: shown on the Hook Engine HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tPovCrowded by NumberSetting("POV Piece Idle Full", Tunables.DEF_POV_CROWDED_IDLE_MS.toInt(), 100..600000, 100, desc = "Same, once every buffer is full and new geometry needs space. Guessed: shown on the Hook Engine HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tPovSweep by NumberSetting("POV Idle Sweep", Tunables.DEF_POV_IDLE_SWEEP_MS.toInt(), 100..60000, 100, desc = "How often idle POV geometry is looked for. Guessed: shown on the Hook Engine HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tPovInFlight by NumberSetting("POV Decodes In Flight", Tunables.DEF_POV_DECODES_IN_FLIGHT, 1..1024, 1, desc = "Room pieces being decoded at once. Guessed: shown on the Hook Engine HUD, tune from it.").withDependency { tuningDropdown }
    private val tPovWorkers by NumberSetting("POV Decode Threads", Tunables.DEF_POV_DECODE_WORKERS, 1..16, 1, desc = "Background threads decoding room pieces. Guessed: shown on the Hook Engine HUD, tune from it.").withDependency { tuningDropdown }
    private val tPovAdj by NumberSetting("POV Room Adjacency Cap", Tunables.DEF_POV_ROOM_ADJACENCY_CAP, 64..65536, 64, desc = "Rooms remembered for packing their pieces next to each other (cleared past this). Guessed: shown on the Hook Engine HUD, tune from it.").withDependency { tuningDropdown }
    private val tProfNames by NumberSetting("Prof Name Cap", Tunables.DEF_PROF_NAME_CAP, 16..4096, 16, desc = "Distinct HUD widget names / buffer labels a profile keeps (the rest are counted as dropped). Guessed: shown on the overlay, tune from it.").withDependency { tuningDropdown }
    private val tAbBlock by NumberSetting("A/B Block", Tunables.DEF_AB_BLOCK_MS, 100..10000, 50, desc = "/aeterna prof auto: each random on/off assignment of the performance toggles runs this long. Guessed: shown on the A/B Run HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tAbSettle by NumberSetting("A/B Settle", Tunables.DEF_AB_SETTLE_MS, 50..5000, 10, desc = "/aeterna prof auto: frames this soon after a switch are not counted (at least one 50 ms tick, so every module has applied the switch). Guessed: shown on the A/B Run HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tAbSeconds by NumberSetting("A/B Run Length", Tunables.DEF_AB_SECONDS, 30..3600, 30, desc = "/aeterna prof auto with no length runs this long. Guessed: shown on the A/B Run HUD, tune from it.", unit = " s").withDependency { tuningDropdown }
    private val tAbMax by NumberSetting("A/B Max Run", Tunables.DEF_AB_MAX_SECONDS, 60..3600, 30, desc = "Longest /aeterna prof auto accepted. Guessed: shown on the A/B Run HUD, tune from it.", unit = " s").withDependency { tuningDropdown }
    private val tAbSlowHold by NumberSetting("A/B Slow Hold", Tunables.DEF_AB_SLOW_HOLD_MS, 500..60000, 250, desc = "/aeterna prof auto: toggles with a slow switch-over (HUD Caching, Room PVS, retained items...) get a new random state only this often. Shorter = more independent samples of them but more time lost settling. Guessed: shown on the A/B Run HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tProfJfr by BooleanSetting("Prof JFR", Tunables.DEF_PROF_JFR, desc = "/aeterna prof also records Java Flight Recorder data (CPU, allocation, locks, GC, native code, safepoints) into .jfr files. Off = lighter profiling, for the cleanest FPS baseline.").withDependency { tuningDropdown }
    private val tProfJfrNative by NumberSetting("Prof JFR Native Sample", Tunables.DEF_PROF_JFR_NATIVE_MS, 1..1000, 1, desc = "/aeterna prof: how often threads running native code (graphics driver, SDL) are sampled. Guessed: shown on the Profiler HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tProfJfrSafepoint by NumberSetting("Prof JFR Safepoint Min", Tunables.DEF_PROF_JFR_SAFEPOINT_MS, 0..100, 1, desc = "/aeterna prof: JVM safepoints that take less than this to reach are not recorded. Guessed: shown on the Profiler HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tProfJfrThreads by NumberSetting("Prof JFR Thread Stats", Tunables.DEF_PROF_JFR_THREAD_STATS_MS, 100..10000, 100, desc = "/aeterna prof: how often every thread's allocation total is recorded. Guessed: shown on the Profiler HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tProfJfrExec by NumberSetting("Prof JFR CPU Sample", Tunables.DEF_PROF_JFR_EXECUTION_MS, 1..100, 1, desc = "/aeterna prof: how often each thread's Java code is sampled (CPU per method). Guessed: shown on the Profiler HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tProfJfrAlloc by NumberSetting("Prof JFR Alloc Samples", Tunables.DEF_PROF_JFR_ALLOC_PER_SEC, 10..20000, 10, desc = "/aeterna prof: most allocation samples recorded per second (allocation per call site). Guessed: shown on the Profiler HUD, tune from it.", unit = "/s").withDependency { tuningDropdown }
    private val tProfJfrLock by NumberSetting("Prof JFR Lock Min", Tunables.DEF_PROF_JFR_LOCK_MS, 0..100, 1, desc = "/aeterna prof: lock waits shorter than this are not recorded. Guessed: shown on the Profiler HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tProfJfrPark by NumberSetting("Prof JFR Park Min", Tunables.DEF_PROF_JFR_PARK_MS, 0..100, 1, desc = "/aeterna prof: thread parks (waits on queues and futures) shorter than this are not recorded. Guessed: shown on the Profiler HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tProfJfrCompile by NumberSetting("Prof JFR Compile Min", Tunables.DEF_PROF_JFR_COMPILE_MS, 0..1000, 1, desc = "/aeterna prof: JIT compiles shorter than this are not recorded. Guessed: shown on the Profiler HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tProfJfrVmOp by NumberSetting("Prof JFR VM Op Min", Tunables.DEF_PROF_JFR_VM_OP_MS, 0..100, 1, desc = "/aeterna prof: JVM operations (GC phases, deoptimization, thread dumps) shorter than this are not recorded. Guessed: shown on the Profiler HUD, tune from it.", unit = " ms").withDependency { tuningDropdown }
    private val tProfFrameWatch by BooleanSetting("Prof Spike Stacks", true, desc = "/aeterna prof (not A/B runs) also runs the frame watch: stacks sampled inside slow frames, finer than the JFR's ~2 ms samples. Its stack walks briefly pause the game inside slow frames.").withDependency { tuningDropdown }
    private val tGhostDwellBlocks by NumberSetting("Ghost Mob Dwell Distance", Tunables.DEF_GHOST_DWELL_BLOCKS, 2.0..48.0, 1.0, desc = "Visibility > Hide Ghost Mobs: a never-activated, silent mob is hidden once you have stayed this close for the dwell ticks. Chosen from 2,516 runs (10 = 0 false hides). Shown on the Mob Smoothness HUD.", unit = " blocks").withDependency { tuningDropdown }
    private val tGhostDwellTicks by NumberSetting("Ghost Mob Dwell Ticks", Tunables.DEF_GHOST_DWELL_TICKS, 10..1200, 10, desc = "Hide Ghost Mobs: consecutive ticks within the dwell distance before hiding. Chosen from 2,516 runs (100 = 0 false hides; 40 had 3). Shown on the Mob Smoothness HUD.", unit = " ticks").withDependency { tuningDropdown }
    private val tFwLookAfterUs by NumberSetting("Frame Watch Look After", Tunables.DEF_FW_LOOK_AFTER_US, 100..20000, 100, desc = "Frame watch starts sampling a frame once it is this old. Guessed: shown on the Profiler HUD, tune from it.", unit = " us").withDependency { tuningDropdown }
    private val tFwSlowUs by NumberSetting("Frame Watch Slow Frame", Tunables.DEF_FW_SLOW_US, 500..50000, 100, desc = "A frame at least this long is written with its sampled stacks and phases. Guessed: shown on the Profiler HUD, tune from it.", unit = " us").withDependency { tuningDropdown }
    private val tFwFrameRing by NumberSetting("Frame Watch Ring", Tunables.DEF_FW_FRAME_RING, 1024..262144, 1024, desc = "How many finished frames the frame watch buffers between its wakes (rounded down to a power of two, applied at the next start). Guessed: an overflow is written to the frames file.", unit = " frames").withDependency { tuningDropdown }
    private val tFwPollUs by NumberSetting("Frame Watch Poll", Tunables.DEF_FW_POLL_US, 50..5000, 50, desc = "How often the frame watch samples a slow frame's stack. Guessed: shown on the Profiler HUD, tune from it.", unit = " us").withDependency { tuningDropdown }
    private val tProfJfrTop by NumberSetting("Prof JFR Top Entries", Tunables.DEF_PROF_JFR_TOP, 5..500, 5, desc = "/aeterna prof: entries kept in each ranked list of the .jfr summary (hottest methods, allocation sites, locks...). Guessed: shown on the Profiler HUD, tune from it.").withDependency { tuningDropdown }
    private val tProfGpuPairs by NumberSetting("Prof GPU Pass Slots", Tunables.DEF_PROF_GPU_MAX_PAIRS, 1..256, 1, desc = "/aeterna prof: GPU passes timed per frame; passes past it are counted (gpuRing.pairsDropped) instead of timed. Applies at the next prof start. Guessed: shown on the Profiler HUD, raise it if passes are dropped.").withDependency { tuningDropdown }
    private val tProfTlCal by NumberSetting("Prof Timeline Calibration", Tunables.DEF_PROF_TIMELINE_CAL_MS, 100..10000, 100, desc = "GPU timeline probe (/aeterna prof): how often the GPU and CPU clocks are re-matched. Guessed: gpuTimeline.calibration in the dump shows the precision.", unit = " ms").withDependency { tuningDropdown }
    private val tProfTlBase by NumberSetting("Prof Timeline Baseline", Tunables.DEF_PROF_TIMELINE_BASELINE_MS, 100..60000, 100, desc = "GPU timeline probe: the clock rate is used only once measured over at least this long (longer = more exact, later start). Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tProfJfrDepth by NumberSetting("Prof JFR Stack Depth", Tunables.DEF_PROF_JFR_STACK_DEPTH, 1..12, 1, desc = "/aeterna prof: how many of our own stack frames name a call site in the .jfr summary. More = finer sites, fewer merged. Guessed: shown on the Profiler HUD, tune from it.").withDependency { tuningDropdown }
    private val tAbSlowSettle by NumberSetting("A/B Slow Settle", Tunables.DEF_AB_SLOW_SETTLE_MS, 100..30000, 50, desc = "/aeterna prof auto: after a slow toggle changes, frames are not counted until this has passed (covers Chunk Culling's once-a-second settings sync and the rebuild a switch triggers). Guessed: shown on the A/B Run HUD, tune from it (blocks carry the time since the last slow switch).", unit = " ms").withDependency { tuningDropdown }
    private val tAbScreenT by NumberSetting("A/B Screen Threshold", Tunables.DEF_AB_SCREEN_T, 1.0..10.0, 0.5, desc = "/aeterna prof auto screen: a round-1 group whose frame-time |t| reaches this is split into its single toggles in round 2. Lower = more groups split (more false alarms). Guessed: shown on the A/B Run HUD.").withDependency { tuningDropdown }
    private val tAbScreenSeconds by NumberSetting("A/B Screen Run Length", Tunables.DEF_AB_SCREEN_SECONDS, 60..3600, 30, desc = "/aeterna prof auto screen and /aeterna prof auto entities run this long (A/B Max Run still caps it). Guessed: shown on the A/B Run HUD.", unit = " s").withDependency { tuningDropdown }
    private val entityStateRecheck by NumberSetting("Appearance Recheck", 5, 1..200, 1, desc = "Only with Entity Engine > Pose-Only Refresh off: how often lighting and team name formatting are re-read. Guessed.", unit = " ticks").withDependency { tuningDropdown }
    private val tNettyPriority by NumberSetting("Network Thread Priority", Tunables.DEF_NETTY_THREAD_PRIORITY, 5..10, 1, desc = "Java priority for High Priority Network Thread (5 normal, 10 max). Guessed.").withDependency { tuningDropdown }

    private val abRunHud by HUD(
        "A/B Run HUD",
        "Debug: progress of /aeterna prof auto (time, blocks, context, toggles) and its guessed timing numbers. Blank when no run is active.",
        true,
        10,
        260,
        1f,
    ) { example ->
        if (!example && !AbHarness.running) return@HUD 0 to 0
        val l1 = if (example) "A/B run 120/300s | blocks 150 kept 4 dropped 60 settling 0 unfocused | seg 24 | ctx DC" else AbHarness.hudLine1()
        val l2 = if (example) "toggles 86 (11 slow, 0 unclassified) | ${Tunables.describeAb()}" else AbHarness.hudLine2()
        text(l1, 0, 0, Colors.WHITE, shadow = true)
        text(l2, 0, mc.font.lineHeight, Colors.WHITE, shadow = true)
        maxOf(mc.font.width(l1), mc.font.width(l2)) to mc.font.lineHeight * 2
    }.withStateHash {
        if (!AbHarness.running) 0L else {
            var h = EngineerHudCache.mixLong(0L, AbHarness.hudSecond(EngineerHudCache.nanoTime()))
            h = EngineerHudCache.mix(h, AbHarness.blocksKept)
            h = EngineerHudCache.mix(h, AbHarness.blocksDropped)
            h = EngineerHudCache.mix(h, AbHarness.blocksUnfocused)
            h = EngineerHudCache.mix(h, AbHarness.blocksSettling)
            h = EngineerHudCache.mix(h, AbHarness.segment)
            h = EngineerHudCache.mix(h, AbHarness.currentCtx)
            h = EngineerHudCache.mix(h, AbHarness.factorCount)
            h = EngineerHudCache.mix(h, AbHarness.slowCount)
            h = EngineerHudCache.mix(h, AbHarness.unclassifiedCount)
            h = EngineerHudCache.mix(h, Tunables.abBlockMs)
            h = EngineerHudCache.mix(h, Tunables.abSettleMs)
            h = EngineerHudCache.mix(h, Tunables.abSeconds)
            h = EngineerHudCache.mix(h, Tunables.abMaxSeconds)
            h = EngineerHudCache.mix(h, Tunables.abSlowHoldMs)
            h = EngineerHudCache.mix(h, Tunables.abSlowSettleMs)
            (h shl 1) or 1L
        }
    }

    private val profHud by HUD(
        "Profiler HUD",
        "Debug: /aeterna prof session status, the profiler's guessed sampling numbers and the packet latency legs (queue wait, tick phase). Blank when no session runs.",
        true,
        10,
        285,
        1f,
    ) { example ->
        if (!example && !AeternaProfiler.isActive()) return@HUD 0 to 0
        val l1 = if (example) "prof 42s | 61234 frames | 42 windows (0 dropped)" else AeternaProfiler.hudLine()
        val l2 = "Tun " + Tunables.describeProf() + " | " + Tunables.describeFrameWatch()
        val l3 = "Tun " + Tunables.describeProfSampling()
        val l4 = if (example) "Lat queue p50<=512us p99<=4096us max 6.8ms | tick phase avg 24.6ms p90<=45ms late 3 (n 840)" else io.github.aeterna.prof.NetLatency.hudLine()
        text(l1, 0, 0, Colors.WHITE, shadow = true)
        text(l2, 0, mc.font.lineHeight, Colors.WHITE, shadow = true)
        text(l3, 0, mc.font.lineHeight * 2, Colors.WHITE, shadow = true)
        text(l4, 0, mc.font.lineHeight * 3, Colors.WHITE, shadow = true)
        maxOf(maxOf(mc.font.width(l1), mc.font.width(l2)), maxOf(mc.font.width(l3), mc.font.width(l4))) to mc.font.lineHeight * 4
    }.withStateHash {
        // the Tun lines need no terms: a setting change bumps HudVersions.settings, which every layer key carries
        if (!AeternaProfiler.isActive()) 0L else (EngineerHudCache.mixLong(0L, AeternaProfiler.hudSecond(EngineerHudCache.nanoTime())) shl 1) or 1L
    }

    private var syncingFromEngine = false

    // HUD wave C debug overlay: per-second rates of every event-driven path, 1 Hz snapshot
    private val hudWaveSnap = com.engineerclient.hud.SnapshotLines("HUD Engine HUD", { Tunables.hudDebugSnapshotTicks }) {
        waveHudLines()
        listOf(waveHudLine1, waveHudLine2, waveHudLine3, waveHudLine4, waveHudLine5, waveHudLine6, waveHudLine7)
    }
    private var waveHudLine1 = ""
    private var waveHudLine2 = ""
    private var waveHudLine3 = ""
    private var waveHudLine4 = ""
    private var waveHudLine5 = ""
    private var waveHudLine6 = ""
    private var waveHudLine7 = ""
    private var waveHudWidth = 0

    private val hudWaveHud by HUD(
        "HUD Engine HUD",
        "Debug: HUD layer rebuilds by cause, tab list, overlay marks, slot plans, tooltip cache, item atlas batching and GUI buffer pool, per second.",
        true,
        10,
        150,
        1f,
    ) { example ->
        if (example) {
            val l = "HUD/s rb hot 3 (hearts2 items1) tp 0 skip 60 | eng 0/0/5 sp 1 comp 4 | tab 0 | ovl 0/20"
            text(l, 0, 0, Colors.WHITE, shadow = true)
            return@HUD mc.font.width(l) to mc.font.lineHeight * 7
        }
        text(waveHudLine1, 0, 0, Colors.WHITE, shadow = true)
        text(waveHudLine2, 0, mc.font.lineHeight, Colors.WHITE, shadow = true)
        text(waveHudLine3, 0, mc.font.lineHeight * 2, Colors.WHITE, shadow = true)
        text(waveHudLine4, 0, mc.font.lineHeight * 3, Colors.WHITE, shadow = true)
        text(waveHudLine5, 0, mc.font.lineHeight * 4, Colors.WHITE, shadow = true)
        text(waveHudLine6, 0, mc.font.lineHeight * 5, Colors.WHITE, shadow = true)
        text(waveHudLine7, 0, mc.font.lineHeight * 6, Colors.WHITE, shadow = true)
        waveHudWidth to mc.font.lineHeight * 7
    }.withStateHash {
        hudWaveSnap.key(Aeterna.enabled)
    }

    private fun waveHudLines() {
        HudWaveStats.rollWindow(System.nanoTime())
        val r = HudWaveStats.WIN_RATE
        val c = HudWaveStats.C
        waveHudLine1 = String.format(
            Locale.ROOT,
            "HUD/s rb hot %d (%s) tp %d skip %d | eng %d/%d/%d sp %d (%s) comp %d | tab %d (%d f, blink<=%dt) | ovl %d/%d | crossh %s",
            r[HudWaveStats.REBUILD_HOTBAR], HudWaveStats.topCauses(0, 3), r[HudWaveStats.REBUILD_THIRD_PARTY], r[HudWaveStats.THIRD_PARTY_SKIPS],
            r[HudWaveStats.REBUILD_ENG_STATIC], r[HudWaveStats.REBUILD_ENG_SLOW], r[HudWaveStats.REBUILD_ENG_FAST], r[HudWaveStats.REBUILD_STATIC], HudWaveStats.topCauses(1, 2),
            r[HudWaveStats.REBUILD_COMPOSITE], r[HudWaveStats.TAB_REBUILDS], r[HudWaveStats.TAB_FRAMES],
            io.github.aeterna.gui.RetainedHudCache.TAB_HEARTS_ANIM_TICKS,
            r[HudWaveStats.OVERLAY_DIRTY_MARKS], r[HudWaveStats.OVERLAY_RECOMPUTES],
            if (Aeterna.solidCrosshair) "solid" else "vanilla",
        )
        waveHudLine2 = String.format(
            Locale.ROOT,
            "Slots/s plan %d rec %d draws %d compat %d | tip %s (%d anim) | atlas %d items %d passes (direct %d, presized %d, min %d slots)",
            r[HudWaveStats.SLOT_PLAN_REBUILDS], r[HudWaveStats.SLOT_ENTRY_RECOMPUTES], r[HudWaveStats.SLOT_PLANNED_DRAWS], r[HudWaveStats.SLOT_COMPAT_POSTS],
            pctText(HudWaveStats.pct(r[HudWaveStats.TOOLTIP_HITS], r[HudWaveStats.TOOLTIP_MISSES])), r[HudWaveStats.TOOLTIP_ANIMATED],
            r[HudWaveStats.ATLAS_BATCHED_ITEMS], r[HudWaveStats.ATLAS_BATCH_PASSES], r[HudWaveStats.ATLAS_DIRECT_DRAWS],
            c[HudWaveStats.ATLAS_PRESIZED], io.github.aeterna.gui.GuiAtlasBatch.MIN_ATLAS_SLOTS,
        )
        waveHudLine3 = String.format(
            Locale.ROOT,
            "Pool %s %s/%d pk %s/%d miss %d | strata-%d blit %d/%d | cam fast %d full %d vig %d/%d off %d | pov hide %d | unversioned %d resend %d",
            if (StagedBufferWarmPool.peakMode()) "peak" else "ttl10s",
            HudWaveStats.fmtBytes(StagedBufferWarmPool.retainedBytes), StagedBufferWarmPool.retainedBuffers,
            HudWaveStats.fmtBytes(StagedBufferWarmPool.peakRetainedBytes), StagedBufferWarmPool.peakRetainedBuffers,
            StagedBufferWarmPool.warmMisses,
            r[HudWaveStats.STRATA_SKIPPED], r[HudWaveStats.BLIT_STATE_REUSES], r[HudWaveStats.BLIT_STATE_REBUILDS],
            r[HudWaveStats.CAMERA_FAST_FRAMES], r[HudWaveStats.CAMERA_FULL_FRAMES],
            r[HudWaveStats.VIGNETTE_REPLAYS], r[HudWaveStats.VIGNETTE_RECOMPUTES], r[HudWaveStats.VIGNETTE_SUPPRESSED],
            r[HudWaveStats.POV_HIDDEN_FRAMES], c[HudWaveStats.HOTBAR_UNVERSIONED], c[HudWaveStats.HOTBAR_IDENTICAL_RESENDS],
        )
        waveHudLine4 = "Tun " + Tunables.describeHud() + " | text slots " + io.github.aeterna.TextLayoutCache.slotCount() +
            " miss first " + io.github.aeterna.TextLayoutCache.missFirstLayout + " pos " + io.github.aeterna.TextLayoutCache.missOtherPosition +
            " expired " + io.github.aeterna.TextLayoutCache.expiredResets + " | debug text " + r[HudWaveStats.SNAPSHOT_BUILDS] + "/s chg " +
            r[HudWaveStats.SNAPSHOT_CHANGES] + "/s " + r[HudWaveStats.SNAPSHOT_BUILD_NS] / 1000L + "us/s"
        val vol = io.github.aeterna.gui.GuiContentHasher.VOL_ELEMENTS
        waveHudLine5 = String.format(
            Locale.ROOT,
            "Hash/s cmp %d same %d empty %d chg %d vol %d | comp skip %d split %d | probe %d (%d el) | depth %d alloc %d freed %d | vol tot obf %d anim %d pip %d id %d tex %d",
            r[HudWaveStats.CONTENT_COMPARED], r[HudWaveStats.CONTENT_UNCHANGED], r[HudWaveStats.CONTENT_EMPTY_SKIPS], r[HudWaveStats.CONTENT_CHANGED],
            r[HudWaveStats.CONTENT_VOLATILE], r[HudWaveStats.COMPOSITE_SKIPS], r[HudWaveStats.COMPOSITE_SPLIT_FRAMES],
            r[HudWaveStats.ATTACH_PROBES], r[HudWaveStats.ATTACH_PROBE_ELEMENTS],
            r[HudWaveStats.DEPTH_TARGET_FLUSHES], c[HudWaveStats.TARGET_ALLOCS], c[HudWaveStats.TARGETS_FREED],
            vol[io.github.aeterna.gui.GuiContentHasher.VOL_OBFUSCATED], vol[io.github.aeterna.gui.GuiContentHasher.VOL_ANIMATED_ITEM],
            vol[io.github.aeterna.gui.GuiContentHasher.VOL_PICTURE_IN_PICTURE], vol[io.github.aeterna.gui.GuiContentHasher.VOL_IDENTITY_HASH],
            vol[io.github.aeterna.gui.GuiContentHasher.VOL_UNVERSIONED_TEXTURE],
        )
        waveHudLine6 = io.github.aeterna.gui.RetainedHudCache.vramLine()
        waveHudLine7 = io.github.aeterna.gui.RetainedHudCache.churnLine() + " | " + io.github.aeterna.gui.GuiTileMask.describe() + " | " + io.github.aeterna.gui.HudUnitRegions.line()
        waveHudWidth = maxOf(
            maxOf(mc.font.width(waveHudLine1), mc.font.width(waveHudLine2), mc.font.width(waveHudLine3), mc.font.width(waveHudLine4)),
            maxOf(mc.font.width(waveHudLine5), mc.font.width(waveHudLine6), mc.font.width(waveHudLine7)),
        )
    }

    // Debug overlay for live entity states + appearance cache, 2 Hz snapshot (same cadence as Culling HUD).
    private val entitySnap = com.engineerclient.hud.SnapshotLines("Entity States HUD", { Tunables.hudStatsSnapshotTicks }) {
        entityStatesLine()
        listOf(entityHudLine, entityHudTunLine, entityHudBeLine, entityHudReplayLine)
    }
    private var entityHudLine = ""
    private var entityHudWidth = 0
    private var entityHudTunLine = "Tun " + Tunables.describeVisibility()
    private var entityHudBeLine = ""
    private var entityHudReplayLine = ""
    private val beFrom = LongArray(8)
    private val beNow = LongArray(8)

    private val entityStatesHud by HUD(
        "Entity States HUD",
        "Debug: live entity state refreshes per frame, their cost, appearance cache hit rates and fallbacks, and the replay gate (states equal to last frame's, what changed, shadow mismatches).",
        true,
        10,
        135,
        1f,
    ) { example ->
        val line = if (example) "Ent: 6.0/f 2.1us 0B max 9us | eq 100% item 97% (dyn 4) light 95% name 99% | fb 2 | recheck 5t" else entityHudLine
        if (line.isEmpty()) return@HUD 0 to 0
        text(line, 0, 0, Colors.WHITE, shadow = true)
        text(entityHudTunLine, 0, mc.font.lineHeight, Colors.WHITE, shadow = true)
        text(entityHudBeLine, 0, mc.font.lineHeight * 2, Colors.WHITE, shadow = true)
        text(entityHudReplayLine, 0, mc.font.lineHeight * 3, Colors.WHITE, shadow = true)
        (if (example) maxOf(mc.font.width(line), mc.font.width(entityHudTunLine)) else entityHudWidth) to mc.font.lineHeight * 4
    }.withStateHash {
        // tunables + block entity lines are shown whenever the engine is on
        entitySnap.key(Aeterna.enabled)
    }

    private fun pctText(p: Int) = if (p < 0) "-" else "$p%"

    // Mob Smoothness overlay: mode, the measured per-type steps (ms) and how many handlers were retargeted. 1 Hz.
    @Volatile private var mobHudOn = false
    private val mobSnap = com.engineerclient.hud.SnapshotLines("Mob Smoothness HUD", { Tunables.hudDebugSnapshotTicks }) { mobSmoothLines() }
    private var mobHudLines: List<String> = emptyList()
    private var mobHudWidth = 0

    private val mobSmoothHud by HUD(
        "Mob Smoothness HUD",
        "Debug: Mob Smoothness mode and the glide length each mob type gets (vanilla > now).",
        true,
        10,
        460,
        1f,
    ) { example ->
        val lines = if (example) listOf("Mob Smoothness Server Rate | handlers 120 (retargeted 80) heads 900 (600)", "skeleton pos 3>2 (150>100ms) head 3>2 (150>100ms)") else mobHudLines
        var y = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight }
        (if (example) lines.maxOf { mc.font.width(it) } else mobHudWidth) to y
    }.withStateHash {
        mobSnap.key(mobHudOn)
    }

    private fun mobSmoothLines(): List<String> {
        val lines = ArrayList<String>(16)
        lines += io.github.aeterna.MobInterpolation.statusLine()
        lines += io.github.aeterna.MobInterpolation.typeLines()
        lines += "Tun " + Tunables.describeGhostMobs() + " | " + com.engineerclient.dungeon.GhostMobs.line()
        lines += "Tun " + Tunables.describeMobSmoothness() + " | data " + io.github.aeterna.MobPacketIntervals.SOURCE
        mobHudLines = lines
        mobHudWidth = lines.maxOf { mc.font.width(it) }
        return lines
    }

    // Driver submit/sync/swapchain overlay (1 Hz window over DriverStats' monotonic totals). Answers "is a slower
    // vkQueueSubmit/vkWaitSemaphores ours (more submits / command buffers) or the driver/compositor (same work, slower call,
    // present mode / image count change, suboptimal presents after alt-tab)".
    private val drvFrom = LongArray(io.github.aeterna.prof.DriverStats.COUNT)
    private val drvNow = LongArray(io.github.aeterna.prof.DriverStats.COUNT)
    private val drvSnap = com.engineerclient.hud.SnapshotLines("Driver Sync HUD", { Tunables.hudDebugSnapshotTicks }) { driverLines().asList() }
    private var drvLines = arrayOf("", "", "")
    private var drvWidth = 0

    private val driverHud by HUD(
        "Driver Sync HUD",
        "Debug: Vulkan submits per frame, command buffers per submit, driver submit time and histogram, real semaphore waits, present/acquire time, swapchain mode, images and recreations.",
        true,
        10,
        180,
        1f,
    ) { example ->
        val lines = if (example) arrayOf(
            "Vk/f sub 1.00 (enc 1.00) cb 2.0 | drv 40us (40/call) incl 210 excl 50 | wait 0.95x 150us fast 5% fence 0",
            "Swap FIFO x3 1920x1080 | recreate 1 (initial, 12s ago) | path polydium-present-thread pres van 0 wrk 60 inl 0us handoff 8us | acq 20us blit 15us | subopt 0 ood 0 | thr Render thread / PresentThread",
            "drv hist <8:0 <16:0 <32:12 <64:48 <128:0 ... | wait hist <64:3 <128:20 <256:37",
        ) else drvLines
        var y = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight }
        (if (example) lines.maxOf { mc.font.width(it) } else drvWidth) to y
    }.withStateHash {
        drvSnap.key(Aeterna.enabled)
    }

    private fun drvHist(base: Int): String {
        val sb = StringBuilder(96)
        for (i in 0 until io.github.aeterna.prof.DriverStats.HIST_BUCKETS) {
            val v = drvNow[base + i] - drvFrom[base + i]
            if (v == 0L) continue
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(io.github.aeterna.prof.DriverStats.HIST_LABELS[i]).append(':').append(v)
        }
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    private fun driverLines(): Array<String> {

        D.snapshot(drvNow)
        val n = drvNow
        val f = drvFrom
        val ago = if (D.lastRecreateNs == 0L) -1L else (System.nanoTime() - D.lastRecreateNs) / 1_000_000_000L
        drvLines = arrayOf(
            String.format(
                Locale.ROOT,
                "Vk/f sub %.2f (enc %.2f) cb %.1f | drv %.0fus (%.0f/call) incl %.0f excl %.0f | wait %.2fx %.0fus fast %.0f%% fence %d",
                D.perFrame(n, f, D.QUEUE_SUBMITS), D.perFrame(n, f, D.ENCODER_SUBMITS), D.ratio(n, f, D.CMD_BUFFERS, D.QUEUE_SUBMITS),
                D.usPerFrame(n, f, D.DRIVER_SUBMIT_NS), D.usPerCall(n, f, D.DRIVER_SUBMIT_NS, D.QUEUE_SUBMITS),
                D.usPerFrame(n, f, D.ENC_SUBMIT_INCL_NS), D.usPerFrame(n, f, D.ENC_SUBMIT_EXCL_NS),
                D.perFrame(n, f, D.SEM_WAIT_CALLS), D.usPerFrame(n, f, D.SEM_WAIT_NS),
                D.pct(D.d(n, f, D.AWAIT_FAST), D.d(n, f, D.AWAIT_CALLS)), D.d(n, f, D.FENCE_AWAITS),
            ),
            String.format(
                Locale.ROOT,
                "Swap %s x%d %dx%d | recreate %d (%s, %ss ago) | path %s pres van %.0f wrk %.0f inl %.0fus handoff %s | acq %s blit %s | subopt %d ood %d | thr %s / %s",
                D.presentMode, D.imageCount, D.width, D.height, n[D.SWAPCHAIN_RECREATES], D.lastReason, if (ago < 0) "-" else ago.toString(),
                D.presentPath(n, f), D.usPerFrame(n, f, D.PRESENT_NS), D.usPerFrame(n, f, D.PT_WORKER_PRESENT_NS), D.usPerFrame(n, f, D.PT_INLINE_PRESENT_NS),
                D.hudUs(n, f, D.PT_WAIT_NS, D.PT_WAITS), D.hudUs(n, f, D.ACQUIRE_NS, D.ACQUIRES), D.hudUs(n, f, D.BLIT_NS, D.BLITS),
                D.d(n, f, D.PRESENT_SUBOPTIMAL), D.d(n, f, D.PRESENT_OUT_OF_DATE), D.submitThread, D.presentThread,
            ),
            "drv hist " + drvHist(D.H_SUBMIT) + " | wait hist " + drvHist(D.H_SEMWAIT),
        )
        System.arraycopy(drvNow, 0, drvFrom, 0, drvNow.size)
        drvWidth = drvLines.maxOf { mc.font.width(it) }
        return drvLines
    }

    private fun entityStatesLine(): String {
        LiveStateStats.window()
        entityHudLine = String.format(
            Locale.ROOT,
            "Ent: %.1f/f %.1fus %.0fB max %.0fus | item %s (dyn %d) light %s name %s | fb %d | recheck %dt",
            LiveStateStats.winRefreshesPerFrame, LiveStateStats.winUsPerRefresh, LiveStateStats.winBytesPerRefresh, LiveStateStats.winMaxUs,
            pctText(LiveStateStats.winItemPct), LiveStateStats.winItemDynamic,
            pctText(LiveStateStats.winLightPct), pctText(LiveStateStats.winNamePct), LiveStateStats.winFallbacks,
            Aeterna.entityStateRecheckTicks,
        )
        entityHudTunLine = String.format(Locale.ROOT, "Tun %s | armor stand h %.4f/%.4f | engine syncs %d | %s",
            Tunables.describeVisibility(), io.github.aeterna.culling.ArmorStandHeights.normal(), io.github.aeterna.culling.ArmorStandHeights.small(),
            engineSyncs, io.github.aeterna.culling.VisibleStampGate.line())
        io.github.aeterna.residency.BlockEntityFilter.snapshot(beNow)
        entityHudBeLine = io.github.aeterna.residency.BlockEntityFilter.describe(beFrom) + " /0.5s | " + io.github.aeterna.residency.BlockEntityFilter.bumpsLine() +
            " | " + io.github.aeterna.PolydiumProbe.describe()
        System.arraycopy(beNow, 0, beFrom, 0, beNow.size)
        entityHudReplayLine = LiveStateStats.replayLine() + " | top changed " + io.github.aeterna.StateKey.topMissesAll(4) +
            " | " + io.github.aeterna.ReplayRoute.hudLine() + " | gate " + io.github.aeterna.StateKey.costLine(3)
        entityHudWidth = maxOf(mc.font.width(entityHudLine), mc.font.width(entityHudTunLine), mc.font.width(entityHudBeLine), mc.font.width(entityHudReplayLine))
        return entityHudLine
    }

    init {
        Aeterna.onSettingsChanged = Runnable { syncFromEngine() }
        io.github.aeterna.prof.ProfSections.registerCounters("mouseLateLatch", io.github.aeterna.latency.MouseLateLatch.COUNTERS,
            { io.github.aeterna.latency.MouseLateLatch.counters() }, { io.github.aeterna.latency.MouseLateLatch.toJson() })
        io.github.aeterna.prof.ProfSections.registerCounters("sameTickCamera", io.github.aeterna.latency.SameTickCamera.COUNTERS,
            { io.github.aeterna.latency.SameTickCamera.counters() }, { io.github.aeterna.latency.SameTickCamera.toJson() })
        io.github.aeterna.prof.ProfSections.registerCounters("mobSmoothness", io.github.aeterna.MobInterpolation.COUNTERS,
            { io.github.aeterna.MobInterpolation.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("framePerspective", io.github.aeterna.latency.FramePerspective.COUNTERS,
            { io.github.aeterna.latency.FramePerspective.counters() }, { io.github.aeterna.latency.FramePerspective.toJson() })
        io.github.aeterna.prof.ProfSections.registerCounters("itemNamePopup", io.github.aeterna.latency.ItemNamePopup.COUNTERS,
            { io.github.aeterna.latency.ItemNamePopup.counters() }, { io.github.aeterna.latency.ItemNamePopup.toJson() })
        io.github.aeterna.prof.ProfSections.registerCounters("swingClock", io.github.aeterna.latency.SwingClock.COUNTERS,
            { io.github.aeterna.latency.SwingClock.counters() }, { io.github.aeterna.latency.SwingClock.toJson() })
        io.github.aeterna.prof.ProfSections.registerCounters("deathClock", io.github.aeterna.latency.DeathClock.COUNTERS,
            { io.github.aeterna.latency.DeathClock.counters() }, { io.github.aeterna.latency.DeathClock.toJson() })
        io.github.aeterna.prof.ProfSections.registerCounters("translucentOrder", io.github.aeterna.gpu.TranslucentOrderStats.COUNTERS,
            { io.github.aeterna.gpu.TranslucentOrderStats.counters() }, { io.github.aeterna.gpu.TranslucentOrderStats.json() })
        io.github.aeterna.prof.ProfSections.registerCounters("commandTree", io.github.aeterna.CommandTreeTiming.COUNTERS,
            { io.github.aeterna.CommandTreeTiming.counters() }, { io.github.aeterna.CommandTreeTiming.toJson() })
        io.github.aeterna.prof.ProfSections.registerCounters("commandAmbiguities", io.github.aeterna.CommandAmbiguities.COUNTERS,
            { io.github.aeterna.CommandAmbiguities.counters() }, { io.github.aeterna.CommandAmbiguities.toJson() })
        io.github.aeterna.prof.ProfSections.registerCounters("instantBossBar", io.github.aeterna.latency.InstantBossBar.COUNTERS,
            { io.github.aeterna.latency.InstantBossBar.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("skinInfoMemo", io.github.aeterna.SkinInfoMemo.COUNTERS,
            { io.github.aeterna.SkinInfoMemo.counters() }, { io.github.aeterna.SkinInfoMemo.toJson() })
        io.github.aeterna.prof.ProfSections.registerCounters("retainedBinds", io.github.aeterna.gpu.GpuPassState.BIND_COUNTERS,
            { io.github.aeterna.gpu.GpuPassState.bindCounters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("swingTrace", io.github.aeterna.latency.SwingTrace.COUNTERS,
            { io.github.aeterna.latency.SwingTrace.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("invisibleFirst", io.github.aeterna.InvisibleFirst.COUNTERS,
            { io.github.aeterna.InvisibleFirst.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("textFilterMemo", io.github.aeterna.TextFilterMemo.COUNTERS,
            { io.github.aeterna.TextFilterMemo.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("signTextMemo", io.github.aeterna.SignTextMemo.COUNTERS,
            { io.github.aeterna.SignTextMemo.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("atlasSweepSkip", io.github.aeterna.AtlasSweepSkip.COUNTERS,
            { io.github.aeterna.AtlasSweepSkip.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("firstPersonAvatar", io.github.aeterna.FirstPersonAvatar.COUNTERS,
            { io.github.aeterna.FirstPersonAvatar.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("cullHeadMemo", io.github.aeterna.culling.CullHeadMemo.COUNTERS,
            { io.github.aeterna.culling.CullHeadMemo.counters() }, { "\"hiddenTableBuilds\": " + com.engineerclient.culling.CullState.hiddenTableBuilds })
        io.github.aeterna.prof.ProfSections.registerCounters("skinLookupResolve", io.github.aeterna.SkinLookupResolve.COUNTERS,
            { io.github.aeterna.SkinLookupResolve.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("handStackMemo", io.github.aeterna.HandStackMemo.COUNTERS,
            { io.github.aeterna.HandStackMemo.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("textLayoutChains", io.github.aeterna.TextLayoutCache.CHAIN_COUNTERS,
            { io.github.aeterna.TextLayoutCache.chainCounters() }, { "\"chainMaxSinceLaunch\": " + io.github.aeterna.TextLayoutCache.chainMax })
        io.github.aeterna.prof.ProfSections.registerCounters("equipmentLayerMemo", io.github.aeterna.EquipmentLayerMemo.COUNTERS,
            { io.github.aeterna.EquipmentLayerMemo.counters() }, null)
        io.github.aeterna.prof.ProfSections.registerCounters("frameNesting", io.github.aeterna.latency.FrameNesting.COUNTERS,
            { io.github.aeterna.latency.FrameNesting.counters() }, null)
    }

    // engine copies of this module's settings since launch (prof/overlay: should move only on setting, module or HUD toggles)
    @JvmField var engineSyncs = 0L

    /**
     * EngineerClient init, after the config is loaded and the engine initialised: copies every setting into the engine now and again
     * in each SubscribeWhile.changed() (any setting, module or HUD toggle; A/B blocks too), instead of every tick (report O3: about
     * 100 copies, 12-19 us per tick, and a change took effect up to a tick late).
     */
    fun installEngineSync() = SubscribeWhile.watch { syncToEngine() }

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

    // The thread that made the first copy: EngineerClient init, inside Minecraft's constructor on the thread that becomes its game
    // thread. mc.isSameThread can't be used: Minecraft.gameThread is assigned later in that constructor (false during init).
    private var syncOwner: Thread? = null

    @JvmStatic
    fun syncToEngine() {
        val thread = Thread.currentThread()
        val owner = syncOwner ?: thread.also { syncOwner = it }
        if (thread !== owner) {
            // engine flags and GPU pools belong to the client thread: hand the copy over instead of racing the render loop
            Aeterna.LOG.warn("[AETERNA][SYNC][THREAD] thread={} owner={} -> deferred to client thread", thread.name, owner.name)
            mc.execute { syncToEngine() }
            return
        }
        engineSyncs++
        val wasEnabled = Aeterna.enabled
        val wantEnabled = enabled
        if (wasEnabled != wantEnabled) {
            Aeterna.setEnabled(wantEnabled)
        }
        io.github.aeterna.gpu.GpuRegionBatchManager.hideRemovedSpans = hideChangedSkulls
        Aeterna.immediateServerBlockUpdates = instantBlockUpdates
        Aeterna.highPriorityNetworkThread = netThreadPriority
        Tunables.nettyThreadPriority = tNettyPriority

        io.github.aeterna.prof.DriverStats.live = wantEnabled && driverHud.enabled
        io.github.aeterna.PolydiumProbe.overlay = wantEnabled && entityStatesHud.enabled
        LiveStateStats.hudTimed = wantEnabled && entityStatesHud.enabled
        io.github.aeterna.StateVerifier.freshConstruct = verifierFreshStates
        io.github.aeterna.residency.BlockEntityFilter.caching = beListCache
        io.github.aeterna.residency.BlockEntityFilter.shadow = beListCache && beListShadow
        io.github.aeterna.residency.BlockEntityFilter.lightShadow = beLightShadow
        Tunables.cameraJump = tJump
        Tunables.loadGraceTicks = tGrace
        Tunables.rigidLightRecheck = tRigidLight
        Tunables.replayShadowEveryFrames = tReplayShadow
        Tunables.skullCellBuildsPerFrame = tSkullCellBuilds
        Tunables.hudDebugSnapshotTicks = tHudDebugSnap
        Tunables.hudStatsSnapshotTicks = tHudStatsSnap
        Tunables.skullCellUploadKbPerFrame = tSkullCellUploadKb
        Tunables.guiItemSharedMax = tGuiItemShared
        Tunables.serverBlockCapPerFrame = tServerBlockCap
        Tunables.replayRouteSampleEvery = tRouteSample
        Tunables.replayRouteWindow = tRouteWindow
        Tunables.replayRouteProbeEvery = tRouteProbeEvery
        Tunables.replayRouteProbeFrames = tRouteProbeFrames
        Tunables.mobIntervalMinShare = tMobShare / 100.0
        Tunables.mobIntervalMinSamples = tMobSamples
        Tunables.mobInterpEpsilon = tMobEpsilon
        Tunables.hudDirectBlitMaxLayers = tHudLayers
        Tunables.hudCompositeChurnLimit = tHudChurn
        Tunables.hudBlitTilePx = tHudBlitTile
        Tunables.hudDesignW = tHudDesignW
        Tunables.hudDesignH = tHudDesignH
        Tunables.hudDefaultGap = tHudDefaultGap
        Tunables.textIdleTtlNs = tTextTtl * 1_000_000L
        Tunables.textPressureTtlNs = tTextPressureTtl * 1_000_000L
        Tunables.textMaxSlots = tTextCap
        Tunables.profNameCap = tProfNames
        Tunables.abBlockMs = tAbBlock
        Tunables.abSettleMs = tAbSettle
        Tunables.abSeconds = tAbSeconds
        Tunables.abMaxSeconds = tAbMax
        Tunables.abSlowHoldMs = tAbSlowHold
        Tunables.abSlowSettleMs = tAbSlowSettle
        Tunables.abScreenT = tAbScreenT
        Tunables.abScreenSeconds = tAbScreenSeconds
        Tunables.profJfr = tProfJfr
        Tunables.profJfrNativeMs = tProfJfrNative
        Tunables.profJfrSafepointMs = tProfJfrSafepoint
        Tunables.profJfrThreadStatsMs = tProfJfrThreads
        Tunables.profJfrExecutionMs = tProfJfrExec
        Tunables.profJfrAllocPerSec = tProfJfrAlloc
        Tunables.profJfrLockMs = tProfJfrLock
        Tunables.profJfrParkMs = tProfJfrPark
        Tunables.profJfrCompileMs = tProfJfrCompile
        Tunables.profJfrVmOpMs = tProfJfrVmOp
        Tunables.profJfrTop = tProfJfrTop
        Tunables.profFrameWatch = tProfFrameWatch
        io.github.aeterna.latency.SwingTrace.enabled = tSwingTrace
        Tunables.devLogging = backendDevLogging
        Tunables.fwLookAfterUs = tFwLookAfterUs
        Tunables.ghostDwellBlocks = tGhostDwellBlocks
        Tunables.ghostDwellTicks = tGhostDwellTicks
        Tunables.fwSlowUs = tFwSlowUs
        Tunables.fwPollUs = tFwPollUs
        Tunables.fwFrameRing = tFwFrameRing
        Tunables.profJfrStackDepth = tProfJfrDepth
        Tunables.profGpuMaxPairs = tProfGpuPairs
        Tunables.profTimelineCalMs = tProfTlCal
        Tunables.profTimelineBaselineMs = tProfTlBase
        Tunables.hudSlowRebuildNs = (tHudSlow * 1_000_000.0).toLong()
        Tunables.hudCompositeChurnRejoin = tHudRejoin
        Tunables.hudCountFrameNs = 1_000_000_000L / tHudCountFps
        Tunables.hudCountUncapped = hudUncappedTimers
        Tunables.hudVolatileWindowTicks = tHudVolWindow
        Tunables.hudSlowCadenceTicks = tHudSlowCad
        Tunables.zoomEaseTimeConstS = tZoomTau / 1000.0
        Tunables.zoomSnapGapS = tZoomSnap / 1000.0
        Tunables.zoomConvergeEps = tZoomEps / 1000.0
        Tunables.zoomScrollStep = tZoomStep
        Tunables.zoomScrollMax = tZoomMax
        Tunables.povPoolVertices = tPovPoolKv * 1024
        Tunables.povMaxPools = tPovPools
        Tunables.povIdleMs = tPovIdle.toLong()
        Tunables.povCrowdedIdleMs = tPovCrowded.toLong()
        Tunables.povIdleSweepMs = tPovSweep.toLong()
        Tunables.povDecodesInFlight = tPovInFlight
        Tunables.povDecodeWorkers = tPovWorkers
        Tunables.povRoomAdjacencyCap = tPovAdj
        Aeterna.reuseEntityStates = reuseEntityStates
        Aeterna.reuseDisplayStates = reuseDisplayStates
        Aeterna.entityAppearanceCache = entityAppearanceCache
        Aeterna.entityStateRecheckTicks = entityStateRecheck
        Aeterna.coalesceLevelSwaps = coalesceLevelSwaps
        Aeterna.retainedHud = retainedHud
        Aeterna.solidCrosshair = solidCrosshair
        Aeterna.nametagWallMode = nametagWallMode.mode
        Aeterna.alwaysShowStarredThroughWalls = alwaysShowStarred
        io.github.aeterna.RenderStateCache.replayUnchanged = replayUnchanged
        io.github.aeterna.RenderStateCache.replayShadow = replayUnchanged && replayShadow
        io.github.aeterna.ReplayRoute.enabled = replayRoute
        io.github.aeterna.RenderStateCache.submitStaticKey = replayIdle
        io.github.aeterna.MobInterpolation.mode = mobDelay.mode
        io.github.aeterna.MobInterpolation.sync()
        mobHudOn = wantEnabled && mobSmoothHud.enabled

        HudWaveStats.eventOverlays = waveEventOverlays && wantEnabled
        HudWaveStats.hotbarVersioning = waveHotbarVersioning && wantEnabled
        HudWaveStats.skipIdleThirdParty = waveSkipThirdParty && wantEnabled
        HudWaveStats.tabLayer = waveTabLayer && wantEnabled
        HudWaveStats.slotPlan = waveSlotPlan && wantEnabled
        HudWaveStats.tooltipCache = waveTooltipCache && wantEnabled
        HudWaveStats.atlasBatch = waveAtlasBatch && wantEnabled
        HudWaveStats.atlasPresize = waveAtlasPresize && wantEnabled
        HudWaveStats.warmPoolPeak = waveWarmPoolPeak && wantEnabled
        HudWaveStats.zeroAllocFrame = waveZeroAllocFrame && wantEnabled
        HudWaveStats.cameraOverlayPlan = waveCameraPlan && wantEnabled
        HudWaveStats.vignetteTickCache = waveVignetteCache && wantEnabled
        HudWaveStats.contentHash = waveContentHash && wantEnabled
        HudWaveStats.partialUnits = wavePartialUnits && wantEnabled
        HudWaveStats.splitChurnLayers = waveSplitChurn && wantEnabled
        HudWaveStats.noDepthTargets = waveNoDepth && wantEnabled
        io.github.aeterna.gui.GuiTileMask.enabled = waveTileBlit && wantEnabled
        HudWaveStats.freeTargetsWhenOff = waveFreeWhenOff
        HudWaveStats.perFrameKeys = wavePerFrameKeys && wantEnabled
        HudWaveStats.epochKeys = waveEpochKeys && wantEnabled
        HudWaveStats.epochKeysShadow = waveEpochShadow && wantEnabled
        HudWaveStats.contentKeyed = waveContentKeyed && wantEnabled
        HudWaveStats.volatileRecapture = waveVolatileRecapture && wantEnabled
        HudWaveStats.exactBlitUv = waveExactBlitUv && wantEnabled
        HudWaveStats.oncePerTickPackets = waveOncePerTickPackets && wantEnabled
        HudWaveStats.liveHotbarSlots = waveLiveHotbarSlots && wantEnabled
        HudWaveStats.volatilePassThrough = wavePassThrough && wantEnabled
        syncGuiWave()
    }

    private fun syncFromEngine() {
        syncingFromEngine = true
        try {
            if (enabled != Aeterna.enabled) toggle()
            val wall = WallMode.entries.firstOrNull { it.mode == Aeterna.nametagWallMode } ?: WallMode.DEFAULT
            nametagWallMode = wall
            ModuleManager.saveConfigurations()
        } finally {
            syncingFromEngine = false
        }
    }
}
