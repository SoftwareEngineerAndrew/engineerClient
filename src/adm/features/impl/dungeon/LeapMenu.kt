package com.adm.features.impl.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.Color.Companion.withAlphaRgba
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.*
import com.adm.utils.skyblock.dungeon.DungeonUtils.leapTeammates
import com.adm.utils.ui.compose.*
import com.adm.utils.ui.widget.CustomGUIImpl
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.engineerclient.pov.*
import com.engineerclient.render.Vignette
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.event.player.UseItemCallback
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.*
import net.minecraft.world.phys.Vec3

object LeapMenu : Module("Leap Menu", description = "Renders a custom leap menu when in the Spirit Leap gui.", key = null) {
    val type by SelectorSetting("Sorting", Sorting.DEFAULT, desc = "How to sort the leap menu. /adm leaporder to configure custom sorting.")
    private val fixedCorners by BooleanSetting("Fixed Class Corners", false, desc = "Each class keeps its corner; a missing class leaves its corner empty.").withDependency { type == Sorting.DEFAULT }
    private val onlyClass by BooleanSetting("Only Classes", false, desc = "Renders classes instead of names.")
    private val colorStyle by BooleanSetting("Color Style", false, desc = "Which color style to use.")
    private val backgroundColor by ColorSetting("Background Color", Colors.gray38.withAlpha(0.75f), true, desc = "Color of the background of the leap menu.").withDependency { !colorStyle }
    private val openerTint by BooleanSetting("Door Opener Tint", false, desc = "Tints the last wither door opener's box.")
    private val openerColor by ColorSetting("Door Opener Color", Color(170, 0, 0, 0.75f), true, desc = "Colour of the last door opener's box.").withDependency { openerTint }
    private val scale by NumberSetting("Render Scale", 1f, 0.1..2.0, 0.1f, desc = "Scale of the leap menu.", unit = "x")
    private val onRelease by BooleanSetting("On Key Release", false, desc = "Whether to trigger the leap on key release instead of key press.")
    private val instant by BooleanSetting("Instant Leap", true, desc = "Opens as you use the leap and takes your pick before the server's menu is there.")
    private val moveView by BooleanSetting("Move View Early", true, desc = "Your view goes to the player you picked while the leap is on its way.").withDependency { instant }
    private val followLook by BooleanSetting("Follow Their Look", true, desc = "Looks where they look until you land; off, you aim the view yourself.").withDependency { instant && moveView }
    private val vignette by BooleanSetting("Leap Vignette", false, desc = "The screen's edges glow until the leap lands.").withDependency { instant }
    private val vignetteColor by ColorSetting("Leap Vignette Color", Color(170, 85, 255, 0.55f), true, desc = "The leap vignette's colour; its alpha is how strong.").withDependency { instant && vignette }

    private val keybindDropdown by DropdownSetting("Keybinds", desc = "Keybinds for the leap menu.").withDependency { type != Sorting.NONE }
    val keybindType by SelectorSetting("Mode", KeybindMode.CORNERS, desc = "How the keybinds should function.").withDependency { keybindDropdown }
    private val topLeftKeybind by KeybindSetting("Top Left", InputConstants.KEY_1, "Used to click on the first person in the leap menu.").withDependency { keybindType == KeybindMode.CORNERS && keybindDropdown }
    private val topRightKeybind by KeybindSetting("Top Right", InputConstants.KEY_2, "Used to click on the second person in the leap menu.").withDependency { keybindType == KeybindMode.CORNERS && keybindDropdown }
    private val bottomLeftKeybind by KeybindSetting("Bottom Left", InputConstants.KEY_3, "Used to click on the third person in the leap menu.").withDependency { keybindType == KeybindMode.CORNERS && keybindDropdown }
    private val bottomRightKeybind by KeybindSetting("Bottom Right", InputConstants.KEY_4, "Used to click on the fourth person in the leap menu.").withDependency { keybindType == KeybindMode.CORNERS && keybindDropdown }
    private val archerKeybind by KeybindSetting("Archer", InputConstants.KEY_1, "Used to leap to the Archer in the leap menu.").withDependency { keybindType == KeybindMode.CLASS && keybindDropdown }
    private val berserkerKeybind by KeybindSetting("Berserker", InputConstants.KEY_2, "Used to leap to the Berserker in the leap menu.").withDependency { keybindType == KeybindMode.CLASS && keybindDropdown }
    private val healerKeybind by KeybindSetting("Healer", InputConstants.KEY_3, "Used to leap to the Healer in the leap menu.").withDependency { keybindType == KeybindMode.CLASS && keybindDropdown }
    private val mageKeybind by KeybindSetting("Mage", InputConstants.KEY_4, "Used to leap to the Mage in the leap menu.").withDependency { keybindType == KeybindMode.CLASS && keybindDropdown }
    private val tankKeybind by KeybindSetting("Tank", InputConstants.KEY_5, "Used to leap to the Tank in the leap menu.").withDependency { keybindType == KeybindMode.CLASS && keybindDropdown }

