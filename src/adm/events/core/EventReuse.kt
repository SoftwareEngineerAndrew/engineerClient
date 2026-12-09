package com.adm.events.core

// One reused instance per hot event class (ParticleEvent: per particle spawn; RenderBossBarEvent: per boss bar per HUD
// extract) instead of one allocation per post. Client thread only and not reentrant: a nested post of the same class (a
// listener spawning a particle) or a post from another thread builds a fresh event, counted. Listeners must not keep the
// event past their call (none do: they read fields / cancel). A/B: Hook Engine > Reuse Hot Events (off = fresh per post,
// old). Counters: Hook Engine HUD + /aeterna prof hookWave.
object EventReuse {
    @JvmField @Volatile var enabled = true

    @JvmField var reused = 0L
    // fresh because the shared one was in use (nested post) or the post came from another thread
    @JvmField var freshBusy = 0L
    // fresh because the switch is off (old path)
    @JvmField var freshOff = 0L

    // shared instance usable now (caller then marks it in use)
    @JvmStatic
    fun canReuse(inUse: Boolean): Boolean {
        if (!enabled) { freshOff++; return false }
        if (inUse || !BusStats.isMain()) { freshBusy++; return false }
        reused++
        return true
    }
}
