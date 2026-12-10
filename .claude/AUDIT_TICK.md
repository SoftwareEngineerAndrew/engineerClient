READ-ONLY audit: packet contract sweep, Tick Engine, Hook Engine. I edited nothing. The tree is at f2b08a0b. Every claim below was checked against the code and the 26.3 bytecode (javap on minecraft-client.jar and the Sodium 0.9.4 jar).
  
  ## Bottom line
  - **No perf feature, on default settings, adds, removes, reorders or retimes a packet the client sends.**
    - Event gates are exact. I checked every gated Send/Receive/cancellable listener: each one's own guard implies its gate. No Send listener is gated at all.
    - `PostGuard` is sound because dispatch is by exact event class, and gated-off listeners are inert by contract.
    - `EventReuse` resets the cancel flag on every acquire (CustomEvents.kt:83,123). Nested or off-thread posts get a fresh object.
    - The chat keys in use are sound. I hand-derived the keys for all split regexes in SplitsManager.kt:180-261.
  - **One opt-in feature can change the content of a sent packet:** Menu Cursor = Instant (finding H1).
  - **Default-on problems:** one added frame of zoom latency (M2), one gameplay listener starved by particle culling (M1), and two crash/disconnect risks inside packet handlers (M4, M5).
  
  ---
  
  ## Packet contract: every perf hook near the network/input path and its verdict
  
  | Hook (file:line) | Target | Verdict |
  |---|---|---|
  | adm/mixin/mixins/ConnectionMixin.java:18-27 | `Connection.channelRead0` / `sendPacket` (bus Receive/Send) | OK. Event creation is guarded only by `hasListeners`. No `onSend` listener is gated (grep). The gated `onReceive` listeners (WitherDragons.kt:121,126; PuzzleSolvers.kt:243; ClearBreakdown.kt:83) each guard on a predicate that implies their gate. |
  | aeterna/mixin/CompressionEncoderMixin.java:22 | `CompressionEncoder.<init>` → `Deflater.BEST_SPEED` | Wire bytes of compressed (≥ threshold) packets change; the decoded packet is identical, with the same order and tick. Semantically compliant. However it is forced on (AeternaModule.kt:408) with no A/B except the whole Render Engine (rule 5), and it is fixed per connection at construction. |
  | aeterna/mixin/EventLoopGroupHolderMixin.java | netty thread priority 8 | OK. Single-channel FIFO, no reordering. It is also forced on (AeternaModule.kt:407). |
  | aeterna/mixin/ClientPacketListenerMixin.java:31,57,64 + EventDispatcher | `handleSetEquipment` / `handleLogin` / `handleRespawn` / `handleEntityEvent` HEAD/RETURN | No send effect. Robustness bug M5: not exception-isolated. |
  | ClientPacketListenerProbeMixin, ProfPacketEventsMixin | HEAD probes | OK. ProfPacketEventsMixin builds a string before its `active` check (rare packets, trivial). |
  | TabListVersionMixin, mixin/TickWaveHudVersionMixin, mixin/ScoreboardDirtyMixin | RETURN counters | OK. Client thread only. |
  | ProfPacketTimingMixin | `PacketProcessor$ListenerAndPacket.handle` | OK. Nothing swallowed; per-instance field; order unchanged. |
  | PacketBatchMixin + LevelSwapCoalescer.java:37-74 + LevelExtractorMixin.java:31-46 | `runTick` `processQueuedPackets` | Sends and visuals unchanged: it flushes before any extract, and resetLevelRenderData is render-only. Crash risk M4. |
  | ProfFramePhasesMixin, GamePerfMixin, MinecraftLatencyMixin | `runTick` / `tick` / `renderFrame` | Timing only, OK. Exception: `BlockEntityFilter.tickLight` at `tick` RETURN (MinecraftLatencyMixin.java:40) is not isolated, so a throw there is a game crash (M5). |
  | MultiPlayerGameMode, LocalPlayer (movement, `sendPosition`, `aiStep`) | — | No perf hooks. LivingEntityTickMixin and ArmorStandTickMixin only touch client ArmorStands, which cannot affect LocalPlayer. |
  | adm KeyBindingMixin.java:17 | `KeyMapping.click` InputEvent via PostGuard | OK. |
  | aeterna/mixin/MouseHandlerLatencyMixin.java:32-75 + aeterna/latency/VirtualGuiCursor.java | `releaseMouse` / `onMove` / `grabMouse` | **H1 (opt-in): can change sent container-click content.** |
  | InputConstantsMouseMixin (`dedupMouseRelease`, forced on) | `SDL_SetWindowRelativeMouseMode` dedup | OK. The cache resets on focus change. Small risk if SDL drops relative mode on its own (then camera rotation would be lost). |
  | adm GUIMixin, EventDispatcher.kt:57-70 (screen mouse/key allow), AbstractContainerScreenMixin `slotClicked` (cancellable SlotClick), ContainerContentsMixin, AbstractContainerMenuMixin | screen open/close, container menus | OK. PostGuard checks per call; no SlotClick listener is gated. |
  | adm ClientLevelMixin.java:29-40 | `ClientLevel.addParticle` → `doAddParticle` (WrapWithCondition) | Reuse is correct. **M1: the cull runs before the event is posted.** |
  | aeterna ClientLevelMixin.java:382-400 | `setServerVerifiedBlockState` flags \| 8 | Lower latency, packet-free. OK (rule 4). |
  | LevelChunkMixin.java:26,33 | BlockUpdateEvent, `Mimic.trappedChestLoaded` | OK. Note that `pos` can be a reused MutableBlockPos from section updates; no current perf consumer stores it. |
  | Event-bus mechanics (EventBus.kt:350-404, GateState.kt:115-134) | gates / epoch | Exact. Mid-dispatch gate flips fall back to live checks. Reading `epoch` then `mask` (reverse of the write order) is race-correct. No lock-order inversion between EventBus and GateState. |
  
  **Outside the perf scope, flagged only:**
  - adm ClientPacketListenerMixin.java:20 `alwaysSendPing` forces `PingDebugMonitor.tick()`, so the client always sends a ping request every tick. It is unconditional and has no toggle.
  - dev/mixin/EarlyJoinHoldMixin holds `handleConfigurationFinished`, which retimes the config-finish ack.
  
  ---
  
  ## CONTRACT VIOLATIONS
  
  **H1 — HIGH, opt-in (Render Engine > Menu Cursor = Instant; default is Vanilla, AeternaModule.kt:69). Rule 1.**
  - What happens:
    - On GUI open, `releaseMouse` is cancelled, `xpos`/`ypos` are pinned to the screen centre (MouseHandlerLatencyMixin.java:41), and every `onMove` is dropped for about 2 frames (line 70-75).
    - The OS cursor is then released at the same centre point (`VirtualGuiCursor.beginDeferredOsRelease`/`tickDeferredRelease`; `cursorX`/`cursorY` are never updated).
  - Effect: all mouse motion in those frames is lost for the rest of that GUI session. A flick at 3000 px/s over 2 frames at 144 fps is about 40 px, more than one slot. Clicks land on a different slot than vanilla, so the `ServerboundContainerClickPacket` content changes (terminals especially).
  - The setting description doesn't mention this.
  - Fix: make it a real virtual cursor. While deferred, accumulate the relative dx/dy from `onMove` into `cursorX`/`cursorY` and `xpos`/`ypos` (clamped), and release the OS cursor at the accumulated point. Add a counter and overlay for accumulated px per open.
  
  **M1 — MEDIUM, default on (Particle Culling on, Skip Room Spawns on). Rules 2/3 for feature output.**
  - adm ClientLevelMixin.java:32 returns false from `ParticleCulling.cullsSpawn` before the ParticleEvent is posted (line 33-36).
  - GyroWand.kt:50-62 detects its own cast from the WITCH particle burst. When the target point is in an unseen tile (pulling through a wall in clear), the burst is never posted, `castAt` is never set, and the range cylinder keeps showing "ready".
  - Fix (root cause): gameplay detection belongs on the packet layer. GyroWand should use `onReceive<ClientboundLevelParticlesPacket>`, which is independent of client spawn decisions. Alternatively, post the event before the cull and cull only if it isn't cancelled; the cost is about zero because GyroWand is always subscribed.
  
  **M2 — MEDIUM, default on (Hook Engine > Zoom Idle Skip). Rule 3, exactly 1 frame.**
  - ZoomEase.kt:23-31: after a converged stretch the first easing frame uses dt=0, so the zoom starts one frame late. The file's own comment says so at ZoomEase.kt:9.
  - Fix: get dt from the frame timestamp the game already takes (`DeltaTracker` real-time delta or the renderFrame start time). That removes the extra clock read without the frame of lag.
  
  **M3 — MEDIUM, A/B path (Tick Engine > Event Gates off, or Tick Engine module off). Rule 3/2.**
  - HighlightLook.kt:318-321 rescans on area flips through `GateSource.onChangeMain`. GateState only notifies on effective-mask changes: with gates disabled, mask stays ALL and `publishLocked` returns before calling listeners (GateState.kt:128-133).
  - So with gates off, mobs, bats, Shadow Assassins and Withers loaded before `inDungeons`/`inClear`/`inBoss` flipped are never highlighted. The old 5-tick rescan now only exists as a shadow check.
  - "Off = old behaviour" is false here, which corrupts A/B comparisons.
  - Fix: give GateState a "truth changed" notification (computed old→new) separate from the effective mask, and have HighlightLook subscribe to that.
  
  ---
  
  ## BUGS
  
  **M4 — MEDIUM, needs in-game verification. Possible disconnect on server hop.**
  - The chain:
    1. Reconfiguration calls `clearClientLevel`, which calls `setLevel(null)` (never deferred). Sodium's `deleteRendererState` nulls `renderSectionManager` (javap).
    2. Login → `LevelExtractor.setLevel(A)` is deferred (LevelSwapCoalescer.java:41-55).
    3. Any block update in the same `processQueuedPackets` batch runs `ClientLevel.sendBlockUpdated` → `LevelExtractor.blockChanged` → Sodium's overwritten `setBlockDirty` → `scheduleRebuildForChunk`. That dereferences the null `renderSectionManager` with no null check (javap) → NPE → packet-handling error → disconnect.
  - Chunk packets are safe: their light updates are queued, not run inline.
  - It only fails if no extract flush happens between login and the block update. The comment says handleLogin renders a frame, which would flush, so this may never trigger.
  - Fix (architecture): while a swap is pending, `LevelExtractor` dirty entry points (`blockChanged`, `setBlocksDirty`, `setSectionDirty*`, `setSectionRangeDirty`) become no-ops, because the pending `allChanged` supersedes them. Count them as `levelSwap.dirtyDropped` on the prof/overlay. This also removes the pointless dirtying of the old renderer.
  
  **M5 — MEDIUM. Perf work inside vanilla packet handlers is not exception-isolated.**
  - `Aeterna.onWorldSwap()` (GPU batch clears and closes, Aeterna.java:188-198) runs at the HEAD of `handleLogin`/`handleRespawn` (ClientPacketListenerMixin.java:57,64). The equipment invalidation (line 31) and `Mimic.trappedChestLoaded` via LevelChunkMixin.java:33 are also unguarded.
  - Any throw becomes a "Packet handling error" disconnect. A cache bug would then change the connection, a rule-1-adjacent effect.
  - `BlockEntityFilter.tickLight` at `Minecraft.tick` RETURN would crash the game outright.
  - Fix: wrap every perf-side hook in a packet handler or tick in try/catch with a tagged, rate-limited log and a tripwire counter on the overlay.
  
  **L1 — LOW. Gated invalidation producers have no guard of their own, breaking GateState's stated contract (GateState.kt:8).**
  - Affected: SecretPing.kt:159,165; Mimic.kt:97,100,101; SecretWaypoints.kt:164.
  - While CLEAR is off, `worldDirty` and spawn drops are lost. On a return from boss to clear, chests in unloaded chunks stay highlighted and clay-dependent locating isn't retried.
  - Fix: never gate invalidation inputs. They cost one field write; alternatively, dirty on gate re-open.
  
  **L2 — LOW, latent. Positional gate bits go stale for the rest of a TickEvent.End dispatch when `inBoss` flips mid-dispatch.**
  - `refresh()` keeps `positionalNow` (GateState.kt:90-92), so F7_P* tick listeners would act one tick late.
  - No current listener is affected, because boss entry is P1 and no F7_P1 listener exists.
  - Fix: recompute positional bits in `refresh()` when called on the client thread.
  
  **L3 — LOW, latent. RegexKeys misreads some regexes and would skip lines.**
  - It ignores `Regex` options (IGNORE_CASE, MULTILINE) and inline flags.
  - It mis-parses the `\u`/`\x`/`\0`/`\c` escapes: the hex digits after them become required literals.
  - `$` under `find()` also matches before a trailing line terminator, so a suffix key would miss.
  - Its only user (SplitsManager, fullMatch) is currently unaffected.
  - Fix: return null (stay unkeyed) on any options, inline flags or those escapes; with fullMatch=false, don't treat `$` as anchoring.
  
  **L4 — LOW. ChatLines identity cache can hand ModifyChat a stale flatten.**
  - If an earlier `MODIFY_GAME` listener from another mod mutates the `MutableComponent` in place, ModifyChat receives the pre-mutation text (ChatLines.kt:316-324).
  
  **L5 — LOW. POV pieces freed at run end** (HookEngine Free Room Pieces) can make a POV preview appear later in the next run when the same piece is needed again. Tracked by the `crossRunRefetches` counter.
  
  ---
  
  ## LOSSLESS PERFORMANCE REWORKS
  
  - **P1 (MEDIUM): ADR Shadow Verify defaults to true** (AdrStats.kt:8, TickEngine.kt:56).
    - With it on, the dirty diff still runs `checks()` on every clean entity every tick (RunRecorder.kt:897-903), so the ADR tick saving is about zero on default. This was the historical JFR tick spike.
    - Fix: a sampled shadow (round-robin 1/N clean entities per tick, N on the overlay and in config) so verification continues at 1/N of the cost. Or default it off once the mismatch count has stayed 0.
  - **P2 (LOW-MEDIUM): one `PacketEvent.Receive` is allocated per packet on netty** (ConnectionMixin.java:21) even when no listener wants that packet class.
    - Fix: expose `PacketInvoker.byClass` (EventBus.kt:251-271) as `wantsPacket(class)` and skip the allocation when it resolves to `none`. Saves thousands of allocations/s in dungeons.
  - **P3 (LOW): crossing an F7 phase boundary triggers a full `rebuildGated`** (HashMap copy, arrays, `gatedByClass` map). Flapping at a Y band means up to 20 rebuilds/s.
    - Fix: keep positional listeners in the run array and check the positional bit live (one AND per listener).
  - **P4 (LOW): `GateState.refreshAll` recomputes setter bits** (an Island loop) every tick and every frame, although setters keep them exact.
    - Fix: recompute positional bits only, and skip that too while the F7 bit is off.
  - **P5 (LOW): Tick Engine and Hook Engine `sync()` run every tick** (about 30 volatile writes) on top of `SubscribeWhile.watch`. Their `window()` boxes about 50 Longs/s through `() -> Long` plus `runCatching`.
    - Fix: sync on change (plus profiler start/stop), and use `LongSupplier` counters.
  - **P6 (LOW): small per-tick allocations.**
    - BrWaypoints2: a Pair per tick in `trackMyDoor` (:637); `markers`, filter and HashSet rebuilt every tick while a moving miniboss is targeted (:328-330); a Pair per barrier update (:194).
    - DungeonSplits.kt:233-237 computes want/on every tick even in gate mode.
    - SplitsLook.kt:310-314 does Pair destructuring plus `options().hashCode()` per tick.
  
  ## LATENCY REDUCTIONS (packet-free)
  
  - SecretPing, Mimic, SecretWaypoints and MapPrediction now recompute in the same tick an input changes, instead of on 10/20-tick polls. I verified input coverage, including the `DungeonRoom.version` bump sites and door-type changes, which arrive with MapUpdateEvent. That is already a rule-4 gain.
  - HighlightLook's gate-change rescan runs via `mc.execute` when the area flips on netty. Running it inline in the same task pass that applied the location would save up to a frame.
  
  ## Ranked list
  1. H1 — Menu Cursor Instant drops mouse motion, so container clicks land on different slots (opt-in, rule 1).
  2. M4 — LevelSwapCoalescer can dereference Sodium's null renderer on an in-batch block update, risking a disconnect (verify).
  3. M5 — perf hooks in packet handlers and tick are not exception-isolated (disconnect or crash).
  4. M1 — particle spawn cull hides GyroWand's cast particles (default on).
  5. M2 — Zoom Idle Skip adds 1 frame of zoom-start latency (default on).
  6. M3 — Event Gates off breaks HighlightLook's area rescans (A/B path).
  7. P1 — ADR shadow on by default cancels the dirty-diff saving.
  8. L1 — invalidation producers are gated without a guard of their own.
  9. P2 — per-packet Receive allocation.
  10. L3 — RegexKeys latent mis-keying.
  11. L2 — positional staleness mid-dispatch.
  12. P3 to P6 — small lossless reworks.
  13. L4, L5, plus CompressionEncoder/thread-priority (forced on, no A/B, per rule 5).
