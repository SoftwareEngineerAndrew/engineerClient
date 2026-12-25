package com.engineerclient.adr

// ADR HudCapture gate switches + stats. The version counters themselves are io.github.aeterna.gui.HudVersions (scoreboard, tab:
// single source of truth, bumped by HudPacketVersionMixin at RETURN of every handler that changes the sidebar / tab list).
object HudVersions {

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
