package com.engineerclient.terminals

import com.engineerclient.EngineerClient.mc
import adm.ec.events.core.PostGuard
import com.engineerclient.adr.ADR
import com.engineerclient.terminals.sim.TermSimGUI
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.network.HashedStack
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

// Shown = server [keys] (small int/slot) + unanswered [pending] clicks. Click answered when slot becomes what click makes it; other change drops clicks waiting on it. Only server ticks undo a click (frozen server can't have refused).
abstract class TerminalHandler(val type: TerminalTypes) {
    val timeOpened = System.currentTimeMillis()
    // Counted on the network thread.
    @Volatile var ticksOpened = 0
    // Remaining clicks in order (Rubix slot repeated per click); read by party sharing + recorder.
    val solution = ArrayList<Int>()
    val clickedSlots = ArrayList<Pair<Int, Int>>()
    var lastClickTime = 0L
    var instantBufferMs: Long = 0L
    var ready = false
        private set

    open val awaitingServerClose: Boolean
        get() = ready && solution.isEmpty() && lastClickTime > 0L && !hasQueuedOrInFlight

    protected val hasQueuedOrInFlight: Boolean
        get() = queue.isNotEmpty() || inFlight

    val area = type.windowSize - 9
    protected val items: Array<ItemStack> = Array(area) { ItemStack.EMPTY }
    protected val keys = IntArray(area) { NONE }
    // keys + pending clicks; drawn + click-checked against.
    protected val shown = IntArray(area) { NONE }
    // For terminals whose items don't say so.
    protected val done = BooleanArray(area)

    private class Pending(val slot: Int, val button: Int, var at: Int, val seq: Int) {
        var passed = -1
    }
    private val pending = ArrayList<Pending>()
    private var pendingMask: Long = 0L
    // First Click Delay: predicted clicks not sent yet, oldest first; one sent per server tick.
    private class Queued(val slot: Int, val sent: Int, val p: Pending?)
    private val queue = ArrayDeque<Queued>()
    private var sentAt = Int.MIN_VALUE
    // A queued click waiting out its random ms; nothing else goes out until it has.
    private var inFlight = false
    private var generation = 0
    private var seq = 0
    var lastClicked = -1
        protected set
    // Distinct remaining targets in fastest click order (ClickRoute); empty for fixed-order terminals.
    val route = ArrayList<Int>()
    private var routeMask = -1L
    private var routeFrom = -1
    protected open val routed = true
    private val received = BooleanArray(area)

    // Still filling: solved/shown/clicked per slot as items arrive (Rubix needs every pane to pick its color).
    val early get() = !ready && type.loadsEarly
    protected open val unansweredTicks: Int get() = UNANSWERED_TICKS
    protected open val cascadeRevertOnTimeout: Boolean get() = false

    protected abstract fun key(item: ItemStack): Int
    protected open fun next(key: Int, button: Int): Int = NONE
    // Select/Starts With: items don't always change visibly -> any update to clicked slot answers it.
    protected open val anyUpdateAnswers = false
    protected abstract fun canClickShown(slot: Int, button: Int): Boolean
    protected abstract fun buildSolution(out: ArrayList<Int>)
    protected open fun onReady() {}

    // only = single set slot, -1 = whole window. Game thread.
    fun update(slots: List<Slot>, only: Int) {
        if (slots.size < area || only >= area) return
        val range = if (only >= 0) only..only else 0 until area
        val before = pending.size
        var answeredSeq = -1
        for (i in range) {
            if (i !in 0 until area) continue
            val item = slots[i].item
            val k = key(item)
            val changed = k != keys[i] || !ItemStack.matches(item, items[i])
            if (changed || only >= 0) answeredSeq = maxOf(answeredSeq, answer(i, keys[i], k, only >= 0 || changed))
            items[i] = item
            keys[i] = k
        }
        for (p in pending) if (p.seq < answeredSeq && p.passed < 0) p.passed = ticksOpened
        if (!ready) {
            // A reused window still holds the last terminal's items.
            if (only < 0) received.fill(true) else received[only] = true
            if (layoutReceived()) {
                ready = true
                onReady()
            }
        }
        if (pending.size != before || ready || early) recompute()
    }

    private fun answer(i: Int, oldKey: Int, newKey: Int, updated: Boolean): Int {
        if (pending.isEmpty()) return -1
        val mine = pending.filter { it.slot == i }
        if (mine.isEmpty()) return -1
        if (anyUpdateAnswers) {
            if (!updated) return -1
            val p = mine.first()
            pending.remove(p)
            done[i] = true
            return p.seq
        }
        var k = oldKey
        for ((j, p) in mine.withIndex()) {
            k = next(k, p.button)
            if (k != newKey) continue
            for (n in 0..j) pending.remove(mine[n])
            return p.seq
        }
        if (newKey != oldKey) pending.removeAll(mine)
        return -1
    }

