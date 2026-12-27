package com.engineerclient.dungeon

import com.engineerclient.EngineerClient
import adm.ec.events.core.PostGuard
import com.engineerclient.EngineerClient.mc
import com.engineerclient.storm.StormCrush
import com.engineerclient.terminals.P3Progress
import adm.ec.events.BlockUpdateEvent
import adm.ec.events.EventDispatcher
import adm.ec.events.LevelEvent
import adm.ec.events.core.Event
import adm.ec.events.core.EventBus
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.utils.ServerUtils
import adm.ec.skyblock.Island
import adm.ec.skyblock.LocationUtils
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import com.engineerclient.splits.SplitTracker
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.level.block.Blocks

object F7Boss {
    const val MAXOR_START = "[BOSS] Maxor: WELL! WELL! WELL! LOOK WHO'S HERE!"
    const val STORM_START = "[BOSS] Storm: Pathetic Maxor, just like expected."
    const val STORM_ENRAGED = "⚠ Storm is enraged! ⚠"
    const val STORM_DEAD = "[BOSS] Storm: I should have known that I stood no chance."
    val STORM_LIGHTNING = setOf(
        "[BOSS] Storm: ENERGY HEED MY CALL!",
        "[BOSS] Storm: THUNDER LET ME BE YOUR CATALYST!",
        "[BOSS] Storm: THUNDER, LET ME BE YOUR CATALYST!",
    )
    val STORM_CRUSHED = setOf("[BOSS] Storm: Oof", "[BOSS] Storm: Ouch, that hurt!")
    const val GOLDOR_START = "[BOSS] Goldor: Who dares trespass into my domain?"
    const val GOLDOR_DEAD = "[BOSS] Goldor: ...."
    const val GATE = "The gate has been destroyed!"
    const val CORE_OPEN = "The Core entrance is opening!"
    val NECRON_START = setOf(
        "[BOSS] Necron: You went further than any human before, congratulations.",
        "[BOSS] Necron: Finally, I heard so much about you. The Eye likes you very much.",
    )
    const val RUN_END = "> EXTRA STATS <"

    class PillarStep(val pillar: StormCrush.Pillar, val tick: Int) : Event

    val ticks: Int get() = ServerUtils.serverTicks.toInt()

    @Volatile var stormAt: Int? = null; private set
    @Volatile var stormEnragedAt: Int? = null; private set
    @Volatile var goldorAt: Int? = null; private set
    @Volatile var coreOpen = false; private set
    @Volatile var ended = false; private set
    // fight phase by boss lines; Unknown until Maxor's (rejoin)
    @Volatile var phase = M7Phases.Unknown; private set

    // 1t early: crush checks count from there
    val stormStart: Int? get() = stormAt?.takeIf { goldorAt == null }?.minus(1)?.plus(stormFix)

    // Storm's line can reach us a tick off the server's; each pillar step snaps the start (StormCrush.stepFix)
    private var stormFix = 0

    private val steps = HashMap<StormCrush.Pillar, Int>()

    fun lastStep(pillar: StormCrush.Pillar): Int? = steps[pillar]

    // core floor y115; <110 = drop to Necron (wipe can put players there)
    fun inCore(x: Double, y: Double, z: Double) = x >= 39 && x < 71 && y >= 110 && y < 155.5 && z >= 54 && z < 118

    private fun reset() {
        stormFix = 0
        stormAt = null; stormEnragedAt = null; goldorAt = null; coreOpen = false; ended = false; phase = M7Phases.Unknown
        steps.clear()
        syncPillars()
    }

    internal fun resetForTest() = reset()

    internal fun feedLineForTest(text: String, tick: Int) = line(adm.line.TextPlain.strip(text), P3Progress.parse(adm.line.TextPlain.strip(text)), tick)

    // pillar steps only matter while stormStart != null: block updates are off the bus otherwise
    private fun syncPillars() {
        if (stormAt != null && goldorAt == null) EventBus.subscribe(Pillars) else EventBus.unsubscribe(Pillars)
    }

    private object Pillars

