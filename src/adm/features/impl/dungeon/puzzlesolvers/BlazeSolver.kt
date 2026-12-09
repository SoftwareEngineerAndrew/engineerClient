package com.adm.features.impl.dungeon.puzzlesolvers

import com.engineerclient.party.PartyChat
import com.adm.AdmMod.mc
import com.adm.events.EntityEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.RoomEnterEvent
import com.adm.utils.Color
import com.adm.utils.NameMemo
import com.adm.utils.render.BoxStyle
import com.engineerclient.render.overlay.BoxBatchKeys
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import com.adm.utils.skyblock.dungeon.DungeonListener
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.Puzzle
import com.adm.utils.skyblock.dungeon.PuzzleStatus
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.Blaze
import net.minecraft.world.phys.AABB

object BlazeSolver {
    private class Target(val stand: ArmorStand, var hp: Int)

    // shooting order; stand's blaze = entity id - 1
    private val blazes = ArrayList<Target>(10)

    val inBlazeRoom: Boolean
        get() {
            val name = DungeonUtils.currentRoom?.data?.name ?: return false
            return name == "Lower Blaze" || name == "Higher Blaze"
        }

    fun isBlazeTag(entity: Entity): Boolean {
        if (entity !is ArmorStand || blazes.isEmpty() || !inBlazeRoom) return false
        val id = entity.id
        for (i in blazes.indices) if (blazes[i].stand.id == id) return true
        return false
    }

    private val hpOf = NameMemo({ n -> maxHealth(n.string) })
    private var roomFound = false

    private fun inBlazeTile(e: Entity): Boolean {
        val col = (Mth.floor(e.x) + 201) shr 5
        val row = (Mth.floor(e.z) + 201) shr 5
        if (col !in 0..5 || row !in 0..5) return false
        val name = DungeonScan.tiles[row * 6 + col].room?.data?.name ?: return false
        return name == "Lower Blaze" || name == "Higher Blaze"
    }

    // tags resend only on hp change -> tags seen before room scan picked up after it
    fun onTick(solving: Boolean) {
        if (roomFound) return
        var found = false
        for (t in DungeonScan.tiles) {
            val name = t.room?.data?.name ?: continue
            if (name == "Lower Blaze" || name == "Higher Blaze") { found = true; break }
        }
        if (!found) return
        roomFound = true
        if (!solving) return
        val level = mc.level ?: return
        for (e in level.entitiesForRendering()) if (e is ArmorStand) consider(e)
    }

    fun onEntityData(event: EntityEvent.SetData) {
        val stand = event.entity as? ArmorStand ?: return
        consider(stand)
    }

    private fun consider(stand: ArmorStand) {
        if (!DungeonUtils.inClear || stand.isDeadOrDying) return
        val custom = stand.customName ?: return
        if (!inBlazeTile(stand)) return
        val hp = hpOf[stand, custom] ?: return
        val uuid = stand.uuid
        // some tags show 600/600 placeholder for a few ticks before real hp
        for (i in blazes.indices) {
            val known = blazes[i]
            if (known.stand.uuid != uuid) continue
            if (known.hp == hp) return
            known.hp = hp
            order(DungeonUtils.currentRoom?.data?.name)
            return
        }
        blazes.add(Target(stand, hp))
        order(DungeonUtils.currentRoom?.data?.name)
    }

    // tag "[Lv11] <icon> Blaze 120/1,200❤"; icon = resource-pack glyph, only level/name/hp fixed
    private fun maxHealth(tag: String): Int? {
        if (!tag.endsWith('❤') || !tag.startsWith("[Lv") || !tag.contains(" Blaze ")) return null
        val slash = tag.lastIndexOf('/')
        if (slash < 0 || slash + 1 >= tag.length - 1) return null
        var hp = 0
        for (i in slash + 1 until tag.length - 1) {
            val c = tag[i]
            if (c == ',') continue
            if (c !in '0'..'9') return null
            hp = hp * 10 + (c - '0')
        }
        return hp
    }

    private fun order(room: String?) {
        if (room == "Lower Blaze") blazes.sortByDescending { it.hp } else blazes.sortBy { it.hp }
    }

    fun onRoomEnter(event: RoomEnterEvent) {
        if (blazes.size > 1) order(event.room?.data?.name)
    }

    fun onEntityRemove(event: EntityEvent.Remove) {
        if (blazes.isNotEmpty()) drop(event.entity.id)
    }

    private fun drop(standId: Int): Boolean {
        for (i in blazes.indices) if (blazes[i].stand.id == standId) { blazes.removeAt(i); return true }
        return false
    }

    fun onEntityDeath(event: EntityEvent.Event, sendComplete: Boolean) {
        if (event.id != 3.toByte() || event.entity !is Blaze || blazes.isEmpty()) return
        if (!drop(event.entity.id + 1) || blazes.isNotEmpty() || !inBlazeRoom) return
        DungeonListener.puzzles.find { it == Puzzle.BLAZE }?.status = PuzzleStatus.Completed
        PuzzleSolvers.onPuzzleComplete(DungeonUtils.currentRoomName)
        if (sendComplete) PartyChat.say("Blaze puzzle solved!")
    }

