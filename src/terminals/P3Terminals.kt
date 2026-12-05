package com.engineerclient.terminals

import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.p3sim.Fight
import com.engineerclient.p3sim.GoldorPhase
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.p3sim.Station
import com.engineerclient.party.TermProgress
import com.engineerclient.practice.TermInfo
import com.adm.events.EventDispatcher
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.Event
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.utils.ServerUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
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

/** Hypixel closing your terminal's window as a terminal is activated: the one you had open is done, whoever did it. */
internal class TermWindow {
    private var open = -1
    private var closedAt = NEVER
    private var lineAt = NEVER

    fun opened(id: Int) { open = id; closedAt = NEVER }

    /** True if that made it done; so does [line]. They come in either order, at most a tick apart. */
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

/** Which terminals are done, and by whom once that's known: each is told once, whatever says it first. */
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

/** P3's 17 terminals, by their index in [all]: which one you have, which are done, and the section that's live. Game thread. */
object P3Terminals {
    /** A terminal is done and [name] did it. */
    class DoneBy(val terminal: Int, val name: String) : Event

    /**
     * As the P3 Sim places them (Hypixel's stand spots): Hypixel's "Inactive Terminal" stand spawns on [Station.at] and
     * settles 0.02 above it, its "CLICK HERE" stand 0.355 below it.
     */
    val all by lazy { Station.all().filter { it.kind == Station.Kind.TERMINAL } }

    private val done = DoneList(17) { i, name -> DoneBy(i, name).postAndCatch() }
    private var lastClicked = -1
    /** The terminal clicked last as a window opened: that window's. */
    private var opened = -1
    private val window = TermWindow()

    fun isDone(i: Int): Boolean {
        if (!P3Sim.localSim) return done[i]
        val t = all[i]
        return (Fight.phase as? GoldorPhase)?.stations?.firstOrNull { it.kind == t.kind && it.section == t.section && it.label == t.label }?.done == true
    }

    fun mark(i: Int, name: String? = null) = done.mark(i, name)

    /** A new P3 or world. From [TermInfo]. Your window stays: after a rejoin your own line can be what starts P3. */
    fun reset() = done.clear()

    /** The terminal whose stand [e] is, or -1. */
    fun of(e: Entity): Int {
        if (e !is ArmorStand) return -1
        return all.indexOfFirst { abs(e.x - it.at.x) < 0.01 && abs(e.z - it.at.z) < 0.01 && e.y > it.at.y - 0.5 && e.y < it.at.y + 0.1 }
    }

    // ------------------------------------------------------------------ the live section

    /** A block in the bottom row of each section door's barrier wall: S1→S2, S2→S3, S3→S4. */
    private val DOOR_PROBES = listOf(BlockPos(100, 115, 122), BlockPos(18, 115, 132), BlockPos(8, 115, 50))

    /**
     * The live section by the doors, without chat: Hypixel takes a door's 152 barriers away in one tick (two at most)
     * once its section is over (last task and gate both in), in all 225 section ends of 72 recorded runs, 0-3 ticks after
     * the chat says so. 1 + the doors open, in order. Not barrier rather than air (a head was once placed in an open
     * one), and only loaded (an unloaded chunk reads as air).
     */
    private fun doorSection(level: Level): Int {
        var s = 1
        for (p in DOOR_PROBES) {
            if (!level.isLoaded(p) || level.getBlockState(p).`is`(Blocks.BARRIER)) break
            s++
        }
        return s
    }

    /**
     * The section whose terminals open now, 0 while terminals don't run. On Hypixel the chat count is backed by the world,
     * so a missed line or a world reload mid-P3 can't hold it back.
     */
    fun liveSection(): Int {
        val chat = TermInfo.liveSection()
        if (P3Sim.localSim) return chat
        val level = mc.level ?: return 0
        var doneBound = 0
        for (i in all.indices) if (done[i]) doneBound = maxOf(doneBound, all[i].section)
        return if (TermInfo.coreOpened || chat == 0 && doneBound == 0) 0 else maxOf(chat, doneBound, doorSection(level))
    }

    // ------------------------------------------------------------------ the stands

