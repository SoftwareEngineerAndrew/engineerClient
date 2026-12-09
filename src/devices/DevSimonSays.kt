package com.engineerclient.devices

import com.engineerclient.party.PartyChat
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.EngineerClient.mc
import com.adm.events.BlockInteractEvent
import com.adm.events.BlockUpdateEvent
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.utils.playSoundSettings
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.AABB

object DevSimonSays {
    private val startButton = BlockPos(110, 121, 91)
    const val BUTTONS_X = 110
    const val LAMPS_X = 111

    fun onBoard(pos: BlockPos, x: Int = BUTTONS_X) = pos.x == x && pos.y in 120..123 && pos.z in 92..95
    val clickInOrder = ArrayList<BlockPos>()
    private val layer = OverlayLayer(OverlayOwner.DEV_SIMON_SAYS, "solution")
    var clickNeeded = 0
        set(value) { if (field != value) { field = value; version++ } }
    // bumped whenever clickInOrder or clickNeeded changes (solution layer key)
    private var version = 0
    private var startClickCounter = 0
    // pre-first-buttons phase: start button spammable only now; fail's restart re-arms
    private var firstPhase = true
    private var stopped = true

    fun deviceStopped() { stopped = true }

    fun install() {
        on<LevelEvent.Load> { reset() }
        on<MessageEvent.Chat>(chat = com.adm.events.core.ChatKeys.exact(F7Boss.GOLDOR_START)) { if (message == F7Boss.GOLDOR_START) { startClickCounter = 0; firstPhase = true; stopped = true } }
        // the device only exists in the F7 boss (or a local practice world)
        on<BlockUpdateEvent>(gate = com.adm.events.core.GateState.F7) {
            if (!Devices.simonSaysOn || !Devices.blockWrongStart) return@on
            if (pos == startButton) {
                // only a press starting new attempt arms it; start press on running device = fail
                if (stopped && updated.block is ButtonBlock && updated.getValue(BlockStateProperties.POWERED)) { firstPhase = true; stopped = false }
            } else if (onBoard(pos) && updated.block is ButtonBlock && old.block !is ButtonBlock) {
                stopped = false
                if (firstPhase) { firstPhase = false; startClickCounter = 0 }
            }
        }

        on<BlockInteractEvent> {
            if (!Devices.simonSaysOn || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            val sneaking = mc.player?.isShiftKeyDown == true
            if (pos == startButton && Devices.blockWrongStart && firstPhase) {
                if (startClickCounter++ >= Devices.maxStartClicks && !sneaking) {
                    if (Devices.customClickSounds) playSoundSettings(Devices.wrongSound())
                    cancel()
                    return@on
                } else if (Devices.customClickSounds) playSoundSettings(Devices.correctSound())
            }
            if (onBoard(pos)) {
                val correct = pos.east() == clickInOrder.getOrNull(clickNeeded)
                if (Devices.ssBlockWrong && !sneaking && !correct) {
                    if (Devices.customClickSounds) playSoundSettings(Devices.wrongSound())
                    cancel()
                    return@on
                }
                if (Devices.customClickSounds) playSoundSettings(Devices.correctSound())
                if (Devices.announceProgress && correct && clickNeeded == clickInOrder.size - 1) PartyChat.say("SS ${clickInOrder.size}/4")
            }
        }

        on<RenderExtractEvent>(gate = com.adm.events.core.GateState.F7_P3) { // gate: returns unless getF7Phase() == P3 (no side effects before)
            if (!Devices.simonSaysOn || DungeonUtils.getF7Phase() != M7Phases.P3 || clickNeeded >= clickInOrder.size) return@on
            val key = OverlayKeys.versioned(OverlayKeys.L_DEV_SIMON_SAYS, version.toLong(),
                OverlayKeys.pack(Devices.ssFirstColor.rgba, Devices.ssSecondColor.rgba), OverlayKeys.pack(Devices.ssThirdColor.rgba, Devices.ssStyle.ordinal))
            layer.draw(this, key) { batch ->
                for (index in clickNeeded until clickInOrder.size) with(clickInOrder[index]) {
                    val color = when (index) {
                        clickNeeded -> Devices.ssFirstColor
                        clickNeeded + 1 -> Devices.ssSecondColor
                        else -> Devices.ssThirdColor
                    }
                    batch.styled(AABB(x + 0.05, y + 0.37, z + 0.3, x - 0.15, y + 0.63, z + 0.7), color, Devices.ssStyle, true)
                }
            }
        }
        SubscribeWhile.add(this, ::reset, {}) { Devices.simonSaysOn && com.engineerclient.terminals.P3Terminals.inF7Boss() }
    }

    fun set(order: List<BlockPos>, next: Int) {
        if (next == clickNeeded && order == clickInOrder) return
        clickInOrder.clear(); clickInOrder.addAll(order)
        clickNeeded = next
        version++
    }

    private fun reset() { clickInOrder.clear(); clickNeeded = 0; version++; startClickCounter = 0; firstPhase = true; stopped = true }
}
