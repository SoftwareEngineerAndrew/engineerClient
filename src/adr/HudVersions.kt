package com.engineerclient.adr

// Bumped by TickWaveHudVersionMixin on the client thread after each scoreboard / player info handler.
object HudVersions {
    @JvmField @Volatile var sidebar = 0
    @JvmField @Volatile var tab = 0

    // A/B: off = HudCapture re-reads tab + sidebar every tick (old path).
    @JvmField @Volatile var gate = true
    // Shadow: also re-read every tick and count lines the version gate would have missed.
    @JvmField @Volatile var shadow = false

    // stats
    @JvmField var tabReads = 0L
    @JvmField var sidebarReads = 0L
    @JvmField var tabSkips = 0L
    @JvmField var sidebarSkips = 0L
    @JvmField var shadowMismatches = 0L
}
