package adm.ec.features.player

import adm.ec.events.GuiEvent
import adm.ec.events.ScreenEvent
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
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack

/**
 * Adds keyboard and mouse shortcuts for Skyblock Wardrobe, Loadout, and Pet menus.
 */
object MenuKeybinds : Module(
    name = "MenuKeybinds",
    category = Category.SKYBLOCK,
    description = "Bind keys to select Wardrobe, Loadout, and Pet menu slots directly.",
) {
    val wardrobeKeybinds by BooleanSetting("Wardrobe Keybinds", true, desc = "Enable slot keybinds inside the Wardrobe menu.")
    val wardrobeNextPage by KeybindSetting("Wardrobe Next Page", InputConstants.UNKNOWN, desc = "Key to click Next Page in Wardrobe.").withDependency { wardrobeKeybinds }
    val wardrobePreviousPage by KeybindSetting("Wardrobe Previous Page", InputConstants.UNKNOWN, desc = "Key to click Previous Page in Wardrobe.").withDependency { wardrobeKeybinds }
    val wardrobeUnequip by KeybindSetting("Wardrobe Unequip", InputConstants.UNKNOWN, desc = "Key to unequip active Wardrobe set.").withDependency { wardrobeKeybinds }
    val wardrobeDisableUnequip by BooleanSetting("Wardrobe Disable Unequip", false, desc = "Prevent keybinds from unequipping an already-equipped Wardrobe set.").withDependency { wardrobeKeybinds }
    val wardrobe1 by KeybindSetting("Wardrobe 1", InputConstants.UNKNOWN, desc = "Wardrobe slot 1.").withDependency { wardrobeKeybinds }
    val wardrobe2 by KeybindSetting("Wardrobe 2", InputConstants.UNKNOWN, desc = "Wardrobe slot 2.").withDependency { wardrobeKeybinds }
    val wardrobe3 by KeybindSetting("Wardrobe 3", InputConstants.UNKNOWN, desc = "Wardrobe slot 3.").withDependency { wardrobeKeybinds }
    val wardrobe4 by KeybindSetting("Wardrobe 4", InputConstants.UNKNOWN, desc = "Wardrobe slot 4.").withDependency { wardrobeKeybinds }
    val wardrobe5 by KeybindSetting("Wardrobe 5", InputConstants.UNKNOWN, desc = "Wardrobe slot 5.").withDependency { wardrobeKeybinds }
    val wardrobe6 by KeybindSetting("Wardrobe 6", InputConstants.UNKNOWN, desc = "Wardrobe slot 6.").withDependency { wardrobeKeybinds }
    val wardrobe7 by KeybindSetting("Wardrobe 7", InputConstants.UNKNOWN, desc = "Wardrobe slot 7.").withDependency { wardrobeKeybinds }
    val wardrobe8 by KeybindSetting("Wardrobe 8", InputConstants.UNKNOWN, desc = "Wardrobe slot 8.").withDependency { wardrobeKeybinds }
    val wardrobe9 by KeybindSetting("Wardrobe 9", InputConstants.UNKNOWN, desc = "Wardrobe slot 9.").withDependency { wardrobeKeybinds }

    val loadoutKeybinds by BooleanSetting("Loadout Keybinds", false, desc = "Enable slot keybinds inside Loadout menus.")
    val loadoutNextPage by KeybindSetting("Loadout Next Page", InputConstants.UNKNOWN, desc = "Key to click Next Page in Loadouts.").withDependency { loadoutKeybinds }
    val loadoutPreviousPage by KeybindSetting("Loadout Previous Page", InputConstants.UNKNOWN, desc = "Key to click Previous Page in Loadouts.").withDependency { loadoutKeybinds }
    val loadout1 by KeybindSetting("Loadout 1", InputConstants.UNKNOWN, desc = "Loadout slot 1.").withDependency { loadoutKeybinds }
    val loadout2 by KeybindSetting("Loadout 2", InputConstants.UNKNOWN, desc = "Loadout slot 2.").withDependency { loadoutKeybinds }
    val loadout3 by KeybindSetting("Loadout 3", InputConstants.UNKNOWN, desc = "Loadout slot 3.").withDependency { loadoutKeybinds }
    val loadout4 by KeybindSetting("Loadout 4", InputConstants.UNKNOWN, desc = "Loadout slot 4.").withDependency { loadoutKeybinds }
    val loadout5 by KeybindSetting("Loadout 5", InputConstants.UNKNOWN, desc = "Loadout slot 5.").withDependency { loadoutKeybinds }
    val loadout6 by KeybindSetting("Loadout 6", InputConstants.UNKNOWN, desc = "Loadout slot 6.").withDependency { loadoutKeybinds }
    val loadout7 by KeybindSetting("Loadout 7", InputConstants.UNKNOWN, desc = "Loadout slot 7.").withDependency { loadoutKeybinds }
    val loadout8 by KeybindSetting("Loadout 8", InputConstants.UNKNOWN, desc = "Loadout slot 8.").withDependency { loadoutKeybinds }
    val loadout9 by KeybindSetting("Loadout 9", InputConstants.UNKNOWN, desc = "Loadout slot 9.").withDependency { loadoutKeybinds }
    val loadout10 by KeybindSetting("Loadout 10", InputConstants.UNKNOWN, desc = "Loadout slot 10.").withDependency { loadoutKeybinds }
    val loadout11 by KeybindSetting("Loadout 11", InputConstants.UNKNOWN, desc = "Loadout slot 11.").withDependency { loadoutKeybinds }
    val loadout12 by KeybindSetting("Loadout 12", InputConstants.UNKNOWN, desc = "Loadout slot 12.").withDependency { loadoutKeybinds }
    val loadoutSlots by StringSetting("Loadout Slots", "", length = 64, placeholder = "auto", desc = "Optional comma-separated container slot override for loadouts (blank = auto-detect).")
        .withDependency { loadoutKeybinds }

    val petKeybinds by BooleanSetting("Pet Keybinds", false, desc = "Enable slot keybinds inside the Pets menu.")
    val petNextPage by KeybindSetting("Pet Next Page", InputConstants.UNKNOWN, desc = "Key to click Next Page in Pets.").withDependency { petKeybinds }
    val petPreviousPage by KeybindSetting("Pet Previous Page", InputConstants.UNKNOWN, desc = "Key to click Previous Page in Pets.").withDependency { petKeybinds }
    val petUnequip by KeybindSetting("Pet Unequip", InputConstants.UNKNOWN, desc = "Key to unequip active Pet.").withDependency { petKeybinds }
    val petDisableUnequip by BooleanSetting("Pet Disable Unequip", false, desc = "Prevent keybinds from unequipping an already-equipped Pet.").withDependency { petKeybinds }
    val closeIfEquipped by BooleanSetting("Close If Equipped", false, desc = "Close the menu immediately if the targeted slot is already equipped.").withDependency { petKeybinds }
    val pet1 by KeybindSetting("Pet 1", InputConstants.UNKNOWN, desc = "Pet slot 1.").withDependency { petKeybinds }
    val pet2 by KeybindSetting("Pet 2", InputConstants.UNKNOWN, desc = "Pet slot 2.").withDependency { petKeybinds }
    val pet3 by KeybindSetting("Pet 3", InputConstants.UNKNOWN, desc = "Pet slot 3.").withDependency { petKeybinds }
    val pet4 by KeybindSetting("Pet 4", InputConstants.UNKNOWN, desc = "Pet slot 4.").withDependency { petKeybinds }
    val pet5 by KeybindSetting("Pet 5", InputConstants.UNKNOWN, desc = "Pet slot 5.").withDependency { petKeybinds }
    val pet6 by KeybindSetting("Pet 6", InputConstants.UNKNOWN, desc = "Pet slot 6.").withDependency { petKeybinds }
    val pet7 by KeybindSetting("Pet 7", InputConstants.UNKNOWN, desc = "Pet slot 7.").withDependency { petKeybinds }
    val pet8 by KeybindSetting("Pet 8", InputConstants.UNKNOWN, desc = "Pet slot 8.").withDependency { petKeybinds }
    val pet9 by KeybindSetting("Pet 9", InputConstants.UNKNOWN, desc = "Pet slot 9.").withDependency { petKeybinds }
    val petSlots by StringSetting("Pet Slots", "10,11,12,13,14,15,16,19,20", length = 64, desc = "Comma-separated container slot indices for pet entries.")
        .withDependency { petKeybinds }

    val useHotbarBinds by BooleanSetting("Use Hotbar Binds", true, desc = "Allow vanilla hotbar keys (1-9) to pick menu slots when no custom bind is matched.")
    val clickDelay by NumberSetting("Click Delay", 100, 0..500, 10, unit = "ms", desc = "Minimum cooldown between menu keybind clicks.")

    private val wardrobeKeys get() = listOf(wardrobe1, wardrobe2, wardrobe3, wardrobe4, wardrobe5, wardrobe6, wardrobe7, wardrobe8, wardrobe9)
    private val loadoutKeys get() = listOf(loadout1, loadout2, loadout3, loadout4, loadout5, loadout6, loadout7, loadout8, loadout9, loadout10, loadout11, loadout12)
    private val petKeys get() = listOf(pet1, pet2, pet3, pet4, pet5, pet6, pet7, pet8, pet9)

    private val PET_TITLE_RE = Regex("""^(\(\d+/\d+\)\s*)?pets\b""")
    private val LOADOUT_PAGE_RE = Regex("""\((\d+)/(\d+)\)\s*loadout""", RegexOption.IGNORE_CASE)
    internal val DEFAULT_LOADOUT_SLOTS = listOf(14, 15, 16, 23, 24, 25, 32, 33, 34, 41, 42, 43)
    private var lastClickMs = 0L

    internal enum class MenuKind { WARDROBE, LOADOUT, PET }

    init {
        on<GuiEvent.KeyPress> {
            if (handleInput(screen, InputConstants.Type.KEYBOARD, keyCode)) cancel()
        }
        on<ScreenEvent.MouseClick> {
            if (handleInput(screen, InputConstants.Type.MOUSE, click.button())) cancel()
        }
    }

    private fun matchesBind(kb: InputConstants.Key, type: InputConstants.Type, code: Int): Boolean =
        kb != InputConstants.UNKNOWN && kb.type == type && kb.value == code

    private fun handleInput(screen: net.minecraft.client.gui.screens.Screen, type: InputConstants.Type, code: Int): Boolean {
        val container = screen as? AbstractContainerScreen<*> ?: return false
        val title = container.title.string.noControlCodes.lowercase()
        val kind = detectMenu(title) ?: return false

        val now = System.currentTimeMillis()
        if (now - lastClickMs < clickDelay.toLong()) return false

        val nextKey = when (kind) {
            MenuKind.WARDROBE -> wardrobeNextPage
            MenuKind.LOADOUT -> loadoutNextPage
            MenuKind.PET -> petNextPage
        }
        val prevKey = when (kind) {
            MenuKind.WARDROBE -> wardrobePreviousPage
            MenuKind.LOADOUT -> loadoutPreviousPage
            MenuKind.PET -> petPreviousPage
        }
        val unequipKey = when (kind) {
            MenuKind.WARDROBE -> wardrobeUnequip
            MenuKind.LOADOUT -> InputConstants.UNKNOWN
            MenuKind.PET -> petUnequip
        }
        val disableUnequip = when (kind) {
            MenuKind.WARDROBE -> wardrobeDisableUnequip
            MenuKind.LOADOUT -> false
            MenuKind.PET -> petDisableUnequip
        }

        if (matchesBind(nextKey, type, code)) {
            val clicked = if (kind == MenuKind.LOADOUT) {
                val pageMatch = LOADOUT_PAGE_RE.find(title)
                val cur = pageMatch?.groupValues?.get(1)?.toIntOrNull()
                val total = pageMatch?.groupValues?.get(2)?.toIntOrNull()
                if (cur != null && total != null && cur < total && 44 < container.menu.slots.size) {
                    clickSlot(container, 44)
                    true
                } else {
                    clickMatchingItem(container, "next page")
                }
            } else {
                clickMatchingItem(container, "next page")
            }
            if (clicked) {
                lastClickMs = now
                return true
            }
            return false
        }
        if (matchesBind(prevKey, type, code)) {
            val clicked = if (kind == MenuKind.LOADOUT) {
                val pageMatch = LOADOUT_PAGE_RE.find(title)
                val cur = pageMatch?.groupValues?.get(1)?.toIntOrNull()
                if (cur != null && cur > 1 && 17 < container.menu.slots.size) {
                    clickSlot(container, 17)
                    true
                } else {
                    clickMatchingItem(container, "previous page")
                }
            } else {
                clickMatchingItem(container, "previous page")
            }
            if (clicked) {
                lastClickMs = now
                return true
            }
            return false
        }
        if (matchesBind(unequipKey, type, code)) {
            if (!disableUnequip && clickEquippedSlot(container)) {
                lastClickMs = now
                return true
            }
            return false
        }

        val targetIdx = resolveTargetIndex(kind, type, code) ?: return false
        val menu = container.menu
        val slotIdx = resolveSlotIndex(kind, targetIdx, menu) ?: return false
        val slot = menu.slots.getOrNull(slotIdx) ?: return false
        val stack = slot.item
        if (stack.isEmpty) return false
        if (kind == MenuKind.LOADOUT) {
            val path = BuiltInRegistries.ITEM.getKey(stack.item).path
            if (path.endsWith("stained_glass_pane") || path == "barrier") return false
            val hasEquipLore = stack.loreString.any { it.noControlCodes.lowercase().contains("click to equip") }
            if (!hasEquipLore && slotIdx !in DEFAULT_LOADOUT_SLOTS && loadoutSlots.isBlank()) return false
        }

        val equipped = isEquippedStack(stack)
        if (equipped) {
            if (kind == MenuKind.PET && closeIfEquipped) {
                mc.player?.closeContainer()
                lastClickMs = now
                return true
            }
            if (disableUnequip) return true
        }
        clickSlot(container, slot.index)
        lastClickMs = now
        return true
    }

    internal fun detectMenu(titleLower: String): MenuKind? = when {
        wardrobeKeybinds && (titleLower.contains("wardrobe") || titleLower.contains("armor sets") || titleLower.contains("equipment sets")) -> MenuKind.WARDROBE
        loadoutKeybinds && titleLower.contains("loadout") -> MenuKind.LOADOUT
        petKeybinds && PET_TITLE_RE.containsMatchIn(titleLower) -> MenuKind.PET
        else -> null
    }

    internal fun resolveTargetIndex(kind: MenuKind, type: InputConstants.Type, code: Int): Int? {
        val keys = when (kind) {
            MenuKind.WARDROBE -> wardrobeKeys
            MenuKind.LOADOUT -> loadoutKeys
            MenuKind.PET -> petKeys
        }
        keys.forEachIndexed { idx, kb ->
            if (matchesBind(kb, type, code)) return idx
        }
        if (!useHotbarBinds || type != InputConstants.Type.KEYBOARD) return null
        val hotbarIdx = runCatching {
            mc.options.keyHotbarSlots.indexOfFirst { it.matches(net.minecraft.client.input.KeyEvent(code, 0, 0)) }
        }.getOrDefault(-1)
        val numIdx = if (hotbarIdx >= 0) hotbarIdx else code - InputConstants.KEY_1
        return numIdx.takeIf { it in 0..8 }
    }

    private fun resolveSlotIndex(kind: MenuKind, targetIdx: Int, menu: AbstractContainerMenu): Int? {
        val slotCount = menu.slots.size
        return when (kind) {
            MenuKind.WARDROBE -> (36 + targetIdx).takeIf { targetIdx in 0..8 && it < slotCount }
            MenuKind.LOADOUT -> resolveLoadoutSlots().getOrNull(targetIdx)?.takeIf { it in 0 until slotCount }
            MenuKind.PET -> parseSlotList(petSlots).getOrNull(targetIdx)?.takeIf { it in 0 until slotCount }
        }
    }

    internal fun resolveLoadoutSlots(): List<Int> {
        val manual = loadoutSlots.trim()
        if (manual.isNotEmpty()) {
            val parsed = parseSlotList(manual)
            if (parsed.isNotEmpty()) return parsed
        }
        return DEFAULT_LOADOUT_SLOTS
    }

    private fun parseSlotList(csv: String): List<Int> =
        csv.split(',').mapNotNull { it.trim().toIntOrNull() }

    private fun isEquippedStack(stack: ItemStack): Boolean {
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