    private val leapAnnounce by BooleanSetting("Leap Announce", false, desc = "Announces when you leap to a player.")
    private val announceText by StringSetting("Announce Message", "Leaped to {name}!", 64, desc = "Party message; {name} is the player.", placeholder = "Leaped to {name}!").withDependency { leapAnnounce }
    private val hoverProgress = Array(4) { Animatable(0f) }; private val EMPTY = DungeonPlayer("Empty", DungeonClass.EMPTY, 0, null)
    private val leapedRegex = Regex("^You have teleported to (\\w{1,16})!$"); private val TITLES = setOf("Spirit Leap", "Teleport to Player"); private val LEAPS = setOf("SPIRIT_LEAP", "INFINITE_SPIRIT_LEAP")
    const val BOX_WIDTH = 200; const val BOX_HEIGHT = 75
    private var pending: DungeonPlayer? = null; private var clickedAt = 0L; private var usedAt = 0L; private var leapedAt = 0L
    @Volatile private var serverTicks = 0; private var pickedTick = 0; private var clickedTick = 0; private var usedTick = 0; private var dismissed = false; @Volatile private var moved = false
    private var titleScreen: Screen? = null; private var titleMatches = false; private var startLook: FloatArray? = null; private var turnedYaw = 0f; private var turnedPitch = 0f

    fun isLeapScreen(screen: Screen?): Boolean {
        if (screen == null) return false; if (screen !== titleScreen) { titleMatches = screen.title.string in TITLES; titleScreen = screen }; return titleMatches
    }
    private fun currentLeapScreen() = if (enabled) mc.gui.screen()?.takeIf { isLeapScreen(it) && leapTeammates.any { p -> p != EMPTY } } else null
    private class View(val pos: Vec3, val yaw: Float, val pitch: Float)
    private fun view(partial: Float): View? {
        if (!enabled || !instant || !moveView) return null; val p = pending ?: return null
        val e = p.entity?.takeIf { it.isAlive } ?: mc.level?.players()?.firstOrNull { it.name.string == p.name }
        if (e != null) return View(e.getPosition(partial), e.getViewYRot(partial), e.getViewXRot(partial))
        return PoseShare.pose(p.name, System.nanoTime())?.let { View(it.pos, it.yaw, it.pitch) }
    }
    @JvmStatic fun locked() = enabled && instant && moveView && pending != null
    @JvmStatic fun turn(xo: Double, yo: Double) { turnedYaw += (xo * 0.15).toFloat(); turnedPitch += (yo * 0.15).toFloat() }
    @JvmStatic fun visualPos() = view(mc.deltaTracker.getGameTimeDeltaPartialTick(false))?.pos
    @JvmStatic fun visualLook(partialTicks: Float): FloatArray? {
        val v = view(partialTicks) ?: return null; if (followLook) return floatArrayOf(v.yaw, v.pitch)
        val start = startLook ?: floatArrayOf(v.yaw, v.pitch).also { startLook = it }; val pitch = (start[1] + turnedPitch).coerceIn(-90f, 90f); turnedPitch = pitch - start[1]
        return floatArrayOf(start[0] + turnedYaw, pitch)
    }
    private fun keyIndex(k: InputConstants.Key) = if (keybindType == KeybindMode.CORNERS) when (k) { topLeftKeybind -> 0; topRightKeybind -> 1; bottomLeftKeybind -> 2; bottomRightKeybind -> 3; else -> -1 }
    else when (k) { archerKeybind -> 0; berserkerKeybind -> 1; healerKeybind -> 2; mageKeybind -> 3; tankKeybind -> 4; else -> -1 }

