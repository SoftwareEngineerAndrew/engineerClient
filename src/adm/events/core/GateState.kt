package com.adm.events.core

import java.util.concurrent.CopyOnWriteArrayList

// Registration-time listener gates: on<T>(gate = GateState.CLEAR) { .. } is left out of the bus's invoker arrays while its
// gate bits are all off, so idle area/phase handlers cost nothing (not even the call).
//
// Contract per gated listener: handler's own guard => gate predicate. I.e. while the gate is off the handler would have
// returned without doing anything; gating only removes the call. Handlers keep their own guards (belt and braces).
// Invalidation producers (dirty flags, dropped-input bookkeeping) have no guard and are never gated (they'd lose inputs).
//
// Bit sources (GateSource installs them; tests install their own):
// - setter-driven bits (area, skyblock, boss, floor): every write of their inputs calls refresh(), so mask == predicate at
//   all times on the writing thread. A per-tick drift check (TickEngine) recomputes and counts any mismatch.
// - positional bits (F7 phase from player Y): recomputed at the start of each TickEvent.End and RenderExtractEvent
//   dispatch (the only events allowed to use them), and by refresh() on the client thread, so an inBoss/floor flip
//   mid-dispatch updates them at once. getF7Phase() is Unknown unless F7, so F7 off = no positional bit and no read.
// - Positional Live Checks: positional listeners stay in the run arrays and dispatch tests their bit live, so a phase
//   change only republishes the mask (no epoch bump, no rebuild).
// Mid-dispatch changes (a handler flips a gate input) are exact too: invokers notice the epoch bump and finish the
// dispatch with live per-listener checks (EventBus.Dispatch).
//
// onChange = the effective mask changed in bits the invokers bake in (EventBus rebuild); onTruthChange = the computed
// bits changed, with Event Gates on or off (consumers reacting to the area itself, e.g. HighlightLook rescans).
object GateState {
    private val LOG = org.slf4j.LoggerFactory.getLogger("engineerclient")
    const val SKYBLOCK = 1L shl 0
    const val DUNGEON = 1L shl 1
    // in dungeon, not boss
    const val CLEAR = 1L shl 2
    // DungeonListener.inBoss (raw; true only inside a dungeon run)
    const val BOSS = 1L shl 3
    // getF7Phase() can be != Unknown: (floor 7 && inBoss) || singleplayer
    const val F7 = 1L shl 4
    const val F7_P1 = 1L shl 5
    const val F7_P2 = 1L shl 6
    const val F7_P3 = 1L shl 7
    const val F7_P4 = 1L shl 8
    const val F7_P5 = 1L shl 9
    const val POSITIONAL = F7_P1 or F7_P2 or F7_P3 or F7_P4 or F7_P5
    // + Island.ordinal: LocationUtils.isCurrentArea(island) (all on in singleplayer)
    const val ISLAND_BASE = 16
    const val ALL = -1L

    @JvmStatic fun island(ordinal: Int): Long = 1L shl (ISLAND_BASE + ordinal)

    val NAMES: Array<String> = Array(64) { i ->
        when (i) {
            0 -> "SKYBLOCK"; 1 -> "DUNGEON"; 2 -> "CLEAR"; 3 -> "BOSS"; 4 -> "F7"
            5 -> "P1"; 6 -> "P2"; 7 -> "P3"; 8 -> "P4"; 9 -> "P5"
            else -> if (i >= ISLAND_BASE) "I${i - ISLAND_BASE}" else "b$i"
        }
    }
    @JvmField var islandNames: (Int) -> String = { "I$it" }

    // Predicates (installed by GateSource). Default: everything on (nothing gated) until installed.
    @Volatile private var setterSource: () -> Long = { ALL }
    @Volatile private var positionalSource: () -> Long = { POSITIONAL }

    // Truth: last computed predicate mask.
    @Volatile @JvmStatic var computed: Long = ALL
        private set
    // What invokers filter by: computed, or ALL while gating is off (A/B).
    @Volatile @JvmStatic var mask: Long = ALL
        private set
    // Bumped on every effective mask change the invokers bake in; invokers compare it mid-dispatch.
    @Volatile @JvmStatic var epoch: Int = 0
        private set

    @Volatile var enabled: Boolean = true
        private set

    // off = positional bits baked into run arrays (a phase change rebuilds the gated invokers)
    @Volatile @JvmStatic var positionalLive: Boolean = true
        private set
    // refreshAll recomputes only the positional bits, none while F7 is off (off = setter bits too, every tick and frame)
    @JvmField @Volatile var positionalOnlyRefresh: Boolean = true

    // Structural change listeners (EventBus rebuild). Called on the changing thread.
    private val listeners = CopyOnWriteArrayList<(Long, Long) -> Unit>()
    // Truth change listeners (computed old -> new). Called on the changing thread, outside the effective-mask logic.
    private val truthListeners = CopyOnWriteArrayList<(Long, Long) -> Unit>()

    // -- stats (TickEngine overlay / prof JSON)
    @JvmField @Volatile var changes = 0L
    @JvmField @Volatile var truthChanges = 0L
    // mask changes confined to positional bits (no rebuild)
    @JvmField @Volatile var positionalOnlyChanges = 0L
    // refresh() calls on the client thread that moved the positional bits
    @JvmField @Volatile var positionalRefreshesInRefresh = 0L
    @JvmField var positionalSkips = 0L
    @JvmField @Volatile var driftChecks = 0L
    @JvmField @Volatile var drifts = 0L
    @JvmField @Volatile var positionalDrifts = 0L
    @JvmField @Volatile var lastDrift = ""

