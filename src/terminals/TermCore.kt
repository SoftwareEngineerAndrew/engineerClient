package com.engineerclient.terminals

import com.adm.events.*
import com.adm.events.core.*
import com.adm.utils.hasGlint
import com.adm.utils.playSoundAtPlayer
import com.engineerclient.EngineerClient.mc
import com.engineerclient.adr.ADR
import com.engineerclient.terminals.sim.*
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.HashedStack
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.StainedGlassPaneBlock
import kotlin.math.abs
import kotlin.math.hypot

enum class TerminalTypes(val termName: String, val regex: Regex, val windowSize: Int, val layout: IntArray, val loadsEarly: Boolean = true) {
    PANES("Correct all the panes!", Regex("^Correct all the panes!$"), 45, intArrayOf(1, 2, 3, 5)),
    RUBIX("Change all to same color!", Regex("^Change all to same color!$"), 45, intArrayOf(1, 3, 3, 3), false),
    NUMBERS("Click in order!", Regex("^Click in order!$"), 36, intArrayOf(1, 2, 2, 5)),
    STARTS_WITH("What starts with: \"*\"?", Regex("^What starts with: '(\\w)'\\?$"), 45, intArrayOf(1, 1, 3, 7)),
    SELECT("Select all the \"*\" items!", Regex("^Select all the ([\\w ]+) items!$"), 54, intArrayOf(1, 1, 4, 7)),
    MELODY("Click the button on time!", Regex("^Click the button on time!$"), 54, intArrayOf(0, 1, 5, 7));

    fun simulator(): TermSimGUI = when (this) {
        PANES -> PanesSim(); RUBIX -> RubixSim(); NUMBERS -> NumbersSim()
        STARTS_WITH -> StartsWithSim(); SELECT -> SelectAllSim(); MELODY -> MelodySim()
    }

    companion object {
        fun handlerFor(title: String): TerminalHandler? {
            val type = entries.firstOrNull { it.regex.matches(title) } ?: return null
            return when (type) {
                PANES -> PanesHandler(); RUBIX -> RubixHandler(); NUMBERS -> NumbersHandler(); MELODY -> MelodyHandler()
                STARTS_WITH -> StartsWithHandler(type.regex.find(title)?.groupValues?.get(1) ?: return null)
                SELECT -> {
                    val name = type.regex.find(title)?.groupValues?.get(1)?.replace("SILVER", "LIGHT GRAY", true) ?: return null
                    SelectHandler(DyeColor.entries.firstOrNull { it.name.replace('_', ' ').equals(name, true) } ?: return null)
                }
            }
        }
    }
}

abstract class TerminalEvent(val terminal: TerminalHandler) : Event {
    class Open(terminal: TerminalHandler) : TerminalEvent(terminal)
    class Close(terminal: TerminalHandler) : TerminalEvent(terminal)
    class Solve(terminal: TerminalHandler) : TerminalEvent(terminal)
    class Click(terminal: TerminalHandler, val slotIndex: Int, val button: Int, val solution: List<Int>) : TerminalEvent(terminal)
}

class ContainerContentsEvent(val menu: AbstractContainerMenu) : Event

object TerminalUtils {
    @JvmStatic var currentTerm: TerminalHandler? = null; private set
    var lastTermOpened: TerminalHandler? = null; private set
    private fun screenMenu() = (mc.gui.screen() as? AbstractContainerScreen<*>)?.menu

    fun install() = listen {
        on<ScreenEvent.Open>(EventPriority.HIGHEST) {
            val handler = TerminalTypes.handlerFor(screen.title.string) ?: return@on
            currentTerm?.let { TerminalEvent.Close(it).postAndCatch(); it.release() }
            currentTerm = handler; lastTermOpened = handler; TerminalEvent.Open(handler).postAndCatch()
        }
        on<ScreenCloseEvent> { val term = currentTerm ?: return@on; currentTerm = null; TerminalEvent.Close(term).postAndCatch(); term.release() }
        on<SetSlotEvent> { currentTerm?.let { if (menu === screenMenu()) it.update(slots, slotIndex) } }
        on<ContainerContentsEvent> { currentTerm?.let { if (menu === screenMenu()) it.update(menu.slots, -1) } }
        on<TickEvent.End> { currentTerm?.tick() }
        on<TickEvent.Server> { currentTerm?.let { it.ticksOpened++ } }
        on<P3Progress.Done> {
            if (task.kind == P3Progress.Kind.Terminal && task.activated && task.name == mc.player?.name?.string) lastTermOpened?.let { TerminalEvent.Solve(it).postAndCatch() }
        }
        onSend<ServerboundContainerClickPacket>(EventPriority.LOW) {
            val sim = mc.gui.screen() as? TermSimGUI ?: return@onSend
            if (containerInput != ContainerInput.PICKUP_ALL) sim.clickIndex(slotNum.toInt(), buttonNum.toInt())
            it.cancel()
        }
        onReceive<ClientboundContainerSetSlotPacket>(EventPriority.HIGH) {
            val sim = mc.gui.screen() as? TermSimGUI ?: return@onReceive
            if (slot in 0 until sim.size) { mc.player?.inventoryMenu?.setItem(slot, stateId, item); it.cancel() }
        }
    }
}