    init {
        fun triggerMouse(s: Screen, mx: Int, my: Int) {
            val q = (if (my >= s.height / 2) 2 else 0) + (if (mx >= s.width / 2) 1 else 0); val p = leapTeammates.getOrNull(q) ?: EMPTY
            if ((type == Sorting.DEFAULT || type == Sorting.NONE || leapTeammates.size >= q) && p != EMPTY) if (p.isDead) modMessage("This player is dead, can't leap.") else pick(p)
        }
        CustomGUIImpl.register(CustomGUIImpl.HandlerSet(
            enabled = { currentLeapScreen() != null || (pending != null && isLeapScreen(mc.gui.screen())) },
            click = fun ScreenEvent.MouseClick.(): Any { val s = currentLeapScreen() ?: return false; if (!onRelease && !busy()) triggerMouse(s, click.x().toInt(), click.y().toInt()); return true },
            release = fun ScreenEvent.MouseRelease.(): Any { val s = currentLeapScreen() ?: return false; if (onRelease && !busy()) triggerMouse(s, click.x().toInt(), click.y().toInt()); return true },
            key = fun ScreenEvent.KeyPress.(): Any {
                if (leapTeammates.isEmpty()) return false; val k = keyIndex(InputConstants.getKey(input)); if (k < 0) return false
                currentLeapScreen() ?: return false; if (busy()) return true
                val idx = if (keybindType == KeybindMode.CORNERS) k else DungeonClass.entries.getOrNull(k)?.let { c -> leapTeammates.indexOfFirst { it.clazz == c } } ?: -1
                val p = leapTeammates.getOrNull(idx)?.takeIf { it != EMPTY } ?: return false; if (p.isDead) modMessage("This player is dead, can't leap.") else pick(p); return true
            },
            render = fun ScreenEvent.Render.(): Any {
                if (pending != null && screen !is LeapScreen && (clickedAt == 0L || usedAt == 0L)) { if (clickedAt != 0L) mc.player?.closeContainer() else tryClick(); return true }
                if (dismissed && screen is AbstractContainerScreen<*>) { dismissed = false; mc.player?.closeContainer(); return true }; drawMenu(guiGraphics, mouseX, mouseY); return true
            }
        ))
        EngineerHudCache.overlay("leap vignette", { if (enabled && instant && vignette && pending != null && !moved) 1L else 0L }) { Vignette.draw(it, vignetteColor.rgba, (vignetteColor.alphaFloat * 255).toInt()) }
        UseItemCallback.EVENT.register { player, level, hand -> if (hand == InteractionHand.MAIN_HAND && level.isClientSide && player === mc.player) open(player.getItemInHand(hand).itemId); InteractionResult.PASS }
        on<SetSlotEvent> { if (pending != null) tryClick() }; on<TickEvent.Server> { serverTicks++ }
        on<TickEvent.End> {
            val t = serverTicks; if (pending == null && usedAt != 0L && t - usedTick > 30) { usedAt = 0L; if (mc.gui.screen() is LeapScreen) mc.gui.setScreen(null); dismissed = false }
            val p = pending ?: return@on; if (clickedAt == 0L) { tryClick(); if (pending != null && t - pickedTick > 30) { modMessage("§cLeap to ${p.name} didn't go through."); clear() }; return@on }
            val me = mc.player ?: return@on clear(); val there = visualPos()
            if (moved && (there == null || me.position().distanceToSqr(there) < 9.0) || t - clickedTick > 24) { if (moved) visualLook(1f)?.let { l -> me.yRot = l[0]; me.xRot = l[1]; me.yRotO = l[0]; me.xRotO = l[1] }; clear() }
            if (p.isDead) clear()
        }
        onReceive<ClientboundPlayerPositionPacket> { if (clickedAt != 0L) moved = true }
        on<MessageEvent.Chat> { val leaped = leapedRegex.find(message)?.groupValues?.get(1) ?: return@on; leapedAt = System.currentTimeMillis(); if (leapAnnounce && DungeonUtils.inDungeons) PartyChat.say(announceText.replace("{name}", leaped)) }
        on<LevelEvent.Load> { clear(); usedAt = 0L; leapedAt = 0L; dismissed = false }; on<ScreenCloseEvent> { titleScreen = null; titleMatches = false }
    }

