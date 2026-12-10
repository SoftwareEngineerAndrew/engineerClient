# IDEAS_LATENCY: latency map and new latency ideas (Agent L, read-only research)

Date: 2026-12-10.

Repo: HEAD `39c47aea`. The working tree is dirty, so every repo line number below was re-read just before writing.

Stack:
- Minecraft 26.3, RenderPearl Vulkan, SDL3.
- Sodium 0.9.4.
- Polydium 1.4.37.
- Particle Core 0.3.3: `asynchronousTicking=true`, `cullingBehavior=AGGRESSIVE`.
- OBE 1.2.17.
- BadOptimizations 3.0.1.
- Lithium 0.26.5, ModernFix, MoreCulling.
- OneConfig 1.11.1, PolyCompose 3.1.4.
- BorderlessFullscreen 2.5.1 (`fullscreenfix`).

Dumps (script-filtered only): `aeterna-prof-1208-174745`, `1208-191259`, `1209-231850`, `1210-085521`, `1210-085842` (dungeon) and `1210-090154`.

Notation:
- `Class#method(desc)` plus `@N` means bytecode offset N in that method. All were verified with `javap` against `minecraft-client.jar` (26.3) and the extracted mod jars.
- "φ" means tick phase: the time from server data arriving to the next client tick.

## Executive summary

1. Frames take 0.53–0.80 ms, so the render path adds under 1 ms. Players see latency from tick quantisation instead. φ averages 15.6–17.9 ms (p90 37–40 ms, max 51–65 ms). On top of that, vanilla starts several animations one whole tick after their trigger ("dead ticks").
2. **23 new ideas counted (L01–L23). The brief asked for at least 25, so I am two short.** Everything else I found is already planned, already in an earlier audit, rejected by the contract, or would be padding (section 7).
3. **CRITICAL (our engine): L01.** The tab layer checks player skins only once per gui tick. A skin that finishes loading appears up to 50 ms after vanilla would show it.
4. Our HUD caches also miss changes that come from neither packets nor ticks:
   - L17: leap, EE, relic and recore highlights after you close a screen yourself;
   - L18: Melody websocket rows;
   - L08: features that process packets at `TickEvent.End` (CritHighlights ice freeze, Arrows poison count, Simon Says skip chain).
5. Best default-on candidates. All send no packets and look the same, just start earlier:
   - L20: the camera height starts moving one tick late on every sneak (EC Instant Sneak too);
   - L02: swing dead tick (50 ms for you, φ+50 ms for others);
   - L03: held-item swap;
   - L04: item-name popup;
   - L16: F5 at key-press time.
6. Settings, L12: `inactivityFpsLimit:"afk"` drops to 30 FPS after 60 s with no input (10 FPS after 10 min). That adds about 16.7 ms to everything while you wait or spectate.
7. Audio is the least-measured path. Measure before tuning:
   - L11: OpenAL Soft runs at defaults (no ALC_REFRESH);
   - L10: the first play of each sound waits for decoding;
   - L09: the sound listener is one frame stale.
8. Opt-in visible changes:
   - L13: instant boss bar (removes the 100 ms lerp);
   - L21: instant title fade-in;
   - L14: MAILBOX present mode for vsync users;
   - L15: show pending inputs early;
   - L22: own-arrow ghost from EC's existing ArrowFlight model;
   - L07: look-ahead for entities that spawn with velocity.
9. **Third-party contract flag.** Polydium's `hideLevelLoadingScreen` (on) zeroes vanilla's 500 ms close delay inside `isLevelReady`. As a result `ServerboundPlayerLoadedPacket` and the player's first movement packets go out about 500 ms earlier than vanilla (section 4).
10. Top 3 by gain per cost: L01 (contract fix, S), L20 (S), L12 (S, settings only).

## 1. Latency map

### 1.1 Frame and tick skeleton (vanilla 26.3 with our mixins)

**`Minecraft#run`**
- @87 `RenderSystem.pollEvents(SDLEventHandler)`.
  - EC wraps this for profiling only: `src/aeterna/mixin/MinecraftLatencyMixin.java:73-88`.
  - Mouse motion goes through `Minecraft.execute(lambda)` and runs inline. On the main thread, `ReentrantBlockableEventLoop#scheduleExecutables()` (= `runningTask() || !isSameThread()`) is false. It reaches `MouseHandler#onMove(JDDDD)`.

**`Minecraft#runTick(Z)V`**
- @89 `advanceGameTime`.
- @124 `PacketProcessor.processQueuedPackets()`: polls and handles packets until the queue is empty.
- @137 `runAllTasks`: `mc.execute` tasks posted from netty, run in the same frame.
- @219 `TextureManager.tick`.
- @231–304 the tick loop, with `tick()` at @258.
- @387 `SoundManager#updateSource(Camera)`.
- @403 `MouseHandler#handleAccumulatedMovement()`.
- @457 `renderFrame`.

**`Minecraft#tick()V`**
- @82 `MultiPlayerGameMode.tick` (calls `ensureHasSentCarriedItem`).
- @93 `pick`.
- @124 `Gui.tick`: the private `Hud#tick()` and the screen tick.
- @174 `handleKeybinds`.
- @221 `GameRenderer.tick`: `Camera#tick` at @37 and the first-person hands.
- @237 `tickEntities`.
- @253 `tickBlockEntities`.
- @286 `LocalPlayer.sendChanges`.
- @324 `SoundManager.tick`.
- @405 `ClientLevel.tick`.
- @517 `animateTick`.
- @547 `ParticleEngine.tick`.
- @596 `Connection.tick`. Connection#tick @22 calls `TickablePacketListener.tick`, which is `ClientPacketListener#tick`.

**`Minecraft#renderFrame(Z)V`**
- @195 `acquireNextTexture`.
- @253 `advanceRealTime`.
- @336 `Gui.update`.
- @361 `ClientLevel.update` (polls light updates and runs `LevelLightEngine.runLightUpdates` every frame).
- @372 `GameRenderer.update`, which calls `Camera.update(DeltaTracker)` at its @18.
- @388 `pick`.
- @426 `GameRenderer.extract`.
- @500 `render`.
- @606 blit.
- @686 `CommandEncoder.submit`.
- @716 `present`.
- @788 `FramerateLimiter.limitDisplayFPS(I)`. This sleeps after present and before the next poll, so it is a pre-input sleep.

**Hop classes and what each costs:**

| Class | Path | Added latency |
|---|---|---|
| Same-frame | netty arrival → next drain @124 → extract @426 → submit @686 → present @716 | queueWait avg 384–610 µs (one frame), plus the frame itself (0.53–0.80 ms) |
| Next-tick | Same-frame, plus waiting for the next `tick()` | φ: avg 15.6–17.9 ms, p90 37–40, max 51–65 |
| Dead-tick | Next-tick, plus one more tick before the curve moves | φ + 50 ms |
| Key input | event → pollEvents → KeyMapping → `handleKeybinds` @174 of the next tick | avg 25 ms (uniform over the 50 ms tick) |
| Mouse turn | event → pollEvents @87 → @403 → camera @372 of the same frame | about 1 frame. Planned "mouse late-latch" build. |
| Sound | drain → `SoundEngine.play` → executor hop → (first play only: decode) → OpenAL mix period → device buffer | see L09–L11 |

### 1.2 Network intake

- **Netty thread.** `Connection.channelRead0` runs EC's `ConnectionMixin` first (`src/adm/mixin/mixins/ConnectionMixin.java:23-27`):
  - `ServerUtils.onPacket(packet)`;
  - then `PacketEvent.Receive` is posted on the netty thread;
  - then vanilla enqueues the packet for the main thread.
  - EC netty listeners therefore sit on the critical path. They are not timed. Rejected as an idea (gain unknown and probably µs; instrumentation only).
- **Main thread.** The drain runs once per frame at runTick @124 and empties the queue.
  - queueWait avg 384–610 µs, about one frame at 0.53–0.80 ms.
  - queueWait max 13.5–109.7 ms. The worst values come from frames 130/129 ms long, whose `tasks` phase was a resource reload triggered by a settings change in AdmClickGui (`ctx: AdmClickGui`, events `levelExtractor.allChanged`, `sodium.reload`). That is not gameplay.