abstract class TerminalHandler(val type: TerminalTypes) {
    val timeOpened = System.currentTimeMillis()
    @Volatile var ticksOpened = 0
    val solution = ArrayList<Int>()
    val clickedSlots = ArrayList<Pair<Int, Int>>()
    var lastClickTime = 0L
    var ready = false; private set
    val area = type.windowSize - 9
    protected val items: Array<ItemStack> = Array(area) { ItemStack.EMPTY }
    protected val keys = IntArray(area) { NONE }
    protected val shown = IntArray(area) { NONE }
    protected val done = BooleanArray(area)

    private class Pending(val slot: Int, val button: Int, val at: Int, val seq: Int) { var passed = -1 }
    private val pending = ArrayList<Pending>()
    private var seq = 0
    var lastClicked = -1; protected set
    val route = ArrayList<Int>(); private var routeMask = -1L; private var routeFrom = -1; protected open val routed = true
    private val received = BooleanArray(area)
    val early get() = !ready && type.loadsEarly

    protected abstract fun key(item: ItemStack): Int
    protected open fun next(key: Int, button: Int): Int = NONE
    protected open val anyUpdateAnswers = false
    protected open val defaultLook = NONE
    protected open fun canClickShown(slot: Int, button: Int) = shown[slot] == 1
    protected open fun buildSolution(out: ArrayList<Int>) { for (i in 0 until area) if (shown[i] == 1) out += i }
    protected open fun onReady() {}
    open fun look(slot: Int): Look? = if (shown.getOrNull(slot) == 1 && defaultLook != NONE) cached(defaultLook) else null

    fun update(slots: List<Slot>, only: Int) {
        if (slots.size < area || only >= area) return
        val range = if (only >= 0) only..only else 0 until area
        val before = pending.size; var answeredSeq = -1
        for (i in range) {
            if (i !in 0 until area) continue
            val item = slots[i].item; val k = key(item)
            val changed = k != keys[i] || !ItemStack.matches(item, items[i])
            if (changed || only >= 0) answeredSeq = maxOf(answeredSeq, answer(i, keys[i], k, only >= 0 || changed))
            items[i] = item; keys[i] = k
        }
        for (p in pending) if (p.seq < answeredSeq && p.passed < 0) p.passed = ticksOpened
        if (!ready) {
            if (only < 0) received.fill(true) else received[only] = true
            if (layoutReceived()) { ready = true; onReady() }
        }
        if (pending.size != before || ready || early) recompute()
    }

    private fun answer(i: Int, oldKey: Int, newKey: Int, updated: Boolean): Int {
        if (pending.isEmpty()) return -1
        val mine = pending.filter { it.slot == i }.ifEmpty { return -1 }
        if (anyUpdateAnswers) {
            if (!updated) return -1
            val p = mine.first(); pending.remove(p); done[i] = true; return p.seq
        }
        var k = oldKey
        for ((j, p) in mine.withIndex()) {
            k = next(k, p.button); if (k != newKey) continue
            for (n in 0..j) pending.remove(mine[n]); return p.seq
        }
        if (newKey != oldKey) pending.removeAll(mine)
        return -1
    }

    private fun layoutReceived(): Boolean {
        val l = type.layout
        for (r in l[0] until l[0] + l[2]) for (c in l[1] until l[1] + l[3]) if (!received[r * 9 + c]) return false
        return true
    }

    fun tick() { val now = ticksOpened; if (pending.removeAll { now - it.at > UNANSWERED_TICKS || (it.passed >= 0 && now - it.passed > PASSED_TICKS) }) recompute() }

    protected fun recompute() {
        for (i in 0 until area) shown[i] = if (done[i]) NONE else keys[i]
        for (p in pending) shown[p.slot] = next(shown[p.slot], p.button)
        solution.clear(); if (ready || early) buildSolution(solution)
        if (routed) updateRoute()
        clickedSlots.clear(); for (p in pending) clickedSlots.add(p.slot to containerButton(p.button))
    }

