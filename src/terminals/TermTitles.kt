package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.mixin.HudTitleAccessor
import com.adm.utils.hexText
import com.adm.utils.noControlCodes
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.Vec3

object TermTitles {
    private val gateOpens = Regex("^The gate will open in (\\d+) seconds?!$")
    private val revived = Regex("^You will be revived in \\ds$")
    private val deathTitles = setOf("You became a ghost!", "Hopefully your teammates will be able to revive you!", "BEING REVIVED")
    private val colorCode = Regex("&([0-9A-FK-ORa-fk-or])")
    private val ssPosition = Vec3(108.0, 119.0, 94.0)

    // Hypixel sends progress w/ blank title/subtitle alongside -> would wipe ours
    private var replacedAt = 0L
    private var ownTitle = false

    fun pass(block: () -> Unit) {
        ownTitle = true
        try { block() } finally { ownTitle = false }
    }

    @JvmStatic
    fun intercept(text: Component): Boolean {
        if (ownTitle || !DungeonUtils.inDungeons) return false
        val plain = text.string.noControlCodes
        if (DungeonUtils.getF7Phase() == M7Phases.P3 && hiddenHere() && plain !in deathTitles && !revived.matches(plain)) return true
        if (!TerminalSection.titlesOn) return false
        if (plain.isBlank()) return System.currentTimeMillis() - replacedAt < 250
        if (TerminalSection.replaceGate) {
            if (plain == F7Boss.GATE) return show("§aGate destroyed!")
            gateOpens.find(plain)?.let { return show("§aGate opens in §f${it.groupValues[1]}s") }
        }
        val t = P3Progress.parse(plain) ?: return false
        val name = t.name
        if ((TerminalSection.selfOnly || TerminalSection.hideOthers) && name != mc.player?.name?.string) return TerminalSection.hideOthers
        if (TerminalSection.phaseDone && t.last) return show("§aPhase Done!")
        val replace = when (t.kind) {
            P3Progress.Kind.Terminal -> TerminalSection.replaceTerminal
            P3Progress.Kind.Lever -> TerminalSection.replaceLever
            P3Progress.Kind.Device -> TerminalSection.replaceDevice
        }
        if (!replace) return false
        val clazz = DungeonUtils.dungeonTeammates.firstOrNull { it.name == name }?.clazz?.takeIf { it != DungeonClass.EMPTY }
        val cur = if (TerminalSection.progressColor) progressColor(t.done, t.total) + t.done else t.done.toString()
        val title = TerminalSection.customTitle
            .replace("{name}", name).replace("{action}", t.action).replace("{type}", t.kind.word)
            .replace("{current}", cur).replace("{total}", t.total.toString())
            .replace("{class}", clazz?.let { "${it.hexCode}${it.name.lowercase().replaceFirstChar(Char::uppercase)}" } ?: "")
            .replace(colorCode, "§$1")
        return if (title.isEmpty()) true else show(title)
    }

    private fun hiddenHere(): Boolean {
        val p = mc.player ?: return false
        if (TerminalSection.ssHideOn && p.position().distanceTo(ssPosition) <= 3.0) return true
        return TerminalSection.pre4HideOn && p.x in 63.0..64.0 && p.y == 127.0 && p.z in 35.0..36.0
    }

    private fun progressColor(current: Int, total: Int) = when {
        current >= total -> "§a"
        current * 2 >= total -> "§e"
        else -> "§c"
    }

    private fun show(title: String): Boolean {
        val hud = mc.gui.hud as HudTitleAccessor
        val text = hexText(title)
        hud.`ec$setTitle`(if (TerminalSection.useSubtitle) Component.empty() else text)
        hud.`ec$setSubtitle`(if (TerminalSection.useSubtitle) text else Component.empty())
        hud.`ec$setFadeIn`(0)
        hud.`ec$setStay`(TerminalSection.titleDuration)
        hud.`ec$setFadeOut`(5)
        hud.`ec$setTitleTime`(TerminalSection.titleDuration + 5)
        replacedAt = System.currentTimeMillis()
        return true
    }
}
