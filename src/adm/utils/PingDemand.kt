package com.adm.utils

import com.adm.events.core.SubscribeWhile

// Vanilla sends ping requests only while the F3 network charts show; ServerUtils' ping samples need them every tick.
// Sent while a feature that reads the ping is on.
object PingDemand {
    private val users = ArrayList<() -> Boolean>()

    private var wanted = false
    @Volatile private var dirty = true

    init {
        add { com.adm.features.impl.boss.LividSolver.enabled }
        add { com.adm.features.impl.boss.WitherDragons.enabled }
        add { com.adm.features.impl.boss.StormLastBreath.enabled }
        add { com.adm.features.impl.dungeon.BloodCamp.enabled }
        add { com.adm.features.impl.skyblock.Ragnarock.enabled }
        add { com.adm.features.impl.skyblock.ChatCommands.enabled }
        add { com.adm.features.impl.render.GyroWand.enabled }
        add { com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers.enabled }
        add { com.engineerclient.dungeon.TickTimers.enabled }
        add { com.engineerclient.dungeon.Relics.enabled }
        add { com.engineerclient.devices.Devices.enabled }
        add { com.engineerclient.terminals.Terminals.enabled && com.engineerclient.terminals.Terminals.instantGui }
        add { com.engineerclient.terminals.Terminals.solverOn && com.engineerclient.terminals.Terminals.melodySolver && com.engineerclient.terminals.Terminals.melodyPingAdjust }
        add { com.engineerclient.secretping.SecretPing.earlyPickupOn }
        add { com.engineerclient.misc.LegitZpew.enabled }
        add { com.engineerclient.visual.Performance.enabled }
        // lossless logs record every pong
        add { com.engineerclient.adr.ADR.enabled && com.engineerclient.adr.ADR.sendLosslessLogs }
        SubscribeWhile.watch { dirty = true }
    }

    fun add(want: () -> Boolean) {
        users += want
        dirty = true
    }

    // client thread (ClientPacketListener.tick)
    @JvmStatic
    fun wanted(): Boolean {
        if (dirty) {
            dirty = false
            var w = false
            for (i in users.indices) if (users[i]()) { w = true; break }
            wanted = w
        }
        return wanted
    }
}
