package com.engineerclient.early

import com.adm.events.LevelEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.engineerclient.EngineerClient.mc
import com.engineerclient.mixin.MinecraftAccessor
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.shapes.VoxelShape

/**
 * Clicks on a block Hypixel is about to place (a secret chest as you arrive, Simon Says' buttons as they come back). It
 * isn't in your world yet, so its spot is raycast after the game's pick, and the click is held and sent to land the
 * tick after the block is placed.
 */
object EarlyClick {
    interface Spots {
        /** The spots a click can go to now, with their shapes. */
        fun spots(out: MutableMap<BlockPos, VoxelShape>)
        /** When a click on [pos] sent then lands the tick after its block is placed; null: not known yet. */
        fun sendAt(pos: BlockPos): Long?
        /** Whether a click on [pos] is wanted, with [held] of these spots' clicks waiting already. */
        fun takes(pos: BlockPos, held: Int): Boolean = true
    }

    private class Held(val pos: BlockPos, val hit: BlockHitResult, val from: Spots)

    /** Hypixel drops a player's clicks that come closer than about 50 ms apart. */
    private const val SPACING_NS = 50_000_000L

    private val sources = ArrayList<Spots>()
    private val held = ArrayDeque<Held>()
    private val spots = HashMap<BlockPos, VoxelShape>()
    private val owners = HashMap<BlockPos, Spots>()
    private val found = HashMap<BlockPos, VoxelShape>()
    private var hit: BlockHitResult? = null
    private var hitFrom: Spots? = null
    private var lastSent = 0L

    fun add(source: Spots) { sources += source }

    fun install() = listen {
        on<LevelEvent.Load> { held.clear(); hit = null; hitFrom = null }
    }

    /** After the game's pick, each frame and tick: a spot in front of what the game picked wins; held clicks due go out. */
    @JvmStatic
    fun afterPick(partialTicks: Float) {
        hit = null; hitFrom = null
        spots.clear(); owners.clear()
        for (s in sources) {
            found.clear()
            s.spots(found)
            for ((pos, shape) in found) { spots[pos] = shape; owners[pos] = s }
        }
        release()
        if (spots.isEmpty()) return
        val player = mc.player ?: return
        if (mc.cameraEntity !== player) return
        val eye = player.getEyePosition(partialTicks)
        val end = eye.add(player.getViewVector(partialTicks).scale(player.blockInteractionRange()))
        var best: BlockHitResult? = null
        var bestD = Double.MAX_VALUE
        for ((pos, shape) in spots) {
            val r = shape.clip(eye, end, pos) ?: continue
            val d = r.location.distanceToSqr(eye)
            if (d < bestD) { bestD = d; best = r }
        }
        val b = best ?: return
        val game = mc.hitResult
        if (game != null && game.type != HitResult.Type.MISS && game.location.distanceToSqr(eye) < bestD) return
        hit = b
        hitFrom = owners[b.blockPos]
        mc.hitResult = BlockHitResult.miss(b.location, b.direction, b.blockPos)
        mc.crosshairPickEntity = null
    }

    /** A right click on a spot: held, and nothing else happens. */
    @JvmStatic
    fun onUse(): Boolean {
        val b = hit ?: return false
        val from = hitFrom ?: return false
        val player = mc.player ?: return false
        if (from.takes(b.blockPos, held.count { it.from === from })) {
            held += Held(b.blockPos.immutable(), BlockHitResult(b.location, b.direction, b.blockPos, false), from)
            player.swing(InteractionHand.MAIN_HAND, player.mainHandItem.interactAnimation, false)
        }
        (mc as MinecraftAccessor).`ec$setRightClickDelay`(4)
        release()
        return true
    }

    private fun release() {
        val now = System.nanoTime()
        while (true) {
            val h = held.firstOrNull() ?: return
            val at = h.from.sendAt(h.pos)
            if (at == null) {
                if (owners[h.pos] !== h.from) { held.removeFirst(); continue }
                return
            }
            if (now < at || now - lastSent < SPACING_NS) return
            held.removeFirst()
            send(h)
            lastSent = now
        }
    }

    private fun send(h: Held) {
        val level = mc.level ?: return
        val connection = mc.connection ?: return
        level.getBlockStatePredictionHandler().startPredicting().use {
            connection.send(ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, h.hit, it.currentSequence()))
        }
    }
}
