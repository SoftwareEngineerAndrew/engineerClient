package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod.mc
import com.adm.events.BlockUpdateEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.RoomEnterEvent
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.Attribution
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.Pairing
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.Sound
import com.adm.features.impl.dungeon.puzzlesolvers.BeamsRules.Verdict
import com.adm.utils.*
import com.adm.utils.Color.Companion.multiplyAlphaRgba
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.textDim
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.monster.Guardian
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// Creeper Beams: the solution drawn, and the wrong-hit blocker. The solution list is every lantern pair seen staying in recorded
// runs (BeamsRules has the rules and their data). The blocker keeps every selection the server may hold for us (BeamsTracker):
// a sound proven ours tells it exactly, a hit of ours whose effect we could not see widens it, and hits still untold (in the air,
// or waiting for their sound) are added when a hit is judged (BeamsRules.reach). A hit is blocked only when it is wrong from every
// one of those selections (it selects a lantern every free lantern is known wrong with, or links a pair seen turning back), and for
// a bow along every line within the server's arrow spread. Re-hitting the selection, a partner not known wrong, and a beam already
// up are never blocked.
// Main thread only, every input in packet order (sounds: ServerSoundMixin; blocks, chunks, entities, tick markers: their own
// handlers; world drawing: Fabric's COLLECT_SUBMITS on the same thread).
object BeamsSolver {
    private const val ROOM = "Creeper Beams"

    // rows carry evidence counts and a pWrong fraction (tools/beams/beams_derive.py): numbers, not ints
    private class PairsFile(
        val source: String? = null, val rooms: Int = 0, val missRate: Double = 0.0, val missRateLinks: Int = 0,
        val priorWrong: Double = 0.0, val maxPWrong: Double = 0.0,
        val lanterns: List<List<Number>> = emptyList(), val valid: List<List<Number>> = emptyList(), val wrong: List<List<Number>> = emptyList(),
        val maybe: List<List<Number>> = emptyList(), val decoy: List<List<Number>> = emptyList(),
    )

    private val file: PairsFile = JsonResourceLoader.loadJson(Identifier.fromNamespaceAndPath("engineerclient", "puzzles/creeper-beams-pairs.json")) ?: PairsFile()
    private val data: BeamsData = BeamsData.parse(file.lanterns.orEmpty(), file.valid.orEmpty(), file.wrong.orEmpty(), file.maybe.orEmpty())
    private val n = data.lanterns.size
    // the pair up when the room starts: turns back when hit, not 24 ticks after
    private val decoyA = file.decoy.firstOrNull()?.let { data.indexOf(BlockPos(it[0].toInt(), it[1].toInt(), it[2].toInt())) } ?: -1
    private val decoyB = file.decoy.firstOrNull()?.let { data.indexOf(BlockPos(it[3].toInt(), it[4].toInt(), it[5].toInt())) } ?: -1

    // ---- numbers from data or source (all on the Beams Debug Hud)
    // Hypixel's ownerless side arrows spawn 0, 3-6 or 9-11 server ticks after their click's main arrow, within 0.525 blocks of its
    // spawn (lossless captures, 49,600 side arrows; past 11 ticks <= 6 per tick are chance matches, past 0.55 blocks ~10 per 0.05 bin)
    private const val SIDE_TICKS = 11
    private const val SIDE_DIST = 0.55
    private const val SIDE_DIST_SQ = SIDE_DIST * SIDE_DIST
    // a link turns its two lanterns in the same tick or one apart (76 of 76 links: hit lantern +0/+1, other end +1)
    private const val LINK_SPREAD = 1
    // a wrong pair turns back 24 ticks after it formed (d3a46a 39623 -> 39647); later than this + the link spread = it stayed
    private const val REVERT_TICKS = 24
    // the puzzle is done at the fourth solution beam (tab "Completed" 30-48 ticks after it in every recorded room)
    private const val BEAMS = 4
    // vanilla's own slack for a block action's reach check (ServerGamePacketListenerImpl: isWithinBlockInteractionRange(pos, 1.0))
    private const val REACH_SLACK = 1.0
    // vanilla sends a sound of volume <= 1 to players within 16 blocks; the farthest heard from the client's own position was
    // 16.9, so client and server positions differ by up to ~1: closer than 15 is always heard, past 17 never
    private const val HEARING = 16.0
    private const val HEARING_MARGIN = 1.0
    // vanilla's projectile hit box: the entity's box grown by 0.3 (ProjectileUtil; 1.8 EntityArrow the same)
    private const val ARROW_HIT_GROW = 0.3
    // AbstractArrow.onHitBlock backs a stuck arrow 0.05 out of the block it hit (1.8: 0.05 along its motion), and shouldFall keeps
    // it stuck while a block lies within 0.06: the lantern within that box is the one it hit. A fresh arrow spawns inside its
    // shooter's box, never that close to a block
    private const val STUCK_REACH = 0.06
    // 1.8's entity velocity packets clamp each axis to 3.9 blocks per tick: no arrow moves faster
    private const val MAX_AXIS_SPEED = 3.9

    init {
        EngineerClient.logger.info("[PUZZLE][BEAMS][DATA] lanterns={} valid={} wrong={} maybe={} decoy={},{} conflicts={} rooms={} missRate={} missLinks={} priorWrong={} maxPWrong={} source={}",
            n, data.validCount, data.wrongCount, file.maybe.orEmpty().size, decoyA, decoyB, data.conflicts, file.rooms, file.missRate, file.missRateLinks,
            file.priorWrong, file.maxPWrong, file.source)
    }

    private val colors = listOf(Colors.MINECRAFT_GOLD, Colors.MINECRAFT_GREEN, Colors.MINECRAFT_LIGHT_PURPLE, Colors.MINECRAFT_DARK_AQUA, Colors.MINECRAFT_YELLOW, Colors.MINECRAFT_DARK_RED, Colors.WHITE, Colors.MINECRAFT_DARK_PURPLE)
    private val hurtSound: Identifier = SoundEvents.ELDER_GUARDIAN_HURT.location()

    // ---- room state: lantern i stands at real[i] (null = no room placed); formedWith = the lantern it turned to prismarine with
    private val real = arrayOfNulls<BlockPos>(n)
    private val realIndex = HashMap<BlockPos, Int>()
    private val formedWith = IntArray(n) { -1 }
    private val turnedAt = IntArray(n) { Int.MIN_VALUE }
    // the chunks holding the room's lanterns, and the box around them (arrows and mobs that matter are between us and it)
    private val lanternChunks = LongOpenHashSet()
    private var lanternBox: AABB? = null
    private var roomVersionSeen = -1
    private var beamsUp = 0
    // true once the room's four solution beams are up: nothing more to block or draw
    private var done = false

    private val view = object : BeamsRules.View {
        override val size get() = n
        override fun present(i: Int) = block(i).let { it === Blocks.SEA_LANTERN || it === Blocks.PRISMARINE }
        override fun lit(i: Int) = block(i) === Blocks.SEA_LANTERN
        override fun used(i: Int): Boolean {
            val j = formedWith[i]
            return j >= 0 && block(i) === Blocks.PRISMARINE && data.pairing(i, j) == Pairing.VALID
        }
        override fun pairing(i: Int, j: Int) = data.pairing(i, j)
        override fun risk(i: Int, j: Int) = data.risk(i, j)
    }