    fun install(setter: () -> Long, positional: () -> Long) {
        setterSource = setter
        positionalSource = positional
        val s = safe(setter) and POSITIONAL.inv()
        positionalNow = positionalFor(s)
        publish(s or positionalNow)
    }

    fun onChange(l: (old: Long, new: Long) -> Unit) { listeners += l }

    fun onTruthChange(l: (old: Long, new: Long) -> Unit) { truthListeners += l }

    // Producers gated to an area lose inputs while it is closed: they re-dirty when it opens. Any thread.
    fun onOpened(bits: Long, l: () -> Unit) = onTruthChange { old, new -> if (old and bits != bits && new and bits == bits) l() }

    fun setEnabled(on: Boolean) {
        if (on == enabled) return
        enabled = on
        publish(computed, force = true)
    }

    fun setPositionalLive(on: Boolean) {
        if (on == positionalLive) return
        positionalLive = on
        // run arrays are baked differently: rebuild every gated invoker
        publish(computed, force = true)
    }

    // Setter-driven inputs changed (area, skyblock, boss, floor). On the client thread the positional bits too.
    @JvmStatic fun refresh() {
        val s = safe(setterSource) and POSITIONAL.inv()
        if (BusStats.isMain()) {
            val p = positionalFor(s)
            if (p != positionalNow) { positionalNow = p; positionalRefreshesInRefresh++ }
        }
        publish(s or (if (positionalOnlyRefresh && s and F7 == 0L) 0L else positionalNow and POSITIONAL))
    }

    // Start of TickEvent.End / RenderExtractEvent dispatch (client thread).
    @JvmStatic fun refreshAll() {
        if (!positionalOnlyRefresh) {
            positionalNow = safe(positionalSource) and POSITIONAL
            publish((safe(setterSource) and POSITIONAL.inv()) or positionalNow)
            return
        }
        val p = positionalFor(computed)
        if (p == positionalNow) return
        positionalNow = p
        publishLocked(false)
    }

    private fun positionalFor(setterBits: Long): Long {
        if (positionalOnlyRefresh && setterBits and F7 == 0L) { positionalSkips++; return 0L }
        return safe(positionalSource) and POSITIONAL
    }

    // Drift tripwire: recompute without the hooks and compare (setter bits; plus the F7-off => no positional invariant).
    fun checkDrift(): Boolean {
        driftChecks++
        val truth = safe(setterSource) and POSITIONAL.inv()
        val have = computed and POSITIONAL.inv()
        if (positionalOnlyRefresh && truth and F7 == 0L) {
            val pos = safe(positionalSource) and POSITIONAL
            if (pos != 0L) {
                if (++positionalDrifts <= 20) LOG.warn("[TickWave][GatePositionalDrift] F7 off but positional source={}", describe(pos))
            }
        }
        if (truth == have) return false
        drifts++
        lastDrift = describe(have xor truth)
        if (drifts <= 20) LOG.warn("[TickWave][GateDrift] have={} truth={} diff={}", describe(have), describe(truth), lastDrift)
        refresh()
        return true
    }

    private fun safe(f: () -> Long): Long = try { f() } catch (t: Throwable) { ALL }

    private fun publish(newComputed: Long, force: Boolean = false) {
        // unchanged (the per-frame case): no lock. A concurrent input writer publishes its own change after its write.
        if (!force && newComputed == computed) return
        publishLocked(force)
    }

    // Recomputed under the lock so concurrent writers (netty area packets vs. client thread) serialize: the last
    // publish always reflects every input written before it.
    @Synchronized
    private fun publishLocked(force: Boolean) {
        val setter = safe(setterSource) and POSITIONAL.inv()
        val pos = if (positionalOnlyRefresh && setter and F7 == 0L) 0L else positionalNow and POSITIONAL
        val newComputed = setter or pos
        val oldComputed = computed
        val old = mask
        computed = newComputed
        val eff = if (enabled) newComputed else ALL
        if (eff != old || force) {
            mask = eff
            val structural = force || !positionalLive || ((old xor eff) and POSITIONAL.inv()) != 0L
            if (structural) {
                epoch++
                changes++
                for (l in listeners) try { l(old, eff) } catch (t: Throwable) { LOG.error("[TickWave][Gate] change listener failed", t) }
            } else positionalOnlyChanges++
        }
        if (newComputed != oldComputed) {
            truthChanges++
            for (l in truthListeners) try { l(oldComputed, newComputed) } catch (t: Throwable) { LOG.error("[TickWave][Gate] truth listener failed", t) }
        }
    }

    // last positional bits computed on the client thread (tick/frame start, client-thread refresh)
    @Volatile private var positionalNow: Long = POSITIONAL

    fun describe(bits: Long): String {
        if (bits == ALL) return "ALL"
        val sb = StringBuilder()
        var b = bits
        while (b != 0L) {
            val i = java.lang.Long.numberOfTrailingZeros(b)
            if (sb.isNotEmpty()) sb.append('|')
            sb.append(if (i >= ISLAND_BASE) islandNames(i - ISLAND_BASE) else NAMES[i])
            b = b and (b - 1)
        }
        return if (sb.isEmpty()) "none" else sb.toString()
    }

}
