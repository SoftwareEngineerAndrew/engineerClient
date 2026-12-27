package com.engineerclient.devices

import com.engineerclient.EngineerClient.mc
import adm.ec.events.core.GateState
import adm.ec.events.*
import adm.ec.events.core.on
import adm.ec.utils.alert
import adm.ec.utils.modMessage
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.terminals.P3Progress
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

// Arrows Device (i4): hit targets, current target, Terminator aim cubes.
object DevArrows {
    fun reset() {
        markedPositions.fill(false)
        targetPosition = -1
        optimalAimPositions = 0
        drawnVer++
    }

    // New attempt (P3 Sim restore): reset + not done.
    fun restart() { reset(); isDeviceComplete = false }

    // 9 targets on wall z=50: x 68/66/64 × y 130/128/126, numbered row-major from top-left.
    private const val TARGETS = 9
    private const val PAIRS = 6

    private val deviceCompleteRegex = Regex("^(.{1,16}) completed a device! \\((\\d)/(\\d)\\)$")
    private val roomBoundingBox = AABB(20.0, 100.0, 30.0, 89.0, 151.0, 51.0)

    // Dev recorder reads these four by name.
    private val markedPositions = BooleanArray(TARGETS)
    private var targetPosition = -1
    private var isDeviceComplete = false
    private var optimalAimPositions = 0

    private val targetBox = Array(TARGETS) { AABB(BlockPos(68 - it % 3 * 2, 130 - it / 3 * 2, 50)).inflate(0.006) }

    // Pair = 2 adjacent targets one Terminator shot between them hits.
    private fun pairLeft(p: Int) = p / 2 * 3 + p % 2
    private val pairMid = Array(PAIRS) { Vec3(68 - pairLeft(it) % 3 * 2 - 1 + 0.5, 130 - pairLeft(it) / 3 * 2 + 0.5, 50.5) }
    private val pairCube = Array(PAIRS) { AABB.unitCubeFromLowerCorner(pairMid[it].add(-0.5, -0.5, -0.1)) }

    private val aims = IntArray(3)
    // retained boxes (World Overlays): bumped wherever marked/target/aims change (reset, target block updates, planAims)
    private var drawnVer = 0L
    private val layer = OverlayLayer(OverlayOwner.DEV_ARROWS, "targets")

    // set by i4 Aim (Devgineer jar only)
    var aimsReplaced: () -> Boolean = { false }

    private val showAims get() = Devices.showAimPositions && !aimsReplaced()

    private val inP3 get() = Devices.arrowsOn && (DungeonUtils.getF7Phase() == M7Phases.P3 || (DungeonUtils.getF7Phase() == M7Phases.P2 && isPlayerInRoom))

    private val isPlayerInRoom: Boolean
        get() = mc.player?.let { roomBoundingBox.contains(it.position()) } == true

    internal fun isDeviceCompleteForTest(): Boolean = isDeviceComplete

    internal fun applyTargetTransitionForTest(index: Int, oldWasEmerald: Boolean, newIsEmerald: Boolean, newIsBlue: Boolean) {
        if (index !in 0 until TARGETS) return
        if (newIsEmerald) {
            isDeviceComplete = false
            markedPositions[index] = false
            targetPosition = index
            drawnVer++
        } else if (newIsBlue && (oldWasEmerald || targetPosition == index)) {
            markedPositions[index] = true
            if (targetPosition == index) targetPosition = -1
            drawnVer++
        }
    }

    internal fun shouldCompleteFromChat(section: Int, inRoom: Boolean, isSelf: Boolean, markedCount: Int): Boolean =
        section == 4 || (inRoom && isSelf && markedCount >= 7)

    internal fun isMarkedForTest(index: Int): Boolean = index in 0 until TARGETS && markedPositions[index]
    internal fun targetPositionForTest(): Int = targetPosition

    internal fun shouldRenderForTest(inP3: Boolean, inRoom: Boolean, completed: Boolean): Boolean =
        inP3 && inRoom && !completed

