package com.engineerclient.terminals

import com.adm.utils.hasGlint
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.StainedGlassPaneBlock
import kotlin.math.abs

private val RED_PANE = Items.STAINED_GLASS_PANE.pick(DyeColor.RED)
private val LIME_PANE = Items.STAINED_GLASS_PANE.pick(DyeColor.LIME)

class PanesHandler : TerminalHandler(TerminalTypes.PANES) {
    override fun key(item: ItemStack) = when {
        item.`is`(RED_PANE) -> 1
        item.`is`(LIME_PANE) -> 0
        else -> NONE
    }
    override fun next(key: Int, button: Int) = when (key) { 1 -> 0; 0 -> 1; else -> key }
    override fun canClickShown(slot: Int, button: Int) = shown[slot] == 1
    override fun buildSolution(out: ArrayList<Int>) { for (i in 0 until area) if (shown[i] == 1) out += i }
    override fun look(slot: Int) = if (shown.getOrNull(slot) == 1) cached(PANE) else null
}

class NumbersHandler : TerminalHandler(TerminalTypes.NUMBERS) {
    private val order = ArrayList<Int>()

    override fun key(item: ItemStack) = when {
        item.`is`(RED_PANE) -> item.count
        item.`is`(LIME_PANE) -> 0
        else -> NONE
    }
    override fun next(key: Int, button: Int) = if (key > 0) 0 else key
    override fun canClickShown(slot: Int, button: Int) = order.firstOrNull() == slot

    private val slotOf = IntArray(MAX_COUNT)
    private val clicked = BooleanArray(MAX_COUNT)

    /** Still filling, the order runs from 1 only as far as each number has arrived, red or already lime. */
    override fun buildSolution(out: ArrayList<Int>) {
        order.clear()
        val forced = orderOverride?.invoke()
        if (forced != null) {
            for (s in forced) if ((shown.getOrNull(s) ?: 0) > 0) order += s
        } else {
            slotOf.fill(-1)
            clicked.fill(false)
            for (i in 0 until area) when {
                shown[i] in 1 until MAX_COUNT -> slotOf[shown[i]] = i
                keys[i] >= 0 && items[i].count < MAX_COUNT -> clicked[items[i].count] = true
            }
            for (n in 1 until MAX_COUNT) {
                val at = slotOf[n]
                if (at >= 0) order += at else if (!ready && !clicked[n]) break
            }
        }
        out += order
    }

    override fun look(slot: Int): Look? {
        val at = order.indexOf(slot)
        if (at < 0) return null
        val kind = if (at < 4) NUMBER_1 + at else NONE
        val hidden = !Terminals.numberText || orderOverride?.invoke() != null || (Terminals.hidesTerminalNumbers() && !Terminals.showsTerminalNumber(slot, order))
        return if (hidden) cached(kind) else cached(kind, shown[slot])
    }

    companion object {
        /** /termsim inf: its own endless order instead of the panes'. */
        @JvmStatic var orderOverride: (() -> List<Int>?)? = null
        private const val MAX_COUNT = 100
    }
}

