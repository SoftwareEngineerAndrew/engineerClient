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

class NumbersHandler(
    private val pingTicksProvider: () -> Int = { com.adm.utils.ServerUtils.pingTicks },
) : TerminalHandler(TerminalTypes.NUMBERS) {
    override val routed = false
    private val order = ArrayList<Int>()
    override val unansweredTicks: Int get() = maxOf(NUMBERS_UNANSWERED_TICKS, pingTicksProvider() + 4)
    override val cascadeRevertOnTimeout: Boolean get() = true
    override val awaitingServerClose: Boolean get() = orderOverride?.invoke() == null && super.awaitingServerClose

    fun onWrongNumber() {
        revertAllPending()
    }

    override fun key(item: ItemStack) = when {
        item.`is`(RED_PANE) -> item.count
        item.`is`(LIME_PANE) -> 0
        else -> NONE
    }
    override fun next(key: Int, button: Int) = if (key > 0) 0 else key
    override fun canClickShown(slot: Int, button: Int) = order.firstOrNull() == slot

    private val slotOf = IntArray(MAX_COUNT)
    private val clicked = BooleanArray(MAX_COUNT)

    // while filling: order from 1 only up to contiguous arrived numbers (red or already lime)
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
        // /termsim inf: own endless order instead of panes'
        @JvmStatic var orderOverride: (() -> List<Int>?)? = null
        private const val MAX_COUNT = 100
        private const val NUMBERS_UNANSWERED_TICKS = 10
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

    // min clicks, then min right clicks, then min panes touched; left-only: no colour ties (9 panes)
    override fun onReady() {
        val panes = (0 until area).filter { keys[it] >= 0 }
        if (panes.isEmpty()) return
        target = ORDER.indices.minWith(compareBy<Int>(
            { t -> panes.sumOf { abs(clicks(keys[it], t)) } },
            { t -> panes.sumOf { -minOf(0, clicks(keys[it], t)) } },
            { t -> panes.count { clicks(keys[it], t) != 0 } },
        ))
    }

    private fun need(slot: Int) = if (target < 0 || shown[slot] < 0) 0 else clicks(shown[slot], target)

    override fun canClickShown(slot: Int, button: Int): Boolean {
        val n = need(slot)
        return if (button == RIGHT) n < 0 && !hasPendingClick(slot, RIGHT) else n > 0
    }

    override fun click(slot: Int, button: Int): Boolean {
        if (button == RIGHT && slot in 0 until area && ready && need(slot) < 0 && hasPendingClick(slot, RIGHT)) {
            maybeNudgeLeftOnly()
            return false
        }
        return super.click(slot, button)
    }

    private fun maybeNudgeLeftOnly() {
        if (highPingNudged || leftOnly()) return
        val inst: net.minecraft.client.Minecraft? = net.minecraft.client.Minecraft.getInstance()
        val gui: net.minecraft.client.gui.Gui? = inst?.gui
        if (gui?.screen() is com.engineerclient.terminals.sim.TermSimGUI) return
        val ping = com.adm.utils.ServerUtils.averagePing
        if (ping < HIGH_PING_NUDGE_MS) return
        highPingNudged = true
        com.engineerclient.EngineerClient.msg("§7Rubix: §fAt ${ping}ms ping, waiting on right-click confirmations slows Rubix down — try §aRubix Mode: Left Clicks Only §7in Terminal GUIs.")
    }

    override fun buildSolution(out: ArrayList<Int>) {
        for (i in 0 until area) repeat(abs(need(i))) { out += i }
    }

    override fun look(slot: Int): Look? {
        val n = need(slot)
        if (n == 0) return null
        if (leastMovement() && route.isNotEmpty()) {
            val kind = if (route[0] == slot) RUBIX_1 else RUBIX_2
            return cached(kind, n)
        }
        val kind = when (n) { 1 -> RUBIX_1; 2 -> RUBIX_2; -1 -> RUBIX_M1; -2 -> RUBIX_M2; else -> if (n > 0) RUBIX_2 else RUBIX_M2 }
        return cached(kind, n)
    }

    private companion object {
        val ORDER = listOf(DyeColor.RED, DyeColor.ORANGE, DyeColor.YELLOW, DyeColor.GREEN, DyeColor.BLUE)
        private const val HIGH_PING_NUDGE_MS = 120
        private var highPingNudged = false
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

// Melody: lanes rows 1-3 (cols 1-5), button at col 7 each row, target column marked in rows 0 + 4
class MelodyHandler(
    private val clockNs: () -> Long = System::nanoTime,
    private val pingMsProvider: () -> Float = ::liveMelodyPingMs,
    private val tpsProvider: () -> Float = ::liveMelodyTps,
    private val pingAdjustEnabled: () -> Boolean = { Terminals.melodyPingAdjust },
    private val earlyRoundsOverlayEnabled: () -> Boolean = { Terminals.doneWaitingMelodyRounds },
) : TerminalHandler(TerminalTypes.MELODY) {
    override val routed = false
    var column = -1
        private set
    var pointer = -1
        private set
    var button = -1
        private set

    override val awaitingServerClose: Boolean
        get() = ready && waitingClickSent && (waitingClickFinal || earlyRoundsOverlayEnabled()) && !hasQueuedOrInFlight

    override fun key(item: ItemStack) = 0
    override fun canClickShown(slot: Int, button: Int) = slot == activeButton() || slot == skipButton()

    private fun activeButton() = if (button >= 0) button else -1

    // Skip: after a row's click, until the server moves on, the next row's button may be clicked too, betting its column is the one just hit; wrong = Hypixel's 1s lockout.
    private var skipFrom = -1
    private fun skipButton(): Int {
        if (!Terminals.melodySkip || skipFrom !in 0 until BUTTONS.lastIndex || BUTTONS.indexOf(button) != skipFrom) return -1
        return BUTTONS[skipFrom + 1]
    }

    override fun click(slot: Int, button: Int): Boolean {
        val isFinal = slot == BUTTONS.last()
        val isEarlyRound = slot in BUTTONS && !isFinal
        val onTime = (isFinal || isEarlyRound) && (aligned() || inClickWindow())
        if (!super.click(slot, button)) return false
        skipFrom = BUTTONS.indexOf(slot)
        if (onTime && (isFinal || earlyRoundsOverlayEnabled())) {
            waitingClickSent = true
            waitingClickFinal = isFinal
            waitingClickTick = ticksOpened
            waitingClickPointer = pointer
            waitingClickButton = this.button
            waitingClickColumn = column
        }
        return true
    }

    override fun buildSolution(out: ArrayList<Int>) {
        column = (0 until 9).firstOrNull { items[it].`is`(MAGENTA_PANE) } ?: -1
        pointer = (9 until 36).lastOrNull { items[it].`is`(LIME_PANE) } ?: -1
        // last: a skip from row 1 leaves its clay lime beside row 3's
        button = BUTTONS.lastOrNull { items[it].`is`(LIME_CLAY) } ?: -1
        if (pointer >= 0) out += pointer
        if (column >= 0) { out += column; out += column + 36 }
        if (aligned()) out += button
        BUTTONS.indexOf(button).takeIf { it >= 0 && column >= 0 }?.let { rowColumns[it] = column % 9 }
        if (button != prevRowButton || column != prevColumn) {
            lastMetronomeBeat = 3
            prevRowButton = button
            prevColumn = column
        }
        if (pointer >= 0 && pointer != lastPointer) {
            val now = clockNs()
            if (lastPointer >= 0 && pointer / 9 == lastPointer / 9) {
                direction = if (pointer % 9 > lastPointer % 9) 1 else -1
                if (lastStepNs > 0L) {
                    val dtMs = (now - lastStepNs) / 1_000_000f
                    if (dtMs in 250f..2000f) {
                        measuredStepMs = if (measuredStepMs <= 0f) dtMs else measuredStepMs * 0.65f + dtMs * 0.35f
                    }
                }
            }
            lastStepNs = now
            lastPointer = pointer
            val curSteps = stepsUntilAligned()
            if (prevSteps == 0 && curSteps > 0) lastMetronomeBeat = 3
            prevSteps = curSteps
        }
        if (waitingClickSent) {
            val missed = pointer >= 0 && pointer != waitingClickPointer && pointer % 9 != column % 9
            val advancedRow = !waitingClickFinal && (
                (button >= 0 && waitingClickButton >= 0 && button != waitingClickButton) ||
                    (pointer >= 0 && waitingClickPointer >= 0 && pointer / 9 != waitingClickPointer / 9) ||
                    (column >= 0 && waitingClickColumn >= 0 && column != waitingClickColumn)
                )
            if (missed || advancedRow) waitingClickSent = false
        }
        updateMetronome()
    }

    // pane dir (1 right, -1 left); staircase follows it, down-right and back
    private var direction = 1
    private var lastPointer = -1
    private var lastStepNs = 0L
    private var measuredStepMs = 0f
    private var lastMetronomeBeat = 3
    private var prevRowButton = -1
    private var prevColumn = -1
    private var prevSteps = -1
    private var waitingClickSent = false
    private var waitingClickFinal = false
    private var waitingClickTick = 0
    private var waitingClickPointer = -1
    private var waitingClickButton = -1
    private var waitingClickColumn = -1

    fun stepsUntilAligned(): Int =
        if (pointer < 0 || column < 0) -1 else TermSpeedAids.melodyStepsUntilAligned(pointer % 9, direction, column % 9)

    fun stepPeriodMs(): Float {
        val tpsPeriod = 10_000f / tpsProvider().coerceIn(5f, 20f)
        return if (measuredStepMs > 0f) (measuredStepMs * 0.7f + tpsPeriod * 0.3f).coerceIn(350f, 1500f)
        else tpsPeriod.coerceIn(450f, 1500f)
    }

    fun leadMs(): Float = if (!pingAdjustEnabled()) 0f else pingMsProvider().coerceIn(0f, 450f)

    fun msUntilClick(nowNs: Long = clockNs()): Float {
        val steps = stepsUntilAligned()
        if (steps < 0) return Float.NaN
        val period = stepPeriodMs()
        val elapsed = if (lastStepNs > 0L) ((nowNs - lastStepNs) / 1_000_000.0).toFloat().coerceIn(0f, period * 1.5f) else 0f
        return steps * period - elapsed - leadMs()
    }

    fun inClickWindow(nowNs: Long = clockNs()): Boolean {
        val ms = msUntilClick(nowNs)
        if (ms.isNaN()) return false
        val period = stepPeriodMs()
        return ms <= 0f && ms > -period
    }

    fun approachProgress(nowNs: Long = clockNs()): Float {
        val ms = msUntilClick(nowNs)
        if (ms.isNaN()) return -1f
        val period = stepPeriodMs()
        if (ms <= -period) return 0f
        if (ms <= 0f) return 1f
        return (1f - ms / (4f * period)).coerceIn(0f, 1f)
    }

    internal fun pollMetronome(nowNs: Long = clockNs()): Int {
        if (pointer < 0 || column < 0) return -1
        val ms = msUntilClick(nowNs)
        if (ms.isNaN()) return -1
        val period = stepPeriodMs()
        if (ms > 2.3f * period || ms <= -period) {
            lastMetronomeBeat = 3
            return -1
        }
        val beat = when {
            ms > 2f * period -> 3
            ms > 1f * period -> 2
            ms > 0f -> 1
            else -> 0
        }
        if (beat < lastMetronomeBeat) {
            lastMetronomeBeat = beat
            return beat
        }
        return -1
    }

    fun updateMetronome(nowNs: Long = clockNs()) {
        if (!Terminals.solverOn || !Terminals.researchMelodyMetronome || column < 0) return
        when (pollMetronome(nowNs)) {
            2 -> com.adm.utils.playSoundAtPlayer(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_HAT.value(), 0.6f * Terminals.metronomeVolume, 0.9f, loud = true)
            1 -> com.adm.utils.playSoundAtPlayer(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_HAT.value(), 0.85f * Terminals.metronomeVolume, 1.35f, loud = true)
            0 -> com.adm.utils.playSoundAtPlayer(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(), 0.9f * Terminals.metronomeVolume, 1.8f, loud = true)
        }
    }

    override fun tick() {
        super.tick()
        if (waitingClickSent && ticksOpened - waitingClickTick > 15) waitingClickSent = false
        updateMetronome()
    }

    override fun release() {
        super.release()
        direction = 1
        lastPointer = -1
        lastStepNs = 0L
        measuredStepMs = 0f
        lastMetronomeBeat = 3
        prevRowButton = -1
        prevColumn = -1
        prevSteps = -1
        waitingClickSent = false
        waitingClickFinal = false
        waitingClickTick = 0
        waitingClickPointer = -1
        waitingClickButton = -1
        waitingClickColumn = -1
        skipFrom = -1
    }

    // each row's answer column as shown, for staircase
    private val rowColumns = IntArray(BUTTONS.size) { -1 }

    // aligned: on row 1 first slot, or staircase = 1 slot right of previous row
    fun alerting(): Boolean {
        if (!aligned()) return false
        val row = BUTTONS.indexOf(button)
        val col = column % 9
        return if (row == 0) col == FIRST_SLOT else row > 0 && rowColumns[row - 1] >= 0 && col == rowColumns[row - 1] + direction
    }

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

        private fun isTermSim(): Boolean {
            val inst: net.minecraft.client.Minecraft? = net.minecraft.client.Minecraft.getInstance()
            val gui: net.minecraft.client.gui.Gui? = inst?.gui
            return gui?.screen() is com.engineerclient.terminals.sim.TermSimGUI
        }

        private fun liveMelodyPingMs(): Float {
            if (isTermSim()) {
                return Terminals.simPing.toFloat().coerceIn(0f, 450f)
            }
            return com.adm.utils.ServerUtils.averagePing.toFloat().coerceIn(0f, 450f)
        }

        private fun liveMelodyTps(): Float {
            if (isTermSim()) return 20f
            return com.adm.utils.ServerUtils.averageTps
        }
    }
}