    private fun updateRoute() {
        var mask = 0L; for (s in solution) mask = mask or (1L shl s)
        if (mask == routeMask && lastClicked == routeFrom) return
        val head = route.firstOrNull() ?: -1
        val followed = head >= 0 && lastClicked == head && (mask == routeMask || mask == routeMask and (1L shl head).inv())
        if (followed) { if (mask != routeMask) route.removeAt(0) }
        else { route.clear(); route += ClickRoute.plan(solution, lastClicked) }
        routeMask = mask; routeFrom = lastClicked
    }

    open fun release() { route.clear(); routeMask = -1L; routeFrom = -1; pending.clear(); clickedSlots.clear(); solution.clear(); items.fill(ItemStack.EMPTY) }
    fun canClick(slot: Int, button: Int) = slot in 0 until area && (ready || (early && received[slot])) && canClickShown(slot, button)

    fun click(slot: Int, button: Int): Boolean {
        if (!canClick(slot, button)) return false
        if (mc.gui.screen() !is TermSimGUI && ClickLimit.blocks()) return false
        val sent = containerButton(button); predict(slot, button)
        TerminalEvent.Click(this, slot, sent, solution).postAndCatch(); send(slot, sent); return true
    }

    internal fun predict(slot: Int, button: Int) {
        lastClicked = slot; if (type != TerminalTypes.MELODY) pending += Pending(slot, button, ticksOpened, seq++)
        lastClickTime = System.currentTimeMillis(); recompute()
    }

    private fun containerButton(button: Int) = if (type == TerminalTypes.RUBIX && button == RIGHT) RIGHT else MIDDLE

    private fun send(slot: Int, button: Int) {
        val screen = mc.gui.screen()
        if (screen is TermSimGUI) return screen.clickIndex(slot, button)
        val menu = mc.player?.containerMenu ?: return; val conn = mc.connection ?: return
        val input = if (button == MIDDLE) ContainerInput.CLONE else ContainerInput.PICKUP
        ADR.onSlotClick(slot, button, input.name)
        val changed = Int2ObjectOpenHashMap<HashedStack>(); var carried = HashedStack.EMPTY
        if (input == ContainerInput.PICKUP && button == RIGHT && menu.carried.isEmpty) {
            val stack = menu.slots.getOrNull(slot)?.item
            if (stack != null && !stack.isEmpty) {
                val take = (stack.count + 1) / 2; val rem = stack.count - take; val gen = conn.decoratedHashOpsGenenerator()
                changed.put(slot, if (rem <= 0) HashedStack.EMPTY else HashedStack.create(stack.copyWithCount(rem), gen))
                carried = HashedStack.create(stack.copyWithCount(take), gen)
            }
        }
        conn.send(ServerboundContainerClickPacket(menu.containerId, menu.stateId, slot.toShort(), button.toByte(), input, changed, carried))
    }

    class Look(val kind: Int, val text: String? = null)

    companion object {
        const val LEFT = 0; const val RIGHT = 1; const val MIDDLE = 2; const val NONE = -1
        private const val UNANSWERED_TICKS = 40; private const val PASSED_TICKS = 1
        val BLACK_PANE = Items.STAINED_GLASS_PANE.pick(DyeColor.BLACK)
        const val PANE = 0; const val SELECT = 1; const val STARTS_WITH = 2
        const val RUBIX_1 = 3; const val RUBIX_2 = 4; const val RUBIX_M1 = 5; const val RUBIX_M2 = 6
        const val NUMBER_1 = 7; const val NUMBER_2 = 8; const val NUMBER_3 = 9; const val NUMBER_4 = 10
        const val MELODY_COLUMN = 11; const val MELODY_POINTER = 12; const val MELODY_LANE = 13
        private const val KINDS = MELODY_LANE + 2; private const val NUMBER_OFFSET = 8; private const val NUMBERS = 80
        private val plain = Array(KINDS) { Look(it - 1) }
        private val numbered = arrayOfNulls<Look>(KINDS * NUMBERS)
        fun cached(kind: Int): Look = plain[kind + 1]
        fun cached(kind: Int, n: Int): Look {
            val i = (kind + 1) * NUMBERS + n + NUMBER_OFFSET
            if (kind + 1 !in 0 until KINDS || n + NUMBER_OFFSET !in 0 until NUMBERS) return Look(kind, n.toString())
            return numbered[i] ?: Look(kind, n.toString()).also { numbered[i] = it }
        }
    }
}

