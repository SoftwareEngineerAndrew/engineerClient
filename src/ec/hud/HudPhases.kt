package com.engineerclient.hud

import com.engineerclient.EngineerClient
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.p3sim.Practice
import com.engineerclient.practice.TermInfo
import com.engineerclient.splits.SplitTracker
import adm.ec.settings.impl.HudElement
import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.EventBus
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.ModuleManager
import adm.ec.skyblock.DungeonUtils
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket

object HudPhases {
    // own tracking: splits tracker runs only w/ Sub Splits on + needs Mort's line, which a rejoin never sees
    @Volatile private var seen = -1
    private var dirty = true
    private var any = false

    var possible = 0
        private set

    fun shows(hud: HudElement): Boolean = HudPhaseRules.visible(hud.phases) { possible }

    fun gate(hud: HudElement): Int = if (hud.phases == HudPhaseRules.ALWAYS) HudPhaseRules.ALWAYS_PATH else HudPhaseRules.gate(hud.phases, possible)

    fun changed() { dirty = true }

    fun install() {
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (overlay || !DungeonUtils.inDungeons) return@onReceive
            val phase = SplitTracker.phaseOf(it.chatText)
            if (phase < 0) return@onReceive
            adm.ec.AdmMod.mc.execute {
                if (phase > seen && !(P3Sim.inSim && Practice.active)) seen = phase
            }
        }
        on<LevelEvent.Load> { seen = -1 }
        on<TickEvent.End> {
            if (dirty) {
                dirty = false
                any = ModuleManager.hudSettingsCache.any { s -> s.hud.phases != HudPhaseRules.ALWAYS }
            }
            if (!any) { possible = 0; return@on }
            val floor = DungeonUtils.floor
            val sim = P3Sim.inSim
            possible = HudPhaseRules.possible(
                SplitTracker.label(seen), TermInfo.sectionNumber(), DungeonUtils.inDungeons,
                DungeonUtils.inBoss || sim, floor?.floorNumber == 7 || sim, floor?.name == "M7", sim,
            )
        }
        EventBus.subscribe(this)
    }
}