    private fun busy() = pending != null && clickedAt != 0L && usedAt == 0L && mc.gui.screen() !is LeapScreen
    private fun open(itemId: String) {
        if (!enabled || !instant || itemId !in LEAPS || !DungeonUtils.inDungeons || mc.gui.screen() != null) return
        if (System.currentTimeMillis() - leapedAt < DungeonUtils.getAbilityCooldown(if (itemId == "SPIRIT_LEAP") 5000L else 2000L) || leapTeammates.none { it != EMPTY }) return
        usedAt = System.currentTimeMillis(); usedTick = serverTicks; dismissed = false; mc.gui.setScreen(LeapScreen())
    }
    private fun pick(player: DungeonPlayer) { pending = player; startLook = null; turnedYaw = 0f; turnedPitch = 0f; pickedTick = serverTicks; clickedAt = 0L; moved = false; usedAt = 0L; if (mc.gui.screen() is LeapScreen) mc.gui.setScreen(null); tryClick() }
    private fun tryClick() {
        val p = pending ?: return; if (clickedAt != 0L) return; val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return; if (!isLeapScreen(screen) || screen.menu.slots.size < 16) return
        val index = screen.menu.slots.subList(11, 16).firstOrNull { it.item.hoverName.string.substringAfter(' ').equals(p.name.noControlCodes, true) }?.index ?: return
        mc.player?.clickSlot(index); clickedAt = System.currentTimeMillis(); clickedTick = serverTicks; modMessage("Teleporting to ${p.name}."); mc.player?.closeContainer()
    }
    private fun clear() { pending = null; clickedAt = 0L; moved = false }
    internal fun boxFillRgba(fill: Color, povOpacity: Int?) = if (povOpacity != null) fill.withAlphaRgba(povOpacity / 100f) else fill.rgba
    private fun drawMenu(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        Motion.frameNanos = System.nanoTime(); val halfW = mc.window.guiScaledWidth / 2; val halfH = mc.window.guiScaledHeight / 2
        val opener = if (openerTint && !PosePov.enabled) DungeonUtils.doorOpener else null; val povOpacity = PosePov.boxOpacity()
        repeat(4) { i ->
            val player = leapTeammates.getOrNull(i)?.takeIf { it != EMPTY } ?: return@repeat; val col = i % 2; val row = i / 2; val lx = if (col == 0) -BOX_WIDTH else 0; val ly = if (row == 0) -BOX_HEIGHT else 0
            hoverProgress[i].animateTo(if ((if (col == 0) mouseX < halfW else mouseX >= halfW) && (if (row == 0) mouseY < halfH else mouseY >= halfH)) 1f else 0f, 200)
            val grow = hoverProgress[i].value * 5f; g.pose().pushMatrix()
            g.pose().translate(if (col == 0) halfW - 24f else halfW + 24f, if (row == 0) halfH - 24f else halfH + 24f)
            g.pose().scale(scale * (BOX_WIDTH + grow * 2f) / BOX_WIDTH, scale * (BOX_HEIGHT + grow * 2f) / BOX_HEIGHT)
            val fill = if (opener == player.name) openerColor else if (colorStyle) player.clazz.color else backgroundColor
            g.roundedRect(lx, ly, lx + BOX_WIDTH, ly + BOX_HEIGHT, boxFillRgba(fill, povOpacity), 9f)
            val face = (BOX_HEIGHT * 0.76).toInt(); (player.playerSkin ?: mc.player?.skin)?.let { PlayerFaceExtractor.extractRenderState(g, it, lx + 9, ly + 9, face) }
            g.text(if (!onlyClass) player.name else player.clazz.name, lx + 15 + face, ly + (BOX_HEIGHT / 2.5).toInt(), if (!colorStyle) player.clazz.color else backgroundColor)
            if (!onlyClass || player.isDead) g.text(if (player.isDead) "DEAD" else player.clazz.name.lowercase(), lx + 15 + face, ly + (BOX_HEIGHT / 1.7).toInt(), if (player.isDead) Colors.MINECRAFT_RED else Colors.WHITE)
            g.pose().popMatrix()
        }
    }
    private class LeapScreen : Screen(Component.literal("Spirit Leap")) { override fun isPauseScreen() = false; override fun onClose() { if (pending == null && usedAt != 0L) dismissed = true; super.onClose() } }
    fun coreSorting(players: List<DungeonPlayer>): Array<DungeonPlayer> {
        val result = Array(4) { EMPTY }; val extra = ArrayList<DungeonPlayer>(4)
        val sorted = if (fixedCorners) players.sortedWith(compareBy({ it.clazz.priority }, { it.clazz.ordinal }, { it.name })) else players.sortedBy { it.clazz.priority }
        for (p in sorted) { val q = p.clazz.defaultQuadrant; if ((!fixedCorners || p.clazz != DungeonClass.EMPTY) && result[q] == EMPTY) result[q] = p else extra += p }
        if (fixedCorners) { val own = DungeonUtils.currentDungeonPlayer.clazz; if (extra.isNotEmpty() && own != DungeonClass.EMPTY && result[own.defaultQuadrant] == EMPTY) result[own.defaultQuadrant] = extra.removeAt(0) }
        for (i in result.indices) { if (extra.isEmpty()) break; if (result[i] == EMPTY) result[i] = extra.removeAt(0) }; return result
    }
    enum class Sorting(private val label: String) { DEFAULT("Default Sorting"), CLASS("A-Z Class"), NAME("A-Z Name"), CUSTOM("Custom sorting"), NONE("No Sorting"); override fun toString() = label }
    enum class KeybindMode { CORNERS, CLASS }
}
