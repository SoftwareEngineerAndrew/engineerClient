package com.engineerclient.performance

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player

// One pass over the level's entities per client tick, shared by every per-tick entity scan (ADR recorder, BR waypoints'
// starred tags, Mimic Finder's mimic tags, Mob Highlight's shadow rescan). Built lazily on the first ensure() of a tick
// (no consumer = no pass). Name categories (consumer predicates on the plain custom name) are re-evaluated only when an
// entity's custom name Component changes (new name always arrives as a new Component).
object EntityIndex {

    class Rec internal constructor(@JvmField val entity: Entity) {
        @JvmField internal var nameRef: Component? = null
        @JvmField internal var named = false
        @JvmField var plain: String = ""
        @JvmField var cats: Int = 0
        @JvmField internal var seen = 0L

        fun inCategory(c: Category): Boolean = cats and c.bit != 0
    }

    // type: only entities of this class (null = any); test: on the plain custom name ("" if none).
    class Category internal constructor(val name: String, internal val bit: Int, internal val type: Class<*>?, internal val test: (String) -> Boolean) {
        @JvmField val list = ArrayList<Rec>()
    }

    // A/B: off = consumers do their own scans (old path).
    @JvmField @Volatile var enabled = true

    private val categories = ArrayList<Category>()
    private val recs = Int2ObjectOpenHashMap<Rec>()
    // every entity (level order) / non-players
    @JvmField val all = ArrayList<Rec>()
    @JvmField val nonPlayers = ArrayList<Rec>()
    @JvmField val players = ArrayList<Player>()
    private var level: ClientLevel? = null
    private var tick = 0L
    private var builtTick = -1L
    private val gone = IntArrayList()

    // stats
    @JvmField var builds = 0L
    @JvmField var buildNsTotal = 0L
    @JvmField var lastBuildNs = 0L
    @JvmField var maxBuildNs = 0L
    @JvmField var nameReclassify = 0L
    @JvmField var ensureCalls = 0L

    @Synchronized
    fun category(name: String, type: Class<out Entity>?, test: (String) -> Boolean): Category {
        require(categories.size < 31) { "too many entity index categories" }
        val c = Category(name, 1 shl categories.size, type, test)
        categories += c
        // existing recs: classify on next build
        for (r in recs.values) r.named = false
        return c
    }

    // Client tick boundary (EventDispatcher.beforeTick).
    fun newTick() { tick++ }

    val currentTick: Long get() = tick

    // Builds this tick's index if not yet built. Client thread only.
    fun ensure(level: ClientLevel) {
        ensureCalls++
        if (builtTick == tick && this.level === level) return
        val t0 = System.nanoTime()
        if (this.level !== level) { recs.clear(); this.level = level }
        builtTick = tick
        all.clear(); nonPlayers.clear(); players.clear()
        for (c in categories) c.list.clear()
        val cs = categories
        for (e in level.entitiesForRendering()) {
            val id = e.id
            var r = recs.get(id)
            if (r == null || r.entity !== e) { r = Rec(e); recs.put(id, r) }
            r.seen = tick
            all += r
            if (e is Player) players += e else nonPlayers += r
            if (cs.isEmpty()) continue
            val name = e.customName
            if (!r.named || name !== r.nameRef) {
                r.named = true
                r.nameRef = name
                r.plain = name?.string ?: ""
                var bits = 0
                for (c in cs) if ((c.type == null || c.type.isInstance(e)) && c.test(r.plain)) bits = bits or c.bit
                r.cats = bits
                nameReclassify++
            }
            if (r.cats != 0) for (c in cs) if (r.cats and c.bit != 0) c.list += r
        }
        if (recs.size > all.size) {
            gone.clear()
            val it = recs.int2ObjectEntrySet().iterator()
            while (it.hasNext()) { val en = it.next(); if (en.value.seen != tick) gone.add(en.intKey) }
            for (i in 0 until gone.size) recs.remove(gone.getInt(i))
        }
        val dt = System.nanoTime() - t0
        builds++; buildNsTotal += dt; lastBuildNs = dt
        if (dt > maxBuildNs) maxBuildNs = dt
    }

    @PublishedApi internal val items by lazy { category("items", net.minecraft.world.entity.item.ItemEntity::class.java) { true } }

    // item entities in level order: from this tick's index, or the level's own list while the index is off
    inline fun forEachItem(level: ClientLevel, f: (net.minecraft.world.entity.item.ItemEntity) -> Unit) {
        if (enabled) {
            ensure(level)
            val l = items.list
            for (i in l.indices) f(l[i].entity as net.minecraft.world.entity.item.ItemEntity)
        } else for (e in level.entitiesForRendering()) if (e is net.minecraft.world.entity.item.ItemEntity) f(e)
    }

    fun categoryCounts(): String = categories.joinToString(" ") { "${it.name} ${it.list.size}" }

    fun reset() {
        recs.clear(); all.clear(); nonPlayers.clear(); players.clear(); level = null; builtTick = -1L
        for (c in categories) c.list.clear()
    }
}
