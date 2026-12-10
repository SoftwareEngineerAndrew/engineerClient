# DATA_TIMERS: making Blood Camp and Relics ping-independent, and the packet cadences

Agent T (read-only data researcher), 2026-12-10.

- I made no code edits. The only file written in the repo is this report.
- Scratch scripts live in `C:\Users\jonah\AppData\Local\Temp\claude\s\107338160922\scratchpad\t\`. Their full source is in Appendix B.
- Every number below names the data and the script that produced it.
- "n" means the server-tick count, as defined in §1.2.

## 0. Executive summary

1. **Both timers are driven from the network (Netty) thread today, but are read and set from the client thread.**
   - `TickEvent.Server` is posted on Netty by `ServerUtils.serverTick` (ServerUtils.kt:106-114), once per top-level `ClientboundPingPacket` with id != 0 (ServerUtils.kt:77-81).
   - BloodCamp `serverMs`/`moveTicks` (BloodCamp.kt:115-116, 259-262) and Relics `spawnIn`/`relicPlaceTick`/`p5At` (Relics.kt:97, 192-202) are advanced on Netty.
   - They are read and set from client-thread handlers: Move, Chat, SetSlot, BlockInteract, TickEvent.End and the HUD.
   - Measured result: the Netty counter is 1 or more ticks ahead of the tick of the packet the client thread is handling for **18.5 %** of handled packets, and 2 or more ticks ahead for **1.45 %** (§7.3).
2. **Blood Camp, exact and ping-independent.** Take the first move packet of a wall head, handled at server tick `n1` (read `ServerUtils.clientServerTick` in `EntityEvent.Move`). Then:
   - `d1 = |pos1 - station|`
   - `k = round(d1 / v)`, which is always 1, 2 or 3
   - `T = n1 - k` (the throw tick)
   - **mob `add_entity` at `T + F` or `T + F + 1` (coin flip, about 50 % each)**
   - **stand removed at `T + F + 1` (deterministic)**
   - `v` = 0.2 b/t and `F` = 80 for initial heads; `v` = 0.3 b/t and `F` = 40 for later heads.
   - Landing = `station + unit(dir) * v * F`, i.e. **16.00 / 12.00 blocks from the station**, not from the first packet. The mob's y is the landing y + 1.78.
3. **Blood Camp validation, lossless data** (522 captures, 234 camps; scripts `bc_table.py`, `bc_stats1.py`, `bc_stats2.py`):
   - later heads: add − T ∈ {40, 41} for **2018/2018**;
   - initial heads: add − T ∈ {80, 81} for **524/528**;
   - stand removal at T + 41 for 1996/2018, and at T + 81 for 524/529;
   - F7 and M7 are identical.
4. **Blood Camp validation, multi-player ADR data** (`adr_bc.py`, `adr_stats.py`): 5,038 runs from 495 players with heads.
   - The throw→spawn delay has the same median in every RTT bucket: later 38.94 / 38.94 / 38.61 / 38.95; initial 78.90 / 78.70 / 78.62 / 78.62.
   - The constant offset against the lossless data (about −1.6 ticks later, −1.75 initial) comes from ADR storing client-interpolated positions.
   - Speed medians per bucket: initial 0.198–0.199 b/t (interpolated fits), later 0.2999–0.3000 b/t.
   - Per-player medians (204 players): q05–q95 = 38.04–39.09.
5. **Relics.** Let S = the server tick of the first `entity.wither.hurt` sound with volume 15, pitch 1 and y ≤ 100 (the existing trigger, Relics.kt:192-195).
   - **Relic stands are added at S + 60** for 22 of 23 fresh relic stands across 5 lossless M7 P5 captures; the exception is one red relic at S + 116.
   - The code uses **59** (Relics.kt:104), and its HUD also subtracts `pingTicks` (Relics.kt:60).
   - Formula: `spawnTick = S + 60`; HUD value = `spawnTick - clientServerTick`.
   - ADR cannot validate this, because ADR records no sounds. n = 5 is a single player.
6. **The tick driver.** Top-level pings with id != 0 count server ticks exactly in **98.996 %** of 20-tick set_time spans (103,064 spans).
   - One tick is missing in 0.917 % of spans: 20 game ticks pass with 19 consecutive-id pings.
   - Random-id ping bursts at world joins add +1..+4 ticks once per world.
   - Bundled pings (anticheat) share the id counter but are not ticks: of 1,838,342 decreasing top-level id steps, all but 1 equal −(bundled pings in between + 1).
7. **Server ticks per frame at about 35 ms ping.** Over frames that applied at least one packet: 0 → 57.8 %, 1 → 38.9 %, 2 → 3.05 %, 3+ → 0.24 %.
   - Per 50 ms client tick: 0 → 9.9 %, 1 → 72.9 %, 2 → 16.0 %, 3+ → 1.1 %.
8. **`MobPacketIntervals.java` exists but is not current.**
   - It was built from 5 captures. Over all 522 captures, 3 of its step decisions flip at the current Tunables: spider POS 2→3, spider HEAD 2→3, zombie HEAD 2→3.
   - Cadence depends on context: spider POS gap-3 share is 0.009 in F7-tagged captures and 0.491 in Unknown-tagged ones. Zombie HEAD picks 3 steps in 207 recordings and 2 in 139.
9. **`MOVE_TICKS = 410` is not supported as "the Watcher's move".**
   - In 50 camps tracked from the open line, the Watcher zombie starts a move at exactly open + 418 (21 camps) and open + 478 (29 camps).
   - 410 fires 8 ticks before 418, and that lead is unexplained.
10. Flags for the owner (decisions 1 or 2, recommended first) are in §8. Unverified items and how to verify them are in §9.

## 1. Data, definitions, and how ticks are counted

### 1.1 Datasets (read-only, script-only)

**Lossless (DR) data**
- Source: `SkyblockData\dungeon-recorder-data-2026-10-16\recordings\{engineerclient,devgineerclient}-recordings`.
- 522 recordings (433 + 89), 21.84 GB of `part*.jsonl.gz` (`recsizes.py`).
- Recorded by one player at about 35 ms ping, 2026-10-03 to 2026-10-16. Every packet is logged with `seq`, `t` (client tick), `n` (server tick), `ns` and `p`.
- Whole-dataset passes: `bc_all.py` (blood and relic events → `bcev/`), `cad_all.py` (cadences → `cad/`), `skew.py`, `watcher_move.py`.

**Multi-player (ADR / Better PF) data**
- `runs.json`: 171,821 runs, ids from 2026-09-23 to 2026-12-07; F7 70,172, M7 53,363; 809 players with F7/M7 runs (`runs_count.py`).
- File encodings, F7/M7 runs only (`adr_fmt.py`): xz 78,289, gzip 297, `ADRd1` 44,949.
  - By month: 2026-09 xz 488 / gz 41; 2026-10 xz 38,802 / gz 256 / ADRd1 1,797; 2026-11 xz 36,042 / ADRd1 33,533; 2026-12 xz 2,957 / ADRd1 9,619.
- `ADRd1` files need the shared `dict-N.bin` (`src/adr/Catalogue.kt:82`). No `dict-*.bin` exists locally (find to depth 6 under the PrismLauncher instances and SkyblockData, excluding `runs/`), so those runs were skipped.
- The ADR files have no ping field. I built an RTT proxy (§3.8).

### 1.2 The tick count "n" and the mod's counters

**What n is.** The recorder's `n` counts top-level `minecraft:ping` packets with id != 0, incremented before the ping's own line. A packet with `n = S` arrived after the S-th tick ping. Bundled pings (inside `bundle_delimiter` groups) are not counted.

**ServerUtils counts the same pings.**
- `ConnectionMixin.channelRead0` calls `ServerUtils.onPacket`. Vanilla's bundle packer has already folded bundled pings into a `ClientboundBundlePacket`, so `is ClientboundPingPacket` only matches top-level pings (ServerUtils.kt:77).
- Therefore **every Δn in this report equals the Δ of `ServerUtils.serverTicks` (Netty) and of `ServerUtils.clientServerTick` (client thread) between the same packets.**

**`clientServerTick` semantics.**
- `serverTick()` queues a `ServerTickMarker(count + 1)` on `mc.packetProcessor()` *before* the ping itself is handed on (ServerUtils.kt:130-152).
- So on the client thread the marker for tick k runs before every packet of tick k.
- While the client thread handles a packet whose recorder n is k, `clientServerTick == k`.
- `TickEvent.ServerClient(k, arrivedMs)` fires once per tick at exactly that point in packet order (ServerUtils.kt:134-139).

**The frame drain.** `PacketProcessor.processQueuedPackets` runs once per frame before the client tick (`src/dev/mixin/PacketProcessorDrainMixin.java:10`). The recorder writes one `applied` line per drain that applied at least one packet (`src/dev/recorder/PacketFate.kt:12`).

## 2. Threads today (as found)

Everything below was re-read for this report.

| State / handler | Thread | Evidence |
|---|---|---|
| `TickEvent.Server` | Netty (inside `channelRead0`) | ConnectionMixin → `ServerUtils.onPacket` (ServerUtils.kt:73-104) → `serverTick` (106-114) |
| `TickEvent.ServerClient(tick, arrivedMs)` | client thread, in packet order | `ServerTickMarker.handle` (ServerUtils.kt:134-139) |
| `onReceive<P>` / `PacketEvent.Receive` | Netty | posted in `channelRead0` (CustomEvents.kt:161; EventBus `onReceive`) |
| `MessageEvent.Chat` | client thread | Fabric `ClientReceiveMessageEvents.ALLOW_GAME` (EventDispatcher.kt:86-89) |
| `EntityEvent.Add` / `Remove` | client thread | Fabric `ClientEntityEvents.ENTITY_LOAD` / `UNLOAD` (EventDispatcher.kt:79-80) |
| `EntityEvent.Move` | client thread | `EntityMixin` on `Entity.moveOrInterpolateTo` |
| BloodCamp `serverMs += 50`, `--moveTicks` | **Netty** | BloodCamp.kt:259-262 (`@Volatile` at 115-116) |
| BloodCamp reads `serverMs` | client thread | Move handler line 193; `assistFrame` line 316; `msUntilSpawn` line 180 |
| BloodCamp sets `moveTicks = MOVE_TICKS` | client thread (chat) | BloodCamp.kt:233-236 |
| Relics `spawnIn = 59` on the throes sound | **Netty** (`onReceive<ClientboundSoundPacket>`) | Relics.kt:192-195 |
| Relics `spawnIn--`, `relicPlaceTick++`, `p5At = F7Boss.ticks` | **Netty** (`TickEvent.Server`) | Relics.kt:197-202 |
| Relics `relicPlaceTick = 0` / `= -2` | client thread (SetSlot / BlockInteract) | Relics.kt:153, 176, a **lost-update race** with line 199 (plain `Int`, not atomic) |
| Relics `getF7Phase()` (reads the local player's y) | called **from Netty** | Relics.kt:199, 201 |
| Relics `p5Ticks = F7Boss.ticks - p5At`, `placed[r] = p5Ticks` | client thread (`TickEvent.End`) reading the Netty counter | Relics.kt:92, 213; `F7Boss.ticks = ServerUtils.serverTicks` (F7Boss.kt:45) |
| Relics HUD `(spawnIn - pingTicks)` | render / HUD | Relics.kt:57-61 |

## 3. Blood Camp

### 3.1 The packets that define start and end

All of these come from the lossless data; the parsing is in `bc_all.py` and `bc_rows.py`.

- **Station.** A wall armor stand wearing a blood-mob head sits stationary at (x.5, y, z.5) with y ∈ {71.75, 75.75, 79.75}, 8–18 blocks from the room centre.
  - Its stationary updates are periodic zero-delta syncs every 60 ticks.
  - The stand's tracking phase is fixed: (first − prev) mod 3 = 0 for 504/504 initial and 1975/1975 later heads (`bc_stats1.py`).
- **Throw tick T.** The head starts sliding at a constant speed. The first move packet arrives at `n1 = T + k`, k ∈ {1, 2, 3}, roughly uniform:
  - later heads: k = 1/2/3 → 708 / 700 / 638;
  - initial heads: 243 / 197 / 189 (`bc_table.py`).
- **k is exact.** `d1/v` clusters at 0.9–1.1, 1.9–2.1 and 2.9–3.1, so rounding is unambiguous (`bc_stats1.py`). The fractional part of the least-squares throw estimate sits within ±0.1 of an integer for every later head (`bc_stats1.py`, frac(throw) ∈ {0.0, 0.1, 0.9, 1.0}).
- **End.** The mob's `add_entity` arrives (an NPC `minecraft:player`; 122 of 529 initial mobs are `minecraft:giant`), then the head stand's `remove_entities`.

### 3.2 Formula

```
At the FIRST move packet of a station head (client thread, EntityEvent.Move):
  n1      = ServerUtils.clientServerTick           // server tick of this packet
  station = stand.position()                       // still the station: atSpawn(station) must hold
  d1      = |newPos - station|                     // 3D
  v       = 0.2 b/t (initial wave) or 0.3 b/t (later)   (see 3.7 for which)
  k       = round(d1 / v)                          // ∈ {1,2,3}; |d1/v - k| <= 0.1 in data
  T       = n1 - k                                 // throw tick
  F       = 80 (initial) or 40 (later)
  mob add_entity handled at clientServerTick = T+F (49 %) or T+F+1 (51 %)
  head stand removed at                       T+F+1 (99 %)
  landing = station + unit(newPos - station) * v * F    // 16.00 / 12.00 blocks, 3D
  mob feet y = landing.y + 1.78
Head first seen mid-flight (any later packet at tick n, position p):
  T = n - round(|p - station| / v)                 // station found by walking back along the motion to a
                                                   // centred SPAWN_Y position (existing stepsFromSpawn logic)
```

**Why it is ping-independent.** Every term is a server-tick stamp of a packet in the same ordered stream. Latency shifts all of them equally and cancels. Jitter only changes which frame a tick is handled in, never the count.

**For a click aimed at the server** (e.g. an area hit that does not need the entity id):

- The server-side tick the click must land in is `T+F` or `T+F+1`.
- Sending it so that it arrives there needs the one-way-up latency. That part is inherently ping-dependent: it is input timing, not prediction.
- An entity-targeted hit cannot be sent before the client has the add packet.
- Server-side processing order within a tick is unverified (§9).

### 3.3 Constants and their source

| Constant | Value | Source (data, script) |
|---|---|---|
| v (initial) | 0.2000 b/t (n = 629: q01 0.19907, q50 0.19994, q99 0.20017) | lossless, `bc_table.py` |
| v (later) | 0.3000 b/t (n = 2046: q01 0.29902, q50 0.29993, q99 0.30041) | lossless, `bc_table.py` |
| F (initial) | 80 ticks; add at T+80 (248) or T+81 (276), 4 outliers in 528 | lossless, `bc_stats1.py`, `bc_table.py` |
| F (later) | 40 ticks; add at T+40 (993) or T+41 (1025), 0 outliers in 2018 | lossless, `bc_stats1.py`, `bc_table.py` |
| Stand removal | T+81 (524/529 linked initial), T+41 (1996/2018 later) | lossless, `bc_stats2.py` |
| Reach from station | 16.00 (q05–q95 15.991–16.017) / 12.00 (11.989–12.015) = v·F | lossless, `bc_land.py` ("extrapolated travel at T+F") |
| Mob horizontal offset from station + dir·v·F | q50 0.019, q95 0.040 blocks (both waves) | lossless, `bc_land.py` |
| Mob y − landing y | 1.78 (initial q05–q95 1.748–1.798; later 1.755–1.789) | lossless, `bc_land.py` |
| Station packet cadence | 3 ticks (armor_stand POS gap-3 share 0.803 over all captures; the head's own phase is fixed) | `cad_phase.py`, `bc_stats1.py` |

### 3.4 Validation, lossless (server ticks; `bc_table.py`)

| Class | Floor | Heads | k = 1/2/3 | Linked to mob | add − T | In {F, F+1} | add − n1 (first packet) | rm − T (top) |
|---|---|---|---|---|---|---|---|---|
| initial | F7 | 541 | 209/170/162 | 449 | 81: 239, 80: 209, 62: 1 | 99.78 % | 77: 59, 78: 142, 79: 153, 80: 94 | 81: 467 |
| initial | M7 | 88 | 34/27/27 | 79 | 80: 39, 81: 37, 91: 1, 88: 1 | 96.2 % | 77: 13, 78: 18, 79: 30, 80: 16 | 81: 84 |
| later | F7 | 1776 | 613/615/548 | 1749 | 41: 886, 40: 863 | 100 % | 37: 269, 38: 582, 39: 578, 40: 320 | 41: 1731 |
| later | M7 | 270 | 95/85/90 | 269 | 41: 139, 40: 130 | 100 % | 37: 48, 38: 81, 39: 88, 40: 52 | 41: 265 |

- 234 camps in total: F7 208, M7 26. The floor was taken from the Watcher's max HP: 3000 = F7, 9000 = M7.
- The split is stable by date (`bc_stats2.py`, "date x F"). For example, later heads on 2026-10-03 are 40: 347 / 41: 320, and on 2026-10-16 40: 37 / 41: 33.

**The 40/41 split cannot be predicted** (`bc_split.py`, 2542 heads):
- P(+1) is 0.46–0.60 in every stratum: k, T mod 2, T mod 3, first-packet mod 3, mob type, floor, 15/19-mob variant, date and rank within the camp.
- 194 of the 195 camps with at least 4 heads contain both offsets.

### 3.5 Packet order at the spawn (`bc_order.py`, 60 linked later heads, the 4 recordings with the most heads)

- **F = 40 (31 heads):** the NPC spawn bundle (`add_entity` → `remove_entities` of the same id → 7 × `player_info_update` → `add_entity` again) arrives before the T+41 ping. The stand removal follows that ping, and exactly 1 top-level ping lies between add and removal.
  - In the printed example the add came 20.2 ms before the T+41 ping, and the removal 0.06 ms after it.
- **F = 41 (29 heads):** the add arrives after the T+41 ping, with 0 pings between the add and the removal.
- Reading: the server spawns the mob in its T+F batch, and that batch is sometimes split by the T+F+1 ping. The client-visible spawn is therefore "at the T+F+1 tick boundary, possibly one marker earlier". The removal at T+F+1 is the deterministic anchor.

### 3.6 Landing geometry (`bc_land.py`)

| | Initial (529) | Later (2018) |
|---|---|---|
| mob along heading from station, 3D, q05..q95 | 15.15 … 16.20 | 11.15 … 12.18 |
| extrapolated head travel at T+F | 15.977 … 16.035 | 11.972 … 12.032 |
| landing horizontal distance to room centre | 0.42 … 3.91 | 0.07 … 4.07 |

- Heads do **not** land at the room centre, so the landing must come from the station and the direction.
- The current code starts from the first-packet position (BloodCamp.kt:403, `Spawn(next, …)`). It therefore overshoots by d1 − 0.1 blocks for later heads (0.2 / 0.5 / 0.8 for k = 1/2/3) and by d1 + 0.1 for initial heads (0.3 / 0.5 / 0.7).

### 3.7 Which wave (initial or later)

Source: `bc_class.py` and `bc_table.py`.

| | Initial heads | Later heads |
|---|---|---|
| Throw time − open line | 112.9 … 433.0 (q05 113.9, q50 187.8, q95 341.9) | 450.9 … 1504.9 (q05 463.9, q50 756.0, q95 1163.0) |
| By variant | — | 15-mob camps: 450.9 … 1203.9; 19-mob camps: 511.9 … 1504.9 |

- The "Let's see how you can handle this." line comes at open + 230 … 453 (15-mob camps) and open + 410 … 578 (19-mob camps).
- **Chat flag, as the code does it:** 629 of 630 initial-speed heads moved before the handle line. The one exception is a 19-mob camp: handle line at +578, first move at +873. All 2046 later heads moved after the line. So the chat flag is wrong for 1 in 2676 heads.
- **Speed is exact.**
  - At the first packet, d1 ∈ {0.2, 0.4} means initial and d1 ∈ {0.3, 0.9} means later.
  - d1 = 0.6 is ambiguous (initial k = 3 or later k = 2). The next packet, 3 ticks later, resolves it: Δd = 0.6 (initial) or 0.9 (later).
  - Recommended: use the chat flag only to break the d1 = 0.6 tie until the second packet, then classify by speed.

### 3.8 Validation across players and ping buckets (ADR; `adr_lib.py`, `adr_bc.py`, `adr_stats.py`)

**Sample**
- F7/M7 runs with ids 2026-10-07 to 2026-12-07, not `ADRd` encoded, up to 12 random runs per player (seed 7): 809 players, 5,054 runs.
- 5,038 decoded with `stx:1`; 3,840 have a Watcher line; 2,721 have at least one head; 495 players have heads (F7 1,766 runs, M7 955).

**Heads**
- 22,776 stand tracks of station heads with at least 4 moving rows and an endpoint at least 6 blocks out.
- Classified by fitted speed: later 14,435, initial 6,720, odd 1,621.
- "Clean" fits have a maximum residual below 0.15 blocks: 2,334 initial, 2,726 later.

**Method**
- T_c is the zero crossing of distance against client tick, mapped to server ticks with `n(t) = st.n + (t − st.t)`, following `stx:1` semantics (HANDOFF note; `adr_lib.server_tick_fn`).
- The mob is the first row of an NPC-player or giant spawned within ±8 ticks of `T_c + F` and within 2 blocks of `station + dir·v·F`.
- D = n(mob first row) − n(T).

**Why D sits about 1.6 ticks below the lossless value.**
- ADR rows are client-interpolated, thinned positions (UploadPacker.kt:28, 314-345). They trail the packets by the vanilla 3-step interpolation, so T_c is biased late.
- The bias is the same in every bucket, which is the point of the test.
- Lossless means are 80.53 (initial) and 40.51 (later).

**RTT proxy.** Per run, the median over "Spirit Leap" GUI slot clicks of (client tick of the next server `tp`) − (client tick of the click). That is RTT plus server processing plus tick quantisation, in client ticks.
- All 17,457 samples: 0: 199, 1: 2128, 2: 3587, 3: 5314, 4: 3280, 5: 1966, 6: 721, 7: 123, 8–20: 139.
- Buckets: ≤1 (226 runs), 1.5–2 (455), 2.5–3 (784), ≥3.5 (772), n/a (fewer than 2 leaps: 2,801).
- This is a relative ping ranking, not milliseconds.

| Class | RTT bucket | Heads | Players | D q05 / q25 / **q50** / q75 / q95 | v q50 |
|---|---|---|---|---|---|
| later | ≤1 | 152 | 41 | 37.11 / 38.00 / **38.94** / 39.07 / 40.02 | 0.2999 |
| later | 1.5–2 | 266 | 71 | 37.31 / 38.04 / **38.94** / 39.07 / 40.04 | 0.2999 |
| later | 2.5–3 | 542 | 110 | 37.15 / 38.00 / **38.61** / 39.06 / 40.05 | 0.2999 |
| later | ≥3.5 | 530 | 113 | 37.07 / 38.04 / **38.95** / 39.05 / 39.94 | 0.3000 |
| later | n/a | 1208 | 235 | 37.56 / 38.07 / **38.98** / 39.07 / 40.04 | 0.3000 |
| initial | ≤1 | 109 | 37 | 77.37 / 78.15 / **78.90** / 79.20 / 81.20 | 0.1989 |
| initial | 1.5–2 | 152 | 57 | 77.67 / 78.25 / **78.70** / 79.23 / 80.68 | 0.1980 |
| initial | 2.5–3 | 340 | 99 | 77.49 / 78.14 / **78.62** / 79.18 / 80.38 | 0.1980 |
| initial | ≥3.5 | 315 | 100 | 77.36 / 78.11 / **78.62** / 79.12 / 81.70 | 0.1982 |
| initial | n/a | 974 | 229 | 77.57 / 78.35 / **78.89** / 79.20 / 80.17 | 0.1994 |

**By floor (all buckets)**
- later: F7 1,810 heads, D 37.31 / 38.05 / 38.97 / 39.06 / 40.00; M7 888 heads, D 37.10 / 38.03 / 38.93 / 39.06 / 40.06.
- initial: F7 1,345 heads, D 77.53 / 78.25 / 78.80 / 79.18 / 80.33; M7 545 heads, D 77.33 / 78.16 / 78.69 / 79.24 / 80.69.

**By player** (players with at least 5 linked heads; per-player median D, q05 / q25 / q50 / q75 / q95)
- later, 204 players: 38.04 / 38.49 / 38.96 / 39.00 / 39.09.
- initial, 162 players: 78.15 / 78.54 / 78.80 / 79.00 / 79.28.

**Speeds** (clean fits, q05 … q95): initial 0.19 … 0.20, later 0.29 … 0.31.

**Conclusion.** The constants v and F are universal across 495 players, both floors, and dates through 2026-12-07. The throw→spawn delay in server ticks does not move with ping: medians differ by at most 0.35 ticks across buckets for later heads and 0.28 for initial. The means of the ≥3.5 bucket (38.38 / 78.02) are pulled down by a low tail of mislinks; the quantiles are stable.

### 3.9 Watcher move timer (`MOVE_TICKS = 410`, BloodCamp.kt:85, 233-236, 259-262)

Scripts: `watcher_move.py`, `watcher_starts.py`, `watcher_418.py`, `watcher_stats.py`.

- The Watcher zombie (name-stand id − 1) moves continuously during the camp, so its "first move" is not a fixed delay. First displacement after the open line, over 131 camps: q05 88, q50 238, q95 961.
- **Method:** take the 50 camps where the zombie was tracked from at most open + 60, and record the moments it starts moving after being still for at least 20 ticks.
- **Result:** there are sharp single-tick peaks at **open + 418 (21 camps)** and **open + 478 (29 camps)**, 60 ticks apart. Between 380 and 520 the only other starts are 382 ×2, 388, 391, 415, 439 ×2, 448, 469, 493, 508 and 520 ×4.
- 20 camps show both peaks. Camps where the zombie was already moving at that point cannot show one.
- A 410 countdown from the open line therefore fires 8 ticks (400 ms) before the 418 move.
- Whether "Kill Mobs" is meant to lead the move by 8 ticks, and which event the owner means by "move", is **unverified** (§8 F9, §9).

### 3.10 Current code against the data (error budget)

- **`msUntilSpawn`** (BloodCamp.kt:180) = `(firstWave ? 2000 : 0) + tick·50 − (serverMs − startedMs) + offset`. With the defaults `tick = 38` and `offset = 40` this is 1940 ms (38.8 ticks) after the first packet for later heads and 3940 ms (78.8) for initial heads.
  - Data: add − n1 ∈ {37, 38, 39, 40}, mean 38.54 (later), and {77..80}, mean 78.63 (initial).
  - The constants are about right on average, but ignoring k costs **±1.5 ticks**, plus the Netty/client skew.
  - The k-based formula leaves only the 40/41 coin flip, which is unavoidable and visible as the stand removal.
- **`startedMs`** is averaged over up to `START_SAMPLES = 5` estimates of `now − step·STEP_MS` (BloodCamp.kt:205-209), with `now = serverMs` read on the client thread (line 193).
  - It inherits the Netty skew: 17.0 % of handled packets are 1 tick behind the counter and 1.45 % are 2 or more (§7.3).
  - Averaging only partly hides it. With T from k this machinery is not needed.
- **`FIRST_WAVE_REACH = 16.1`, `LATER_WAVE_REACH = 11.9`** (BloodCamp.kt:86-87) are applied from the first-packet position, not the station. Data: 16.00 / 12.00 from the station (§3.6).

## 4. Relics (M7 P5)

### 4.1 Start packet, spawn and formula

Scripts: `relic_meas.py`, `relic_ent.py`, `relic_show.py`. Data: 5 lossless M7 P5 captures from 2026-10-05 (`429ba6`, `c2ba4d`, `1082a2`, `95cf36`, `ee8c62`).

- **S** = n of the first `entity.wither.hurt` sound with volume 15.0, pitch 1.0 at (54, 66, 76). This matches the code's filter at Relics.kt:193 (`volume == 15f`, `pitch == 1f`, `y <= 100`, `WITHER_HURT`).
  - The throes repeat 14 times per run, with gaps of 5 ticks (most often), 4 or 6.
  - The `spawnIn != 0` guard keeps the first sound.
- **Relic armor stands are added at S + 60** in every capture: 22 of 23 fresh relic stands.
  - The exception: in `c2ba4d` red appeared at S + 116 at a different position, (20.5, 5.78, 59.5).
  - In `429ba6` only 3 colours were in tracking range.
- Fresh stand positions:

  | Relic | Position |
  |---|---|
  | purple | (57, 7.28, 133) |
  | orange | (93, 5.28, 57) |
  | blue | (92, 5.28, 95) |
  | green | (21, 5.28, 95) |
  | red | (21, 5.28, 60) |

- The relic item on the stand (`set_equipment`) arrives at S + 60 (2 captures), at S + 61 (3 captures), and occasionally as late as S + 70 or S + 75.
  - Anything keyed on the item, not the stand, sees the relic 0–15 ticks later.
- Placed relics (stands at the cauldrons) appear at S + 87 … S + 217.

```
On the throes sound (first match; M7, in boss):   S = server tick of that packet
   - client thread: ServerUtils.clientServerTick inside a handleSoundEvent hook, or
   - Netty: ServerUtils.serverTicks read in onReceive (equal to S: no ping of a later tick can precede the packet)
