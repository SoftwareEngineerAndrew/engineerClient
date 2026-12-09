package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod.mc
import com.adm.events.BlockUpdateEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.RoomEnterEvent
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers.onPuzzleComplete
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.Color.Companion.multiplyAlphaRgba
import com.adm.utils.render.BoxStyle
import com.engineerclient.render.overlay.BoxBatchKeys
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.Mob
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap

object BeamsSolver {
    private var scanned = false
    private var lanternPairs: List<List<Int>> = JsonResourceLoader.loadJson(Identifier.fromNamespaceAndPath("engineerclient", "puzzles/creeper-beams-solutions.json")) ?: emptyList()

    private var currentLanternPairs = ConcurrentHashMap<BlockPos, Pair<BlockPos, Color>>()

    // render-side copy of currentLanternPairs, same order: 2 boxes + tracer per pair
    private var boxes = emptyArray<AABB>()
    private var fills = emptyArray<AABB>()
    private var tracers = emptyArray<List<Vec3>>()
    private var baseColors = emptyArray<Color>()
    private var drawColors = emptyArray<Color>()
    private var drawAlpha = Float.NaN
    // retained boxes + pair lines: change only when the lantern pairs are recalculated (pairsVer) or the look settings change
    private var pairsVer = 0L
    private val layer = OverlayLayer(OverlayOwner.PUZZLES, "beams")
    private val tracerLayer = OverlayTracer(OverlayOwner.PUZZLES, "beamsTracer")

    fun onRoomEnter(event: RoomEnterEvent) = with(event.room) {
        if (this?.data?.name != "Creeper Beams") return@with reset()
        recalculateLanternPairs(this)
    }

    private fun recalculateLanternPairs(room: DungeonRoom) {
        val level = mc.level
        currentLanternPairs.clear()
        partners.clear()
        lanternPairs.forEachIndexed { index, list ->
            val a = room.getRealCoords(BlockPos(list[0], list[1], list[2]))
            val b = room.getRealCoords(BlockPos(list[3], list[4], list[5]))
            val blockA = level?.getBlockState(a)?.block
            val blockB = level?.getBlockState(b)?.block
            if (blockA == Blocks.SEA_LANTERN && blockB == Blocks.SEA_LANTERN) currentLanternPairs[a] = b to colors[index % colors.size]
            if (blockA.isBeamEnd() && blockB.isBeamEnd()) { partners[a] = b; partners[b] = a }
        }
        val pairs = currentLanternPairs.entries.toList()
        boxes = Array(pairs.size * 2) { AABB(if (it % 2 == 0) pairs[it / 2].key else pairs[it / 2].value.first) }
        fills = Array(boxes.size) { boxes[it].inflate(0.00005) }
        tracers = Array(pairs.size) { listOf(pairs[it].key.center, pairs[it].value.first.center) }
        baseColors = Array(pairs.size) { pairs[it].value.second }
        drawAlpha = Float.NaN
        pairsVer++
    }

    private fun Block?.isBeamEnd() = this == Blocks.SEA_LANTERN || this == Blocks.PRISMARINE

