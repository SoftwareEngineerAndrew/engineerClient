package com.engineerclient.terminals.sim

import com.adm.AdmMod.mc
import com.adm.events.*
import com.adm.utils.*
import com.adm.utils.handlers.schedule
import com.engineerclient.terminals.*
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.*
import net.minecraft.world.inventory.*
import net.minecraft.world.item.*
import net.minecraft.world.item.component.ItemLore
import kotlin.random.Random

internal fun unnamed(item: Item, count: Int = 1) = ItemStack(item, count).apply { set(DataComponents.CUSTOM_NAME, Component.literal("")) }
private val chestTypes = arrayOf(MenuType.GENERIC_9x1, MenuType.GENERIC_9x2, MenuType.GENERIC_9x3, MenuType.GENERIC_9x4, MenuType.GENERIC_9x5, MenuType.GENERIC_9x6)
private fun emptyInventory() = mc.player!!.let { Inventory(it, PlayerEquipment(it)) }

open class TermSimGUI private constructor(val name: String, val size: Int, playerInv: Inventory) : ContainerScreen(
    ChestMenu(chestTypes[((size + 8) / 9 - 1).coerceIn(0, 5)], 0, playerInv, SimpleContainer(size), size / 9), playerInv, Component.literal(name)
) {
    constructor(name: String, size: Int) : this(name, size, emptyInventory())
    val blackPane = unnamed(Items.STAINED_GLASS_PANE.black())
    protected val guiInventorySlots: List<Slot> get() = menu.slots.subList(0, size)
    protected var ping = 0L

    open fun create() = setSlots { blackPane }
    fun open(terminalPing: Long = 0L) { mc.setScreenAndShow(this); create(); ping = terminalPing }
    open fun slotClick(slot: Slot, button: Int) = playTermSimSound()
    fun TerminalHandler.onComplete() { ScreenCloseEvent.postAndCatch(); TerminalEvent.Solve(this).postAndCatch(); StartGUI.open(ping) }

    override fun slotClicked(slot: Slot, i: Int, j: Int, clickType: ContainerInput) {
        if (GuiEvent.SlotClick(this, i, j).postAndCatch()) return
        @Suppress("SENSELESS_COMPARISON") if (slot != null) answerLater(slot, j)
    }

    fun clickIndex(index: Int, button: Int) { if (index in 0 until size) answerLater(menu.slots[index], button) }

    private fun answerLater(slot: Slot, button: Int) {
        if (mc.gui.screen() is StartGUI) return slotClick(slot, button)
        if (slot.container !== menu.container || slot.item.`is`(blackPane.item)) return
        if (ping <= 0L) return slotClick(slot, button)
        schedule((ping / 50).toInt()) { if (mc.gui.screen() === this) slotClick(slot, button) }
    }

    protected fun setSlots(block: (Slot) -> ItemStack) { for (i in 0 until size) menu.slots[i].setSlot(block(menu.slots[i])) }
    protected fun Slot.setSlot(stack: ItemStack) { menu.setItem(index, menu.incrementStateId(), stack) }
    protected fun playTermSimSound() { if (!TermSounds.silencesClicks) playSoundAtPlayer(SoundEvents.EXPERIENCE_ORB_PICKUP, 1f, 1f) }
}

class StartGUI private constructor() : TermSimGUI("Terminal Simulator", 27) {
    private val resetButton = named(Items.DYE.black(), "§cReset PBs!")
    private val randomButton = named(Items.DYE.white(), "§7Random")
    private var confirming = false
    private fun named(item: Item, name: String) = ItemStack(item).apply { set(DataComponents.CUSTOM_NAME, Component.literal(name)) }
    private fun menuIcon(at: Int) = named(menuIcons[at], menuColors[at] + menuTypes[at].termName).apply { set(DataComponents.LORE, ItemLore(getTermPB(menuTypes[at]))) }

    override fun create() = setSlots {
        when (val i = it.index) { 4 -> resetButton; 13 -> randomButton; else -> menuSlots.indexOf(i).let { at -> if (at < 0) blackPane else menuIcon(at) } }
    }

    override fun slotClick(slot: Slot, button: Int) = when (val i = slot.index) {
        4 -> resetClicked()
        13 -> TermSimulator.openRandomTerminal(ping)
        else -> { menuSlots.indexOf(i).takeIf { it >= 0 }?.let { menuTypes[it].simulator().open(ping) }; Unit }
    }