    private fun layoutReceived(): Boolean {
        val l = type.layout
        for (r in l[0] until l[0] + l[2]) for (c in l[1] until l[1] + l[3]) if (!received[r * 9 + c]) return false
        return true
    }

    fun isPending(slot: Int): Boolean = slot in 0 until 64 && (pendingMask and (1L shl slot)) != 0L

    protected fun hasPendingClick(slot: Int, button: Int): Boolean {
        for (i in pending.indices) {
            val p = pending[i]
            if (p.slot == slot && p.button == button) return true
        }
        return false
    }

    protected fun revertAllPending() {
        if (pending.isEmpty() && queue.isEmpty()) return
        pending.clear()
        queue.removeAll { it.p != null }
        recompute()
    }

    // Per client tick: revert clicks server didn't take.
    open fun tick() {
        val now = ticksOpened
        flush()
        val limit = unansweredTicks
        if (cascadeRevertOnTimeout) {
            var minSeq = Int.MAX_VALUE
            for (i in pending.indices) {
                val p = pending[i]
                if (now - p.at > limit || (p.passed >= 0 && now - p.passed > PASSED_TICKS)) {
                    if (p.seq < minSeq) minSeq = p.seq
                }
            }
            if (minSeq != Int.MAX_VALUE && pending.removeAll { it.seq >= minSeq }) recompute()
        } else {
            if (pending.removeAll { now - it.at > limit || (it.passed >= 0 && now - it.passed > PASSED_TICKS) }) recompute()
        }
    }

    protected fun recompute() {
        for (i in 0 until area) shown[i] = if (done[i]) NONE else keys[i]
        var pm = 0L
        for (p in pending) {
            shown[p.slot] = next(shown[p.slot], p.button)
            if (p.slot in 0 until 64) pm = pm or (1L shl p.slot)
        }
        pendingMask = pm
        solution.clear()
        if (ready || early) buildSolution(solution)
        if (routed) updateRoute()
        clickedSlots.clear()
        for (p in pending) clickedSlots.add(p.slot to containerButton(p.button))
    }

    // A fastest route's tail is the fastest from its next stop, so clicking the head only drops it; anything else replans.
    private fun updateRoute() {
        var mask = 0L
        for (s in solution) mask = mask or (1L shl s)
        if (mask == routeMask && lastClicked == routeFrom) return
        val head = route.firstOrNull() ?: -1
        val followed = head >= 0 && lastClicked == head && (mask == routeMask || mask == routeMask and (1L shl head).inv())
        if (followed) { if (mask != routeMask) route.removeAt(0) }
        else { route.clear(); route += ClickRoute.plan(solution, lastClicked) }
        routeMask = mask; routeFrom = lastClicked
    }

    open fun release() {
        route.clear(); routeMask = -1L; routeFrom = -1
        pending.clear(); pendingMask = 0L; clickedSlots.clear(); solution.clear(); queue.clear(); inFlight = false; generation++
        items.fill(ItemStack.EMPTY)
    }

    internal fun instantBufferActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        instantBufferMs > 0L && lastClickTime == 0L && nowMs - timeOpened < instantBufferMs

    fun canClick(slot: Int, button: Int) = slot in 0 until area && (ready || (early && received[slot])) && canClickShown(slot, button)

    // Only a click the solver asks for goes out.
    open fun click(slot: Int, button: Int): Boolean {
        if (!canClick(slot, button)) return false
        return sendClick(slot, button)
    }

    private fun inTermSim(): Boolean {
        val inst: net.minecraft.client.Minecraft? = net.minecraft.client.Minecraft.getInstance()
        val gui: net.minecraft.client.gui.Gui? = inst?.gui
        return gui?.screen() is TermSimGUI
    }

    protected fun sendClick(slot: Int, button: Int): Boolean {
        val sim = inTermSim()
        if (!sim && instantBufferActive()) return false
        val sent = containerButton(button)
        if (Terminals.firstClickDelay > 0 && (queue.isNotEmpty() || inFlight || !tickFree())) {
            if (type == TerminalTypes.MELODY || !Terminals.queueEarly) return false
            predict(slot, button)
            queue.addLast(Queued(slot, sent, pending.last().also { it.at = QUEUED }))
            return true
        }
        if (!sim && ClickLimit.blocks()) {
            ClickLimit.noteBlocked()
            return false
        }
        predict(slot, button)
        transmit(slot, sent)
        return true
    }

    private fun tickFree() = ticksOpened >= Terminals.firstClickDelay && ticksOpened != sentAt

