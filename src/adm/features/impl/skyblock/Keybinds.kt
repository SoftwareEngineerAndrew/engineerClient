package com.adm.features.impl.skyblock

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.on
import com.adm.features.*
import com.adm.utils.*
import com.adm.utils.render.drawLine
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.screens.inventory.*
import net.minecraft.world.inventory.*

object MenuKeybinds : Module(name = "LD WD Pet Keybinds", description = "Keybinds for the wardrobe, loadout and pets menus.", key = null) {
    private val wardrobeOn by BooleanSetting("Wardrobe Keybinds", true, desc = "Keybinds work in the wardrobe."); private val loadoutOn by BooleanSetting("Loadout Keybinds", true, desc = "Keybinds work in the loadout menu.")
    private val petOn by BooleanSetting("Pet Keybinds", true, desc = "Keybinds work in the pets menu."); private val useHotbarBinds by BooleanSetting("Use Hotbar Binds", false, desc = "Wardrobe and loadout slots 1-9 follow your hotbar keys.")
    private val wardrobeNext by KeybindSetting("Wardrobe Next Page", InputConstants.KEY_RIGHT, desc = "Next wardrobe page."); private val wardrobePrevious by KeybindSetting("Wardrobe Previous Page", InputConstants.KEY_LEFT, desc = "Previous wardrobe page.")
    private val wardrobeUnequip by KeybindSetting("Wardrobe Unequip", InputConstants.UNKNOWN, desc = "Unequips the equipped wardrobe set."); private val wardrobeNoUnequip by BooleanSetting("Wardrobe Disable Unequip", desc = "Prevents unequipping the equipped set.")
    private val wardrobeAdvanced by DropdownSetting("Wardrobe Slots", desc = "Shows keybinds to equip each wardrobe slot.")
    private val wardrobeKeys = (1..9).map { registerSetting(KeybindSetting("Wardrobe $it", InputConstants.KEY_1 + it - 1, desc = "Equips wardrobe slot $it.").withDependency { wardrobeAdvanced }) }
    private val loadoutNext by KeybindSetting("Loadout Next Page", InputConstants.KEY_RIGHT, desc = "Next loadout page."); private val loadoutPrevious by KeybindSetting("Loadout Previous Page", InputConstants.KEY_LEFT, desc = "Previous loadout page.")
    private val loadoutAdvanced by DropdownSetting("Loadout Slots", desc = "Shows keybinds to equip each loadout slot.")
    private val loadoutKeys = intArrayOf(InputConstants.KEY_1, InputConstants.KEY_2, InputConstants.KEY_3, InputConstants.KEY_4, InputConstants.KEY_5, InputConstants.KEY_6, InputConstants.KEY_7, InputConstants.KEY_8, InputConstants.KEY_9, InputConstants.KEY_0, InputConstants.KEY_MINUS, InputConstants.KEY_EQUALS)
        .mapIndexed { i, d -> registerSetting(KeybindSetting("Loadout ${i + 1}", d, desc = "Equips loadout slot ${i + 1}.").withDependency { loadoutAdvanced }) }
    private val petUnequip by KeybindSetting("Pet Unequip", InputConstants.UNKNOWN, desc = "Unequips the current pet."); private val petNext by KeybindSetting("Pet Next Page", InputConstants.UNKNOWN, desc = "Next pets page.")
    private val petPrevious by KeybindSetting("Pet Previous Page", InputConstants.UNKNOWN, desc = "Previous pets page."); private val petNoUnequip by BooleanSetting("Pet Disable Unequip", false, desc = "Pet keybinds never unequip a pet.")
    private val closeIfAlreadyEquipped by BooleanSetting("Close If Equipped", false, desc = "Closes the pets menu if the pet is already equipped.")
    private val petAdvanced by DropdownSetting("Pet Slots", desc = "Shows keybinds to equip each pet.")
    private val petKeys = (1..9).map { registerSetting(KeybindSetting("Pet $it", InputConstants.KEY_1 + it - 1, desc = "Pet $it on the list.").withDependency { petAdvanced }) }

