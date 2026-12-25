package com.engineerclient.hud

import io.github.aeterna.gui.HudWaveStats

/**
 * Debug-HUD text built on the HUD pass's gui-tick change, never inside stateHash (AGENTS.md zero-allocation rule; R3 plan §3).
 * Every [everyTicks] gui ticks [build] makes the lines; the version moves only when the text changed, so the HUD layer is
 * re-captured only then. [key] is the HUD's stateHash: 0L while not shown, no allocation. A HUD that was not drawn during the last
 * tick builds nothing (its first shown tick draws the previous text, the next one the fresh text).
 */
class SnapshotLines(val name: String, private val everyTicks: () -> Int, private val build: () -> List<String>) {
    var lines: List<String> = emptyList()
        private set
    private var version = 0
    private var asked = false
    private var primed = false
    private var due = 0

    init {
        ALL += this
    }

    fun key(shown: Boolean): Long {
        if (!shown) return 0L
        asked = true
        return (version.toLong() shl 1) or 1L
    }

    private fun tick(hudTick: Int) {
        if (!asked) {
            primed = false
            return
        }
        asked = false
        if (primed && hudTick - due < 0) return
        primed = true
        due = hudTick + everyTicks().coerceAtLeast(1)
        val t0 = System.nanoTime()
        val fresh = build()
        val c = HudWaveStats.C
        c[HudWaveStats.SNAPSHOT_BUILDS]++
        c[HudWaveStats.SNAPSHOT_BUILD_NS] += System.nanoTime() - t0
        if (fresh != lines) {
            lines = fresh
            version++
            c[HudWaveStats.SNAPSHOT_CHANGES]++
        }
    }

    companion object {
        private val ALL = ArrayList<SnapshotLines>()

        /** EngineerHudCache.computeFingerprint on a gui-tick change, before any stateHash of that frame. Render thread. */
        @JvmStatic
        fun tickAll(hudTick: Int) {
            for (i in ALL.indices) ALL[i].tick(hudTick)
        }
    }
}