    private fun resetClicked() {
        if (!confirming) {
            modMessage("§cAre you sure you want to reset your PBs? Click again to confirm."); confirming = true
            schedule(60) { if (confirming) { modMessage("§aPBs reset cancelled."); confirming = false } }
            return
        }
        Terminals.termSimPBs.reset(); create(); modMessage("§aPBs reset!"); confirming = false
    }

    companion object {
        private val menuSlots = intArrayOf(10, 11, 12, 14, 15, 16)
        private val menuTypes = arrayOf(TerminalTypes.PANES, TerminalTypes.RUBIX, TerminalTypes.NUMBERS, TerminalTypes.STARTS_WITH, TerminalTypes.SELECT, TerminalTypes.MELODY)
        private val menuIcons: Array<Item> = Items.DYE.let { arrayOf(it.lime(), it.red(), it.cyan(), it.pink(), it.brown(), it.purple()) }
        private val menuColors = arrayOf("§a", "§6", "§3", "§5", "§b", "§d")
        fun open(ping: Long) = StartGUI().open(ping)
        fun getTermPB(type: TerminalTypes) = listOf(Component.literal(Terminals.termSimPBs.get(type.name)?.let { "§7Personal Best: §d${it.toFixed()}s" } ?: "§7No PB set!"))
    }
}

class PanesSim : TermSimGUI(TerminalTypes.PANES.termName, TerminalTypes.PANES.windowSize) {
    private val off = Items.STAINED_GLASS_PANE.red(); private val on = Items.STAINED_GLASS_PANE.lime()
    override fun create() { val worst = Terminals.simWorstRng; setSlots { if (it.index / 9 !in 1..3 || it.index % 9 !in 2..6) blackPane else unnamed(if (!worst && Math.random() > 0.75) on else off) } }
    override fun slotClick(slot: Slot, button: Int) {
        slot.setSlot(unnamed(if (slot.item.`is`(off)) on else off))
        if (guiInventorySlots.none { it.item.`is`(off) }) TerminalUtils.lastTermOpened?.onComplete()
        super.slotClick(slot, button)
    }
}

class NumbersSim : TermSimGUI(TerminalTypes.NUMBERS.termName, TerminalTypes.NUMBERS.windowSize) {
    private val waiting = Items.STAINED_GLASS_PANE.red(); private val done = Items.STAINED_GLASS_PANE.lime(); private var next = 1
    override fun create() {
        val nums = (if (Terminals.simWorstRng) worstOrder().asList() else (1..10).shuffled()).iterator(); next = 1
        setSlots { if (it.index / 9 !in 1..2 || it.index % 9 !in 2..6) blackPane else nums.next().let { n -> ItemStack(waiting, n).apply { set(DataComponents.CUSTOM_NAME, Component.literal("§a$n")) } } }
    }
    override fun slotClick(slot: Slot, button: Int) {
        val s = slot.item; if (!s.`is`(waiting) || s.count != next) return
        slot.setSlot(unnamed(done, s.count))
        if (++next > 10) TerminalUtils.lastTermOpened?.onComplete()
        super.slotClick(slot, button)
    }
    companion object {
        internal fun worstOrder(flipX: Boolean = Random.nextBoolean(), flipY: Boolean = Random.nextBoolean()): IntArray {
            val base = intArrayOf(1, 5, 9, 8, 4, 3, 7, 10, 6, 2)
            return IntArray(10) { i -> base[(if (flipY) 1 - i / 5 else i / 5) * 5 + (if (flipX) 4 - i % 5 else i % 5)] }
        }
    }
}

class RubixSim : TermSimGUI(TerminalTypes.RUBIX.termName, TerminalTypes.RUBIX.windowSize) {
    private val cycle: Array<Item> = Items.STAINED_GLASS_PANE.let { arrayOf(it.orange(), it.yellow(), it.green(), it.blue(), it.red()) }
    private val grid = intArrayOf(12, 13, 14, 21, 22, 23, 30, 31, 32)
    override fun create() {
        val idx = if (Terminals.simWorstRng) worstColorIndices() else IntArray(grid.size) { Random.nextInt(cycle.size) }
        val bySlot = HashMap<Int, Int>(grid.size).apply { for (i in grid.indices) put(grid[i], idx[i]) }
        setSlots { bySlot[it.index]?.let { c -> unnamed(cycle[c]) } ?: blackPane }
    }
    override fun slotClick(slot: Slot, button: Int) {
        val at = cycle.indexOfFirst { slot.item.`is`(it) }; if (at < 0) return
        slot.setSlot(unnamed(cycle[(at + (if (button == 1) cycle.size - 1 else 1)) % cycle.size]))
        val first = menu.slots[grid[0]].item.item
        if (grid.all { menu.slots[it].item.item === first }) TerminalUtils.lastTermOpened?.onComplete()
        super.slotClick(slot, button)
    }
    companion object {
        internal fun worstColorIndices(rng: Random = Random): IntArray {
            val offset = rng.nextInt(5); val list = ArrayList<Int>(9)
            for (c in 0 until 5) repeat(if (c == 4) 1 else 2) { list += (c + offset) % 5 }
            list.shuffle(rng); return list.toIntArray()
        }
    }
}