    private fun block(i: Int): Block? = real[i]?.let { mc.level?.getBlockState(it)?.block }

    // ---- solution drawn: 2 boxes + tracer per pair
    private var solution: List<IntArray> = emptyList()
    private var solutionKey = ""
    private var solutionMaxRisk = Double.NaN
    private var boxes = emptyArray<AABB>()
    private var fills = emptyArray<AABB>()
    private var tracers = emptyArray<List<Vec3>>()
    private var baseColors = emptyArray<Color>()
    private var drawColors = emptyArray<Color>()
    private var drawAlpha = Float.NaN
    // retained boxes + pair lines: change only when the solution is recalculated (pairsVer) or the look settings change
    private var pairsVer = 0L
    private val layer = OverlayLayer(OverlayOwner.PUZZLES, "beams")
    private val tracerLayer = OverlayTracer(OverlayOwner.PUZZLES, "beamsTracer")

    private val tracker = BeamsTracker()
    // false after the list proved wrong here (a pair it calls wrong stayed, or a solution turned back): blocking off in this room
    private var listTrusted = data.conflicts.isEmpty() && n > 0
    private var listNote = if (listTrusted) "ok" else "broken (${data.conflicts.size} conflicts, $n lanterns)"

    // ---- arrows
    private class Spawn(val ours: Boolean, val x: Double, val y: Double, val z: Double, val tick: Int)
    private val spawns = ArrayDeque<Spawn>()
    // our arrows (main and side) still to land or be told
    private val ownArrows = IntOpenHashSet()
    private val ourSides = IntOpenHashSet()
    private val theirSides = IntOpenHashSet()
    // arrows whose lantern hit is accounted for: told by a sound, in the ledger, or already stuck when they came into view
    private val resolved = IntOpenHashSet()

    // ---- our hits not yet told by a sound: a dig start sent, or an arrow of ours that ended on a lantern
    private enum class Struck { LIT, DORMANT, FORMED }
    private class OwnHit(val i: Int, val pos: BlockPos, val tick: Int, val punch: Boolean, val dist: Double, val struck: Struck, val arrowId: Int) {
        // a lantern sound came at this lantern in the hit's window that may have been a teammate's: not proof either way
        var ambiguous = false
    }
    private val ledger = ArrayList<OwnHit>()
    // the lantern startAttack judged this client tick: startDestroyBlock right after is the same hit
    private var punchJudged: BlockPos? = null
    private var punchJudgedTick = -1
    // non-solution pairs formed, waiting to turn back: i -> formation tick (the pair is (i, formedWith[i]))
    private val pending = HashMap<Int, Int>()
    // the select sound comes twice in one tick: the second is not another hit
    private var lastSoundKind: Sound? = null
    private var lastSoundPos: BlockPos? = null
    private var lastSoundTick = Int.MIN_VALUE

    // ---- counters (session totals, shown on the Beams Debug Hud)
    private enum class C {
        BLOCK_NOT_SOLUTION, BLOCK_WRONG_PARTNER,
        ALLOW_SELECT, ALLOW_RESELECT, ALLOW_LINK, ALLOW_FREE, ALLOW_DORMANT, ALLOW_FORMED, ALLOW_NO_LANTERN, ALLOW_SPREAD, ALLOW_BRANCH,
        SKIP_LIST, SKIP_DONE,
        SOUND_OURS, SOUND_THEIRS, SOUND_AMBIGUOUS, SOUND_DUPLICATE, SOUND_UNLISTED, DESYNC, WIDEN,
        HIT_SILENT, HIT_UNHEARD, HIT_LINK_OURS, HIT_LINK_MAYBE, HIT_AMBIGUOUS, HIT_DORMANT, HIT_FORMED,
        BEAM_SOLUTION, BEAM_WRONG, BEAM_DECOY, REVERT, LIST_LEARNED, LIST_CONFLICT, RESYNC,
        SIDE_OURS, SIDE_THEIRS, SIDE_UNTAGGED, ARROW_STALE,
    }
    private val counts = LongArray(C.entries.size)
    private var debugVersion = 0L
    private var lastDecision = "none"
    private var lastSound = "none"

    private fun count(c: C) {
        counts[c.ordinal]++
        debugVersion++
    }

    private fun log(fmt: String, vararg args: Any?) = EngineerClient.logger.info(fmt, *args)

    private fun rel(i: Int): String = when (i) {
        BeamsRules.NONE -> "none"
        BeamsRules.UNLISTED -> "unlisted"
        BeamsRules.UNKNOWN -> "unknown"
        else -> data.lanterns[i].toShortString()
    }

    private fun states(s: Collection<Int>) = s.joinToString(",", "[", "]") { rel(it) }

    // ================================================================ room

    // The room is placed as soon as the map knows where it is and which way it faces (its chunks seen), before we walk in:
    // every lantern change and sound from then on is followed, wherever we stand.
    private fun findRoom() {
        val v = DungeonRoom.version
        if (v == roomVersionSeen) return
        roomVersionSeen = v
        for (room in DungeonScan.rooms) {
            if (room.data?.name != ROOM || room.rotation == null || room.clayPos == null) continue
            place(room, "scan")
            return
        }
    }

    fun onRoomEnter(event: RoomEnterEvent) {
        val room = event.room ?: return
        if (room.data?.name != ROOM) return
        if (realIndex.isEmpty()) place(room, "enter")
        log("[PUZZLE][BEAMS][ROOM] enter present={} lit={} beamsUp={} done={} solution={} states={} reason={} list={} ledger={} ownArrows={}",
            (0 until n).count { view.present(it) }, (0 until n).count { view.lit(it) }, beamsUp, done, solution.size,
            states(tracker.states), tracker.reason, listNote, ledger.size, ownArrows.size)
    }

    // The list's lanterns in this room, and the beams already up.
    private fun place(room: DungeonRoom, why: String) {
        realIndex.clear()
        lanternChunks.clear()
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var z0 = Double.MAX_VALUE
        var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE; var z1 = -Double.MAX_VALUE
        for (i in 0 until n) {
            val pos = room.getRealCoords(data.lanterns[i])
            real[i] = pos
            realIndex[pos] = i
            formedWith[i] = -1
            turnedAt[i] = Int.MIN_VALUE
            lanternChunks.add(ChunkPos.pack(pos))
            x0 = min(x0, pos.x.toDouble()); y0 = min(y0, pos.y.toDouble()); z0 = min(z0, pos.z.toDouble())
            x1 = max(x1, pos.x + 1.0); y1 = max(y1, pos.y + 1.0); z1 = max(z1, pos.z + 1.0)
        }
        lanternBox = if (n > 0) AABB(x0, y0, z0, x1, y1, z1) else null
        pairUnpaired()
        // arrows already stuck in the room's lanterns landed before we followed it
        val level = mc.level
        val box = lanternBox
        if (level != null && box != null) for (a in level.getEntitiesOfClass(AbstractArrow::class.java, box.inflate(1.0)) { PuzzleArrows.inGround(it) }) resolved.add(a.id)
        recalculate()
        log("[PUZZLE][BEAMS][PLACE] via={} rotation={} clay={} present={} prismarine={} unpaired={} chunks={} stuckArrows={}", why, room.rotation,
            room.clayPos?.toShortString(), (0 until n).count { view.present(it) }, (0 until n).count { block(it) === Blocks.PRISMARINE },
            (0 until n).filter { block(it) === Blocks.PRISMARINE && formedWith[it] < 0 }.map { rel(it) }, lanternChunks.size, resolved.size)
    }

