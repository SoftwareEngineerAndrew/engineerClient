package com.engineerclient.practice

import com.adm.utils.itemId
import com.engineerclient.EngineerClient
import com.engineerclient.terminals.NumbersHandler
import com.engineerclient.terminals.TerminalTypes
import com.engineerclient.terminals.sim.TermSimGUI
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import java.util.Locale
import java.util.Random
import kotlin.collections.ArrayDeque

class InfNumbersSim private constructor() : TermSimGUI(TerminalTypes.NUMBERS.termName, TerminalTypes.NUMBERS.windowSize) {
    private val rng = Random(); private val bag = ArrayDeque<Int>(); private val gaps = ArrayList<Long>()
    private var openedMs = 0L; private var lastMs = 0L; private var firstMs = 0L

    override fun create() {
        queue.clear(); bag.clear(); gaps.clear()
        while (queue.size < 4) queue += pick()
        setSlots { if (it.index in CELLS) pane(it.index in queue) else blackPane }
        openedMs = System.currentTimeMillis(); lastMs = 0L; firstMs = 0L
    }

    private fun pick(): Int {
        if (bag.isEmpty()) {
            val fresh = CELLS.filter { it !in queue }.shuffled(rng).take(6)
            bag += fresh; bag += CELLS.filter { it !in fresh }.shuffled(rng)
        }
        return bag.removeFirst()
    }

    private fun pane(lit: Boolean) = ItemStack(if (lit) Items.STAINED_GLASS_PANE.red() else Items.STAINED_GLASS_PANE.lime()).apply { set(DataComponents.CUSTOM_NAME, Component.literal("")) }

    override fun slotClick(slot: Slot, button: Int) {
        if (slot.index != queue.firstOrNull()) return
        val now = System.currentTimeMillis()
        if (lastMs == 0L) firstMs = now - openedMs else gaps += now - lastMs
        lastMs = now; queue.removeAt(0); slot.setSlot(pane(false))
        while (queue.size < 4) pick().let { queue += it; guiInventorySlots[it].setSlot(pane(true)) }
        super.slotClick(slot, button)
    }

    override fun removed() {
        super.removed(); if (gaps.isEmpty()) return
        val avg = gaps.average() / 1000.0; val first = firstMs / 1000.0
        EngineerClient.msg("§7Inf numbers: §f${gaps.size + 1}§7 clicks §8· §f${fmt(avg)}s§7 between §8· §7a numbers ≈ §f${fmt(first + 9 * avg)}s §8(first click ${fmt(first)} + 9 × ${fmt(avg)})")
        gaps.clear()
    }

    private fun fmt(v: Double) = String.format(Locale.ROOT, if (v >= 1) "%.2f" else "%.3f", v)

    companion object {
        private val CELLS = (1..2).flatMap { r -> (2..6).map { c -> r * 9 + c } }
        @JvmStatic val queue = ArrayList<Int>()
        init { NumbersHandler.orderOverride = { if (active()) queue else null } }
        @JvmStatic fun active() = EngineerClient.mc.gui.screen() is InfNumbersSim
        fun open(ping: Long) = InfNumbersSim().open(ping)
        fun openFromLeap(): Boolean {
            val p = EngineerClient.mc.player ?: return false
            if (EngineerClient.mc.gui.screen() != null || p.mainHandItem.itemId != "INFINITE_SPIRIT_LEAP") return false
            open(0L); return true
        }
    }
}