class SelectAllSim(private val color: DyeColor = DyeColor.entries.random()) : TermSimGUI("Select all the ${color.name.replace("LIGHT_GRAY", "SILVER").replace('_', ' ')} items!", TerminalTypes.SELECT.windowSize) {
    private val wanted = itemsOf(color)
    override fun create() {
        val sure = cells.random(); val worstSlots = if (Terminals.simWorstRng) worstSelectSlots() else null
        setSlots {
            when {
                it.index !in cells -> blackPane
                worstSlots != null -> ItemStack((if (it.index in worstSlots) wanted else itemsOf(otherColor())).random())
                it.index == sure || Math.random() > 0.75 -> ItemStack(wanted.random())
                else -> ItemStack(itemsOf(otherColor()).random())
            }
        }
    }
    private fun otherColor() = Random.nextInt(DyeColor.entries.size - 1).let { DyeColor.entries[if (it >= color.ordinal) it + 1 else it] }
    override fun slotClick(slot: Slot, button: Int) {
        val stack = slot.item
        if (stack.item !in wanted) return modMessage("§cThat item is not: ${color.name}!")
        if (stack.hasGlint()) return modMessage("§cAlready selected!")
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true); slot.setSlot(stack)
        if (guiInventorySlots.none { !it.item.hasGlint() && it.item.item in wanted }) TerminalUtils.lastTermOpened?.onComplete()
        super.slotClick(slot, button)
    }
    companion object {
        val cells = (1..4).flatMap { row -> (1..7).map { row * 9 + it } }.toSet()
        internal fun worstSelectSlots(): Set<Int> = setOf(10, 43, 16, 37, 19, 34)
        val byColor: Map<DyeColor, List<Item>> by lazy {
            DyeColor.entries.associateWith { c ->
                val dye = when (c) { DyeColor.WHITE -> Items.BONE_MEAL; DyeColor.BLUE -> Items.LAPIS_LAZULI; DyeColor.BLACK -> Items.INK_SAC; DyeColor.BROWN -> Items.COCOA_BEANS; else -> Items.DYE.pick(c) }
                listOf(Items.STAINED_GLASS.pick(c), Items.WOOL.pick(c), Items.CONCRETE.pick(c), dye)
            }
        }
        fun itemsOf(c: DyeColor) = byColor.getValue(c)
    }
}