- **Main-thread handling cost** (`topPackets`, dungeon dump):
  - SystemChat avg 143 µs (max 2.1 ms);
  - Commands 459 µs;
  - Bundle 27 µs (max 4.77 ms);
  - LevelChunkWithLight 58 µs.
  - The worst drain frame was 27.4 ms (`framePhases.packets` max, 1210-085842).
- **Bundles.** Sub-packets are handled on the main thread (`ClientPacketListenerMixin.wrapPacketHandle`).
- **No new idea.** Every alternative (a draining budget, early or late drain, phase-locking ticks) retimes handling and replies, so it breaks rule 1 (section 7).

### 1.3 Per packet type: shown in the drain frame, at the next tick, or via a lerp

| Packet | Handler effect | First visible |
|---|---|---|
| Entity move / position sync / head rotation | interpolation target set at drain; motion steps from the next tick | φ, then a 2–3 tick lerp. Planned build; facts in section 8. |
| AddEntity (mob) | `Entity#recreateFromPacket` → `snapTo` @45 (→ `setOldPosAndRot` @21) | next frame |
| AddEntity (projectile, drop, orb, firework, falling block) | `setDeltaMovement` @66, but xo == x until the first tick | stands still for φ (**L07**) |
| AddEntity (lightning bolt) | bolt renders next frame; sounds and flash happen in `LightningBolt#tick` | φ (**L05**) |
| Swing (`handleSwingAnimation`) | `SwingState#startIfAble` at drain; the first tick yields 0 | φ + 50 ms (**L02**) |
| SetEntityData (health 0) | red overlay next frame; `deathTime` grows in `tickDeath` | tilt starts after φ (**L06**) |
| SetEntityData (other), equipment, remove | applied at drain | next frame |
| Hurt animation / damage event | `hurtTime` set at drain | next frame |
| TakeItemEntity | item removed at drain; pickup particle added at the next tick | earlier audit #4 (not counted) |
| LevelParticles / explosion particles | particle queue drained in `ParticleEngine.tick` | next tick, earlier audit #4 (not counted) |
| Sound | `SoundEngine#play` at drain → async channel; first play decodes | **L09–L11** |
| BlockUpdate / SectionBlocks | `setBlock` at drain → Sodium rebuild with `chunk_build_defer_mode` ONE_FRAME | planned block-update lane |
| BlockEvent (chest) | `ChestLidController#shouldBeOpen` at drain; `tickLid` per tick | φ (**L23**) |
| PlayerPosition (teleport self) | `setPos` @87, `setOldPosAndRot` @166, accept-teleport reply @73–76 | next frame |
| SetEntityMotion (self) | applied by player physics at the next tick | φ. Rejected: a visual pre-move does not match. |
| SetHeldSlot | hotbar highlight next frame; hand swap at the next tick | φ (**L03**) |
| SystemChat / action bar | chat lines keyed per frame (`HudKeys.java:694`); action bar at full alpha at once | next frame |
| Title | ramps in over `fadeIn` ticks (`HudKeys.java:134`) | fade-in (**L21**) |
| BossEvent | `LerpingBossEvent#getProgress()F` runs a 100 ms real-time lerp | 100 ms to the target value (**L13**) |
| Scores / teams / objectives / tab info / header | `HudPacketVersionMixin.java:20-34` bumps the versions | next frame. Skins excepted (**L01**). |
| MapItemData | EC `MapScan` via `mc.execute` → runAllTasks @137 | same frame |
| Container open / content / slot | screen updates next frame | planned Menu Cursor (cursor release cost) |
| Level-load completion | `LevelLoadingScreen#tick` at the next `Gui.tick` after `tickClientLoad` | one extra tick (**L19**) |

### 1.4 Information hidden until the next client tick

The worst case is 50 ms plus frame quantisation (≤0.8 ms now). Measured φ: avg 15.55–17.9 ms, p90 ≤37–40 ms, max 51–64.9 ms (`netLatency.tickPhase`, all dumps).

| Mechanism | Where it waits | Extra delay | Idea |
|---|---|---|---|
| Swing curve | `SwingState#tick()V` (first tick after start yields 0) | 1 tick (local), φ+1 tick (remote) | L02 |
| Hand swap | `FirstPersonHandsAndItems#tick` in `GameRenderer.tick` @221 | avg 25 ms (scroll), φ (server) | L03 |
| Item-name popup | private `Hud#tick()` @111–210 runs at @124, before `handleKeybinds` @174 | 1 tick (number keys), avg 25 ms (scroll) | L04 |
| Lightning sound and flash | `LightningBolt#tick` (`life==2` @69/@111, `setSkyFlashTime` @408) | φ | L05 |
| Death tilt | `LivingEntity#tickDeath` (from `baseTick` @509) | φ | L06 |
| Velocity spawn | first `tick` moves xo→x | φ | L07 |
| EC feature post-processing | `TickEvent.End` handlers | φ | L08 |
| Loading screen close | `LevelLoadingScreen#tick` @32/@39 at the next @124 | 1 tick (+φ to the ready tick) | L19 |
| Camera eye height | `Camera#tick` @37 in `GameRenderer.tick` @221, before `tickEntities` @237 | 1 tick | L20 |
| Chest lid | `ChestBlockEntity#lidAnimateTick` @4 in `tickBlockEntities` @253 | φ | L23 |
| Particles / pickup particle | `ParticleEngine.tick` @547 | φ | earlier audit #4 |
| Mob motion and head | interpolation steps per tick | φ + lerp | planned |

### 1.5 Render pipeline

**Frames in flight: 2.** `VulkanCommandEncoder.submit` calls `awaitSubmitCompletion(currentSubmitIndex - 2)`. The wait costs only 15–38 µs per frame, so the GPU is never the limit (`driverSync`).

**Present mode.** Owner runs `enableVsync:false`, which gives IMMEDIATE with 4 images at 2561x1440.
- `VulkanGpuSurface.configure`: minImageCount = max(3, caps.min).
- `com.mojang.renderpearl.api.device.GpuSurface$PresentMode`: `PRESENT_MODES_VSYNC=[FIFO]`, `NO_VSYNC=[IMMEDIATE, MAILBOX, FIFO]`.
- The GPU also supports FIFO_RELAXED.

**Polydium PresentThread.**
- 96–99% of presents run on the worker, at 90–100 µs per call.
- The handoff costs 0.75–1.9 µs.
- semWait is about 122–133 µs per call, off the main thread.
- Result: the stack is CPU-bound with essentially no queue depth.

**Acquire placement.** `acquireNextTexture` @195 comes after input sampling @403 and before extract @426. With IMMEDIATE it never blocks. Under FIFO it can block between input and extract. Polydium defers acquire only when uncapped. Recorded for the planned low-latency mode (section 8).

**Limiter.** `FramerateLimiter.limitDisplayFPS` @788 runs after present: sleep, then spin with a 500 µs safety buffer. It is already a pre-input sleep, which is the right place. `maxFps:260` means unlimited.

**DWM.** `fullscreenfix` runs with `exclusiveFullscreen:false`. It rejected `true` on 2026-11-21 (`fullscreenfix_error_2026-11-21_04-40-55.log`). The swapchain is 2561 px wide on a 2560 display. This is earlier audit #2 (not counted); the facts are in section 8.

**Third-party paths checked, no added latency:**
- Polydium:
  - EntityStateReuse: extract still runs every frame.
  - NameTagReuse: reuses only when content is equal.
  - CullBoxMemo.
  - MixinHideTitleFade: title screen only.
  - TaskWakeCoalesce.
  - GuiItemBake: re-bakes per texture tick, like vanilla.
  - DeferredSky: same frame.
  - FramePath.
  - ParticleTickOverlap: `MixinParticleTickOverlap.polydium$finishPendingTick` calls `ParticleTickOverlap.complete()` at the HEAD of `ParticleEngine` `tick`, `extract`, `setLevel`, `clearParticles` and `countParticles`, so the async tick is joined before extract.
  - Reflex (VK_NV_low_latency2) is not active. `MixinVulkanReflex` and `ReflexVulkan` are named in `mixins.polydium.json`, but the classes are absent from the 1.4.37 jar, and `config/reflex.json` (41 B) is an orphan.
