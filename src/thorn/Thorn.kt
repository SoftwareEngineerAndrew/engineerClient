package com.engineerclient.thorn

// F4/M4 boss facts (All Data boss/thorn, ADR 486 M4 + 125 F4 runs, one BR M4). Moments are server-tick stamps (ServerUtils.serverTicks):
// nothing counts down, readers subtract. Client thread only, except hurt (network thread, one volatile int).
object Thorn {
    const val LAMP_Y = 77
    // boss.thorn.bear: last lamp -> bear first seen, M4 69-72 median 70
    const val SPAWN = 70
    // boss.thorn.rabbits: Thorn's first line -> first rabbit, M4 632-642 median 633
    const val RABBITS = 633
    // boss.thorn.stun: first line -> first still span, M4 242-249 median 245
    const val FIRST_STUN = 245
    // hurt animation -> moving again (client mods; ADR still spans 75-79 from when he stops)
    const val STUN = 82
    // second stun: this long after Thorn first swings past angle 0 (client mods; ADR can't confirm)
    const val SECOND_STUN = 33

    const val COW = 0; const val SHEEP = 1; const val CHICKEN = 2; const val BAT = 3; const val WOLF = 4; const val RABBIT = 5
    const val KINDS = 6

    // boss.thorn.lamps: lighting order, last (7, 34) on both floors
    private val F4 = lamps(-3,33,-9,31,-16,26,-20,20,-23,13,-24,6,-24,0,-22,-7,-18,-13,-12,-19,-5,-22,1,-24,8,-24,14,-23,21,-19,27,-14,31,-8,33,-1,34,5,33,12,31,19,27,25,20,30,14,33,7,34)
    private val M4 = lamps(-2,33,-7,32,-13,28,-17,24,-21,18,-23,13,-24,7,-24,2,-23,-4,-21,-9,-17,-14,-12,-19,-6,-22,-1,-23,5,-24,10,-24,16,-22,21,-19,27,-15,30,-10,32,-5,34,1,34,7,33,12,31,18,28,23,23,28,18,31,12,33,7,34)

    private fun lamps(vararg xz: Int) = IntArray(xz.size) { xz[it] }

    var master = false
        private set
    val lamps: Int get() = (if (master) M4 else F4).size / 2
    fun lampX(i: Int) = (if (master) M4 else F4)[i * 2]
    fun lampZ(i: Int) = (if (master) M4 else F4)[i * 2 + 1]

    // 1-based lamp at (x, z), 0 if none.
    fun lampAt(x: Int, z: Int): Int {
        val xs = if (master) M4 else F4
        for (i in 0 until xs.size / 2) if (xs[i * 2] == x && xs[i * 2 + 1] == z) return i + 1
        return 0
    }

    // lit = the more of the two: deaths come a tick before their lamp (BR: every death outside a hold, extras only past
    // the 30th in one tick); lamps fill in deaths out of range
    var lit = 0
        private set
    private var lampLit = 0
    private var deathLit = 0
    // a spawn started by deaths, not yet by lamp 30: undone if the lamp doesn't follow
    private var unconfirmed = false
    private const val CONFIRM = 4
    // bears whose spawn started, that appeared, that died
    var starts = 0
        private set
    var spawns = 0
        private set
    var kills = 0
        private set
    var spawnStart = -1
        private set
    var firstLine = -1
        private set
    @Volatile var hurt = -1

    val spawning: Boolean get() = starts > spawns
    val alive: Boolean get() = spawns > kills
    // boss.thorn.void-kills: kills now light nothing and aren't carried over
    val holding: Boolean get() = starts > kills

    // boss.thorn.bow-hits: F4 4 hits (tag 300k, -78k each), M4 6 (900k, -153k); a miss takes nothing. The tag lags its
    // bow by 20-100 ticks, often past the next spawn's start, so every bow counts as a hit until a crowd miss line;
    // the tag only raises the count.
    var health = Double.NaN
    var misses = 0
        private set
    val hitsNeeded: Int get() = if (master) 6 else 4
    val hits: Int get() {
        val tagged = if (health.isNaN()) 0 else Math.round(((if (master) 900_000.0 else 300_000.0) - health) / (if (master) 153_000.0 else 78_000.0)).toInt()
        return maxOf(kills - misses, tagged)
    }
    val lastHit: Boolean get() = hits >= hitsNeeded - 1
    fun missed() { misses++; version++ }
    // kills thrown away: held for a bear that isn't the last one
    val voids: Boolean get() = holding && !lastHit

    val counts = IntArray(KINDS)
    var banked = 0
        private set
    val overkill = IntArray(KINDS)
    var overkillTotal = 0
        private set

    // bumped on any change a HUD shows; HUDs hash it instead of the fields
    var version = 0
        private set

    fun reset(master: Boolean) {
        this.master = master
        lit = 0; lampLit = 0; deathLit = 0; unconfirmed = false; starts = 0; spawns = 0; kills = 0
        spawnStart = -1; firstLine = -1; hurt = -1; health = Double.NaN; misses = 0
        counts.fill(0); banked = 0; overkill.fill(0); overkillTotal = 0
        version++
    }

    // Rejoin: the ring is blocks, sent again with the chunks.
    fun restore(litLamps: Int) {
        if (litLamps > lampLit) { lampLit = litLamps; relit() }
    }

    fun line(now: Int) { if (firstLine < 0) firstLine = now }

    private fun relit() { lit = minOf(lamps, maxOf(lampLit, deathLit)); version++ }

    fun died(kind: Int, now: Int) {
        if (holding) {
            overkill[kind]++; overkillTotal++; version++
            return
        }
        deathLit++
        relit()
        // the lamp, and the spawn's clock, follow a tick later
        if (lit >= lamps) { startSpawn(now + 1); unconfirmed = true }
    }

    fun lamp(number: Int, now: Int) {
        if (holding && !unconfirmed) return
        if (number > lampLit) { lampLit = number; relit() }
        if (number != lamps) return
        if (unconfirmed) { unconfirmed = false; spawnStart = now; version++ } else startSpawn(now)
    }

    // Undo a death-started spawn no lamp confirmed.
    fun expire(now: Int) {
        if (!unconfirmed || now - spawnStart < CONFIRM) return
        unconfirmed = false; starts--; spawnStart = -1; deathLit = lampLit
        relit()
    }

    private fun startSpawn(now: Int) {
        if (holding) return
        starts++
        spawnStart = now
        version++
    }

    fun bearAppeared() { if (spawning) { spawns++; version++ } }

    // boss.thorn.ring-reset: every lamp back to coal with the bow's line
    fun bowDropped() {
        if (!alive) return
        kills++; lit = 0; lampLit = 0; deathLit = 0; unconfirmed = false; version++
    }

    // leaving the boss: the arena's entities are seeded again on the way back in
    fun clearSpirits() { counts.fill(0); banked = 0; version++ }

    fun added(kind: Int) { counts[kind]++; banked++; version++ }
    fun removed(kind: Int) { counts[kind]--; banked--; version++ }

    fun spawnLeft(now: Int) = if (spawning) (spawnStart + SPAWN - now).coerceAtLeast(0) else -1
    fun rabbitsLeft(now: Int) = if (master && firstLine >= 0) firstLine + RABBITS - now else -1
    fun stunLeft(now: Int) = if (hurt >= 0) hurt + STUN - now else -1
    fun firstStunLeft(now: Int) = if (firstLine >= 0) firstLine + FIRST_STUN - now else -1
}
