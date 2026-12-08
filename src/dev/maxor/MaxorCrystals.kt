package com.devgineerclient.maxor

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.*
import com.devgineerclient.DevgineerClient
import com.engineerclient.misc.Witherborn
import com.engineerclient.party.PartyChat
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs

object MaxorCrystals : Module(
    name = "Maxor Crystals", key = null, category = Category.custom("Devgineer Client", 860, 10),
    description = "F7 P1: how many server ticks each energy crystal took to place, cycle by cycle, and which laser check that made.",
) {
    private val chatReport by BooleanSetting("Chat Report", true, desc = "A line in your chat for each crystal cycle, when the laser fires (or the phase ends without it).")
    private val showPlacers by BooleanSetting("Show Placers", true, desc = "Who placed each crystal: the crystal picker nearest the pylon a few ticks after it appeared. A guess.")
    private val showPicks by BooleanSetting("Show Pickups", true, desc = "When each crystal was picked up, in the cycles after the first.").withDependency { chatReport }
    private val phaseSummary by BooleanSetting("Phase Summary", true, desc = "At Storm's first line: the whole phase in ticks - first hit after the beacon, ticks between hits, kill after the last hit, Storm after the kill.")
    private val partyReport by BooleanSetting("Party Report", false, desc = "Also sends each cycle's crystal times, and the phase summary, to party chat.")
    private var switchedOn by BooleanSetting("Switched On", false, desc = "").hide()
    fun enableByDefault() { if (!switchedOn) { switchedOn = true; if (!enabled) toggle(); ModuleManager.saveConfigurations() } }

    enum class Side { W, E }
    private enum class From { PYLONS_OPEN, CRYSTALS_BACK, MAXOR_START }
    private class Report(val cycle: Int, val from: From, val placed: Map<Side, Int>, val placedAt: Map<Side, Int>, val picked: List<Pair<String, Int>>, val readyFor: Int?, val hitAt: Int?, val best: Int?, val next: Int?)
    private class Phase(val total: Int, val firstHitAfterBeacon: Int?, val hitGaps: List<Int>, val killAfterHit: Int?, val stormAfterKill: Int?)
    private class Cycle(val index: Int, val hitBefore: Int?) { var back: Int? = null; val placed = LinkedHashMap<Side, Int>(); val picked = ArrayList<Pair<String, Int>>(); var reported = false }

    private class CrystalCycles(private val onCycle: (Report) -> Unit, private val onPhase: (Phase) -> Unit) {
        private var start: Int? = null; private var open: Int? = null; private var beacon: Int? = null; private var kill: Int? = null
        private val hits = ArrayList<Int>(); private val cycles = ArrayList<Cycle>(); private val current get() = cycles.lastOrNull()
        fun start(tick: Int) { start = tick; open = null; beacon = null; kill = null; hits.clear(); cycles.clear(); cycles += Cycle(1, null) }
        val cycle get() = current?.index ?: 0; fun pickers() = current?.picked?.map { it.first } ?: emptyList()
        fun slotCleared(tick: Int) { if (open == null && beacon == null) open = tick - 1 }
        fun beacon(tick: Int) { if (beacon == null) beacon = tick }
        fun crystalsBack(tick: Int) { current?.let { if (it.index > 1 && it.back == null) it.back = tick } }
        fun picked(name: String, tick: Int) { current?.picked?.add(name to tick) }
        fun placed(side: Side, tick: Int) { current?.let { if (side !in it.placed) it.placed[side] = tick } }
        fun kill(tick: Int) { if (kill == null) kill = tick }
        fun hit(tick: Int) { if (start == null || kill != null || (hits.isNotEmpty() && tick - hits.last() < 30)) return; current?.let { if (it.placed.isNotEmpty()) report(it, tick) else it.reported = true }; hits += tick; cycles += Cycle(cycles.size + 1, tick) }
        fun end(storm: Int?) { val s = start ?: return; current?.let { if (!it.reported && it.placed.isNotEmpty()) report(it, null) }; if (storm != null) { val b = beacon ?: open?.plus(40); onPhase(Phase(storm - s, if (b != null && hits.isNotEmpty()) hits[0] - b else null, hits.zipWithNext { a, c -> c - a }, kill?.let { k -> hits.lastOrNull { it <= k }?.let { k - it } }, kill?.let { storm - it })) }; start = null }
        private fun report(c: Cycle, hitTick: Int?) {
            c.reported = true; val first = c.index == 1; val anchor: Int; val ref: Int; val from: From; val base: Int?
            if (first) { val o = open ?: beacon?.minus(40); if (o != null) { anchor = o; ref = o; from = From.PYLONS_OPEN } else { anchor = start!!; ref = start!!; from = From.MAXOR_START }; base = beacon ?: open?.plus(40) }
            else { anchor = c.hitBefore!!; ref = c.back ?: (anchor + 40); from = From.CRYSTALS_BACK; base = anchor }
            val ready = if (c.placed.size == 2 && base != null) { val v = c.placed.values.max() + 29 - anchor; maxOf(anchor + (if (v <= 0) 0 else ((v + 9) / 10) * 10), base) - base } else null
            val bestCheck = if (first) base else base?.plus(70)
            onCycle(Report(c.index, from, c.placed.mapValues { it.value - ref }, HashMap(c.placed), if (first) emptyList() else c.picked.map { it.first to it.second - ref }, ready, if (hitTick != null && base != null) hitTick - base else null, bestCheck?.let { it - 29 - ref }, bestCheck?.let { it + 10 - 29 - ref }))
        }
    }

    private val PICKED = Regex("""^(\w+) picked up an Energy Crystal!$"""); private val CONTROL_CODES = Regex("§.")
    private val PYLONS = mapOf(Side.W to doubleArrayOf(52.5, 224.0, 41.5), Side.E to doubleArrayOf(94.5, 224.0, 41.5))
    private val SLOT = BlockPos(73, 221, 73); private val SLOT_TOP = BlockPos(73, 222, 73)
    @Volatile private var ticks = 0; private var model: CrystalCycles? = null; private val withers = HashSet<Int>(); private val health = HashMap<Int, Float>()
    private data class Pending(val cycle: Int, val side: Side, val tick: Int, val pickers: List<String>)
    private val pending = ConcurrentLinkedQueue<Pending>(); private val placers = HashMap<Pair<Int, Side>, String>()

    init { on<TickEvent.End> { val now = ticks; while (true) { val p = pending.peek()?.takeIf { now >= it.tick + 3 } ?: break; pending.poll(); DevgineerClient.safely("maxor crystals placer") { nearest(p.side, p.pickers)?.let { placers[p.cycle to p.side] = it } } } } }
    fun tap(packet: Packet<*>) { if (enabled) DevgineerClient.safely("maxor crystals tap") { collect(packet, false) } }

    private fun collect(p: Packet<*>, inBundle: Boolean) {
        when (p) {
            is ClientboundBundlePacket -> p.subPackets().forEach { collect(it, true) }
            is ClientboundPingPacket -> if (p.id != 0 && !inBundle) ticks++
            is ClientboundLoginPacket, is ClientboundRespawnPacket -> { model?.end(null); model = null; withers.clear(); health.clear() }
            is ClientboundSystemChatPacket -> if (!p.overlay) p.content.string.let { chat(if (it.indexOf('§') < 0) it else it.replace(CONTROL_CODES, "")) }
            is ClientboundAddEntityPacket -> { if (p.type == EntityTypes.WITHER && !Witherborn.onSpawn(p.id, p.x, p.y, p.z)) withers += p.id; val m = model ?: return; if (p.type != EntityTypes.END_CRYSTAL) return; if (p.y > 231) { m.crystalsBack(ticks); return }; val side = PYLONS.entries.firstOrNull { (_, c) -> abs(p.x - c[0]) < 1.5 && abs(p.z - c[2]) < 1.5 }?.key ?: return; m.placed(side, ticks); pending += Pending(m.cycle, side, ticks, m.pickers()) }
            is ClientboundSetEntityDataPacket -> { val m = model ?: return; if (p.id() !in withers) return; val hp = p.packedItems().firstOrNull { it.id() == 9 }?.value() as? Float ?: return; if (hp >= 500f && (health.put(p.id(), hp) ?: 0f) < 500f) m.hit(ticks) }
            is ClientboundBlockUpdatePacket -> block(p.pos, p.blockState); is ClientboundSectionBlocksUpdatePacket -> p.runUpdates(::block)
        }
    }
    private fun block(pos: BlockPos, state: BlockState) { val m = model ?: return; if (pos == SLOT || pos == SLOT_TOP) when { state.isAir -> m.slotCleared(ticks); state.block == Blocks.BEACON && pos == SLOT -> m.beacon(ticks); state.block == Blocks.BEDROCK && pos == SLOT -> m.kill(ticks) } }
    private fun chat(text: String) {
        when (text) {
            "[BOSS] Maxor: WELL! WELL! WELL! LOOK WHO'S HERE!" -> { health.clear(); pending.clear(); DevgineerClient.mc.execute { placers.clear() }; model = CrystalCycles(::onCycle, ::onPhase).also { it.start(ticks) } }
            "[BOSS] Storm: Pathetic Maxor, just like expected." -> { model?.end(ticks); model = null }
            else -> model?.let { m -> PICKED.matchEntire(text)?.let { m.picked(it.groupValues[1], ticks) } }
        }
    }
    private fun onCycle(r: Report) = DevgineerClient.mc.execute {
        DevgineerClient.safely("maxor crystals report") {
            r.placedAt.keys.forEach { side -> if ((r.cycle to side) !in placers) nearest(side, emptyList())?.let { placers[r.cycle to side] = it } }
            val from = when (r.from) { From.PYLONS_OPEN -> "from pylons open"; From.CRYSTALS_BACK -> "from crystals back"; From.MAXOR_START -> "from Maxor's first line" }
            val sides = Side.entries.filter { it in r.placed }; val coloured = sides.joinToString(" §7| ") { side -> val t = r.placed.getValue(side); val c = when { r.best != null && t <= r.best -> "§a"; r.next != null && t <= r.next -> "§e"; else -> "§c" }; "§f$side${if (showPlacers) placers[r.cycle to side]?.let { " §b$it" } ?: "" else ""} $c+$t" }
            val picks = if (showPicks && r.picked.isNotEmpty()) " §8(picked ${r.picked.joinToString(", ") { "+${it.second}" }})" else ""; val missing = if (sides.size < 2) " §7| §c${Side.entries.first { it !in r.placed }} never placed" else ""
            val first = r.cycle == 1; fun check(v: Int) = if (first) (if (v == 0) "the beacon" else "beacon+$v") else "+$v"
            val line = "§dCrystals ${r.cycle} §8$from§7: $coloured$missing$picks${r.readyFor?.let { "§7 → ready for §f${check(it)}" } ?: ""}${r.hitAt?.let { " §7· hit §f${check(it)}" } ?: if (r.readyFor != null) " §7· §cno hit" else ""}${r.best?.let { " §8(${if (first) "the beacon" else "+70"}: both by +$it)" } ?: ""}"
            if (chatReport) DevgineerClient.msg(line); if (partyReport) PartyChat.say(line.replace(CONTROL_CODES, "").replace("→", "->").replace("·", "|"))
        }
    }
    private fun onPhase(p: Phase) = DevgineerClient.mc.execute {
        DevgineerClient.safely("maxor crystals phase") {
            val parts = buildList { p.firstHitAfterBeacon?.let { add("first hit beacon+$it") }; if (p.hitGaps.isNotEmpty()) add("hits ${p.hitGaps.joinToString(", ") { "+$it" }}"); p.killAfterHit?.let { add("kill +$it") }; p.stormAfterKill?.let { add("Storm kill+$it" + if (it > 62) " (waited for someone to drop into his arena)" else "") } }
            val line = "§dMaxor §f${p.total}t §8(${String.format(Locale.ROOT, "%.2f", p.total / 20.0)}s at 20 TPS)§7: ${parts.joinToString(" · ")}"
            if (phaseSummary) DevgineerClient.msg(line); if (partyReport) PartyChat.say(line.replace(CONTROL_CODES, "").replace("·", "|"))
        }
    }
    private fun nearest(side: Side, pickers: List<String>): String? { val c = PYLONS.getValue(side); val players = DevgineerClient.mc.level?.players() ?: return null; return players.filter { it.name.string in pickers }.ifEmpty { players }.minByOrNull { it.distanceToSqr(c[0], c[1], c[2]) }?.takeIf { it.distanceToSqr(c[0], c[1], c[2]) < 36.0 }?.name?.string }
}