- OBE: skulls with player profiles render through vanilla (`SkullBlockEntityMixin.obe$isDynamicTexture`); known textures are baked.

### 1.6 Our engines: contract audit (any cache that shows something later than vanilla is CRITICAL)

**Violations or late paths found:**
- L01: tab layer skin identity.
- L17: overlay activity misses screens closed at event time.
- L18: `oncePerTick` HUD fed by a websocket.
- L08: features that post-process packets at `TickEvent.End`.
- EC mirrors of vanilla dead ticks:
  - ItemAnimations swing (L02);
  - Instant Swap (L03);
  - Instant/Fast Sneak (L20).

**Verified clean (each cites what keeps it vanilla-timed):**
- Chat: per-frame key with line identity, count, scroll and chat queue size (`HudKeys.java:694`).
- Action bar and title: alpha computed per frame with partial tick (`HudKeys.java:120`, `:134`).
- Hotbar: selected slot per frame (`HudKeys.java:371`).
- Boss bar: per frame (`HudKeys.java:678`).
- Sidebar and tab: versions bumped by score, team and player-info packets (`HudPacketVersionMixin.java:20-34`). Tab visibility is per frame (`RetainedHudCache.java:1960-1987`).
- Vignette: keyed on tick inputs (`RetainedHudCache.java:1895-1925`; 333,952 replays vs 3,590 recomputes).
- Camera-overlay plan: tick and packet inputs (`RetainedHudCache.java:1849`).
- RenderStateCache: replays only when the state equals last frame's; a skin change forces the live path (`RenderStateCache.java:103`).
- EC hide cache: per tick + packets + settings (`SpatialVisibilityCache.java:50-54`, `:247`). The invariant "camera, partial-tick or clock rules must bypass the per-tick cache" is documented at `src/culling/EntityVisibilityBridge.kt:117-118`.
- GUI item caches: dynamic models (bow pull, compass, clock) resolve live (`ItemAppearanceCache.java:32`, `GuiItemCache.java:149`).
- LevelSwapCoalescer: the swap lands in the same frame.
- Event-driven features: `mc.execute` runs at @137, the same frame. Covers DungeonListener, BloodCamp, MapScan, WitherDragons, BossDead and Sounds.
- Server-tick values: `serverTickWhile` is exact for TickTimers, Ragnarock (`:44`), StunTimer (`:28`) and Rabbits (`:30`).
- PlayerDisplay: per-frame hashes.
- Terminals: `TerminalHandler.tick` (`:115`) only reverts clicks the server never answered.

### 1.7 Packet-neutral prediction (visually identical in steady state)

**Same curves, started at the event time** (render-only; logic ticks unchanged):
- L02 swing;
- L05 lightning;
- L06 death tilt;
- L20 camera height;
- L23 chest lid;
- L03/L04 swap and popup.

**Real state change with no packet path:** L16 (F5).

**Opt-in previews that can mispredict:** L07, L15, L22.

**Rejected:** hurt-flash prediction, camera extrapolation, knockback pre-move (section 7).

## 2. Ideas

### L01: Tab list polls skin identity once per gui tick (CRITICAL, EC, on by default)

**Evidence**
- `src/aeterna/gui/RetainedHudCache.java:1989-2031` (`tabFingerprint`) returns the cached hash while `guiTick`, `HudVersions.tab`, width and objective are unchanged (`:1990-1993`). Skin identities are mixed in only on a recompute (`:2008-2016`).
- Vanilla `PlayerTabOverlay#extractRenderState` @1003 calls `PlayerInfo#getSkin()` every frame. `PlayerInfo.skinLookup` comes from `SkinManager#createLookup(Lcom/mojang/authlib/GameProfile;Z)Ljava/util/function/Supplier;`, which returns the future's value once it is done. Vanilla therefore shows the skin the frame after the download completes.
- Skin completion is not a packet, so `HudPacketVersionMixin` never bumps for it.
- One more input outside the tab version: `AvatarRenderer.isPlayerUpsideDown` via `ClientLevel#getPlayerByUUID` (@975–987). This only affects players named Dinnerbone or Grumm.
- Dumps: `hudWave.counters.tabFrames=0` and `tabSkinChanges=0` everywhere; the tab list was never held open while profiling. The path is verified by code only.

**Effect.** While Tab is held, a head icon whose skin finishes loading updates up to 50 ms late (avg 25 ms).

**Gain.** Avg 25 ms, max 50 ms: one gui-tick poll period.

**End architecture: event-driven skin epoch.**
1. `@ModifyReturnValue` on `net.minecraft.client.resources.SkinManager#get(Lcom/mojang/authlib/GameProfile;)Ljava/util/concurrent/CompletableFuture;` attaches `whenComplete((v, t) -> HudVersions.bumpTabSkin())`. This only increments a volatile int, so it is safe on any thread.
2. `tabFingerprint` mixes `HudVersions.tabSkin`, read every frame.
3. Delete the per-tick player loop (`:2012-2016`). This also removes O(players) work each tick.
4. Add an overlay counter `TAB_SKIN_EPOCH_BUMPS`.

Allocation: one completion stage per lookup, none per frame.

**Contract.** No packets. It shows exactly what vanilla shows and removes added latency, so it is a required fix under rule 3. On by default.

**Risks**
- `whenComplete` runs on the skin download thread; it must only touch the counter.
- A future that has already completed bumps immediately, which is harmless.
- The epoch only ever grows (it is compared for equality), so no reset is needed on world swap.
- Polydium and OneConfig do not touch SkinManager.

**Cost.** S.

### L02: Swing dead tick (vanilla SwingState; EC ItemAnimations copies it)

**Evidence: vanilla**
- `LivingEntity$SwingState#start(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;I)V` resets old=0, anim=0, ticks=0.
- `#tick()V` sets old=anim, then anim=min(ticks/duration, 1), then ticks++.
- `#getAnimation(F)F` returns lerp(partial, old, anim).
- It is ticked from `LivingEntity.baseTick` @0–4 (`tickEntities` @237).
- So the first tick after a start yields 0 again, and motion begins one full tick later.
  - **Your own swing:** the click is handled at @174, and the same tick's @237 still yields 0.
  - **Other entities:** `ClientPacketListener#handleSwingAnimation(Lnet/minecraft/network/protocol/game/ClientboundSwingAnimationPacket;)V` → `LivingEntity#swing(...)Z` → `startIfAble` at drain. Motion starts at the second tick after the drain.

**Evidence: EC**
- `src/render/ItemAnimations.kt:141-161` copies the dead tick: `swingAge = -1` at `:145`, `++swingAge` at `:157`, phase computed at `:161`.
- It is fed from `src/mixin/HeldItemSwingMixin.java:15`, at the HEAD of `swing(...)Z`.

**Effect.** Your swing starts 50 ms after the click is processed. Teammates' and mobs' swings start φ+50 ms after their packet.

**Gain**
- Your own swing: exactly 50 ms.
- Remote swings: avg 66–68 ms, p90 87–90 ms (φ statistics + 50).

**End architecture: event-anchored animation clock.** This clock is shared with L05, L06, L20 and L23.
1. `@Inject(TAIL)` on `SwingState#start(...)V` records the start time in tick units: game ticks + partial at the event, using drain time for remote swings.
2. `@ModifyReturnValue` on `SwingState#getAnimation(F)F` returns clamp((nowTicks − startTicks)/duration, 0, 1). The curve is the same; it just starts 1 tick earlier for you, and φ+1 tick earlier for others.
3. `ticks` stays untouched for gameplay logic: the re-swing rule in `startIfAble` (`ticks > duration/2 || ticks <= 0`).
4. EC ItemAnimations takes the same anchor and drops its −1 step.
5. No new constants are needed.