    // Prismarine lanterns with no pair known (beams up before we followed the room, or formed while its chunk was unloaded): pair
    // each with a prismarine solution partner, unique partners first, then the starting pair; the rest stay unpaired (a beam that
    // turns back, or one whose other end is still unloaded).
    private fun pairUnpaired() {
        val pris = (0 until n).filter { block(it) === Blocks.PRISMARINE && formedWith[it] < 0 }
        fun options(i: Int) = pris.filter { j -> j != i && formedWith[j] < 0 && data.pairing(i, j) == Pairing.VALID }
        for (pass in 0..1) for (i in pris) {
            if (formedWith[i] >= 0) continue
            val o = options(i)
            if (o.isEmpty() || (pass == 0 && (o.size != 1 || options(o[0]).size != 1))) continue
            formedWith[i] = o[0]; formedWith[o[0]] = i
        }
        if (decoyA >= 0 && decoyB >= 0 && formedWith[decoyA] < 0 && formedWith[decoyB] < 0 && decoyA in pris && decoyB in pris) {
            formedWith[decoyA] = decoyB; formedWith[decoyB] = decoyA
        }
    }

    // A chunk with lanterns of the room loaded again: what changed there while it was gone was never seen. Pairs no longer both
    // prismarine are gone; prismarine without a pair is paired again.
    fun onChunkLoad(chunk: LevelChunk) {
        if (realIndex.isEmpty() || !lanternChunks.contains(chunk.pos.pack())) return
        var dropped = 0
        for (i in 0 until n) {
            val j = formedWith[i]
            if (j < 0 || (block(i) === Blocks.PRISMARINE && block(j) === Blocks.PRISMARINE)) continue
            formedWith[i] = -1
            turnedAt[i] = Int.MIN_VALUE
            if (formedWith[j] == i) { formedWith[j] = -1; turnedAt[j] = Int.MIN_VALUE }
            pending.remove(i); pending.remove(j)
            dropped++
        }
        pairUnpaired()
        count(C.RESYNC)
        recalculate()
        log("[PUZZLE][BEAMS][RESYNC] chunk={},{} droppedPairs={} present={} prismarine={} beamsUp={}", chunk.pos.x, chunk.pos.z, dropped,
            (0 until n).count { view.present(it) }, (0 until n).count { block(it) === Blocks.PRISMARINE }, beamsUp)
    }

    private fun recalculate() {
        beamsUp = (0 until n).count { view.used(it) } / 2
        if (beamsUp >= BEAMS && !done) {
            done = true
            log("[PUZZLE][BEAMS][DONE] beams={} (blocking and drawing off)", beamsUp)
        }
        val maxRisk = PuzzleSolvers.beamsMaxRisk / 100.0
        solutionMaxRisk = maxRisk
        val was = solutionKey
        solution = if (done) emptyList() else BeamsRules.solution(view, maxRisk)
        solutionKey = solution.joinToString(",") { "${it[0]}-${it[1]}" }
        if (solutionKey != was) log("[PUZZLE][BEAMS][SOLUTION] pairs={} maxRisk={} beamsUp={} drawn={}", solution.size, maxRisk, beamsUp, drawnPairs())
        boxes = Array(solution.size * 2) { AABB(real[solution[it / 2][it % 2]]!!) }
        fills = Array(boxes.size) { boxes[it].inflate(0.00005) }
        tracers = Array(solution.size) { listOf(real[solution[it][0]]!!.center, real[solution[it][1]]!!.center) }
        baseColors = Array(solution.size) { colors[it % colors.size] }
        drawAlpha = Float.NaN
        pairsVer++
        debugVersion++
    }

    // each drawn pair with the data's chance it is not a solution (debug HUD and the SOLUTION log)
    private fun drawnPairs() = solution.joinToString(" ") { "${rel(it[0])}-${rel(it[1])}@${"%.4f".format(data.risk(it[0], it[1]))}" }

    fun onRenderWorld(event: RenderExtractEvent, beamStyle: BoxStyle, beamsTracer: Boolean, beamsAlpha: Float) {
        // the risk bar is a setting: a change redraws with it
        if (realIndex.isNotEmpty() && PuzzleSolvers.beamsMaxRisk / 100.0 != solutionMaxRisk) recalculate()
        val boxes = boxes
        if (boxes.isEmpty() || DungeonUtils.currentRoomName != ROOM) return
        if (drawAlpha != beamsAlpha || drawColors.size != baseColors.size) {
            drawColors = Array(baseColors.size) { baseColors[it].withAlpha(beamsAlpha) }
            drawAlpha = beamsAlpha
        }
        val colors = drawColors
        val fills = fills
        val tracers = tracers
        val key = OverlayKeys.versioned(OverlayKeys.L_BEAMS, pairsVer, beamStyle.ordinal.toLong(), beamsAlpha.toRawBits().toLong(), OverlayKeys.bits(beamsTracer))
        layer.draw(event, key) { batch ->
            for (i in boxes.indices) {
                val color = colors[i / 2]
                if (beamStyle != BoxStyle.OUTLINE) {
                    if (beamStyle == BoxStyle.FILLED) batch.filled(boxes[i], color, true) else batch.filled(fills[i], color.multiplyAlphaRgba(0.5f), true)
                }
                if (beamStyle != BoxStyle.FILLED) batch.outline(boxes[i], color, depth = true)
            }
            // = drawLine(tracers[i], colors[i], depth = false): one segment per pair
            if (beamsTracer) for (i in tracers.indices) batch.segment(tracers[i][0], tracers[i][1], colors[i].rgba, 3f, false)
        }
    }

    // the selected lantern's partner (while the selection is known), else the nearest lantern of the solution drawn
    fun tracer(event: RenderExtractEvent, color: Color) {
        if (DungeonUtils.currentRoomName != ROOM || done) return
        val player = mc.player ?: return
        var to: BlockPos? = null
        val s = tracker.single
        if (s >= 0 && view.lit(s)) {
            val pair = solution.firstOrNull { it[0] == s || it[1] == s }
            val j = pair?.let { if (it[0] == s) it[1] else it[0] } ?: (0 until n).firstOrNull { it != s && view.lit(it) && data.pairing(s, it) == Pairing.VALID }
            to = j?.let { real[it] }
        }
        if (to == null) {
            var best = Double.MAX_VALUE
            for (pair in solution) for (i in pair) {
                val pos = real[i] ?: continue
                val d = player.distanceToSqr(pos.center)
                if (d < best) { best = d; to = pos }
            }
        }
        tracerLayer.draw(event, (to ?: return).center, color, false)
    }

    // ================================================================ server signals