private val RED_PANE = Items.STAINED_GLASS_PANE.pick(DyeColor.RED)
private val LIME_PANE = Items.STAINED_GLASS_PANE.pick(DyeColor.LIME)

class PanesHandler : TerminalHandler(TerminalTypes.PANES) {
    override val defaultLook = PANE
    override fun key(item: ItemStack) = when { item.`is`(RED_PANE) -> 1; item.`is`(LIME_PANE) -> 0; else -> NONE }
    override fun next(key: Int, button: Int) = when (key) { 1 -> 0; 0 -> 1; else -> key }
}

class NumbersHandler : TerminalHandler(TerminalTypes.NUMBERS) {
    override val routed = false
    private val order = ArrayList<Int>(); private val slotOf = IntArray(MAX_COUNT); private val clicked = BooleanArray(MAX_COUNT)
    override fun key(item: ItemStack) = when { item.`is`(RED_PANE) -> item.count; item.`is`(LIME_PANE) -> 0; else -> NONE }
    override fun next(key: Int, button: Int) = if (key > 0) 0 else key
    override fun canClickShown(slot: Int, button: Int) = order.firstOrNull() == slot

    override fun buildSolution(out: ArrayList<Int>) {
        order.clear()
        val forced = orderOverride?.invoke()
        if (forced != null) { for (s in forced) if ((shown.getOrNull(s) ?: 0) > 0) order += s }
        else {
            slotOf.fill(-1); clicked.fill(false)
            for (i in 0 until area) when { shown[i] in 1 until MAX_COUNT -> slotOf[shown[i]] = i; keys[i] >= 0 && items[i].count < MAX_COUNT -> clicked[items[i].count] = true }
            for (n in 1 until MAX_COUNT) { val at = slotOf[n]; if (at >= 0) order += at else if (!ready && !clicked[n]) break }
        }
        out += order
    }

    override fun look(slot: Int): Look? {
        val at = order.indexOf(slot).takeIf { it >= 0 } ?: return null
        val kind = if (at < 4) NUMBER_1 + at else NONE
        val hidden = !Terminals.numberText || orderOverride?.invoke() != null || (Terminals.hidesTerminalNumbers() && !Terminals.showsTerminalNumber(slot, order))
        return if (hidden) cached(kind) else cached(kind, shown[slot])
    }

    companion object { @JvmStatic var orderOverride: (() -> List<Int>?)? = null; private const val MAX_COUNT = 100 }
}

class RubixHandler(
    private val leftOnly: () -> Boolean = { Terminals.rubixMode == Terminals.RubixMode.LEFT_CLICKS_ONLY || Terminals.rubixMode == Terminals.RubixMode.LEFT_LEAST_MOVEMENT },
    private val leastMovement: () -> Boolean = { Terminals.rubixMode == Terminals.RubixMode.LEAST_MOVEMENT || Terminals.rubixMode == Terminals.RubixMode.LEFT_LEAST_MOVEMENT },
) : TerminalHandler(TerminalTypes.RUBIX) {
    private var target = -1
    override fun key(item: ItemStack) = ((item.item as? BlockItem)?.block as? StainedGlassPaneBlock)?.color?.let { ORDER.indexOf(it) } ?: NONE
    override fun next(key: Int, button: Int) = if (key < 0) key else (key + (if (button == RIGHT) -1 else 1) + ORDER.size) % ORDER.size
    private fun clicks(from: Int, to: Int) = ((to - from + ORDER.size) % ORDER.size).let { if (it > 2 && !leftOnly()) it - ORDER.size else it }

    override fun onReady() {
        val panes = (0 until area).filter { keys[it] >= 0 }.ifEmpty { return }
        target = ORDER.indices.minWith(compareBy<Int>({ t -> panes.sumOf { abs(clicks(keys[it], t)) } }, { t -> panes.sumOf { -minOf(0, clicks(keys[it], t)) } }, { t -> panes.count { clicks(keys[it], t) != 0 } }))
    }

    private fun need(slot: Int) = if (target < 0 || shown[slot] < 0) 0 else clicks(shown[slot], target)
    override fun canClickShown(slot: Int, button: Int) = need(slot).let { if (button == RIGHT) it < 0 else it > 0 }
    override fun buildSolution(out: ArrayList<Int>) { for (i in 0 until area) repeat(abs(need(i))) { out += i } }

    override fun look(slot: Int): Look? {
        val n = need(slot).takeIf { it != 0 } ?: return null
        if (leastMovement() && route.isNotEmpty()) return cached(if (route[0] == slot) RUBIX_1 else RUBIX_2, n)
        return cached(when (n) { 1 -> RUBIX_1; 2 -> RUBIX_2; -1 -> RUBIX_M1; -2 -> RUBIX_M2; else -> if (n > 0) RUBIX_2 else RUBIX_M2 }, n)
    }

    private companion object { val ORDER = listOf(DyeColor.RED, DyeColor.ORANGE, DyeColor.YELLOW, DyeColor.GREEN, DyeColor.BLUE) }
}