**Contract.** SwingState is visual only. The attack cooldown is a separate field; verify by `javap` that `Player#getAttackStrengthScale(F)F` reads `attackStrengthTicker` and not SwingState. The look is identical, only earlier, so this is a default-on candidate under rule 4; owner decides.

**Risks**
- Polydium EntityStateReuse: extract still runs every frame.
- EC RenderStateCache: the swing value changes every frame, so swinging entities stay on the live path.
- A refused re-swing does not move the anchor.
- World swap: anchors are per entity.

**Cost.** M.

### L03: Held-item swap starts at the next tick (scroll or server change; EC Instant Swap too)

**Evidence**
- `MouseHandler#onScroll` sets the slot at its @401, which is event time.
- `FirstPersonHandsAndItems#tick(Lnet/minecraft/client/player/LocalPlayer;)V` runs in `GameRenderer.tick` (@221 of `Minecraft.tick`):
  - when the item changed, the target height is 0;
  - height changes are clamped to ±0.4 per tick (@150–191);
  - the item swaps once height < 0.1 (@195–221).
- Server-side changes via `ClientPacketListener#handleSetHeldSlot(...)V` also wait for the next tick.
- EC Instant Swap (`src/mixin/HeldItemSwapMixin.java:24`, `@ModifyReturnValue shouldInstantlyReplaceVisibleItem`) is still evaluated inside `tick`, so the new item only appears at the next tick.

**Effect.** After a scroll, the hand starts lowering (or, with Instant Swap, the new item appears) up to 50 ms late. A server-forced swap is φ late.

**Gain.** Scroll: avg 25 ms, max 50 ms (uniform scroll phase). Server change: φ.

**End architecture: start the swap at render time.**
- In `FirstPersonHandsAndItems#extractRenderState(Lnet/minecraft/client/player/LocalPlayer;FLnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V`, detect each frame that `getMainHandItem()` differs from `mainHandItem`. Start the 0.4/tick ramp from that frame's time, and hand over to the tick logic with an equal value at the next tick so the curve stays continuous.
- With Instant Swap on, extract renders the selected item directly.

**Contract.** Visual only. `ensureHasSentCarriedItem` reads only the inventory slot, which is unchanged. The default ramp is a default-on candidate (same curve, earlier); Instant Swap is already opt-in.

**Risks.** Continuity at the tick boundary needs a scripted scroll test. Number keys already change the slot at @174, before @221, so they are unaffected.

**Cost.** S/M.

### L04: Item-name popup waits for `Hud#tick` (one full extra tick after number keys)

**Evidence**
- The private `Hud#tick()V` writes `toolHighlightTimer` (@111/185/205) and `lastToolHighlight` (@210). `Hud#extractSelectedItemName(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V` draws from them.
- `Gui.tick` (@124) runs before `handleKeybinds` (@174), where `keyHotbarSlots` call `Inventory.setSelectedSlot` (@272).

**Effect.** After a number key, the popup appears at the next tick's @124, a whole tick later. After a scroll it appears at the next tick.

**Gain.** Number keys: 50 ms. Scroll: avg 25 ms.

**End architecture**
- At the HEAD of `extractSelectedItemName`, compare the selected stack with `lastToolHighlight` every frame using vanilla's own predicate (copy it from @111–210), and start the timer in that frame. `Hud#tick` then sees no change.
- `RetainedHudCache`: verify that the selected-name unit's key includes `toolHighlightTimer` each frame (`perFrameKeys` defaults to true).

**Contract.** Visual only. Default-on candidate.

**Risks.** OneConfig also mixes into `Hud`; use a non-destructive inject.

**Cost.** S.

### L05: Lightning thunder, impact sound and sky flash start one tick after the bolt appears

**Evidence**
- `net.minecraft.world.entity.LightningBolt.<init>` sets `life=2` (@14–15).
- `LightningBolt#tick()V`, on the client when `life==2` and not silent, calls `playLocalSound` for thunder (@69) and impact (@111), and `Level#setSkyFlashTime(I)V` (@408).
- The bolt renders from the frame after `ClientPacketListener#handleAddEntity` (the renderer does not read `life`).
- `hideLightningFlashes:false` in options.
- Hypixel use is unverified. Verify by script: count `ClientboundAddEntityPacket` with type `lightning_bolt` in 1–3 recorder runs.

**Effect.** Audio and flash lag the visible bolt by φ.

**Gain.** φ: avg 15.6–17.9 ms, p90 37–40 ms.

**End architecture.** At `ClientPacketListener#handleAddEntity(Lnet/minecraft/network/protocol/game/ClientboundAddEntityPacket;)V` TAIL, when the entity is a `LightningBolt`, run its client `life==2` branch at once and set an `@Unique` "done" flag. A HEAD check skips the branch inside `tick`, so it runs exactly once.

**Contract.** No packets. Same sounds and flash, earlier. Default-on candidate.

**Risks.** BadOptimizations lightmap caching: unverified whether the sky flash marks its cache dirty (`MixinLightmapExtractor.bo$isDirty` reads environment attributes).

**Cost.** S.

### L06: Death tilt starts at the next tick

**Evidence**
- `LivingEntityRenderer#extractRenderState` @440–457 computes `deathTime > 0 ? deathTime + partial : 0`.
- The red overlay (@282–300) is `hurtTime > 0 || deathTime > 0`.
- `deathTime` only grows in `tickDeath`, called from `baseTick` @509. Health 0 arrives at drain.

**Effect.** Mobs and teammates start tipping over φ after the death packet.

**Gain.** φ.

**End architecture**
- Use the L02 clock. In `LivingEntity#onSyncedDataUpdated` for the health accessor, record the drain time when `isDeadOrDying()` flips to true.
- In `LivingEntityRenderer#extractRenderState`, use `max(deathTime + partial, ticksSince(anchor))`. The curve is the same.
- Client removal at `deathTime == 20` stays on the tick.

**Contract.** Visual only. Default-on candidate.

**Risks**
- RenderStateCache keeps dying entities on the live path (the value changes).
- The EC "dying stand" hide rule uses health, which already updates at drain.

**Cost.** S/M.

### L07: Projectiles and drops that spawn with velocity stand still until the next tick

**Evidence**
- `Entity#recreateFromPacket(...)V` calls `snapTo(DDDFF)` @45, which calls `setOldPosAndRot` @21, then `setDeltaMovement(packet.getMovement())` @66.
- Arrows, wither skulls, dragon fireballs, item drops, XP orbs, fireworks and falling blocks keep xo == x until their first client tick moves them.

**Effect.** They appear frozen at the spawn point for avg about 16–18 ms (p90 37–40 ms).

**Gain.** φ on first motion.

**End architecture (opt-in).**
- At spawn, record the drain time.
- Until the first tick, render the position extrapolated along `deltaMovement` by (now − drain).
- After that, fade the offset to 0 over N ticks. N is a guessed constant, so it goes on the overlay and in config.
- Optionally clamp with a block-collision check.

**Contract.** Render-only, but positions differ from vanilla for about one tick. That is a visible change, so opt-in.

**Risks**
- Overshoot when something hits a wall immediately.
- Hypixel's custom arrow motion (`ArrowFlight.kt:6-7`).

**Cost.** M.

### L08: EC features that process packets at `TickEvent.End` (post-drain feature pass)

**Evidence**
- **CritHighlights.**
  - `src/dungeon/CritHighlights.kt:76` queues ICE item ids from `ClientboundAddEntityPacket` (netty).
  - `:80-104` resolves them only in `TickEvent.End`: a 5-tick window at `:91`, the `Items.ICE` check at `:97`, `freezeInFront` at `:104`.
  - Drawing is per frame (`:107`).
- **Arrows poison count.**
  - `src/skyblock/Arrows.kt:218-219` sets `poisonDirty` on `ClientboundContainerSetContentPacket`.
  - `:207-209` recounts in `TickEvent.End`.
