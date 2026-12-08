package com.engineerclient.splits

import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.Colors
import com.adm.utils.NameMemo
import com.adm.utils.render.text
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.texture
import com.engineerclient.DeadPlayers
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.Witherborn
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import java.util.Base64

object SplitTable {
    private val BLOOD_RIGHT = setOf(0, 1, 3)

    fun draw(mc: Minecraft, gfx: GuiGraphicsExtractor, lines: List<String>): Pair<Int, Int> {
        if (lines.isEmpty()) return 0 to 0
        if (lines.any { '\t' in it }) return table(mc, gfx, lines, right = BLOOD_RIGHT, barsFrom = Int.MAX_VALUE)
        var maxW = 0
        for (i in lines.indices) { gfx.text(lines[i], 0, i * 10, Colors.WHITE, shadow = true); maxW = maxOf(maxW, mc.font.width(lines[i])) }
        return maxW to lines.size * 10
    }

    fun scorecard(mc: Minecraft, gfx: GuiGraphicsExtractor, lines: List<String>) =
        if (lines.isEmpty()) 0 to 0 else table(mc, gfx, lines.map { if ('\t' in it) it else "$it\t" }, rightFirst = true, barsFrom = 1, bar = "§7|", firstBarAlways = true)

    private fun table(mc: Minecraft, gfx: GuiGraphicsExtractor, lines: List<String>, rightFirst: Boolean = false, barsFrom: Int = 2, bar: String = "§8|", firstBarAlways: Boolean = false, right: Set<Int> = emptySet()): Pair<Int, Int> {
        val rows = lines.map { it.split('\t') }; val cols = rows.maxOf { it.size }
        val widths = IntArray(cols); val cellW = IntArray(rows.size * cols)
        for (i in rows.indices) for (c in rows[i].indices) if (rows[i][c].isNotEmpty()) { val w = mc.font.width(rows[i][c]); cellW[i * cols + c] = w; widths[c] = maxOf(widths[c], w) }
        val space = mc.font.width(" "); val barW = mc.font.width("|"); val starts = IntArray(cols)
        for (c in 1 until cols) starts[c] = starts[c - 1] + widths[c - 1] + if (c < barsFrom) 0 else space * 2 + barW
        for (i in rows.indices) {
            val y = i * 10; if (firstBarAlways && cols > barsFrom) gfx.text(bar, starts[barsFrom] - space - barW, y, Colors.WHITE, shadow = true)
            for (c in rows[i].indices) if (rows[i][c].isNotEmpty()) {
                gfx.text(rows[i][c], if ((c == 0 && rightFirst) || c in right) starts[c] + widths[c] - cellW[i * cols + c] else starts[c], y, Colors.WHITE, shadow = true)
                if (c >= barsFrom && !(firstBarAlways && c == barsFrom)) gfx.text(bar, starts[c] - space - barW, y, Colors.WHITE, shadow = true)
            }
        }
        return maxOf(starts[cols - 1] + widths[cols - 1], if (firstBarAlways && cols > barsFrom) starts[barsFrom] else 0) to rows.size * 10
    }
}

class SplitRunCore(val tracker: SplitTracker, val subs: SubSplitTracker, val blood: BloodRunDetail, val dev: Boolean = false) {
    val barriers = ArrayList<Pair<Int, Int>>(); val cleared = ArrayList<Pair<Int, Int>>()
    val keysSeen = HashSet<Int>(); val crystalsSeen = HashSet<Int>(); val sectionDoor = IntArray(3)
    val necronTnt = ArrayDeque<Stamp>(); val bestsChecked = HashSet<String>(); private val bossWithers = ArrayList<WitherBoss>()
    var necronId: Int? = null; var necronDiedAt: Stamp? = null; var goldorAt: Pair<Int, Vec3>? = null; var goldorMoved = false; var watcherAt: Pair<Int, Vec3>? = null
    private val stormTag = NameMemo({ it.string.contains("Storm") }); private val necronTag = NameMemo({ it.string.contains("Necron") })
    private val goldorTag = NameMemo({ it.string.contains("Goldor") }); private val keyName = NameMemo({ it.string.contains("Wither Key") || it.string.contains("Blood Key") })