class SelectHandler(color: DyeColor) : TerminalHandler(TerminalTypes.SELECT) {
    private val prefixes = when (color) {
        DyeColor.BLACK -> setOf("black", "ink"); DyeColor.BLUE -> setOf("blue", "lapis"); DyeColor.BROWN -> setOf("brown", "cocoa")
        DyeColor.WHITE -> setOf("white", "bone", "wool"); DyeColor.GREEN -> setOf("green", "cactus"); DyeColor.RED -> setOf("red", "rose")
        DyeColor.YELLOW -> setOf("yellow", "dandelion"); DyeColor.LIGHT_GRAY -> setOf("silver", "light gray")
        else -> setOf(color.name.lowercase().replace('_', ' '))
    }
    override val anyUpdateAnswers = true
    override val defaultLook = SELECT
    override fun key(item: ItemStack) = if (item.isEmpty || item.`is`(BLACK_PANE) || item.hasGlint()) 0 else item.hoverName.string.lowercase().let { n -> if (prefixes.any(n::startsWith)) 1 else 0 }
}

class StartsWithHandler(private val letter: String) : TerminalHandler(TerminalTypes.STARTS_WITH) {
    override val anyUpdateAnswers = true
    override val defaultLook = STARTS_WITH
    override fun key(item: ItemStack) = if (!item.isEmpty && item.hoverName.string.startsWith(letter, true) && (!item.hasGlint() || item.item in GLINT_ANYWAY)) 1 else 0
    private companion object { val GLINT_ANYWAY by lazy { BuiltInRegistries.ITEM.filter { it.components().has(DataComponents.ENCHANTMENT_GLINT_OVERRIDE) }.toSet() + Items.GOLDEN_APPLE } }
}

class MelodyHandler : TerminalHandler(TerminalTypes.MELODY) {
    override val routed = false
    var column = -1; private set; var pointer = -1; private set; var button = -1; private set
    private var direction = 1; private var lastPointer = -1; private var prevMetronomePointer = -1
    private val rowColumns = IntArray(BUTTONS.size) { -1 }

    override fun key(item: ItemStack) = 0
    override fun canClickShown(slot: Int, button: Int) = slot == this.button && this.button >= 0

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
                if (Terminals.solverOn && Terminals.researchMelodyMetronome && column >= 0) when (stepsUntilAligned()) {
                    2 -> playSoundAtPlayer(SoundEvents.NOTE_BLOCK_HAT.value(), 0.6f * Terminals.metronomeVolume, 0.9f, loud = true)
                    1 -> playSoundAtPlayer(SoundEvents.NOTE_BLOCK_HAT.value(), 0.85f * Terminals.metronomeVolume, 1.35f, loud = true)
                    0 -> playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 0.9f * Terminals.metronomeVolume, 1.8f, loud = true)
                }
            }
        }
    }

    fun stepsUntilAligned() = if (pointer < 0 || column < 0) -1 else TermSpeedAids.melodyStepsUntilAligned(pointer % 9, direction, column % 9)
    override fun release() { super.release(); prevMetronomePointer = -1 }

    fun alerting(): Boolean {
        if (!aligned()) return false
        val row = BUTTONS.indexOf(button); val col = column % 9
        return if (row == 0) col == 1 else row > 0 && rowColumns[row - 1] >= 0 && col == rowColumns[row - 1] + direction
    }

    fun firstClick() = aligned() && BUTTONS.indexOf(button) == 0 && column % 9 == 1
    private fun aligned() = pointer >= 0 && column >= 0 && button >= 0 && pointer % 9 == column % 9

    override fun look(slot: Int): Look? {
        val row = slot / 9; val col = slot % 9
        return when {
            (row == 0 || row == 4) && col == column -> cached(MELODY_COLUMN)
            slot == pointer || (slot == button && aligned()) -> cached(MELODY_POINTER)
            else -> null
        }
    }

    companion object {
        val BUTTONS = listOf(16, 25, 34)
        private val MAGENTA_PANE = Items.STAINED_GLASS_PANE.pick(DyeColor.MAGENTA)
        private val LIME_CLAY = Items.DYED_TERRACOTTA.pick(DyeColor.LIME)
    }
}