    fun onRenderWorld(event: RenderExtractEvent, beamStyle: BoxStyle, beamsTracer: Boolean, beamsAlpha: Float) {
        val boxes = boxes
        if (boxes.isEmpty() || DungeonUtils.currentRoomName != "Creeper Beams") return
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

    // selected lantern's partner, else nearest lantern of an unlinked pair
    fun tracer(event: RenderExtractEvent, color: Color) {
        if (DungeonUtils.currentRoomName != "Creeper Beams") return
        val level = mc.level ?: return
        val player = mc.player ?: return
        var to = selected?.let { partners[it] }?.takeIf { level.getBlockState(it).block == Blocks.SEA_LANTERN }
        if (to == null) {
            var best = Double.MAX_VALUE
            for ((a, pair) in currentLanternPairs) for (pos in arrayOf(a, pair.first)) {
                val d = player.distanceToSqr(pos.center)
                if (d < best) { best = d; to = pos }
            }
        }
        tracerLayer.draw(event, (to ?: return).center, color, false)
    }

    fun onBlockChange(event: BlockUpdateEvent) {
        if (DungeonUtils.currentRoomName != "Creeper Beams") return
        if (event.old.isAir && event.updated.block == Blocks.CHEST && event.pos == DungeonUtils.currentRoom?.getRealCoords(BlockPos(15, 69, 15))) onPuzzleComplete("Creeper Beams")
        if (event.pos == selected && event.updated.block == Blocks.PRISMARINE) selected = null
        if (
            event.old.block.equalsOneOf(Blocks.PRISMARINE, Blocks.SEA_LANTERN) &&
            event.updated.block.equalsOneOf(Blocks.PRISMARINE, Blocks.SEA_LANTERN)
        ) {
            mc.execute {
                recalculateLanternPairs(DungeonUtils.currentRoom ?: return@execute)
            }
            return
        }
    }

    // selection is per player: only select sound at lantern you just hit is yours
    fun onSound(packet: ClientboundSoundPacket) {
        if (packet.sound.value() != SoundEvents.ELDER_GUARDIAN_HURT || DungeonUtils.currentRoomName != "Creeper Beams") return
        val pos = BlockPos.containing(packet.x, packet.y, packet.z)
        mc.execute {
            if ((mine.remove(pos) ?: 0L) < System.currentTimeMillis()) return@execute
            selected = if (packet.pitch > 1.9f) null else pos
        }
    }

    fun blocksPunch(): Boolean {
        if (!active()) return false
        val pos = (mc.hitResult as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK }?.blockPos ?: return false
        if (!isLantern(pos)) return false
        if (wrong(ownArrows() + Hit(pos, 0, arrow = false, new = true))) { PuzzleSolvers.blocked(); return true }
        mine[pos] = System.currentTimeMillis() + MINE_MS
        return false
    }

    fun wantsShots() = active()

    fun blocksShot(shot: List<PuzzleArrows.Flight>): Boolean {
        if (!active()) return false
        return wrong(ownArrows() + landings(shot, new = true))
    }

    fun fired(shot: List<PuzzleArrows.Flight>) {
        if (!active()) return
        for (hit in landings(shot, new = true)) mine[hit.pos] = System.currentTimeMillis() + MINE_MS
    }

    private class Hit(val pos: BlockPos, val tick: Int, val arrow: Boolean, val new: Boolean)

    private fun active() = PuzzleSolvers.enabled && PuzzleSolvers.beamsBlockWrong && DungeonUtils.inClear &&
        DungeonUtils.currentRoomName == "Creeper Beams" && partners.isNotEmpty()

    private fun ownArrows() = landings(PuzzleArrows.flying(own = true), new = false)

    private fun landings(flights: List<PuzzleArrows.Flight>, new: Boolean): List<Hit> {
        val player = mc.player ?: return emptyList()
        val stops = mc.level?.getEntitiesOfClass(Mob::class.java, player.boundingBox.inflate(32.0))?.map { it.boundingBox.inflate(0.3) } ?: emptyList()
        return flights.mapNotNull { f ->
            val land = PuzzleArrows.land(f, emptyList(), stops) ?: return@mapNotNull null
            land.block?.takeIf(::isLantern)?.let { Hit(it, land.tick, arrow = true, new = new) }
        }
    }

    private fun isLantern(pos: BlockPos): Boolean {
        val block = mc.level?.getBlockState(pos)?.block ?: return false
        val y = DungeonUtils.currentRoom?.getRelativeCoords(pos)?.y ?: return false
        return (block == Blocks.SEA_LANTERN && y >= 68) || (block == Blocks.PRISMARINE && partners.containsKey(pos))
    }

    // hits resolve in order (1 counted arrow/player/10t): nothing selected -> only a solution lantern, then only its partner; solution beam already up never removed
    private fun wrong(hits: List<Hit>): Boolean {
        val level = mc.level ?: return false
        var sel = selected
        var lastArrow = Int.MIN_VALUE / 2
        val linked = HashSet<BlockPos>()
        fun lit(pos: BlockPos) = pos !in linked && level.getBlockState(pos).block == Blocks.SEA_LANTERN
        for (hit in hits.sortedBy { it.tick }) {
            if (hit.arrow) { if (hit.tick - lastArrow < ARROW_GATE) continue; lastArrow = hit.tick }
            val ok = if (lit(hit.pos)) {
                val s = sel
                val good = if (s == null) partners.containsKey(hit.pos) else partners[s] == hit.pos
                if (s == null) sel = hit.pos else { if (good) { linked += s; linked += hit.pos }; sel = null }
                good
            } else partners[hit.pos]?.let { lit(it) } ?: true
            if (!ok && hit.new) return true
        }
        return false
    }

    fun reset() {
        scanned = false
        currentLanternPairs.clear()
        boxes = emptyArray()
        fills = emptyArray()
        tracers = emptyArray()
        baseColors = emptyArray()
        pairsVer++
        partners.clear()
        mine.clear()
        selected = null
    }

    private const val ARROW_GATE = 10
    private const val MINE_MS = 3000L
    private val partners = ConcurrentHashMap<BlockPos, BlockPos>()
    private val mine = ConcurrentHashMap<BlockPos, Long>()
    private var selected: BlockPos? = null

    private val colors = listOf(Colors.MINECRAFT_GOLD, Colors.MINECRAFT_GREEN, Colors.MINECRAFT_LIGHT_PURPLE, Colors.MINECRAFT_DARK_AQUA, Colors.MINECRAFT_YELLOW, Colors.MINECRAFT_DARK_RED, Colors.WHITE, Colors.MINECRAFT_DARK_PURPLE)
}