    // Every lantern change of the placed room, wherever we stand: teammates' beams change what our hits do.
    fun onBlockChange(event: BlockUpdateEvent) {
        val i = realIndex[event.pos] ?: return
        val from = event.old.block
        val to = event.updated.block
        if (from === to) return
        val now = ServerUtils.clientServerTick
        if (to === Blocks.PRISMARINE) turned(i, now)
        else if (from === Blocks.PRISMARINE && to === Blocks.SEA_LANTERN) reverted(i, now)
        else log("[PUZZLE][BEAMS][BLOCK] {} {} -> {} (not a lantern change)", rel(i), from, to)
        recalculate()
    }

    private fun turned(i: Int, now: Int) {
        turnedAt[i] = now
        // the other end: a lantern that turned within the link spread and has no pair yet (a solution partner first)
        var mate = -1
        for (j in 0 until n) {
            if (j == i || formedWith[j] >= 0 || turnedAt[j] == Int.MIN_VALUE || kotlin.math.abs(now - turnedAt[j]) > LINK_SPREAD || block(j) !== Blocks.PRISMARINE) continue
            if (mate < 0 || (data.pairing(i, j) == Pairing.VALID && data.pairing(i, mate) != Pairing.VALID)) mate = j
        }
        if (mate < 0) return
        formedWith[i] = mate; formedWith[mate] = i
        val p = data.pairing(i, mate)
        val decoy = isDecoy(i, mate)
        when {
            p == Pairing.VALID -> count(C.BEAM_SOLUTION)
            decoy -> count(C.BEAM_DECOY)
            else -> { count(C.BEAM_WRONG); pending[i] = now }
        }
        log("[PUZZLE][BEAMS][BEAM] {}-{} pairing={} decoy={} tick={} creeperDist={}", rel(mate), rel(i), p, decoy, now,
            "%.2f".format(BeamsData.creeperDistance(data.lanterns[i], data.lanterns[mate])))
    }

    private fun isDecoy(i: Int, j: Int) = (i == decoyA && j == decoyB) || (i == decoyB && j == decoyA)

    private fun reverted(i: Int, now: Int) {
        val j = formedWith[i]
        turnedAt[i] = Int.MIN_VALUE
        formedWith[i] = -1
        // the other end turns back in the same tick or the next: the pair is told once, here
        if (j < 0) return
        if (formedWith[j] == i) { formedWith[j] = -1; turnedAt[j] = Int.MIN_VALUE }
        val p = data.pairing(i, j)
        val age = (pending.remove(i) ?: pending.remove(j))?.let { now - it }
        count(C.REVERT)
        if (p == Pairing.VALID) {
            count(C.LIST_CONFLICT)
            listTrusted = false
            listNote = "solution ${rel(i)}-${rel(j)} turned back"
            log("[PUZZLE][BEAMS][LIST_CONFLICT] {} (blocking off in this room)", listNote)
        }
        log("[PUZZLE][BEAMS][REVERT] {}-{} pairing={} decoy={} ageTicks={}", rel(i), rel(j), p, isDecoy(i, j), age)
    }

    // TickEvent.ServerClient: once per server tick, main thread, packet order
    fun onServerTick(now: Int) {
        if (!PuzzleSolvers.enabled || !DungeonUtils.inClear) return
        if (realIndex.isEmpty()) {
            findRoom()
            return
        }
        if (pending.isNotEmpty()) checkPending(now)
        val level = mc.level ?: return
        val player = mc.player ?: return
        // our arrows that stuck since the last tick: a stuck one on a lantern is a hit of ours, the rest are done
        if (ownArrows.isNotEmpty()) {
            val it = ownArrows.iterator()
            while (it.hasNext()) {
                val a = level.getEntity(it.nextInt()) as? AbstractArrow ?: continue
                if (!PuzzleArrows.inGround(a)) continue
                it.remove()
                if (!resolved.add(a.id)) continue
                val l = stuckLantern(level, a) ?: continue
                addHit(l, now, punch = false, dist = distTo(player, l), arrowId = a.id, src = "arrow ${a.id} stuck")
            }
        }
        if (ledger.isNotEmpty()) decideLedger(level, player, now)
    }

    private fun checkPending(now: Int) {
        val it = pending.entries.iterator()
        var changed = false
        while (it.hasNext()) {
            val (i, at) = it.next()
            if (now - at <= REVERT_TICKS + LINK_SPREAD) continue
            it.remove()
            val j = formedWith[i]
            if (j < 0 || block(i) !== Blocks.PRISMARINE) continue
            val pair = "${rel(i)}-${rel(j)}"
            if (data.pairing(i, j) == Pairing.WRONG) {
                // a pair seen turning back stayed: the list is wrong somewhere, nothing is blocked from it in this room
                count(C.LIST_CONFLICT)
                listTrusted = false
                listNote = "wrong pair $pair stayed"
                log("[PUZZLE][BEAMS][LIST_CONFLICT] {} (blocking off in this room)", listNote)
            } else if (data.learn(i, j)) {
                // never seen staying before: a solution the list lacks, a solution from now on (add it to the list)
                count(C.LIST_LEARNED)
                changed = true
                log("[PUZZLE][BEAMS][LIST_GAP] {} stayed {} ticks: learned as a solution for this session", pair, now - at)
            }
        }
        if (changed) recalculate()
    }

    // Main thread, in packet order (ServerSoundMixin), every server sound: returns at once unless a lantern sound of the room.
    @JvmStatic
    fun onSound(packet: ClientboundSoundPacket) {
        val ev = packet.sound.value()
        // a registry id resolves to the registered event; a direct (inline) event only carries the same id
        if (ev !== SoundEvents.ELDER_GUARDIAN_HURT && ev.location() != hurtSound) return
        val kind = BeamsRules.sound(packet.pitch) ?: return
        if (!tracking()) return
        onBeamSound(kind, BlockPos.containing(packet.x, packet.y, packet.z), packet.volume)
    }

