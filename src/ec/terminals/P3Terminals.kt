package com.engineerclient.terminals

import com.engineerclient.EngineerClient
import adm.ec.events.core.PostGuard
import com.engineerclient.EngineerClient.mc
import com.engineerclient.p3sim.Fight
import com.engineerclient.p3sim.GoldorPhase
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.p3sim.Station
import com.engineerclient.party.TermProgress
import com.engineerclient.practice.TermInfo
import adm.ec.events.BlockUpdateEvent
import adm.ec.events.EntityEvent
import adm.ec.events.EventDispatcher
import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.Event
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.listen
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.utils.ServerUtils
import adm.ec.skyblock.Island
import adm.ec.skyblock.LocationUtils
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.fabricmc.fabric.api.event.player.UseEntityCallback
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.entity.EntityTypeTest
import net.minecraft.world.phys.AABB
import kotlin.math.abs

// Hypixel closes your terminal window when a terminal activates -> the one you had open is done, whoever did it
internal class TermWindow {
    private var open = -1
    private var closedAt = NEVER
    private var lineAt = NEVER

    fun opened(id: Int) { open = id; closedAt = NEVER }

    // true if this completes it (as can line()); close + line arrive either order, <=1t apart
    fun closed(id: Int, tick: Int): Boolean {
        if (id != open) return false
        open = -1
        closedAt = tick
        return done()
    }

    fun line(tick: Int): Boolean {
        lineAt = tick
        return done()
    }

    private fun done(): Boolean {
        if (closedAt == NEVER || lineAt == NEVER || abs(closedAt - lineAt) > 1) return false
        closedAt = NEVER
        return true
    }

    private companion object { const val NEVER = Int.MIN_VALUE }
}

// done terminals + who (once known); each told once, whichever source first
internal class DoneList(size: Int, private val told: (Int, String) -> Unit) {
    private val done = BooleanArray(size)
    private val by = arrayOfNulls<String>(size)

    operator fun get(i: Int) = done[i]

    fun mark(i: Int, name: String? = null) {
        if (i !in done.indices) return
        done[i] = true
        if (name == null || by[i] != null) return
        by[i] = name
        told(i, name)
    }

    fun clear() { done.fill(false); by.fill(null) }
}

// P3's 17 terminals (index into all): yours, done, live section. Game thread.
object P3Terminals {
    class DoneBy(val terminal: Int, val name: String) : Event
    class Clicked(val terminal: Int) : Event
    // a terminal done/undone or a door opened: what's shown changed
    object Changed : Event

    // sim placement = Hypixel stand spots: "Inactive Terminal" stand spawns at Station.at, settles +0.02; "CLICK HERE" stand -0.355
    val all by lazy { Station.all().filter { it.kind == Station.Kind.TERMINAL } }

    private val done = DoneList(17) { i, name -> if (PostGuard.wants<DoneBy>()) DoneBy(i, name).postAndCatch() }
    private var lastClicked = -1
    private var opened = -1
    private val window = TermWindow()

    fun isDone(i: Int): Boolean {
        if (!P3Sim.localSim) return done[i]
        val t = all[i]
        return (Fight.phase as? GoldorPhase)?.stations?.firstOrNull { it.kind == t.kind && it.section == t.section && it.label == t.label }?.done == true
    }

    // index of terminal n (role-set numbering) in section, -1 if none
    fun indexOf(section: Int, n: Int) = all.indexOfFirst { it.section == section && it.label == "T$n" }

    fun mark(i: Int, name: String? = null) {
        val was = i in all.indices && done[i]
        done.mark(i, name)
        if (!was && i in all.indices) Changed.postAndCatch()
    }

    // new P3/world (from TermInfo). Window kept: after rejoin your own line can be what starts P3
    fun reset() { done.clear(); Changed.postAndCatch() }

    fun of(e: Entity): Int {
        if (e !is ArmorStand) return -1
        return all.indexOfFirst { abs(e.x - it.at.x) < 0.01 && abs(e.z - it.at.z) < 0.01 && e.y > it.at.y - 0.5 && e.y < it.at.y + 0.1 }
    }

    // bottom-row block of each section door's barrier wall: S1->S2, S2->S3, S3->S4
    private val DOOR_PROBES = listOf(BlockPos(100, 115, 122), BlockPos(18, 115, 132), BlockPos(8, 115, 50))

