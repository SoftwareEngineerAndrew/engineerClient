package com.engineerclient.adr

// RunRecorder tick-wave switches + counters (TickEngine overlay, /aeterna prof "tickWave").
object AdrStats {
    // A/B: off = name/equipment/stand/frame re-read for every entity every tick (old path).
    @JvmField @Volatile var dirtyDiff = true
    // Shadow: clean entities checked anyway; changes found = missed SetData/SetItemSlot events (logged up to shadowLogLimit).
    @JvmField @Volatile var shadow = true
    @JvmField @Volatile var shadowLogLimit = 20

    @JvmField var ticks = 0L
    @JvmField var entitiesVisited = 0L
    @JvmField var checksRun = 0L
    @JvmField var checksSkipped = 0L
    @JvmField var shadowMismatches = 0L
    @JvmField var lastTickChecked = 0
    @JvmField var lastTickVisited = 0
    @JvmField var deferredLines = 0L
    @JvmField var dirtyMarks = 0L
    @JvmField var onTickNs = 0L
    @JvmField var onTickMaxNs = 0L
    @JvmField var lastOnTickNs = 0L
}