    // common shoot-from block (Higher: also etherwarp target), room frame
    private val HIGHER_SPOT = BlockPos(9, 95, 18)
    private val LOWER_SPOT = BlockPos(21, 56, 15)
    private var spotRoom: DungeonRoom? = null
    // every assignment bumps spotVersion (the spot layer's key; was the box's identity hash)
    private var spotBox: AABB? = null
        set(v) { if (v !== field) { field = v; spotVersion.bump() } }
    private val spotVersion = com.engineerclient.render.overlay.ContentVersion()
    private val spotLayer = OverlayLayer(OverlayOwner.PUZZLES, "blazeSpot")
    private val blazeLayer = OverlayLayer(OverlayOwner.PUZZLES, "blazes")
    private val tracerLayer = OverlayTracer(OverlayOwner.PUZZLES, "blazeTracer")

    fun renderSpot(event: RenderExtractEvent, color: Color) {
        val room = DungeonUtils.currentRoom ?: return
        val name = room.data?.name
        if (name != "Lower Blaze" && name != "Higher Blaze") return
        if (Puzzle.BLAZE.status == PuzzleStatus.Completed) return
        if (spotRoom !== room || spotBox == null) {
            if (room.clayPos == null) return
            spotBox = AABB(room.getRealCoords(if (name == "Higher Blaze") HIGHER_SPOT else LOWER_SPOT))
            spotRoom = room
        }
        val box = spotBox!!
        spotLayer.draw(event, OverlayKeys.versioned(OverlayKeys.L_BLAZE_SPOT, spotVersion.value.toLong(), color.rgba.toLong())) { batch ->
            batch.styled(box, color, BoxStyle.FILLED_OUTLINE, false)
        }
    }

    private fun box(stand: ArmorStand): AABB = stand.boundingBox.inflate(0.5, 1.0, 0.5).move(0.0, -1.0, 0.0)

    fun onRenderWorld(event: RenderExtractEvent, blazeLineNext: Boolean, blazeLineAmount: Int, blazeStyle: BoxStyle, blazeFirstColor: Color, blazeSecondColor: Color, blazeThirdColor: Color, blazeAllColor: Color, blazeLineWidth: Float) {
        if (blazes.isEmpty() || !inBlazeRoom) return
        // key = every drawn input: each stand's box (stands can drift) + order, colours, style, line settings
        var key = OverlayKeys.versioned(
            OverlayKeys.L_BLAZE, blazes.size.toLong(), OverlayKeys.pack(blazeFirstColor.rgba, blazeSecondColor.rgba), OverlayKeys.pack(blazeThirdColor.rgba, blazeAllColor.rgba),
            (blazeStyle.ordinal.toLong() shl 40) or (blazeLineAmount.toLong() shl 8) or OverlayKeys.bits(blazeLineNext),
        )
        key = BoxBatchKeys.mix(key, blazeLineWidth)
        for (i in blazes.indices) {
            val b = blazes[i].stand.boundingBox
            key = BoxBatchKeys.mix(BoxBatchKeys.mix(BoxBatchKeys.mix(key, b.minX), b.minY), b.minZ)
            key = BoxBatchKeys.mix(BoxBatchKeys.mix(BoxBatchKeys.mix(key, b.maxX), b.maxY), b.maxZ)
        }
        blazeLayer.draw(event, key) { batch ->
            for (i in blazes.indices) {
                val color = when (i) {
                    0 -> blazeFirstColor
                    1 -> blazeSecondColor
                    2 -> blazeThirdColor
                    else -> blazeAllColor
                }
                val aabb = box(blazes[i].stand)
                batch.styled(aabb, color, blazeStyle, true)
                // = drawLine(listOf(prev centre, this centre), color, depth = true, thickness = blazeLineWidth)
                if (blazeLineNext && i in 1..blazeLineAmount)
                    batch.segment(blazes[i - 1].stand.boundingBox.center, aabb.center, color.rgba, blazeLineWidth, true)
            }
        }
    }

    fun tracer(event: RenderExtractEvent, color: Color) {
        if (blazes.isEmpty() || !inBlazeRoom) return
        tracerLayer.draw(event, box(blazes[0].stand).center, color, false)
    }

    // each blaze must be hit after all earlier ones: in-flight arrows count; land first only if earlier tick
    fun wantsShots() = PuzzleSolvers.enabled && PuzzleSolvers.blazeBlockWrong && DungeonUtils.inClear && blazes.isNotEmpty() && inBlazeRoom

    fun blocksShot(shot: List<PuzzleArrows.Flight>): Boolean {
        if (!wantsShots()) return false
        val level = mc.level ?: return false
        val boxes = blazes.map { (level.getEntity(it.stand.id - 1) as? Blaze)?.boundingBox?.inflate(0.3) ?: box(it.stand) }

        val firstHit = IntArray(boxes.size) { Int.MAX_VALUE }
        for (arrow in PuzzleArrows.flying(own = false)) {
            val land = PuzzleArrows.land(arrow, boxes) ?: continue
            if (land.box >= 0 && land.tick < firstHit[land.box]) firstHit[land.box] = land.tick
        }
        return shot.any { arrow ->
            val land = PuzzleArrows.land(arrow, boxes)
            land != null && land.box >= 0 && (0 until land.box).any { firstHit[it] >= land.tick }
        }
    }

    fun unload() {
        reset()
        roomFound = false
    }

    fun reset() {
        blazes.clear()
        hpOf.clear()
        spotRoom = null
        spotBox = null
    }
}
