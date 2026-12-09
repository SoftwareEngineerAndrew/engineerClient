# EngineerClient Agent Engineering Guide

## Retained 4-Layer HUD Architecture (Mandatory Contract)

EngineerClient uses Aeterna's event-driven 4-layer Retained HUD Cache (`io.github.aeterna.gui.RetainedHudCache` + `com.engineerclient.hud.EngineerHudCache`) instead of redrawing every HUD widget at full FPS:

1. **`LAYER_HOTBAR_BARS`:** Vanilla hotbar, selected item name, health/armor/food/air/XP bars (rebuilds only when slot/HP/item fingerprint changes).
2. **`LAYER_THIRD_PARTY_MOD_HUDS`:** Third-party Fabric HUD mods attached via `HudElementRegistry` under the SLEEP root (strictly capped at 20 FPS on client ticks; not captured at all while the registry has nothing attached there and the player isn't sleeping — `HudRegistryScan`).
3. **`LAYER_ENGINEER_HUDS`:** All EngineerClient HUDs rendered via `ModuleManager.renderForCache` -> `HudLayer.render` (purely event-driven via each widget's `stateHash`).
4. **`LAYER_STATIC_PACKETS`:** Vanilla scoreboard sidebar, boss bar, effects, actionbar, titles, chat (rebuilds only on packet/state change).

Live every frame (cheap or per-frame): camera overlays (per-tick plan: only the vignette runs per frame unless a pumpkin/spyglass/frost/portal/nausea overlay is active), subtitles, open screens, and the Dungeon Map's 5 player markers (`EngineerHudCache.renderLiveMapPlayers`).

Also retained (outside the 4 scheduled layers):
- **Tab list:** its own target (`TAB_LAYER`), drawn live above the composite and never merged into it; captured immediately (not scheduled) on the first visible frame and whenever its key changes: `HudVersions.tab` (bumped at RETURN of the player-info/team/objective/score/header handlers), listed players' skin identities (per tick, only while visible), GUI width, background opacity, `Visibility.tabSettingsHash()`, and the gui tick only while a HEARTS objective is animating. Vanilla's `setVisible` decision stays live.
- **Static crosshair:** baked into the bottom of the hotbar capture (same place in vanilla's draw order) when nothing else is attached to the CROSSHAIR root; inverted/spectator crosshair stays live.

Capture pipeline (every layer, tab list and composite):
- **Content hash before the GPU flush:** each capture is extracted into `RetainedHudCache`'s own `GuiRenderState`, and `GuiRenderStateFlagMixin` hashes every element vanilla accepts (`GuiContentHasher`: type, stratum, record content / text codepoints + styles / item model identity, poses, and every sampled texture's identity + `GpuTextureContentVersion`, which `TextureContentVersionMixin` bumps on every texture write). Equal hash = the target already holds those pixels: no flush and no composite rebuild (empty → empty included). Elements whose pixels can't be derived from their inputs (identity-hashed element classes, picture-in-picture, obfuscated text, animated items, textures without a version) make the capture volatile = always flushed. A custom `GuiElementRenderState` must have a content `hashCode` (record / data class) or it is volatile.
- **Third-party elements on other roots:** elements other mods attach to roots drawn inside the hotbar capture (`HudRegistryScan.HOTBAR_LAYER_ROOTS`) or the static capture (`STATIC_LAYER_ROOTS`: effects, boss bar, demo, scoreboard, action bar, title, chat) are probed once per HUD tick (extracted alone and hashed, no GPU work); the hash is the layer's `attached` key term, so the layer recaptures in vanilla draw order exactly when they change. SLEEP attachments are the third-party layer; CROSSHAIR / MISC_OVERLAYS / PLAYER_LIST / SUBTITLES attachments are live.
- **Composite runs:** layers whose content changes `>= Tunables.hudCompositeChurnLimit` (Render Engine > Tuning) times a second are blitted directly (tight bounds) and split the composite; only the run of consecutive remaining layers with the most drawn layers (and more than `Tunables.hudDirectBlitMaxLayers` of them) is composited, blitted in the slot of its first layer.
- **Targets:** colour-only (RGBA8, no depth) unless a captured element's pipeline wants depth or the capture requested blur (logged `[HUD][DEPTH_TARGET]`). Persistent bypasses (engine off, HUD Caching off, Gnetum) free every target and the capture renderer; short ones (warps, F1, HUD editor) keep them.

Hide routing: while POV Previews covers the screen (Mod HUDs), `HudRetainedCacheMixin` replaces every vanilla element except titles/subtitles with "only the mod elements Fabric attached to its root" (`HudRegistryScan.extractAttachedOnly`). That state (`RetainedHudCache.povHidesVanilla()`) is part of the hotbar, static and Engineer layer keys. Visibility's Hide Action Bar uses the same routing for the action bar (`Visibility.hidesActionBar()`, a static layer key term). Never hide vanilla HUD parts with `HudElementRegistry.replaceElement` wrappers.

---

### Rules for Every New or Modified HUD

1. **Always register HUDs via `Module.HUD(...)`** (never attach raw persistent `HudElementRegistry` listeners outside `ModuleManager` without wiring them into `RetainedHudCache`).
2. **Always attach a `stateHash`** using `HUD(..., stateHash = { ... })` or `.withStateHash { ... }`:
   - **Zero allocations:** Hash primitives (`Int`, `Long`, `Float.floatToRawIntBits`, `System.identityHashCode`) using `EngineerHudCache.mix(h, v)` / `EngineerHudCache.mixLong(h, v)`. Never allocate `String`, `List`, or `Pair` inside `stateHash`.
   - **Return `0L` when idle/hidden:** If the widget draws nothing in the current area/phase/state, return `0L` immediately so idle widgets cause zero GPU redraws.
   - **Timers & countdowns:** Return `0L` when inactive and `EngineerHudCache.tickToken()` only while actively counting or fading. `EngineerHudCache.tickWhile(counting)` is both.
   - **Costly state:** Wrap it in `EngineerHudCache.oncePerTick { ... }` so it is worked out at most once a tick, not every frame.
   - **Times shown to the hundredth (splits):** `EngineerHudCache.countWhile(counting) { idle }` redraws 60 times a second while counting. Once it stops, `idle` must not change on its own: hash the recorded times, or use `linesHash { lines() }`.
   - **Never hash a running time in milliseconds:** it changes every frame and redraws the whole layer at full FPS. Hash what is shown, or the tick.
   - **Dynamic-per-frame map/overlay splits:** Draw static geometry/text inside `LAYER_ENGINEER_HUDS` and record the transform matrix for a separate lightweight live overlay pass (see `DungeonMap` / `LcmStyle` / `MapSizes` + `EngineerHudCache.recordLiveMapPlayersPose`).
3. **Full-screen overlays** (vignettes, leap highlights) go through `EngineerHudCache.overlay(name, hash) { draw }`. They are not cached into a layer: each is drawn live every frame while active, between the third-party and Engineer layers (an active overlay disables the composite for that frame). `hash` is only an activity test (`!= 0` = active), evaluated once per gui tick and again when something calls `HudVersions.markOverlayDirty()` — call it from the code path that turns an overlay on/off between ticks (LeapMenu does on pick/clear/teleport packet). Drawing only draws: anything tracked is tracked on the tick.
4. **Never break the Mixin priority invariant:** `HudRetainedCacheMixin` MUST stay at `priority > 1000` (currently `1100`) so it wraps strictly outside Fabric API's `HudMixin` (`1000`). Lowering it inside `1000` causes Fabric's `RootLayer` callbacks to run during every capture pass and duplicate/freeze HUDs. This invariant is pinned by a unit test in `test/aeterna/gpu/RetainedArchitectureTest.java`.

5. **Captures are isolated from the live frame:** layer captures and the composite are extracted into `RetainedHudCache`'s own `GuiRenderState` and drawn by its own `GuiRenderer`; never flush the game's GUI state mid-frame. Anything full-screen or frame-wide (tints, blur markers, POV feeds) must stay live: gate it on `RetainedHudCache.capturingLayer() == LAYER_NONE`. A frame that rebuilds a layer must look identical to one that doesn't.
6. **Rebuild scheduling is oldest-dirty-first** (`pickLayerToRebuild`), 1 layer per frame; never reintroduce fixed priority (chat/scoreboard starve behind layers that are dirty every frame).

7. **Event-driven state, never per-frame polling:** retained keys read version counters (`io.github.aeterna.gui.HudVersions`) bumped by the code that changes the state, plus cheap per-tick reads; a new input to a layer must be added to that layer's key (per-term, so `HudWaveStats` can attribute rebuilds), or the layer goes stale.
8. **Open container screens:** slot decorations go through `com.engineerclient.gui.SlotPlan.Provider` (planned when a slot's stack or the provider's `epoch()` changes, replayed as fills). Only listeners that genuinely change every frame may use `GuiEvent.RenderSlot` (it is still posted per slot while one is subscribed). Tooltip contributors whose output changes over time must call `TooltipCache.markAnimated()`; owners of tooltip inputs other than the stack/keys/screen call `TooltipCache.bumpEpoch()` when they change.

Rules 1 to 3 are pinned by `test/hud/HudHashTest.kt` and `test/hud/HudWaveCOverlayTest.kt`; rules 4 to 6 by `test/aeterna/gpu/RetainedArchitectureTest.java`; rules 7-8, hide routing and every HUD-wave mixin target by `test/aeterna/gui/HudWaveCTest.java`; the capture pipeline (content hash, attached probes, composite runs, depthless targets) by `test/aeterna/gui/HudContentHashTest.java`. A/B switches for all of it: Render Engine > HUD Engine; live counters: the "HUD Engine HUD" debug overlay and `hudWave` in `/aeterna prof` summaries.

---

## Retained World Overlays (boxes, lines, tracers in the world)

World-space overlays are retained on the GPU (`io.github.aeterna.gpu.OverlayGpuBatchManager`, Kotlin API in `com.engineerclient.render.overlay`):

1. **Static or event-driven geometry → `OverlayLayer(owner, name).draw(event, key) { batch -> ... }`.** The lambda fills a `BoxBatch` (filled/outline/styled boxes, `segment`, camera `tracer`) and only runs when `key` changes. Keys are zero-alloc mixes of exactly the drawn inputs (`OverlayKeys`, `BoxBatchKeys.mix`), usually a version counter the owner bumps where its state changes plus the colours/settings it draws with. A missing input shows up as `[Overlay][Shadow] kind=keyMiss` (shadow verify) — add it to the key, never widen the verify interval to hide it.
2. **Camera-anchored lines → `OverlayTracer`** (camera end resolved in the shader; rebuilt only when the target/colour changes). **Boxes that follow entities every frame → `OverlayDynamic`** (instanced unit cube, 32 B per box per frame). Never call `drawBoxes`/`drawTracer`/`drawLine` directly for these.
3. **Visual identity with the old path is a contract:** the tessellator writes exactly what `PrimitiveRenderer` + `BufferBuilder` wrote (trusted-normal clamping, LINES duplication, vertex order), pipelines are the per-frame pipeline state plus the overlay vertex shaders (shared builders in `CustomRenderPipelines`), depth-ignoring variants draw at HEAD of the see-through pass (`GpuPassPhase.SEE_THROUGH`). Anything the GPU path can't reproduce (classic transparency + sorted quads, shader packs, non-identity level pose, missing pipeline) falls back to the old path per frame, counted by reason.
4. **Every new overlay owner gets an `OverlayOwner` entry** (its own A/B switch under World Overlays > Features and its own row of counters).

Pinned by `test/render/OverlayEngineTest.kt` (old-path vertex equivalence, precision, key semantics, pipeline mirroring, hook targets), `test/render/OverlayShaderTest.kt` (shaders compile + link like RenderPearl's PipelineBuilder) and `test/aeterna/gpu/OverlayGpuBatchManagerTest.java` (world-swap release, tripwires). A/B: World Overlays module; live counters: "Overlay Engine HUD" and `worldOverlays` in `/aeterna prof` summaries.