    fun reset() {
        tracker.reset(); subs.reset(); blood.reset(); bestsChecked.clear()
        goldorAt = null; goldorMoved = false; necronId = null; necronDiedAt = null; watcherAt = null
        barriers.clear(); cleared.clear(); keysSeen.clear(); crystalsSeen.clear(); necronTnt.clear(); sectionDoor.fill(0)
        stormTag.clear(); necronTag.clear(); goldorTag.clear(); keyName.clear()
    }

    fun open(label: String) = tracker.counting(label)
    fun bloodHash(hideInBoss: Boolean) = if (hideInBoss && DungeonUtils.inBoss) 0L else EngineerHudCache.countWhile(blood.active) { if (blood.over) 1L else 0L }
    fun isTeammate(name: String, me: Player?) = me?.name?.string == name || DungeonUtils.dungeonTeammates.any { it.name == name }

    fun aliveNames(me: Player?): List<String> {
        val meName = me?.name?.string; val mates = DungeonUtils.dungeonTeammates; val out = ArrayList<String>(mates.size + 1)
        for (m in mates) if (!m.isDead && m.name !in out) out += m.name
        if (meName != null && mates.none { it.name == meName } && meName !in out) out += meName
        return out
    }

    fun nearestTeammate(level: ClientLevel?, me: Player?, x: Double, y: Double, z: Double): String? {
        level ?: return null; var best: String? = null; var bestD = Double.MAX_VALUE
        for (p in level.players()) if (isTeammate(p.name.string, me)) { val d = p.distanceToSqr(x, y, z); if (d < bestD) { bestD = d; best = p.name.string } }
        return best
    }

    fun everyoneInCore(level: ClientLevel): Boolean? {
        var any = false; var unseen = false
        for (mate in DungeonUtils.dungeonTeammates) {
            if (DeadPlayers.isDead(mate)) continue; any = true
            val p = mate.entity ?: level.players().firstOrNull { it.name.string == mate.name }
            if (p == null) { unseen = true; continue }; if (!F7Boss.inCore(p.x, p.y, p.z)) return false
        }
        return if (!any) false else if (unseen) null else true
    }

    fun bossWither(level: ClientLevel, name: String, me: Player?): WitherBoss? {
        val memo = when (name) { "Storm" -> stormTag; "Necron" -> necronTag; else -> goldorTag }
        var tag: Entity? = null; val withers = bossWithers; withers.clear()
        for (e in level.entitiesForRendering()) {
            if (e is WitherBoss) { if (Witherborn.isBoss(e)) withers += e; continue }
            if (tag == null && e is ArmorStand && e.customName?.let { memo[e, it] } == true) tag = e
        }
        val anchor = tag ?: me ?: return null.also { withers.clear() }
        var best: WitherBoss? = null; var bestD = 0.0
        for (e in withers) { val d = e.distanceToSqr(anchor); if (best == null || d < bestD) { best = e; bestD = d } }
        withers.clear(); return best
    }

    fun onBlockUpdate(pos: BlockPos, old: BlockState, updated: BlockState, now: Stamp) {
        if (blood.active) { if (updated.block == Blocks.BARRIER && old.block != Blocks.BARRIER) barriers += pos.x to pos.z else if (old.block == Blocks.BARRIER && updated.isAir) cleared += pos.x to pos.z }
        if (old.block == Blocks.BARRIER && updated.isAir && open(SplitTracker.TERMS)) for (i in SECTION_DOORS.indices) if (pos.x in SECTION_DOORS[i].first && pos.z in SECTION_DOORS[i].second) { sectionDoor[i]++; break }
        if (updated.block == Blocks.BEDROCK && pos.x == 73 && pos.y == 221 && pos.z == 73 && open(SplitTracker.MAXOR)) subs.onMaxorKilled(now)
    }