    private val STANDS = EntityTypeTest.forClass<Entity, ArmorStand>(ArmorStand::class.java)
    private val SEARCH by lazy { all.map { AABB(it.at.x - 0.1, it.at.y - 0.5, it.at.z - 0.1, it.at.x + 0.1, it.at.y + 0.1, it.at.z + 0.1) } }
    /** Each terminal's stands, found once a tick. */
    val stands = Array(17) { ArrayList<ArmorStand>(2) }
    /** In the boss or the sim, and in P3 unless the chat already says so. */
    var tracking = false
        private set

    fun inFight() = P3Sim.inSim || DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7

    private fun findStands() {
        val level = mc.level
        tracking = level != null && inFight() && (P3Sim.inSim ||
            !TermInfo.coreOpened && (TermInfo.liveSection() != 0 || DungeonUtils.getF7Phase() == M7Phases.P3))
        if (!tracking) { for (s in stands) s.clear(); return }
        for (i in all.indices) {
            stands[i].clear()
            level!!.getEntities(STANDS, SEARCH[i], { of(it) == i }, stands[i])
            if (!P3Sim.localSim && readsDone(stands[i])) mark(i)
        }
    }

    /**
     * Hypixel's stands come and go with tracking range, so a done one is remembered. Done: the top stand drops 0.375 onto
     * the bottom one's height (at any distance, unlike the names), or reads "Terminal Active", up to a second late.
     */
    private fun readsDone(stands: List<ArmorStand>): Boolean {
        if (stands.any { it.customName?.string?.contains("Terminal Active") == true }) return true
        return stands.size >= 2 && stands.maxOf { it.y } - stands.minOf { it.y } < 0.1
    }

    private object Stands

    // ------------------------------------------------------------------ your window

    private val TITLE = Regex("^(Click in order!|Select all the .+ items!|What starts with: '.+'\\?|Correct all the panes!|Change all to same color!|Click the button on time!)$")

    // Network thread, ahead of other mods' channelRead0 hooks (TerminalTapMixin): Hypixel bundles a terminal's window with its sound.
    @JvmStatic
    fun tap(packet: Packet<*>) {
        EngineerClient.safely("terminals tap") {
            if (packet is ClientboundBundlePacket) packet.subPackets().forEach(::read) else read(packet)
        }
    }

    private fun read(packet: Packet<*>) {
        when (packet) {
            is ClientboundOpenScreenPacket -> windowOpened(packet)
            is ClientboundContainerClosePacket -> if (window.closed(packet.containerId, ServerUtils.serverTicks)) mc.execute { mark(opened) }
            is ClientboundSystemChatPacket -> if (!packet.overlay()) {
                val t = P3Progress.parse(EventDispatcher.chatText(packet)) ?: return
                if (t.activated && t.kind == P3Progress.Kind.Terminal && window.line(ServerUtils.serverTicks)) mc.execute { mark(opened) }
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
        if (level.isClientSide) of(e).let { if (it >= 0) lastClicked = it }
        return InteractionResult.PASS
    }

    fun install() {
        UseEntityCallback.EVENT.register { _, level, _, entity, _ -> clicked(level, entity) }
        AttackEntityCallback.EVENT.register { _, level, _, entity, _ -> clicked(level, entity) }
        listen {
            onReceive<ClientboundOpenScreenPacket>(priority = 1000, ignoreCancelled = true) { windowOpened(this) }
            on<LevelEvent.Load> { lastClicked = -1; opened = -1 }
            on<P3Progress.Done> {
                if (!task.activated || task.kind != P3Progress.Kind.Terminal) return@on
                val name = task.name
                mark(if (name == mc.player?.name?.string) opened else TermProgress.lastTerminalOf(name.lowercase()) ?: -1, name)
            }
        }
        Stands.listen({ TerminalSection.hitboxesOn || TerminalSection.lastWarningOn || TerminalSection.stackAlertOn || (Terminals.enabled && Terminals.instantGui) || Terminals.termOpenOn }, { tracking = false; for (s in stands) s.clear() }) {
            on<TickEvent.End> { EngineerClient.safely("terminal stands") { findStands() } }
        }
    }
}