    // live section from doors, no chat: Hypixel removes a door's 152 barriers in one tick (two max) once section over (last task + gate), 0-3t after chat, in all 225 section ends of 72 runs.
    // = 1 + doors open in order. Test not-barrier rather than air (head once placed in open door); loaded only (unloaded reads air)
    private fun doorSection(level: Level): Int {
        var s = 1
        for (p in DOOR_PROBES) {
            if (!level.isLoaded(p) || level.getBlockState(p).`is`(Blocks.BARRIER)) break
            s++
        }
        return s
    }

    internal fun isStrictlyNonP3Phase(phase: M7Phases, bossPhase: M7Phases): Boolean {
        val phaseOther = phase == M7Phases.P1 || phase == M7Phases.P2 || phase == M7Phases.P4 || phase == M7Phases.P5
        val bossOther = bossPhase == M7Phases.P1 || bossPhase == M7Phases.P2 || bossPhase == M7Phases.P4 || bossPhase == M7Phases.P5
        return (phaseOther && bossPhase != M7Phases.P3) || (bossOther && phase != M7Phases.P3)
    }

    internal fun resolveLiveSection(
        chat: Int,
        doneBound: Int,
        inP3: Boolean,
        progressRunning: Boolean,
        progressSection: Int,
        doorSec: Int,
        coreOpened: Boolean,
        nonP3Phase: Boolean = false,
    ): Int {
        if (coreOpened || nonP3Phase) return 0
        if (chat == 0 && doneBound == 0 && !inP3) return 0
        val base = maxOf(chat, doneBound, if (progressRunning) progressSection else 0, if (inP3) 1 else 0)
        return maxOf(base, doorSec).coerceIn(1, 4)
    }

    // section whose terminals open now, 0 when not running. On Hypixel chat count backed by world -> missed line / mid-P3 world reload can't hold it back
    fun liveSection(): Int {
        val chat = TermInfo.liveSection()
        if (P3Sim.localSim) return chat
        val level = mc.level ?: return 0
        val phase = DungeonUtils.getF7Phase()
        val bossPhase = com.engineerclient.dungeon.F7Boss.phase
        val nonP3 = isStrictlyNonP3Phase(phase, bossPhase)
        if (nonP3) return 0
        var doneBound = 0
        for (i in all.indices) if (done[i]) doneBound = maxOf(doneBound, all[i].section)
        val inP3 = phase == M7Phases.P3 || bossPhase == M7Phases.P3 || P3Progress.running
        return resolveLiveSection(chat, doneBound, inP3, P3Progress.running, P3Progress.section, doorSection(level), TermInfo.coreOpened, nonP3Phase = false)
    }

    private val STANDS = EntityTypeTest.forClass<Entity, ArmorStand>(ArmorStand::class.java)
    private val SEARCH by lazy { all.map { AABB(it.at.x - 0.1, it.at.y - 0.5, it.at.z - 0.1, it.at.x + 0.1, it.at.y + 0.1, it.at.z + 0.1) } }
    val stands = Array(17) { ArrayList<ArmorStand>(2) }
    var tracking = false
        private set

    fun inFight() = P3Sim.inSim || DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7

    // Where P3 events can come: superset of inFight() and getF7Phase() != Unknown. Gates P3 listeners off everywhere else.
    fun inF7Boss() = inFight() || LocationUtils.currentArea == Island.SinglePlayer

    private var wasInF7Boss = false

    private fun findStands() {
        val level = mc.level
        val phase = DungeonUtils.getF7Phase()
        val bossPhase = com.engineerclient.dungeon.F7Boss.phase
        tracking = level != null && inFight() && (P3Sim.inSim ||
            (!TermInfo.coreOpened && !isStrictlyNonP3Phase(phase, bossPhase) &&
                (TermInfo.liveSection() != 0 || P3Progress.running || phase == M7Phases.P3 || bossPhase == M7Phases.P3)))
        if (!tracking) { for (s in stands) s.clear(); return }
        for (i in all.indices) {
            stands[i].clear()
            level!!.getEntities(STANDS, SEARCH[i], { of(it) == i }, stands[i])
            if (!P3Sim.localSim && readsDone(stands[i])) mark(i)
        }
    }

