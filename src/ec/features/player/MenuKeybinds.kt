package adm.ec.features.player

import adm.ec.events.GuiEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.utils.loreString
import adm.ec.utils.noControlCodes
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.ContainerInput

/**
 * Adds keyboard shortcuts for Skyblock Wardrobe, Loadout, and Pet menus.
 */
object MenuKeybinds : Module(
    name = "MenuKeybinds",
    category = Category.SKYBLOCK,
    description = "Bind keys to select Wardrobe, Loadout, and Pet menu slots directly.",
) {
    val wardrobeKeybinds by BooleanSetting("Wardrobe Keybinds", true, desc = "Enable slot keybinds inside the Wardrobe menu.")
    val loadoutKeybinds by BooleanSetting("Loadout Keybinds", false, desc = "Enable slot keybinds inside Equipment/Loadout menus.")
    val petKeybinds by BooleanSetting("Pet Keybinds", false, desc = "Enable slot keybinds inside the Pets menu.")
    val useHotbarBinds by BooleanSetting("Use Hotbar Binds", true, desc = "Allow vanilla hotbar keys (1-9) to pick menu slots when no custom bind is matched.")
    val nextPage by KeybindSetting("Next Page", InputConstants.UNKNOWN, desc = "Key to click the Next Page arrow.")
    val previousPage by KeybindSetting("Previous Page", InputConstants.UNKNOWN, desc = "Key to click the Previous Page arrow.")
    val unequip by KeybindSetting("Unequip", InputConstants.UNKNOWN, desc = "Key to click the equipped item slot to unequip it.")
    val disableUnequip by BooleanSetting("Disable Unequip", false, desc = "Prevent keybinds from unequipping an already-equipped entry.")
    val closeIfEquipped by BooleanSetting("Close If Equipped", false, desc = "Close the menu immediately if the targeted slot is already equipped.")

    val wardrobe1 by KeybindSetting("Wardrobe 1", InputConstants.UNKNOWN, desc = "Wardrobe slot 1.").withDependency { wardrobeKeybinds }
    val wardrobe2 by KeybindSetting("Wardrobe 2", InputConstants.UNKNOWN, desc = "Wardrobe slot 2.").withDependency { wardrobeKeybinds }
    val wardrobe3 by KeybindSetting("Wardrobe 3", InputConstants.UNKNOWN, desc = "Wardrobe slot 3.").withDependency { wardrobeKeybinds }
    val wardrobe4 by KeybindSetting("Wardrobe 4", InputConstants.UNKNOWN, desc = "Wardrobe slot 4.").withDependency { wardrobeKeybinds }
    val wardrobe5 by KeybindSetting("Wardrobe 5", InputConstants.UNKNOWN, desc = "Wardrobe slot 5.").withDependency { wardrobeKeybinds }
    val wardrobe6 by KeybindSetting("Wardrobe 6", InputConstants.UNKNOWN, desc = "Wardrobe slot 6.").withDependency { wardrobeKeybinds }
    val wardrobe7 by KeybindSetting("Wardrobe 7", InputConstants.UNKNOWN, desc = "Wardrobe slot 7.").withDependency { wardrobeKeybinds }
    val wardrobe8 by KeybindSetting("Wardrobe 8", InputConstants.UNKNOWN, desc = "Wardrobe slot 8.").withDependency { wardrobeKeybinds }
    val wardrobe9 by KeybindSetting("Wardrobe 9", InputConstants.UNKNOWN, desc = "Wardrobe slot 9.").withDependency { wardrobeKeybinds }

    val loadoutSlots by StringSetting("Loadout Slots", "10,11,12,13,14,15,16,19,20", length = 64, desc = "Comma-separated container slot indices for loadout entries.")
        .withDependency { loadoutKeybinds }
    val petSlots by StringSetting("Pet Slots", "10,11,12,13,14,15,16,19,20", length = 64, desc = "Comma-separated container slot indices for pet entries.")
        .withDependency { petKeybinds }
    val clickDelay by NumberSetting("Click Delay", 100, 0..500, 10, unit = "ms", desc = "Minimum cooldown between menu keybind clicks.")

    private val wardrobeKeys get() = listOf(wardrobe1, wardrobe2, wardrobe3, wardrobe4, wardrobe5, wardrobe6, wardrobe7, wardrobe8, wardrobe9)
    private var lastClickMs = 0L

    private enum class MenuKind { WARDROBE, LOADOUT, PET }

    init {
        on<GuiEvent.KeyPress> {
            val container = screen as? AbstractContainerScreen<*> ?: return@on
            val title = container.title.string.noControlCodes.lowercase()
            val kind = detectMenu(title) ?: return@on

            val now = System.currentTimeMillis()
            if (now - lastClickMs < clickDelay.toLong()) return@on

            val menu = container.menu
            when {
                nextPage.value == keyCode && keyCode != InputConstants.UNKNOWN.value -> {
                    if (clickMatchingItem(container, "next page")) {
                        lastClickMs = now
                        cancel()
                    }
                }
                previousPage.value == keyCode && keyCode != InputConstants.UNKNOWN.value -> {
                    if (clickMatchingItem(container, "previous page")) {
                        lastClickMs = now
                        cancel()
                    }
                }
                unequip.value == keyCode && keyCode != InputConstants.UNKNOWN.value -> {
                    if (!disableUnequip && clickEquippedSlot(container)) {
                        lastClickMs = now
                        cancel()
                    }
                }
                else -> {
                    val slotIdx = resolveTargetSlot(kind, keyCode, menu.slots.size) ?: return@on
                    val slot = menu.slots.getOrNull(slotIdx) ?: return@on
                    val stack = slot.item
                    if (stack.isEmpty) return@on
                    val equipped = isEquippedStack(stack)
                    if (equipped) {
                        if (closeIfEquipped) {
                            mc.player?.closeContainer()
                            lastClickMs = now
                            cancel()
                            return@on
                        }
                        if (disableUnequip) {
                            cancel()
                            return@on
                        }
                    }
                    clickSlot(container, slot.index)
                    lastClickMs = now
                    cancel()
                }
            }
        }
    }

    private fun detectMenu(titleLower: String): MenuKind? = when {
        wardrobeKeybinds && titleLower.contains("wardrobe") -> MenuKind.WARDROBE
        loadoutKeybinds && (titleLower.contains("loadout") || titleLower.contains("your equipment")) -> MenuKind.LOADOUT
        petKeybinds && titleLower.startsWith("pets") -> MenuKind.PET
        else -> null
    }

    private fun resolveTargetSlot(kind: MenuKind, keyCode: Int, slotCount: Int): Int? {
        // Explicit Wardrobe slot keybinds take precedence for Wardrobe menus.
        if (kind == MenuKind.WARDROBE) {
            wardrobeKeys.forEachIndexed { idx, kb ->
                val bound = kb.value
                if (bound != InputConstants.UNKNOWN.value && bound == keyCode) {
                    return (36 + idx).takeIf { it < slotCount }
                }
            }
        }

        if (!useHotbarBinds) return null
        val hotbarIdx = mc.options.keyHotbarSlots.indexOfFirst { it.matches(net.minecraft.client.input.KeyEvent(keyCode, 0, 0)) }
        val numIdx = if (hotbarIdx >= 0) hotbarIdx else keyCode - InputConstants.KEY_1
        if (numIdx !in 0..8) return null

        return when (kind) {
            MenuKind.WARDROBE -> (36 + numIdx).takeIf { it < slotCount }
            MenuKind.LOADOUT -> parseSlotList(loadoutSlots).getOrNull(numIdx)?.takeIf { it in 0 until slotCount }
            MenuKind.PET -> parseSlotList(petSlots).getOrNull(numIdx)?.takeIf { it in 0 until slotCount }
        }
    }

    private fun parseSlotList(csv: String): List<Int> =
        csv.split(',').mapNotNull { it.trim().toIntOrNull() }

    private fun isEquippedStack(stack: net.minecraft.world.item.ItemStack): Boolean {
        val lore = stack.loreString
        return lore.any { line ->
            val clean = line.noControlCodes.lowercase()
            clean.contains("equipped") || clean.contains("click to despawn")
        }
    }

    private fun clickMatchingItem(screen: AbstractContainerScreen<*>, needle: String): Boolean {
        val slot = screen.menu.slots.firstOrNull { s ->
            !s.item.isEmpty && s.item.hoverName.string.noControlCodes.lowercase().contains(needle)
        } ?: return false
        clickSlot(screen, slot.index)
        return true
    }

    private fun clickEquippedSlot(screen: AbstractContainerScreen<*>): Boolean {
        val slot = screen.menu.slots.firstOrNull { s -> !s.item.isEmpty && isEquippedStack(s.item) } ?: return false
        clickSlot(screen, slot.index)
        return true
    }

    private fun clickSlot(screen: AbstractContainerScreen<*>, slotIndex: Int) {
        val player = mc.player ?: return
        val gm = mc.gameMode ?: return
        gm.handleContainerInput(screen.menu.containerId, slotIndex, 0, ContainerInput.PICKUP, player)
    }
}
