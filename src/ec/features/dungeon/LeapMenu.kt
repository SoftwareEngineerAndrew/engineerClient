package adm.ec.features.dungeon

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.ScreenCloseEvent
import adm.ec.events.ScreenEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonPlayer
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.loreString
import adm.ec.utils.noControlCodes
import adm.ec.utils.sendCommand
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.resources.Identifier
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.Items

object LeapMenu : Module(
    name = "Leap Menu",
    category = Category.DUNGEON,
    description = "Replaces the Spirit Leap menu with a clean 2x2 GUI with sorting, keybinds, and leap announcements.",
) {
    enum class Sorting { CLASS, NAME, CUSTOM, DEFAULT }
    enum class ColorStyle { CLASS, CUSTOM, DARK }
    enum class KeybindMode { CORNER, CLASS }

    val sorting = +SelectorSetting("Sorting", Sorting.CLASS, desc = "Order in which teammates are arranged in the 2x2 leap grid.")
    val fixedClassCorners = +BooleanSetting("Fixed Class Corners", false, desc = "Keeps each dungeon class anchored to a consistent corner.")
    val onlyClasses = +BooleanSetting("Only Classes", false, desc = "Displays class labels instead of player names.")
    val colorStyle = +SelectorSetting("Color Style", ColorStyle.CLASS, desc = "Card color theme used in the leap menu.")
    val backgroundColor = +ColorSetting("Background Color", Color(20, 22, 28, 0.85f), allowAlpha = true, desc = "Base background color for leap cards.")
    val doorOpenerTint = +BooleanSetting("Door Opener Tint", true, desc = "Tints the teammate who most recently opened a Wither door.")
    val doorOpenerColor = +ColorSetting("Door Opener Color", Color(255, 170, 0, 0.45f), allowAlpha = true, desc = "Tint color applied to the latest door opener.").withDependency { doorOpenerTint.value }
    val renderScale = +NumberSetting("Render Scale", 1f, 0.5..2.0, 0.05, desc = "UI scale multiplier for the 2x2 leap menu.")
    val onKeyRelease = +BooleanSetting("On Key Release", false, desc = "Triggers keybind leaps on key release instead of press.")
    val instantLeap = +BooleanSetting("Instant Leap", false, desc = "Immediately sends the leap click without waiting for hover confirmation.")
    val moveViewEarly = +BooleanSetting("Move View Early", false, desc = "Anticipates camera alignment toward the chosen teammate.")
    val followTheirLook = +BooleanSetting("Follow Their Look", false, desc = "Aligns your view direction to match the teammate you leap to.")
    val leapVignette = +BooleanSetting("Leap Vignette", true, desc = "Draws a subtle colored vignette behind the leap menu.")
    val leapVignetteColor = +ColorSetting("Leap Vignette Color", Color(0, 0, 0, 0.45f), allowAlpha = true, desc = "Color used for the leap menu backdrop vignette.").withDependency { leapVignette.value }

    private val keybindsGroup = +DropdownSetting("Keybinds", default = false, desc = "Quick-leap keybinds by corner or class.")
    val keybindMode = +SelectorSetting("Mode", KeybindMode.CORNER, desc = "Choose whether keybinds target corners or classes.").withDependency { keybindsGroup.value }
    val topLeftKey = +KeybindSetting("Top Left", InputConstants.KEY_1, desc = "Leaps to the top-left teammate.").withDependency { keybindsGroup.value && keybindMode.value == KeybindMode.CORNER }
    val topRightKey = +KeybindSetting("Top Right", InputConstants.KEY_2, desc = "Leaps to the top-right teammate.").withDependency { keybindsGroup.value && keybindMode.value == KeybindMode.CORNER }
    val bottomLeftKey = +KeybindSetting("Bottom Left", InputConstants.KEY_3, desc = "Leaps to the bottom-left teammate.").withDependency { keybindsGroup.value && keybindMode.value == KeybindMode.CORNER }
    val bottomRightKey = +KeybindSetting("Bottom Right", InputConstants.KEY_4, desc = "Leaps to the bottom-right teammate.").withDependency { keybindsGroup.value && keybindMode.value == KeybindMode.CORNER }
    val archerKey = +KeybindSetting("Archer", InputConstants.UNKNOWN, desc = "Leaps to your party's Archer.").withDependency { keybindsGroup.value && keybindMode.value == KeybindMode.CLASS }
    val berserkerKey = +KeybindSetting("Berserker", InputConstants.UNKNOWN, desc = "Leaps to your party's Berserker.").withDependency { keybindsGroup.value && keybindMode.value == KeybindMode.CLASS }
    val healerKey = +KeybindSetting("Healer", InputConstants.UNKNOWN, desc = "Leaps to your party's Healer.").withDependency { keybindsGroup.value && keybindMode.value == KeybindMode.CLASS }
    val mageKey = +KeybindSetting("Mage", InputConstants.UNKNOWN, desc = "Leaps to your party's Mage.").withDependency { keybindsGroup.value && keybindMode.value == KeybindMode.CLASS }
    val tankKey = +KeybindSetting("Tank", InputConstants.UNKNOWN, desc = "Leaps to your party's Tank.").withDependency { keybindsGroup.value && keybindMode.value == KeybindMode.CLASS }

    val leapAnnounce = +BooleanSetting("Leap Announce", true, desc = "Sends a party chat message when leaping to a teammate.")
    val announceMessage = +StringSetting("Announce Message", "Leaping to {name}!", length = 96, desc = "Message template sent on leap ({name} is replaced with the teammate).")

    @Volatile var lastDoorOpener: String = ""
        private set

    @Volatile private var visualYaw: Float = 0f
    @Volatile private var visualPitch: Float = 0f
    @Volatile private var visualLookUntilMs: Long = 0L
    @Volatile private var lastLeapAtMs: Long = 0L
    @Volatile private var lastAnnouncedLeapAtMs: Long = 0L

    private val DOOR_OPEN_RE = Regex("""^(\S{1,16}) opened a WITHER door!$""")
    private val LEAP_TELEPORT_RE = Regex("""^You have teleported to (\S{1,16})!$""")

    private data class Rect(val x1: Int, val y1: Int, val x2: Int, val y2: Int) {
        fun contains(mx: Int, my: Int): Boolean = mx in x1 until x2 && my in y1 until y2
    }

    init {
        on<LevelEvent.Load> {
            lastDoorOpener = ""
            visualLookUntilMs = 0L
        }
        on<LevelEvent.Unload> {
            lastDoorOpener = ""
            visualLookUntilMs = 0L
        }

        on<MessageEvent> {
            if (!DungeonUtils.inDungeons) return@on
            val clean = text.noControlCodes.trim()
            DOOR_OPEN_RE.matchEntire(clean)?.groupValues?.get(1)?.let { opener ->
                lastDoorOpener = opener
            }
            if (leapAnnounce.value) {
                LEAP_TELEPORT_RE.matchEntire(clean)?.groupValues?.get(1)?.let { targetName ->
                    val now = System.currentTimeMillis()
                    if (now - lastAnnouncedLeapAtMs > 2000L) {
                        lastAnnouncedLeapAtMs = now
                        val msg = announceMessage.value.replace("{name}", targetName)
                        if (msg.isNotBlank()) sendCommand("pc $msg")
                    }
                }
            }
        }

        on<ScreenEvent.KeyRelease> {
            if (!onKeyRelease.value) return@on
            val container = screen as? AbstractContainerScreen<*> ?: return@on
            if (isLeapOverlayActive(container) && handleLeapKey(container, input.key())) {
                cancel()
            }
        }

        on<ScreenCloseEvent> {
            if (screen is AbstractContainerScreen<*> && isSpiritLeapMenu(screen)) {
                // Ensure no stale overlay look lingers after cancelled leap
                if (visualLookUntilMs > 0L && System.currentTimeMillis() > visualLookUntilMs) {
                    visualLookUntilMs = 0L
                }
            }
        }
    }

    @JvmStatic
    fun isLeapOverlayActive(screen: AbstractContainerScreen<*>): Boolean =
        enabled && DungeonUtils.inDungeons && isSpiritLeapMenu(screen)

    @JvmStatic
    fun visualLook(partialTicks: Float): FloatArray? {
        if (!enabled || (!followTheirLook.value && !moveViewEarly.value)) {
            visualLookUntilMs = 0L
            return null
        }
        if (visualLookUntilMs <= 0L) return null
        if (System.currentTimeMillis() > visualLookUntilMs) {
            visualLookUntilMs = 0L
            return null
        }
        return floatArrayOf(visualYaw, visualPitch)
    }

    internal fun computeCardLayout(screenWidth: Int, screenHeight: Int, requestedScale: Float): Pair<Float, List<IntArray>> {
        val baseW = 136f
        val baseH = 62f
        val baseGap = 10f
        val req = requestedScale.coerceIn(0.5f, 2.0f)
        val availW = (screenWidth - 28).coerceAtLeast(160).toFloat()
        val availH = (screenHeight - 44).coerceAtLeast(100).toFloat()
        val fitScale = minOf(req, availW / (baseW * 2f + baseGap), availH / (baseH * 2f + baseGap)).coerceIn(0.45f, 2.0f)
        val cardW = (baseW * fitScale).toInt()
        val cardH = (baseH * fitScale).toInt()
        val gap = (baseGap * fitScale).toInt().coerceAtLeast(4)
        val totalW = cardW * 2 + gap
        val totalH = cardH * 2 + gap
        val startX = (screenWidth - totalW) / 2
        val startY = (screenHeight - totalH) / 2
        return fitScale to listOf(
            intArrayOf(startX, startY, startX + cardW, startY + cardH),
            intArrayOf(startX + cardW + gap, startY, startX + cardW * 2 + gap, startY + cardH),
            intArrayOf(startX, startY + cardH + gap, startX + cardW, startY + cardH * 2 + gap),
            intArrayOf(startX + cardW + gap, startY + cardH + gap, startX + cardW * 2 + gap, startY + cardH * 2 + gap),
        )
    }

    private fun cardRects(screen: Screen): Pair<Float, List<Rect>> {
        val (fit, raw) = computeCardLayout(screen.width, screen.height, renderScale.value)
        return fit to raw.map { Rect(it[0], it[1], it[2], it[3]) }
    }

    @JvmStatic
    fun renderOverlay(screen: AbstractContainerScreen<*>, graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int): Boolean {
        if (!isLeapOverlayActive(screen)) return false
        val entries = sortedTeammates(screen)
        if (leapVignette.value) {
            graphics.fill(0, 0, screen.width, screen.height, leapVignetteColor.value.rgba)
        }
        val font = mc.font
        val (scale, rects) = cardRects(screen)
        val titleY = (rects.first().y1 - 18).coerceAtLeast(6)
        graphics.centeredText(font, "§lSpirit Leap", screen.width / 2, titleY, 0xFFFFFFFF.toInt())
        for (i in 0 until 4) {
            val r = rects[i]
            val pair = entries.getOrNull(i)
            val hovered = r.contains(mouseX, mouseY)
            if (pair == null) {
                graphics.fill(r.x1, r.y1, r.x2, r.y2, 0x6616161C)
                drawRectBorder(graphics, r, 0x66444455)
                graphics.centeredText(font, "§8Empty", (r.x1 + r.x2) / 2, (r.y1 + r.y2) / 2 - 4, 0xFF888888.toInt())
                continue
            }
            val player = pair.first
            val baseCol = cardColor(player).rgba
            val fillCol = if (hovered) brightenArgb(baseCol) else baseCol
            graphics.fill(r.x1, r.y1, r.x2, r.y2, fillCol)
            drawRectBorder(graphics, r, if (hovered) 0xFFFFFFFF.toInt() else ClassColors.colorFor(player.clazz).rgba)
            val cy = (r.y1 + r.y2) / 2
            val faceSize = (30 * scale).toInt().coerceIn(16, (r.y2 - r.y1) - 12)
            val faceX = r.x1 + (10 * scale).toInt()
            val faceY = cy - faceSize / 2
            val classBorder = ClassColors.colorFor(player.clazz).rgba
            graphics.fill(faceX - 1, faceY - 1, faceX + faceSize + 1, faceY + faceSize + 1, classBorder)
            val skinTex = resolveSkinTexture(player)
            PlayerFaceExtractor.extractRenderState(graphics, skinTex, faceX, faceY, faceSize, true, false, -1)

            val keyLabel = cornerKeyHint(i)
            val keyBadge = if (keyLabel.isNotEmpty()) "§7[$keyLabel]" else ""
            if (keyBadge.isNotEmpty()) {
                graphics.text(font, keyBadge, r.x2 - font.width(keyBadge) - 5, r.y1 + 4, 0xFFCCCCCC.toInt(), true)
            }
            val textX = faceX + faceSize + (10 * scale).toInt()
            val maxTextW = (r.x2 - textX - 6).coerceAtLeast(24)
            val classLabel = player.clazz.name.lowercase().replaceFirstChar(Char::uppercase)
            val mainText = fitText(font, if (onlyClasses.value) classLabel else player.name, maxTextW)
            val subText = if (onlyClasses.value) "" else classLabel
            graphics.text(font, mainText, textX, cy - (if (subText.isEmpty()) 4 else 9), 0xFFFFFFFF.toInt(), true)
            if (subText.isNotEmpty()) {
                graphics.text(font, subText, textX, cy + 3, 0xFFDDDDDD.toInt(), true)
            }
        }
        return true
    }

    @JvmStatic
    fun handleMouseClick(screen: AbstractContainerScreen<*>, mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (!isLeapOverlayActive(screen)) return false
        if (button != InputConstants.MOUSE_BUTTON_LEFT && button != InputConstants.MOUSE_BUTTON_RIGHT) return true
        val entries = sortedTeammates(screen)
        val (_, rects) = cardRects(screen)
        val mx = mouseX.toInt()
        val my = mouseY.toInt()
        for (i in 0 until 4) {
            val pair = entries.getOrNull(i) ?: continue
            if (rects[i].contains(mx, my)) {
                executeLeap(screen, pair.second, pair.first)
                return true
            }
        }
        return true
    }

    @JvmStatic
    fun handleKeyPress(screen: AbstractContainerScreen<*>, keyCode: Int): Boolean {
        if (!isLeapOverlayActive(screen)) return false
        if (!onKeyRelease.value && handleLeapKey(screen, keyCode)) return true
        return false
    }

    private fun handleLeapKey(screen: AbstractContainerScreen<*>, keyCode: Int): Boolean {
        if (keyCode == InputConstants.UNKNOWN.value) return false
        val entries = sortedTeammates(screen)
        when (keybindMode.value) {
            KeybindMode.CORNER -> {
                val idx = when (keyCode) {
                    topLeftKey.value.value -> 0
                    topRightKey.value.value -> 1
                    bottomLeftKey.value.value -> 2
                    bottomRightKey.value.value -> 3
                    else -> -1
                }
                if (idx >= 0) {
                    val pair = entries.getOrNull(idx) ?: return false
                    executeLeap(screen, pair.second, pair.first)
                    return true
                }
            }
            KeybindMode.CLASS -> {
                val targetClass = when (keyCode) {
                    archerKey.value.value -> DungeonClass.ARCHER
                    berserkerKey.value.value -> DungeonClass.BERSERK
                    healerKey.value.value -> DungeonClass.HEALER
                    mageKey.value.value -> DungeonClass.MAGE
                    tankKey.value.value -> DungeonClass.TANK
                    else -> return false
                }
                val pair = entries.firstOrNull { it.first.clazz == targetClass } ?: return false
                executeLeap(screen, pair.second, pair.first)
                return true
            }
        }
        return false
    }

    internal fun resolveSkinTexture(player: DungeonPlayer): Identifier {
        player.playerSkin?.body()?.texturePath()?.let { return it }
        val conn = mc.connection
        if (conn != null) {
            conn.onlinePlayers.firstOrNull { it.profile.name.equals(player.name, ignoreCase = true) }
                ?.skin?.body()?.texturePath()?.let { return it }
        }
        return com.engineerclient.misc.LeapOrder.skin(player.name).body().texturePath()
    }

    internal fun fitText(font: net.minecraft.client.gui.Font, text: String, maxWidth: Int): String {
        if (font.width(text) <= maxWidth) return text
        var trimmed = text
        while (trimmed.isNotEmpty() && font.width("$trimmed…") > maxWidth) {
            trimmed = trimmed.dropLast(1)
        }
        return if (trimmed.isEmpty()) text.take(1) else "$trimmed…"
    }

    internal fun cornerKeyHint(index: Int): String = when (keybindMode.value) {
        KeybindMode.CORNER -> when (index) {
            0 -> topLeftKey.value.displayName.string
            1 -> topRightKey.value.displayName.string
            2 -> bottomLeftKey.value.displayName.string
            3 -> bottomRightKey.value.displayName.string
            else -> ""
        }
        KeybindMode.CLASS -> ""
    }

    private fun drawRectBorder(g: GuiGraphicsExtractor, r: Rect, color: Int) {
        g.fill(r.x1, r.y1, r.x2, r.y1 + 1, color)
        g.fill(r.x1, r.y2 - 1, r.x2, r.y2, color)
        g.fill(r.x1, r.y1 + 1, r.x1 + 1, r.y2 - 1, color)
        g.fill(r.x2 - 1, r.y1 + 1, r.x2, r.y2 - 1, color)
    }

    private fun brightenArgb(argb: Int): Int {
        val a = (argb ushr 24) and 0xFF
        val r = (((argb ushr 16) and 0xFF) + 28).coerceAtMost(255)
        val g = (((argb ushr 8) and 0xFF) + 28).coerceAtMost(255)
        val b = ((argb and 0xFF) + 28).coerceAtMost(255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun isSpiritLeapMenu(screen: Screen?): Boolean {
        val container = screen as? AbstractContainerScreen<*> ?: return false
        val title = container.title.string.noControlCodes
        return title.equals("Spirit Leap", ignoreCase = true) || title.contains("Spirit Leap", ignoreCase = true)
    }

    fun orderTeammates(raw: List<DungeonPlayer>): List<DungeonPlayer> {
        val ordered = when (sorting.value) {
            Sorting.CLASS -> raw.sortedBy { classOrder(it.clazz) }
            Sorting.NAME -> raw.sortedBy { it.name.lowercase() }
            Sorting.CUSTOM -> {
                val custom = DungeonUtils.customLeapOrder
                raw.sortedBy { player ->
                    val idx = custom.indexOfFirst { it.equals(player.name, ignoreCase = true) }
                    if (idx >= 0) idx else Int.MAX_VALUE
                }
            }
            Sorting.DEFAULT -> raw
        }
        if (fixedClassCorners.value) {
            val out = ArrayList<DungeonPlayer>(4)
            val cornerOrder = listOf(DungeonClass.ARCHER, DungeonClass.BERSERK, DungeonClass.MAGE, DungeonClass.TANK, DungeonClass.HEALER)
            for (c in cornerOrder) {
                ordered.firstOrNull { it.clazz == c && it !in out }?.let { out.add(it) }
                if (out.size >= 4) break
            }
            for (p in ordered) {
                if (p !in out && out.size < 4) out.add(p)
            }
            return out
        }
        return ordered.take(4)
    }

    fun sortedTeammates(backing: AbstractContainerScreen<*>): List<Pair<DungeonPlayer, Int>> {
        val raw = ArrayList<Pair<DungeonPlayer, Int>>()
        val roster = DungeonUtils.dungeonTeammatesNoSelf
        val slots = backing.menu.slots
        val limit = minOf(slots.size, 27)
        for (idx in 0 until limit) {
            val stack = slots[idx].item
            if (stack.isEmpty || stack.item != Items.PLAYER_HEAD) continue
            val name = stack.hoverName.string.noControlCodes.trim()
            if (name.isEmpty() || name.equals(" ", ignoreCase = true)) continue
            val match = roster.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: roster.firstOrNull { name.contains(it.name, ignoreCase = true) }
                ?: run {
                    val dead = stack.loreString.any { it.noControlCodes.contains("DEAD", ignoreCase = true) }
                    if (dead) continue
                    val cleanTok = name.split(' ').lastOrNull { it.isNotBlank() } ?: name
                    if (cleanTok.equals(mc.user.name, ignoreCase = true)) continue
                    DungeonPlayer(name = cleanTok, clazz = DungeonClass.UNKNOWN)
                }
            if (match.isDead) continue
            raw.add(match to idx)
        }
        val slotByName = raw.associate { it.first.name.lowercase() to it.second }
        return orderTeammates(raw.map { it.first }).mapNotNull { player ->
            val slotIdx = slotByName[player.name.lowercase()] ?: return@mapNotNull null
            player to slotIdx
        }
    }

    fun executeLeap(backing: AbstractContainerScreen<*>, slotIndex: Int, target: DungeonPlayer) {
        val player = mc.player ?: return
        val mode = mc.gameMode ?: return
        if (player.containerMenu !== backing.menu || slotIndex !in backing.menu.slots.indices) {
            mc.gui.setScreen(null)
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastLeapAtMs < 250L) return
        lastLeapAtMs = now
        val targetEntity = target.entity
        if (followTheirLook.value && targetEntity != null) {
            visualYaw = targetEntity.yRot
            visualPitch = targetEntity.xRot
            visualLookUntilMs = now + 600L
        } else if (moveViewEarly.value && targetEntity != null) {
            val dx = targetEntity.x - player.x
            val dz = targetEntity.z - player.z
            visualYaw = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat()
            visualPitch = player.xRot
            visualLookUntilMs = now + 600L
        }

        mode.handleContainerInput(backing.menu.containerId, slotIndex, 0, ContainerInput.PICKUP, player)
        if (leapAnnounce.value) {
            lastAnnouncedLeapAtMs = now
            val msg = announceMessage.value.replace("{name}", target.name)
            if (msg.isNotBlank()) sendCommand("pc $msg")
        }
    }

    fun cardColor(player: DungeonPlayer): Color {
        if (doorOpenerTint.value && lastDoorOpener.isNotEmpty() && player.name.equals(lastDoorOpener, ignoreCase = true)) {
            return doorOpenerColor.value
        }
        return when (colorStyle.value) {
            ColorStyle.CLASS -> ClassColors.colorFor(player.clazz).withAlpha(0.75f)
            ColorStyle.CUSTOM -> backgroundColor.value
            ColorStyle.DARK -> Colors.gray26.withAlpha(0.88f)
        }
    }

    /** Full-alpha world highlight color matching the teammate's Leap Menu card color. */
    fun highlightColorFor(player: DungeonPlayer): Color = cardColor(player).withAlpha(1f)

    private fun classOrder(clazz: DungeonClass): Int = when (clazz) {
        DungeonClass.ARCHER -> 0
        DungeonClass.BERSERK -> 1
        DungeonClass.HEALER -> 2
        DungeonClass.MAGE -> 3
        DungeonClass.TANK -> 4
        DungeonClass.EMPTY, DungeonClass.UNKNOWN -> 5
    }
}
