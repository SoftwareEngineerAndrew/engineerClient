package com.adm.features.impl.boss

import java.util.Locale
import kotlin.math.abs

class DamageLedger(private val sizes: HitSizes) {
    private class Hit(val who: String, val expect: Long, val slack: Int) { var used = false }
    private class Drop(val tick: Long, val amount: Double)

    private val hits = ArrayList<Hit>()
    private val drops = ArrayList<Drop>()
    private var hp = Double.NaN

    val damage = HashMap<String, Double>()
    var unknown = 0.0; private set
    var total = 0.0; private set

    fun start(maxHp: Double) { if (hp.isNaN()) hp = maxHp }

    fun health(tick: Long, value: Double) {
        if (hp.isNaN()) { hp = value; return }
        val d = hp - value
        hp = value
        if (d > 0) { total += d; drops += Drop(tick, d) }
    }

    fun hit(tick: Long, who: String, delay: Int = 0, slack: Int = ARROW_SLACK) { hits += Hit(who, tick + delay, slack) }

    // a drop's hits can land a few ticks after it
    fun resolve(now: Long, force: Boolean = false) {
        val it = drops.iterator()
        while (it.hasNext()) {
            val d = it.next()
            if (!force && now < d.tick + RESOLVE) break
            settle(d)
            it.remove()
        }
        hits.removeAll { it.used || it.expect + it.slack < now - RESOLVE }
    }

    private fun settle(d: Drop) {
        val mine = ArrayList<Hit>(4)
        for (h in hits) if (!h.used && abs(d.tick - h.expect) <= h.slack && closest(h, d)) mine += h
        if (mine.isEmpty()) { unknown += d.amount; return }
        for (h in mine) h.used = true
        val first = mine[0].who
        if (mine.all { it.who == first }) {
            sizes.learn(first, d.amount / mine.size)
            add(first, d.amount)
            return
        }
        var sum = 0.0
        for (h in mine) sum += sizes.of(h.who)
        for (h in mine) add(h.who, d.amount * sizes.of(h.who) / sum)
    }

    private fun closest(h: Hit, d: Drop): Boolean {
        val mine = abs(d.tick - h.expect)
        for (o in drops) if (o !== d && abs(o.tick - h.expect) < mine) return false
        return true
    }

    private fun add(who: String, amount: Double) { damage[who] = (damage[who] ?: 0.0) + amount }

    companion object {
        const val ARROW_SLACK = 1
        const val MELEE_SLACK = 2
        const val RESOLVE = 4
    }
}

// median, since crits read higher
class HitSizes {
    private val seen = HashMap<String, DoubleArray>()
    private val count = HashMap<String, Int>()

    fun learn(who: String, perHit: Double) {
        val a = seen.getOrPut(who) { DoubleArray(KEEP) }
        val n = count[who] ?: 0
        a[n % KEEP] = perHit
        count[who] = n + 1
    }

    fun of(who: String): Double = median(who) ?: seen.keys.mapNotNull(::median).sorted().let { if (it.isEmpty()) 1.0 else it[it.size / 2] }

    private fun median(who: String): Double? {
        val a = seen[who] ?: return null
        val n = minOf(count[who] ?: 0, KEEP)
        if (n == 0) return null
        val s = a.copyOf(n).also { it.sort() }
        return s[n / 2]
    }

    fun clear() { seen.clear(); count.clear() }

    private companion object { const val KEEP = 9 }
}

object DamageBoard {
    data class Row(val name: String, val damage: Double, val inferred: Boolean)

    // two or more silent teammates can't be told apart
    fun rows(total: Double, reports: Map<String, Double>, party: List<String>): Pair<List<Row>, Int> {
        val rows = ArrayList<Row>()
        for ((name, dmg) in reports) rows += Row(name, dmg, false)
        val silent = party.filter { p -> reports.keys.none { it.equals(p, ignoreCase = true) } }
        if (silent.size == 1) rows += Row(silent[0], maxOf(0.0, total - reports.values.sum()), true)
        rows.sortByDescending { it.damage }
        return rows to if (silent.size == 1) 0 else silent.size
    }

    fun short(v: Double): String = when {
        v >= 1e9 -> String.format(Locale.ROOT, "%.2fB", v / 1e9)
        v >= 1e6 -> String.format(Locale.ROOT, "%.1fM", v / 1e6)
        v >= 1e3 -> String.format(Locale.ROOT, "%.1fk", v / 1e3)
        else -> String.format(Locale.ROOT, "%.0f", v)
    }
}
