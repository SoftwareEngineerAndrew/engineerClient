package com.engineerclient.terminals.sim

import com.engineerclient.terminals.TerminalTypes
import com.engineerclient.terminals.TerminalUtils
import com.engineerclient.terminals.Terminals
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.random.Random

class NumbersSim : TermSimGUI(TerminalTypes.NUMBERS.termName, TerminalTypes.NUMBERS.windowSize) {
    private val waiting = Items.STAINED_GLASS_PANE.red()
    private val done = Items.STAINED_GLASS_PANE.lime()
    private var next = 1

    override fun create() {
        val numbers = (if (Terminals.simWorstRng) worstOrder().asList() else (1..10).shuffled()).iterator()
        next = 1
        setSlots {
            if (it.index / 9 !in 1..2 || it.index % 9 !in 2..6) blackPane
            else {
                val n = numbers.next()
                ItemStack(waiting, n).apply { set(DataComponents.CUSTOM_NAME, Component.literal("§a$n")) }
            }
        }
    }

    override fun slotClick(slot: Slot, button: Int) {
        val stack = slot.item
        if (!stack.`is`(waiting) || stack.count != next) return
        slot.setSlot(unnamed(done, stack.count))
        if (++next > 10) TerminalUtils.lastTermOpened?.onComplete()
        super.slotClick(slot, button)
    }

    companion object {
        /** Places 1..10 alternating opposite corners/rows of the 2x5 grid to maximize cursor travel. */
        internal fun worstOrder(
            flipX: Boolean = Random.nextBoolean(),
            flipY: Boolean = Random.nextBoolean(),
        ): IntArray {
            val base = intArrayOf(
                1, 5, 9, 8, 4,
                3, 7, 10, 6, 2,
            )
            val out = IntArray(10)
            for (r in 0 until 2) {
                val sr = if (flipY) 1 - r else r
                for (c in 0 until 5) {
                    val sc = if (flipX) 4 - c else c
                    out[r * 5 + c] = base[sr * 5 + sc]
                }
            }
            return out
        }
    }
}
