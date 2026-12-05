package com.engineerclient.splits

import com.adm.utils.skyblock.SplitsGroup
import com.adm.utils.skyblock.SplitsManager

// The sim starts partway, so the lines before it never come. Splits before the start are filled backwards with Pace targets:
// the real times can't be known, and blank rows would make the next "took" line and split lengths wrong.
object SimSplits {
    private val groupField = runCatching { SplitsManager::class.java.getDeclaredField("currentSplits").apply { isAccessible = true } }.getOrNull()
    private val ticksField = runCatching { SplitsManager::class.java.getDeclaredField("tickCounter").apply { isAccessible = true } }.getOrNull()

    private fun group(): SplitsGroup? = groupField?.get(null) as? SplitsGroup
    private fun coreTicks(): Long = ticksField?.getLong(null) ?: 0L

    // ADM's names for the F7 splits, and ours.
    const val BLOOD_OPEN = "§2Blood Open"
    const val BLOOD_CLEAR = "§bBlood Clear"
    const val PORTAL = "§dPortal Entry"
    const val MAXOR = "§5Maxor"
    const val STORM = "§3Storm"
    const val TERMINALS = "§6Terminals"
    const val GOLDOR = "§7Goldor"
    const val NECRON = "§cNecron"

    private val OURS = mapOf(
        BLOOD_OPEN to SplitTracker.OPEN, BLOOD_CLEAR to SplitTracker.BLOOD, PORTAL to SplitTracker.PORTAL,
        MAXOR to SplitTracker.MAXOR, STORM to SplitTracker.STORM, TERMINALS to SplitTracker.TERMS,
        GOLDOR to SplitTracker.GOLDOR, NECRON to SplitTracker.NECRON,
    )

    fun coreName(ours: String): String? = OURS.entries.firstOrNull { it.value == ours }?.key

    fun target(coreName: String): Long =
        SplitsLook.f7Target(coreName)?.let { (it * 1000).toLong() }
            ?: OURS[coreName]?.let { SplitPace.ref(it)?.ms } ?: 0L

    private val startRunMethod = runCatching { SplitsManager::class.java.getDeclaredMethod("startRun").apply { isAccessible = true } }.getOrNull()

    private var pending: String? = null
    private var headMs = 0L
    private var needStart = false
    private var startTries = 0

    // Nothing is said in chat: Hypixel's P3 has no such line.
    private fun startCoreRun(): Boolean {
        runCatching { startRunMethod?.invoke(SplitsManager) }
        return group()?.splits?.isNotEmpty() == true
    }

    // Set at once so no later ADM line is timed against a split with no time (its "took" lines would print ~1.79e9 s).
    fun start(coreName: String, headMs: Long = 0) {
        pending = coreName
        this.headMs = headMs
        needStart = true
        startTries = 0
        tick()
    }

    fun stop() {
        pending = null
        needStart = false
        runCatching { groupField?.set(null, SplitsGroup(emptyList(), null)) }
    }

    fun tick() {
        val name = pending ?: return
        if (needStart) {
            if (!startCoreRun()) {
                // Left the sim, or ADM never takes the run: a later real run mustn't be started by it.
                if (++startTries > 40 || !com.engineerclient.p3sim.P3Sim.inSim) { pending = null; needStart = false }
                return
            }
            needStart = false
        }
        val g = group() ?: return
        val splits = g.splits
        val k = splits.indexOfFirst { it.name == name }
        if (k < 0) { pending = null; return }
        if (splits[k].time == 0L) {
            splits[k].time = System.currentTimeMillis() - headMs
            splits[k].ticks = coreTicks() - headMs / 50
        }
        for (j in k - 1 downTo 0) {
            val ms = target(splits[j].name)
            splits[j].time = splits[j + 1].time - ms
            splits[j].ticks = splits[j + 1].ticks - ms / 50
        }
        pending = null
    }
}