    fun onTickEnd(
        level: ClientLevel, me: Player?, serverTicks: Int, at: Stamp, handleTick: Int?, watchWatcher: Boolean, watchGoldor: Boolean,
        onStorm: (Double, Double, Double) -> Unit, onNecronDist: (Double) -> Unit, onAllInCore: () -> Unit,
        onCoreUnseen: () -> Unit, onGoldorMoved: (Stamp) -> Unit, onWatcherMoved: (Stamp, Double) -> Unit, onWatcherUnseen: () -> Unit,
    ) {
        fun room(x: Int, z: Int) = if (x !in 0..5 || z !in 0..5) null else DungeonScan.tiles[x + z * 6].room?.let { r -> BloodRunDetail.MapRoom(System.identityHashCode(r).toString(), r.name ?: return@let null, r.type == RoomType.FAIRY, r.type == RoomType.ENTRANCE) }
        if (barriers.size >= DoorBlocks.DOOR_BLOCKS) for (d in DoorBlocks.doors(barriers)) blood.onDoorStart(at, room(d.a.first, d.a.second), room(d.b.first, d.b.second))
        if (cleared.size >= DoorBlocks.DOOR_BLOCKS) for (d in DoorBlocks.doors(cleared)) blood.onDoorDown(at, room(d.a.first, d.a.second), room(d.b.first, d.b.second))
        barriers.clear(); cleared.clear()
        for (i in sectionDoor.indices) { if (sectionDoor[i] >= 100) subs.onSectionDoor(at, i + 1); sectionDoor[i] = 0 }
        if (open(SplitTracker.STORM)) bossWither(level, "Storm", me)?.positionCodec?.base?.let { subs.onStormPosition(at, it.x, it.y, it.z); onStorm(it.x, it.y, it.z) }
        if (open(SplitTracker.NECRON)) bossWither(level, "Necron", me)?.let { necronId = it.id; val d = it.positionCodec.base.distanceTo(NECRON_MID); subs.onNecronPosition(at, d); onNecronDist(d) }
        if (blood.active) for (e in level.entitiesForRendering()) if (e is ArmorStand && e.id !in keysSeen) e.customName?.let { if (keyName[e, it]) { keysSeen += e.id; blood.onKeySpawned(at, me?.distanceTo(e)?.toDouble() ?: 0.0) } }
        val inCore = if (subs.watchingCore || open(SplitTracker.GOLDOR)) everyoneInCore(level) else false
        if (inCore == true) onAllInCore() else if (inCore == null) onCoreUnseen()
        if (open(SplitTracker.GOLDOR) && watchGoldor) {
            if (!goldorMoved) {
                val gAt = goldorAt ?: bossWither(level, "Goldor", me)?.let { (it.id to it.position()).also { p -> goldorAt = p }; null }
                if (gAt != null) {
                    val e = level.getEntity(gAt.first); if (e == null) goldorAt = null
                    else { val d = e.position().distanceTo(gAt.second); if (d > 8) goldorAt = e.id to e.position() else if (d > 0.1) { if (inCore == null) onGoldorMoved(at); goldorMoved = true } }
                }
            }
        } else goldorAt = null
        if (open(SplitTracker.BLOOD) && watchWatcher && handleTick != null) {
            val prev = watcherAt; val e = prev?.let { level.getEntity(it.first) } ?: level.entitiesForRendering().firstOrNull { it is net.minecraft.world.entity.monster.zombie.Zombie && isWatcherHead(it) }
            if (e == null) { watcherAt = null; if (serverTicks - handleTick >= 200) onWatcherUnseen() }
            else { watcherAt = e.id to e.position(); if (prev != null && prev.first == e.id && serverTicks - handleTick >= 45 && e.position().distanceTo(prev.second) > 0.001) onWatcherMoved(at, me?.distanceTo(e)?.toDouble() ?: 0.0) }
        }
    }