- **Simon Says skip chain.**
  - `src/practice/SimonSaysTracker.kt:53-57` finishes skip chains at `TickEvent.End` with `serverTick(tick - 1)`.
  - Normal lamps are already applied in the drain frame via `mc.execute` (`:117`).
  - `ServerUtils.kt:46` states the tick marker is handled on the client thread. Unverified: whether `TickEvent.Server` dispatches in packet order.

**Effect.** The ice-spray crit window, the poison count and the SS skip answer each appear φ late.

**Gain.** φ per event (avg 15.6–17.9 ms, p90 37–40 ms).

**End architecture**
- **Preferred: event-driven.** Resolve a waiting CritHighlights id when its `ClientboundSetEntityDataPacket` (the item stack) is handled, and recount poison when the content packet is handled. Keep the tick only for expiry.
- **General fallback: a post-drain hook.** `@Inject` into `Minecraft#runTick(Z)V` after the `runAllTasks` call (@137) and post a once-per-frame "packets handled" event.

**Contract.** No packets. The same output, earlier. On by default (a bug-class fix).

**Risks.** Threads: `spawned` is a `ConcurrentLinkedQueue` fed on netty; resolve only on the client thread. World swap is already reset by `clear()` (`:67`).

**Cost.** S.

### L09: The sound listener uses the previous frame's camera

**Evidence**
- `Minecraft#runTick(Z)V` @387 calls `SoundManager#updateSource(Lnet/minecraft/client/Camera;)V` before `renderFrame` (@457).
- Inside `renderFrame`, `GameRenderer.update` (@372) runs `Camera.update(DeltaTracker)` (@18) for this frame.
- `SoundEngine#updateSource` posts a ListenerTransform built from the previous frame's camera to the sound executor.

**Effect.** The listener lags the picture by one frame: 0.5–0.8 ms now, 7–17 ms at 144–60 FPS. Polydium also throttles listener updates (5 ms; earlier audit row 22).

**Gain.** One frame.

**End architecture.** No-op the @387 call with `@WrapOperation`, and call `updateSource` right after `GameRenderer.update` (renderFrame @372, `shift=AFTER`). Decide together with Polydium's 5 ms throttle (row 22).

**Contract.** No packets. Pure latency cut, on by default.

**Risks.** Mixin order against Polydium's hook on the same call.

**Cost.** S.

### L10: The first play of each sound waits for an async decode

**Evidence**
- `SoundEngine#play` @478 calls `SoundBufferLibrary#getCompleteBuffer(Lnet/minecraft/resources/Identifier;)Ljava/util/concurrent/CompletableFuture;`, and `thenAccept` @488 plays when it completes.
- Only sounds marked `preload` are warmed, via `SoundBufferLibrary#preload(Ljava/util/Collection;)Ljava/util/concurrent/CompletableFuture;`.

**Effect.** The first occurrence of each Hypixel sound per session (and after every resource reload) starts late by the decode plus pool scheduling time.

**Gain.** Unmeasured. Instrument first: time play → `Channel.play`, split by cache hit and miss, as overlay counters.

**End architecture: precompute.**
- An offline script ranks the `ClientboundSoundPacket` ids that Hypixel plays in dungeons (recorder data) and ships them as a data file.
- At resource reload, `preload` that set off-thread.
- The memory budget is a tunable.

**Contract.** No packets. On by default once measured.

**Risks.** Memory for decoded PCM; some extra reload work, done off-thread.

**Cost.** M.

### L11: OpenAL device buffering at OpenAL Soft defaults

**Evidence**
- `com.mojang.blaze3d.audio.Library#createAttributes(Lorg/lwjgl/system/MemoryStack;Z)Ljava/nio/IntBuffer;` passes only these attributes:
  - 6548 (`ALC_NUM_HRTF_SPECIFIERS_SOFT`);
  - 6546 (`ALC_HRTF_SOFT`);
  - 6550 (`ALC_HRTF_ID_SOFT`);
  - 6554 (`ALC_OUTPUT_LIMITER_SOFT`=1).
- There is no `ALC_REFRESH` or period attribute, and no `alsoft.ini` exists.
- Options: `soundDevice:""`, `directionalAudio:false`.

**Effect.** Every sound carries OpenAL Soft's default mixing period × periods, plus the WASAPI shared-mode buffer.

**Gain.** Unverified; estimate 10–40 ms on all audio. Measure first:
- `ALC_SOFT_device_clock`: `alcGetInteger64vSOFT(device, ALC_DEVICE_LATENCY_SOFT)`;
- log it at init and every second in the profiler.

**End architecture.**
- If the measurement is large, add `ALC_REFRESH` (and keep the limiter) in `createAttributes` via `@ModifyReturnValue`, rebuilding the IntBuffer on the same stack.
- The refresh rate is a guessed constant, so it goes on the overlay and in config, with an underrun counter.

**Contract.** No packets, same audio. On by default only with a safe, measured value.

**Risks.** Crackle on underrun.

**Cost.** M.

### L12: AFK frame limiter (settings)

**Evidence**
- `options.txt` has `inactivityFpsLimit:"afk"`.
- `com.mojang.blaze3d.platform.FramerateLimitTracker` drops to 30 FPS after 60,000 ms with no input, and to 10 FPS after 600,000 ms.
- Only these reset the timer:
  - `KeyboardHandler#keyPress`;
  - `MouseHandler#onButton`, `#onScroll`, `#onDrop`, `#handleAccumulatedMovement`.

**Effect.** While you wait in a queue, spectate as a ghost or watch without input, each packet drain and visible change waits up to 33 ms (100 ms at 10 FPS) longer. The first input after AFK is seen at the next poll.

**Gain.** Avg +16.7 ms (30 FPS) or +50 ms (10 FPS) removed from everything while limited.

**End architecture.** Set `inactivityFpsLimit` to `minimized`, a vanilla option that throttles only when the window is iconified. No code.

**Contract.** No packets. Vanilla option. Recommendation; owner decides.

**Risks.** Power and heat while AFK.

**Cost.** S.

### L13: Boss bar lerps 100 ms toward a new value (opt-in instant)

**Evidence.** `LerpingBossEvent#getProgress()F` returns lerp(clamp((getMillis() − setTime)/100, 0, 1), progress, target), with `LERP_MILLISECONDS` = 100. HudKeys keys it every frame (`HudKeys.java:678`).

**Effect.** Boss health reaches its new value 100 ms after the packet.

**Gain.** Up to 100 ms to the final value.

**End architecture.** An opt-in `@ModifyReturnValue` on `getProgress()F` that returns the target value.

**Contract.** Visible change, so opt-in (default off).

**Risks.** None.

**Cost.** S.

### L14: Vsync users only get FIFO (opt-in MAILBOX)

**Evidence.**
- `GpuSurface$PresentMode.PRESENT_MODES_VSYNC=[FIFO]`, and the swapchain has ≥3 images.
- MAILBOX is supported on the owner's GPU (`driverSync`).
- The owner runs IMMEDIATE.

**Effect.** For vsync users, FIFO queues ready frames for up to (images − 1) refreshes. The owner sees no change.

**Gain.** About 1–2 refresh intervals for vsync users (6.9–16.7 ms each at 144–60 Hz). 0 for the owner.

**End architecture.**
- An opt-in "low-latency vsync" that offers `[MAILBOX, FIFO]`. Use `@ModifyExpressionValue` on the vsync list read in `VulkanGpuSurface.configure`. The exact read site is unverified; confirm it with `javap`.
- Fold into the planned Polydium low-latency mode if that build covers present-mode choice.

**Contract.** No packets, no tearing. Opt-in (extra GPU work).

**Risks.** Polydium PresentThread; frames rendered but never shown.

**Cost.** S/M.

### L15: Show pending inputs early (opt-in prediction)

**Evidence**
- Number keys and attack clicks take effect in `handleKeybinds` (@174), avg 25 ms after the key event.
- Doing them for real at event time would retime packets, so that is rejected:
  - `ServerboundSetCarriedItemPacket` is sent by `MultiPlayerGameMode.tick` @82 (`ensureHasSentCarriedItem`);
  - attacks also send packets.