class RubixHandler(
    private val leftOnly: () -> Boolean = { Terminals.rubixMode == Terminals.RubixMode.LEFT_CLICKS_ONLY || Terminals.rubixMode == Terminals.RubixMode.LEFT_LEAST_MOVEMENT },
    private val leastMovement: () -> Boolean = { Terminals.rubixMode == Terminals.RubixMode.LEAST_MOVEMENT || Terminals.rubixMode == Terminals.RubixMode.LEFT_LEAST_MOVEMENT },
) : TerminalHandler(TerminalTypes.RUBIX) {
    private var target = -1

    override fun key(item: ItemStack): Int {
        val color = ((item.item as? BlockItem)?.block as? StainedGlassPaneBlock)?.color ?: return NONE
        return ORDER.indexOf(color)
    }

    override fun next(key: Int, button: Int) = if (key < 0) key else (key + (if (button == RIGHT) -1 else 1) + ORDER.size) % ORDER.size

    private fun clicks(from: Int, to: Int): Int {
        val forward = (to - from + ORDER.size) % ORDER.size
        return if (forward > 2 && !leftOnly()) forward - ORDER.size else forward
    }

    private val route = ArrayList<Int>()
    private var routeMask = -1L
    private var routeFrom = -1

    /** Fewest clicks; then fewest right clicks; then fewest panes touched. With left clicks only no two colors ever tie (9 panes). */
    override fun onReady() {
        val panes = (0 until area).filter { keys[it] >= 0 }
        if (panes.isEmpty()) return
        target = ORDER.indices.minWith(compareBy<Int>(
            { t -> panes.sumOf { abs(clicks(keys[it], t)) } },
            { t -> panes.sumOf { -minOf(0, clicks(keys[it], t)) } },
            { t -> panes.count { clicks(keys[it], t) != 0 } },
        ))
    }

    /**
     * Least Movement: the order to click [slots] in for the shortest mouse path, from the pane last clicked (first if it still
     * needs clicks) or, before any click, from whichever pane makes it shortest. Exact, over subsets (9 panes at most).
     */
    private fun shortestRoute(slots: List<Int>, from: Int): List<Int> {
        if (slots.size <= 1) return slots
        val nodes = if (from >= 0 && from !in slots) listOf(from) + slots else slots
        val n = nodes.size
        fun dist(a: Int, b: Int) = Math.hypot((nodes[a] % 9 - nodes[b] % 9).toDouble(), (nodes[a] / 9 - nodes[b] / 9).toDouble())
        synchronized(Tables) {
            val best = if (n <= Tables.MAX) Tables.best else Array(1 shl n) { DoubleArray(n) }
            val prev = if (n <= Tables.MAX) Tables.prev else Array(1 shl n) { IntArray(n) }
            for (mask in 0 until (1 shl n)) { best[mask].fill(Double.MAX_VALUE, 0, n); prev[mask].fill(-1, 0, n) }
            val starts = if (from >= 0) listOf(nodes.indexOf(from)) else nodes.indices.toList()
            for (i in starts) best[1 shl i][i] = 0.0
            for (mask in 1 until (1 shl n)) for (last in 0 until n) {
                val d = best[mask][last]
                if (d == Double.MAX_VALUE) continue
                for (next in 0 until n) if (mask and (1 shl next) == 0) {
                    val m = mask or (1 shl next)
                    if (d + dist(last, next) < best[m][next]) { best[m][next] = d + dist(last, next); prev[m][next] = last }
                }
            }
            val full = (1 shl n) - 1
            var last = (0 until n).minBy { best[full][it] }
            var mask = full
            val order = ArrayList<Int>()
            while (last >= 0) {
                order.add(0, nodes[last])
                val p = prev[mask][last]
                mask = mask and (1 shl last).inv()
                last = p
            }
            return order.filter { it in slots }
        }
    }

    private fun need(slot: Int) = if (target < 0 || shown[slot] < 0) 0 else clicks(shown[slot], target)

    override fun canClickShown(slot: Int, button: Int): Boolean {
        val n = need(slot)
        return if (button == RIGHT) n < 0 else n > 0
    }

    override fun buildSolution(out: ArrayList<Int>) {
        if (!leastMovement()) { route.clear(); routeMask = -1L }
        else {
            var mask = 0L
            for (i in 0 until area) if (need(i) != 0) mask = mask or (1L shl i)
            // The route only depends on which panes still need clicks and where the mouse starts.
            if (mask != routeMask || lastClicked != routeFrom) {
                routeMask = mask; routeFrom = lastClicked
                route.clear()
                route += shortestRoute((0 until area).filter { need(it) != 0 }, lastClicked)
            }
        }
        for (i in 0 until area) repeat(abs(need(i))) { out += i }
    }

    override fun release() {
        super.release()
        route.clear(); routeMask = -1L
    }

    fun orderedRoute(): List<Int> = route

    override fun look(slot: Int): Look? {
        val n = need(slot)
        if (n == 0) return null
        if (route.isNotEmpty()) {
            val kind = if (route[0] == slot) RUBIX_1 else RUBIX_2
            return if (Terminals.researchRubixSymbols && n > 0) Look(kind, "+$n") else cached(kind, n)
        }
        val kind = when (n) { 1 -> RUBIX_1; 2 -> RUBIX_2; -1 -> RUBIX_M1; -2 -> RUBIX_M2; else -> if (n > 0) RUBIX_2 else RUBIX_M2 }
        return if (Terminals.researchRubixSymbols && n > 0) Look(kind, "+$n") else cached(kind, n)
    }

    private companion object {
        val ORDER = listOf(DyeColor.RED, DyeColor.ORANGE, DyeColor.YELLOW, DyeColor.GREEN, DyeColor.BLUE)
    }

    /** Least Movement's tables, for up to 9 panes plus the pane last clicked. */
    private object Tables {
        const val MAX = 10
        val best = Array(1 shl MAX) { DoubleArray(MAX) }
        val prev = Array(1 shl MAX) { IntArray(MAX) }
    }
}

