package com.adm.features.impl.dungeon

import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.engineerclient.terminals.ContainerContentsEvent
import com.mojang.blaze3d.platform.InputConstants
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.LevelEvent
import com.adm.events.ScreenCloseEvent
import com.adm.events.ScreenEvent
import com.adm.events.SetSlotEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.Color.Companion.withAlphaRgba
import com.adm.utils.render.roundedRect
import com.adm.utils.render.text
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonListener
import com.adm.utils.skyblock.dungeon.DungeonPlayer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils.leapTeammates
import com.adm.utils.ui.compose.Animatable
import com.adm.utils.ui.compose.Motion
import com.adm.utils.ui.widget.CustomGUIImpl
import net.fabricmc.fabric.api.event.player.UseItemCallback
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.phys.Vec3
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class LeapWindowTracker(
    private val rollDelayMs: () -> Long = { kotlin.random.Random.nextLong(0L, 11L) },
) {
    var containerId: Int = -1
        private set
    private var containerSize: Int = 0
    private var receivedMask: Long = 0L
    private var fullMask: Long = 0L
    private var sawSlot: Boolean = false
    private var lastSlotNs: Long = 0L
    var isWindowReady: Boolean = false
        private set
    var delayMs: Long = 0L
        private set
    private var sendAtNs: Long = 0L

    fun reset() {
        containerId = -1
        containerSize = 0
        receivedMask = 0L
        fullMask = 0L
        sawSlot = false
        lastSlotNs = 0L
        isWindowReady = false
        delayMs = 0L
        sendAtNs = 0L
    }

    fun sync(id: Int, size: Int) {
        if (id == containerId && size == containerSize) return
        reset()
        containerId = id
        containerSize = size
        fullMask = if (size in 1..63) (1L shl size) - 1L else 0L
    }

    private fun markReady(nowNs: Long): Boolean {
        if (isWindowReady) return false
        isWindowReady = true
        delayMs = rollDelayMs().coerceIn(0L, 10L)
        sendAtNs = nowNs + delayMs * 1_000_000L
        return true
    }

    fun onContents(id: Int, nowNs: Long): Boolean {
        if (id != containerId || containerSize <= 0) return false
        receivedMask = fullMask
        return markReady(nowNs)
    }

    fun onSlot(id: Int, slot: Int, nowNs: Long): Boolean {
        if (id != containerId || containerSize <= 0) return false
        if (slot in 0 until containerSize) {
            sawSlot = true
            lastSlotNs = nowNs
            if (slot < 63) receivedMask = receivedMask or (1L shl slot)
            if (fullMask != 0L && receivedMask == fullMask) return markReady(nowNs)
        }
        return false
    }

    fun onQuietCheck(nowNs: Long, hasTargetHead: Boolean): Boolean {
        if (!isWindowReady && sawSlot && hasTargetHead && nowNs - lastSlotNs >= QUIET_FALLBACK_NS) {
            return markReady(nowNs)
        }
        return false
    }

    fun remainingDelayMs(nowNs: Long): Long {
        if (!isWindowReady) return -1L
        val remNs = sendAtNs - nowNs
        return if (remNs <= 0L) 0L else (remNs + 999_999L) / 1_000_000L
    }

    fun canSend(nowNs: Long): Boolean = isWindowReady && nowNs >= sendAtNs

    private companion object {
        const val QUIET_FALLBACK_NS = 100_000_000L
    }
}