class StartsWithSim(private val letter: String = letters.random()) : TermSimGUI("What starts with: '$letter'?", TerminalTypes.STARTS_WITH.windowSize) {
    private val pickedGlinting = HashSet<Int>()
    override fun create() {
        pickedGlinting.clear(); val (matching, other) = pools(letter[0]); val worstSlots = if (Terminals.simWorstRng) worstStartsSlots() else null
        setSlots { i ->
            when {
                i.index / 9 !in 1..3 || i.index % 9 !in 1..7 -> blackPane
                worstSlots != null -> stackOf(if (i.index in worstSlots) matching else other)
                i.index == (10..16).random() || Math.random() > .7f -> stackOf(matching)
                else -> stackOf(other)
            }
        }
    }
    private fun stackOf(pool: List<Item>) = pool.randomOrNull()?.let(::ItemStack) ?: ItemStack.EMPTY
    private fun matches(stack: ItemStack) = stack.hoverName.string.startsWith(letter, true)
    private fun picked(slot: Slot) = (slot.item.hasGlint() && slot.item.item !in alwaysGlint) || slot.index in pickedGlinting
    override fun slotClick(slot: Slot, button: Int) {
        val stack = slot.item
        if (!matches(stack)) return modMessage("§cThat item does not start with: '$letter'!")
        if (picked(slot)) return modMessage("§cAlready selected!")
        if (stack.item in alwaysGlint) pickedGlinting += slot.index
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true); slot.setSlot(stack)
        if (guiInventorySlots.all { !matches(it.item) || picked(it) }) TerminalUtils.lastTermOpened?.onComplete()
        super.slotClick(slot, button)
    }
    companion object {
        val letters = listOf("A", "B", "C", "G", "D", "M", "N", "R", "S", "T", "W")
        internal fun worstStartsSlots(): Set<Int> = setOf(10, 12, 14, 16, 20, 22, 24, 28, 30, 32, 34, 19)
        val alwaysGlint: Set<Item> by lazy { BuiltInRegistries.ITEM.filterTo(HashSet()) { it.components().has(DataComponents.ENCHANTMENT_GLINT_OVERRIDE) }.apply { add(Items.GOLDEN_APPLE) } }
        private val pools = HashMap<Char, Pair<List<Item>, List<Item>>>()
        private var poolsLanguage: Language? = null
        fun pools(letter: Char): Pair<List<Item>, List<Item>> {
            val language = Language.getInstance(); if (language !== poolsLanguage) { pools.clear(); poolsLanguage = language }
            return pools.getOrPut(letter.uppercaseChar()) {
                val m = ArrayList<Item>(); val o = ArrayList<Item>()
                for (item in BuiltInRegistries.ITEM) if (item !== Items.AIR && !BuiltInRegistries.ITEM.getKey(item).path.contains("pane")) {
                    if (ItemStack(item).hoverName.string.startsWith(letter, true)) m += item else o += item
                }
                m to o
            }
        }
    }
}

class MelodySim : TermSimGUI(TerminalTypes.MELODY.termName, TerminalTypes.MELODY.windowSize) {
    private val marker = unnamed(Items.STAINED_GLASS_PANE.magenta()); private val pointer = unnamed(Items.STAINED_GLASS_PANE.lime())
    private val activeLane = unnamed(Items.STAINED_GLASS_PANE.red()); private val idleLane = unnamed(Items.STAINED_GLASS_PANE.white())
    private val activeButton = unnamed(Items.DYED_TERRACOTTA.lime()); private val idleButton = unnamed(Items.DYED_TERRACOTTA.red())
    private var target = 1; private var lane = 1; private var at = 1; private var heading = 1; private var ticks = 0
    private fun newTarget() = if (Terminals.simWorstRng) worstTarget(at, heading) else Random.nextInt(1, 6)
    override fun create() { at = 1; heading = 1; target = newTarget(); lane = 1; setSlots { look(it.index) } }
    override fun containerTick() {
        super.containerTick(); if (ticks++ % TICKS_PER_STEP != 0) return
        at += heading; if (at == 1 || at == 5) heading = -heading; redraw(lane)
    }
    override fun slotClick(slot: Slot, button: Int) {
        val i = slot.index; if (i % 9 != BUTTON_COLUMN || i / 9 != lane || at != target) return
        target = newTarget(); lane++; redraw(0); redraw(LANES + 1); redraw(lane - 1)
        if (lane <= LANES) redraw(lane) else TerminalUtils.lastTermOpened?.onComplete()
        super.slotClick(slot, button)
    }
    private fun redraw(row: Int) { for (i in row * 9 until row * 9 + 9) menu.slots[i].setSlot(look(i)) }
    private fun look(i: Int): ItemStack {
        val row = i / 9; val col = i % 9
        return when {
            row == 0 || row == LANES + 1 -> if (col == target) marker else blackPane
            row !in 1..LANES -> blackPane
            col == BUTTON_COLUMN -> if (row == lane) activeButton else idleButton
            col !in 1..5 -> blackPane
            row != lane -> idleLane
            col == at -> pointer
            else -> activeLane
        }
    }
    companion object {
        const val BUTTON_COLUMN = 7; const val LANES = 3; const val TICKS_PER_STEP = 10
        internal fun worstTarget(at: Int, heading: Int): Int {
            var bestCol = if (at == 1) 5 else 1; var bestSteps = -1
            for (col in 1..5) if (col != at) {
                var p = at; var d = heading; var steps = 0
                while (p != col && steps < 16) { p += d; if (p == 1 || p == 5) d = -d; steps++ }
                if (steps > bestSteps) { bestSteps = steps; bestCol = col }
            }
            return bestCol
        }
    }
}