    // stand load (position known) / name set: picked up at once, not at the next scan
    private fun loaded(e: Entity) {
        if (!tracking || e !is ArmorStand) return
        val i = of(e)
        if (i < 0) return
        if (e !in stands[i]) stands[i].add(e)
        if (!P3Sim.localSim && readsDone(stands[i])) mark(i)
    }

    // stands come/go w/ tracking range -> done remembered. Done = top stand drops 0.375 onto bottom's height (visible at any distance, unlike names) or reads "Terminal Active"; up to 1s late
    private fun readsDone(stands: List<ArmorStand>): Boolean {
        if (stands.any { it.customName?.string?.contains("Terminal Active") == true }) return true
        return stands.size >= 2 && stands.maxOf { it.y } - stands.minOf { it.y } < 0.1
    }

    private object Stands

    private val TITLE = Regex("^(Click in order!|Select all the .+ items!|What starts with: '.+'\\?|Correct all the panes!|Change all to same color!|Click the button on time!)$")

    // network thread, before other mods' channelRead0 hooks (TerminalTapMixin): Hypixel bundles terminal window w/ its sound
    @JvmStatic
    fun tap(packet: Packet<*>) {
        EngineerClient.safely("terminals tap") {
            if (packet is ClientboundBundlePacket) packet.subPackets().forEach(::read) else read(packet)
        }
    }

    private fun read(packet: Packet<*>) {
        when (packet) {
            is ClientboundOpenScreenPacket -> windowOpened(packet)
            is ClientboundContainerClosePacket -> if (window.closed(packet.containerId, ServerUtils.serverTicks.toInt())) mc.execute { mark(opened) }
            is ClientboundSystemChatPacket -> if (!packet.overlay()) {
                val t = P3Progress.parse(EventDispatcher.chatText(packet)) ?: return
                if (t.activated && t.kind == P3Progress.Kind.Terminal && window.line(ServerUtils.serverTicks.toInt())) mc.execute { mark(opened) }
            }
            else -> {}
        }
    }

    private fun windowOpened(packet: ClientboundOpenScreenPacket) {
        if (!TITLE.matches(packet.title.string)) return
        window.opened(packet.containerId)
        mc.execute { opened = lastClicked; TermOpenGuard.onTerminalOpened() }
    }

    private fun clicked(level: Level, e: Entity): InteractionResult {
        if (level.isClientSide) of(e).let { if (it >= 0) { lastClicked = it; if (PostGuard.wants<Clicked>()) Clicked(it).postAndCatch() } }
        return InteractionResult.PASS
    }

    fun install() {
        // area/sim flips don't all call SubscribeWhile.changed() (boss enter/leave does)
        ClientTickEvents.START_CLIENT_TICK.register {
            com.engineerclient.EngineerClient.safely("p3 terminals tick") {
                val now = inF7Boss()
                if (now != wasInF7Boss) { wasInF7Boss = now; SubscribeWhile.changed() }
            }
        }
        UseEntityCallback.EVENT.register { _, level, _, entity, _ -> clicked(level, entity) }
        AttackEntityCallback.EVENT.register { _, level, _, entity, _ -> clicked(level, entity) }
        run {
            onReceive<ClientboundOpenScreenPacket>(priority = 1000, ignoreCancelled = true) { windowOpened(this) }
            on<LevelEvent.Load> { lastClicked = -1; opened = -1 }
            on<P3Progress.Done> {
                if (!task.activated || task.kind != P3Progress.Kind.Terminal) return@on
                val name = task.name
                mark(if (name == mc.player?.name?.string) opened else TermProgress.lastTerminalOf(name.lowercase()) ?: -1, name)
            }
        }
        Stands.listen({ (TerminalSection.hitboxesOn || TerminalSection.tracerOn || TerminalSection.lastWarningOn || TerminalSection.stackAlertOn || (Terminals.enabled && Terminals.instantGui) || Terminals.termOpenOn) && inF7Boss() }, { tracking = false; for (s in stands) s.clear() }) {
            on<TickEvent.End> { EngineerClient.safely("terminal stands") { findStands() } }
            on<EntityEvent.Add> { loaded(entity) }
            on<EntityEvent.SetData> { loaded(entity) }
            on<BlockUpdateEvent> { if (tracking && pos in DOOR_PROBES) Changed.postAndCatch() }
        }
    }
}
