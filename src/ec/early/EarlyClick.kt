package com.engineerclient.early

import adm.ec.events.LevelEvent
import adm.ec.events.core.listen
import adm.ec.events.core.on
import adm.ec.AdmMod.mc
import com.engineerclient.mixin.MinecraftAccessor
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.shapes.VoxelShape

// Clicks on a block Hypixel is about to place (secret chest on arrival, SS buttons returning). Not in world yet -> raycast after
// game pick (afterPick, EarlyClickMixin), click held and sent to land t after placement. Sources: Devices/SS, SecretPing.
object EarlyClick {
    interface Spots {
        fun spots(out: MutableMap<BlockPos, VoxelShape>)
        // sendAt: send time so click lands t after block placed; null = unknown. takes: held = clicks already waiting on these spots.
        fun sendAt(pos: BlockPos): Long?
        fun takes(pos: BlockPos, held: Int): Boolean = true
    }

    private class Held(val pos: BlockPos, val hit: BlockHitResult, val from: Spots)

    // Hypixel drops a player's clicks <~50 ms apart.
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

    fun install() {
        on<LevelEvent.Load> { held.clear(); hit = null; hitFrom = null }
    }

    // After game pick, each frame+tick: spot in front of picked target wins; due held clicks sent.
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

    // Right click on a spot: held, consumed.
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
        if (mc.gui.screen() != null) return
        val player = mc.player ?: return
        val level = mc.level ?: return
        val connection = mc.connection ?: return
        val eye = player.eyePosition
        val reach = player.blockInteractionRange()
        val delta = h.hit.location.subtract(eye)
        val distSq = delta.lengthSqr()
        if (distSq > reach * reach) return
        if (distSq > 1e-6 && delta.normalize().dot(player.lookAngle) < 0.3) return
        level.getBlockStatePredictionHandler().startPredicting().use {
            connection.send(ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, h.hit, it.currentSequence()))
        }
        player.swing(InteractionHand.MAIN_HAND, player.mainHandItem.interactAnimation, true)
    }
}