    private fun onBeamSound(kind: Sound, pos: BlockPos, volume: Float) {
        val level = mc.level ?: return
        val player = mc.player ?: return
        val now = ServerUtils.clientServerTick
        if (kind == lastSoundKind && pos == lastSoundPos && now == lastSoundTick) {
            count(C.SOUND_DUPLICATE)
            return
        }
        lastSoundKind = kind; lastSoundPos = pos; lastSoundTick = now
        val i = realIndex[pos] ?: BeamsRules.UNLISTED
        if (i == BeamsRules.UNLISTED) {
            count(C.SOUND_UNLISTED)
            val rel = DungeonUtils.currentRoom?.getRelativeCoords(pos)
            log("[PUZZLE][BEAMS][UNLISTED] kind={} pos={} rel={} block={} (a lantern the list doesn't have)", kind, pos.toShortString(),
                rel?.toShortString(), level.getBlockState(pos).block)
        }
        val c = ctx(level, player)
        val ownHit = ledger.firstOrNull { it.pos == pos && now - it.tick <= window(it) }
        val ownArrow = if (ownHit == null) arrowAt(c, pos, ours = true) else null
        val otherArrow = arrowAt(c, pos, ours = false)
        val otherReach = level.players().firstOrNull { it !== player && it.isWithinBlockInteractionRange(pos, REACH_SLACK) }
        val reach = PuzzleSolvers.beamsOthersReach.toDouble()
        val othersNear = level.players().any { it !== player && it.distanceToSqr(pos.center) <= reach * reach }
        val untold = untoldHits(c, -1)
        val attr = BeamsRules.attribute(ownArrow != null || ownHit != null, otherArrow != null || otherReach != null, othersNear, untold.isNotEmpty())
        val projected = BeamsRules.reach(tracker.states, untold.toIntArray(), view)
        val before = states(tracker.states)
        when (attr) {
            Attribution.OURS -> {
                count(C.SOUND_OURS)
                // the hit that made it is told: out of the ledger (the oldest at this lantern), or its arrow out of the projection
                if (ownHit != null) ledger.remove(ownHit)
                ownArrow?.let { resolved.add(it.id); ownArrows.remove(it.id) }
                val desync = tracker.own(kind, i, projected, view)
                if (desync != null) {
                    count(C.DESYNC)
                    log("[PUZZLE][BEAMS][DESYNC] kind={} pos={} {} (a sound of ours none of the selections we held could make)", kind, pos.toShortString(), desync)
                }
            }
            Attribution.THEIRS -> count(C.SOUND_THEIRS)
            Attribution.AMBIGUOUS -> {
                count(C.SOUND_AMBIGUOUS)
                // ours or a teammate's: the selection it leaves us joins the possible ones; our hits here stay untold
                tracker.widen(listOf(if (kind == Sound.SELECT) i else BeamsRules.NONE), "$kind at ${pos.toShortString()} may be ours")
                for (h in ledger) if (h.pos == pos) h.ambiguous = true
                count(C.WIDEN)
            }
        }
        lastSound = "$kind ${pos.toShortString()} $attr"
        debugVersion++
        log("[PUZZLE][BEAMS][SOUND] kind={} pos={} vol={} tick={} attr={} ownHit={} ownArrow={} otherArrow={} otherReach={} othersNear={} untold={} states={}->{} reason={}",
            kind, pos.toShortString(), volume, now, attr, ownHit?.let { "${if (it.punch) "punch" else "arrow ${it.arrowId}"}+${now - it.tick}t" },
            ownArrow?.let { "${it.id}${if (it.owner === player) "" else ":side"}" }, otherArrow?.id, otherReach?.scoreboardName, othersNear,
            untold.size, before, states(tracker.states), tracker.reason)
    }

    // a punch's sound comes back a round trip later, plus slack; an arrow's in the tick it hits, so the window covers how far
    // ahead of the server the client's arrow may stick
    private fun punchWindow() = ServerUtils.pingTicks + PuzzleSolvers.beamsPunchSlack

    private fun window(h: OwnHit) = if (h.punch) punchWindow() else PuzzleSolvers.beamsArrowTicks

    // ================================================================ our hits

    // The dig start went out (PacketEvent.Send, nothing cancelled it): Hypixel counts it as a hit on the lantern.
    fun punched(pos: BlockPos) {
        if (!tracking()) return
        val i = realIndex[pos] ?: return
        val player = mc.player ?: return
        addHit(i, ServerUtils.clientServerTick, punch = true, dist = distTo(player, i), arrowId = -1, src = "punch")
    }

    // from our feet to the lantern's corner, where its sound plays (vanilla measures the listener's feet)
    private fun distTo(player: Player, i: Int): Double = player.position().distanceTo(Vec3.atLowerCornerOf(real[i]!!))

    private fun addHit(i: Int, now: Int, punch: Boolean, dist: Double, arrowId: Int, src: String) {
        val struck = when {
            view.used(i) -> Struck.FORMED
            view.lit(i) -> Struck.LIT
            else -> Struck.DORMANT
        }
        val pos = real[i] ?: return
        ledger += OwnHit(i, pos, now, punch, dist, struck, arrowId)
        debugVersion++
        log("[PUZZLE][BEAMS][HIT] {} {} struck={} dist={} tick={} states={}", src, rel(i), struck, "%.1f".format(dist), now, states(tracker.states))
    }

    // Hits whose sound had its time. Silent where we'd hear it: it did nothing. Out of earshot: it selected the lantern or did
    // nothing, unless a beam formed there (then ours if nobody else could have). A sound there that may have been a teammate's:
    // it may have done anything a hit does.
    private fun decideLedger(level: ClientLevel, player: LocalPlayer, now: Int) {
        val it = ledger.iterator()
        while (it.hasNext()) {
            val h = it.next()
            if (now - h.tick <= window(h)) continue
            it.remove()
            val what = if (h.punch) "punch" else "arrow ${h.arrowId}"
            when (h.struck) {
                Struck.FORMED -> {
                    count(C.HIT_FORMED)
                    log("[PUZZLE][BEAMS][HIT_DONE] {} {} on a solution beam: nothing happens", what, rel(h.i))
                }
                Struck.DORMANT -> {
                    count(C.HIT_DORMANT)
                    // breaks a beam that turns back; never a select (no sound ever played there), the selection kept or cleared
                    tracker.widen(listOf(BeamsRules.NONE), "our $what broke the beam at ${rel(h.i)}")
                    log("[PUZZLE][BEAMS][HIT_DONE] {} {} broke a beam: states={}", what, rel(h.i), states(tracker.states))
                }
                Struck.LIT -> decideLit(level, player, h, what)
            }
        }
    }

    private fun decideLit(level: ClientLevel, player: LocalPlayer, h: OwnHit, what: String) {
        val j = formedWith[h.i]
        // a beam formed at this lantern around the hit, with it as the hit end (the hit lantern turns first or with the other)
        val linked = j >= 0 && turnedAt[h.i] != Int.MIN_VALUE && turnedAt[h.i] - h.tick in -LINK_SPREAD..(window(h) + LINK_SPREAD) &&
            (turnedAt[j] == Int.MIN_VALUE || turnedAt[h.i] <= turnedAt[j])
        val pos = real[h.i]!!
        val reach = PuzzleSolvers.beamsOthersReach.toDouble()
        val othersNear = level.players().any { it !== player && it.distanceToSqr(pos.center) <= reach * reach }
        when {
            h.ambiguous -> {
                count(C.HIT_AMBIGUOUS)
                tracker.widen(BeamsRules.reach(tracker.states, intArrayOf(h.i), view), "our $what at ${rel(h.i)} met a sound that may be a teammate's")
                log("[PUZZLE][BEAMS][HIT_DONE] {} {} ambiguous: states={}", what, rel(h.i), states(tracker.states))
            }
            h.dist < HEARING - HEARING_MARGIN -> {
                // in earshot and nothing of ours played: the server didn't count it (the arrow-count question, logged for the data)
                count(C.HIT_SILENT)
                log("[PUZZLE][BEAMS][HIT_SILENT] {} {} dist={} linkedThere={}: did not count", what, rel(h.i), "%.1f".format(h.dist), linked)
            }
            linked && !othersNear -> {
                count(C.HIT_LINK_OURS)
                val desync = tracker.own(Sound.LINK, h.i, BeamsRules.reach(tracker.states, intArrayOf(h.i), view), view)
                log("[PUZZLE][BEAMS][HIT_DONE] {} {} linked with {} out of earshot (dist {}, nobody else near) desync={}", what, rel(h.i), rel(j),
                    "%.1f".format(h.dist), desync)
            }
            linked -> {
                count(C.HIT_LINK_MAYBE)
                tracker.widen(BeamsRules.reach(tracker.states, intArrayOf(h.i), view), "a beam formed at ${rel(h.i)} where our $what landed out of earshot, a teammate near")
                log("[PUZZLE][BEAMS][HIT_DONE] {} {} linked with {} out of earshot, maybe a teammate's: states={}", what, rel(h.i), rel(j), states(tracker.states))
            }
            else -> {
                count(C.HIT_UNHEARD)
                tracker.widen(BeamsRules.unheard(tracker.states, h.i, view), "our $what at ${rel(h.i)} was ${"%.1f".format(h.dist)} blocks off: a select there is silent to us")
                log("[PUZZLE][BEAMS][HIT_DONE] {} {} out of earshot (dist {}), no beam formed: states={}", what, rel(h.i), "%.1f".format(h.dist), states(tracker.states))
            }
        }
    }

