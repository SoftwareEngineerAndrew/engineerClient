package com.engineerclient.hud

import com.engineerclient.EngineerClient
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.p3sim.Practice
import com.engineerclient.practice.TermInfo
import com.engineerclient.splits.SplitTracker
import com.adm.clickgui.settings.impl.HudElement
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.ModuleManager
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket

object HudPhases {
    // Its own: the splits' tracker runs only while Sub Splits is on and needs Mort's line, which a rejoin never sees.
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
            EngineerClient.mc.execute {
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