    fun install() {
        on<BlockUpdateEvent>(gate = adm.ec.events.core.GateState.F7) {
            val i = targetAt(pos)
            if (i < 0 || !inP3) return@on
            val blue = Blocks.DYED_TERRACOTTA.pick(DyeColor.BLUE)
            val newIsEmerald = updated.block == Blocks.EMERALD_BLOCK
            val newIsBlue = updated.block == blue
            val oldWasEmerald = old.block == Blocks.EMERALD_BLOCK
            if (newIsBlue && (oldWasEmerald || targetPosition == i)) {
                markedPositions[i] = true
                if (targetPosition == i) targetPosition = -1
                drawnVer++
                if (showAims) planAims(i)
            } else if (newIsEmerald) {
                isDeviceComplete = false
                markedPositions[i] = false
                targetPosition = i
                drawnVer++
                if (showAims) planAims(i)
            }
        }

        on<TickEvent.End>(gate = GateState.F7) {
            val phase = DungeonUtils.getF7Phase()
            if ((phase == M7Phases.P1 || phase == M7Phases.P4 || phase == M7Phases.P5) &&
                (markedPositions.any { it } || targetPosition >= 0)
            ) {
                restart()
            }
        }

        on<RenderExtractEvent>(gate = adm.ec.events.core.GateState.F7) {
            if (!inP3 || !isPlayerInRoom || isDeviceComplete) return@on
            // depthCheck setting means "Marked blocks show through walls" -> disable depth test when true.
            val depth = !Devices.depthCheck
            val aimsShown = showAims
            val key = OverlayKeys.versioned(
                OverlayKeys.L_DEV_ARROWS, drawnVer, OverlayKeys.pack(Devices.markedColor.rgba, Devices.targetColor.rgba),
                OverlayKeys.pack(Devices.firstAimColor.rgba, Devices.secondAimColor.rgba), OverlayKeys.pack(Devices.thirdAimColor.rgba, OverlayKeys.bits(depth, aimsShown).toInt()),
            )
            layer.draw(this, key) { boxes ->
                val markedLine = Devices.markedColor.withAlpha(1f)
                val targetLine = Devices.targetColor.withAlpha(1f)
                for (i in 0 until TARGETS) if (markedPositions[i]) {
                    boxes.filled(targetBox[i], Devices.markedColor, depth)
                    boxes.outline(targetBox[i], markedLine, depth = depth)
                }
                if (targetPosition >= 0) {
                    boxes.filled(targetBox[targetPosition], Devices.targetColor, depth)
                    boxes.outline(targetBox[targetPosition], targetLine, depth = depth)
                }
                if (aimsShown) for (k in 0 until optimalAimPositions) {
                    val color = when (k) { 0 -> Devices.firstAimColor; 1 -> Devices.secondAimColor; else -> Devices.thirdAimColor }
                    boxes.filled(pairCube[aims[k]], color, depth)
                }
            }
        }

        on<LevelEvent.Load> { restart() }
        on<LevelEvent.Unload> { restart() }
        on<P3Progress.Core> { restart() }

        on<MessageEvent.Chat>(chat = adm.ec.events.core.ChatKeys.contains(" completed a device! (")) {
            if (isDeviceComplete || !text.contains(" completed a device! (") || !inP3) return@on
            val who = deviceCompleteRegex.find(text)?.groupValues?.get(1)
            val isSelf = who == mc.player?.name?.string
            if (shouldCompleteFromChat(P3Progress.section, isPlayerInRoom, isSelf, markedPositions.count { it })) {
                onComplete("Chat")
            }
        }

        // gate F7: inP3 needs getF7Phase() == P3
        on<EntityEvent.SetData>(gate = GateState.F7) {
            val stand = entity as? ArmorStand ?: return@on
            if (isDeviceComplete || !inP3 || !isPlayerInRoom) return@on
            if (stand.customName?.string == "Active" &&
                stand.x in 58.0..72.0 && stand.y in 122.0..136.0 && stand.z in 30.0..54.0 &&
                markedPositions.any { it }
            ) {
                onComplete("Entity")
            }
        }
    }

    private fun onComplete(method: String) {
        isDeviceComplete = true

        if (Devices.completeAlert) {
            modMessage("§aSharp shooter device complete §7($method)")
            alert("§aDevice Complete")
        }
        reset()
    }

    private fun targetAt(pos: BlockPos): Int {
        val dx = 68 - pos.x
        val dy = 130 - pos.y
        if (pos.z != 50 || dx !in 0..4 || dy !in 0..4 || dx % 2 != 0 || dy % 2 != 0) return -1
        return dy / 2 * 3 + dx / 2
    }

    private fun open(p: Int): Int {
        val left = pairLeft(p)
        return (if (markedPositions[left]) 0 else 1 shl left) or (if (markedPositions[left + 1]) 0 else 1 shl (left + 1))
    }

    private fun touches(p: Int, target: Int) = pairLeft(p) == target || pairLeft(p) + 1 == target

    // Pair through target hitting most, then 2× pair adding most new hits (ties: more hits, then nearer last aim).
    private fun planAims(target: Int) {
        drawnVer++
        optimalAimPositions = 0
        var first = -1
        for (p in 0 until PAIRS) {
            if (!touches(p, target)) continue
            val n = Integer.bitCount(open(p))
            if (n > 0 && (first < 0 || n > Integer.bitCount(open(first)))) first = p
        }
        if (first < 0) return
        aims[0] = first
        optimalAimPositions = 1
        var covered = open(first)

        repeat(2) {
            val last = pairMid[aims[optimalAimPositions - 1]]
            var best = -1
            var bestNew = 0
            var bestAll = 0
            var bestDist = 0.0
            for (p in 0 until PAIRS) {
                if (touches(p, target) || chosen(p)) continue
                val bits = open(p)
                if (bits == 0) continue
                val new = Integer.bitCount(bits and covered.inv())
                val all = Integer.bitCount(bits)
                val dist = last.distanceTo(pairMid[p])
                if (best < 0 || new > bestNew || new == bestNew && (all > bestAll || all == bestAll && dist < bestDist)) {
                    best = p; bestNew = new; bestAll = all; bestDist = dist
                }
            }
            if (best < 0) return
            aims[optimalAimPositions++] = best
            covered = covered or open(best)
        }
    }

    private fun chosen(p: Int): Boolean {
        for (k in 0 until optimalAimPositions) if (aims[k] == p) return true
        return false
    }
}