spawnTick = S + 60
HUD (client thread): ticksLeft = spawnTick - ServerUtils.clientServerTick   (shown while > 0)
   -> reaches 0 in the frame whose drain handles the relic add_entity (marker S+60 precedes it in packet order)
```

### 4.2 Validation limits

- **n = 5 captures, one player, one evening.** All 5 agree (S + 60).
- ADR does not record sounds or boss bars, and no ADR anchor exists near S. Checks: the ADR line-kind census (`adr_kinds.py`) lists `sssound` (with no throes data) and `batsound`. I found no wither add/remove anchor near S in the lossless data (`relic_ent.py`).
- So I could not validate this across players or ping buckets. The mechanism is the same as Blood Camp (a Δ of server ticks in one stream), so it is ping-independent by construction. Verification path: §9.

### 4.3 Current code against the data

- **`THROES_TO_RELICS = 59`** (Relics.kt:104). The countdown runs `spawnIn` from 59 down to 0 on Netty pings S+1 … S+59, so it reaches 0 one tick before the relic stands' tick (S+60).
- **The HUD shows `(spawnIn − pingTicks)`** (Relics.kt:60). That subtracts `(averagePing + 25) / 50` more ticks, so at 35 ms it ends 2 ticks early. This mixes an input-latency correction into an arrival countdown.
- **`p5At` and `relicPlaceTick`** are player-y- and click-anchored and advanced on Netty (Relics.kt:197-202). "Relic placed in" times therefore mix server ticks with client actions.
  - A ping-independent anchor would be the server stamp of a packet: the `SetSlot` that clears slot 44, or the placed stand's `add_entity`, against `spawnTick`.
  - This is an owner decision (§8 F6).

## 5. Exact client-thread hook points

### 5.1 Common: the tick source

- `ServerUtils.clientServerTick` (ServerUtils.kt:43). Read it in any client-thread handler of a packet: it equals that packet's server tick (§1.2).
- Per-tick work goes in `TickEvent.ServerClient` (ServerUtils.kt:138). `serverTick` is the new `clientServerTick`; `arrivedMs` is the Netty arrival of that tick's ping, used for sub-tick render extrapolation only.

### 5.2 Blood Camp

| What | Event (thread) | Packet(s) | Value to stamp |
|---|---|---|---|
| Open line → Watcher move timer start | `MessageEvent.Chat` (client) | `system_chat` "[BOSS] The Watcher: <open line>" | `moveAt = clientServerTick + WATCHER_MOVE` |
| "Handle this" line (wave tie-break only) | `MessageEvent.Chat` (client) | `system_chat` | flag |
| Watcher identified | `EntityEvent.SetItemSlot` (client) | `set_equipment` of the zombie (existing, BloodCamp.kt:240-244) | — |
| Head throw (start of timer) | `EntityEvent.Move` (client) | first `move_entity_pos` / `_pos_rot` / `teleport_entity` / `entity_position_sync` of a station head with `newPos != position()` | `n1 = clientServerTick`, `d1`, then `T = n1 − k` |
| Wave confirmation | `EntityEvent.Move` (client) | second move packet of the same head (3 ticks later) | Δd = 0.6 (initial) or 0.9 (later) |
| Countdown / alerts / click countdown | `TickEvent.ServerClient` (client) | marker of each tick | `T + F − serverTick` |
| Truth for logs (mob up) | `EntityEvent.Add` (client) | `add_entity` (NPC player or giant) near the landing | `clientServerTick − T` → log 40/41 or 80/81 |
| Truth for logs (head gone) | `EntityEvent.Remove` (client) | `remove_entities` of the head stand | `clientServerTick − T` → expect F + 1 |

### 5.3 Relics

| What | Event (thread) | Packet | Value |
|---|---|---|---|
| Throes start | client-thread sound handling. Hook point exists: `ClientPacketListener.handleSoundEvent` HEAD when `isSameThread()` (`src/mixin/ServerSoundMixin.java`). Or keep `onReceive` and read `ServerUtils.serverTicks` there, which equals S on Netty | `ClientboundSoundPacket` (wither.hurt, volume 15, pitch 1, y ≤ 100) | `S` |
| Countdown | `TickEvent.ServerClient` (client) or the HUD reading `clientServerTick` | marker | `S + 60 − clientServerTick` |
| P5 start (if kept) | `TickEvent.ServerClient` (client), where `getF7Phase()` is safe | marker | `p5At = serverTick` |
| Pickup / place (if made ping-independent) | `SetSlotEvent` (client), plus `EntityEvent.Add` of the placed stand at the cauldron (client) | `container_set_slot` slot 44; `add_entity` near the cauldron | `clientServerTick` stamps |
| Truth for logs | `EntityEvent.Add` (client) | relic stand `add_entity` | expect `clientServerTick − S = 60` |

## 6. Code-level notes for the main agent

These are notes only; I made no edits. Re-read the files before editing, because their line numbers are as of this report.

### 6.1 `src/adm/features/impl/dungeon/BloodCamp.kt` (489 lines)

| Line(s) | Now | Change to |
|---|---|---|
| 62 | `offset` NumberSetting(40) | Obsolete under the tick formula. It is a guessed constant (§8 F3). If kept as a tuning knob: in ticks, default 0, on the overlay. |
| 63 | `tick` NumberSetting(38, 35..41) | Obsolete: replace with data constants `F_INITIAL = 80`, `F_LATER = 40` (source §3.3), shown on the overlay (§8 F3). |
| 67 | `hitLead` 65 ms | Guessed constant. Express in ticks, overlay + config (§8 F4). |
| 85 | `MOVE_TICKS = 410` | Data shows a move at open + 418 (and + 478). Name the event constant (418) plus an explicit lead tunable, or keep 410 if it is a deliberate lead (§8 F9). |
| 86-87 | `FIRST_WAVE_REACH 16.1`, `LATER_WAVE_REACH 11.9` | `v·F` from the **station**: 0.2·80 = 16.0 and 0.3·40 = 12.0 (§3.6). |
| 88-89 | `STEP_MS = 150`, `START_SAMPLES = 5` | Obsolete. 150 ms is the 3-tick cadence in ms; the averaging only compensates for not knowing k (§8 F2). |
| 93-110 | `Spawn(start, startedMs: Long, …)` | Store `station: Vec3`, `throwTick: Int`, `v`, `F`, `dir`. Drop `startedMs`, `samples`, `startSum` and the velocity in ms. |
| 115, 259-262 | `@Volatile serverMs` advanced on Netty `TickEvent.Server` | Delete. Use `ServerUtils.clientServerTick` on the client thread, and `TickEvent.ServerClient` for the move countdown and alert (no more `mc.execute` hop from Netty). |
| 116, 234 | `moveTicks` counted on Netty, set on the client | `moveAt = clientServerTick + MOVE` set in the chat handler. Alert on `TickEvent.ServerClient` when `serverTick >= moveAt`. |
| 180 | `msUntilSpawn` | `ticksUntilSpawn = throwTick + F − clientServerTick`. For rendering, add the sub-tick fraction `(now − arrivedMs_lastMarker) / 50`. |
| 193-209 | `now = serverMs`, sample averaging | `n1 = ServerUtils.clientServerTick`; `k = round(d1 / v)`; `T = n1 − k`. Classify the wave by speed (§3.7). |
| 212-223 | landing from `spawn.start` (= first packet) | `landing = station + dir · v · F`; `dir` from the first packet (exact, 1/32-block quantised) and refined by the sum of deltas as today. |
| 237 | `SECOND_WAVE_LINE → firstWave = false` | Keep as the d1 = 0.6 tie-break only (1 of 630 initial heads moved after the line). |
| 316, 341 | `now = serverMs` in `assistFrame`, blend over `now − landingMs` | Use `clientServerTick` plus the sub-tick fraction; the blend window in ticks. |
| 362, 372 | `untilSpawn − ping`, `clickMs = nextUntil − ping` | In ticks: `ticksUntil − rttTicks`. Ping use here is legitimate (input timing), but state which ping (average or lowest) on the overlay. |
| 397-406 | `newSpawn`: `Spawn(next, now, …)` when `atSpawn(prev)` | `station = prev`, `k = round(|next − prev| / v)`. Mid-flight: `T = n − round(|p − station| / v)` with `station` from `stepsFromSpawn` (which already walks back to a centred `SPAWN_Y`). |
| 264-272 | `LevelEvent.Load` resets `serverMs` | Reset the per-spawn state only; nothing tick-based is kept across worlds. |

**Debug output to add** (owner rule: as much as wanted):
- One `[BLOODCAMP][THROW] rec=… n1=… d1=… k=… T=… wave=… v=…` line per head.
- `[BLOODCAMP][SPAWN] T=… add=+40|+41 rm=+41 landErr=…` when the mob's `add_entity` and the stand's removal are handled.
- A running histogram of (add − T) and (rm − T) on the overlay.

These lines make the in-game check of §3.4 trivial and catch any Hypixel change.

### 6.2 `src/dungeon/Relics.kt` (229 lines)

| Line(s) | Now | Change to |
|---|---|---|
| 104 | `THROES_TO_RELICS = 59` | **60** (S + 60, 22/23 stands, 5/5 captures), overlay + config while n = 5 (§8 F5). |
| 192-195 | `onReceive<ClientboundSoundPacket>` (Netty) sets `spawnIn` | Stamp `throesTick = S` (client-thread sound hook, or `ServerUtils.serverTicks` read here on Netty, which equals S) into a volatile int. Keep the existing filter. |
| 197-198 | Netty `spawnIn--` | Delete the counter. Compute `spawnTick − clientServerTick` where it is read. |
| 199 | Netty `relicPlaceTick++` while `getF7Phase()` reads the player y on Netty | Race: lines 153 and 176 write it on the client thread. Move to `TickEvent.ServerClient`, or stamp ticks (§8 F6). |
| 201 | Netty `p5At = F7Boss.ticks` with `getF7Phase()` | Move to `TickEvent.ServerClient` (`p5At = serverTick`). |
| 57-61 | HUD `(t − ServerUtils.pingTicks)` | Show `spawnTick − clientServerTick`; drop `pingTicks` (§8 F5). |
| 92 | `p5Ticks` reads the Netty `F7Boss.ticks` from the client thread | Use `clientServerTick`. |

**Debug output to add:**
- `[RELICS][THROES] S=…` on the trigger.
- `[RELICS][SPAWN] color=… dn=…` on each relic stand's `EntityEvent.Add`, with an expected-60 check that logs loudly when dn != 60.

### 6.3 `src/adm/utils/ServerUtils.kt`

- The marker design is correct and is the right tick source.
- `pingTicks` (line 161) is used by Relics in a server-tick countdown (§8 F5).
- There are two counting artefacts. Neither matters for within-world differences, but both matter for `averageTps` and for any span across a world join:
  - Random-id ping bursts at joins: 1,913 of 1,922 non-zero big-id jumps fall within 200 ticks of a world start (`cad_ping6.py`). Runs of consecutive big-id pings are mostly 2 long (3,676 of 4,374 runs). In the 2,300 set_time spans that contain them, counting them gives +1..+4 ticks (1,357 / 488 / 321 / 89 spans) and dropping them gives −1..−3, so some of them are real ticks (`cad_ping3.py`).
  - Occasional missing tick pings: 0.917 % of 1-second spans (§7.1).
  - A possible end architecture: count ticks by the ping-id continuity (step = −1 or +1 per ping including bundled, §7.1) and treat an id-sequence restart as a world boundary. That is a flag (§8 F10), not done here.

### 6.4 `src/aeterna/MobPacketIntervals.java` and `MobInterpolation.java`

See §7.6 and §8 F8.

## 7. Packet cadences (lossless, 522 captures; summaries only)

### 7.1 The `TickEvent.Server` driver: top-level `ping` with id != 0

Scripts: `cad_all.py`, `cad_ping.py`, `cad_ping2.py` … `cad_ping7.py`.

**Volume.** 2,149,274 top-level pings (3,966 of them with id 0, which are not counted), 219,525 bundled pings, and 2,145,308 distinct server ticks.

**Count against game time.** Over 20-tick set_time spans (gameTime +20, 103,064 spans), counted ticks − 20 is:

| Difference | Share | Spans |
|---|---|---|
| 0 | 98.996 % | — |
| −1 | 0.917 % | 945 |
| \|Δ\| ≥ 2 | 0.082 % | — |

- No +1 span appears among the top differences (the list after −1 is −3: 9, +4: 7, +8: 6, +2/+3/+5: 6 each), so the −1 cases are not set_time boundary jitter.
- In 924 of the 945 spans the ping ids are strictly consecutive and the wall time is about 1000 ms (`cad_ping5.py`). Twenty ticks passed but one tick had no top-level ping.
- Spans that contain the slow (lag) cases still hold: 1.5–3 s spans are exact in 88.7 % (`cad_ping2.py`).

**Id continuity** (`cad_ping7.py`, sorted by seq)
- The id is a per-connection counter moving by 1 per ping of either kind: down in most recordings, up in 34 (294,568 +1 steps).
- Between consecutive top-level pings the id steps by −1 with nothing in between (1,708,643 cases) or by −k with exactly k − 1 bundled pings in between: (−2, 1) 45,656; (−3, 2) 82,905; (−4, 3) 1,029; (−5, 4) 49; (−6, 5) 59. The only exception among 1,838,342 decreasing steps is 1 case of (−6, 0).
- So **bundled pings are anticheat extras that arrive in the same burst** (e.g. −1883 top-level at 58209.8 ms, −1884 bundled at 58210.0 ms; `cad_ping3.py` sample). They are not ticks.

**Random ids.** 1,922 jumps of more than 50 between consecutive non-zero top-level ids; 1,913 of them fall within 200 ticks of a world start, and the other 9 are −30000 → −1 resets (`cad_ping6.py`; §6.3).

**Inter-arrival of top-level pings** (2,148,757 intervals, `cad_ping2.py`):

| Interval | Share |
|---|---|
| < 10 ms | 2.49 % |
| 10–20 ms | 3.58 % |
| 20–30 ms | 6.94 % |
| 30–40 ms | 13.74 % |
| 40–45 ms | 5.09 % |
| **45–55 ms** | **39.98 %** |
| 55–60 ms | 5.49 % |
| 60–80 ms | 15.95 % |
| 80–100 ms | 5.54 % |
| 100–150 ms | 0.86 % |
| ≥ 150 ms | 0.35 % |

**Position of the ping inside a burst** (0.1 ms bins, excluding pong/keep_alive; `cad_ping.py`)

| Gap | q50 | q90 | q99 | < 0.5 ms | ≥ 10 ms |
|---|---|---|---|---|---|
| Before the ping | 0 | 46.4 ms | 60 ms | 52.6 % | 40.7 % |
| After the ping | 0 | 29.5 ms | 50 ms | 64.0 % | 21.2 % |

The ping usually opens the tick's burst, which matches the marker-before-packets design.

### 7.2 Server ticks per client frame and per client tick (single player, about 35 ms ping; `cad_ping.py`)

- **Per game-thread drain** (one per frame that applied at least one packet; 4,688,745 drains): 0 ticks 57.8 %, 1 tick 38.9 %, 2 ticks 3.05 %, 3 ticks 0.21 %, 4+ ticks 0.03 %.
- **Per client tick (50 ms):** 0 → 9.9 %, 1 → 72.9 %, 2 → 16.0 %, 3 → 0.86 %, 4+ → 0.23 %.
- **FPS** from the recorder's `tick` lines: q10 / q50 / q90 = 10 / 810 / 1000. 36.8 % of client ticks have 50 or more frames (the counter is capped at 50).
  - The low tail includes unfocused and loading states; this histogram is not a performance measurement.

### 7.3 Netty counter against the client-handled tick (`skew.py`, all 522 captures)

The skew is `n` at the end of the drain (the Netty count, which is what `TickEvent.Server`-driven state holds) minus the handled packet's `n`.

| Measure | 0 | 1 | 2 | 3 | ≥2 total | ≥5 |
|---|---|---|---|---|---|---|
| per handled packet (56,326,664) | 81.513 % | 17.037 % | 1.251 % | 0.118 % | **1.45 %** | 0.045 % |
| per drain, oldest packet (4,688,745) | 74.706 % | 23.704 % | 1.463 % | 0.101 % | 1.591 % | 0.011 % |
| per drain, newest packet | 97.464 % | 2.452 % | 0.074 % | — | 0.083 % | — |

This is the error the current BloodCamp `serverMs` stamps carry, and it is the case for moving to `clientServerTick`.

### 7.4 Rates per second (= per 20 server ticks) by dungeon phase (`cad_phase.py`)

Phase is taken from chat lines (`cad_all.py:PH_LINES`). Server ticks per phase: clear 142,888; blood 443,324; boss (non-F7) 53,850; P1 138,402; P2 400,814; P3 170,011; P4 52,420; P5 4,300; other 739,299.

| Packet | clear | blood | boss | P1 | P2 | P3 | P4 | P5 | other |
|---|---|---|---|---|---|---|---|---|---|
| player_info_update | 72.99 | 20.13 | 22.26 | 4.50 | 4.95 | 4.87 | 8.60 | 4.39 | 19.99 |
| player_info_remove | 8.09 | 1.77 | 1.95 | 0.05 | 0.18 | 0.10 | 0.62 | 0.04 | 1.63 |
| set_score | 1.77 | 1.50 | 1.80 | 2.45 | 1.19 | 1.21 | 1.54 | 1.38 | 1.07 |
| set_objective | 1.76 | 1.66 | 1.66 | 1.55 | 1.67 | 1.65 | 1.67 | 1.71 | 1.12 |
| set_player_team | 19.06 | 12.23 | 13.00 | 10.99 | 10.83 | 9.98 | 12.22 | 14.48 | 6.00 |
| tab_list | 0.15 | 0.13 | 0.13 | 0.05 | 0.02 | 0.02 | 0.02 | 0.01 | 0.04 |
| boss_event | 14.84 | 0.79 | 1.41 | 2.73 | 3.00 | 3.00 | 2.99 | 2.89 | 1.23 |
| set_time | 1.06 | 1.06 | 1.07 | 1.04 | 1.04 | 1.08 | 1.09 | 1.03 | 1.06 |
| block_update | 6.01 | 3.88 | 4.14 | 11.53 | 45.90 | 6.83 | 8.92 | 11.77 | 2.34 |
| section_blocks_update | 4.05 | 3.91 | 4.08 | 11.03 | 4.12 | 7.18 | 37.07 | 10.33 | 2.10 |
| system_chat | 6.93 | 3.42 | 3.61 | 3.76 | 2.80 | 3.85 | 2.89 | 3.95 | 2.91 |
| sound | 25.53 | 8.29 | 11.01 | 40.69 | 18.79 | 17.85 | 20.46 | 6.46 | 7.23 |
| level_particles | 84.98 | 102.34 | 123.78 | 124.43 | 86.65 | 86.00 | 238.11 | 55.54 | 18.99 |
| set_entity_data | 201.22 | 49.88 | 60.57 | 108.40 | 73.77 | 42.46 | 74.71 | 40.42 | 21.25 |
| set_equipment | 154.63 | 30.05 | 32.09 | 36.96 | 23.99 | 14.64 | 26.03 | 40.46 | 30.48 |
| add_entity | 103.63 | 23.63 | 29.28 | 41.31 | 42.01 | 35.17 | 41.83 | 21.90 | 13.91 |
| remove_entities | 31.24 | 8.65 | 11.02 | 13.45 | 7.79 | 5.54 | 10.66 | 3.43 | 10.52 |
| move_entity_pos | 157.14 | 111.01 | 96.83 | 180.94 | 117.57 | 53.70 | 100.92 | 58.57 | 67.90 |
| move_entity_pos_rot | 52.69 | 53.13 | 51.01 | 126.70 | 47.67 | 61.42 | 67.46 | 69.89 | 25.05 |
| move_entity_rot | 20.47 | 17.00 | 10.57 | 19.73 | 7.13 | 2.39 | 3.59 | 1.26 | 7.79 |
| entity_position_sync | 82.51 | 64.06 | 67.53 | 68.68 | 26.92 | 20.50 | 43.91 | 14.71 | 6.53 |
| rotate_head | 173.99 | 76.99 | 75.97 | 153.58 | 94.40 | 62.56 | 102.70 | 14.67 | 17.44 |
| set_entity_motion | 233.80 | 117.26 | 127.26 | 266.98 | 165.11 | 106.49 | 471.14 | 71.01 | 30.98 |
| keep_alive | 1.82 | 1.82 | 1.82 | 1.73 | 1.81 | 1.80 | 1.82 | 1.83 | 1.08 |
| ping (top-level + bundled) | 24.24 | 22.70 | 22.88 | 22.88 | 21.99 | 22.38 | 21.63 | 21.80 | 21.10 |

- teleport_entity was 0.00 in every phase.
- reset_score was at most 0.01 and set_display_objective at most 0.03.
- **Boss bar:** about 3 updates per second in the F7 boss phases, 14.8 per second in clear (room bars), and 0.8 per second in blood.
- **Time:** 1 set_time per 20 ticks in every phase, plus occasional extras: against 103,064 gameTime deltas of 20 there are deltas of 1 (2,868), 19 (2,848) and 0 (2,337) (`cad_ping.py`). The cause of the extras is unverified.

### 7.5 Block-change bursts per server tick (`cad_phase.py`)

`block_update` counts as 1; `section_blocks_update` counts as the length of its change list.

| Phase | Ticks | Share with changes | All ticks q50 / q90 / q99 / q99.9 / max | Ticks with changes q50 / q90 / q99 / max | Packets/tick q99 / max |
|---|---|---|---|---|---|
| clear | 142,888 | 0.223 | 0 / 7 / 89 / 197 / 417 | 4 / 54 / 148 / 417 | 5 / 80 |
| blood | 443,324 | 0.211 | 0 / 4 / 100 / 161 / 350 | 4 / 72 / 142 / 350 | 4 / 64 |
| boss | 53,850 | 0.217 | 0 / 5 / 100 / 172 / 1004 | 4 / 70 / 150 / 1004 | 4 / 17 |
| P1 | 138,402 | 0.394 | 0 / 5 / 361 / 898 / 947 | 2 / 352 / 366 / 947 | 8 / 168 |
| P2 | 400,814 | 0.184 | 0 / 3 / 151 / 379 / 569 | 4 / 148 / 370 / 569 | 115 / 236 |
| P3 | 170,011 | 0.404 | 0 / 12 / 83 / 345 / 773 | 4 / 24 / 173 / 773 | 5 / 60 |
| P4 | 52,420 | 0.763 | 28 / 37 / 103 / 771 / 894 | 36 / 41 / 141 / 894 | 8 / 84 |
| P5 | 4,300 | 0.528 | 1 / 16 / 44 / 116 / 124 | 3 / 25 / 76 / 124 | 6 / 11 |
| other | 739,299 | 0.083 | 0 / 0 / 47 / 233 / 5000+ | 2 / 58 / 3617 / 5000+ | 4 / 115 |

The "other" maxima are capped at 5000; they are chunk and world loads.

### 7.6 Move-packet intervals against `MobPacketIntervals.java` (`cad_phase.py`, `cad_mobvar.py`)

**The table exists.**
- `src/aeterna/MobPacketIntervals.java` (39 lines), `SOURCE = "5 dungeon captures, 2026-10"`, built by `tools/mob-interp/measure_packet_intervals.py` from F7 `4a4c04`, `e7c75a`, `bad8c2`, `8c186d` and F6 `1fc431`.
- It uses the same definitions as my pass: POS covers move/rot/teleport/position_sync, HEAD covers rotate_head, and gaps are 1..10 in n.
- Consumer: `MobInterpolation.stepsFromHistogram` (MobInterpolation.java:54-72) picks the longest gap g ≤ vanillaSteps (3) whose share of the 1..3 mass is at least `Tunables.mobIntervalMinShare` (0.10), with at least 200 samples.

Shares over all 522 captures (`all`) against the Java table (`java`), gap 1..10:

| Type | n (all) | all, gaps 1/2/3/4/6 | java, gaps 1/2/3/4/6 | max \|Δshare\| | Step decision all → java |
|---|---|---|---|---|---|
| armor_stand POS | 8,473,973 | .154 / .026 / .803 / .001 / .012 | .153 / .020 / .801 / .001 / .019 | 0.007 | 3 = 3 |
| wither_skeleton POS | 1,922,576 | .231 / .638 / .013 / .075 / .018 | .180 / .704 / .011 / .059 / .019 | 0.066 | 2 = 2 |
| player POS | 1,595,883 | .164 / .697 / .031 / .067 / .012 | .158 / .749 / .018 / .040 / .012 | 0.052 | 2 = 2 |
| giant POS | 641,713 | .514 / .028 / .454 / .002 / .001 | .675 / .023 / .301 / .000 / .000 | 0.161 | 3 = 3 |
| skeleton POS | 617,671 | .059 / .878 / .008 / .031 / .010 | .051 / .895 / .002 / .037 / .006 | 0.017 | 2 = 2 |
| **spider POS** | 521,020 | .054 / .571 / **.152** / .116 / .064 | .049 / .716 / **.006** / .145 / .046 | 0.146 | **3 ≠ 2** |
| zombie POS | 504,939 | .061 / .469 / .401 / .019 / .033 | .060 / .710 / .147 / .039 / .023 | 0.254 | 3 = 3 |
| wither POS | 329,772 | .331 / .287 / .357 / .015 / .003 | .618 / .111 / .264 / .004 / .000 | 0.287 | 3 = 3 |
| mannequin POS | 39,886 | .004 / .681 / .000 / .142 / .023 | .000 / .552 / .000 / .324 / .019 | 0.182 | 2 = 2 |
| **zombie HEAD** | 370,364 | .062 / .642 / **.188** / .031 / .032 | .060 / .757 / **.082** / .035 / .025 | 0.115 | **3 ≠ 2** |
| **spider HEAD** | 353,400 | .024 / .463 / **.166** / .165 / .102 | .024 / .595 / **.012** / .208 / .081 | 0.154 | **3 ≠ 2** |
| wither HEAD | 52,149 | .017 / .175 / .687 / .028 / .018 | .004 / .048 / .918 / .011 / .004 | 0.231 | 3 = 3 |

**Types missing from the Java table** with enough samples (1..3 mass ≥ 200): creeper, sheep, wolf, cave_spider, rabbit, chicken, cow, ghast, blaze, zombie_villager, ender_dragon, elder_guardian. Those fall back to vanilla steps. Arrow, tnt, wither_skull, item, item_display and fishing_bobber have no interpolation handler, consistent with the Java comment.

**Context dependence** (`cad_mobvar.py`, split by the recorder's floor tag; the Unknown tag mixes F7 and M7, and 27 Unknown recordings carry a 9000-HP zombie, the M7 Watcher HP)

| Type | Tag | Shares, gaps 1/2/3 | Steps |
|---|---|---|---|
| spider POS | F7 | .075 / .916 / .009 | 2 |
| spider POS | Unknown | .059 / .450 / .491 | 3 |
| zombie HEAD | F7 | .063 / .819 / .118 | 3 |
| zombie HEAD | F1 | .145 / .854 / .001 | 2 |
| wither POS | Dungeon | .069 / .832 / .099 | 2 |
| wither POS | Unknown | .033 / .430 / .537 | 3 |

- Per-recording choice for zombie HEAD: 3 steps in 207 recordings and 2 in 139. Wither POS: 125 vs 124.
- **A per-type static table cannot be "current".** The cadence moves with context: floor, boss, and possibly the server.

## 8. Flags for the owner

Each flag is one decision. Option 1 is the recommended end architecture.

- **F1. BloodCamp/Relics Netty tick state** (`serverMs`, `moveTicks`, `spawnIn`, `relicPlaceTick`, `p5At`; BloodCamp.kt:115-116, 259-262; Relics.kt:97, 197-202).
  - 1 (Recommended): stamp packet ticks with `clientServerTick` and do per-tick work in `TickEvent.ServerClient`. This removes the skew (§7.3) and the `relicPlaceTick` race.
  - 2: keep the Netty counters (keeps 18.5 % of stamps 1 or more ticks off, and the race).
- **F2. BloodCamp start estimate** (`STEP_MS`, `START_SAMPLES`, averaging at lines 205-209).
  - 1 (Recommended): replace with the exact `T = n1 − round(d1/v)`. This deletes the averaging band-aid.
  - 2: keep averaging (±1.5-tick phase error remains).
- **F3. `tick` (38) and `offset` (40 ms) settings** (BloodCamp.kt:62-63; guessed constants).
  - 1 (Recommended): replace with the data constants F = 80/40, v = 0.2/0.3 and reach = v·F, shown on the overlay with config overrides.
  - 2: keep them as user knobs (stays a guessed, ms-based offset).
- **F4. `hitLead` 65 ms and the ping lead** (BloodCamp.kt:64-67, 314-315, 362, 372).
  - 1 (Recommended): keep the ping-based lead for input timing, but express it in ticks, show which ping (average or lowest) and the 65 ms extra on the overlay, and make the extra a config item.
  - 2: remove the extra 65 ms (no data supports it).
- **F5. Relics `THROES_TO_RELICS = 59` and HUD `− pingTicks`** (Relics.kt:104, 60).
  - 1 (Recommended): 60 and no `pingTicks`. The HUD then hits 0 in the frame the relics are handled. Overlay plus config for the 60 while n = 5.
  - 2: keep 59 and `− pingTicks` (ends 1 + pingTicks ticks early).
- **F6. "Relic placed in" anchor** (`p5At` from the player's y, `relicPlaceTick` from the click; Relics.kt:150-177, 199-201, 213).
  - 1 (Recommended): anchor on server packet stamps: placed stand `add_entity` or slot-44 `SetSlot` against `spawnTick = S + 60`.
  - 2: keep the player-y / click anchors (mixes client-action time with server ticks).
- **F7. Wave classification** (BloodCamp.kt:237).
  - 1 (Recommended): classify by speed (d1, and the second packet's Δd), using the chat flag only for the d1 = 0.6 tie.
  - 2: keep the chat flag (wrong for 1 of 2676 heads).
- **F8. `MobPacketIntervals` static per-type table** (5 captures; 3 decisions flip over 522).
  - 1 (Recommended, end architecture): learn each entity's cadence from its own packets' server-tick gaps (`clientServerTick` at each handled move). Precompute a context-keyed prior (floor × phase × type) from all 522 captures, used only until an entity has 2 gaps.
  - 2 (stopgap): regenerate the static table from all 522 captures.
  - 3: keep as is.
- **F9. `MOVE_TICKS = 410`** (BloodCamp.kt:85).
  - 1 (Recommended): name the measured event `WATCHER_MOVE = 418` (open → move start) plus an explicit lead tunable (default 8 if the early alert is intended), both on the overlay.
  - 2: keep 410 as a single unexplained constant.
- **F10. Tick counting artefacts** (ServerUtils.kt:77-81; +1..+4 ticks per world join, −1 tick in 0.92 % of seconds).
  - 1 (Recommended): count by ping-id continuity (every ping, bundled included, advances the id by 1; top-level pings mark ticks) and drop id-sequence restarts. This needs bundle access in `onPacket`. Instrument first.
  - 2: keep counting top-level pings (fine for within-world Δ; skews `averageTps` at joins).

## 9. Unverified items, and how to verify each

- **Relic S + 60 across players and pings.** n = 5, one player. Verify by adding `[RELICS][SPAWN] dn=` logging (§6.2) and collecting about 20 M7 runs, or by adding throes-sound capture to ADR.
- **Server-side processing tick of an AOE click** relative to the T+F spawn batch. Client data cannot see it. Verify with an in-game test: send hits at stamped ticks T+F−1, T+F and T+F+1 (relative to the arrival of the server's marker) and log damage-indicator hits.
- **What the Watcher "move" (MOVE_TICKS) means.** The data shows moves at open + 418 and + 478 (§3.9), not what the owner's alert is for. Verify by asking the owner, or by logging `[BLOODCAMP][WATCHER] dn=` for each start of the Watcher's motion.
- **What the recorder's Unknown floor tag means** (§7.6 context split). Verify by labelling each capture's floor from the boss lines or the Watcher HP, then re-running `cad_mobvar.py` per floor.
- **ADR runs encoded `ADRd1`** (44,949 F7/M7 runs, 76 % of December) were not decoded, because `dict-N.bin` is not local. The sampled months (October–December xz/gz) already cover 495 players.
- **`hitLead` 65 ms.** No data in either dataset supports it.

## Appendix A: commands run (all from the scratch folder, `py -I`)

```
py -I recsizes.py  C:/Users/jonah/Documents/SkyblockData/dungeon-recorder-data-2026-10-16
py -I runs_count.py
py -I adr_fmt.py                                            (background; F7/M7 file encodings)
py -I bc_all.py  <lossless root> 24                         -> bcev/*.pkl   (522 files, 38 s)
py -I bc_rows.py                                            -> heads.jsonl  (2,703 rows)
py -I bc_stats1.py ; py -I bc_stats2.py ; py -I bc_land.py ; py -I bc_class.py ; py -I bc_order.py ; py -I bc_table.py ; py -I bc_split.py
py -I relic_meas.py ; py -I relic_ent.py ; py -I relic_show.py ; py -I relic_chat.py
py -I cad_all.py <lossless root> <workers>                  -> cad/*.pkl    (522 files, 54 s)
py -I cad_ping.py ; py -I cad_ping2.py ; py -I cad_ping3.py ; py -I cad_ping4.py 8 ; py -I cad_ping5.py ; py -I cad_ping6.py ; py -I cad_ping7.py
py -I cad_phase.py ; py -I cad_mobvar.py
py -I skew.py <lossless root> 22                            -> skew/*.pkl   (36 s)
py -I watcher_move.py <lossless root> 22                    -> wmove/*.pkl  (54 s)
py -I watcher_stats.py ; py -I watcher_traj.py ; py -I watcher_starts.py ; py -I watcher_418.py
py -I adr_bc.py 3 20                                        -> adr_runs.jsonl   (1,560 runs, pilot)
py -I adr_bc.py 12 20 adr_runs12.jsonl                      -> adr_runs12.jsonl (5,054 runs; tables in 3.8)
py -I adr_stats.py adr_runs12.jsonl
```

## Appendix B: script sources

The full source of every scratch script follows. Exploration-only scripts (peeks and printers) are included too; they produced no number quoted above unless named in the text.

### Dataset layout and counts

#### `ls_lossless.py`: lossless dataset layout peek

```python
import os, sys
root = sys.argv[1]
names = sorted(os.listdir(root))
print("entries:", len(names))
dirs = [n for n in names if os.path.isdir(os.path.join(root, n))]
files = [n for n in names if not os.path.isdir(os.path.join(root, n))]
print("dirs:", len(dirs), "files:", len(files))
print("first dirs:", dirs[:5])
print("last dirs:", dirs[-3:])
print("files:", files[:10])
for d in dirs[:2]:
    sub = sorted(os.listdir(os.path.join(root, d)))
    print(d, "->", len(sub), sub[:20])
    for s in sub[:20]:
        p = os.path.join(root, d, s)
        print("   ", s, os.path.getsize(p) if os.path.isfile(p) else "dir")
```

#### `ls_recs.py`: recording folder listing check

```python
import os, sys, collections
root = sys.argv[1]
for sub in ("engineerclient-recordings", "devgineerclient-recordings"):
    d = os.path.join(root, "recordings", sub)
    names = sorted(os.listdir(d))
    labels = collections.Counter(n.split("_")[2] if n.count("_") >= 3 else "?" for n in names)
    print(sub, len(names), dict(labels))
    print("  sample:", names[:2], names[-2:])
    first = os.path.join(d, names[0])
    fs = sorted(os.listdir(first))
    print("  files in first:", len(fs), fs[:12])
```

#### `recsizes.py`: recording count and total size (522, 21.84 GB)

```python
import os, sys, json
root = sys.argv[1]
rows = []
for sub in ("engineerclient-recordings", "devgineerclient-recordings"):
    d = os.path.join(root, "recordings", sub)
    for n in sorted(os.listdir(d)):
        p = os.path.join(d, n)
        try: fs = os.listdir(p)
        except OSError: continue
        parts = [f for f in fs if f.startswith("part") and f.endswith(".jsonl.gz")]
        size = sum(os.path.getsize(os.path.join(p, f)) for f in parts)
        rows.append((size, len(parts), sub[:3], n))
rows.sort()
print("recordings:", len(rows), "total GB:", round(sum(r[0] for r in rows)/1e9, 2))
print("median MB:", rows[len(rows)//2][0]/1e6)
for r in rows[-6:]: print(round(r[0]/1e6), r[1], r[2], r[3])
f7 = [r for r in rows if "_F7_" in r[3]]
print("F7:", len(f7), "median MB", f7[len(f7)//2][0]/1e6)
for r in f7[len(f7)//2: len(f7)//2+3]: print(round(r[0]/1e6), r[1], r[2], r[3])
```

#### `runs_count.py`: runs.json counts (171,821 runs; F7/M7; players)

```python
import json, collections
rows = json.load(open("C:/Users/jonah/Documents/SkyblockData/runs.json", encoding="utf-8"))
c = collections.Counter(r["floor"] for r in rows)
print("runs", len(rows), "id date range", min(r["id"][:8] for r in rows), max(r["id"][:8] for r in rows), "F7", c["F7"], "M7", c["M7"],
      "players F7/M7", len({r["self"].lower() for r in rows if r["floor"] in ("F7", "M7")}))
```

#### `peek.py`: format peek on 1-3 lossless samples

```python
import gzip, json, os, sys, collections
rec = sys.argv[1]
want = set(sys.argv[2].split(",")) if len(sys.argv) > 2 else set()
maxlines = int(sys.argv[3]) if len(sys.argv) > 3 else 400000
parts = sorted(n for n in os.listdir(rec) if n.startswith("part") and n.endswith(".jsonl.gz"))
cnt = collections.Counter()
shown = collections.Counter()
nl = 0
for part in parts[:1]:
    with gzip.open(os.path.join(rec, part), "rt", errors="replace") as fh:
        for line in fh:
            nl += 1
            if nl > maxlines: break
            try: d = json.loads(line)
            except ValueError: continue
            k = d.get("k"); p = d.get("p")
            key = k if p is None else k + ":" + p
            cnt[key] += 1
            if (key in want or k in want) and shown[key] < 2:
                shown[key] += 1
                print("EX", key, line[:700].rstrip())
print("lines", nl)
for k, v in cnt.most_common(90):
    print(v, k)
```

#### `peek2.py`: format peek on 1-3 lossless samples

```python
import gzip, json, os, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
rec = sys.argv[1]
parts = sorted(n for n in os.listdir(rec) if n.startswith("part") and n.endswith(".jsonl.gz"))
shown = {"chat": 0, "head": 0, "stand": 0, "teleport": 0, "sync": 0, "edata": 0}
for part in parts:
    with gzip.open(os.path.join(rec, part), "rt", errors="replace") as fh:
        for line in fh:
            if not line.startswith('{"k":"in"'): continue
            if shown["chat"] < 2 and '"minecraft:system_chat"' in line and "The Watcher" in line:
                shown["chat"] += 1; print("CHAT", line[:900].rstrip())
            elif shown["head"] < 1 and '"minecraft:set_equipment"' in line and "player_head" in line and '"HEAD"' in line:
                shown["head"] += 1; print("HEAD", line[:2500].rstrip())
            elif shown["stand"] < 2 and '"minecraft:add_entity"' in line and "armor_stand" in line:
                shown["stand"] += 1; print("STAND", line[:900].rstrip())
            elif shown["teleport"] < 1 and '"minecraft:teleport_entity"' in line:
                shown["teleport"] += 1; print("TP", line[:900].rstrip())
            elif shown["sync"] < 1 and '"minecraft:entity_position_sync"' in line:
                shown["sync"] += 1; print("SYNC", line[:900].rstrip())
            elif shown["edata"] < 2 and '"minecraft:set_entity_data"' in line and "Watcher" in line:
                shown["edata"] += 1; print("EDATA", line[:1500].rstrip())
            if all(v >= 1 for v in shown.values()) and shown["chat"] >= 2 and shown["edata"] >= 2: break
```

### Ping exploration (single recordings)

#### `pings.py`: ping id/arrival check on one recording

```python
import gzip, json, os, sys, collections
rec = sys.argv[1]
parts = sorted(n for n in os.listdir(rec) if n.startswith("part") and n.endswith(".jsonl.gz"))
lines = []
for part in parts[:1]:
    with gzip.open(os.path.join(rec, part), "rt", errors="replace") as fh:
        for line in fh:
            if not line.startswith('{"k":"in"') and not line.startswith('{"k":"bundle"'): continue
            d = json.loads(line)
            lines.append(d)
lines.sort(key=lambda d: d["seq"])
print("in/bundle lines", len(lines))
# top-level pings
prev_id = None
deltas = collections.Counter()
odd = []
bundle_members = collections.defaultdict(list)
for d in lines:
    if "b" in d and d["k"] == "in":
        bundle_members[d["b"]].append(d["p"])
for d in lines:
    if d["k"] != "in" or d.get("p") != "minecraft:ping": continue
    pid = d["f"]["id"]
    if "b" in d:
        continue
    if prev_id is not None:
        dl = pid - prev_id
        deltas[dl if abs(dl) < 5 else ("big" if dl > 0 else "bigneg")] += 1
        if dl != -1 and len(odd) < 12: odd.append((d["seq"], d["n"], prev_id, pid))
    prev_id = pid
print("top-level ping id deltas:", deltas.most_common(10))
print("odd examples (seq,n,prev,id):", odd)
bp = collections.Counter()
for b, mem in bundle_members.items():
    if "minecraft:ping" in mem:
        bp[tuple(mem)] += 1
print("bundles containing ping:", bp.most_common(8))
```

#### `pingpos.py`: ping position in bursts, one recording

```python
import gzip, json, os, sys, collections
rec = sys.argv[1]
GAP_NS = int(float(sys.argv[2]) * 1e6) if len(sys.argv) > 2 else 8_000_000
parts = sorted(n for n in os.listdir(rec) if n.startswith("part") and n.endswith(".jsonl.gz"))
ins = []
for part in parts:
    with gzip.open(os.path.join(rec, part), "rt", errors="replace") as fh:
        for line in fh:
            if not line.startswith('{"k":"in"'): continue
            d = json.loads(line)
            if "b" in d and d.get("bi", 0) != 0: continue   # one line per bundle
            ins.append((d["seq"], d["ns"], d["p"], "b" in d, d["n"], d.get("f", {}).get("id") if d["p"] == "minecraft:ping" else None))
ins.sort()
print("in lines (bundles collapsed):", len(ins))
# bursts by arrival gap
bursts = []
cur = [ins[0]]
for a, b in zip(ins, ins[1:]):
    if b[1] - a[1] > GAP_NS:
        bursts.append(cur); cur = []
    cur.append(b)
bursts.append(cur)
print("bursts:", len(bursts))
pos = collections.Counter()
npings = collections.Counter()
for bu in bursts:
    pings = [i for i, x in enumerate(bu) if x[2] == "minecraft:ping" and not x[3]]
    npings[len(pings)] += 1
    for i in pings:
        if len(bu) == 1: pos["alone"] += 1
        elif i == 0: pos["first"] += 1
        elif i == len(bu) - 1: pos["last"] += 1
        else: pos["middle"] += 1
print("top-level ping position in burst:", dict(pos))
print("pings per burst:", sorted(npings.items())[:10])
# what precedes and follows a top-level ping
before = collections.Counter(); after = collections.Counter()
gb = []; ga = []
for i, x in enumerate(ins):
    if x[2] == "minecraft:ping" and not x[3] and 0 < i < len(ins) - 1:
        before[ins[i-1][2]] += 1; after[ins[i+1][2]] += 1
        gb.append((x[1] - ins[i-1][1]) / 1e6); ga.append((ins[i+1][1] - x[1]) / 1e6)
def q(v):
    v = sorted(v); n = len(v)
    return [round(v[int(n*p)], 2) for p in (0.1, 0.25, 0.5, 0.75, 0.9)]
print("gap before ping ms q10..q90:", q(gb))
print("gap after ping ms q10..q90:", q(ga))
print("before:", before.most_common(8))
print("after:", after.most_common(8))
```

### Blood Camp, lossless

#### `bc_extract.py`: prototype single-recording extractor

```python
"""Blood camp extractor for one lossless capture: Watcher chat, wall-skull stands that move (heads), their tracks,
mob add_entity events, removals, pings and set_time. Output: one pickle per recording."""
import gzip, json, os, sys, pickle, re, hashlib
MOVE = ("minecraft:move_entity_pos", "minecraft:move_entity_pos_rot", "minecraft:teleport_entity", "minecraft:entity_position_sync")
KEEP_P = set(MOVE) | {"minecraft:ping", "minecraft:set_time", "minecraft:system_chat", "minecraft:add_entity",
                      "minecraft:remove_entities", "minecraft:set_equipment", "minecraft:set_entity_data", "minecraft:set_player_team",
                      "minecraft:respawn", "minecraft:login"}
PRE = re.compile(r'^\{"k":"in".*?"p":"([a-z_:]+)"')
def texhash(f):
    try:
        for slot, item in f["slots"]:
            if slot == "HEAD" and item and item.get("id") == "minecraft:player_head":
                props = item["full"]["components"]["minecraft:profile"].get("properties") or []
                for pr in props:
                    if pr.get("name") == "textures":
                        return hashlib.sha1(pr["value"].encode()).hexdigest()[:10], pr["value"]
                return "noprops", None
    except Exception:
        return "err", None
    return None
def run(rec, out):
    parts = sorted(n for n in os.listdir(rec) if n.startswith("part") and n.endswith(".jsonl.gz"))
    ev = []   # (seq, n, t, ns, kind, payload)
    for part in parts:
        try:
            fh = gzip.open(os.path.join(rec, part), "rt", encoding="utf-8", errors="replace")
            for line in fh:
                if not line.startswith('{"k":"in"'): continue
                m = PRE.match(line)
                if not m: continue
                p = m.group(1)
                if p not in KEEP_P: continue
                if p == "minecraft:system_chat" and ("Watcher" not in line and "BLOOD DOOR" not in line and "Catacombs" not in line): continue
                if p == "minecraft:set_equipment" and "player_head" not in line: continue
                if p == "minecraft:set_entity_data" and "Watcher" not in line and '"etype":"minecraft:zombie"' not in line: continue
                if p == "minecraft:set_player_team" and "Catacombs" not in line: continue
                try: d = json.loads(line)
                except ValueError: continue
                f = d.get("f") or {}
                n, t, seq, ns = d["n"], d["t"], d["seq"], d["ns"]
                inb = "b" in d
                if p == "minecraft:ping":
                    ev.append((seq, n, t, ns, "ping", (f.get("id"), inb)))
                elif p == "minecraft:set_time":
                    ev.append((seq, n, t, ns, "time", f.get("gameTime")))
                elif p == "minecraft:system_chat":
                    c = f.get("content") or {}
                    ev.append((seq, n, t, ns, "chat", c.get("t") if isinstance(c, dict) else str(c)))
                elif p == "minecraft:add_entity":
                    ev.append((seq, n, t, ns, "add", (f.get("id"), f.get("type"), f.get("x"), f.get("y"), f.get("z"), inb)))
                elif p == "minecraft:remove_entities":
                    ev.append((seq, n, t, ns, "rm", tuple(f.get("entityIds") or ())))
                elif p == "minecraft:set_equipment":
                    th = texhash(f)
                    if th: ev.append((seq, n, t, ns, "head", (f.get("entity"), th[0], th[1])))
                elif p in MOVE:
                    eid = f.get("entityId", f.get("id"))
                    ev.append((seq, n, t, ns, "mv", (eid, tuple(d.get("abs") or ()), p[10:])))
                elif p == "minecraft:set_entity_data":
                    # keep custom name (index 2) and health (index 9)
                    name = None; hp = None
                    for it in f.get("packedItems") or []:
                        if it[0] == 2 and isinstance(it[2], dict): name = it[2].get("t")
                        if it[0] == 9 and isinstance(it[2], (int, float)): hp = it[2]
                    ev.append((seq, n, t, ns, "edata", (f.get("id"), d.get("etype"), name, hp)))
                elif p == "minecraft:set_player_team":
                    m2 = re.search(r"The Catacombs \(([FM]\d)\)", line)
                    if m2: ev.append((seq, n, t, ns, "floor", m2.group(1)))
                elif p in ("minecraft:respawn", "minecraft:login"):
                    ev.append((seq, n, t, ns, "world", p))
            fh.close()
        except (OSError, EOFError) as e:
            ev.append((10**18, 0, 0, 0, "err", str(e)))
    ev.sort(key=lambda e: e[0])
    with open(out, "wb") as fo:
        pickle.dump(ev, fo)
    return len(ev)
if __name__ == "__main__":
    print(run(sys.argv[1], sys.argv[2]))
```

#### `bc_all.py`: full extraction -> bcev/*.pkl

```python
"""Blood camp extraction over every lossless capture. Per recording, keeps a compact event list (pickle in ./bcev/):
chat (Watcher, door, floor entry, [BOSS]), add_entity (all), remove_entities, set_equipment of player heads (texture hash),
moves of head-wearing armor stands, set_entity_data names/HP for zombies + Watcher stand.
Usage: py -I bc_all.py <recordings root> <workers>"""
import gzip, json, os, sys, pickle, re, hashlib, time
from concurrent.futures import ProcessPoolExecutor
MOVE = {"minecraft:move_entity_pos", "minecraft:move_entity_pos_rot", "minecraft:teleport_entity", "minecraft:entity_position_sync"}
PRE = re.compile(r'^\{"k":"in","seq":(\d+),"t":(-?\d+),"n":(-?\d+),"ms":\d+,"ns":(-?\d+),"p":"([a-z_:]+)"')
OUT = "bcev"
def texhash(f):
    try:
        for slot, item in f["slots"]:
            if slot == "HEAD" and item and item.get("id") == "minecraft:player_head":
                props = (item.get("full") or {}).get("components", {}).get("minecraft:profile", {}).get("properties") or []
                for pr in props:
                    if pr.get("name") == "textures":
                        return hashlib.sha1(pr["value"].encode()).hexdigest()[:12]
                return "noprops"
    except Exception:
        return "err"
    return None
def work(rec):
    name = os.path.basename(rec)
    out = os.path.join(OUT, name + ".pkl")
    if os.path.exists(out): return name, "cached"
    parts = sorted(n for n in os.listdir(rec) if n.startswith("part") and n.endswith(".jsonl.gz"))
    ev = []
    headstands = set()
    stands = set()
    err = None
    for part in parts:
        try:
            with gzip.open(os.path.join(rec, part), "rt", encoding="utf-8", errors="replace") as fh:
                for line in fh:
                    if not line.startswith('{"k":"in"'): continue
                    m = PRE.match(line)
                    if not m: continue
                    p = m.group(5)
                    seq, t, n = int(m.group(1)), int(m.group(2)), int(m.group(3))
                    if p in MOVE:
                        i = line.find('"e":[')
                        if i < 0: continue
                        j = line.find(']', i)
                        try: eid = int(line[i+5:j].split(",")[0])
                        except ValueError: continue
                        if eid not in headstands: continue
                        d = json.loads(line)
                        ev.append((seq, n, t, "mv", (eid, tuple(d.get("abs") or ()), p[10:])))
                    elif p == "minecraft:add_entity":
                        d = json.loads(line); f = d["f"]
                        ty = f.get("type")
                        if ty == "minecraft:armor_stand": stands.add(f["id"])
                        ev.append((seq, n, t, "add", (f["id"], ty, f.get("x"), f.get("y"), f.get("z"))))
                    elif p == "minecraft:remove_entities":
                        d = json.loads(line)
                        ids = tuple(d["f"].get("entityIds") or ())
                        for i2 in ids: headstands.discard(i2)
                        ev.append((seq, n, t, "rm", ids))
                    elif p == "minecraft:set_equipment":
                        if "player_head" not in line and "_KING_RELIC" not in line: continue
                        d = json.loads(line); f = d["f"]
                        eid = f.get("entity")
                        th = texhash(f)
                        if th and eid in stands: headstands.add(eid)
                        relic = None
                        for slot, item in f.get("slots") or []:
                            if item and "KING_RELIC" in str(item.get("sb")): relic = (slot, item.get("sb"))
                        ev.append((seq, n, t, "eq", (eid, th, relic)))
                    elif p == "minecraft:system_chat":
                        if not ("Watcher" in line or "BLOOD DOOR" in line or "Catacombs" in line or "[BOSS]" in line or "Relic" in line): continue
                        d = json.loads(line); c = d["f"].get("content")
                        ev.append((seq, n, t, "chat", c.get("t") if isinstance(c, dict) else str(c)))
                    elif p == "minecraft:set_entity_data":
                        if "The Watcher" not in line and '"etype":"minecraft:zombie"' not in line: continue
                        d = json.loads(line); f = d["f"]
                        nm = None; hp = None
                        for it in f.get("packedItems") or []:
                            if it[0] == 2 and isinstance(it[2], dict): nm = it[2].get("t")
                            if it[0] == 9 and isinstance(it[2], (int, float)): hp = it[2]
                        ev.append((seq, n, t, "edata", (f.get("id"), d.get("etype"), nm, hp)))
                    elif p == "minecraft:sound":
                        if "wither" not in line: continue
                        d = json.loads(line); f = d["f"]
                        snd = f.get("sound")
                        if isinstance(snd, dict): snd = snd.get("location") or snd.get("id") or str(snd)
                        ev.append((seq, n, t, "snd", (str(snd)[:60], f.get("x"), f.get("y"), f.get("z"), f.get("volume"), f.get("pitch"))))
                    elif p in ("minecraft:respawn", "minecraft:login"):
                        ev.append((seq, n, t, "world", p))
        except (OSError, EOFError, ValueError) as e:
            err = str(e)
    ev.sort(key=lambda e: e[0])
    with open(out + ".part", "wb") as fo:
        pickle.dump({"ev": ev, "err": err}, fo)
    os.replace(out + ".part", out)
    return name, len(ev)
def main():
    root, workers = sys.argv[1], int(sys.argv[2])
    os.makedirs(OUT, exist_ok=True)
    recs = []
    for sub in ("engineerclient-recordings", "devgineerclient-recordings"):
        d = os.path.join(root, "recordings", sub)
        for n in sorted(os.listdir(d)):
            recs.append(os.path.join(d, n))
    t0 = time.time(); done = 0
    with ProcessPoolExecutor(workers) as ex:
        for name, r in ex.map(work, recs, chunksize=1):
            done += 1
            if done % 50 == 0: print(done, len(recs), round(time.time() - t0), "s", flush=True)
    print("done", done, round(time.time() - t0), "s")
if __name__ == "__main__":
    main()
```

#### `bc_lib.py`: camp segmentation and analysis helpers

```python
import math, re, collections, bisect
SPAWN_Y = (71.75, 75.75, 79.75)
ROMAN = {"I": 1, "II": 2, "III": 3, "IV": 4, "V": 5, "VI": 6, "VII": 7}
ENTRY = re.compile(r"entered (MM )?The Catacombs, Floor ([IVX]+)!")
WATCHER = "[BOSS] The Watcher: "
SECOND_WAVE = WATCHER + "Let's see how you can handle this."
OPEN15 = WATCHER + "Ah, we meet again. As I foresaw..."
OPEN19 = WATCHER + "Things feel a little more roomy now, eh?"
def floor_at(ev, seq):
    fl = None
    for e in ev:
        if e[0] > seq: break
        if e[3] == "chat" and e[4]:
            m = ENTRY.search(e[4])
            if m: fl = ("M" if m.group(1) else "F") + str(ROMAN.get(m.group(2), 0))
        if e[3] == "world": pass
    return fl
def camps(ev):
    """yield camp dicts: t0 (n of first Watcher line), door_n, floor, variant, seq0, end_n"""
    out = []
    door = None
    cur = None
    for e in ev:
        if e[3] != "chat" or not e[4]: continue
        txt = e[4]
        if "The BLOOD DOOR has been opened!" in txt:
            door = e
            continue
        if txt.startswith(WATCHER):
            if cur is None or e[1] - cur["last_n"] > 1500 or (door is not None and door[0] > cur["seq0"]):
                cur = {"t0": e[1], "seq0": e[0], "door_n": door[1] if door is not None and 0 <= e[1] - door[1] <= 10 else None,
                       "lines": [], "last_n": e[1]}
                out.append(cur)
            cur["lines"].append((e[1], txt))
            cur["last_n"] = e[1]
    for c in out:
        c["floor"] = floor_at(ev, c["seq0"])
        first = c["lines"][0][1]
        c["variant"] = 15 if first == OPEN15 else 19 if first == OPEN19 else None
        c["handle_n"] = next((n for n, t in c["lines"] if t == SECOND_WAVE), None)
        c["proven_n"] = None
    return out
def analyse(ev, camp, slack_before=40, after=2000):
    t0 = camp["t0"]
    lo, hi = t0 - 400, t0 + after
    # watcher id from name edata
    wname = None
    for e in ev:
        if e[3] == "edata" and e[4][2] and "The Watcher" in e[4][2] and lo <= e[1] <= hi:
            wname = e[4][0]; break
    adds = collections.defaultdict(list)
    for e in ev:
        if e[3] == "add": adds[e[4][0]].append(e)
    centre = None
    if wname is not None and (wname - 1) in adds:
        a = [x for x in adds[wname - 1] if x[1] <= t0 + 50]
        if a: centre = (a[-1][4][2], a[-1][4][3], a[-1][4][4])
    camp["centre"] = centre
    camp["watcher_id"] = wname - 1 if wname is not None else None
    if centre is None:
        camp["heads"] = []; return camp
    cx, cy, cz = centre
    # stand textures
    tex = {}
    for e in ev:
        if e[3] == "eq" and e[4][1] and e[4][1] not in ("err",): tex[e[4][0]] = e[4][1]
    # wall stands (last add before hi)
    wall = {}
    for eid, al in adds.items():
        al2 = [x for x in al if x[1] <= hi]
        if not al2: continue
        a = al2[-1][4]
        if a[1] != "minecraft:armor_stand" or eid not in tex: continue
        if any(abs(a[3] - y) < 0.01 for y in SPAWN_Y) and 8 <= math.hypot(a[2] - cx, a[4] - cz) <= 18:
            wall[eid] = (al2[-1], (a[2], a[3], a[4]))
    rm = {}
    for e in ev:
        if e[3] == "rm" and lo <= e[1] <= hi + 200:
            for i in e[4]:
                if i in wall and i not in rm and e[0] > wall[i][0][0]: rm[i] = e
    tracks = collections.defaultdict(list)
    for e in ev:
        if e[3] == "mv" and e[4][0] in wall and lo <= e[1] <= hi and e[0] > wall[e[4][0]][0][0] and e[4][1]:
            tracks[e[4][0]].append(e)
    mobs = []
    for eid, al in adds.items():
        for x in al:
            a = x[4]
            if a[1] in ("minecraft:player", "minecraft:giant", "minecraft:zombie") and t0 - 5 <= x[1] <= hi and math.hypot(a[2] - cx, a[4] - cz) < 6:
                mobs.append(x)
    mobs.sort(key=lambda x: x[0])
    heads = []
    for eid, (addev, st) in wall.items():
        tr = [x for x in tracks.get(eid, []) if x[1] >= t0 - slack_before]
        moved = [x for x in tr if math.dist(st, x[4][1]) > 0.01]
        if not moved: continue
        first = moved[0]
        # prior zero move (stand at station) n
        before = [x for x in tr if x[0] < first[0]]
        rme = rm.get(eid)
        trk = [(x[1], x[4][1], x[4][2], x[0]) for x in tr if x[0] >= first[0] and (rme is None or x[0] < rme[0])]
        heads.append({"eid": eid, "station": st, "add_n": addev[1], "tex": tex.get(eid), "first_n": first[1], "first_seq": first[0],
                      "first_pos": first[4][1], "first_kind": first[4][2], "prev_n": before[-1][1] if before else None,
                      "track": trk, "rm_n": rme[1] if rme else None, "rm_seq": rme[0] if rme else None})
    heads.sort(key=lambda h: h["first_seq"])
    # link mobs: closest add (by seq) at/after the head's last row, horizontally within 3.5 blocks of the head's last position
    used = set()
    for h in heads:
        last = h["track"][-1]
        best = None
        for x in mobs:
            if x[4][0] in used: continue
            dn = x[1] - last[0]
            if dn < -6 or dn > 12: continue
            dh = math.hypot(x[4][2] - last[1][0], x[4][4] - last[1][2])
            if dh > 3.5: continue
            score = abs(dn) + dh
            if best is None or score < best[0]: best = (score, x)
        if best:
            used.add(best[1][4][0])
            x = best[1]
            h["mob"] = {"eid": x[4][0], "type": x[4][1], "n": x[1], "seq": x[0], "pos": (x[4][2], x[4][3], x[4][4])}
        else:
            h["mob"] = None
    camp["heads"] = heads
    camp["mobs"] = [(x[1], x[4][1], x[4][0]) for x in mobs]
    return camp
```

#### `bc_show.py`: timeline printer (exploration)

```python
import pickle, sys, collections, math
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
ev = pickle.load(open(sys.argv[1], "rb"))
t0 = None
for e in ev:
    if e[4] == "chat" and e[5] and e[5].startswith("[BOSS] The Watcher:"):
        t0 = e[1]; break
print("t0 n =", t0)
for e in ev:
    if e[4] == "chat": print("CHAT", e[1] - t0, e[5][:80])
    if e[4] == "floor": pass
floors = collections.Counter(e[5] for e in ev if e[4] == "floor")
print("floors:", floors)
# stands with head textures
heads = {}
for e in ev:
    if e[4] == "head": heads.setdefault(e[5][0], e[5][1])
adds = {}
for e in ev:
    if e[4] == "add": adds[e[5][0]] = (e[1], e[5])
# tracks
tracks = collections.defaultdict(list)
for e in ev:
    if e[4] == "mv" and e[5][0] in heads and e[5][1]: tracks[e[5][0]].append((e[1], e[5][1], e[5][2]))
rms = {}
for e in ev:
    if e[4] == "rm":
        for i in e[5]: rms.setdefault(i, e[1])
moved = []
for eid, tr in tracks.items():
    a = adds.get(eid)
    if not a: continue
    st = (a[1][2], a[1][3], a[1][4])
    if t0 is None or not (t0 - 50 <= tr[0][0] <= t0 + 1500): continue
    d = math.dist(st, tr[-1][1])
    if d < 3: continue
    moved.append((tr[0][0], eid, st, tr, rms.get(eid)))
moved.sort()
print("moved heads in camp window:", len(moved))
for first, eid, st, tr, rm in moved[:6]:
    print("HEAD", eid, "added n", adds[eid][0] - t0, "station", st, "rm", (rm - t0) if rm else None)
    for n, pos, kind in tr[:30]:
        print("   ", n - t0, kind, tuple(round(v, 3) for v in pos), "dist", round(math.dist(st, pos), 3))
```

#### `bc_show2.py`: timeline printer (exploration)

```python
import pickle, sys, collections, math
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
ev = pickle.load(open(sys.argv[1], "rb"))
t0 = next(e[1] for e in ev if e[4] == "chat" and e[5] and e[5].startswith("[BOSS] The Watcher:"))
names = [e for e in ev if e[4] == "edata" and e[5][2] and "The Watcher" in e[5][2]]
print("watcher name edata:", [(e[1]-t0, e[5][0], e[5][1]) for e in names[:3]])
adds = {}
for e in ev:
    if e[4] == "add": adds.setdefault(e[5][0], []).append((e[1], e[5]))
wid = names[0][5][0] - 1 if names else None
print("watcher zombie add:", [(a[0]-t0, a[1][1:5]) for a in adds.get(wid, [])])
c = adds[wid][0][1][2:5] if wid in adds else None
ys = collections.Counter()
for eid, al in adds.items():
    for n, a in al:
        if a[1] == "minecraft:armor_stand" and c and math.hypot(a[2]-c[0], a[4]-c[2]) < 20:
            ys[round(a[3], 4)] += 1
print("stand add y near centre:", ys.most_common(12))
```

#### `bc_show3.py`: timeline printer (exploration)

```python
import pickle, sys, collections, math
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
ev = pickle.load(open(sys.argv[1], "rb"))
NSHOW = int(sys.argv[2]) if len(sys.argv) > 2 else 4
t0 = next(e[1] for e in ev if e[4] == "chat" and e[5] and e[5].startswith("[BOSS] The Watcher:"))
wname = next(e for e in ev if e[4] == "edata" and e[5][2] and "The Watcher" in e[5][2])
wid = wname[5][0] - 1
adds = collections.defaultdict(list)
for e in ev:
    if e[4] == "add": adds[e[5][0]].append((e[1], e[5], e[0]))
c = adds[wid][0][1][2:5]
SPAWN_Y = (71.75, 75.75, 79.75)
stands = {}
for eid, al in adds.items():
    n, a, seq = al[-1]
    if a[1] == "minecraft:armor_stand" and math.hypot(a[2]-c[0], a[4]-c[2]) < 20 and any(abs(a[3]-y) < 0.01 for y in SPAWN_Y):
        stands[eid] = (a[2], a[3], a[4])
tracks = collections.defaultdict(list)
rms = {}
for e in ev:
    if e[4] == "mv" and e[5][0] in stands and e[5][1]: tracks[e[5][0]].append((e[1], e[5][1], e[5][2], e[0]))
    if e[4] == "rm":
        for i in e[5]:
            if i in stands: rms.setdefault(i, e[1])
mobs = [(n, a, seq) for eid, al in adds.items() for (n, a, seq) in al if a[1] in ("minecraft:player", "minecraft:giant", "minecraft:zombie") and math.hypot(a[2]-c[0], a[4]-c[2]) < 17 and n >= t0 - 5]
mobs.sort()
print("t0", t0, "centre", c, "wall stands", len(stands), "moved", len(tracks), "mob adds", len(mobs))
for n, a, seq in mobs: print("  MOB add", n - t0, a[1][10:], tuple(round(v,2) for v in a[2:5]), "eid", a[0])
heads = sorted(((k, [x for x in v if x[0] >= t0 - 5]) for k, v in tracks.items() if any(math.dist(stands[k], x[1]) > 0.3 for x in v)), key=lambda kv: kv[1][0][0])
print("thrown heads", len(heads))
for eid, tr in heads[:NSHOW]:
    st = stands[eid]
    print("HEAD", eid, "station", st, "rm", rms.get(eid, 0) - t0, "nmoves", len(tr))
    prev = st
    for n, pos, kind, seq in tr:
        print("   ", n - t0, kind[:22].ljust(22), tuple(round(v, 4) for v in pos), "d", round(math.dist(st, pos), 4), "step", round(math.dist(prev, pos), 4))
        prev = pos
```

#### `bc_show4.py`: timeline printer (exploration)

```python
import pickle, sys, math, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
from bc_lib import camps, analyse
name = sys.argv[1]; NH = int(sys.argv[2]) if len(sys.argv) > 2 else 3
ev = pickle.load(open(os.path.join("bcev", name + ".pkl"), "rb"))["ev"]
for c in camps(ev):
    analyse(ev, c)
    t0 = c["t0"]
    print("CAMP t0", t0, "door", (c["door_n"] - t0) if c["door_n"] else None, "floor", c["floor"], "var", c["variant"], "handle", (c["handle_n"] - t0) if c["handle_n"] else None, "centre", c["centre"], "heads", len(c["heads"]), "linked", sum(1 for h in c["heads"] if h["mob"]))
    for h in c["heads"][:NH]:
        st = h["station"]
        print(" HEAD", h["eid"], "st", st, "prev_n", (h["prev_n"] - t0) if h["prev_n"] else None, "first", h["first_n"] - t0, "rm", (h["rm_n"] - t0) if h["rm_n"] else None, "mob", (h["mob"]["n"] - t0, h["mob"]["type"][10:], tuple(round(v, 2) for v in h["mob"]["pos"])) if h["mob"] else None)
        prev = st
        for n, pos, kind, seq in h["track"]:
            print("    ", n - t0, kind[:18].ljust(18), tuple(round(v, 4) for v in pos), "d", round(math.dist(st, pos), 4), "step", round(math.dist(prev, pos), 4))
            prev = pos
```

#### `bc_rows.py`: head rows -> heads.jsonl

```python
"""Per-head rows over all lossless camps -> heads.jsonl. Throw tick from first-packet displacement / fitted speed."""
import pickle, os, sys, json, math, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bc_lib import camps, analyse
from concurrent.futures import ProcessPoolExecutor
def watcher_maxhp(ev, c):
    wid = c.get("watcher_id")
    if wid is None: return None
    v = [e[4][3] for e in ev if e[3] == "edata" and e[4][0] == wid and e[4][3] is not None and c["t0"] - 10 <= e[1] <= c["t0"] + 2500]
    return max(v) if v else None
def work(f):
    ev = pickle.load(open(os.path.join("bcev", f), "rb"))["ev"]
    rows = []
    for ci, c in enumerate(camps(ev)):
        analyse(ev, c)
        hp = watcher_maxhp(ev, c)
        floor = {3000.0: "F7", 9000.0: "M7"}.get(hp, "other")
        t0 = c["t0"]
        for hi, h in enumerate(c["heads"]):
            tr = h["track"]
            st = h["station"]
            d = [math.dist(st, p) for (_, p, _, _) in tr]
            ns = [x[0] for x in tr]
            # moving part: rows while distance keeps growing
            v = None
            if len(tr) >= 3 and ns[-1] > ns[0]:
                # least squares d = v*(n - nt)
                m = len(tr); sx = sum(ns); sy = sum(d); sxx = sum(x * x for x in ns); sxy = sum(x * y for x, y in zip(ns, d))
                den = m * sxx - sx * sx
                if den: v = (m * sxy - sx * sy) / den; b = (sy - v * sx) / m
            throw = None
            if v and v > 0.05:
                throw = ns[0] - d[0] / v
            mob = h["mob"]
            rows.append({"rec": f[:-4], "camp": ci, "floor": floor, "hp": hp, "variant": c["variant"], "t0": t0,
                         "door": (c["door_n"] - t0) if c["door_n"] else None, "handle": (c["handle_n"] - t0) if c["handle_n"] else None,
                         "rank": hi, "eid": h["eid"], "station": st, "first": h["first_n"] - t0, "first_seq": h["first_seq"], "d0": d[0],
                         "prev": (h["prev_n"] - t0) if h["prev_n"] is not None else None,
                         "last": ns[-1] - t0, "dlast": d[-1], "nrows": len(tr), "v": v, "throw": (throw - t0) if throw is not None else None,
                         "rm": (h["rm_n"] - t0) if h["rm_n"] is not None else None,
                         "mob": (mob["n"] - t0) if mob else None, "mobtype": mob["type"] if mob else None,
                         "mobpos": mob["pos"] if mob else None, "lastpos": tr[-1][1], "centre": c["centre"],
                         "steps": sorted(set(b - a for a, b in zip(ns, ns[1:])))})
    return rows
if __name__ == "__main__":
    files = sorted(os.listdir("bcev"))
    out = open("heads.jsonl", "w")
    tot = 0
    with ProcessPoolExecutor(24) as ex:
        for rows in ex.map(work, files, chunksize=2):
            for r in rows: out.write(json.dumps(r) + "\n"); tot += 1
    out.close()
    print("rows", tot)
```

#### `bc_stats1.py`: k, F, add-first, rm-mob, first-prev (section 3)

```python
import json, collections, math, sys
rows = [json.loads(l) for l in open("heads.jsonl")]
print("rows", len(rows))
def hist(vals, lo=None, hi=None):
    c = collections.Counter(vals)
    return sorted(c.items())
# speed classes
vs = [round(r["v"], 3) for r in rows if r["v"]]
print("speed hist (rounded .01):", sorted(collections.Counter(round(v, 2) for v in vs).items())[:40])
for r in rows:
    v = r["v"]
    r["cls"] = None if not v else ("init" if 0.17 <= v <= 0.23 else "later" if 0.27 <= v <= 0.32 else "odd")
print("class counts:", collections.Counter(r["cls"] for r in rows))
for cls in ("init", "later"):
    sel = [r for r in rows if r["cls"] == cls and r["mob"] is not None and r["throw"] is not None]
    print("\n==", cls, "linked", len(sel))
    print(" v median:", sorted(r["v"] for r in sel)[len(sel)//2])
    print(" d0/v (ticks of flight in first packet):", hist([round(r["d0"] / r["v"], 1) for r in sel])[:20])
    print(" frac(throw):", hist([round(r["throw"] - math.floor(r["throw"]), 1) for r in sel]))
    print(" F = mob - round(throw):", hist([r["mob"] - round(r["throw"]) for r in sel]))
    print(" mob - first:", hist([r["mob"] - r["first"] for r in sel]))
    print(" mob - last row:", hist([r["mob"] - r["last"] for r in sel]))
    print(" rm - mob:", hist([r["rm"] - r["mob"] for r in sel if r["rm"] is not None]))
    print(" first - prev (zero rows before):", hist([(r["first"] - r["prev"]) % 3 for r in sel if r["prev"] is not None]))
```

#### `bc_stats2.py`: F x rm, F x k, rm-T, by date (section 3)

```python
import json, collections, math
rows = [json.loads(l) for l in open("heads.jsonl")]
for r in rows:
    v = r["v"]; r["cls"] = None if not v else ("init" if 0.17 <= v <= 0.23 else "later" if 0.27 <= v <= 0.32 else "odd")
for cls, FL in (("init", 80), ("later", 40)):
    sel = [r for r in rows if r["cls"] == cls and r["mob"] is not None and r["throw"] is not None and r["rm"] is not None]
    ct = collections.Counter((r["mob"] - round(r["throw"]), r["rm"] - r["mob"]) for r in sel)
    print(cls, "F x (rm-mob):", sorted(ct.items()))
    ct2 = collections.Counter((r["mob"] - round(r["throw"]), round(r["d0"] / r["v"])) for r in sel)
    print(cls, "F x k:", sorted(ct2.items()))
    ct3 = collections.Counter((r["rm"] - round(r["throw"])) for r in sel)
    print(cls, "rm - throw:", sorted(ct3.items()))
    ct4 = collections.Counter((r["last"] - round(r["throw"])) for r in sel)
    print(cls, "last row - throw:", sorted(ct4.items()))
    # by date (alpha/main) and by recording folder
    ct5 = collections.Counter((r["rec"][:10], r["mob"] - round(r["throw"])) for r in sel)
    print(cls, "date x F:", sorted(ct5.items()))
```

#### `bc_land.py`: landing geometry (3.6)

```python
import json, collections, math
rows = [json.loads(l) for l in open("heads.jsonl")]
def q(v, ps=(0.05, 0.25, 0.5, 0.75, 0.95)):
    v = sorted(v); n = len(v)
    return [round(v[min(n - 1, int(n * p))], 3) for p in ps] if v else None
for cls, lo, hi, FL in (("init", 0.17, 0.23, 80), ("later", 0.27, 0.32, 40)):
    sel = [r for r in rows if r["v"] and lo <= r["v"] <= hi and r["mob"] is not None and r["nrows"] >= 4]
    along = []; perp = []; dy = []; travel = []; hd = []; mobtype = collections.Counter()
    for r in sel:
        st = r["station"]; lp = r["lastpos"]; mp = r["mobpos"]
        dx, dyy, dz = lp[0] - st[0], lp[1] - st[1], lp[2] - st[2]
        L = math.sqrt(dx * dx + dyy * dyy + dz * dz)
        ux, uy, uz = dx / L, dyy / L, dz / L
        # mob relative to station
        mx, my, mz = mp[0] - st[0], mp[1] - st[1], mp[2] - st[2]
        a = mx * ux + my * uy + mz * uz
        along.append(a)
        # horizontal offset of mob from the predicted 3D endpoint
        ex, ey, ez = st[0] + ux * FL * r["v"], st[1] + uy * FL * r["v"], st[2] + uz * FL * r["v"]
        perp.append(math.hypot(mp[0] - ex, mp[2] - ez))
        dy.append(mp[1] - ey)
        travel.append(r["dlast"] + (r["throw"] is not None and (round(r["throw"]) + FL - r["last"]) * r["v"] or 0))
        c = r["centre"]
        hd.append(math.hypot(ex - c[0], ez - c[2]))
        mobtype[r["mobtype"]] += 1
    print(cls, len(sel), dict(mobtype))
    print("  mob along heading from station (3D):", q(along))
    print("  mob horiz offset from station+dir*v*F:", q(perp))
    print("  mob y - endpoint y:", q(dy))
    print("  endpoint horiz dist to room centre:", q(hd))
    print("  extrapolated travel at T+F:", q(travel))
```

#### `bc_class.py`: wave classification, throw schedule, handle line (3.7)

```python
import json, collections, math
rows = [json.loads(l) for l in open("heads.jsonl")]
def q(v, ps=(0, 0.05, 0.5, 0.95, 1)):
    v = sorted(v); n = len(v)
    return [round(v[min(n - 1, int(n * p))], 1) for p in ps] if v else None
for r in rows:
    v = r["v"]; r["cls"] = None if not v else ("init" if 0.17 <= v <= 0.23 else "later" if 0.27 <= v <= 0.32 else "odd")
for cls in ("init", "later"):
    sel = [r for r in rows if r["cls"] == cls and r["throw"] is not None]
    print(cls, len(sel), "throw (t0-rel) q0/5/50/95/100:", q([r["throw"] for r in sel]))
    for var in (15, 19):
        s2 = [r for r in sel if r["variant"] == var]
        print("   variant", var, len(s2), q([r["throw"] for r in s2]))
    wh = [r for r in sel if r["handle"] is not None]
    after = [r for r in wh if r["first"] >= r["handle"]]
    print("   with handle line:", len(wh), "first move at/after handle line:", len(after), "before:", len(wh) - len(after))
    if cls == "init" and after:
        print("   examples (handle, first, variant):", [(r["handle"], r["first"], r["variant"]) for r in after[:12]])
# per camp: number of initial heads, later heads
camps = collections.defaultdict(lambda: collections.Counter())
for r in rows:
    camps[(r["rec"], r["camp"], r["variant"], r["floor"])][r["cls"]] += 1
c15 = [c for k, c in camps.items() if k[2] == 15]
print("15-mob camps:", len(c15), "init counts:", sorted(collections.Counter(c["init"] for c in c15).items()), "later counts:", sorted(collections.Counter(c["later"] for c in c15).items()))
c19 = [c for k, c in camps.items() if k[2] == 19]
print("19-mob camps:", len(c19), "init counts:", sorted(collections.Counter(c["init"] for c in c19).items()), "later counts:", sorted(collections.Counter(c["later"] for c in c19).items()))
print("floors:", collections.Counter(k[3] for k in camps))
# handle line timing relative to t0 per variant
hs = collections.defaultdict(set)
for r in rows:
    if r["handle"] is not None: hs[r["variant"]].add((r["rec"], r["camp"], r["handle"]))
for var, s in hs.items(): print("handle line t0-rel, variant", var, q([x[2] for x in s]))
```

#### `bc_order.py`: packet order at spawn (3.5)

```python
"""For linked later heads in a few recordings: packet order (seq) and arrival (ns) from the last head row to the stand removal,
with every ping in between. Classifies F=40 vs F=41 cases."""
import gzip, json, os, sys, re, collections
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
ROOT = "C:/Users/jonah/Documents/SkyblockData/dungeon-recorder-data-2026-10-16/recordings"
rows = [json.loads(l) for l in open("heads.jsonl")]
want = collections.defaultdict(list)
for r in rows:
    if r["v"] and 0.27 <= r["v"] <= 0.32 and r["mob"] is not None and r["throw"] is not None and r["rm"] is not None and r["rm"] - r["mob"] in (0, 1):
        want[r["rec"]].append(r)
recs = sorted(want, key=lambda k: -len(want[k]))[: int(sys.argv[1]) if len(sys.argv) > 1 else 4]
PRE = re.compile(r'^\{"k":"in","seq":(\d+),"t":(-?\d+),"n":(-?\d+),"ms":\d+,"ns":(-?\d+),"p":"([a-z_:]+)"')
summary = collections.Counter()
shown = 0
for rec in recs:
    path = None
    for sub in ("engineerclient-recordings", "devgineerclient-recordings"):
        if os.path.isdir(os.path.join(ROOT, sub, rec)): path = os.path.join(ROOT, sub, rec)
    windows = []
    for r in want[rec]:
        t0 = r["t0"]
        windows.append((t0 + r["mob"] - 2, t0 + r["rm"] + 1, r))
    lines = collections.defaultdict(list)
    for part in sorted(x for x in os.listdir(path) if x.startswith("part") and x.endswith(".jsonl.gz")):
        with gzip.open(os.path.join(path, part), "rt", encoding="utf-8", errors="replace") as fh:
            for line in fh:
                if not line.startswith('{"k":"in"'): continue
                m = PRE.match(line)
                if not m: continue
                n = int(m.group(3))
                for i, (lo, hi, r) in enumerate(windows):
                    if lo <= n <= hi:
                        p = m.group(5)
                        i2 = line.find('"e":['); eid = None
                        if i2 >= 0: eid = line[i2+5:line.find(']', i2)]
                        pid = None
                        if p == "minecraft:ping":
                            j = line.find('"id":'); pid = line[j+5:line.find('}', j)]
                        lines[i].append((int(m.group(1)), n, int(m.group(4)), p[10:], eid, "b" in line[:200] and '"b":' in line[:250], pid))
    for i, (lo, hi, r) in enumerate(windows):
        L = sorted(lines[i])
        F = r["mob"] - round(r["throw"])
        mob_eid = None
        # find mob add and stand rm lines
        t0 = r["t0"]
        add = [x for x in L if x[3] == "add_entity" and x[1] == t0 + r["mob"] and x[4] and str(r["eid"]) not in x[4]]
        rm = [x for x in L if x[3] == "remove_entities" and x[4] and str(r["eid"]) in x[4].split(",")]
        if not add or not rm: continue
        a = add[0]; z = rm[0]
        pings = [x for x in L if x[3] == "ping" and not x[5] and a[0] < x[0] < z[0]]
        gap_ms = (z[2] - a[2]) / 1e6
        summary[(F, len(pings), "same-burst" if gap_ms < 5 else "later-burst")] += 1
        if shown < 6 and F == 40:
            shown += 1
            print("F", F, "rec", rec, "mob", r["mob"], "rm", r["rm"])
            for x in L:
                if a[0] - 40 <= x[0] <= z[0] + 3 and x[3] in ("ping", "add_entity", "remove_entities", "move_entity_pos_rot", "move_entity_pos", "player_info_update", "set_time", "bundle_delimiter"):
                    print("   ", x[0], x[1] - t0, round((x[2] - a[2]) / 1e6, 2), "ms", x[3], x[4], "B" if x[5] else "", x[6] or "")
print(sorted(summary.items()))
```

#### `bc_table.py`: per class x floor tables (3.3, 3.4)

```python
"""Lossless blood-camp tables for DATA_TIMERS.md from heads.jsonl (bc_rows.py output). All values in server ticks (recorder n)."""
import json, collections, sys
rows = [json.loads(l) for l in open("heads.jsonl", encoding="utf-8")]
def cls(r):
    if r.get("v") is None or r.get("throw") is None: return None
    return "init" if abs(r["v"] - 0.2) < 0.02 else "later" if abs(r["v"] - 0.3) < 0.02 else None
print("rows", len(rows), "classified", collections.Counter(cls(r) for r in rows))
print("camps:", len({(r['rec'], r['camp']) for r in rows}), "by floor:", collections.Counter(f for f in {(r['rec'], r['camp'], r['floor']) for r in rows} for f in [f[2]]))
for c, base in (("init", 80), ("later", 40)):
    for fl in ("F7", "M7", "all"):
        R = [r for r in rows if cls(r) == c and (fl == "all" or r.get("floor") == fl)]
        if not R: continue
        k = collections.Counter(round(r["d0"] / r["v"]) for r in R)
        lk = [r for r in R if r.get("mob") is not None]
        add = collections.Counter(r["mob"] - round(r["throw"]) for r in lk)
        addf = collections.Counter(r["mob"] - r["first"] for r in lk)
        rm = collections.Counter(r["rm"] - round(r["throw"]) for r in R if r.get("rm") is not None)
        inF = sum(v for d, v in add.items() if d in (base, base + 1))
        print("%-5s %-3s heads=%4d k(1/2/3)=%s linked=%4d add-T: %s  in{F,F+1}=%.4f | add-first: %s | rm-T top: %s" % (
            c, fl, len(R), [k[1], k[2], k[3]], len(lk), sorted(add.items(), key=lambda kv: -kv[1])[:4], inF / max(1, len(lk)),
            sorted(addf.items())[:6] if len(addf) <= 6 else sorted(addf.items(), key=lambda kv: -kv[1])[:5], sorted(rm.items(), key=lambda kv: -kv[1])[:3]))
# throw time relative to t0 per class
for c in ("init", "later"):
    T = sorted(r["throw"] for r in rows if cls(r) == c)
    print("%s throw - t0: min %.1f q05 %.1f q50 %.1f q95 %.1f max %.1f" % (c, T[0], T[int(.05 * len(T))], T[len(T) // 2], T[int(.95 * len(T))], T[-1]))
# speed estimates
for c in ("init", "later"):
    V = sorted(r["v"] for r in rows if cls(r) == c)
    print("%s v: n=%d q01 %.5f q50 %.5f q99 %.5f" % (c, len(V), V[int(.01 * len(V))], V[len(V) // 2], V[int(.99 * len(V))]))
```

#### `bc_split.py`: 40/41 predictability (3.4)

```python
"""Is the 40/41 (80/81) split of mob add - throw predictable? Cross-tabs over heads.jsonl (lossless)."""
import json, collections, sys
rows = [json.loads(l) for l in open("heads.jsonl", encoding="utf-8")]
def cls(r):
    if r.get("v") is None or r.get("throw") is None: return None
    return "init" if abs(r["v"] - 0.2) < 0.02 else "later" if abs(r["v"] - 0.3) < 0.02 else None
L = []
for r in rows:
    c = cls(r)
    if c is None or r.get("mob") is None: continue
    T = round(r["throw"]); F = r["mob"] - T; base = 80 if c == "init" else 40
    if F not in (base, base + 1): continue
    L.append((c, F - base, r, T))
print("heads with add-T in {F, F+1}:", len(L))
def tab(name, key):
    t = collections.defaultdict(collections.Counter)
    for c, x, r, T in L: t[(c, key(r, T))][x] += 1
    out = []
    for k in sorted(t, key=str):
        tot = sum(t[k].values())
        if tot >= 20: out.append("%s:%d/%d(%.2f)" % (k, t[k][1], tot, t[k][1] / tot))
    print("%-22s P(+1):" % name, " ".join(out))
tab("k = round(d0/v)", lambda r, T: round(r["d0"] / r["v"]))
tab("T mod 2", lambda r, T: (T + r["t0"]) % 2)
tab("T mod 3", lambda r, T: (T + r["t0"]) % 3)
tab("first mod 3", lambda r, T: (r["first"] + r["t0"]) % 3)
tab("mobtype", lambda r, T: r.get("mobtype"))
tab("floor", lambda r, T: r.get("floor"))
tab("variant", lambda r, T: r.get("variant"))
tab("rec date", lambda r, T: r["rec"][:10])
tab("rank<4", lambda r, T: min(r.get("rank", 0), 6))
# same-tick siblings: other heads in the same camp with the same throw tick
camp_T = collections.Counter((r["rec"], r["camp"], T) for c, x, r, T in L)
tab("heads thrown same tick", lambda r, T: camp_T[(r["rec"], r["camp"], T)])
# within a camp: is the offset constant? (camp-level consistency)
by = collections.defaultdict(list)
for c, x, r, T in L: by[(r["rec"], r["camp"])].append(x)
mixed = sum(1 for v in by.values() if len(v) >= 4 and 0 < sum(v) < len(v)); pure = sum(1 for v in by.values() if len(v) >= 4 and sum(v) in (0, len(v)))
print("camps with >=4 heads: all-same offset", pure, "mixed", mixed)
```

### Watcher move timer, lossless

#### `watcher_move.py`: Watcher zombie moves -> wmove/*.pkl

```python
"""Watcher move timer (BloodCamp MOVE_TICKS = 410) over every lossless capture.
Per camp: n of the Watcher's first chat line (t0, one of BloodCamp.openLines), the Watcher zombie (name stand 'The Watcher' id - 1;
also any zombie whose add position later carries that name), its add position, and every move packet of it (n, abs) for 2000 ticks.
Output: wmove/<rec>.pkl"""
import gzip, json, os, sys, re, pickle, time
from concurrent.futures import ProcessPoolExecutor
PRE = re.compile(r'^\{"k":"in","seq":(\d+),"t":(-?\d+),"n":(-?\d+),"ms":\d+,"ns":(-?\d+),"p":"([a-z_:]+)"')
MOVE = {"minecraft:move_entity_pos", "minecraft:move_entity_pos_rot", "minecraft:teleport_entity", "minecraft:entity_position_sync", "minecraft:move_entity_rot"}
OUT = "wmove"
def work(rec):
    name = os.path.basename(rec)
    out = os.path.join(OUT, name + ".pkl")
    if os.path.exists(out): return name, "cached"
    parts = sorted(n for n in os.listdir(rec) if n.startswith("part") and n.endswith(".jsonl.gz"))
    ev = []; zombies = {}; watch_ids = set()
    for part in parts:
        try:
            with gzip.open(os.path.join(rec, part), "rt", encoding="utf-8", errors="replace") as fh:
                for line in fh:
                    if not line.startswith('{"k":"in"'): continue
                    m = PRE.match(line)
                    if not m: continue
                    p = m.group(5); seq, n = int(m.group(1)), int(m.group(3))
                    if p in MOVE:
                        if not watch_ids: continue
                        i = line.find('"e":[')
                        if i < 0: continue
                        try: eid = int(line[i + 5:line.find(']', i)].split(",")[0])
                        except ValueError: continue
                        if eid not in watch_ids: continue
                        d = json.loads(line)
                        ev.append((seq, n, "mv", (eid, tuple(d.get("abs") or ()), p[10:])))
                    elif p == "minecraft:add_entity":
                        if '"minecraft:zombie"' not in line: continue
                        d = json.loads(line); f = d["f"]
                        zombies[f["id"]] = (f.get("x"), f.get("y"), f.get("z"), n)
                    elif p == "minecraft:set_entity_data":
                        if "The Watcher" not in line: continue
                        d = json.loads(line); f = d["f"]; sid = f.get("id")
                        for it in f.get("packedItems") or []:
                            if it[0] == 2 and isinstance(it[2], dict) and "The Watcher" in str(it[2].get("t")):
                                if sid not in watch_ids:
                                    watch_ids.add(sid); watch_ids.add(sid - 1)
                                    ev.append((seq, n, "watcher", (sid, zombies.get(sid - 1))))
                    elif p == "minecraft:system_chat":
                        if "[BOSS] The Watcher" not in line and "BLOOD DOOR" not in line: continue
                        d = json.loads(line); c = d["f"].get("content")
                        ev.append((seq, n, "chat", c.get("t") if isinstance(c, dict) else str(c)))
                    elif p in ("minecraft:respawn", "minecraft:login"):
                        watch_ids.clear(); zombies.clear()
                        ev.append((seq, n, "world", p))
        except (OSError, EOFError, ValueError):
            pass
    ev.sort(key=lambda e: e[0])
    with open(out + ".part", "wb") as fo: pickle.dump(ev, fo)
    os.replace(out + ".part", out)
    return name, len(ev)
def main():
    root, workers = sys.argv[1], int(sys.argv[2])
    os.makedirs(OUT, exist_ok=True)
    recs = []
    for sub in ("engineerclient-recordings", "devgineerclient-recordings"):
        d = os.path.join(root, "recordings", sub)
        for nm in sorted(os.listdir(d)): recs.append(os.path.join(d, nm))
    t0 = time.time(); done = 0
    with ProcessPoolExecutor(workers) as ex:
        for name, r in ex.map(work, recs, chunksize=1):
            done += 1
    print("done", done, round(time.time() - t0), "s")
if __name__ == "__main__":
    main()
```

#### `watcher_stats.py`: first displacement after the open line

```python
"""Watcher move vs the open line: dn = n(first Watcher zombie position change > 0.05 b from its first observed position) - n(open line)."""
import pickle, os, collections, math, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
OPEN = ["Congratulations, you made it through the Entrance.", "Ah, you've finally arrived.", "Ah, we meet again...",
        "So you made it this far... interesting.", "You've managed to scratch and claw your way here, eh?",
        "I'm starting to get tired of seeing you around here...", "Oh.. hello?", "Things feel a little more roomy now, eh?",
        "Ah, we meet again. As I foresaw..."]
OPEN = {"[BOSS] The Watcher: " + s for s in OPEN}
res = []; firstline_not_open = collections.Counter(); kinds = collections.Counter(); handle_rel = []
for f in sorted(os.listdir("wmove")):
    ev = pickle.load(open("wmove/" + f, "rb"))
    i = 0
    camps = []
    cur = None
    for seq, n, k, d in ev:
        if k == "world": cur = None; continue
        if k == "chat" and d.startswith("[BOSS] The Watcher:"):
            if cur is None:
                cur = {"t0": n, "line": d, "open": d in OPEN, "zid": None, "moves": [], "handle": None, "lines": []}
                camps.append(cur)
            cur["lines"].append((n, d))
            if "handle this" in d and cur["handle"] is None: cur["handle"] = n
        elif k == "watcher" and cur is not None and cur["zid"] is None:
            cur["zid"] = d[0] - 1
        elif k == "mv" and cur is not None and d[0] == cur["zid"] and d[1]:
            cur["moves"].append((n, d[1], d[2]))
    for c in camps:
        if not c["open"]: firstline_not_open[c["line"][:60]] += 1; continue
        mv = c["moves"]
        if not mv: kinds["no zombie moves"] += 1; continue
        p0 = mv[0][1]
        first = next(((n, p) for n, p, _ in mv if math.dist(p, p0) > 0.05), None)
        # also the first move after t0 that changes position at all vs previous
        if first is None: kinds["never moved"] += 1; continue
        res.append((first[0] - c["t0"], f[:30], first[1], p0, c["handle"] - c["t0"] if c["handle"] else None, mv[0][0] - c["t0"]))
        kinds["measured"] += 1
print(dict(kinds), "first line not an open line:", dict(firstline_not_open))
d = sorted(r[0] for r in res)
print("dn = first Watcher move - open line, server ticks: n=%d" % len(d), collections.Counter(d).most_common(12))
print("q05/q50/q95:", d[int(0.05 * len(d))], d[len(d) // 2], d[int(0.95 * len(d))], "min/max", d[0], d[-1])
print("first observed zombie packet relative to open line (n):", collections.Counter(r[5] for r in res).most_common(6))
for r in res[:5]: print(r)
```

#### `watcher_traj.py`: trajectory printer

```python
import pickle, os, math, sys
OPEN_PREFIX = "[BOSS] The Watcher:"
shown = 0
for f in sorted(os.listdir("wmove")):
    ev = pickle.load(open("wmove/" + f, "rb"))
    t0 = None; zid = None; pts = []
    for seq, n, k, d in ev:
        if k == "world":
            if pts: break
            t0 = None; zid = None
        elif k == "chat" and d.startswith(OPEN_PREFIX) and t0 is None: t0 = n
        elif k == "watcher" and t0 is not None and zid is None: zid = d[0] - 1
        elif k == "mv" and zid is not None and d[0] == zid and d[1]: pts.append((n - t0, d[1]))
    if len(pts) < 50 or pts[0][0] > 60: continue
    out = []; last = None
    for dn, p in pts:
        if last is None or math.dist(p, last) > 1.0:
            out.append((dn, tuple(round(v, 1) for v in p))); last = p
    print(f[:32], "packets", len(pts), "first", pts[0][0], "->", out[:16])
    shown += 1
    if shown >= 6: break
```

#### `watcher_starts.py`: move starts after >=20 still ticks (3.9)

```python
"""Times (server ticks after the Watcher's first line) at which the Watcher zombie starts moving after >= 20 ticks still."""
import pickle, os, math, collections, sys
EX = collections.Counter(); H = collections.Counter(); camps = 0; firsts = collections.Counter(); seen_from = collections.Counter()
for f in sorted(os.listdir("wmove")):
    ev = pickle.load(open("wmove/" + f, "rb"))
    t0 = None; zid = None; pts = []
    def flush():
        global camps
        if not pts or pts[0][0] > 60: return
        camps += 1
        seen_from[pts[0][0] // 10 * 10] += 1
        still_since = pts[0][0]; last = pts[0][1]; first = True
        for dn, p in pts[1:]:
            if math.dist(p, last) > 0.05:
                if dn - still_since >= 20:
                    H[dn // 10 * 10] += 1; EX[dn] += 1
                    if first: firsts[dn // 10 * 10] += 1; first = False
                still_since = dn
            else:
                pass
            last = p
    for seq, n, k, d in ev:
        if k == "world":
            flush(); t0 = None; zid = None; pts = []
        elif k == "chat" and d.startswith("[BOSS] The Watcher:") and t0 is None: t0 = n
        elif k == "watcher" and t0 is not None and zid is None: zid = d[0] - 1
        elif k == "mv" and zid is not None and d[0] == zid and d[1]: pts.append((n - t0, d[1]))
    flush()
print("camps with Watcher packets from <= t0+60:", camps)
print("move starts after >=20 still ticks, by 10-tick bin (top 15):", sorted(H.items(), key=lambda kv: -kv[1])[:15])
print("FIRST such start per camp, by 10-tick bin (top 12):", sorted(firsts.items(), key=lambda kv: -kv[1])[:12])
print("exact starts in 380..520:", sorted((k, v) for k, v in EX.items() if 380 <= k <= 520))
```

#### `watcher_418.py`: 418/478 split by camp

```python
import pickle, os, math, collections
rows = []
for f in sorted(os.listdir("wmove")):
    ev = pickle.load(open("wmove/" + f, "rb"))
    t0 = None; zid = None; pts = []; line = None; handle = None; lines = []
    def flush():
        if not pts or pts[0][0] > 60: return
        still = pts[0][0]; last = pts[0][1]; starts = []
        for dn, p in pts[1:]:
            if math.dist(p, last) > 0.05:
                if dn - still >= 20: starts.append(dn)
                still = dn
            last = p
        tag = "418" if 418 in starts else "478" if 478 in starts else "-"
        rows.append((tag, line[20:50], handle, len(lines), f.split("_")[2], [s for s in starts if 300 < s < 700][:4]))
    for seq, n, k, d in ev:
        if k == "world":
            flush(); t0 = None; zid = None; pts = []; line = None; handle = None; lines = []
        elif k == "chat" and d.startswith("[BOSS] The Watcher:"):
            if t0 is None: t0 = n; line = d
            lines.append((n - t0, d))
            if "handle this" in d and handle is None: handle = n - t0
        elif k == "watcher" and t0 is not None and zid is None: zid = d[0] - 1
        elif k == "mv" and zid is not None and d[0] == zid and d[1]: pts.append((n - t0, d[1]))
    flush()
c = collections.Counter((r[0], r[1]) for r in rows)
for k, v in sorted(c.items()): print(v, k)
print("handle-line offset by tag:", {t: sorted(r[2] for r in rows if r[0] == t and r[2] is not None) for t in ("418", "478", "-")})
```

### Relics, lossless

#### `relic_show.py`: relic timeline printer

```python
import pickle, os, sys, collections
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
recs = sys.argv[1:]
for rec in recs:
    ev = pickle.load(open("bcev/" + rec + ".pkl", "rb"))["ev"]
    rel = [e for e in ev if e[3] == "eq" and e[4][2]]
    first_rel = rel[0]
    lo = first_rel[1] - 400; hi = first_rel[1] + 60
    adds = {}
    for e in ev:
        if e[3] == "add": adds.setdefault(e[4][0], []).append(e)
    print("==", rec, "first relic eq n", first_rel[1])
    for e in ev:
        if not (lo <= e[1] <= hi): continue
        if e[3] == "chat" and ("Necron" in e[4] or "Wither King" in e[4] or "Relic" in e[4] or "[BOSS]" in e[4]):
            print("  CHAT", e[1] - first_rel[1], e[4][:90])
        elif e[3] == "snd" and e[4][0].endswith("wither.hurt") and e[4][4] == 15.0 and e[4][5] == 1.0:
            print("  SND", e[1] - first_rel[1], e[4][0], (e[4][1] / 8, e[4][2] / 8, e[4][3] / 8), e[4][4], e[4][5], "seq", e[0])
        elif e[3] == "eq" and e[4][2]:
            a = [x for x in adds.get(e[4][0], []) if x[0] < e[0]]
            a = a[-1] if a else None
            print("  RELIC", e[1] - first_rel[1], "eid", e[4][0], e[4][2], "add", (a[1] - first_rel[1], a[4][1][10:], a[4][2:5]) if a else None)
```

#### `relic_meas.py`: S, relic add/equipment/placed timing (4.1)

```python
import pickle, os, sys, collections
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
CAUL = [(49, 44), (51, 42), (54, 41), (57, 42), (59, 44)]
rows = []
for f in sorted(os.listdir("bcev")):
    ev = pickle.load(open("bcev/" + f, "rb"))["ev"]
    rel = [e for e in ev if e[3] == "eq" and e[4][2] and e[4][2][0] == "HEAD"]
    if not rel: continue
    adds = {}
    for e in ev:
        if e[3] == "add": adds.setdefault(e[4][0], []).append(e)
    # group P5 episodes by first relic eq
    first = rel[0]
    snds = [e for e in ev if e[3] == "snd" and e[4][0].endswith("wither.hurt") and e[4][4] == 15.0 and e[4][5] == 1.0 and e[4][2] / 8 <= 100 and first[1] - 200 <= e[1] <= first[1] + 5]
    S = snds[0] if snds else None
    spawn_stands = []
    for e in rel:
        eid = e[4][0]
        a = [x for x in adds.get(eid, []) if x[0] < e[0]]
        a = a[-1] if a else None
        if a is None: continue
        x, y, z = a[4][2], a[4][3], a[4][4]
        near_caul = min(((x - cx) ** 2 + (z - cz) ** 2) ** 0.5 for cx, cz in CAUL) < 2.5
        spawn_stands.append((a[1], e[1], e[4][2][1], (x, y, z), near_caul, a[0], e[0]))
    fresh = [s for s in spawn_stands if not s[4]]
    gaps = [b[1] - a[1] for a, b in zip(snds, snds[1:])]
    print(f[:-4], "S n", S[1] if S else None, "nsounds", len(snds), "sound gaps", collections.Counter(gaps).most_common(4))
    for s in sorted(fresh)[:6]:
        print("   relic", s[2], "add n-S", s[0] - S[1], "eq n-S", s[1] - S[1], "pos", s[3])
    placed = sorted(s for s in spawn_stands if s[4])
    for s in placed[:5]:
        print("   placed", s[2], "add n-S", s[0] - S[1])
```

#### `relic_chat.py`: relic chat rhythm

```python
import pickle, os, sys, collections
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
for f in sorted(os.listdir("bcev")):
    ev = pickle.load(open("bcev/" + f, "rb"))["ev"]
    rel = [e for e in ev if e[3] == "eq" and e[4][2] and e[4][2][0] == "HEAD"]
    if not rel: continue
    first = rel[0]
    snds = [e for e in ev if e[3] == "snd" and e[4][0].endswith("wither.hurt") and e[4][4] == 15.0 and e[4][5] == 1.0 and e[4][2] / 8 <= 100 and first[1] - 200 <= e[1] <= first[1] + 5]
    S = snds[0][1]
    lines = [(e[1] - S, e[4][:70]) for e in ev if e[3] == "chat" and S - 700 <= e[1] <= S + 400 and ("[BOSS]" in e[4])]
    print(f[:-4], [(d, t.replace("[BOSS] ", "")[:46]) for d, t in lines])
```

#### `relic_ent.py`: relic stand entities near S

```python
import pickle, os, sys, collections
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
for f in sorted(os.listdir("bcev")):
    ev = pickle.load(open("bcev/" + f, "rb"))["ev"]
    rel = [e for e in ev if e[3] == "eq" and e[4][2] and e[4][2][0] == "HEAD"]
    if not rel: continue
    first = rel[0]
    snds = [e for e in ev if e[3] == "snd" and e[4][0].endswith("wither.hurt") and e[4][4] == 15.0 and e[4][5] == 1.0 and e[4][2] / 8 <= 100 and first[1] - 200 <= e[1] <= first[1] + 5]
    S = snds[0][1]
    types = {}
    for e in ev:
        if e[3] == "add": types[e[4][0]] = e[4][1]
    out = []
    for e in ev:
        if not (S - 120 <= e[1] <= S + 65): continue
        if e[3] == "add" and e[4][1] in ("minecraft:wither", "minecraft:wither_skeleton", "minecraft:giant") :
            out.append((e[1] - S, "add", e[4][1][10:], tuple(round(v, 1) for v in e[4][2:5])))
        if e[3] == "rm":
            ws = [types.get(i) for i in e[4] if types.get(i) in ("minecraft:wither",)]
            if ws: out.append((e[1] - S, "rm", ws))
        if e[3] == "edata" and False: pass
        if e[3] == "snd" and e[4][0].endswith(("wither.death", "wither.spawn", "generic.explode", "wither.break_block")) and e[4][4] >= 1:
            out.append((e[1] - S, "snd", e[4][0][17:], e[4][4], round(e[4][5], 2), (e[4][1] / 8, e[4][2] / 8, e[4][3] / 8)))
    print(f[:-4], out[:30])
```

### Cadences, lossless

#### `cad_all.py`: one pass per capture -> cad/*.pkl

```python
"""Task 3 cadences over every lossless capture (one pass each). Output: cad/<rec>.pkl with aggregated counters.
Phases from in-stream chat: other / clear (Mort's first line) / blood (Watcher lines until proven) / boss P1..P5 (F7/M7 lines) / boss (other floors)."""
import gzip, json, os, sys, re, pickle, time, collections
from concurrent.futures import ProcessPoolExecutor
PRE = re.compile(r'^\{"k":"in","seq":(\d+),"t":(-?\d+),"n":(-?\d+),"ms":\d+,"ns":(-?\d+),"p":"([a-z_:]+)","ph":"(\w+)"')
APPL = re.compile(r'^\{"k":"applied","seq":\d+,"t":(-?\d+),"n":(-?\d+),"ms":\d+,"ns":(-?\d+),"on":"game","seqs":\[(.*?)\](,"dur"|\})')
TICKL = re.compile(r'^\{"k":"tick","seq":\d+,"t":(-?\d+).*?"frames":(\d+),"fps":(\d+)')
MOVE_POS = {"minecraft:move_entity_pos", "minecraft:move_entity_pos_rot", "minecraft:move_entity_rot", "minecraft:teleport_entity", "minecraft:entity_position_sync"}
RATE_TYPES = ["minecraft:player_info_update", "minecraft:player_info_remove", "minecraft:set_score", "minecraft:reset_score", "minecraft:set_objective",
              "minecraft:set_display_objective", "minecraft:set_player_team", "minecraft:tab_list", "minecraft:boss_event", "minecraft:set_time",
              "minecraft:block_update", "minecraft:section_blocks_update", "minecraft:system_chat", "minecraft:sound", "minecraft:level_particles",
              "minecraft:set_entity_data", "minecraft:set_equipment", "minecraft:add_entity", "minecraft:remove_entities", "minecraft:keep_alive",
              "minecraft:pong_response", "minecraft:ping", "minecraft:rotate_head", "minecraft:set_entity_motion", "minecraft:update_attributes",
              "minecraft:level_chunk_with_light", "minecraft:light_update", "minecraft:entity_event", "minecraft:animate", "minecraft:take_item_entity"] + sorted(MOVE_POS)
MAXGAP = 10
PH_LINES = [
    ("Here, I found this map when I first entered the dungeon.", "clear"),
    ("[BOSS] The Watcher:", "blood"),
    ("[BOSS] Maxor: WELL! WELL! WELL! LOOK WHO'S HERE!", "P1"),
    ("[BOSS] Storm: Pathetic Maxor, just like expected.", "P2"),
    ("[BOSS] Goldor: Who dares trespass into my domain?", "P3"),
    ("[BOSS] Necron: You went further than any human before, congratulations.", "P4"),
    ("[BOSS] Necron: Finally, I heard so much about you. The Eye likes you very much.", "P4"),
    ("[BOSS] Necron: All this, for nothing...", "P5"),
]
def phase_after(cur, txt):
    if "> EXTRA STATS <" in txt or "EXTRA STATS" in txt: return "other"
    for key, ph in PH_LINES:
        if txt.startswith(key) or (key.startswith("Here,") and key in txt):
            if ph == "blood":
                return "blood" if cur in ("clear", "blood") else cur
            return ph
    if txt.startswith("[BOSS] ") and cur in ("clear", "blood"):
        if "Watcher" not in txt: return "boss"
    if "You have proven yourself" in txt and cur == "blood": return "clear"
    if txt.startswith("[NPC] Mort:") and cur == "other": return "clear"
    return cur
def work(rec):
    name = os.path.basename(rec)
    out = os.path.join("cad", name + ".pkl")
    if os.path.exists(out): return name
    parts = sorted(x for x in os.listdir(rec) if x.startswith("part") and x.endswith(".jsonl.gz"))
    R = {"name": name}
    phase = "other"
    rate = collections.defaultdict(collections.Counter)    # phase -> type -> count
    ticks_in_phase = collections.Counter()                 # phase -> server ticks (distinct n)
    blk_per_tick = collections.defaultdict(collections.Counter)  # phase -> changes-per-tick -> count (only ticks with changes)
    blkpk_per_tick = collections.defaultdict(collections.Counter)
    cur_tick = None; cur_blk = 0; cur_blkpk = 0
    last_n = None
    # pings
    ping_ids = []      # (seq, n, id, bundled, ns)
    settime = []       # (seq, n, gameTime, ns)
    prev_ns_nonasync = None; prev_p = None
    gap_before = collections.Counter(); gap_after = collections.Counter()
    pending_after = None
    ASYNC = ("minecraft:pong_response", "minecraft:keep_alive")
    top_ping_seqs = set()
    drains = []        # (t, seqs-list-string)
    fps = collections.Counter(); frames_per_tick = collections.Counter()
    types = {}
    last_pos = {}; last_head = {}
    posh = collections.defaultdict(lambda: [0] * MAXGAP); headh = collections.defaultdict(lambda: [0] * MAXGAP)
    inversions = 0; last_seq = -1
    for part in parts:
        try:
            fh = gzip.open(os.path.join(rec, part), "rt", encoding="utf-8", errors="replace")
            for line in fh:
                if line.startswith('{"k":"in"'):
                    m = PRE.match(line)
                    if not m: continue
                    seq, t, n, ns, p, ph = int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4)), m.group(5), m.group(6)
                    if seq < last_seq: inversions += 1
                    last_seq = seq
                    if ph != "play": continue
                    tail = line[m.end():m.end() + 40]
                    bundled = tail.startswith(',"b":')
                    if n != cur_tick:
                        if cur_tick is not None:
                            ticks_in_phase[phase] += 1
                            blk_per_tick[phase][min(cur_blk, 5000)] += 1
                            blkpk_per_tick[phase][min(cur_blkpk, 500)] += 1
                        cur_tick = n; cur_blk = 0; cur_blkpk = 0
                    rate[phase][p] += 1
                    if p == "minecraft:ping":
                        j = line.find('"id":', m.end()); pid = int(line[j + 5:line.find('}', j)])
                        ping_ids.append((seq, n, pid, bundled, ns))
                        if not bundled:
                            top_ping_seqs.add(seq)
                            gap_before[min(int((ns - prev_ns_nonasync) / 1e5), 600) if prev_ns_nonasync is not None else -1] += 1
                            pending_after = ns
                    elif p in ASYNC:
                        continue
                    else:
                        if pending_after is not None:
                            gap_after[min(int((ns - pending_after) / 1e5), 600)] += 1
                            pending_after = None
                    if p not in ASYNC: prev_ns_nonasync = ns
                    if p == "minecraft:set_time":
                        d = json.loads(line); settime.append((seq, n, d["f"].get("gameTime"), ns))
                    elif p == "minecraft:block_update":
                        cur_blk += 1; cur_blkpk += 1
                    elif p == "minecraft:section_blocks_update":
                        d = json.loads(line); cur_blk += len(d["f"].get("changes") or []); cur_blkpk += 1
                    elif p == "minecraft:system_chat":
                        d = json.loads(line); c = d["f"].get("content")
                        txt = c.get("t") if isinstance(c, dict) else str(c)
                        if txt: phase = phase_after(phase, txt)
                    elif p == "minecraft:add_entity":
                        d = json.loads(line); f = d["f"]
                        types[f.get("id")] = f.get("type"); last_pos.pop(f.get("id"), None); last_head.pop(f.get("id"), None)
                    elif p in ("minecraft:login", "minecraft:respawn"):
                        types.clear(); last_pos.clear(); last_head.clear(); phase = "other"
                    elif p in MOVE_POS or p == "minecraft:rotate_head":
                        i = line.find('"e":[', m.end())
                        if i < 0: continue
                        try: eid = int(line[i + 5:line.find(']', i)].split(",")[0])
                        except ValueError: continue
                        ty = types.get(eid)
                        if ty is None: continue
                        lm = last_head if p == "minecraft:rotate_head" else last_pos
                        hh = headh if p == "minecraft:rotate_head" else posh
                        prev = lm.get(eid); lm[eid] = n
                        if prev is not None and n > prev and n - prev <= MAXGAP: hh[ty][n - prev - 1] += 1
                elif line.startswith('{"k":"applied"'):
                    m = APPL.match(line)
                    if m: drains.append((int(m.group(1)), m.group(4)))
                elif line.startswith('{"k":"tick"'):
                    m = TICKL.match(line)
                    if m:
                        frames_per_tick[min(int(m.group(2)), 50)] += 1
                        fps[min(int(m.group(3)) // 10 * 10, 1000)] += 1
            fh.close()
        except (OSError, EOFError, ValueError) as e:
            R["err"] = str(e)
    # pings per drain
    ppd = collections.Counter(); drains_per_t = collections.Counter(); pings_per_t = collections.Counter()
    for t, s in drains:
        k = 0
        for tok in re.finditer(r'\[(\d+),(\d+)\]|(\d+)', s):
            if tok.group(3): 
                if int(tok.group(3)) in top_ping_seqs: k += 1
            else:
                a, b = int(tok.group(1)), int(tok.group(2))
                if b - a < 5000:
                    for x in range(a, b + 1):
                        if x in top_ping_seqs: k += 1
        ppd[min(k, 20)] += 1
        pings_per_t[t] += k
    R.update({"rate": {k: dict(v) for k, v in rate.items()}, "ticks": dict(ticks_in_phase),
              "blk": {k: dict(v) for k, v in blk_per_tick.items()}, "blkpk": {k: dict(v) for k, v in blkpk_per_tick.items()},
              "pings": ping_ids, "settime": settime, "gap_before": dict(gap_before), "gap_after": dict(gap_after),
              "ppd": dict(ppd), "ppt": dict(collections.Counter(min(v, 20) for v in pings_per_t.values())), "fps": dict(fps), "fpt": dict(frames_per_tick),
              "posh": dict(posh), "headh": dict(headh), "inv": inversions, "ndrains": len(drains)})
    with open(out + ".part", "wb") as fo: pickle.dump(R, fo)
    os.replace(out + ".part", out)
    return name
if __name__ == "__main__":
    root, workers = sys.argv[1], int(sys.argv[2])
    os.makedirs("cad", exist_ok=True)
    recs = []
    for sub in ("engineerclient-recordings", "devgineerclient-recordings"):
        d = os.path.join(root, "recordings", sub)
        for nm in sorted(os.listdir(d)): recs.append(os.path.join(d, nm))
    if len(sys.argv) > 3: recs = recs[: int(sys.argv[3])]
    t0 = time.time(); done = 0
    with ProcessPoolExecutor(workers) as ex:
        for nm in ex.map(work, recs, chunksize=1):
            done += 1
            if done % 100 == 0: print(done, len(recs), round(time.time() - t0), "s", flush=True)
    print("done", done, round(time.time() - t0), "s")
```

#### `cad_ping.py`: ping counts, burst position, ticks per drain/client tick, FPS

```python
"""Ping cadence: top-level pings vs set_time gameTime; id sequence; arrival position; pings per game-thread drain."""
import pickle, os, collections, sys
def q(c, ps=(0.5, 0.9, 0.99)):
    tot = sum(c.values()); out = []; acc = 0; it = sorted(c.items()); i = 0
    for p in ps:
        while acc < p * tot and i < len(it): acc += it[i][1]; i += 1
        out.append(it[i - 1][0] if i else None)
    return out
diff = collections.Counter(); gdelta = collections.Counter(); spans = 0
idd = collections.Counter(); nonseq = 0; top = 0; bundled = 0; recs = 0; nonseq_examples = []
gb = collections.Counter(); ga = collections.Counter(); ppd = collections.Counter(); ppt = collections.Counter(); fps = collections.Counter(); fpt = collections.Counter()
nonseq_by_ctx = collections.Counter()
ticks_total = 0
for f in sorted(os.listdir("cad")):
    R = pickle.load(open("cad/" + f, "rb")); recs += 1
    pings = R["pings"]; st = R["settime"]
    tops = [(s, n, i, ns) for (s, n, i, b, ns) in pings if not b]
    allp = sorted(pings)
    top += len(tops); bundled += sum(1 for p in pings if p[3])
    # id continuity over all pings (top + bundled share one decreasing counter)
    prev = None
    for (s, n, i, b, ns) in allp:
        if prev is not None and not b:
            d = i - prev
            if d != -1:
                nonseq += 1
                nonseq_by_ctx["big" if abs(d) > 50 else "small"] += 1
                if len(nonseq_examples) < 8: nonseq_examples.append((f[:30], prev, i))
            idd[d if abs(d) <= 3 else ("+big" if d > 0 else "-big")] += 1
        prev = i
    # set_time spans: count top-level pings strictly after the earlier set_time seq and up to (incl.) the later
    ts = [s for s, _, _, _ in tops]
    import bisect
    for (s1, n1, g1, _), (s2, n2, g2, _) in zip(st, st[1:]):
        if g1 is None or g2 is None: continue
        dg = g2 - g1
        gdelta[dg if dg <= 60 else ">60"] += 1
        if dg <= 0 or dg > 400: continue
        k = bisect.bisect_left(ts, s2) - bisect.bisect_left(ts, s1)
        diff[k - dg] += 1; spans += 1
    for d, c in R["gap_before"].items(): gb[d] += c
    for d, c in R["gap_after"].items(): ga[d] += c
    for d, c in R["ppd"].items(): ppd[d] += c
    for d, c in R["ppt"].items(): ppt[d] += c
    for d, c in R["fps"].items(): fps[d] += c
    for d, c in R["fpt"].items(): fpt[d] += c
    ticks_total += sum(R["ticks"].values())
print("recordings", recs, "top-level pings", top, "bundled pings", bundled, "server ticks (distinct n)", ticks_total)
print("set_time gameTime deltas:", sorted(gdelta.items(), key=lambda kv: -kv[1])[:8])
print("set_time spans", spans, "top-level pings minus gameTime delta:", sorted(diff.items(), key=lambda kv: -kv[1])[:12])
print("ping id step (top-level vs previous ping of any kind):", sorted(idd.items(), key=lambda kv: -kv[1])[:10])
print("non -1 steps:", nonseq, dict(nonseq_by_ctx), nonseq_examples)
tb = sum(gb.values())
print("gap BEFORE top-level ping (0.1ms bins) q50/q90/q99:", q(gb), " share <0.5ms:", round(sum(c for d, c in gb.items() if 0 <= d < 5) / tb, 3), " share >=10ms:", round(sum(c for d, c in gb.items() if d >= 100) / tb, 3))
ta = sum(ga.values())
print("gap AFTER  top-level ping (0.1ms bins) q50/q90/q99:", q(ga), " share <0.5ms:", round(sum(c for d, c in ga.items() if 0 <= d < 5) / ta, 3), " share >=10ms:", round(sum(c for d, c in ga.items() if d >= 100) / ta, 3))
tot = sum(ppd.values())
print("top-level pings per game-thread drain:", {k: round(v / tot, 4) for k, v in sorted(ppd.items())}, "drains", tot)
tot = sum(ppt.values())
print("top-level pings per client tick (sum of drains in that tick):", {k: round(v / tot, 4) for k, v in sorted(ppt.items())}, "ticks", tot)
tot = sum(fpt.values())
print("frames per client tick:", {k: round(v / tot, 4) for k, v in sorted(fpt.items()) if v / tot > 0.002})
tot = sum(fps.values())
print("fps (tick lines) q50/q90:", q(fps, (0.1, 0.5, 0.9)))
```

#### `cad_ping2.py`: ping inter-arrival, big ids, lag spans

```python
import pickle, os, collections, bisect
ia = collections.Counter(); bigpos = collections.Counter(); runs = collections.Counter(); lagspans = collections.Counter()
lag_diff = collections.Counter()
for f in sorted(os.listdir("cad")):
    R = pickle.load(open("cad/" + f, "rb"))
    allp = sorted(R["pings"])
    tops = [p for p in allp if not p[3]]
    for a, b in zip(tops, tops[1:]):
        ms = (b[4] - a[4]) / 1e6
        ia[min(int(ms), 300)] += 1
    # big jumps: distance (in top-level pings) from the previous big jump cluster / file start
    prev = None; idx = 0
    for i, p in enumerate(allp):
        if p[3]: prev = p[2]; continue
        if prev is not None and abs(p[2] - prev) > 50:
            bigpos[min(i, 5000) // 500 * 500] += 1
        prev = p[2]
    # set_time spans with wall time >= 1.5 s (lag) : ping count vs gameTime
    st = R["settime"]; ts = [p[0] for p in tops]
    for (s1, n1, g1, ns1), (s2, n2, g2, ns2) in zip(st, st[1:]):
        if g1 is None or g2 is None or g2 - g1 != 20: continue
        wall = (ns2 - ns1) / 1e9
        k = bisect.bisect_left(ts, s2) - bisect.bisect_left(ts, s1)
        b = "<=1.1s" if wall <= 1.1 else "1.1-1.5s" if wall <= 1.5 else "1.5-3s" if wall <= 3 else ">3s"
        lagspans[b] += 1; lag_diff[(b, k - 20)] += 1
tot = sum(ia.values())
cum = 0
print("top-level ping inter-arrival (ms): share by bin")
for lo, hi in ((0, 1), (1, 2), (2, 5), (5, 10), (10, 20), (20, 30), (30, 40), (40, 45), (45, 55), (55, 60), (60, 80), (80, 100), (100, 150), (150, 301)):
    s = sum(c for d, c in ia.items() if lo <= d < hi)
    print("  [%d,%d) ms: %.4f" % (lo, hi, s / tot))
print("total", tot)
print("big-id pings by index-in-recording bucket:", sorted(bigpos.items())[:12])
print("set_time 20-tick spans by wall time:", dict(lagspans))
for b in ("<=1.1s", "1.1-1.5s", "1.5-3s", ">3s"):
    c = {k[1]: v for k, v in lag_diff.items() if k[0] == b}
    t = sum(c.values())
    print("  ", b, "pings-20:", sorted(((k, round(v / t, 4)) for k, v in c.items()), key=lambda kv: -kv[1])[:6])
```

#### `cad_ping3.py`: big-id pings vs game time

```python
import pickle, os, collections, bisect
with_all = collections.Counter(); without_big = collections.Counter(); nspans = 0
grp_sizes = collections.Counter(); zero_id = 0
for f in sorted(os.listdir("cad")):
    R = pickle.load(open("cad/" + f, "rb"))
    allp = sorted(R["pings"])
    big = set(); prev = None; run = 0
    for p in allp:
        if p[3]: prev = p[2]; continue
        if p[2] == 0: zero_id += 1
        if prev is not None and abs(p[2] - prev) > 50:
            big.add(p[0]); run += 1
        else:
            if run: grp_sizes[run] += 1
            run = 0
        prev = p[2]
    tops = [p[0] for p in allp if not p[3]]
    st = R["settime"]
    for (s1, n1, g1, ns1), (s2, n2, g2, ns2) in zip(st, st[1:]):
        if g1 is None or g2 is None or g2 - g1 != 20: continue
        i1, i2 = bisect.bisect_left(tops, s1), bisect.bisect_left(tops, s2)
        seg = tops[i1:i2]
        nb = sum(1 for s in seg if s in big)
        if nb == 0: continue
        nspans += 1
        with_all[len(seg) - 20] += 1
        without_big[len(seg) - nb - 20] += 1
print("spans containing big-id pings:", nspans)
print(" count all top-level pings - 20:", sorted(with_all.items(), key=lambda kv: -kv[1])[:8])
print(" excluding big-id pings - 20:  ", sorted(without_big.items(), key=lambda kv: -kv[1])[:8])
print("big-id run lengths:", sorted(grp_sizes.items())[:10], "zero-id top-level pings:", zero_id)
```

#### `cad_ping4.py`: tick count vs game time (7.1)

```python
"""Compare tick-counting rules against set_time gameTime (20-tick spans).
A: every top-level ping with id != 0 (ServerUtils.onPacket and the recorder's n).
B: A, minus pings whose id does not continue the decreasing id sequence: accept iff lastAccepted-W <= id < lastAccepted
   (lastAccepted = last accepted top-level id; bundled pings ignored); resync after 3 consecutive rejections."""
import pickle, os, collections, bisect, sys
W = int(sys.argv[1]) if len(sys.argv) > 1 else 8
res = {"A": collections.Counter(), "B": collections.Counter()}
rejected = 0; resyncs = 0; total = 0
rej_ctx = collections.Counter()
for f in sorted(os.listdir("cad")):
    R = pickle.load(open("cad/" + f, "rb"))
    allp = sorted(R["pings"])
    tops = [p for p in allp if not p[3] and p[2] != 0]
    acc = []
    last = None; rej_run = []
    for p in tops:
        total += 1
        if last is None or last - W <= p[2] < last:
            acc.append(p[0]); last = p[2]; rej_run = []
        else:
            rej_run.append(p)
            rejected += 1
            if len(rej_run) >= 3:   # resync on a new consistent run
                r = rej_run
                if r[-1][2] == r[-2][2] - 1 == r[-3][2] - 2:
                    resyncs += 1; rejected -= 3
                    acc.extend(x[0] for x in r[-3:]); last = r[-1][2]; rej_run = []
    acc.sort()
    A = [p[0] for p in tops]
    st = R["settime"]
    for (s1, n1, g1, ns1), (s2, n2, g2, ns2) in zip(st, st[1:]):
        if g1 is None or g2 is None or g2 - g1 != 20: continue
        res["A"][bisect.bisect_left(A, s2) - bisect.bisect_left(A, s1) - 20] += 1
        res["B"][bisect.bisect_left(acc, s2) - bisect.bisect_left(acc, s1) - 20] += 1
for k, c in res.items():
    t = sum(c.values())
    print(k, "spans", t, [(d, v, round(v / t, 5)) for d, v in sorted(c.items(), key=lambda kv: -kv[1])[:8]], "|err|>=2:", round(sum(v for d, v in c.items() if abs(d) >= 2) / t, 5))
print("W", W, "top-level pings", total, "rejected", rejected, "resyncs", resyncs)
```

#### `cad_ping5.py`: 19-ping spans

```python
import pickle, os, collections, bisect
shown = 0; kinds = collections.Counter(); phase_of = collections.Counter()
for f in sorted(os.listdir("cad")):
    R = pickle.load(open("cad/" + f, "rb"))
    allp = sorted(R["pings"])
    tops = [p for p in allp if not p[3] and p[2] != 0]
    A = [p[0] for p in tops]
    st = R["settime"]
    for (s1, n1, g1, ns1), (s2, n2, g2, ns2) in zip(st, st[1:]):
        if g1 is None or g2 is None or g2 - g1 != 20: continue
        i1, i2 = bisect.bisect_left(A, s1), bisect.bisect_left(A, s2)
        if i2 - i1 - 20 != -1: continue
        seg = [p for p in allp if s1 <= p[0] <= s2]
        steps = collections.Counter()
        prev = None
        for p in seg:
            if prev is not None: steps[p[2] - prev] += 1
            prev = p[2]
        key = tuple(sorted(k for k in steps if k != -1))
        kinds[key] += 1
        wall = (ns2 - ns1) / 1e6
        if shown < 4:
            shown += 1
            print(f[:30], "wall ms", round(wall), "steps", dict(steps), "ids", [(p[2], "B" if p[3] else "", round((p[4] - ns1) / 1e6)) for p in seg][:26])
print(kinds.most_common(10))
```

#### `cad_ping6.py`: big-id jumps vs world starts

```python
import pickle, os, collections, bisect
near = 0; far = 0; far_examples = []; tot = 0
for f in sorted(os.listdir("cad")):
    R = pickle.load(open("cad/" + f, "rb"))
    allp = sorted(R["pings"])
    st = R["settime"]
    # world-change markers: set_time where gameTime decreases or jumps by > 400
    marks = [st[0][0]] if st else []
    for a, b in zip(st, st[1:]):
        if a[2] is not None and b[2] is not None and (b[2] < a[2] or b[2] - a[2] > 400): marks.append(b[0])
    tops = [p for p in allp if not p[3]]
    tseq = [p[0] for p in tops]
    mi = [bisect.bisect_left(tseq, m) for m in marks]
    prev = None
    for i, p in enumerate(allp):
        if prev is not None and not p[3] and p[2] != 0 and prev != 0 and abs(p[2] - prev) > 50:
            tot += 1
            ti = bisect.bisect_left(tseq, p[0])
            if any(0 <= ti - m <= 200 for m in mi) or ti < 200: near += 1
            else:
                far += 1
                if len(far_examples) < 6: far_examples.append((f[:30], prev, p[2], p[1]))
        prev = p[2]
print("non-zero big-id jumps:", tot, "within 200 ticks of a world start:", near, "elsewhere:", far, far_examples)
```

#### `cad_ping7.py`: ping id continuity (7.1)

```python
"""Ping id continuity, sorted by seq: step between consecutive pings (any kind) and between consecutive top-level pings."""
import pickle, os, collections
any_step = collections.Counter(); top_step = collections.Counter(); top_gap_bundled = collections.Counter()
ticks_lost = 0; dup_ticks = 0; nrec = 0
for f in sorted(os.listdir("cad")):
    R = pickle.load(open("cad/" + f, "rb")); nrec += 1
    allp = sorted(R["pings"])
    prev = None
    for p in allp:
        if prev is not None:
            d = p[2] - prev[2]
            any_step[d if -3 <= d <= 3 else ("big-" if d < 0 else "big+")] += 1
        prev = p
    prevt = None; nb = 0
    for p in allp:
        if p[3]: nb += 1; continue
        if p[2] == 0: continue
        if prevt is not None:
            d = p[2] - prevt[2]
            top_step[d if -6 <= d <= 3 else ("big-" if d < 0 else "big+")] += 1
            if -6 <= d <= -1: top_gap_bundled[(d, nb)] += 1
        prevt = p; nb = 0
print("recordings", nrec)
print("any-kind consecutive id step:", sorted(any_step.items(), key=lambda kv: -kv[1])[:10])
print("top-level consecutive id step:", sorted(top_step.items(), key=lambda kv: -kv[1])[:10])
print("(top step, bundled pings in between):", sorted(top_gap_bundled.items(), key=lambda kv: -kv[1])[:10])
```

#### `cad_phase.py`: rates, block bursts, move-gap histograms vs MobPacketIntervals (7.4-7.6)

```python
"""Summaries over cad/*.pkl: per-phase packet rates (per 20 server ticks), block-change bursts per server tick,
and movement-packet gap histograms vs src/aeterna/MobPacketIntervals.java."""
import pickle, os, collections, re, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
PH = ["clear", "blood", "boss", "P1", "P2", "P3", "P4", "P5", "other"]
rate = collections.defaultdict(collections.Counter); ticks = collections.Counter()
blk = collections.defaultdict(collections.Counter); blkpk = collections.defaultdict(collections.Counter)
posh = collections.defaultdict(lambda: [0] * 10); headh = collections.defaultdict(lambda: [0] * 10)
nrec = 0
for f in sorted(os.listdir("cad")):
    R = pickle.load(open("cad/" + f, "rb")); nrec += 1
    for ph, c in R["rate"].items(): rate[ph].update(c)
    ticks.update(R["ticks"])
    for ph, c in R["blk"].items(): blk[ph].update(c)
    for ph, c in R["blkpk"].items(): blkpk[ph].update(c)
    for ty, h in R["posh"].items():
        for i, v in enumerate(h): posh[ty][i] += v
    for ty, h in R["headh"].items():
        for i, v in enumerate(h): headh[ty][i] += v
print("recordings", nrec, "server ticks per phase", {p: ticks[p] for p in PH})
SHOW = ["minecraft:player_info_update", "minecraft:player_info_remove", "minecraft:set_score", "minecraft:reset_score", "minecraft:set_objective",
        "minecraft:set_display_objective", "minecraft:set_player_team", "minecraft:tab_list", "minecraft:boss_event", "minecraft:set_time",
        "minecraft:block_update", "minecraft:section_blocks_update", "minecraft:system_chat", "minecraft:sound", "minecraft:level_particles",
        "minecraft:set_entity_data", "minecraft:set_equipment", "minecraft:add_entity", "minecraft:remove_entities", "minecraft:move_entity_pos",
        "minecraft:move_entity_pos_rot", "minecraft:move_entity_rot", "minecraft:teleport_entity", "minecraft:entity_position_sync",
        "minecraft:rotate_head", "minecraft:set_entity_motion", "minecraft:keep_alive", "minecraft:ping"]
print("\nRATES per second (= per 20 server ticks):")
print("%-34s" % "type" + "".join("%9s" % p for p in PH))
for ty in SHOW:
    print("%-34s" % ty.replace("minecraft:", "") + "".join("%9.2f" % (20.0 * rate[p][ty] / ticks[p]) if ticks[p] else "%9s" % "-" for p in PH))
def q(c, qs):
    tot = sum(c.values()); out = []
    items = sorted(c.items())
    for qq in qs:
        acc = 0
        for v, k in items:
            acc += k
            if acc >= qq * tot: out.append(v); break
    return out
print("\nBLOCK CHANGES per server tick (block_update=1, section_blocks_update=len(changes)):")
print("%-7s %9s %8s | all ticks q50 q90 q99 q999 max | ticks w/ changes q50 q90 q99 max | packets/tick q99 max" % ("phase", "ticks", "share>0"))
for p in PH:
    c = blk[p]; tot = sum(c.values())
    if not tot: continue
    nz = collections.Counter({k: v for k, v in c.items() if k > 0}); nzt = sum(nz.values())
    print("%-7s %9d %8.3f | %s %d | %s %d | %s %d" % (p, tot, nzt / tot, q(c, (0.5, 0.9, 0.99, 0.999)), max(c), q(nz, (0.5, 0.9, 0.99)) if nzt else "-", max(nz) if nzt else 0, q(blkpk[p], (0.99,)), max(blkpk[p])))
# MobPacketIntervals.java comparison
src = open("C:/Users/jonah/Documents/engineerClient/src/aeterna/MobPacketIntervals.java", encoding="utf-8").read()
tables = {}
for kind in ("POS", "HEAD"):
    blockm = re.search(r"Map<String, int\[\]> %s = Map.ofEntries\((.*?)\);" % kind, src, re.S)
    tables[kind] = {m.group(1): [int(x) for x in m.group(2).split(",")] for m in re.finditer(r'Map.entry\("([^"]+)", new int\[\]\{([^}]*)\}\)', blockm.group(1))}
def shares(h):
    t = sum(h); return [round(v / t, 3) for v in h] if t else None
for kind, H in (("POS", posh), ("HEAD", headh)):
    print("\n%s gap histogram shares (gap 1..10 server ticks): all 522 captures vs MobPacketIntervals.java (5 captures)" % kind)
    tys = sorted(set(H) | set(tables[kind]), key=lambda t: -sum(H.get(t, [0])))
    for ty in tys:
        h = H.get(ty); j = tables[kind].get(ty)
        n_all = sum(h) if h else 0
        if n_all < 200 and not j: continue
        sa = shares(h) if h else None; sj = shares(j) if j else None
        dmax = max(abs(a - b) for a, b in zip(sa, sj)) if sa and sj else None
        print("  %-26s n=%9d  all=%s" % (ty.replace("minecraft:", ""), n_all, sa))
        print("  %-26s n=%9s  java=%s  max|dshare|=%s" % ("", sum(j) if j else "-", sj, round(dmax, 3) if dmax is not None else "-"))
```

#### `cad_mobvar.py`: cadence stability by tag and recording (7.6)

```python
"""Is the per-type movement cadence stable? Per floor-tag and per recording, for the types whose MobInterpolation step choice flips."""
import pickle, os, collections, sys
sys.path.insert(0, "C:/Users/jonah/Documents/engineerClient/tools/mob-interp")
def steps(h, vanilla=3, share=0.10, mins=200):
    span = min(vanilla, len(h)); tot = sum(h[:span])
    if tot < mins: return vanilla
    for g in range(span, 0, -1):
        if h[g - 1] >= share * tot: return g
    return vanilla
by_floor = collections.defaultdict(lambda: collections.defaultdict(lambda: [0] * 10))
per_rec = collections.defaultdict(list)
for f in sorted(os.listdir("cad")):
    R = pickle.load(open("cad/" + f, "rb"))
    tag = f.split("_")[2] if f.count("_") >= 3 else "?"
    for kind, H in (("POS", R["posh"]), ("HEAD", R["headh"])):
        for ty, h in H.items():
            k = (kind, ty)
            for i, v in enumerate(h): by_floor[k][tag][i] += v
            if sum(h[:3]) >= 200: per_rec[k].append((f[:10], steps(h), round(h[2] / max(1, sum(h[:3])), 3)))
for k in [("POS", "minecraft:spider"), ("HEAD", "minecraft:spider"), ("HEAD", "minecraft:zombie"), ("POS", "minecraft:zombie"), ("POS", "minecraft:wither"), ("POS", "minecraft:giant")]:
    print(k)
    for tag, h in sorted(by_floor[k].items(), key=lambda kv: -sum(kv[1])):
        tot = sum(h[:3])
        if tot < 500: continue
        print("   %-8s n(1..3)=%8d share1..3=%s -> steps %d" % (tag, tot, [round(v / tot, 3) for v in h[:3]], steps(h)))
    pr = per_rec[k]
    c = collections.Counter(s for _, s, _ in pr)
    byday = collections.defaultdict(collections.Counter)
    for d, s, _ in pr: byday[d][s] += 1
    print("   per-recording step choice (recordings with >=200 samples):", dict(c), "| by date:", {d: dict(v) for d, v in sorted(byday.items())})
```

#### `skew.py`: Netty vs client-handled tick skew (7.3)

```python
"""How far the Netty tick counter (TickEvent.Server / ServerUtils.serverTicks, = recorder n at read time) runs ahead of the tick of the
packets the client thread is handling. Per game-thread drain (`applied` on:game, n taken after the drain): skew = n_drain - n(packet).
Output: skew/<rec>.pkl {per-packet skew counter, per-drain max-skew counter, per-drain newest-packet skew counter}"""
import gzip, os, sys, re, pickle, time, collections
from concurrent.futures import ProcessPoolExecutor
PRE = re.compile(r'^\{"k":"in","seq":(\d+),"t":-?\d+,"n":(-?\d+),')
APPL = re.compile(r'^\{"k":"applied","seq":\d+,"t":-?\d+,"n":(-?\d+),"ms":\d+,"ns":-?\d+,"on":"game","seqs":\[(.*?)\]')
OUT = "skew"
def seqs_of(s):
    out = []
    for part in re.finditer(r'\[(\d+),(\d+)\]|(\d+)', s):
        if part.group(3): out.append(int(part.group(3)))
        else: out.extend(range(int(part.group(1)), int(part.group(2)) + 1))
    return out
def work(rec):
    name = os.path.basename(rec); out = os.path.join(OUT, name + ".pkl")
    if os.path.exists(out): return
    parts = sorted(n for n in os.listdir(rec) if n.startswith("part") and n.endswith(".jsonl.gz"))
    seqn = {}; per_pkt = collections.Counter(); per_drain_new = collections.Counter(); per_drain_old = collections.Counter()
    for part in parts:
        try:
            with gzip.open(os.path.join(rec, part), "rt", encoding="utf-8", errors="replace") as fh:
                for line in fh:
                    if line.startswith('{"k":"in"'):
                        m = PRE.match(line)
                        if m: seqn[int(m.group(1))] = int(m.group(2))
                    elif line.startswith('{"k":"applied"'):
                        m = APPL.match(line)
                        if not m: continue
                        nd = int(m.group(1))
                        ns = [seqn.pop(s) for s in seqs_of(m.group(2)) if s in seqn]
                        if not ns: continue
                        for v in ns: per_pkt[min(max(nd - v, -5), 60)] += 1
                        per_drain_new[min(max(nd - max(ns), -5), 60)] += 1
                        per_drain_old[min(max(nd - min(ns), -5), 60)] += 1
        except (OSError, EOFError, ValueError):
            pass
        if len(seqn) > 200000: seqn = dict(list(seqn.items())[-50000:])
    with open(out + ".part", "wb") as fo: pickle.dump({"pkt": per_pkt, "new": per_drain_new, "old": per_drain_old}, fo)
    os.replace(out + ".part", out)
def main():
    root, workers = sys.argv[1], int(sys.argv[2])
    os.makedirs(OUT, exist_ok=True)
    recs = []
    for sub in ("engineerclient-recordings", "devgineerclient-recordings"):
        d = os.path.join(root, "recordings", sub)
        for nm in sorted(os.listdir(d)): recs.append(os.path.join(d, nm))
    t0 = time.time()
    with ProcessPoolExecutor(workers) as ex: list(ex.map(work, recs, chunksize=1))
    P = collections.Counter(); N = collections.Counter(); O = collections.Counter()
    for f in os.listdir(OUT):
        if not f.endswith(".pkl"): continue
        R = pickle.load(open(os.path.join(OUT, f), "rb")); P.update(R["pkt"]); N.update(R["new"]); O.update(R["old"])
    for name, C in (("per handled packet: n_netty_after_drain - n_packet", P), ("per drain, newest packet", N), ("per drain, oldest packet", O)):
        tot = sum(C.values())
        print(name, "total", tot, [(k, round(C[k] / tot, 5)) for k in sorted(C) if C[k] / tot >= 0.00001][:14], ">=2:", round(sum(v for k, v in C.items() if k >= 2) / tot, 5), ">=5:", round(sum(v for k, v in C.items() if k >= 5) / tot, 6))
    print("done", round(time.time() - t0), "s")
if __name__ == "__main__":
    main()
```

### ADR (multi-player)

#### `adr_peek.py`: format peek

```python
import json, lzma, gzip, os, sys, collections
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
ROOT = "C:/Users/jonah/Documents/SkyblockData"
def open_run(rid):
    p = os.path.join(ROOT, "runs", rid + ".jsonl.gz")
    with open(p, "rb") as f: head = f.read(6)
    if head.startswith(b"\xfd7zXZ"): return lzma.open(p, "rt", encoding="utf-8", errors="replace")
    return gzip.open(p, "rt", encoding="utf-8", errors="replace")
rid = sys.argv[1]
kinds = collections.Counter(); ex = {}
with open_run(rid) as fh:
    for line in fh:
        k = line[6:line.find('"', 6)] if line.startswith('{"k":"') else "?"
        if k == "grp":
            i = line.find('"of":"'); k = "grp:" + line[i+6:line.find('"', i+6)]
        kinds[k] += 1
        if k not in ex: ex[k] = line[:400].rstrip()
print(kinds.most_common(60))
for k, v in ex.items(): print(k, "=>", v)
```

#### `adr_meta.py`: meta and line kinds per month sample

```python
import json, lzma, gzip, os, sys, collections, random
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
ROOT = "C:/Users/jonah/Documents/SkyblockData"
def open_run(rid):
    p = os.path.join(ROOT, "runs", rid + ".jsonl.gz")
    with open(p, "rb") as f: head = f.read(6)
    if head.startswith(b"\xfd7zXZ"): return lzma.open(p, "rt", encoding="utf-8", errors="replace")
    return gzip.open(p, "rt", encoding="utf-8", errors="replace")
rows = json.load(open(os.path.join(ROOT, "runs.json"), encoding="utf-8"))
f7 = [r for r in rows if r["floor"] in ("F7", "M7")]
random.seed(1)
by_month = collections.defaultdict(list)
for r in f7: by_month[r["id"][:6]].append(r)
for mon in sorted(by_month):
    sample = random.sample(by_month[mon], min(6, len(by_month[mon])))
    for r in sample:
        p = os.path.join(ROOT, "runs", r["id"] + ".jsonl.gz")
        if not os.path.exists(p): print(mon, r["id"], "MISSING"); continue
        meta = None; kinds = collections.Counter(); ecols = collections.Counter()
        try:
            with open_run(r["id"]) as fh:
                for line in fh:
                    if line.startswith('{"k":"meta"'):
                        meta = json.loads(line); meta.pop("cat", None)
                        continue
                    k = line[6:line.find('"', 6)] if line.startswith('{"k":"') else "?"
                    if k in ("grp", "cols"):
                        i = line.find('"of":"'); k = k + ":" + line[i+6:line.find('"', i+6)]
                        if k == "cols:e": ecols["flat" if '"flat":1' in line else "tr"] += 1
                    kinds[k] += 1
        except Exception as e:
            print(mon, r["id"], "ERR", e); continue
        m = {k: meta.get(k) for k in ("format", "mod", "stx", "lerp", "erel", "tab2", "farHalf")} if meta else None
        print(mon, r["id"], r["floor"], m, {k: kinds[k] for k in ("e", "cols:e", "grp:spawn", "spawn", "grp:st", "st", "chat", "grp:eq", "eq", "grp:gone", "gone")}, dict(ecols))
```

#### `adr_fmt.py`: file encodings F7/M7 (1.1)

```python
import json, os, collections, sys
ROOT = "C:/Users/jonah/Documents/SkyblockData"
rows = json.load(open(os.path.join(ROOT, "runs.json"), encoding="utf-8"))
c = collections.Counter(); bymon = collections.defaultdict(collections.Counter); missing = 0
for r in rows:
    if r["floor"] not in ("F7", "M7"): continue
    p = os.path.join(ROOT, "runs", r["id"] + ".jsonl.gz")
    try:
        with open(p, "rb") as f: h = f.read(5)
    except OSError:
        missing += 1; continue
    fmt = "xz" if h.startswith(b"\xfd7zXZ") else "gz" if h.startswith(b"\x1f\x8b") else ("ADRd%d" % h[4]) if h.startswith(b"ADRd") else repr(h)
    c[fmt] += 1; bymon[r["id"][:6]][fmt] += 1
print("missing", missing, dict(c))
for m in sorted(bymon): print(m, dict(bymon[m]))
```

#### `adr_peek2.py`: grp/cols structure peek

```python
import json, lzma, gzip, os, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
ROOT = "C:/Users/jonah/Documents/SkyblockData"
def open_run(rid):
    p = os.path.join(ROOT, "runs", rid + ".jsonl.gz")
    with open(p, "rb") as f: head = f.read(6)
    if head.startswith(b"\xfd7zXZ"): return lzma.open(p, "rt", encoding="utf-8", errors="replace")
    return gzip.open(p, "rt", encoding="utf-8", errors="replace")
rid = sys.argv[1]
shown = set()
with open_run(rid) as fh:
    for line in fh:
        if line.startswith('{"k":"grp"'):
            o = json.loads(line)
            if o["of"] not in shown and o["of"] in ("spawn", "gone", "st", "eq", "stand"):
                shown.add(o["of"])
                print("GRP", o["of"], "n", o["n"], {k: (str(v)[:160]) for k, v in o["c"].items()})
        elif line.startswith('{"k":"cols"') and "cols" not in shown:
            shown.add("cols")
            o = json.loads(line)
            print("COLS keys", list(o.keys()), "of", o.get("of"), "kd", o.get("kd"), "t", str(o["t"])[:100])
            for tr in o["tr"][:2]: print("   TR", json.dumps(tr)[:400])
```

#### `adr_kinds.py`: line kind census

```python
import sys, os, json, re, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
from adr_lib import open_run
K = re.compile(r'^\{"k":"(\w+)"')
for rid in sys.argv[1:]:
    c = collections.Counter(); ex = {}
    with open_run(rid) as fh:
        for line in fh:
            m = K.match(line)
            k = m.group(1) if m else "?"
            if k == "grp":
                k = "grp:" + json.loads(line).get("of", "?")
            c[k] += 1
            if k not in ex and k in ("meta", "slotclick", "slots", "guiclose", "gui", "use", "self", "s", "ping", "net", "pos"):
                ex[k] = line[:300]
    print(rid, sorted(c.items(), key=lambda kv: -kv[1])[:40])
    for k, v in ex.items(): print("  EX", k, v.strip()[:300])
```

#### `adr_click.py`: terminal click/slot sequence peek

```python
import sys, os, json, re
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
from adr_lib import open_run
K = re.compile(r'^\{"k":"(\w+)","t":(\d+)')
rid = sys.argv[1]
ev = []
with open_run(rid) as fh:
    for line in fh:
        m = K.match(line)
        if not m: continue
        k, t = m.group(1), int(m.group(2))
        if k in ("gui", "guiclose", "slotclick", "slots", "dslots", "tp", "ether", "use", "time"):
            o = json.loads(line)
            if k == "gui": s = o.get("title")
            elif k == "slotclick": s = (o.get("slot"), o.get("button"), o.get("type"))
            elif k in ("slots", "dslots"): s = "n=%d %s" % (len(o.get("s") or o.get("d") or []), str(o)[:120])
            else: s = str(o)[:140]
            ev.append((t, k, s))
ev.sort(key=lambda e: e[0])
# print the window around the first two terminal GUIs
shown = 0
for i, e in enumerate(ev):
    if e[1] == "gui" and isinstance(e[2], str) and any(w in e[2] for w in ("Click in order", "Correct all", "What starts", "Select all", "Change all", "Click the button")):
        for x in ev[i:i + 14]: print(x)
        print("--")
        shown += 1
        if shown >= 2: break
for x in [e for e in ev if e[1] in ("tp", "ether", "time")][:6]: print(x)
```

#### `adr_rtt.py`: RTT proxy candidates (exploration)

```python
import sys, os, json, re, collections, bisect
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
from adr_lib import open_run
K = re.compile(r'^\{"k":"(\w+)","t":(\d+)')
for rid in sys.argv[1:]:
    ev = collections.defaultdict(list); titles = collections.Counter()
    fh = open_run(rid)
    if fh is None: print(rid, "undecodable"); continue
    with fh:
        for line in fh:
            m = K.match(line)
            if not m: continue
            k, t = m.group(1), int(m.group(2))
            if k in ("use", "tp", "slotclick", "slots", "dslots", "gui", "guiclose", "click", "held"):
                ev[k].append(t)
                if k == "gui": titles[json.loads(line).get("title")] += 1
    tps = sorted(ev["tp"]); sl = sorted(ev["slots"] + ev["dslots"])
    d1 = collections.Counter()
    for u in ev["use"]:
        i = bisect.bisect_left(tps, u)
        if i < len(tps) and tps[i] - u <= 20: d1[tps[i] - u] += 1
    d2 = collections.Counter()
    for c in ev["slotclick"]:
        i = bisect.bisect_left(sl, c)
        if i < len(sl) and sl[i] - c <= 20: d2[sl[i] - c] += 1
    d3 = collections.Counter()
    for c in ev["click"]:
        i = bisect.bisect_left(tps, c)
        if i < len(tps) and tps[i] - c <= 20: d3[tps[i] - c] += 1
    print(rid, "use->tp", sorted(d1.items()), "| slotclick->slots", sorted(d2.items()), "| click->tp", sorted(d3.items()), "| guis", titles.most_common(8))
```

#### `adr_rtt2.py`: leap/terminal RTT proxy test

```python
"""RTT proxy candidates: (a) slotclick in 'Spirit Leap' -> next server tp; (b) slotclick in a terminal -> next slots/dslots after the click tick."""
import sys, os, json, re, collections, bisect
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
from adr_lib import open_run
K = re.compile(r'^\{"k":"(\w+)","t":(\d+)')
TERMS = ("Click in order", "Correct all", "What starts", "Select all", "Change all")
def proxies(rid):
    fh = open_run(rid)
    if fh is None: return None
    ev = []
    with fh:
        for line in fh:
            m = K.match(line)
            if not m: continue
            k, t = m.group(1), int(m.group(2))
            if k == "gui": ev.append((t, 0, k, json.loads(line).get("title") or ""))
            elif k in ("guiclose", "slotclick", "tp", "slots", "dslots"): ev.append((t, 1, k, None))
    ev.sort(key=lambda e: (e[0], e[1]))
    title = None; leap = []; term = []
    tps = [e[0] for e in ev if e[2] == "tp"]
    sl = [e[0] for e in ev if e[2] in ("slots", "dslots")]
    for t, _, k, s in ev:
        if k == "gui": title = s
        elif k == "guiclose": title = None
        elif k == "slotclick" and title:
            if title == "Spirit Leap":
                i = bisect.bisect_left(tps, t)
                if i < len(tps) and tps[i] - t <= 20: leap.append(tps[i] - t)
            elif title.startswith(TERMS):
                i = bisect.bisect_right(sl, t)
                if i < len(sl) and sl[i] - t <= 20: term.append(sl[i] - t)
    return leap, term
if __name__ == "__main__":
    for rid in sys.argv[1:]:
        r = proxies(rid)
        if r is None: print(rid, "undecodable"); continue
        print(rid, "leap->tp", sorted(collections.Counter(r[0]).items()), "| term click->next slots", sorted(collections.Counter(r[1]).items()))
```

#### `adr_test.py`: head detection test

```python
import sys, os, math, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
from adr_lib import read, server_tick_fn
rid = sys.argv[1]
R = read(rid)
print("meta", {k: R["meta"].get(k) for k in ("mod", "stx", "self", "farHalf")}, "floor", R["floor"], "st", len(R["st"]), "chat", len(R["chat"]), "spawn", len(R["spawn"]), "gone", len(R["gone"]), "e ids", len(R["e"]), "use", len(R["use"]), "gui", len(R["gui"]))
w = [c for c in R["chat"] if c[2].startswith("[BOSS] The Watcher:")]
print("watcher lines", len(w), w[:2])
SPAWN_Y = (71.75, 75.75, 79.75)
stations = [s for s in R["spawn"] if s[2] == "minecraft:armor_stand" and s[4] is not None and any(abs(s[4] - y) < 0.01 for y in SPAWN_Y) and abs(s[3] - math.floor(s[3]) - 0.5) < 0.02 and abs(s[5] - math.floor(s[5]) - 0.5) < 0.02]
print("station stand spawns", len(stations), stations[:3])
moved = 0
for s in stations:
    rows = R["e"].get(s[1], [])
    mv = [r for r in rows if math.dist((s[3], s[4], s[5]), r[1:]) > 0.01]
    if mv:
        moved += 1
        if moved <= 2:
            print("HEAD", s[1], "station", s[3:6], "rows", [(r[0], round(math.dist((s[3], s[4], s[5]), r[1:]), 3)) for r in rows[:16]])
print("moved stations", moved)
```

#### `adr_lib.py`: ADR decoder (mirrors UploadPacker.kt unpack)

```python
"""Minimal ADR (Better PF) decoder for the blood-camp validation: meta, st, chat, spawn, e (plain + cols tr/flat), gone, use, gui.
Mirrors UploadPacker.kt's unpack (nums/longs/strs/flatRows)."""
import json, lzma, gzip, os, re
ROOT = "C:/Users/jonah/Documents/SkyblockData"
def open_run(rid):
    p = os.path.join(ROOT, "runs", rid + ".jsonl.gz")
    with open(p, "rb") as f: head = f.read(6)
    if head.startswith(b"\xfd7zXZ"): return lzma.open(p, "rt", encoding="utf-8", errors="replace")
    if head.startswith(b"\x1f\x8b"): return gzip.open(p, "rt", encoding="utf-8", errors="replace")
    return None
def nums(col, n):
    out = []
    if isinstance(col, list):
        if not col: return out
        scale = 10.0 ** col[0]; q = 0
        for v in col[1:]:
            if len(out) >= n: break
            q += v; out.append(q / scale)
        return out
    r = col.get("r") if isinstance(col, dict) else None
    if r is None: return [None] * n
    i = 0
    while i + 1 < len(r) and len(out) < n:
        v, k = r[i], r[i + 1]
        out.extend([v if isinstance(v, (int, float)) else None] * min(k, n - len(out)))
        i += 2
    return out
def strs(col, n):
    out = []
    r = col.get("r") if isinstance(col, dict) else None
    if r is None: return [None] * n
    i = 0
    while i + 1 < len(r) and len(out) < n:
        v, k = r[i], r[i + 1]
        out.extend([v if isinstance(v, str) else None] * min(k, n - len(out)))
        i += 2
    return out
def longs(col, n):
    v = nums(col, n)
    return [int(round(x)) if x is not None else None for x in v]
KIND = re.compile(r'^\{"k":"(\w+)"')
def flat_rows(l, nlines):
    keys, ns, li, sz, cols = l["keys"], l["n"], l["li"], l["sz"], l["cols"]
    xyz = [cols[c] if c < len(cols) and isinstance(cols[c], list) and cols[c] else None for c in range(3)]
    scale = [10.0 ** c[0] if c else None for c in xyz]
    ptr = [1, 1, 1]; row = 0; out = []
    for k in range(len(keys)):
        n = ns[k]; lines = []; vals = [[], [], []]; q = [0, 0, 0]; started = [False] * 3; at = 0
        for j in range(n):
            step = li[row]; at = step if j == 0 else at + step
            lines.append(at)
            size = sz[row]
            for c in range(3):
                col = xyz[c]
                if size <= c + 1 or col is None or ptr[c] >= len(col): vals[c].append(None); continue
                d = col[ptr[c]]; ptr[c] += 1
                q[c] = q[c] + d if started[c] else d; started[c] = True
                vals[c].append(q[c] / scale[c])
            row += 1
        out.append((keys[k], lines, vals[0], vals[1], vals[2]))
    return out
def read(rid, want_e=None):
    """returns dict: meta, st [(t,n)], chat [(t,n,m)], spawn [(t,id,type,x,y,z,name)], gone [(t,id)], e {id: [(t,x,y,z)]}, use [(t,x,y,z)], gui [(t,title)], floor"""
    fh = open_run(rid)
    if fh is None: return None
    R = {"meta": None, "st": [], "chat": [], "spawn": [], "gone": [], "e": {}, "use": [], "gui": [], "floor": None, "click": [], "p": {}, "close": [], "pgone": []}
    P = R["p"]
    def add_p(name, t, x, y, z):
        if not isinstance(name, str) or "#" not in name: return
        P.setdefault(name, []).append((t, x, y, z))
    E = R["e"]
    def add_e(i, t, x, y, z):
        if want_e is not None and not want_e(i): return
        E.setdefault(i, []).append((t, x, y, z))
    with fh:
        for line in fh:
            m = KIND.match(line)
            if not m: continue
            k = m.group(1)
            if k == "e":
                o = json.loads(line); t = o["t"]
                for r in o.get("d") or []:
                    if len(r) >= 4: add_e(r[0], t, r[1], r[2], r[3])
            elif k == "p":
                o = json.loads(line); t = o["t"]
                for r in o.get("d") or []:
                    if len(r) >= 4 and isinstance(r[0], str) and "#" in r[0]: add_p(r[0], t, r[1], r[2], r[3])
            elif k == "cols":
                o = json.loads(line)
                if o.get("of") == "p":
                    acc = 0; ticks = []
                    for d in o["t"]: acc += d; ticks.append(acc)
                    if o.get("flat"):
                        for key, lines, xs, ys, zs in flat_rows(o, len(ticks)):
                            for j, li in enumerate(lines):
                                if xs[j] is not None and li < len(ticks): add_p(key, ticks[li], xs[j], ys[j], zs[j])
                        continue
                    for tr in o.get("tr") or []:
                        name = tr[0]
                        if not isinstance(name, str) or "#" not in name: continue
                        li = 0; lis = []
                        for d in tr[1]: li += d; lis.append(li)
                        cols = tr[3] if len(tr) > 3 else []
                        xs = nums(cols[0], len(lis)) if len(cols) > 0 else []
                        ys = nums(cols[1], len(lis)) if len(cols) > 1 else []
                        zs = nums(cols[2], len(lis)) if len(cols) > 2 else []
                        for j, l2 in enumerate(lis):
                            if j < len(xs) and j < len(ys) and j < len(zs) and l2 < len(ticks) and xs[j] is not None:
                                add_p(name, ticks[l2], xs[j], ys[j], zs[j])
                    continue
                if o.get("of") != "e": continue
                acc = 0; ticks = []
                for d in o["t"]: acc += d; ticks.append(acc)
                byid = "kd" in o; cid = 0
                if o.get("flat"):
                    for key, lines, xs, ys, zs in flat_rows(o, len(ticks)):
                        cid = cid + key if byid else key
                        for j, li in enumerate(lines):
                            if xs[j] is not None and li < len(ticks): add_e(cid, ticks[li], xs[j], ys[j], zs[j])
                    continue
                for tr in o.get("tr") or []:
                    cid = cid + tr[0] if byid else tr[0]
                    li = 0; lis = []
                    for j, d in enumerate(tr[1]):
                        li += d; lis.append(li)
                    cols = tr[3] if len(tr) > 3 else []
                    xs = nums(cols[0], len(lis)) if len(cols) > 0 else []
                    ys = nums(cols[1], len(lis)) if len(cols) > 1 else []
                    zs = nums(cols[2], len(lis)) if len(cols) > 2 else []
                    for j, l2 in enumerate(lis):
                        if j < len(xs) and j < len(ys) and j < len(zs) and l2 < len(ticks) and xs[j] is not None:
                            add_e(cid, ticks[l2], xs[j], ys[j], zs[j])
            elif k == "grp":
                o = json.loads(line); of = o.get("of"); n = o.get("n", 0); c = o.get("c") or {}
                if of == "st":
                    ts = longs(c.get("t", []), n); ns = longs(c.get("n", []), n)
                    R["st"].extend(zip(ts, ns))
                elif of == "spawn":
                    ts = longs(c.get("t", []), n); ids = longs(c.get("id", []), n); ty = strs(c.get("type", {}), n)
                    xs = nums(c.get("x", []), n); ys = nums(c.get("y", []), n); zs = nums(c.get("z", []), n)
                    nm = strs(c.get("name", {}), n)
                    for j in range(min(len(ts), len(ids))):
                        R["spawn"].append((ts[j], ids[j], ty[j] if j < len(ty) else None, xs[j] if j < len(xs) else None,
                                           ys[j] if j < len(ys) else None, zs[j] if j < len(zs) else None, nm[j] if j < len(nm) else None))
                elif of == "gone":
                    ts = longs(c.get("t", []), n); ids = longs(c.get("id", []), n)
                    R["gone"].extend(zip(ts, ids))
                elif of == "pgone":
                    ts = longs(c.get("t", []), n); nm = strs(c.get("name", {}), n)
                    R["pgone"].extend(zip(ts, nm))
            elif k == "spawn":
                o = json.loads(line)
                R["spawn"].append((o["t"], o["id"], o.get("type"), o.get("x"), o.get("y"), o.get("z"), o.get("name")))
            elif k == "gone":
                o = json.loads(line); R["gone"].append((o["t"], o["id"]))
            elif k == "st":
                o = json.loads(line); R["st"].append((o["t"], o["n"]))
            elif k == "chat":
                if "Watcher" not in line and "BLOOD DOOR" not in line and "Catacombs" not in line and "activated a terminal" not in line: continue
                o = json.loads(line); R["chat"].append((o["t"], o.get("n"), o.get("m", "")))
            elif k == "meta":
                o = json.loads(line); o.pop("cat", None); R["meta"] = o
            elif k == "floor":
                o = json.loads(line); R["floor"] = o.get("floor")
            elif k == "use":
                o = json.loads(line); R["use"].append((o["t"], o.get("x"), o.get("y"), o.get("z")))
            elif k == "gui":
                o = json.loads(line); R["gui"].append((o["t"], o.get("title", "")))
            elif k == "slotclick":
                o = json.loads(line); R["click"].append(o["t"])
            elif k == "guiclose":
                o = json.loads(line); R["close"].append(o["t"])
            elif k == "tp":
                o = json.loads(line); R.setdefault("tp", []).append(o["t"])
            elif k == "pgone":
                o = json.loads(line); R["pgone"].append((o["t"], o.get("name")))
    R["st"].sort()
    return R
def server_tick_fn(R):
    """n(t) per HANDOFF.md: stx:1 -> corrections (n = st.n + (t - st.t)); else step function."""
    st = R["st"]; stx = (R["meta"] or {}).get("stx") == 1
    import bisect
    ts = [a for a, _ in st]
    def f(t):
        i = bisect.bisect_right(ts, t) - 1
        if i < 0: return None
        a, b = st[i]
        return b + (t - a) if stx else b
    return f
```

#### `adr_bc.py`: ADR blood-camp extraction + leap RTT proxy (3.8)

```python
"""ADR blood-camp heads + RTT proxy over a player-stratified sample of decodable F7/M7 runs (2026-10-06+).
Output: adr_heads.jsonl (one row per head), adr_runs.jsonl (one row per run: self, floor, rtt samples)."""
import sys, os, json, math, random, collections, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from concurrent.futures import ProcessPoolExecutor
from adr_lib import read, server_tick_fn, ROOT
SPAWN_Y = (71.75, 75.75, 79.75)
def centred(v): return abs(v - math.floor(v) - 0.5) < 0.02
def fit(rows, st, lo, hi):
    pts = [(t, math.dist(st, (x, y, z))) for t, x, y, z in rows]
    pts = [(t, d) for t, d in pts if lo <= d <= hi]
    if len(pts) < 4: return None
    n = len(pts); sx = sum(t for t, _ in pts); sy = sum(d for _, d in pts)
    sxx = sum(t * t for t, _ in pts); sxy = sum(t * d for t, d in pts)
    den = n * sxx - sx * sx
    if den == 0: return None
    v = (n * sxy - sx * sy) / den; b = (sy - v * sx) / n
    if v <= 0.05: return None
    res = max(abs(d - (v * t + b)) for t, d in pts)
    return v, -b / v, res, n
def work(job):
    rid, self_, floor = job
    try:
        R = read(rid)
    except Exception as e:
        return {"rid": rid, "err": str(e)[:80]}
    if R is None or not R["meta"] or R["meta"].get("stx") != 1: return {"rid": rid, "skip": "fmt"}
    me = R["meta"].get("self") or self_
    nfn = server_tick_fn(R)
    out = {"rid": rid, "self": me, "floor": R["floor"] or floor, "mod": R["meta"].get("mod")}
    # RTT proxy: slotclick while "Spirit Leap" is open -> next server teleport (client ticks)
    import bisect
    ev = sorted([(t, 0, "gui", s) for t, s in R["gui"]] + [(t, 1, "close", None) for t in R["close"]] + [(t, 1, "click", None) for t in R["click"]])
    tps = sorted(R.get("tp", [])); title = None; rtt = []
    for t, _, k, s in ev:
        if k == "gui": title = s
        elif k == "close": title = None
        elif k == "click" and title == "Spirit Leap":
            i = bisect.bisect_left(tps, t)
            if i < len(tps) and tps[i] - t <= 20: rtt.append(tps[i] - t)
    out["rtt"] = rtt
    w = [c for c in R["chat"] if c[2].startswith("[BOSS] The Watcher:")]
    heads = []
    if w:
        t0c, t0n = w[0][0], w[0][1]
        out["t0c"] = t0c; out["t0n"] = t0n; out["t0n_st"] = nfn(t0c)
        stations = {}
        for s in R["spawn"]:
            if s[2] == "minecraft:armor_stand" and s[4] is not None and s[3] is not None and any(abs(s[4] - y) < 0.01 for y in SPAWN_Y) and centred(s[3]) and centred(s[5]) and s[0] <= t0c + 1500:
                stations[s[1]] = (s[3], s[4], s[5])
        gone = {}
        for t, i in R["gone"]:
            if i in stations and t >= t0c - 20: gone.setdefault(i, t)
        npc_first = []
        for name, rows in R["p"].items():
            rows = sorted(rows)
            f = rows[0]
            if t0c - 10 <= f[0] <= t0c + 2500: npc_first.append((f[0], name, f[1], f[2], f[3]))
        giants = [(s[0], "giant#%d" % s[1], s[3], s[4], s[5]) for s in R["spawn"] if s[2] in ("minecraft:giant", "minecraft:zombie") and t0c - 10 <= s[0] <= t0c + 2500 and s[3] is not None]
        cands = npc_first + giants
        used = set()
        for sid, st in stations.items():
            rows = sorted(r for r in R["e"].get(sid, []) if r[0] >= t0c - 20)
            mv = [r for r in rows if math.dist(st, r[1:]) > 0.01]
            if len(mv) < 4: continue
            dend = math.dist(st, mv[-1][1:])
            if dend < 6: continue
            f = fit(mv, st, 1.5, 10.5)
            if not f: continue
            v, Tc, res, npts = f
            cls = "init" if 0.17 <= v <= 0.23 else "later" if 0.27 <= v <= 0.33 else "odd"
            F = 80 if cls == "init" else 40
            last = mv[-1]
            ux, uy, uz = [(last[1 + j] - st[j]) / dend for j in range(3)]
            ex, ez = st[0] + ux * v * F, st[2] + uz * v * F
            best = None
            for c in cands:
                if c[1] in used: continue
                dt = c[0] - (Tc + F)
                if dt < -8 or dt > 8: continue
                dh = math.hypot(c[2] - ex, c[4] - ez)
                if dh > 2.0: continue
                sc = abs(dt) + 2 * dh
                if best is None or sc < best[0]: best = (sc, c)
            mob = None
            if best: used.add(best[1][1]); mob = best[1]
            fl = math.floor(Tc); nT = nfn(int(fl))
            nT = nT + (Tc - fl) if nT is not None else None
            g = [t for t, i in R["gone"] if i == sid and t >= last[0] - 2]
            heads.append({"cls": cls, "v": v, "Tc": Tc, "res": res, "npts": npts, "t1": mv[0][0], "d1": math.dist(st, mv[0][1:]),
                          "tlast": last[0], "dlast": dend, "gone": min(g) if g else None, "n_gone": nfn(min(g)) if g else None, "n_T": nT, "mob_t": mob[0] if mob else None,
                          "mob": mob[1].split("#")[0] if mob else None, "n_Tc": nfn(int(math.floor(Tc))) if Tc == Tc else None,
                          "n_t1": nfn(mv[0][0]), "n_mob": nfn(mob[0]) if mob else None, "rel_t0": mv[0][0] - t0c})
    out["heads"] = heads
    hl = [c for c in R["chat"] if "handle this" in c[2]]
    out["handle_c"] = hl[0][0] if hl else None
    return out
def main():
    nper = int(sys.argv[1]); workers = int(sys.argv[2])
    rows = json.load(open(os.path.join(ROOT, "runs.json"), encoding="utf-8"))
    pool = [r for r in rows if r["floor"] in ("F7", "M7") and r["id"][:8] >= "20261006"]
    by = collections.defaultdict(list)
    for r in pool: by[r["self"].lower()].append(r)
    random.seed(7)
    jobs = []
    for p, rs in by.items():
        rs = [r for r in rs]
        random.shuffle(rs)
        k = 0
        for r in rs:
            path = os.path.join(ROOT, "runs", r["id"] + ".jsonl.gz")
            try:
                with open(path, "rb") as fh: h = fh.read(5)
            except OSError: continue
            if h.startswith(b"ADRd"): continue
            jobs.append((r["id"], r["self"], r["floor"])); k += 1
            if k >= nper: break
    print("players", len(by), "jobs", len(jobs), flush=True)
    t0 = time.time(); done = 0
    fo = open(sys.argv[3] if len(sys.argv) > 3 else "adr_runs.jsonl", "w", encoding="utf-8")
    with ProcessPoolExecutor(workers) as ex:
        for res in ex.map(work, jobs, chunksize=4):
            fo.write(json.dumps(res) + "\n"); done += 1
            if done % 1000 == 0: print(done, round(time.time() - t0), "s", flush=True)
    fo.close()
    print("done", done, round(time.time() - t0), "s")
if __name__ == "__main__":
    main()
```

#### `adr_bc_test.py`: single-run test

```python
import sys, os, json
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
from adr_bc import work
for rid in sys.argv[1:]:
    r = work((rid, "?", "?"))
    print({k: v for k, v in r.items() if k != "heads"})
    for h in r.get("heads", [])[:24]:
        print("  ", {k: (round(v, 3) if isinstance(v, float) else v) for k, v in h.items()})
```

#### `adr_stats.py`: ADR tables (3.8)

```python
"""Summaries over adr_runs.jsonl (ADR blood-camp heads, many players): speed, throw->mob-spawn delay in server ticks,
split by RTT bucket (Spirit Leap click -> server teleport, client ticks), floor and player."""
import json, collections, statistics as st, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
fn = sys.argv[1] if len(sys.argv) > 1 else "adr_runs.jsonl"
runs = [json.loads(l) for l in open(fn, encoding="utf-8")]
ok = [r for r in runs if "heads" in r]
print("runs", len(runs), "decoded stx:1", len(ok), "skipped fmt", sum(1 for r in runs if r.get("skip")), "errors", sum(1 for r in runs if r.get("err")))
print("runs with a Watcher line", sum(1 for r in ok if r.get("t0c") is not None), "runs with >=1 head", sum(1 for r in ok if r["heads"]))
def bucket(r):
    x = r.get("rtt") or []
    if len(x) < 2: return "n/a"
    m = st.median(x)
    return "<=1" if m <= 1 else "1.5-2" if m <= 2 else "2.5-3" if m <= 3 else ">=3.5"
def q(xs, qs=(0.05, 0.25, 0.5, 0.75, 0.95)):
    xs = sorted(xs)
    return [round(xs[min(len(xs) - 1, int(p * len(xs)))], 2) for p in qs] if xs else []
H = []
for r in ok:
    for h in r["heads"]:
        h = dict(h); h["bucket"] = bucket(r); h["floor"] = r.get("floor"); h["self"] = (r.get("self") or "").lower(); h["rid"] = r["rid"]
        H.append(h)
print("heads", len(H), collections.Counter(h["cls"] for h in H))
for cls in ("init", "later"):
    hs = [h for h in H if h["cls"] == cls]
    vs = [h["v"] for h in hs if h["res"] < 0.15]
    print("\n== %s heads: n=%d, clean fits (max residual <0.15 b) n=%d, v q05/q25/q50/q75/q95 = %s" % (cls, len(hs), len(vs), q(vs)))
    lk = [h for h in hs if h.get("n_mob") is not None and h.get("n_T") is not None and h["res"] < 0.15]
    D = [h["n_mob"] - h["n_T"] for h in lk]
    print("   linked to a mob spawn: %d  D = n(mob first row) - n(throw) server ticks q05..q95 = %s" % (len(lk), q(D)))
    hist = collections.Counter(round(d * 2) / 2 for d in D)
    print("   D histogram (0.5-tick bins, top):", sorted(hist.items(), key=lambda kv: -kv[1])[:8])
    print("   by RTT bucket (median Spirit-Leap click->teleport, client ticks):")
    for b in ("<=1", "1.5-2", "2.5-3", ">=3.5", "n/a"):
        sub = [h for h in lk if h["bucket"] == b]
        if not sub: continue
        Ds = [h["n_mob"] - h["n_T"] for h in sub]
        print("     %-6s heads=%5d players=%4d  D q05/q25/q50/q75/q95=%s  mean=%.2f  v50=%.4f" % (b, len(sub), len({h["self"] for h in sub}), q(Ds), sum(Ds) / len(Ds), st.median(h["v"] for h in sub)))
    print("   by floor:")
    for fl in ("F7", "M7"):
        sub = [h for h in lk if h["floor"] == fl]
        if sub:
            Ds = [h["n_mob"] - h["n_T"] for h in sub]
            print("     %s heads=%d D q05..q95=%s mean=%.2f" % (fl, len(sub), q(Ds), sum(Ds) / len(Ds)))
    per = collections.defaultdict(list)
    for h in lk: per[h["self"]].append(h["n_mob"] - h["n_T"])
    meds = [st.median(v) for v in per.values() if len(v) >= 5]
    print("   players with >=5 linked heads: %d, per-player median D q05..q95 = %s" % (len(meds), q(meds)))
rb = collections.Counter(bucket(r) for r in ok)
print("\nruns per RTT bucket:", dict(rb))
allr = [x for r in ok for x in (r.get("rtt") or [])]
print("Spirit-Leap click->teleport (client ticks) over all samples:", sorted(collections.Counter(allr).items())[:12])
```