    // ================================================================ arrows

    // Every arrow spawn (main thread, packet order): a main arrow carries its shooter; Hypixel's side arrows (add_entity data =
    // their own id) have no owner and are told apart by the main arrow they spawn on. An arrow already stuck when it comes into
    // view (vanilla's stuck test) landed before we saw it: never a hit of now.
    fun onEntityAdd(entity: Entity) {
        if (entity !is AbstractArrow || realIndex.isEmpty()) return
        val level = mc.level ?: return
        val player = mc.player ?: return
        if (!level.noCollision(AABB(entity.position(), entity.position()).inflate(STUCK_REACH))) {
            resolved.add(entity.id)
            count(C.ARROW_STALE)
            return
        }
        val now = ServerUtils.clientServerTick
        val owner = entity.owner
        if (owner is Player) {
            spawns.addLast(Spawn(owner === player, entity.x, entity.y, entity.z, now))
            while (spawns.size > 64 || (spawns.isNotEmpty() && now - spawns.first().tick > SIDE_TICKS)) spawns.removeFirst()
            if (owner === player) ownArrows.add(entity.id)
            return
        }
        if (owner != null) return
        // the most recent main arrow it spawned on
        var match: Spawn? = null
        for (k in spawns.indices.reversed()) {
            val s = spawns[k]
            val dt = now - s.tick
            if (dt < 0 || dt > SIDE_TICKS) continue
            if (entity.distanceToSqr(s.x, s.y, s.z) <= SIDE_DIST_SQ) { match = s; break }
        }
        when {
            match == null -> count(C.SIDE_UNTAGGED)
            match.ours -> { ourSides.add(entity.id); ownArrows.add(entity.id); count(C.SIDE_OURS) }
            else -> { theirSides.add(entity.id); count(C.SIDE_THEIRS) }
        }
    }

    // An arrow of ours gone before we saw it stick (Hypixel removes some on impact): if it was about to reach a lantern, that hit
    // happened.
    fun onEntityRemove(entity: Entity) {
        if (entity !is AbstractArrow) return
        val id = entity.id
        if (ownArrows.remove(id) && !resolved.contains(id) && tracking()) {
            val level = mc.level
            val player = mc.player
            if (level != null && player != null) {
                val l = arrowLantern(ctx(level, player), entity)
                if (l != null && l.second <= PuzzleSolvers.beamsArrowTicks) {
                    addHit(l.first, ServerUtils.clientServerTick, punch = false, dist = distTo(player, l.first), arrowId = id, src = "arrow $id removed ${l.second}t out")
                }
            }
        }
        ourSides.remove(id)
        theirSides.remove(id)
        resolved.remove(id)
    }

    private fun isTheirs(a: AbstractArrow, player: LocalPlayer): Boolean {
        val owner = a.owner
        return (owner is Player && owner !== player) || theirSides.contains(a.id)
    }

    // boxes: beam guardians, standing in their lantern (feet at its bottom centre: 267 of 267 recorded); an arrow reaching one has
    // reached the lantern, boxLantern says which. stops: every other mob (the creeper): an arrow ends there.
    private class Ctx(val level: ClientLevel, val player: LocalPlayer, val boxes: List<AABB>, val boxLantern: IntArray, val stops: List<AABB>)

    // the mobs between us and the room's lanterns
    private fun ctx(level: ClientLevel, player: LocalPlayer): Ctx {
        val boxes = ArrayList<AABB>()
        val lanterns = IntArrayList()
        val stops = ArrayList<AABB>()
        val room = lanternBox
        if (room != null) {
            val p = player.position()
            val box = AABB(min(room.minX, p.x), min(room.minY, p.y), min(room.minZ, p.z), max(room.maxX, p.x), max(room.maxY, p.y), max(room.maxZ, p.z)).inflate(1.0)
            for (m in level.getEntitiesOfClass(Mob::class.java, box)) {
                val grown = m.boundingBox.inflate(ARROW_HIT_GROW)
                val li = if (m is Guardian) realIndex[m.blockPosition()] else null
                if (li != null) { boxes += grown; lanterns.add(li) } else stops += grown
            }
        }
        return Ctx(level, player, boxes, lanterns.toIntArray(), stops)
    }

    // The lantern a stuck arrow is in: a lantern block within vanilla's stuck reach of it.
    private fun stuckLantern(level: ClientLevel, a: AbstractArrow): Int? {
        val p = a.position()
        for (x in floor(p.x - STUCK_REACH).toInt()..floor(p.x + STUCK_REACH).toInt())
            for (y in floor(p.y - STUCK_REACH).toInt()..floor(p.y + STUCK_REACH).toInt())
                for (z in floor(p.z - STUCK_REACH).toInt()..floor(p.z + STUCK_REACH).toInt()) {
                    val i = realIndex[BlockPos(x, y, z)] ?: continue
                    val b = level.getBlockState(real[i]!!).block
                    if (b === Blocks.SEA_LANTERN || b === Blocks.PRISMARINE) return i
                }
        return null
    }

    // The lantern this arrow is stuck in (0 ticks) or reaches next, with the ticks until then.
    private fun arrowLantern(c: Ctx, a: AbstractArrow): Pair<Int, Int>? {
        if (PuzzleArrows.inGround(a)) return stuckLantern(c.level, a)?.let { it to 0 }
        return lanternLanding(c, PuzzleArrows.flightOf(a))
    }

    // Landing.tick counts from the flight's start: the tick it arrives, spawn delay included
    private fun lanternLanding(c: Ctx, f: PuzzleArrows.Flight): Pair<Int, Int>? {
        val land = PuzzleArrows.land(f, c.boxes, c.stops) ?: return null
        val i = if (land.box >= 0) c.boxLantern[land.box] else land.block?.let { realIndex[it] } ?: return null
        return if (view.present(i)) i to land.tick else null
    }

