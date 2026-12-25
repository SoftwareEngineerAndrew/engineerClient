package adm.ec.features.dungeon

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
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
import adm.ec.utils.noControlCodes
import adm.ec.utils.sendCommand
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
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

    private val DOOR_OPEN_RE = Regex("""^(\S{1,16}) opened a WITHER door!$""")

    init {
        on<LevelEvent.Load> {
            lastDoorOpener = ""
        }
        on<LevelEvent.Unload> {
            lastDoorOpener = ""
        }

        on<MessageEvent> {
            if (!DungeonUtils.inDungeons) return@on
            val clean = text.noControlCodes.trim()
            DOOR_OPEN_RE.matchEntire(clean)?.groupValues?.get(1)?.let { opener ->
                lastDoorOpener = opener
            }
        }

        on<ScreenEvent.Open> {
            if (!enabled || !DungeonUtils.inDungeons) return@on
            val container = screen as? AbstractContainerScreen<*> ?: return@on
            if (!isSpiritLeapMenu(container)) return@on

            val targetScreen = LeapMenuScreen(container)
            cancel()
            mc.execute { mc.gui.setScreen(targetScreen) }
        }
    }

    fun isSpiritLeapMenu(screen: Screen?): Boolean {
        val container = screen as? AbstractContainerScreen<*> ?: return false
        val title = container.title.string.noControlCodes
        return title.equals("Spirit Leap", ignoreCase = true) || title.contains("Spirit Leap", ignoreCase = true)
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
            val match = roster.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: continue
            if (match.isDead) continue
            raw.add(match to idx)
        }

        val ordered = when (sorting.value) {
            Sorting.CLASS -> raw.sortedBy { classOrder(it.first.clazz) }
            Sorting.NAME -> raw.sortedBy { it.first.name.lowercase() }
            Sorting.CUSTOM -> {
                val custom = DungeonUtils.customLeapOrder
                raw.sortedBy { pair ->
                    val idx = custom.indexOfFirst { it.equals(pair.first.name, ignoreCase = true) }
                    if (idx >= 0) idx else Int.MAX_VALUE
                }
            }
            Sorting.DEFAULT -> raw
        }

        if (fixedClassCorners.value) {
            val out = ArrayList<Pair<DungeonPlayer, Int>>(4)
            val cornerOrder = listOf(DungeonClass.ARCHER, DungeonClass.BERSERK, DungeonClass.MAGE, DungeonClass.TANK, DungeonClass.HEALER)
            for (c in cornerOrder) {
                ordered.firstOrNull { it.first.clazz == c && it !in out }?.let { out.add(it) }
                if (out.size >= 4) break
            }
            for (p in ordered) {
                if (p !in out && out.size < 4) out.add(p)
            }
            return out
        }
        return ordered.take(4)
    }

    fun executeLeap(backing: AbstractContainerScreen<*>, slotIndex: Int, target: DungeonPlayer) {
        val player = mc.player ?: return
        val mode = mc.gameMode ?: return
        if (player.containerMenu !== backing.menu || slotIndex !in backing.menu.slots.indices) {
            mc.gui.setScreen(null)
            return
        }
        val targetEntity = target.entity
        if (followTheirLook.value && targetEntity != null) {
            player.yRot = targetEntity.yRot
            player.xRot = targetEntity.xRot
        } else if (moveViewEarly.value && targetEntity != null) {
            val dx = targetEntity.x - player.x
            val dz = targetEntity.z - player.z
            val yaw = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat()
            player.yRot = yaw
        }

        mode.handleContainerInput(backing.menu.containerId, slotIndex, 0, ContainerInput.PICKUP, player)
        if (leapAnnounce.value) {
            val msg = announceMessage.value.replace("{name}", target.name)
            if (msg.isNotBlank()) sendCommand("pc $msg")
        }
        player.closeContainer()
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

    private fun classOrder(clazz: DungeonClass): Int = when (clazz) {
        DungeonClass.ARCHER -> 0
        DungeonClass.BERSERK -> 1
        DungeonClass.HEALER -> 2
        DungeonClass.MAGE -> 3
        DungeonClass.TANK -> 4
        DungeonClass.EMPTY, DungeonClass.UNKNOWN -> 5
    }
}