    private val wardrobeRegex = Regex("\\((\\d)/(\\d)\\) (Armor|Equipment) Sets"); private val equippedRegex = Regex("Slot (\\d): Equipped")
    private val loadoutRegex = Regex("\\((\\d)/(\\d)\\) Loadout"); private val petsRegex = Regex("(?:\\((\\d)/(\\d)\\)\\s*)?Pets")
    private val loadoutSlots = intArrayOf(14, 15, 16, 23, 24, 25, 32, 33, 34, 41, 42, 43); private val petSlots = intArrayOf(10, 11, 12, 13, 14, 15, 16, 19, 20)
    private var lastEquip = 0L

    init {
        on<ScreenEvent.MouseClick> { if (screen is AbstractContainerScreen<*> && onClick(screen, InputConstants.Type.MOUSE.getOrCreate(click.button()))) cancel() }
        on<ScreenEvent.KeyPress> { if (screen is AbstractContainerScreen<*> && onClick(screen, InputConstants.getKey(input))) cancel() }
    }

    private fun onClick(screen: AbstractContainerScreen<*>, key: InputConstants.Key): Boolean {
        val t = screen.title.string
        val idx = when { wardrobeOn && wardrobeRegex.containsMatchIn(t) -> wardrobe(screen, t, key); loadoutOn && loadoutRegex.containsMatchIn(t) -> loadout(screen, t, key); petOn && petsRegex.containsMatchIn(t) -> pet(screen, t, key); else -> null } ?: return false
        if (idx != -2) mc.player?.clickSlot(idx); return true
    }

    private fun equip(i: Int) = System.currentTimeMillis().let { if (it - lastEquip < 300L) -2 else { lastEquip = it; i } }
    private fun hotbarIndex(key: InputConstants.Key) = if (useHotbarBinds) mc.options.keyHotbarSlots.indexOfFirst { it.matches(key) } else -1
    private fun pages(r: Regex, t: String, d: Int = 0): Pair<Int, Int>? = r.find(t)?.destructured?.let { (it.component1().toIntOrNull() ?: if (d > 0) d else return null) to (it.component2().toIntOrNull() ?: if (d > 0) d else return null) }

    private fun wardrobe(s: AbstractContainerScreen<*>, title: String, key: InputConstants.Key): Int? {
        val (cur, tot) = pages(wardrobeRegex, title) ?: return null; val eq = s.menu.slots.find { equippedRegex.matches(it.item.hoverName.string) }?.index
        val idx = when (key) {
            wardrobeNext -> return if (cur < tot) 53 else null; wardrobePrevious -> return if (cur > 1) 45 else null; wardrobeUnequip -> eq ?: return null
            else -> { val ki = hotbarIndex(key).takeIf { it != -1 } ?: (if (useHotbarBinds) null else wardrobeKeys.indexOfFirst { it.value == key }.takeIf { it != -1 }) ?: return null; if (eq == ki + 36 && wardrobeNoUnequip) return null.also { modMessage("§cSet already equipped.") }; ki + 36 }
        }
        return if (wardrobeNoUnequip && s.menu.slots[idx].item.isEmpty) null else equip(idx)
    }

    private fun loadout(s: AbstractContainerScreen<*>, title: String, key: InputConstants.Key): Int? {
        val (cur, tot) = pages(loadoutRegex, title) ?: return null
        return when (key) {
            loadoutNext -> if (cur < tot) 44 else null; loadoutPrevious -> if (cur > 1) 17 else null
            else -> {
                val ki = hotbarIndex(key).takeIf { it != -1 } ?: loadoutKeys.indexOfFirst { it.value == key }.takeIf { !useHotbarBinds || it >= 9 } ?: return null
                val idx = loadoutSlots.getOrNull(ki) ?: return null
                if (s.menu.slots.getOrNull(idx)?.item?.loreString?.any { "Left-click to equip!" in it } != true) null else equip(idx)
            }
        }
    }