    // An arrow of that side at pos now: stuck there within the arrow window, or reaching it within it.
    private fun arrowAt(c: Ctx, pos: BlockPos, ours: Boolean): AbstractArrow? {
        val i = realIndex[pos] ?: return null
        val window = PuzzleSolvers.beamsArrowTicks
        if (ours) {
            val it = ownArrows.iterator()
            while (it.hasNext()) {
                val a = c.level.getEntity(it.nextInt()) as? AbstractArrow ?: continue
                if (resolved.contains(a.id)) continue
                val l = arrowLantern(c, a) ?: continue
                if (l.first == i && l.second <= window) return a
            }
            return null
        }
        // anything reaching pos within the window is this close now
        val near = (window + 1) * MAX_AXIS_SPEED
        for (a in c.level.getEntitiesOfClass(AbstractArrow::class.java, AABB(pos).inflate(near))) {
            if (!isTheirs(a, c.player) || resolved.contains(a.id)) continue
            if (PuzzleArrows.inGround(a)) {
                if (PuzzleArrows.inGroundTicks(a) <= window && stuckLantern(c.level, a) == i) return a
                continue
            }
            val l = lanternLanding(c, PuzzleArrows.flightOf(a)) ?: continue
            if (l.first == i && l.second <= window) return a
        }
        return null
    }

    // Our hits the server has not told us about yet, in no particular order: the ledger's, then our arrows in the air (or stuck
    // since the last tick) that reach a lantern, then punch (a left click's own hit, or -1).
    private fun untoldHits(c: Ctx, punch: Int): IntArrayList {
        val out = IntArrayList()
        for (h in ledger) out.add(h.i)
        val it = ownArrows.iterator()
        while (it.hasNext()) {
            val a = c.level.getEntity(it.nextInt()) as? AbstractArrow ?: continue
            if (resolved.contains(a.id)) continue
            out.add((arrowLantern(c, a) ?: continue).first)
        }
        if (punch >= 0) out.add(punch)
        return out
    }

    private fun isLantern(pos: BlockPos): Boolean {
        val i = realIndex[pos] ?: return false
        return view.present(i)
    }

    // ================================================================ blocking

    private fun tracking() = PuzzleSolvers.enabled && DungeonUtils.inClear && realIndex.isNotEmpty()

    // judged only inside the room; the tracking above runs wherever we stand
    private fun blocking() = tracking() && PuzzleSolvers.beamsBlockWrong && DungeonUtils.currentRoomName == ROOM

    fun wantsShots() = blocking() && !done

    // Not blocking while the list proved wrong here or the puzzle is done: every hit goes through.
    private fun mayBlock(src: String): Boolean {
        if (done) { count(C.SKIP_DONE); return false }
        if (!listTrusted) { count(C.SKIP_LIST); decided("$src let through: list $listNote"); return false }
        return true
    }

    private fun decided(text: String) {
        lastDecision = text
        debugVersion++
        log("[PUZZLE][BEAMS][JUDGE] {}", text)
    }

    private fun allowCount(j: BeamsRules.Judgement?) = count(when {
        j == null -> C.ALLOW_NO_LANTERN
        j.each.any { it.blocks } -> C.ALLOW_BRANCH
        else -> when (j.verdict) {
            Verdict.SELECT -> C.ALLOW_SELECT
            Verdict.RESELECT -> C.ALLOW_RESELECT
            Verdict.LINK -> C.ALLOW_LINK
            Verdict.DORMANT -> C.ALLOW_DORMANT
            Verdict.FORMED -> C.ALLOW_FORMED
            else -> C.ALLOW_FREE
        }
    })

    private fun blockCount(v: Verdict) = count(if (v == Verdict.NOT_SOLUTION) C.BLOCK_NOT_SOLUTION else C.BLOCK_WRONG_PARTNER)

    // The lantern under the crosshair within reach, if this attack is on one (the punch Hypixel counts as a hit).
    private fun attackLantern(): BlockPos? {
        val hit = mc.hitResult as? BlockHitResult ?: return null
        if (hit.type != HitResult.Type.BLOCK) return null
        val pos = hit.blockPos.immutable()
        return if (isLantern(pos)) pos else null
    }

    // every selection the server may hold when this hit lands: the tracker's, moved by every untold hit of ours
    private fun projected(c: Ctx, punch: Int): Set<Int> = BeamsRules.reach(tracker.states, untoldHits(c, punch).toIntArray(), view)

    private fun judgePunch(pos: BlockPos, src: String): Boolean {
        if (!mayBlock("$src ${pos.toShortString()}")) return false
        val level = mc.level ?: return false
        val player = mc.player ?: return false
        val i = realIndex[pos] ?: return false
        val states = projected(ctx(level, player), -1)
        val j = BeamsRules.judgeAll(states, i, view)
        if (!j.blocks) {
            allowCount(j)
            decided("$src ${rel(i)} ok: ${j.verdict} from ${states(states)} each=${j.each}")
            return false
        }
        blockCount(j.verdict)
        decided("$src ${rel(i)} BLOCKED: ${j.verdict} from ${states(states)}")
        PuzzleArrows.blockedFeedback()
        return true
    }

    // Minecraft.startAttack (a click): the lantern under the crosshair.
    fun blocksPunch(): Boolean {
        if (!blocking()) return false
        val pos = attackLantern() ?: return false
        val blocked = judgePunch(pos, "punch")
        if (!blocked) { punchJudged = pos; punchJudgedTick = mc.player?.tickCount ?: -1 }
        return blocked
    }

    // MultiPlayerGameMode.startDestroyBlock: every dig start, the click's own (judged above this tick) and a held attack's.
    fun blocksDig(pos: BlockPos): Boolean {
        if (!blocking() || !isLantern(pos)) return false
        if (pos == punchJudged && punchJudgedTick == (mc.player?.tickCount ?: -2)) return false
        return judgePunch(pos.immutable(), "held punch")
    }

    fun blocksShot(shot: PuzzleArrows.Shot): Boolean {
        if (!blocking() || !mayBlock("volley")) return false
        val level = mc.level ?: return false
        val player = mc.player ?: return false
        val c = ctx(level, player)
        // a left click on a lantern in reach is also a punch, counted before the arrows land
        val punch = if (shot.left) attackLantern()?.let { realIndex[it] } ?: -1 else -1
        val states = projected(c, punch)
        val center = firstEffective(c, shot.center)
        val j0 = center?.let { BeamsRules.judgeAll(states, it.first, view) }
        if (j0 == null || !j0.blocks) {
            allowCount(j0)
            decided("volley ok: ${j0?.verdict ?: "no lantern"} at ${center?.let { rel(it.first) }} from ${states(states)} each=${j0?.each}")
            return false
        }
        val sds = PuzzleSolvers.beamsSpread
        val lines = PuzzleSolvers.beamsSpreadLines
        val verdicts = ArrayList<Verdict?>(lines + 1)
        verdicts += j0.verdict
        val spots = StringBuilder()
        for (volley in shot.spread(sds, lines)) {
            val l = firstEffective(c, volley)
            val v = l?.let { BeamsRules.judgeAll(states, it.first, view).verdict }
            verdicts += v
            spots.append(' ').append(l?.let { rel(it.first) } ?: "-").append(':').append(v ?: "none")
        }
        val v = BeamsRules.volley(verdicts)
        val at = rel(center.first)
        if (v == null) {
            count(C.ALLOW_SPREAD)
            decided("volley ok: center ${j0.verdict} at $at but the spread ($sds sd x $lines) also reaches a harmless line:$spots from ${states(states)}")
            return false
        }
        blockCount(v)
        decided("volley BLOCKED: $v at $at from ${states(states)} spread($sds sd x $lines):$spots")
        return true
    }