    inline fun onEntityAdd(e: Entity, level: ClientLevel?, me: Player?, at: Stamp, onPlacedCrystal: (String?) -> Unit, onNecronDead: (Stamp) -> Unit, onBloodMob: (Player) -> Unit) {
        when {
            e is EndCrystal && open(SplitTracker.MAXOR) && crystalsSeen.add(e.id) -> if (e.y >= 231) subs.onTopCrystal(at) else onPlacedCrystal(nearestTeammate(level, me, e.x, e.y, e.z))
            e is PrimedTnt && open(SplitTracker.NECRON) -> { necronTnt.addLast(at); while (necronTnt.first().tick < at.tick - 1) necronTnt.removeFirst(); if (necronTnt.size >= 3) { val first = necronTnt.first(); necronTnt.clear(); onNecronDead(first) } }
            e is Player && open(SplitTracker.BLOOD) && !isTeammate(e.name.string, me) -> onBloodMob(e)
        }
    }

    inline fun onEntityRemove(e: Entity, me: Player?, at: Stamp, onNecronDead: (Stamp) -> Unit, onMaxorGone: (Double) -> Unit) {
        val d = me?.distanceTo(e)?.toDouble() ?: 0.0
        if (e is WitherBoss && open(SplitTracker.NECRON) && e.id == necronId && d <= 48) onNecronDead(Stamp(at.realMs - 1000L, at.tick - 20))
        if (Witherborn.isBoss(e) && open(SplitTracker.MAXOR)) { if (d <= 48) subs.onMaxorDead(at); onMaxorGone(d) }
    }

    private fun isWatcherHead(e: Entity): Boolean {
        val tex = (e as? LivingEntity)?.getItemBySlot(EquipmentSlot.HEAD)?.texture ?: return false
        val decoded = runCatching { String(Base64.getDecoder().decode(tex)) }.getOrNull() ?: return false
        return WATCHER_SKINS.any { it in decoded }
    }

    inline fun recordSplitBests(keepsTimes: Boolean, onWhole: (floor: String, id: String, value: Long, ms: Long, ticks: Long) -> Unit) {
        val floor = DungeonUtils.floor?.name?.takeIf { it == "F7" || it == "M7" } ?: return; if (!keepsTimes) return
        val splits = tracker.splits()
        for (i in splits.indices) {
            val split = splits[i]; val stop = split.stop ?: continue; val next = splits.getOrNull(i + 1)
            if (floor == "M7" && split.label == SplitTracker.NECRON && next?.label != SplitTracker.DRAGONS) continue
            if (!bestsChecked.add(split.label)) continue
            val order = SplitPace.ALL.indexOf(split.label)
            val whole = if (next != null) SplitPace.ALL.indexOf(next.label) == order + 1 else split.label == SplitTracker.DRAGONS || (floor == "F7" && split.label == SplitTracker.NECRON)
            val id = SplitPace.SPLIT_IDS[split.label] ?: continue; if (!whole) continue
            val ms = stop.realMs - split.start.realMs; val ticks = (stop.tick - split.start.tick).toLong()
            onWhole(floor, id, SubSplitGrades.value(id, ms, ticks, dev = dev), ms, ticks)
        }
    }

    fun pace(now: Stamp, target: (String) -> SplitPace.Clocks?): SplitPace.Clocks? {
        if (DungeonUtils.floor?.name != "F7") return null
        val splits = tracker.splits().ifEmpty { return null }
        return SplitPace.pace(splits, { l -> subs.forSplit(l).zip(subs.idsForSplit(l)) { s, id -> SplitPace.Sub(id, s) } }, now, target, dev)
    }

    fun validBest(id: String, best: Long?, floor: String?) = best?.takeIf { SubSplitGrades.canBeBest(id, it, floor, dev) }
    fun lag(now: Stamp) = tracker.splits().takeIf { it.isNotEmpty() }?.let { SplitPace.lag(it, now) }

    companion object {
        const val GOLDOR_GO = 0.25; val NECRON_MID = Vec3(54.0, 66.0, 76.0)
        private val SECTION_DOORS = listOf(92..108 to 120..125, 15..20 to 124..140, 0..16 to 47..52)
        private val WATCHER_SKINS = listOf("5662b6fb4b8b", "2739d7f4e66a", "bf6e1e7ed365", "4cec40008e1c", "b37dd18b5983", "f5f0d78fe38d", "51967db5e319", "9fd61e8055f6", "e5c1dc47a04c")
    }
}
