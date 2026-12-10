# Audit report: input, menu cursor, HUD Engine, GUI (READ-ONLY, at f2b08a0b)
  
  I covered Menu Cursor and input myself, against vanilla 26.3 decompiled from minecraft-client.jar with vineflower and javap, and against SDL3 upstream source. Two forks handled the HUD Engine and the GUI caches. I re-checked their top claims in code: HUD V1 tick gate, HUD V4 crosshair, GUI V1 atlas `@Redirect` plus Polydium `guiItemGlint: true`. All four hold.
  
  Defaults:
  - Menu Cursor defaults to Vanilla (`AeternaModule.kt:69`; `Aeterna.java:70`).
  - Everything in the HUD Engine and GUI scope is on by default (`Aeterna.java:34,52`; `HudWaveStats.java:10-36`).
  - `dedupMouseRelease`, `guiItemCache`, `fastPacketCompression` and `highPriorityNetworkThread` are force-set true with no UI or A/B switch (`AeternaModule.kt:387-408`). The comment there calls them "always on while enabled".
  
  ---
  
  ## 1. Menu Cursor Instant: does it do what it claims?
  
  **Short answer: no.** Vanilla also draws the chest on frame 0, so Instant does not make menus appear sooner in any measurable way. The cost it claims to avoid is most likely negligible on current SDL3. What it does do is hide the cursor for one frame, drop mouse movement in that window, and silently break "No Cursor Reset". It is opt-in.
  
  ### Vanilla frame loop (decompiled `Minecraft.run`, `runTick`, `renderFrame`)
  Each loop runs in this order:
  1. `pollEvents`
  2. `runTick`: `processQueuedPackets` → `runAllTasks` → 0..N `tick()`
  3. `mouseHandler.handleAccumulatedMovement()`
  4. `renderFrame`: acquire swapchain (vsync wait) → extract → render → present
  
  `Gui.setScreen(screen)` (mcsrc `Gui.java:231-290`) does, in order:
  1. sets `this.screen`
  2. `mouseHandler.releaseMouse()`: centres `xpos`/`ypos`, then `InputConstants.releaseMouse`, which is `SDL_WarpMouseInWindow(centre)` followed by `SDL_SetWindowRelativeMouseMode(false)`
  3. `KeyMapping.releaseAll`
  4. `screen.init`
  5. `resyncMousePosition()`, which reads the OS cursor (now at centre)
  
  ### Timeline from container-open packet to first accepted click
  
  Before the loop starts, `ClientboundOpenScreen` is waiting in the queue.
  
  | Loop step | Vanilla | Instant |
  |---|---|---|
  | L0 `processQueuedPackets` → `setScreen` | Real SDL release (cost C): cursor visible at centre, absolute mode | `MouseHandlerLatencyMixin.java:32-46` cancels `releaseMouse` at HEAD. `mouseGrabbed=false`, xpos/ypos = centre, deferral starts (`deferWaitFrames=1`). OS stays in relative mode, so **the cursor is hidden**. `resyncMousePosition` is cancelled (`:63-68`). |
  | L0 `handleAccumulatedMovement` | Earlier grabbed deltas go to `screen.mouseMoved(centre)`, no turn | Same |
  | L0 `renderFrame` | HEAD: nothing. **Frame 0 shows the chest**, at T + C | HEAD (`MinecraftLatencyMixin.java:158`) counts waitFrames 1→0, no release. **Frame 0 shows the chest at T, with no cursor** |
  | L1 `pollEvents` | Motion events move xpos (absolute) | **Every `onMove` is cancelled** (`MouseHandlerLatencyMixin.java:70-75`), so motion is lost. Button and scroll events still arrive at xpos = centre. |
  | L1 `runTick` | — | — |
  | L1 `renderFrame` HEAD | — | `tickDeferredRelease`: `MouseModeState.reset()`, then `InputConstants.releaseMouse(centre)` (cost C paid here). **The cursor appears now, at centre**, about one frame after vanilla. |
  | L1 frame 1 | Normal | Normal; from here on identical to vanilla |
  
  **The first accepted click** is the same in both modes: the first `onButton` after `setScreen`, using xpos. Vanilla's xpos follows any motion since the open. Instant's xpos is stuck at centre until the L1 release.
  
  ### What Instant actually changes
  - **The chest appears earlier by C only.** C is the cost of the warp plus `SDL_SetWindowRelativeMouseMode(false)`. Vanilla already draws the chest on frame 0, so "Instant draws chests and menus immediately on frame 0" (`AeternaModule.kt:69`) implies a gain that doesn't exist.
  - **C is probably tiny.** The premise "no block on Windows raw-input teardown" (`VirtualGuiCursor.java:10`) doesn't hold on current SDL3 source:
    - `WIN_UpdateRawInputEnabled` disables raw input "fire and forget": it sets an atomic and calls `SetEvent`. The raw thread unregisters on its own, and nothing joins or waits.
    - What remains is `SetCursorPos`, `ClipCursor` and cursor show, all well under a millisecond.
    - I checked SDL `main`, not the exact bundled 3.4.14 build, and nothing in the repo measures C.
  - **C is moved, not removed.** Frame 1 pays it at renderFrame HEAD, so frame pacing ends up the same.
  - **The cursor is visible about one frame later than vanilla** (relative mode hides it during frame 0). The description says this, and the feature is opt-in, so it is not a default-contract violation.
  
  ### Contract and bugs for Menu Cursor and input
  
  **M1. HIGH, opt-in, rule 1 in the Instant combination: a click lands on a different slot than vanilla for the same hand movement.** Two causes:
  
  - **(a) Instant cancels the ADM "No Cursor Reset" feature.**
    - Instant cancels `releaseMouse` at HEAD (`MouseHandlerLatencyMixin.java:32-46`).
    - That means ADM's `correctCursorPosition` inject (`src/adm/mixin/mixins/MouseHandlerMixin.java:33-40`) never runs. It keeps the cursor where it was when a container opens (`RandomStuff.kt:28-34`).
    - With Instant plus No Cursor Reset, the cursor always resets to centre. Clicks inside the unhook window (default 150 ms) hit centre, not the preserved position. The `ServerboundContainerClick` slot id differs from Instant-off.
  - **(b) Dropped motion.** Any mouse movement between `setScreen` and the L1 release (one frame or a little more) is thrown away (`:70-75`). A click in that window lands at centre, where vanilla would land where the hand moved. This is rare for humans, but relevant to fast F7 terminal clicking right after a GUI opens.
  
  Fix (architecture):
  1. Replace the HEAD cancel with a `@WrapOperation` on the single `InputConstants.releaseMouse` call in `MouseHandler.releaseMouse`. Vanilla field writes and other mods' injections then run, and only the SDL call is deferred, to the final xpos/ypos.
  2. While deferred, feed `onMove`'s `xrel`/`yrel` into xpos/ypos (clamped) and into `accumulatedDX`, which is the "virtual cursor" `VirtualGuiCursor` is named for but never implements. Then warp the OS cursor to that position at release.
  3. Fix ADM's hook (see M3) so it changes the target coordinates instead of calling SDL itself.
  
  **M2. MEDIUM (rule 5, observability): the feature has no measurement and no telemetry.**
  - There is no timer on the SDL call. `InputConstantsMouseMixin.java:185-194` already wraps it and is the right place.
  - There are no counters for deferrals, dropped `onMove` events, clicks during deferral, or forced releases, and no log line.
  - The unit test `virtualGuiCursorDeferredReleaseWaitsOneFrameAndCancelsOnGrab` (`test/aeterna/gpu/RetainedArchitectureTest.java:990-1000`) never starts a deferral, so it pins nothing.
  - Fix: time C with `nanoTime` in Vanilla mode and put it on the overlay and in prof. If C is under about 0.2 ms, remove Instant. If it is large, apply the M1 architecture and move the release to renderFrame RETURN (right after frame 0 is submitted) instead of frame-1 HEAD, so the cursor appears about a frame sooner.
  
  **M3. MEDIUM, tech debt: the mouse-release dedup only exists to cover for a buggy ADM mixin, and SDL already does the same check.**
  - ADM `MouseHandlerMixin.java:33` uses `@At(INVOKE getWindow)` without an ordinal. Vanilla `releaseMouse` calls `getWindow` three times (javap offsets 18, 37, 55).
  - So each open runs `InputConstants.releaseMouse` four times: three injected plus vanilla. That is four warps and four relative-mode calls, and only correct because the last injection overwrites xpos/ypos.
  - `MouseModeState` (`MouseModeState.java:96`, "skips redundant ... (Win32k) calls from multi-call hooks") was added to absorb this. But SDL3 already returns early when the mode is unchanged (`SDL_UpdateRelativeMouseMode` / `SDL_SetRelativeMouseMode`: `if (enabled == mouse->relative_mode) return true`). The dedup therefore saves one JNI call.
  - It also adds a risk: its view of the mode can drift from SDL's if anything changes the mode outside `InputConstants`.
  - It is forced on (`AeternaModule.kt:406`) with no A/B switch, while `Aeterna.java:357` still reads a properties key that the module then overrides. That is dead config.
  - `virtual_gui_cursor` (`Aeterna.java:360`) is read but never saved, and the module sync overrides it.
  - Fix:
    - ADM should change the release target with `@ModifyExpressionValue` on the two `getScreenWidth()/2.0` and `getScreenHeight()/2.0` expressions (or `@WrapOperation` the one `InputConstants.releaseMouse`), with no direct SDL calls.
    - Then delete `MouseModeState`, `InputConstantsMouseMixin`, the forced flag and the dead properties.
  
  **M4. LOW.**
  - **Edge-case stuck cursor.** If `stepDeferredRelease` ever reaches `!windowActive` (`VirtualGuiCursor.java:54`), it ends the deferral without calling SDL, leaving relative mode on and the cursor hidden while a screen is open. In practice this is unreachable, because the focus-change check runs first (`MinecraftLatencyMixin.java:150-157`). The function should still always release when the screen is open.
  - **Screens opened during render.** A screen opened after renderFrame HEAD (some mods open screens from render callbacks) gets two frames without a cursor.
  - **Comment wrong under Polydium.** The comment "true once frame 0 presented" is wrong when Polydium's PresentThread is used.
  
  **M5. LOW, informational, rule 1 interpretation: forced network tweaks with no A/B.**
  - `CompressionEncoderMixin` sets `Deflater.BEST_SPEED`. This changes the compressed bytes of outgoing packets above the threshold; decompressed content is identical.
  - `EventLoopGroupHolderMixin` raises the Netty thread priority. This can make sends slightly earlier, through OS scheduling only.
  - Neither changes packet content, but both are forced on (`AeternaModule.kt:407-408`) with no toggle.
  - Fix: put each under an A/B switch so the owner decides.
  
  Checked and fine:
  - Vanilla mode (default) adds only cheap branch checks on `releaseMouse`, `onMove` and resync.
  - Screen-to-screen opens (Hypixel terminals reopening the window) never defer, because `mouseGrabbed` is already false.
  - A screen closed during deferral cancels it correctly (grab wrap, `:48-61`).
  - Focus loss (`MinecraftLatencyMixin.java:150-157`) and `Aeterna.setEnabled(false)` (`Aeterna.java:226`) force the release.
  - Resize during deferral is safe.
  - `KeyBindingMixin` and `AbstractContainerScreenMixin.slotClicked` go through PostGuard, which dispatches by exact class (`PostGuard.kt:21-26`). No input or packet changes.
  
  ### Better ways to cut menu-open latency
  1. **Measure first** (M2). C is very likely sub-millisecond.
  2. **Packet → frame latency is where the real time goes.** A container packet that arrives while renderFrame is waiting on the swapchain (vsync or GPU-bound) waits until the next loop. Running `processQueuedPackets` after acquire ("late-latch") would save up to one frame for every visual, menus included.
     - The catch: replies from handlers (pong, keep-alive, and so on) would go out earlier, which is a retime under rule 1. It is only allowed if the owner opts in, or if it is restricted to batches with no reply-producing packets.
  3. **Shorten the open frame** (GUI fork L1). Resolve item render states, `SlotPlan` plans and atlas cells when the open/content packets are handled, on the same thread before the next frame.
  
  ---
  
  ## 2. HUD Engine (fork report; V1 and V4 re-verified in code)
  
  ### Contract violations
  - **H-V1. CRITICAL, rule 3, default on: hotbar and static layer keys only recompute on tick frames.**
    - `RetainedHudCache.java:646-667`: `hudTick != lastHotbarFpTick` / `lastStaticFpTick`, where `hudTick = Hud.tickCount` (`:635`).
    - Vanilla processes packets every frame (`runTick`), and the scroll wheel calls `setSelectedSlot` straight from input (`MouseHandler.onScroll:200-201`).
    - So these show **0-50 ms late** (up to 11 frames at 240 FPS): health, absorption, food, XP, armor, hotbar items/counts/durability, cooldown start, **selected slot from scrolling**, action bar, title, chat, scoreboard, boss bar, effects, and attached mod elements (probed once per tick, `:1766`, `:2003`).
    - The Engineer layer has the same gate: STATIC and SLOW tiers only on a tick (`EngineerHudCache.kt:298`), FAST capped to 60 Hz (`FRAME_NS`, `:34`, `:240-246`).
    - The "HUD Caching ... no delay" description (`AeternaModule.kt:56`) is false.
    - Fix: evaluate every key term every frame (field reads, microseconds) and probe attached elements every frame through the content hash.
  - **H-V2. HIGH: one layer per frame** (`pickLayerToRebuild`, `:541-556`; ties go to the lower index).
    - A FAST Engineer layer that changes every frame (dungeon timers) wins every tie, so static changes (chat, scoreboard, action bar) show at least one frame late.
    - Short bypasses (F1, warp, loading screens, HUD editor) call `invalidateAll()` every frame (`:588`), and level, scale or resize changes destroy or invalidate the targets (`:612-630`). `hasContent` gates blitting with no live fallback (`:1319-1329`; `HudRetainedCacheMixin:148-161`).
    - Result: chat, scoreboard, boss bar and effects are **missing for about 4 frames** after every F1, warp, dungeon entry or resize.
    - Zero-latency architecture:
      1. Capture every dirty layer in the frame it becomes dirty, then composite once.
      2. If a budget is ever wanted, a layer not captured this frame is drawn live through the vanilla path, never stale or empty.
      3. Stop invalidating on short bypasses.
    - This contradicts AGENTS.md rule 6 and the test that pins it, so it needs owner sign-off.
  - **H-V3. HIGH: volatile captures freeze.**
    - Glint, animated items, §k text and picture-in-picture are marked volatile (`GuiContentHasher` `:188-191`, `:229-231`, `:123-126`), which only forces a flush when captured. Nothing re-dirties the layer on the next frame.
    - So the hotbar enchant glint freezes, and §k in the M7 boss bar and chat stops rolling.
    - Fix: a volatile layer stays dirty until a capture comes back non-volatile, with sub-layers (P2) to keep that cheap.
  - **H-V4. HIGH, rule 2, default on: the crosshair is not vanilla.**
    - `HudCrosshairMixin.java:29-52` cancels `extractCrosshair` whenever Inverted Crosshair is off (the default, `AeternaModule.kt:60`) and draws a solid `GUI_TEXTURED` sprite.
    - This loses the inverting blend and **removes the vanilla attack-cooldown indicator under the crosshair entirely**, which the description doesn't mention.
    - Fix: default to vanilla, and bake only when the crosshair is provably static.
  - **H-V5. HIGH/MEDIUM: partial-tick and clock animations quantized to 20 Hz or frozen.**
    - Title fade (`:136-144`) and action-bar fade, plus the "now playing" hue, which is frozen (`:128-130`).
    - Hotbar pop squeeze (`:1813`).
    - Cooldown sweep: rounding differs from vanilla (`:1815-1817`), and the attack indicator key uses `*16` where vanilla draws `*19` (`:1760`).
    - Boss bar 100 ms lerp is sampled once per tick (`:1996`).
    - Fix: hash the drawn quantities, computed every frame with vanilla's delta and millis.
  - **H-V6. MEDIUM-HIGH: blit UV resampling.**
    - Blit UVs use `guiWidth()`, which is ceil(width/scale) (`:1119-1122`, `:1242-1245`).
    - At 2560x1440 with scale 6, content shifts up to 2 px and columns are duplicated with NEAREST filtering. The composite resamples a second time.
    - Fix: use `x*guiScale/width`.
  - **H-V7. HIGH when any mod HUD is attached under SLEEP: third-party cadence is a heuristic.**
    - Content that changes between ticks shows 0-50 ms late until the probe notices (`ThirdPartyCadence.java:66-131`; probe at most once per 20 ticks; volatile content forced to 20 Hz at `:100-102`).
    - Fix: extract every frame and flush only when the hash changes.
  - **H-V8. MEDIUM: effects and boss bar z-order.** They are drawn in the static capture, blitted at the scoreboard slot (`HudRetainedCacheMixin:148-191`), so they land above the sleep fade, mod HUDs and Engineer HUDs. That differs from vanilla and from HUD Caching off.
  - **H-V9. MEDIUM: missing key inputs.**
    - Hearts key uses `isFreezing` instead of `isFullyFrozen` (`:1692`).
    - Air bubbles ignore `isEyeInFluid` (`:1724`).
    - Boss bar color and overlay are not keyed (`:1993-1999`).
    - Effect order and `showsActiveEffects` are not keyed.
    - Locator bar, jump bar, XP display start and spectator GUI are not keyed.
    - Chat options are not keyed.
  - **H-V10. MEDIUM, rule 5: guessed constants not on the overlay or in config.** `FRAME_NS` 60 Hz, `VOLATILE_WINDOW_TICKS` 40, `SLOW_CADENCE_TICKS` 8 (`EngineerHudCache.kt:34-37`), the chat window 179..205 (`:1978`), and the `*16` quantizations.
  
  There are no rule-1 issues in the HUD Engine: the version mixins only read, at RETURN.
  
  ### Bugs
  - **H-B1. MEDIUM:** three parallel version counters for the same scoreboard and tab handlers (`ScoreboardLines`, `adr.HudVersions`, `aeterna.gui.HudVersions`), with coverage drifting between them. ADR's tab counter misses `handleTabListCustomisation`.
  - **H-B2. LOW:** `HudVersions.cooldowns` is never read except by telemetry; `HudVersions.hotbar` is only a tripwire.
  - **H-B3. LOW:** leaks across world swaps: `tabFpObjective` (`:2172`), `SLOT_STACK` (`:1667`), `lastFpScreen`.
  - **H-B4. LOW:** the attached probe runs other mods' elements twice per tick (`:1873-1877`).
  - **H-B5. LOW:** non-atomic `overlay++` reachable from a packet thread (`LeapMenu.kt:259`).
  - **H-B6. LOW:** the 20-chat-line limit is hardcoded (`:1975`).
  
  ### Performance reworks
  - **P1:** keep layer contents across short bypasses (also fixes H-V2's missing parts).
  - **P2:** split static and hotbar into per-element sub-layers. Today every action-bar change re-flushes all of chat, and heart animation re-flushes all 10 items. This also fixes H-V3 and H-V8.
  - **P3:** drop non-drawn key terms: `hurtTime` (`:1698`), and raw vehicle-health bits (use ceil instead).
  - **P4:** re-measure whether the composite still pays off now that blits are tiled.
  
  ---
  
  ## 3. GUI (fork report; V1 re-verified in code)
  
  ### Contract violations
  - **G-V1. HIGH, default on, live in the TEST instance: double glint with Polydium.**
    - The `GuiItemAtlasBatchMixin.java:63-74` `@Redirect` replaces `drawToSlot`, and the flush (`:95-150`) never calls it.
    - That skips Polydium's `@WrapMethod` on `drawToSlot`, which strips the foil from the cached cell. The result is a frozen baked glint under Polydium's live glint on every enchanted item in menus and the hotbar.
    - The TEST instance has `polydium.json` `guiItemGlint: true`.
    - Fix: keep calling the real `drawToSlot` per item, and wrap its `prepareFrame`/`createRenderPass` so it only queues the submit.
  - **G-V3. HIGH, default on: Better Party Finder tooltip stuck on "(Loading...)" while hovered.**
    - The async fetch bumps `fetches` (`BetterPartyFinder.kt:378`) but never `TooltipCache.bumpEpoch()`. `TooltipCache.hit` (`TooltipCache.java:102-105`) keeps the old lines until the hover or a modifier key changes.
    - Fix: a version per tooltip contributor, mixed into the key.
  - **G-V2. MEDIUM, rule 2, no toggle: §k is ASCII-only.** `ScreenTweaksObfuscatedMixin.java:18-23` → `ObfuscatedGlyphs.pick` (`:26-46`) picks only printable ASCII (33-126), so every obfuscated string looks different from vanilla.
    - Fix: precompute vanilla's full same-width pool at reload, and add a toggle.
  - **G-V4. LOW-MEDIUM, forced on: GuiItemCache ignores model inputs other than components.**
    - `GuiItemCache.java:64-128` and `:288-302` ignore cooldown, count, carried, keybind, selected and local-time model properties.
    - Detection is an async text scan (`:130-165`).
    - Fix: classify every item's baked model at resource reload.
  
  ### Bugs
  - **G-B1. MEDIUM:** the atlas batch drops vanilla's per-cell scissor, so oversized models not flagged `isOversizedInGui` bleed into cached neighbours (`GuiItemAtlasBatchMixin.java:104-144`).
  - **G-B2. MEDIUM:** TooltipCache statics (`:22-29`; `clear()` has no caller) and SlotPlan's `frameScreen`/Deco refs (`SlotPlan.kt:54-56`, `:102-103`) keep the last screen alive, and through it LocalPlayer and the ClientLevel, across world swaps.
  - **G-B3. LOW-MEDIUM:** a `hide` provider cancels `extractSlot` at HEAD (`SlotPlan.kt:152`), so the TAIL "over" ops never draw (Item Protection outline, book labels, Search Bar).
  - **G-B4. LOW:** provider epochs miss inputs (Item Protection `lockedSlots.size`).
  - **G-B5. LOW:** `ItemWorth.ensureFresh` only runs when the tooltip rebuilds.
  - **G-B6. LOW:** `ContainerTooltipCacheMixin` uses exclusive `@Redirect`s.
  
  Verified fine: component-version bumps, SlotPlan in-place change detection, PostGuard exactness, EventReuse not used on screen events, and GuiTextCache disabled under Polydium.
  
  ### Performance reworks
  - One epoch per SlotPlan provider (an InvincibilityTimer cooldown re-plans all 9 providers 20 times a second).
  - One command encoder for the atlas clears.
  - Static predicates instead of capturing lambdas in GuiItemCache.
  
  ---
  
  ## Ranked list (all scopes)
  1. **H-V1 CRITICAL:** tick-gated HUD keys, including the Engineer tiers and attached probes. 0-50 ms late, including the scroll-wheel slot. On by default.
  2. **H-V2 HIGH:** one layer per frame and the tie-break, plus about 4 frames of missing chat and scoreboard after every F1, warp or resize.
  3. **G-V1 HIGH:** atlas batch bypasses Polydium's glint handling (double, frozen glint, live in TEST).
  4. **H-V4 HIGH:** default crosshair is not vanilla and drops the attack indicator.
  5. **H-V3 HIGH:** volatile HUD content frozen (glint, §k boss bar).
  6. **G-V3 HIGH:** Party Finder tooltip stuck on "(Loading...)".
  7. **M1 HIGH (opt-in):** Instant cursor breaks No Cursor Reset and drops motion, so a click can hit a different slot. Its claimed benefit is about zero.
  8. **H-V6 MEDIUM-HIGH:** blit UV resampling at resolutions not divisible by the GUI scale.
  9. **H-V5:** 20 Hz fades, pop, cooldown sweep and boss bar.
  10. **H-V7:** third-party cadence heuristic.
  11. **G-V2:** ASCII-only §k.
  12. **G-B1:** atlas scissor dropped.
  13. **G-B2:** screen and ClientLevel leak.
  14. **H-V9:** missing key inputs.
  15. **H-V8:** effects and boss bar z-order.
  16. **M3:** the dedup / ADM triple-inject cleanup.
  17. **M2:** no telemetry; C is unmeasured.
  18. **H-V10:** guessed constants not on the overlay or in config.
  19. **H-B1:** duplicate version counters.
  20. **G-V4:** GuiItemCache model inputs.
  21. **G-B3:** hidden slots lose "over" decorations.
  22. **M5:** forced network tweaks with no A/B.
  23. **The rest:** LOW items in each section.
  
  Owner decisions needed:
  - H-V2 conflicts with AGENTS.md rule 6.
  - Packet late-latch would retime replies under rule 1.
  - Whether to remove Menu Cursor Instant once C is measured.
  
  Files: `src/aeterna/mixin/MouseHandlerLatencyMixin.java`, `src/aeterna/mixin/MinecraftLatencyMixin.java`, `src/aeterna/mixin/InputConstantsMouseMixin.java`, `src/aeterna/latency/VirtualGuiCursor.java`, `src/aeterna/latency/MouseModeState.java`, `src/adm/mixin/mixins/MouseHandlerMixin.java`, `src/performance/AeternaModule.kt`, `src/aeterna/gui/RetainedHudCache.java`, `src/aeterna/mixin/HudCrosshairMixin.java`, `src/aeterna/mixin/GuiItemAtlasBatchMixin.java`, `src/aeterna/gui/TooltipCache.java`, `src/gui/SlotPlan.kt` (all under `C:\Users\jonah\Documents\engineerClient\`). The decompiled vanilla classes are in `C:\Users\jonah\AppData\Local\Temp\claude\s\534947033468\scratchpad\dec\`.
