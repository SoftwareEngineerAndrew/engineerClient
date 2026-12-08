package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod.mc
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.center
import com.adm.utils.playSoundAtPlayer
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.drawStyledBox
import com.adm.utils.render.drawTracer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import java.util.concurrent.CopyOnWriteArraySet

object WeirdosSolver {
    private var correctPos: BlockPos? = null
    private var wrongPositions = CopyOnWriteArraySet<BlockPos>()

    fun onNPCMessage(npc: String, msg: String, sound: Boolean) {
        if (solutions.none { it.matches(msg) } && wrong.none { it.matches(msg) }) return
        val correctNPC = mc.level?.entitiesForRendering()?.find { it is ArmorStand && it.name.string == npc } ?: return
        val room = DungeonUtils.currentRoom ?: return
        val relativePos = room.getRelativeCoords(BlockPos(correctNPC.x.toInt() - 1, 69, correctNPC.z.toInt() - 1))
        val pos = room.getRealCoords(relativePos.offset(1, 0, 0))

        if (solutions.any { it.matches(msg) }) {
            correctPos = pos
            if (sound) playSoundAtPlayer(SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, 2f, 1f)
        } else wrongPositions.add(pos)
    }

    fun onRenderWorld(event: RenderExtractEvent, weirdosColor: Color, weirdosWrongColor: Color, weirdosStyle: BoxStyle) {
        if (DungeonUtils.currentRoomName != "Three Weirdos") return
        correctPos?.let { event.drawStyledBox(AABB(it), weirdosColor, weirdosStyle) }
        wrongPositions.forEach {
            event.drawStyledBox(AABB(it), weirdosWrongColor, weirdosStyle)
        }
    }

    fun tracer(event: RenderExtractEvent, color: Color) {
        if (DungeonUtils.currentRoomName != "Three Weirdos") return
        correctPos?.let { event.drawTracer(it.center, color, false) }
    }

    fun isWrongClick(pos: BlockPos): Boolean {
        if (DungeonUtils.currentRoomName != "Three Weirdos" || mc.level?.getBlockState(pos)?.block != Blocks.CHEST) return false
        return correctPos?.let { it != pos } ?: (pos in wrongPositions)
    }

    fun isRight(pos: BlockPos) = pos == correctPos && DungeonUtils.currentRoomName == "Three Weirdos"

    fun reset() {
        correctPos = null
        wrongPositions.clear()
    }

    private val solutions = listOf(
        Regex("The reward is not in my chest!"),
        Regex("At least one of them is lying, and the reward is not in .+'s chest.?"),
        Regex("My chest doesn't have the reward. We are all telling the truth.?"),
        Regex("My chest has the reward and I'm telling the truth!"),
        Regex("The reward isn't in any of our chests.?"),
        Regex("Both of them are telling the truth. Also, .+ has the reward in their chest.?"),
    )

    private val wrong = listOf(
        Regex("One of us is telling the truth!"),
        Regex("They are both telling the truth. The reward isn't in .+'s chest."),
        Regex("We are all telling the truth!"),
        Regex(".+ is telling the truth and the reward is in his chest."),
        Regex("My chest doesn't have the reward. At least one of the others is telling the truth!"),
        Regex("One of the others is lying."),
        Regex("They are both telling the truth, the reward is in .+'s chest."),
        Regex("They are both lying, the reward is in my chest!"),
        Regex("The reward is in my chest."),
        Regex("The reward is not in my chest. They are both lying."),
        Regex(".+ is telling the truth."),
        Regex("My chest has the reward.")
    )
}