    // Game thread: client tick end + each server tick.
    fun flush() {
        while (true) {
            val q = queue.firstOrNull() ?: return
            // The slot changed under it: the prediction was dropped, so is the click.
            if (q.p != null && q.p !in pending) { queue.removeFirst(); continue }
            if (inFlight || !tickFree() || !inTermSim() && ClickLimit.blocks()) return
            queue.removeFirst()
            q.p?.at = ticksOpened
            sentAt = ticksOpened
            val ms = Terminals.queueRandom.let { if (it > 0) kotlin.random.Random.nextInt(it + 1) else 0 }
            if (ms == 0) return transmit(q.slot, q.sent)
            inFlight = true
            val gen = generation
            JITTER.schedule({
                mc.execute {
                    if (gen != generation) return@execute
                    inFlight = false
                    // A slot change while waiting dropped the prediction, or click limit closed while waiting.
                    if ((q.p == null || q.p in pending) && !ClickLimit.blocks()) transmit(q.slot, q.sent)
                }
            }, ms.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
            return
        }
    }

    private fun transmit(slot: Int, sent: Int) {
        sentAt = ticksOpened
        if (PostGuard.wants<TerminalEvent.Click>()) TerminalEvent.Click(this, slot, sent, solution).postAndCatch()
        send(slot, sent)
    }

    internal fun predict(slot: Int, button: Int) {
        lastClicked = slot
        if (type != TerminalTypes.MELODY) pending += Pending(slot, button, ticksOpened, seq++)
        lastClickTime = System.currentTimeMillis()
        recompute()
    }

    private fun containerButton(button: Int) = if (type == TerminalTypes.RUBIX && button == RIGHT) RIGHT else MIDDLE

    private fun send(slot: Int, button: Int) {
        val inst: net.minecraft.client.Minecraft? = net.minecraft.client.Minecraft.getInstance()
        if (inst == null) return
        val gui: net.minecraft.client.gui.Gui? = inst.gui
        val screen = gui?.screen()
        if (screen is TermSimGUI) return screen.clickIndex(slot, button)
        val menu = (screen as? net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<*>)?.menu ?: return
        if (inst.player?.containerMenu !== menu || slot !in menu.slots.indices) return
        val conn = inst.connection ?: return
        val input = if (button == MIDDLE) ContainerInput.CLONE else ContainerInput.PICKUP
        ADR.onSlotClick(slot, button, input.name)
        val changed = Int2ObjectOpenHashMap<HashedStack>()
        val gen = conn.decoratedHashOpsGenenerator()
        var carried = if (menu.carried.isEmpty) HashedStack.EMPTY else HashedStack.create(menu.carried, gen)
        if (input == ContainerInput.PICKUP && button == RIGHT && menu.carried.isEmpty) {
            val stack = menu.slots.getOrNull(slot)?.item
            if (stack != null && !stack.isEmpty) {
                val take = (stack.count + 1) / 2
                val rem = stack.count - take
                changed.put(slot, if (rem <= 0) HashedStack.EMPTY else HashedStack.create(stack.copyWithCount(rem), gen))
                carried = HashedStack.create(stack.copyWithCount(take), gen)
            }
        }
        // Client slots stay untouched so custom GUIs stay clean while the server sees exact vanilla fields.
        conn.send(ServerboundContainerClickPacket(menu.containerId, menu.stateId, slot.toShort(), button.toByte(), input, changed, carried))
    }

    abstract fun look(slot: Int): Look?

    class Look(val kind: Int, val text: String? = null)

    companion object {
        const val LEFT = 0
        const val RIGHT = 1
        const val MIDDLE = 2
        const val NONE = -1
        // Hypixel answers stall up to 17t while its ticks keep coming.
        private const val UNANSWERED_TICKS = 40
        // Clicks taken in one tick answered in slot order -> later click's answer can come first.
        private const val PASSED_TICKS = 1
        private val JITTER = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ec-term-queue").apply { isDaemon = true } }
        // Queued clicks can't time out before they are sent.
        private const val QUEUED = Int.MAX_VALUE / 2
        val BLACK_PANE = net.minecraft.world.item.Items.STAINED_GLASS_PANE.pick(net.minecraft.world.item.DyeColor.BLACK)

        const val PANE = 0; const val SELECT = 1; const val STARTS_WITH = 2
        const val RUBIX_1 = 3; const val RUBIX_2 = 4; const val RUBIX_M1 = 5; const val RUBIX_M2 = 6
        const val NUMBER_1 = 7; const val NUMBER_2 = 8; const val NUMBER_3 = 9; const val NUMBER_4 = 10
        const val MELODY_COLUMN = 11; const val MELODY_POINTER = 12; const val MELODY_LANE = 13

        private const val KINDS = MELODY_LANE + 2
        private const val NUMBER_OFFSET = 8
        private const val NUMBERS = 80
        // Looks are asked for per slot every frame, so the few there are get shared.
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