class SelectHandler(color: DyeColor) : TerminalHandler(TerminalTypes.SELECT) {
    private val prefixes = when (color) {
        DyeColor.BLACK -> setOf("black", "ink")
        DyeColor.BLUE -> setOf("blue", "lapis")
        DyeColor.BROWN -> setOf("brown", "cocoa")
        DyeColor.WHITE -> setOf("white", "bone", "wool")
        DyeColor.GREEN -> setOf("green", "cactus")
        DyeColor.RED -> setOf("red", "rose")
        DyeColor.YELLOW -> setOf("yellow", "dandelion")
        DyeColor.LIGHT_GRAY -> setOf("silver", "light gray")
        else -> setOf(color.name.lowercase().replace('_', ' '))
    }

    override val anyUpdateAnswers = true
    override fun key(item: ItemStack): Int {
        if (item.isEmpty || item.`is`(BLACK_PANE) || item.hasGlint()) return 0
        val name = item.hoverName.string.lowercase()
        return if (prefixes.any(name::startsWith)) 1 else 0
    }
    override fun next(key: Int, button: Int) = 0
    override fun canClickShown(slot: Int, button: Int) = shown[slot] == 1
    override fun buildSolution(out: ArrayList<Int>) { for (i in 0 until area) if (shown[i] == 1) out += i }
    override fun look(slot: Int) = if (shown.getOrNull(slot) == 1) cached(SELECT) else null
}

class StartsWithHandler(private val letter: String) : TerminalHandler(TerminalTypes.STARTS_WITH) {
    override val anyUpdateAnswers = true
    override fun key(item: ItemStack): Int {
        if (item.isEmpty || !item.hoverName.string.startsWith(letter, true)) return 0
        return if (!item.hasGlint() || item.item in GLINT_ANYWAY) 1 else 0
    }
    override fun next(key: Int, button: Int) = 0
    override fun canClickShown(slot: Int, button: Int) = shown[slot] == 1
    override fun buildSolution(out: ArrayList<Int>) { for (i in 0 until area) if (shown[i] == 1) out += i }
    override fun look(slot: Int) = if (shown.getOrNull(slot) == 1) cached(STARTS_WITH) else null

    private companion object {
        val GLINT_ANYWAY by lazy { BuiltInRegistries.ITEM.filter { it.components().has(DataComponents.ENCHANTMENT_GLINT_OVERRIDE) }.toSet() + Items.GOLDEN_APPLE }
    }
}

/** Melody: lanes in rows 1-3 (columns 1-5), a button at column 7 of each, the column to hit marked in rows 0 and 4. */
class MelodyHandler : TerminalHandler(TerminalTypes.MELODY) {
    var column = -1
        private set
    var pointer = -1
        private set
    var button = -1
        private set

