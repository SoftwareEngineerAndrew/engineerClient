package com.engineerclient.terminals

import adm.ec.utils.modMessage
import com.engineerclient.EngineerClient.mc
import com.engineerclient.terminals.sim.StartGUI
import kotlin.random.Random

// /termsim, Simulator Key, Open Simulator
object TermSimulator {
    fun enabledRandomPool(enabledCheck: (TerminalTypes) -> Boolean = Terminals::isRandomRollEnabled): List<TerminalTypes> =
        TerminalTypes.entries.filter(enabledCheck)

    fun rollRandomType(
        enabledCheck: (TerminalTypes) -> Boolean = Terminals::isRandomRollEnabled,
        rng: Random = Random.Default,
    ): TerminalTypes? {
        val pool = enabledRandomPool(enabledCheck)
        return if (pool.isEmpty()) null else pool[rng.nextInt(pool.size)]
    }

    fun open(ping: Long = Terminals.simPing.toLong()) = mc.schedule { if (mc.player != null) StartGUI.open(ping) }

    fun openRandomTerminal(ping: Long = Terminals.simPing.toLong()) {
        val type = rollRandomType() ?: run {
            modMessage("§cNo terminal types enabled for /termsim random! Enable at least one in Terminal GUIs > Simulator.")
            return
        }
        type.simulator().open(ping)
    }

    fun openRandomFromCommand(ping: Long = Terminals.simPing.toLong()) = mc.schedule {
        if (mc.player != null) openRandomTerminal(ping)
    }
}