    private fun pet(s: AbstractContainerScreen<*>, title: String, key: InputConstants.Key): Int? {
        val (cur, tot) = pages(petsRegex, title, 1) ?: return null
        val idx = when (key) {
            petNext -> return if (cur < tot) 53 else null.also { modMessage("§cYou are already on the last page.") }
            petPrevious -> return if (cur > 1) 45 else null.also { modMessage("§cYou are already on the first page.") }
            petUnequip -> s.menu.slots.subList(10, 43).indexOfFirst { it.item.loreString.contains("Click to despawn!") }.takeIf { it != -1 }?.plus(10) ?: return null.also { modMessage("§cCouldn't find equipped pet") }
            else -> petSlots.getOrNull(petKeys.indexOfFirst { it.value == key }) ?: return null
        }
        if (s.menu.slots[idx].item.loreString.contains("Click to despawn!") && key != petUnequip) { modMessage("§cThat pet is already equipped!"); if (closeIfAlreadyEquipped) return 49 else if (petNoUnequip) return null }
        return equip(idx)
    }
}

object SlotBinds : Module(name = "Slot Binds", description = "Bind any number of slots to a hotbar slot for quick access.", key = null) {
    private val setNewSlotbind by KeybindSetting("Bind set key", InputConstants.UNKNOWN, desc = "Key to set new bindings.")
    private val lineColor by ColorSetting("Bind Color", Colors.MINECRAFT_GREEN, desc = "Color of the line drawn between slots (used in hover modes).")
    private val lineWidth by NumberSetting("Line Width", 0.5f, 0.1..2.0, 0.1, desc = "Width of the line drawn between slots.")
    private val lineDisplayMode by SelectorSetting("Line Display", LineDisplay.HOVER, desc = "When to show lines between bound slots.")
    private val currentProfile by SelectorSetting("Profile", Profile.PROFILE_1, desc = "Select which profile to use.")
    private val protectBound by BooleanSetting("Protect Bound Slots", false, desc = "Plain clicks can't move items out of bound slots.")

    enum class LineDisplay(private val label: String) { HOVER("Hover"), ON_HOVER_SHIFT("On Hover + Shift"), NONE("None"); override fun toString() = label }
    enum class Profile { PROFILE_1, PROFILE_2, PROFILE_3, PROFILE_4, PROFILE_5, PROFILE_6 }
    private val profileData by MapSetting("ProfileData", mutableMapOf<String, MutableMap<Int, Int>>())

    private var pending = -1; private var pressed = false; private var migrated: Map<Int, Int>? = null
    private var reverseOf: Map<Int, Int>? = null; private val reverse = HashMap<Int, ArrayList<Int>>(); private val takenFrom = IntArray(9) { -1 }

    private fun binds(): MutableMap<Int, Int> {
        val map = profileData.getOrPut(currentProfile.label) { mutableMapOf() }
        if (map !== migrated) {
            val flip = map.entries.filter { it.key in 36..44 && it.value !in 36..44 && it.value !in map }
            if (flip.isNotEmpty()) { flip.forEach { (h, s) -> map.remove(h); map[s] = h }; ModuleManager.saveConfigurations() }; migrated = map
        }
        return map
    }
    private fun target(slot: Int) = binds()[slot]?.takeIf { it in 36..44 } ?: -1
    private fun sources(hotbar: Int): List<Int> {
        val map = binds(); if (map !== reverseOf) { reverse.clear(); for ((s, to) in map) reverse.getOrPut(to) { ArrayList() } += s; reverseOf = map }
        return reverse[hotbar] ?: emptyList()
    }
    private fun indexOf(slot: Slot?) = slot?.index?.takeIf { it in 5..44 } ?: -1
    private fun sx(s: AbstractContainerScreen<*>, slot: Slot) = (slot.x + s.leftPos + 8).toFloat()
    private fun sy(s: AbstractContainerScreen<*>, slot: Slot) = (slot.y + s.topPos + 8).toFloat()