**Effect.** The hotbar highlight, the held item and your own attack swing (on top of L02) appear avg 25 ms sooner.

**Gain.** Avg 25 ms.

**End architecture: an input-preview layer.**
1. On key and button events (`KeyboardHandler#keyPress`, `MouseHandler#onButton`), record the pending action.
2. Render-only overrides show the predicted state: the HudKeys selected slot, the item in hand, and the swing anchor.
3. When `handleKeybinds` consumes the click, drop the preview. Copy vanilla's rejections: screen open, spectator, `missTime`, highest number key wins.

**Contract.** No packets. Visible prediction, so opt-in.

**Risks**
- A one-frame mismatch when vanilla rejects the input.
- Keybind-consuming mods (OneConfig, EC).

**Cost.** M.

### L16: F5 perspective changes at the next tick

**Evidence**
- `Minecraft#handleKeybinds()V` @7 calls `keyTogglePerspective.consumeClick()`, then @35 `Options#setCameraType(Lnet/minecraft/client/CameraType;)V`.
- The camera type feeds no packet path:
  - `LocalPlayer` reads it only in `getRopeHoldPosition(F)` (leash rendering);
  - `MultiPlayerGameMode`, `ClientPacketListener` and `KeyboardInput` never read it;
  - `Minecraft#pick(F)` uses `LocalPlayer#raycastHitResult` (@43) with the camera entity, not the Camera.

**Effect.** The perspective changes avg 25 ms (max 50 ms) after F5.

**Gain.** Avg 25 ms.

**End architecture**
1. On the key event, apply vanilla's cycle when vanilla would (no screen, no overlay). Copy vanilla's sequence exactly: `cycle` → `setCameraType` (@32–35), then the first-person check and `GameRenderer.checkEntityPostEffect` (@39–80).
2. Consume that click so `handleKeybinds` does not cycle again.

**Contract.** No packets (verified above). Same result, earlier. Default-on candidate.

**Risks.** EC `pov/PosePov.kt` and other keybind mods. Verify that PosePov does not assume the change happens during the tick.

**Cost.** S.

### L17: Screen-gated overlays are not re-checked when you close a screen yourself

**Evidence**
- `src/hud/EngineerHudCache.kt:125-131,161-175`: overlay activity is re-checked once per gui tick, on `HudVersions.markOverlayDirty()`, and in frames that handled packets (the earlier "latency audit #7" fix).
- `LeapHighlightLook.screenAllows()` (`src/practice/LeapHighlightLook.kt:68-72`) reads `mc.gui.screen()`. It gates:
  - `EeHighlight.kt:94`;
  - `Relics.kt:130/227`;
  - `Recore.kt:76/115`.
- Closing with Esc, a close button or Enter happens at event time, through `Gui#setScreen(Lnet/minecraft/client/gui/screens/Screen;)V` inside pollEvents. That is neither a packet nor a tick.
- The only callers of `markOverlayDirty` are `LeapMenu.kt:257/296/319`.

**Effect.** These highlights come back up to 50 ms (avg 25 ms) after you close a screen. Screens the server closes are already immediate, because they arrive as packets.

**Gain.** Avg 25 ms, max 50 ms.

**End architecture**
- `@Inject(TAIL)` on `Gui#setScreen(...)V` → `HudVersions.markOverlayDirty()`.
- Better: a `HudVersions.screen` counter that both `OncePerTick` and overlay activity check, so every HUD that reads screen state is covered.

**Contract.** No packets. On by default (bug fix).

**Risks.** None.

**Cost.** S.

### L18: Melody progress rows (websocket) appear at the next gui tick or packet frame

**Evidence**
- `src/adm/features/impl/boss/MelodyMessage.kt:64` hashes the Progress GUI with `EngineerHudCache.oncePerTick { guiHash() }` (`:67-81`).
- Rows are written by the websocket handler (`:85-99`; the map is at `:102`), not by MC packets.
- `OncePerTick` (`EngineerHudCache.kt:105-117`) recomputes only on a new gui tick or a new packets version.

**Effect.** Teammates' melody progress shows up to 50 ms late (less in P3, where packet frames are frequent).

**Gain.** Up to 50 ms; typically the time to the next packet frame.

**End architecture**
1. Add an `AtomicInteger` version, bumped by the websocket handler after it writes the fields.
2. Mix it into a per-frame zero-allocation stateHash instead of `oncePerTick`.
3. This also fixes thread visibility. `MelodyData.clay`, `purple` and `pane` are plain vars written on the websocket thread and read on the render thread. The volatile bump gives them a happens-before edge.

**Contract.** No packets. On by default.

**Risks.** None once the volatile edge is in place.

**Cost.** S.

### L19: The world stays hidden one tick after the level is ready

**Evidence: how the loading screen closes**
- `LevelLoadingScreen#tick()V`: @32 calls `LevelLoadTracker#isLevelReady()Z`, and @39 calls `onClose()`. The screen tick runs in `Gui.tick`, at @124 of `Minecraft.tick`.
- The ready state is entered in `LevelLoadTracker#tickClientLoad()V`. That is called from `ClientPacketListener#tick()V` (@130), which `Connection#tick()V` (@22) runs at `Minecraft.tick` @596, the last step of the tick.
- `isLevelReady` (@21–47) is true when the state is ClientLevelReady and now ≥ readyAt + closeDelayMs. Polydium zeroes `closeDelayMs` here (section 4).
- `WaitingForPlayerChunk.isReady` passes on any of: timeout, camera Y outside the build height, spectator, not alive, or the `playerSectionReady` AtomicBoolean. That flag is set by the section-compiled callback registered from `LevelExtractor.extract` (@1064).

**Resulting sequence**
1. The player's section is compiled during a frame.
2. At the next tick's @596 the client becomes ready, and `notifyPlayerLoaded` runs (@144).
3. At the following tick's @124 the screen closes and the world becomes visible.

**Effect.** After every warp or world change, the loading screen stays up one extra tick, plus the time from compile to that tick's @596.

**Gain**
- 50 ms if the world is revealed at ready.
- About 75 ms avg if it is revealed at section compile (about 25 ms + 50 ms).

**End architecture: render-only reveal.**
- Once the ready conditions hold, `@Inject(HEAD, cancellable)` on `LevelLoadingScreen#extractRenderState(...)` skips drawing the loading screen and lets the world show.
- The screen object stays open until vanilla closes it at @124, so input routing and mouse grab are unchanged.
- Closing the screen early is rejected. It would grab the mouse early and add rotation to the next `sendChanges`, which breaks rule 1.

**Contract.** No packets in the render-only version. Showing the world earlier cuts latency, so it is a default-on candidate (rule 4); owner decides. The mouse cursor is visible over the world for at most one tick.

**Risks**
- The level must still extract while the screen is open. No `LevelLoadingScreen` check was found in the GameRenderer or Minecraft extract paths, but this is unverified at runtime.
- Interaction with Polydium `hideLevelLoadingScreen`.
- First-frame chunk visibility in Sodium.

**Cost.** S/M.

### L20: The camera height eases one tick late after a sneak (vanilla, and EC Instant/Fast Sneak)

**Evidence**
- `net.minecraft.client.Camera#tick()V` (@14–43) sets `eyeHeightOld = eyeHeight; eyeHeight += (entity.getEyeHeight() − eyeHeight) × 0.5`.
- It is called from `GameRenderer#tick()V` @37, at `Minecraft.tick` @221. That is before `tickEntities` @237, where your pose (crouch, swim, crawl) actually changes.
- `Camera#alignWithEntity(F)` (@93–97, @211–215) interpolates between eyeHeightOld and eyeHeight with the partial tick.
- So the camera starts moving one tick after the pose changed.
- EC `src/mixin/CameraInstantSneakMixin.java:19` (TAIL of `Camera.tick`) snaps or fast-slides from the same call site, so EC Instant Sneak also lands one tick late. Settings are in `src/adm/features/impl/render/Camera.kt:25-27`.
- Picking uses the entity's eye position (`Minecraft#pick(F)` → `LocalPlayer#raycastHitResult`). So during that tick the view sits higher than the real eye that aims, for example while etherwarping.

