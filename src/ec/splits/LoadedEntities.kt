package com.engineerclient.splits

import adm.ec.utils.NameMemo
import com.engineerclient.misc.Witherborn
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand

// Boss withers, boss-name stands and new/renamed stands, kept from entity events instead of scanning every entity each tick.
// Owner's listener forwards add/remove/data; listen(true) on first use (scans what was already loaded), false after a tick unused.
// Order = Add order, as entitiesForRendering (linked by id) -> same "first" and tie-breaks as a scan.
class LoadedEntities(names: List<String>, private val listen: (Boolean) -> Unit) {
    private var on = false
    private var usedBoss = false
    private var usedStands = false
    private var standsWarm = false
    private var seq = 0
    private val order = Int2IntOpenHashMap()
    private val withers = LinkedHashMap<Int, WitherBoss>()
    private val tags = HashMap<Int, ArmorStand>()
    private val fresh = HashMap<Int, ArmorStand>()
    private val memos = names.associateWith { n -> NameMemo(compute = { it.string.contains(n) }) }
    private val anyName = NameMemo(compute = { c -> val s = c.string; names.any { it in s } })

    // Start of owner's tick: what went unused last tick stops.
    fun tick() {
        if (!usedStands) { standsWarm = false; fresh.clear() }
        if (!usedBoss && !usedStands) off()
        usedBoss = false; usedStands = false
    }

    fun off() {
        if (!on) return
        listen(false)
        on = false; standsWarm = false
        order.clear(); withers.clear(); tags.clear(); fresh.clear()
        memos.values.forEach { it.clear() }; anyName.clear()
    }

    private fun start(level: ClientLevel) {
        if (on) return
        on = true
        listen(true)
        for (e in level.entitiesForRendering()) add(e)
    }

    fun add(e: Entity) {
        if (!on) return
        if (e is WitherBoss) withers[e.id] = e
        else if (e is ArmorStand) {
            order.put(e.id, seq++)
            named(e)
            if (standsWarm) fresh[e.id] = e
        }
    }

    fun remove(e: Entity) {
        if (!on) return
        withers.remove(e.id)
        order.remove(e.id); tags.remove(e.id); fresh.remove(e.id)
    }

    fun data(e: Entity) {
        if (!on || e !is ArmorStand || !order.containsKey(e.id)) return
        named(e)
        if (standsWarm) fresh[e.id] = e
    }

    private fun named(e: ArmorStand) {
        val n = e.customName
        if (n != null && anyName[e, n]) tags[e.id] = e else tags.remove(e.id)
    }

    // Boss wither nearest the first stand named `name` (else `fallback`); Witherborn ones skipped.
    fun wither(level: ClientLevel, name: String, fallback: Entity?): WitherBoss? =
        nearestBoss(level, tag(level, name) ?: fallback ?: return null)

    fun nearestBoss(level: ClientLevel, anchor: Entity): WitherBoss? {
        start(level); usedBoss = true
        var best: WitherBoss? = null
        var bestD = 0.0
        for (w in withers.values) {
            if (!Witherborn.isBoss(w)) continue
            val d = w.distanceToSqr(anchor)
            if (best == null || d < bestD) { best = w; bestD = d }
        }
        return best
    }

    // First loaded stand whose name contains `name`.
    fun tag(level: ClientLevel, name: String): ArmorStand? {
        start(level); usedBoss = true
        val memo = memos.getValue(name)
        var tag: ArmorStand? = null
        var at = Int.MAX_VALUE
        for (s in tags.values) {
            val n = s.customName ?: continue
            if (!memo[s, n]) continue
            val q = order.get(s.id)
            if (q < at) { tag = s; at = q }
        }
        return tag
    }

    // Stands added or renamed since last call, in level order; first call after a gap gives every loaded stand.
    fun newStands(level: ClientLevel): List<ArmorStand> {
        start(level); usedStands = true
        if (!standsWarm) {
            standsWarm = true
            fresh.clear()
            for (e in level.entitiesForRendering()) if (e is ArmorStand) fresh[e.id] = e
        }
        if (fresh.isEmpty()) return emptyList()
        val out = ArrayList(fresh.values)
        fresh.clear()
        out.sortBy { order.get(it.id) }
        return out
    }
}