    init {
        on<GuiEvent.SlotClick> {
            val s = screen as? InventoryScreen ?: return@on; val shift = mc.hasShiftDown(); if (!shift && !protectBound) return@on
            val slot = s.menu.slots.getOrNull(slotIndex) ?: return@on
            val clicked = indexOf(slot).takeIf { it != -1 && (target(it) != -1 || sources(it).isNotEmpty()) } ?: return@on
            if (shift) { if (pressed && slot === s.hoveredSlot) { pressed = false; if (swap(s, clicked)) { (s as com.engineerclient.mixin.ContainerScreenAccessor).setLastQuickMoved(net.minecraft.world.item.ItemStack.EMPTY); cancel() } } } else if (!slot.item.isEmpty) cancel()
        }
        on<ScreenEvent.KeyPress> { val s = screen as? InventoryScreen ?: return@on; if (input.key == setNewSlotbind.value && bindKey(s)) cancel() }
        on<ScreenEvent.MouseClick> { val s = screen as? InventoryScreen ?: return@on; pressed = true; if (setNewSlotbind.type == InputConstants.Type.MOUSE && click.button() == setNewSlotbind.value && bindKey(s)) cancel() }
        on<GuiEvent.DrawTooltip> {
            val s = screen as? InventoryScreen ?: return@on; val slot = indexOf(s.hoveredSlot).takeIf { it != -1 } ?: return@on
            if (pending == -1) {
                if (lineDisplayMode == LineDisplay.NONE || (lineDisplayMode == LineDisplay.ON_HOVER_SHIFT && !mc.hasShiftDown())) return@on
                val a = s.hoveredSlot ?: return@on; val to = target(slot)
                if (to != -1) s.menu.slots.getOrNull(to)?.let { guiGraphics.drawLine(sx(s, a), sy(s, a), sx(s, it), sy(s, it), lineColor, lineWidth) }
                else for (end in sources(slot)) s.menu.slots.getOrNull(end)?.let { guiGraphics.drawLine(sx(s, a), sy(s, a), sx(s, it), sy(s, it), lineColor, lineWidth) }
            } else s.menu.slots.getOrNull(pending)?.let { guiGraphics.drawLine(sx(s, it), sy(s, it), mouseX.toFloat(), mouseY.toFloat(), lineColor, lineWidth) }
        }
        on<ScreenEvent.MouseRelease> { pressed = false }; on<ScreenCloseEvent> { pending = -1 }
    }

    private fun swap(s: InventoryScreen, clicked: Int): Boolean {
        val to = target(clicked); val hotbar = if (to != -1) to else clicked
        val other = if (to != -1) clicked else sources(clicked).let { f -> if (f.isEmpty()) return false; takenFrom[hotbar - 36].takeIf { it in f } ?: f.first() }
        val slot = s.menu.slots.getOrNull(other) ?: return false; if (to != -1) takenFrom[hotbar - 36] = clicked
        mc.player?.clickSlot(slot.index, hotbar % 36, ContainerInput.SWAP); return true
    }

    private fun bindKey(s: InventoryScreen): Boolean {
        val slot = indexOf(s.hoveredSlot).takeIf { it != -1 } ?: return false; val profile = currentProfile.label; val first = pending
        if (first == -1) { val removed = binds().remove(slot); reverseOf = null; if (removed == null) { pending = slot; return true }; ModuleManager.saveConfigurations(); modMessage("§cRemoved bind from slot §b$slot §cto §d$removed §7($profile)."); return true }
        when {
            first == slot -> modMessage("§cYou can't bind a slot to itself.")
            first !in 36..44 && slot !in 36..44 -> modMessage("§cOne of the slots must be in the hotbar (36–44).")
            else -> { val (from, to) = if (first in 36..44 && slot !in 36..44) slot to first else first to slot; modMessage("§aAdded bind from slot §b$from §ato §d$to §7($profile)."); binds()[from] = to; reverseOf = null; ModuleManager.saveConfigurations(); pending = -1 }
        }
        return true
    }
}