// Own leap menu opens on Spirit Leap use, before server's; early pick waits, auto-clicked once server menu has full window + 0-10ms delay. View moves to target, player stays until server tp.
object LeapMenu : Module(
    name = "Leap Menu",
    description = "Renders a custom leap menu when in the Spirit Leap gui.",
    key = null
) {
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
    private val hoverProgress = List(4) { Animatable(0f) }

    private val EMPTY = DungeonPlayer("Empty", DungeonClass.EMPTY, 0, null)
    private val TITLES = setOf("Spirit Leap", "Teleport to Player")
    private val LEAPS = setOf("SPIRIT_LEAP", "INFINITE_SPIRIT_LEAP")

    const val BOX_WIDTH = 200
    const val BOX_HEIGHT = 75

    private const val GROW = 5f
    private const val HOVER_DURATION = 200
    // server ticks not ms: pause during lag so lagging menu/landing not abandoned
    private const val MENU_WAIT = 30
    private const val ARRIVE_WAIT = 24

    private var pending: DungeonPlayer? = null
    private var clickedAt = 0L
    private var usedAt = 0L
    @Volatile private var serverTicks = 0
    private var pickedTick = 0
    private var clickedTick = 0
    private var usedTick = 0
    // closed pre-server-menu -> close server menu on open
    private var dismissed = false
    @Volatile private var moved = false

    private var titleScreen: Screen? = null
    private var titleMatches = false
    private val windowTracker = LeapWindowTracker()
    private val LEAP_DELAY = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ec-leap-delay").apply { isDaemon = true } }
    private var sendScheduled = false
    private var sendGen = 0

    private fun containerSize(menu: AbstractContainerMenu): Int =
        (menu as? ChestMenu)?.let { it.rowCount * 9 } ?: (menu.slots.size - 36).coerceAtLeast(0)

    private fun syncWindow(menu: AbstractContainerMenu) {
        val size = containerSize(menu)
        if (windowTracker.containerId != menu.containerId) {
            windowTracker.sync(menu.containerId, size)
            sendScheduled = false
            sendGen++
        }
    }

    fun isLeapScreen(screen: Screen?): Boolean {
        if (screen == null) return false
        if (screen !== titleScreen) {
            titleMatches = screen.title.string in TITLES
            titleScreen = screen
        }
        return titleMatches
    }

    private fun currentLeapScreen(): Screen? {
        if (!enabled) return null
        val screen = mc.gui.screen() ?: return null
        if (!isLeapScreen(screen)) return null
        if (leapTeammates.isEmpty() || leapTeammates.all { it == EMPTY }) return null
        return screen
    }

    private class View(val pos: Vec3, val yaw: Float, val pitch: Float)

    private fun view(partial: Float): View? {
        if (!enabled || !instant || !moveView) return null
        val p = pending ?: return null
        val e = p.entity?.takeIf { it.isAlive } ?: mc.level?.players()?.firstOrNull { it.name.string == p.name }
        if (e != null) return View(io.github.aeterna.MobInterpolation.renderPos(e, partial), e.getViewYRot(partial), e.getViewXRot(partial))
        val s = com.engineerclient.pov.PoseShare.pose(p.name, System.nanoTime()) ?: return null
        return View(s.pos, s.yaw, s.pitch)
    }

    private var startLook: FloatArray? = null
    private var turnedYaw = 0f
    private var turnedPitch = 0f

    // pending shown leap: block move/turn/slot. Read by LeapLock*Mixin; turn() by LeapLockTurnMixin, visualLook by LeapViewMixin, visualPos by Zpew
    @JvmStatic
    fun locked(): Boolean = enabled && instant && moveView && pending != null

    @JvmStatic
    fun turn(xo: Double, yo: Double) {
        turnedYaw += (xo * 0.15).toFloat()
        turnedPitch += (yo * 0.15).toFloat()
    }

    @JvmStatic
    fun visualPos(): Vec3? = if (!locked()) null else view(mc.deltaTracker.getGameTimeDeltaPartialTick(false))?.pos

    @JvmStatic
    fun visualLook(partialTicks: Float): FloatArray? {
        val v = view(partialTicks) ?: return null
        if (followLook) return floatArrayOf(v.yaw, v.pitch)
        val start = startLook ?: floatArrayOf(v.yaw, v.pitch).also { startLook = it }
        val pitch = (start[1] + turnedPitch).coerceIn(-90f, 90f)
        turnedPitch = pitch - start[1]
        return floatArrayOf(start[0] + turnedYaw, pitch)
    }

    // on land keep view's look, not pre-leap look
    private fun takeLook() {
        val look = visualLook(1f) ?: return
        val me = mc.player ?: return
        me.yRot = look[0]; me.xRot = look[1]
        me.yRotO = me.yRot; me.xRotO = me.xRot
    }

    init {
        fun triggerMouseQuadrant(screen: Screen, mouseX: Int, mouseY: Int) {
            val quadrant = (if (mouseY >= screen.height / 2) 2 else 0) + (if (mouseX >= screen.width / 2) 1 else 0)
            mouseTrigger(leapTeammates.getOrNull(quadrant) ?: EMPTY, quadrant)
        }

        CustomGUIImpl.register(
            CustomGUIImpl.HandlerSet(enabled = { currentLeapScreen() != null || (pending != null && isLeapScreen(mc.gui.screen())) },
            click = fun ScreenEvent.MouseClick.(): Any {
                val screen = currentLeapScreen() ?: return false
                if (onRelease || busy()) return true
                triggerMouseQuadrant(screen, click.x().toInt(), click.y().toInt())
                return true
            },
            release = fun ScreenEvent.MouseRelease.(): Any {
                val screen = currentLeapScreen() ?: return false
                if (!onRelease || busy()) return true
                triggerMouseQuadrant(screen, click.x().toInt(), click.y().toInt())
                return true
            },
            key = fun ScreenEvent.KeyPress.(): Any {
                if (leapTeammates.isEmpty()) return false
                val keybindList = if (keybindType == KeybindMode.CORNERS) listOf(topLeftKeybind, topRightKeybind, bottomLeftKeybind, bottomRightKeybind)
                else listOf(archerKeybind, berserkerKeybind, healerKeybind, mageKeybind, tankKeybind)
                val pressed = InputConstants.getKey(input)
                if (pressed !in keybindList) return false

                currentLeapScreen() ?: return false
                if (busy()) return true

                val index = if (keybindType == KeybindMode.CORNERS) keybindList.indexOf(pressed)
                else DungeonClass.entries.find { clazz -> clazz.ordinal == keybindList.indexOf(pressed) }
                    ?.let { clazz -> leapTeammates.indexOfFirst { it.clazz == clazz } } ?: return false

                if (index < 0) return false

                val playerToLeap = leapTeammates.getOrNull(index) ?: return false
                if (playerToLeap == EMPTY) return false
                if (playerToLeap.isDead) return modMessage("This player is dead, can't leap.")
                pick(playerToLeap)
                return true
            },
            render = fun ScreenEvent.Render.(): Any {
                // server menu for already-picked leap: click once heads load, never shown; extra one after click (earlier use) -> close
                if (pending != null && screen !is LeapScreen && (clickedAt == 0L || usedAt == 0L)) {
                    if (clickedAt != 0L) mc.player?.closeContainer() else tryClick()
                    return true
                }
                if (dismissed && screen is AbstractContainerScreen<*>) { dismissed = false; mc.player?.closeContainer(); return true }
                drawMenu(guiGraphics, mouseX, mouseY)
                return true
            })
        )

        EngineerHudCache.overlay("leap vignette", { if (enabled && instant && vignette && pending != null && !moved) 1L else 0L }) {
            com.engineerclient.render.Vignette.draw(it, vignetteColor.rgba, (vignetteColor.alphaFloat * 255).toInt())
        }

        UseItemCallback.EVENT.register { player, level, hand ->
            if (enabled && instant && hand == InteractionHand.MAIN_HAND && level.isClientSide && player === mc.player) open(player.getItemInHand(hand).itemId)
            InteractionResult.PASS
        }

        on<ScreenEvent.Open> {
            val s = screen
            if (s is AbstractContainerScreen<*> && isLeapScreen(s)) syncWindow(s.menu)
        }

        on<ContainerContentsEvent> {
            val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return@on
            if (!isLeapScreen(screen) || menu !== screen.menu) return@on
            syncWindow(menu)
            windowTracker.onContents(menu.containerId, System.nanoTime())
            if (pending != null) tryClick(deferImmediate = true)
        }

        on<SetSlotEvent> {
            val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return@on
            if (!isLeapScreen(screen) || menu !== screen.menu) return@on
            syncWindow(menu)
            windowTracker.onSlot(menu.containerId, slotIndex, System.nanoTime())
            if (pending != null) tryClick(deferImmediate = true)
        }

        on<TickEvent.Server> { serverTicks++ }

        on<TickEvent.End> {
            val ticks = serverTicks
            if (pending == null && usedAt != 0L && ticks - usedTick > MENU_WAIT) {
                usedAt = 0L
                if (mc.gui.screen() is LeapScreen) mc.gui.setScreen(null)
                dismissed = false
            }
            val p = pending ?: return@on
            if (clickedAt == 0L) {
                tryClick()
                if (pending != null && ticks - pickedTick > MENU_WAIT) { modMessage("§cLeap to ${p.name} didn't go through."); clear() }
                return@on
            }
            val me = mc.player ?: return@on clear()
            val there = visualPos()
            if (moved && (there == null || me.position().distanceToSqr(there) < 9.0) || ticks - clickedTick > ARRIVE_WAIT) { if (moved) takeLook(); clear() }
            if (p.isDead) clear()
        }

        // vignette overlay ends on the teleport packet: mark overlay activity dirty instead of polling it every frame
        onReceive<ClientboundPlayerPositionPacket> { if (clickedAt != 0L) { moved = true; io.github.aeterna.gui.HudVersions.markOverlayDirty() } }

        on<LevelEvent.Load> { clear(); usedAt = 0L; dismissed = false; windowTracker.reset() }
        on<ScreenCloseEvent> { titleScreen = null; titleMatches = false; windowTracker.reset(); sendScheduled = false; sendGen++ }
    }

    fun leaped(name: String) {
        if (enabled && leapAnnounce) PartyChat.say(announceText.replace("{name}", name))
    }

    private fun busy() = pending != null && clickedAt != 0L && usedAt == 0L && mc.gui.screen() !is LeapScreen

    private fun open(itemId: String) {
        if (!enabled || !instant || itemId !in LEAPS || !DungeonUtils.inDungeons) return
        if (mc.gui.screen() != null) return
        // server won't open menu during leap cd -> neither do we
        val cooldown = DungeonUtils.getAbilityCooldown(if (itemId == "SPIRIT_LEAP") 5000L else 2000L)
        if (System.currentTimeMillis() - DungeonListener.leapedAt < cooldown) return
        if (leapTeammates.isEmpty() || leapTeammates.all { it == EMPTY }) return
        usedAt = System.currentTimeMillis()
        usedTick = serverTicks
        dismissed = false
        mc.gui.setScreen(LeapScreen())
    }

    private fun mouseTrigger(player: DungeonPlayer, quadrant: Int) {
        if (type != Sorting.DEFAULT && type != Sorting.NONE && leapTeammates.size < quadrant) return
        if (player == EMPTY) return
        if (player.isDead) return modMessage("This player is dead, can't leap.")
        pick(player)
    }

    private fun pick(player: DungeonPlayer) {
        pending = player
        startLook = null; turnedYaw = 0f; turnedPitch = 0f
        pickedTick = serverTicks
        clickedAt = 0L
        sendScheduled = false
        sendGen++
        moved = false
        usedAt = 0L
        io.github.aeterna.gui.HudVersions.markOverlayDirty()
        if (mc.gui.screen() is LeapScreen) mc.gui.setScreen(null)
        tryClick()
    }

    private fun tryClick(deferImmediate: Boolean = false) {
        val p = pending ?: return
        if (clickedAt != 0L || sendScheduled) return
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return
        if (!isLeapScreen(screen)) return
        val menu = screen.menu
        syncWindow(menu)
        val slots = menu.slots
        if (slots.size < 16) return
        val index = slots.subList(11, 16).firstOrNull {
            it.item.hoverName.string.substringAfter(' ').equals(p.name.noControlCodes, true)
        }?.index ?: return
        val now = System.nanoTime()
        if (!windowTracker.isWindowReady && !windowTracker.onQuietCheck(now, hasTargetHead = true)) return
        val remainingMs = windowTracker.remainingDelayMs(now)
        if (remainingMs > 0L || deferImmediate) {
            sendScheduled = true
            val gen = ++sendGen
            val task = Runnable {
                mc.execute {
                    if (gen != sendGen) return@execute
                    sendScheduled = false
                    tryClick(deferImmediate = false)
                }
            }
            if (remainingMs <= 0L) task.run()
            else LEAP_DELAY.schedule(task, remainingMs, TimeUnit.MILLISECONDS)
            return
        }
        mc.player?.clickSlot(index)
        clickedAt = System.currentTimeMillis()
        clickedTick = serverTicks
        modMessage("Teleporting to ${p.name}.")
        mc.player?.closeContainer()
    }

    private fun clear() {
        if (pending != null) io.github.aeterna.gui.HudVersions.markOverlayDirty()
        pending = null
        clickedAt = 0L
        sendScheduled = false
        sendGen++
        moved = false
    }

    internal fun boxFillRgba(fill: Color, povOpacity: Int?): Int =
        if (povOpacity != null) fill.withAlphaRgba(povOpacity / 100f) else fill.rgba

    private fun drawMenu(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        Motion.frameNanos = System.nanoTime()

        val halfW = mc.window.guiScaledWidth / 2
        val halfH = mc.window.guiScaledHeight / 2
        val opener = if (openerTint && !com.engineerclient.pov.PosePov.enabled) DungeonUtils.doorOpener else null
        val povOpacity = com.engineerclient.pov.PosePov.boxOpacity()

        repeat(4) { i ->
            val player = leapTeammates.getOrNull(i) ?: return@repeat
            if (player == EMPTY) return@repeat

            val col = i % 2
            val row = i / 2
            val nearX = if (col == 0) halfW - 24 else halfW + 24
            val nearY = if (row == 0) halfH - 24 else halfH + 24
            val localX = if (col == 0) -BOX_WIDTH else 0
            val localY = if (row == 0) -BOX_HEIGHT else 0

            val hovered = (if (col == 0) mouseX < halfW else mouseX >= halfW) && (if (row == 0) mouseY < halfH else mouseY >= halfH)
            hoverProgress[i].animateTo(if (hovered) 1f else 0f, HOVER_DURATION)
            val grow = hoverProgress[i].value * GROW

            g.pose().pushMatrix()
            g.pose().translate(nearX.toFloat(), nearY.toFloat())
            g.pose().scale(scale * (BOX_WIDTH + grow * 2f) / BOX_WIDTH, scale * (BOX_HEIGHT + grow * 2f) / BOX_HEIGHT)

            val fill = if (opener == player.name) openerColor else if (colorStyle) player.clazz.color else backgroundColor
            g.roundedRect(localX, localY, localX + BOX_WIDTH, localY + BOX_HEIGHT, boxFillRgba(fill, povOpacity), 9f)

            val face = (BOX_HEIGHT * 0.76).toInt()
            (player.playerSkin ?: mc.player?.skin)?.let { PlayerFaceExtractor.extractRenderState(g, it, localX + 9, localY + 9, face) }

            g.text(
                if (!onlyClass) player.name else player.clazz.name,
                localX + 15 + face,
                localY + (BOX_HEIGHT / 2.5).toInt(),
                if (!colorStyle) player.clazz.color else backgroundColor
            )

            if (!onlyClass || player.isDead) {
                g.text(
                    if (player.isDead) "DEAD" else player.clazz.name.lowercase(),
                    localX + 15 + face,
                    localY + (BOX_HEIGHT / 1.7).toInt(),
                    if (player.isDead) Colors.MINECRAFT_RED else Colors.WHITE
                )
            }

            g.pose().popMatrix()
        }
    }

    // title = server's so leap-menu detectors (isLeapScreen etc.) match
    private class LeapScreen : Screen(Component.literal("Spirit Leap")) {
        override fun isPauseScreen() = false

        override fun onClose() {
            // closed w/o pick while server menu still coming
            if (pending == null && usedAt != 0L) dismissed = true
            super.onClose()
        }
    }

    fun coreSorting(players: List<DungeonPlayer>): Array<DungeonPlayer> {
        if (fixedCorners) return fixedSorting(players)
        val result = Array(4) { EMPTY }
        val secondRound = mutableListOf<DungeonPlayer>()

        for (player in players.sortedBy { it.clazz.priority }) {
            when {
                result[player.clazz.defaultQuadrant] == EMPTY -> result[player.clazz.defaultQuadrant] = player
                else -> secondRound.add(player)
            }
        }

        if (secondRound.isEmpty()) return result

        result.forEachIndexed { index, _ ->
            when {
                result[index] == EMPTY -> {
                    result[index] = secondRound.removeAt(0)
                    if (secondRound.isEmpty()) return result
                }
            }
        }
        return result
    }

    // tie for corner: class priority, then name; losers -> own class's corner (no teammate needs it), then free corners in order
    private fun fixedSorting(players: List<DungeonPlayer>): Array<DungeonPlayer> {
        val result = Array(4) { EMPTY }
        val extra = ArrayList<DungeonPlayer>()
        for (player in players.sortedWith(compareBy({ it.clazz.priority }, { it.clazz.ordinal }, { it.name }))) {
            val corner = player.clazz.defaultQuadrant
            if (player.clazz != DungeonClass.EMPTY && result[corner] == EMPTY) result[corner] = player else extra += player
        }
        val own = DungeonUtils.currentDungeonPlayer.clazz
        if (extra.isNotEmpty() && own != DungeonClass.EMPTY && result[own.defaultQuadrant] == EMPTY) result[own.defaultQuadrant] = extra.removeAt(0)
        for (i in result.indices) {
            if (extra.isEmpty()) break
            if (result[i] == EMPTY) result[i] = extra.removeAt(0)
        }
        return result
    }

    enum class Sorting(private val label: String) {
        DEFAULT("Default Sorting"),
        CLASS("A-Z Class"),
        NAME("A-Z Name"),
        CUSTOM("Custom sorting"),
        NONE("No Sorting");

        override fun toString(): String = label
    }
    enum class KeybindMode { CORNERS, CLASS }
}
