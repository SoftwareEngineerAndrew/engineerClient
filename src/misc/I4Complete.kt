package com.engineerclient.misc

import com.engineerclient.EngineerClient.mc
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.utils.alert
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import com.engineerclient.terminals.TermTitles
import com.engineerclient.terminals.TerminalSection
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.AABB

// title when own 4th device (i4, S4 target) done, only while on plate (63,127,35). Random Stuff, or forced by Hide At Pre4/SS (those hide every other title); Hypixel + P3 Sim.
// signals, first wins: chat "<you> completed a device! (n/7)" (same tick as last hit); stand renamed "Active" (20t grid, <=1s later).
// no board-dark guess: next emerald 1-10 server t after count (+1t client slack) fired before done.
// also Simon Says: title on own device line while within 5 blocks
object I4Complete {
    private const val TITLE = "§a§li4 Complete!"
    private const val SS_TITLE = "§a§lSS Complete!"

    private val PLATE = BlockPos(63, 127, 35)
    private val STAND_BOX = AABB(62.5, 124.5, 33.5, 64.5, 127.5, 35.5)
    private val SS_SPOT = net.minecraft.world.phys.Vec3(110.0, 121.0, 93.5)
    private val CONTROL_CODES = Regex("§.")
    private val DEVICE_LINE = Regex("^(.{1,16}) completed a device! \\(\\d/\\d\\)$")

    private var tagWasActive: Boolean? = null
    private var shown = false
    private var ssShown = false

    fun register() = SubscribeWhile.add(this, ::reset) { RandomStuff.enabled || TerminalSection.pre4HideOn || TerminalSection.ssHideOn }

    private fun i4On() = RandomStuff.enabled || TerminalSection.pre4HideOn
    private fun ssOn() = RandomStuff.enabled || TerminalSection.ssHideOn

    private fun reset() { tagWasActive = null; shown = false; ssShown = false }

    private fun inP3() = DungeonUtils.getF7Phase() == M7Phases.P3

    internal fun onPlate(): Boolean {
        val b = mc.player?.boundingBox ?: return false
        return b.maxX > PLATE.x && b.minX < PLATE.x + 1 && b.maxZ > PLATE.z && b.minZ < PLATE.z + 1 && b.minY >= PLATE.y - 0.01 && b.minY < PLATE.y + 0.25
    }

    private fun done() {
        if (shown || !i4On() || !onPlate()) return
        shown = true
        TermTitles.pass { alert(TITLE, true) }
    }

    private fun ssDone() {
        if (ssShown || !ssOn() || !inP3()) return
        val p = mc.player ?: return
        if (p.position().distanceToSqr(SS_SPOT) > 25.0) return
        ssShown = true
        TermTitles.pass { alert(SS_TITLE, true) }
    }

    init {
        on<LevelEvent.Load> { reset() }

        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay) return@onReceive
            val msg = it.chatText
            if (msg == "[BOSS] Goldor: Who dares trespass into my domain?") { mc.execute { reset() }; return@onReceive }
            if (!msg.contains(" completed a device! (")) return@onReceive
            val m = DEVICE_LINE.matchEntire(msg) ?: return@onReceive
            // state and player reads on the client thread, like the tick handler
            mc.execute {
                if (m.groupValues[1] != mc.player?.gameProfile?.name) return@execute
                done()
                ssDone()
            }
        }

        on<TickEvent.End> {
            if (!i4On() || !inP3()) { tagWasActive = null; return@on }
            val level = mc.level ?: return@on
            val active = level.getEntitiesOfClass(ArmorStand::class.java, STAND_BOX) { it.hasCustomName() }
                .any { it.customName?.string?.replace(CONTROL_CODES, "") == "Active" }
            val was = tagWasActive
            tagWasActive = active
            // only transition counts: stepping onto already-done plate shows nothing
            if (active && was == false) done()
        }
    }
}