**Effect.** Every sneak or unsneak moves the camera 50 ms after the real eye height changed. Instant Sneak snaps 50 ms late.

**Gain.** Exactly 50 ms (one tick).

**End architecture: move the eye-height step after the entity tick.**
1. A `@WrapOperation` on the `Camera.tick()` call in `GameRenderer#tick()V` (@37) turns it into a no-op.
2. Call `Camera.tick()` from `Minecraft#tick()V` right after `tickEntities` (`@At(value="INVOKE", target="Lnet/minecraft/client/multiplayer/ClientLevel;tickEntities()V", shift=AFTER)`).
3. EC's TAIL inject then follows automatically. The 0.5 per tick curve is unchanged.

**Contract.** Camera height affects only the picture and the audio listener; picking uses the entity's eye. No packets. Default-on candidate.

**Risks**
- EC PosePov or Camera features that read `eyeHeight` during the tick: verify.
- Spectating another entity behaves the same way, because the camera entity also ticks in `tickEntities`.

**Cost.** S.

### L21: Title fade-in (opt-in instant titles)

**Evidence**
- Titles are set by `Hud#setTimes(III)V` and `Hud#setTitle(Lnet/minecraft/network/chat/Component;)V`.
- `HudKeys.titleAlpha` (`src/aeterna/gui/HudKeys.java:134`, pinned to vanilla `Hud#extractTitle`) ramps alpha from 0 to 255 over fadeIn ticks, with the partial tick.
- Vanilla's default fadeIn is 10 ticks (500 ms) when no times packet is sent.
- Hypixel's fadeIn values are unverified. Verify by script: histogram `ClientboundSetTitlesAnimationPacket` fadeIn in 1–3 recorder runs.

**Effect.** Titles (mask procs, phase titles) become fully readable only after fadeIn × 50 ms.

**Gain.** Up to fadeIn × 50 ms to full opacity (500 ms at the default).

**End architecture.** Opt-in. Use `@WrapOperation` on the fadeIn field read in `Hud#extractTitle` to return 0, and have HudKeys use the same effective value.

**Contract.** Visible change, so opt-in.

**Risks.** OneConfig `Hud` mixins.

**Cost.** S.

### L22: Ghost of your own arrows from EC's existing ArrowFlight model (opt-in prediction)

**Evidence: the vanilla path**
1. You shoot. The use or release is handled in `handleKeybinds`.
2. `MultiPlayerGameMode#useItem(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;` sends the packet.
3. Hypixel spawns the arrow on its next tick.
4. `handleAddEntity` runs at drain.
5. The arrow then stands still until the next tick (L07).

**Evidence: EC already has the model.** EC has an offline-derived Hypixel arrow model in `src/adm/features/impl/boss/ArrowFlight.kt:6-7`:
- "from eye-0.1, 0.01745 right, vel 3x look; moves on its fire tick, then vel x0.99, y -0.05 a tick … matches ADR arrow tracks";
- `fly(...)` at `:16`.

**Effect.** Your arrows become visible after round-trip time + server-tick alignment + φ.

**Gain.** Estimate about 35 + 25 + 17 ≈ 75 ms avg. Unverified: measure the release → AddEntity spacing in recorder captures.

**End architecture (opt-in).**
1. At `useItem` RETURN, on success, look up the item in a per-bow table derived offline from ADR and recorder tracks (for example, Terminator fires 3 arrows; Last Breath has its own speed).
2. Spawn render-only ghost arrows that follow `ArrowFlight` every frame.
3. Hand over to the real entity on AddEntity, matching type, owner and a position tolerance. The tolerance is a tunable.
4. If no real arrow arrives, fade the ghost out after a timeout of RTT + 2 ticks. The timeout is also a tunable.

**Contract.** No packets. Visible prediction, so opt-in.

**Risks**
- Mispredictions: out of arrows, cooldowns, Hypixel changes.
- Interplay with `OwnArrowsHideMixin`.

**Cost.** L.

### L23: Chest lids start opening at the next tick

**Evidence**
- At drain (`ClientboundBlockEventPacket`), `ChestBlockEntity#triggerEvent(II)Z` @18 calls `ChestLidController#shouldBeOpen(Z)V`.
- `ChestBlockEntity#lidAnimateTick(...)` @4 calls `ChestLidController#tickLid()V`, which adds 0.1 openness per tick, in `tickBlockEntities` (@253).
- `getOpenness(F)F` lerps between ticks.
- EC already listens to the same event for secret echoes (`src/secretping/SecretPing.kt:221-222`).

**Effect.** Secret chest lids start moving φ after the open event, while the open sound plays at drain.

**Gain.** φ.

**End architecture**
- Use the L02 clock. Record the event time in `triggerEvent`.
- Render openness as max(tick value, open0 + 0.1 × ticksSince(event)) until the tick value catches up. The curve is the same.

**Contract.** Visual only. Default-on candidate.

**Risks.** OBE bakes chests into chunk meshes and switches to an animated path while the lid moves. When it switches is unverified; if it switches on a tick, the anchor must drive that switch too.

**Cost.** S/M.

## 3. Ranked list (player-visible gain per cost)

1. **L01:** contract CRITICAL, S. 25/50 ms on tab skins; also removes per-tick work.
2. **L20:** S. 50 ms on every sneak and unsneak (etherwarp aiming), including EC Instant Sneak.
3. **L12:** S (settings). +16.7 ms average removed from everything while AFK-limited.
4. **L02:** M. 50 ms (yours) and about 66 ms avg (others) on every swing.
5. **L03:** S/M. Avg 25 ms on every scroll swap; Instant Swap actually instant.
6. **L17:** S. Up to 50 ms for leap/EE/relic/recore highlights after closing a screen.
7. **L08:** S. φ on the ice-spray crit window, poison count and SS skip answer.
8. **L16:** S. Avg 25 ms on F5.
9. **L19:** S/M. 50–75 ms on every world load.
10. **L21:** S, opt-in. Up to fadeIn × 50 ms (500 ms at the default) to a readable title. Hypixel values unverified.
11. **L13:** S, opt-in. 100 ms on boss bars.
12. **L04:** S. 50 ms (number keys) / 25 ms (scroll) on the item-name popup.
13. **L11:** M. All audio, 10–40 ms. Unverified; measure first.
14. **L18:** S. Up to 50 ms on Melody rows.
15. **L23:** S/M. φ on chest lids.
16. **L15:** M, opt-in. 25 ms on hotbar and attack previews.
17. **L22:** L, opt-in. About 75 ms on your own arrows (estimate).
18. **L07:** M, opt-in. φ on projectile and drop motion.
19. **L10:** M. First-play audio delay. Unmeasured.
20. **L06:** S/M. φ on death tilts.
21. **L05:** S. φ on lightning audio and flash. Hypixel use unverified.
22. **L09:** S. One frame on the audio listener (negligible at 1500 FPS).
23. **L14:** S/M. Nothing for the owner; 1–2 refreshes for vsync users.

## 4. Third-party contract flags (not ideas; owner decision)

1. **Polydium `hideLevelLoadingScreen` retimes client packets (rule 1).**
   - `MixinLevelLoadCloseDelay.polydium$skipCloseDelay(J)J` makes the FIELD read of `closeDelayMs` in `LevelLoadTracker#isLevelReady()Z` return 0. Vanilla's value is `LEVEL_LOAD_CLOSE_DELAY_MS` = 500.
   - So `ClientPacketListener#tick()V` (@137/@144) → `notifyPlayerLoaded()` sends `ServerboundPlayerLoadedPacket` (@11–18) and `setClientLoaded(true)` (@23) about 500 ms earlier than vanilla.
   - `LocalPlayer.tick` (@4) and `LocalPlayer.sendChanges` (@4) are gated on `hasClientLoaded()`, so movement packets also start about 500 ms earlier.
   - Choices:
     - keep it: shorter load, retimed packets;
     - turn the toggle off: vanilla timing, the loading screen stays 500 ms longer.
   - L19's render-only reveal gives part of the visual gain with no packet change.
