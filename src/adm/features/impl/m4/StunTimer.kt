package com.adm.features.impl.m4

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.RenderExtractEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.ServerUtils
import com.adm.utils.render.drawText
import com.adm.utils.render.textDim
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.thorn.Thorn
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2

object StunTimer : Module(
    name = "Stun Timer",
    category = Category.M4,
    description = "How long Thorn stays stunned, and a countdown to each stun at its spot."
) {
    private val stunHud by HUD("Stun Timer", "How long Thorn stays stunned.", true, 10, 25) { example ->
        if (example) return@HUD textDim("§5Stunned for 3.45s", 0, 0, Colors.WHITE)
        if (!shown()) return@HUD 0 to 0
        val left = Thorn.stunLeft(ServerUtils.serverTicks)
        textDim(if (left >= 0) "§5Stunned for ${M4.seconds(left)}" else "§5Stunned for §cN/A", 0, 0, Colors.WHITE)
    }.withStateHash { if (!shown()) 0L else if (Thorn.stunLeft(ServerUtils.serverTicks) >= 0) EngineerHudCache.serverTickToken() else 1L }
    private val stunHelper by BooleanSetting("Stun Helper", true, desc = "Counts down to each stun at its spot.")
    private val healerOnly by BooleanSetting("Only On Healer", true, desc = "Only shows on Healer.")

    private val FIRST_STUN = Vec3(1.5, 86.0, 28.5)
    private val SECOND_STUN = Vec3(25.5, 85.0, 20.5)
    private var secondStun = -1

    private fun shown() = M4.active && (!healerOnly || M4.isClass(DungeonClass.HEALER))

    fun reset() { secondStun = -1 }

    fun tick(now: Int) {
        val th = M4.thornEntity ?: return
        // Thorn starts at angle 0 and swings negative before the first stun; the second is timed off him passing 0.
        if (secondStun < 0 && Thorn.firstLine >= 0 && atan2(th.x - 5.5, th.z - 5.5) > 0) secondStun = now + Thorn.SECOND_STUN
    }

    private val stunText = arrayOfNulls<String>(2)
    private val stunKey = IntArray(2) { Int.MIN_VALUE }
    private fun label(i: Int, ticks: Int): String {
        if (stunKey[i] != ticks) { stunKey[i] = ticks; stunText[i] = "§5${M4.seconds(ticks)}" }
        return stunText[i]!!
    }

    init {
        on<RenderExtractEvent>(gate = com.adm.events.core.GateState.BOSS) { // gate: M4.active is only true between M4.enterBoss and clearEntities (SubscribeWhile on floor 4 && inBoss), no side effects before
            if (!stunHelper || !shown()) return@on
            val now = ServerUtils.serverTicks
            val first = Thorn.firstStunLeft(now)
            if (first >= 0) drawText(label(0, first), FIRST_STUN, 2f, false)
            if (secondStun >= 0 && secondStun - now >= 0) drawText(label(1, secondStun - now), SECOND_STUN, 2f, false)
        }
    }
}