    // The first lantern a volley's arrows change, by arrival: a lit one, or a beam that turns back. A solution beam's lantern stops
    // its arrow and does nothing; the volley's later lanterns are judged when they come (their own sounds).
    private fun firstEffective(c: Ctx, volley: List<PuzzleArrows.Flight>): Pair<Int, Int>? {
        var best = -1
        var bestT = Int.MAX_VALUE
        for (f in volley) {
            val l = lanternLanding(c, f) ?: continue
            if (view.used(l.first)) continue
            if (l.second < bestT) { bestT = l.second; best = l.first }
        }
        return if (best < 0) null else best to bestT
    }

    // ================================================================ reset + debug

    // A new world: a new dungeon or none.
    fun reset() {
        realIndex.clear()
        for (i in 0 until n) { real[i] = null; formedWith[i] = -1; turnedAt[i] = Int.MIN_VALUE }
        lanternChunks.clear()
        lanternBox = null
        roomVersionSeen = -1
        beamsUp = 0
        done = false
        solution = emptyList()
        boxes = emptyArray()
        fills = emptyArray()
        tracers = emptyArray()
        baseColors = emptyArray()
        pairsVer++
        tracker.reset()
        listTrusted = data.conflicts.isEmpty() && n > 0
        listNote = if (listTrusted) "ok" else "broken (${data.conflicts.size} conflicts, $n lanterns)"
        spawns.clear()
        ownArrows.clear()
        ourSides.clear()
        theirSides.clear()
        resolved.clear()
        ledger.clear()
        punchJudged = null
        pending.clear()
        lastSoundKind = null
        lastSoundPos = null
        lastSoundTick = Int.MIN_VALUE
        lastDecision = "none"
        lastSound = "none"
        debugVersion++
    }

    // The dev recorder's probe (OdinInternals, read at tick end): the solver's state in one line.
    fun probeState(): String = if (realIndex.isEmpty()) "unplaced" else
        "beamsUp=$beamsUp done=$done states=${states(tracker.states)} solution=${solution.joinToString(",") { "${rel(it[0])}-${rel(it[1])}" }} " +
            "ledger=${ledger.size} ownArrows=${ownArrows.size} list=$listNote"

    // Beams Debug Hud redraw key: 0 until the room is placed, else moves with every state change and counter.
    fun debugHash(): Long =
        if (realIndex.isEmpty()) 0L else EngineerHudCache.mixLong(EngineerHudCache.mixLong(1L, debugVersion), tracker.version) or 1L

    fun debugLines(example: Boolean): List<String> {
        if (example) return listOf("§bBeams §7selection §f[(6,74,5)] §aknown", "§7blocked §c2 §7allowed §a9", "§7last: volley ok: SELECT")
        val k = counts
        fun c(x: C) = k[x.ordinal]
        return listOf(
            "§bBeams §7selection §f${states(tracker.states)} " + if (tracker.known) "§aknown" else "§e(${tracker.reason})",
            "§7drawn §f${drawnPairs()} §7(max risk ${PuzzleSolvers.beamsMaxRisk}%)",
            "§7beams up §f$beamsUp/$BEAMS${if (done) " §a(done)" else ""} §7solution drawn §f${solution.size} §7untold hits §f${ledger.size} §7arrows §f${ownArrows.size} §7list " + if (listTrusted) "§aok" else "§c$listNote",
            "§7blocked §cwrong ${c(C.BLOCK_WRONG_PARTNER)} notSol ${c(C.BLOCK_NOT_SOLUTION)}",
            "§7allowed §asel ${c(C.ALLOW_SELECT)} re ${c(C.ALLOW_RESELECT)} link ${c(C.ALLOW_LINK)} free ${c(C.ALLOW_FREE)} dormant ${c(C.ALLOW_DORMANT)} formed ${c(C.ALLOW_FORMED)} none ${c(C.ALLOW_NO_LANTERN)} spread ${c(C.ALLOW_SPREAD)} branch ${c(C.ALLOW_BRANCH)}",
            "§7skipped list §f${c(C.SKIP_LIST)} §7done §f${c(C.SKIP_DONE)} §7widened §f${c(C.WIDEN)}",
            "§7sounds ours §f${c(C.SOUND_OURS)} §7theirs §f${c(C.SOUND_THEIRS)} §7ambiguous §f${c(C.SOUND_AMBIGUOUS)} §7dup §f${c(C.SOUND_DUPLICATE)} §7unlisted §f${c(C.SOUND_UNLISTED)} §7desync §f${c(C.DESYNC)}",
            "§7our hits silent §f${c(C.HIT_SILENT)} §7unheard §f${c(C.HIT_UNHEARD)} §7link ours §f${c(C.HIT_LINK_OURS)} §7maybe §f${c(C.HIT_LINK_MAYBE)} §7ambiguous §f${c(C.HIT_AMBIGUOUS)} §7dormant §f${c(C.HIT_DORMANT)} §7formed §f${c(C.HIT_FORMED)}",
            "§7beams solution §f${c(C.BEAM_SOLUTION)} §7wrong §f${c(C.BEAM_WRONG)} §7decoy §f${c(C.BEAM_DECOY)} §7reverts §f${c(C.REVERT)} §7learned §f${c(C.LIST_LEARNED)} §7conflict §f${c(C.LIST_CONFLICT)} §7resync §f${c(C.RESYNC)}",
            "§7sides ours §f${c(C.SIDE_OURS)} §7theirs §f${c(C.SIDE_THEIRS)} §7untagged §f${c(C.SIDE_UNTAGGED)} §7stale arrows §f${c(C.ARROW_STALE)}",
            "§7last: §f$lastDecision",
            "§7sound: §f$lastSound",
            "§8tuning: spread ${PuzzleSolvers.beamsSpread}sd x ${PuzzleSolvers.beamsSpreadLines} (sd ${PuzzleArrows.ARROW_SPREAD}) punch ping+${PuzzleSolvers.beamsPunchSlack}t arrow ${PuzzleSolvers.beamsArrowTicks}t teammate reach ${PuzzleSolvers.beamsOthersReach}b",
            "§8data: $n lanterns, ${data.validCount}+${data.learned} solutions, ${data.wrongCount} wrong, ${file.rooms} rooms, miss ${file.missRate} (n ${file.missRateLinks}), prior wrong ${file.priorWrong}, data bar ${file.maxPWrong}",
            "§8numbers: side ${SIDE_TICKS}t/${SIDE_DIST}b link ${LINK_SPREAD}t revert ${REVERT_TICKS}t beams $BEAMS hearing $HEARING-$HEARING_MARGIN reach+$REACH_SLACK grow $ARROW_HIT_GROW stuck $STUCK_REACH speed $MAX_AXIS_SPEED exact ${BeamsRules.REACH_EXACT_HITS} hits",
        )
    }

    fun drawDebug(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        if (!example && realIndex.isEmpty()) return 0 to 0
        var w = 0
        var h = 0
        for (line in debugLines(example)) {
            w = maxOf(w, g.textDim(line, 0, h, Colors.WHITE).first)
            h += mc.font.lineHeight + 1
        }
        return w to h
    }
}
