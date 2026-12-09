# EngineerClient Agent Engineering Guide

## Retained 4-Layer HUD Architecture (Mandatory Contract)

EngineerClient uses Aeterna's event-driven 4-layer Retained HUD Cache (`io.github.aeterna.gui.RetainedHudCache` + `com.engineerclient.hud.EngineerHudCache`) instead of redrawing every HUD widget at full FPS:

1. **`LAYER_HOTBAR_BARS`:** Vanilla hotbar, selected item name, health/armor/food/air/XP bars (rebuilds only when slot/HP/item fingerprint changes).
2. **`LAYER_THIRD_PARTY_MOD_HUDS`:** Third-party Fabric HUD mods attached via `HudElementRegistry` (strictly capped at 20 FPS on client ticks).
3. **`LAYER_ENGINEER_HUDS`:** All EngineerClient HUDs rendered via `ModuleManager.renderForCache` -> `HudLayer.render` (purely event-driven via each widget's `stateHash`).
4. **`LAYER_STATIC_PACKETS`:** Vanilla scoreboard sidebar, boss bar, effects, actionbar, titles, chat (rebuilds only on packet/state change).

Live every frame (cheap or per-frame): crosshair, camera overlays, tab list, subtitles, open screens, and the Dungeon Map's 5 player markers (`EngineerHudCache.renderLiveMapPlayers`).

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
3. **Full-screen overlays** (vignettes, leap highlights) go through `EngineerHudCache.overlay(name, hash) { draw }`. Drawing only draws: anything tracked is tracked on the tick, since a cached overlay isn't drawn every frame.
4. **Never break the Mixin priority invariant:** `HudRetainedCacheMixin` MUST stay at `priority > 1000` (currently `1100`) so it wraps strictly outside Fabric API's `HudMixin` (`1000`). Lowering it inside `1000` causes Fabric's `RootLayer` callbacks to run during every capture pass and duplicate/freeze HUDs. This invariant is pinned by a unit test in `test/aeterna/gpu/RetainedArchitectureTest.java`.

5. **Captures are isolated from the live frame:** layer captures and the composite are extracted into `RetainedHudCache`'s own `GuiRenderState` and drawn by its own `GuiRenderer`; never flush the game's GUI state mid-frame. Anything full-screen or frame-wide (tints, blur markers, POV feeds) must stay live: gate it on `RetainedHudCache.capturingLayer() == LAYER_NONE`. A frame that rebuilds a layer must look identical to one that doesn't.
6. **Rebuild scheduling is oldest-dirty-first** (`pickLayerToRebuild`), 1 layer per frame; never reintroduce fixed priority (chat/scoreboard starve behind layers that are dirty every frame).

Rules 1 to 3 are pinned by `test/hud/HudHashTest.kt`; rules 4 to 6 by `test/aeterna/gpu/RetainedArchitectureTest.java`.