    override fun key(item: ItemStack) = 0
    override fun canClickShown(slot: Int, button: Int) = slot == activeButton()

    private fun activeButton() = if (button >= 0) button else -1

    override fun buildSolution(out: ArrayList<Int>) {
        column = (0 until 9).firstOrNull { items[it].`is`(MAGENTA_PANE) } ?: -1
        pointer = (9 until 36).lastOrNull { items[it].`is`(LIME_PANE) } ?: -1
        button = BUTTONS.firstOrNull { items[it].`is`(LIME_CLAY) } ?: -1
        if (pointer >= 0) out += pointer
        if (column >= 0) { out += column; out += column + 36 }
        if (aligned()) out += button
        BUTTONS.indexOf(button).takeIf { it >= 0 && column >= 0 }?.let { rowColumns[it] = column % 9 }
        if (pointer >= 0) {
            if (lastPointer >= 0 && pointer / 9 == lastPointer / 9 && pointer != lastPointer) direction = if (pointer % 9 > lastPointer % 9) 1 else -1
            lastPointer = pointer
            if (pointer != prevMetronomePointer) {
                prevMetronomePointer = pointer
                if (Terminals.solverOn && Terminals.researchMelodyMetronome && column >= 0) {
                    when (stepsUntilAligned()) {
                        2 -> com.adm.utils.playSoundAtPlayer(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_HAT.value(), 0.6f * Terminals.metronomeVolume, 0.9f, loud = true)
                        1 -> com.adm.utils.playSoundAtPlayer(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_HAT.value(), 0.85f * Terminals.metronomeVolume, 1.35f, loud = true)
                        0 -> com.adm.utils.playSoundAtPlayer(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(), 0.9f * Terminals.metronomeVolume, 1.8f, loud = true)
                    }
                }
            }
        }
    }

    /** Which way the pane is going (1 right, -1 left): a staircase follows it, down to the right and back. */
    private var direction = 1
    private var lastPointer = -1
    private var prevMetronomePointer = -1

    fun stepsUntilAligned(): Int =
        if (pointer < 0 || column < 0) -1 else TermSpeedAids.melodyStepsUntilAligned(pointer % 9, direction, column % 9)

    override fun release() {
        super.release()
        prevMetronomePointer = -1
    }

    /** Each row's answer column as it was shown, for the staircase. */
    private val rowColumns = IntArray(BUTTONS.size) { -1 }

    /** The pane is lined up on row 1's first slot, or on a staircase: one slot right of the row before. */
    fun alerting(): Boolean {
        if (!aligned()) return false
        val row = BUTTONS.indexOf(button)
        val col = column % 9
        return if (row == 0) col == FIRST_SLOT else row > 0 && rowColumns[row - 1] >= 0 && col == rowColumns[row - 1] + direction
    }

    /** Row 1's pane lined up on its first slot. */
    fun firstClick() = aligned() && BUTTONS.indexOf(button) == 0 && column % 9 == FIRST_SLOT

    private fun aligned() = pointer >= 0 && column >= 0 && button >= 0 && pointer % 9 == column % 9

    override fun look(slot: Int): Look? {
        val row = slot / 9
        val col = slot % 9
        return when {
            (row == 0 || row == 4) && col == column -> cached(MELODY_COLUMN)
            slot == pointer -> cached(MELODY_POINTER)
            slot == button && aligned() -> cached(MELODY_POINTER)
            else -> null
        }
    }

    companion object {
        val BUTTONS = listOf(16, 25, 34)
        private const val FIRST_SLOT = 1
        private val MAGENTA_PANE = Items.STAINED_GLASS_PANE.pick(DyeColor.MAGENTA)
        private val LIME_CLAY = Items.DYED_TERRACOTTA.pick(DyeColor.LIME)
    }
}
