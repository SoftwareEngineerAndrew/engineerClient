package com.engineerclient.adr

// RunRecorder tick-wave switches + counters (TickEngine overlay, /aeterna prof "tickWave").
object AdrStats {
    // A/B: off = name/equipment/stand/frame re-read for every entity every tick (old path).
    @JvmField @Volatile var dirtyDiff = true
    // Shadow: clean entities checked anyway; changes found = missed SetData/SetItemSlot events (logged up to shadowLogLimit).
    @JvmField @Volatile var shadow = false
    @JvmField @Volatile var shadowLogLimit = 20
    // the shadow checks each clean entity once per this many ticks, round robin by id (1 = every tick)
    @JvmField @Volatile var shadowSampleEvery = io.github.aeterna.Tunables.DEF_ADR_SHADOW_SAMPLE_EVERY
    @JvmStatic fun sampled(id: Int, tick: Int, every: Int): Boolean = every <= 1 || Math.floorMod(id + tick, every) == 0
    // Mobs farther than this (blocks) recorded every other tick; guessed, captured per recording (meta "farHalf").
    const val DEF_FAR_HALF = 32
    @JvmField @Volatile var farHalf = DEF_FAR_HALF

    @JvmField var ticks = 0L
    @JvmField var entitiesVisited = 0L
    @JvmField var checksRun = 0L
    @JvmField var checksSkipped = 0L
    @JvmField var shadowMismatches = 0L
    @JvmField var shadowSampled = 0L
    @JvmField var lastTickChecked = 0
    @JvmField var lastTickVisited = 0
    @JvmField var deferredLines = 0L
    @JvmField var dirtyMarks = 0L
    @JvmField var onTickNs = 0L
    @JvmField var onTickMaxNs = 0L
    @JvmField var lastOnTickNs = 0L
}