    private fun line(s: String, task: P3Progress.Task?, arrivedAt: Int) {
        when (s) {
            MAXOR_START -> { reset(); phase = M7Phases.P1 }
            STORM_START -> { stormAt = arrivedAt; stormEnragedAt = null; stormFix = 0; goldorAt = null; coreOpen = false; steps.clear(); phase = M7Phases.P2; syncPillars() }
            STORM_ENRAGED -> { if (stormEnragedAt == null) stormEnragedAt = arrivedAt }
            GOLDOR_START -> { coreOpen = false; if (goldorAt == null) goldorAt = arrivedAt; phase = M7Phases.P3; syncPillars() }
            CORE_OPEN -> coreOpen = true
            in NECRON_START -> phase = M7Phases.P4
            SplitTracker.RELICS_PLACED -> phase = M7Phases.P5
            else -> if (s.endsWith(RUN_END)) ended = true
        }
        runCatching { P3Progress.line(s, task) }
    }

    private fun wanted(s: String): Boolean {
        if (s.isEmpty()) return false
        return when (s[s.length - 1]) {
            '?' -> s == GOLDOR_START || s == SplitTracker.RELICS_PLACED
            '!' -> s == CORE_OPEN || s == GATE || s == MAXOR_START
            '.' -> s == STORM_START || s in NECRON_START
            '⚠' -> s == STORM_ENRAGED
            '<' -> s.endsWith(RUN_END)
            else -> false
        }
    }

    // identity dedupe: wire tap + packet event can both deliver same pkt
    private val taken = arrayOfNulls<ClientboundSystemChatPacket>(32)
    private var takenAt = 0

    private fun firstTake(p: ClientboundSystemChatPacket): Boolean = synchronized(taken) {
        for (q in taken) if (q === p) return false
        taken[takenAt] = p
        takenAt = (takenAt + 1) and 31
        true
    }

    // boss lines only come in F7/M7 or a local practice world; area/floor not known yet -> keep reading
    private fun mayCarry(): Boolean = when (LocationUtils.currentArea) {
        Island.SinglePlayer, Island.Unknown -> true
        Island.Dungeon -> DungeonUtils.floor.let { it == null || it.floorNumber == 7 }
        else -> false
    }

    private fun take(p: ClientboundSystemChatPacket) {
        if (p.overlay() || !mayCarry()) return
        val text = EventDispatcher.chatText(p)
        val task = P3Progress.parse(text)
        if ((task == null && !wanted(text)) || !firstTake(p)) return
        val arrivedAt = ticks
        pending.add(Triple(text, task, arrivedAt))
        mc.execute { drain() }
    }

    private val pending = java.util.concurrent.ConcurrentLinkedQueue<Triple<String, P3Progress.Task?, Int>>()

    // 26.x: chat pkts on own queue, may run before take()'s posted task
    fun drain() {
        while (true) {
            val (text, task, arrivedAt) = pending.poll() ?: return
            EngineerClient.safely("f7 boss chat") { line(text, task, arrivedAt) }
        }
    }

    // before other mods' channelRead0 hooks (chat cleaners drop task/gate lines); queued before pkt handling -> chat
    // handlers see new state
    @JvmStatic
    fun tap(packet: Packet<*>) {
        EngineerClient.safely("f7 boss tap") {
            when (packet) {
                is ClientboundSystemChatPacket -> take(packet)
                is ClientboundBundlePacket -> for (sub in packet.subPackets()) if (sub is ClientboundSystemChatPacket) take(sub)
                else -> {}
            }
        }
    }

    fun init() {
        on<LevelEvent.Load> { reset(); P3Progress.reset() }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) { take(this) }
        // stepping down moves layers via moving pistons; going up doesn't
        Pillars.on<BlockUpdateEvent> {
            if (stormStart == null || updated.block != Blocks.MOVING_PISTON || pos.y !in StormCrush.FLOOR..StormCrush.TOP) return@on
            val pillar = StormCrush.PILLARS.firstOrNull { pos.x == it.columnX && pos.z == it.columnZ } ?: return@on
            val t = ticks
            stormStart?.let { stormFix += StormCrush.stepFix(t, it) }
            steps[pillar] = t
            if (PostGuard.wants<PillarStep>()) PillarStep(pillar, t).postAndCatch()
        }
        EventBus.subscribe(this)
    }
}
