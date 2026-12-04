package com.engineerclient.terminals.sim

import com.engineerclient.terminals.TerminalTypes
import com.engineerclient.terminals.TerminalUtils
import com.engineerclient.terminals.Terminals
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import kotlin.random.Random

class RubixSim : TermSimGUI(TerminalTypes.RUBIX.termName, TerminalTypes.RUBIX.windowSize) {
    // A left click moves a pane one color along this cycle, a right click one back.
    private val cycle: Array<Item> = Items.STAINED_GLASS_PANE.let { arrayOf(it.orange(), it.yellow(), it.green(), it.blue(), it.red()) }
    private val grid = intArrayOf(12, 13, 14, 21, 22, 23, 30, 31, 32)

    override fun create() {
        val indices = if (Terminals.simWorstRng) worstColorIndices() else IntArray(grid.size) { Random.nextInt(cycle.size) }
        val bySlot = HashMap<Int, Int>(grid.size)
        for (i in grid.indices) bySlot[grid[i]] = indices[i]
        setSlots { val c = bySlot[it.index]; if (c != null) unnamed(cycle[c]) else blackPane }
    }

    override fun slotClick(slot: Slot, button: Int) {
        val at = cycle.indexOfFirst { slot.item.`is`(it) }
        if (at < 0) return
        val step = if (button == 1) cycle.size - 1 else 1
        slot.setSlot(unnamed(cycle[(at + step) % cycle.size]))
        val first = menu.slots[grid[0]].item.item
        if (grid.all { menu.slots[it].item.item === first }) TerminalUtils.lastTermOpened?.onComplete()
        super.slotClick(slot, button)
    }

    companion object {
        /** Balanced (2, 2, 2, 2, 1) distribution rotated & shuffled: guarantees maximum 10 optimal clicks. */
        internal fun worstColorIndices(rng: Random = Random): IntArray {
            val offset = rng.nextInt(5)
            val list = ArrayList<Int>(9)
            for (c in 0 until 5) {
                val color = (c + offset) % 5
                val count = if (c == 4) 1 else 2
                repeat(count) { list += color }
            }
            list.shuffle(rng)
            return list.toIntArray()
        }
    }
}