2. **BadOptimizations lightmap and sky caching** (unverified; script check recommended).
   - Settings: `lightmap_time_change_needed_for_update: 80`, `skycolor_time_change_needed_for_update: 3`.
   - Lighting refreshes only after that much game-time change, or when `MixinLightmapExtractor.bo$isDirty` sees attribute changes.
   - Not yet checked: whether the lightning flash, the night-vision fade and darkness pulses mark it dirty. Check by comparing `bo$isDirty`'s inputs with vanilla `LightmapExtractor` inputs (javap).

## 5. Tech-debt flags seen in passing (HIGH; owner 1/2 prompt via the main agent; not latency)

1. `src/hud/EngineerHudCache.kt:100` `linesHash` builds a `List<String>` inside a stateHash, so it allocates on every tick or packet-frame recompute. It breaks the zero-allocation stateHash rule. Five call sites:
   - `dev/splits/DungeonSplits.kt:99`, `:122`;
   - `splits/DungeonSplits.kt:114`, `:141`, `:152`.
2. `MelodyMessage` `MelodyData` fields cross threads with no happens-before edge (fixed by L18's version bump).
3. `EngineerHudCache.OncePerTick` (`:115`) silently falls back to `tickToken()` on any RuntimeException. Meant for map concurrent-modification errors, it also hides real bugs with no log line.

## 6. Still open from earlier audits (not re-counted here)

- V1, V7, V8.
- C1–C4.
- C2-1 (FOV). The owner has `fovEffectScale:0.0`. FOV shares L20's root cause: `GameRenderer.tick` @221 runs before `tickEntities` @237.
- C4-1, C6-1.
- M2.
- #4 particles. This includes the pickup particle, which joins at the next tick while the item vanishes at drain.
- #9 splits.
- #2 DWM (2561 px window).
- Row 22 (Polydium 5 ms listener throttle; see L09).

## 7. Rejected

1. **Doing chat, inventory or number-key actions for real at key-press time.** `KeyMapping.releaseAll` and `ensureHasSentCarriedItem` would retime movement and carried-item packets (rule 1). L15 previews them render-only instead.
2. **Changing the packet drain** (early, late, budgeted, or phase-locking ticks to server ticks). It retimes replies: pong, accept-teleport @73–76, and every `sendChanges` (rule 1).
3. **Closing the loading screen early.** It grabs the mouse early and the next tick's rotation packet changes (rule 1). The render-only L19 is used instead.
4. **Local camera extrapolation, knockback pre-move, own hurt-flash prediction.** Each mismatches when the server disagrees, so it is not "identical in steady state". The camera is also not the pick origin.
5. **Netty listener head-of-line cost.** EC posts `PacketEvent.Receive` on netty before the enqueue (`ConnectionMixin.java:23-27`) but has no timing for it. The likely gain is µs. Worth adding a netty-side histogram as instrumentation, not counted as an idea.
6. **Resource-reload stalls** (worst frames 130/129 ms in the `tasks` phase). They were triggered by settings changes in AdmClickGui, not by gameplay.
7. **Particle Core per-tick particle light; Sodium `animate_only_visible_textures`.** Third party, and they carry no information.
8. **Polydium ParticleTickOverlap and OBE skulls.** Verified to add no latency (section 1.5).
9. **Night-vision, blindness and darkness blend start; creeper swell; guardian beam; display-entity interpolation.** All are tick-anchored too, but they have no dungeon value or are not sent by Hypixel (a 1.8 base has no display entities). Counting them would be padding.

## 8. Facts for planned builds

### 8.1 Mouse late-latch

- Input arrives at `run` @87 (`pollEvents`). SDL motion goes inline through `Minecraft.execute` to `MouseHandler#onMove(JDDDD)`.
- It is applied at `runTick` @403 (`handleAccumulatedMovement`), after the tick loop (@231–304) and before `renderFrame` (@457).
- In `renderFrame`: camera at @372 (`Camera.update` @18), pick at @388, extract at @426, submit at @686, present at @716.
- The limiter sleeps at @788, before the next poll.
- `flushInputEvents` = `SDL_PumpEvents` + `SDL_FlushEvents(768, 4871)`.
- **Contract:** a latched turn must stay render-only until vanilla's @403 consumes it. Otherwise the next tick's `sendChanges` (@286) would send a rotation that includes late-latched motion (rule 1).
- At 0.53–0.80 ms frames the gain is ≤0.5 ms. It matters only at low FPS.
- EC already wraps `pollEvents` (`MinecraftLatencyMixin.java:73-88`).

### 8.2 Mob render-time interpolation

- φ: avg 15.55–17.9 ms, p90 37–40, max 51–64.9.
- `mobSmoothness`: handlersCreated 24,794; retargeted 1,622; headLerps 81,721; headLerpsRetargeted 57,312. Types:
  - `armor_stand pos 3>3 (150ms)`;
  - `enderman pos 3>2 (100ms)`;
  - `player pos 2>2 head 3>2`.
- The limb `walkAnimation` and body yaw come from tick-to-tick position changes (unverified: check `LivingEntity#calculateEntityAnimation(Z)V` call sites with javap), so they must follow render-time motion.
- Swing (L02), death tilt (L06) and chest lids (L23) are separate tick-anchored animations; the same event clock serves all of them.
- **Better architecture (proposed):** stamp each move with its netty arrival time, so interpolation is anchored at arrival rather than at drain or the next tick.

### 8.3 Polydium low-latency mode

- `awaitSubmitCompletion(current-2)` means 2 frames in flight.
- minImageCount = max(3, caps.min); actual swapchain is IMMEDIATE with 4 images.
- `PRESENT_MODES_VSYNC=[FIFO]`.
- Under FIFO, acquire (@195) sits between input (@403) and extract (@426). Polydium defers acquire only when uncapped.
- Reflex is absent (orphan `reflex.json`; classes not in the jar).
- driverSync shows the stack is CPU-bound:
  - present 90–100 µs on the worker;
  - await 15–38 µs per frame;
  - semWait about 122–133 µs per call.
  - So the gain is about 0 at the owner's FPS; it matters for vsync users (see L14).

### 8.4 Block-update lane

- The drain at @124 polls until empty.
- `ClientLevel.update` @361 polls light updates and runs `LevelLightEngine.runLightUpdates` every frame.
- Sodium 0.9.4: `chunk_build_defer_mode` ONE_FRAME, 6 builder threads.
- Option `prioritizeChunkUpdates:0`.
- LevelSwapCoalescer lands in the same frame.
- LevelChunkWithLight costs 58 µs avg to handle.
- Largest drain frame: 27.4 ms (1210-085842).

### 8.5 Menu Cursor

`guiWave.cursorRelease`:
- 1210-085842: 15 releases, avg 1.41 ms, max 2.03 ms;
- 1210-085521: 14 releases, avg 1.54 ms, max 2.03 ms.

`flushInputEvents` as in 8.1.

### 8.6 Blood Camp / Relics off netty

`mc.execute` from netty runs at @137, right after the @124 drain, so it lands in the same frame.

### 8.7 Room cull once per tick

- The local camera lies on the segment [xo, x] of the current tick, so a position-only verdict computed over both endpoints is enough for the whole tick.
- Rotation changes every frame, so any view-dependent verdict must be per frame or cover 360°.
- EC already documents this invariant at `EntityVisibilityBridge.kt:117-118`.

### 8.8 DWM (#2)

- `fullscreenfix` runs with `exclusiveFullscreen:false`; it rejected `true` on 2026-11-21.
- The swapchain is 2561x1440 on a 2560-wide display.
- Unverified whether DWM promotes this to independent flip. Verify with PresentMon "Presentation Mode".

### 8.9 World swap

- Vanilla's 500 ms `LEVEL_LOAD_CLOSE_DELAY_MS` is already removed by Polydium (contract flag, section 4).
- The remaining extra tick is covered by L19.
- `latest.log` has 0 "Timed out while waiting" lines, so `WaitingForPlayerChunk` always finished through the section callback.
