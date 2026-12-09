package com.engineerclient.devices

import com.engineerclient.dungeon.F7Boss
import com.adm.events.MessageEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.utils.ServerUtils
import com.adm.utils.render.drawText
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.world.phys.Vec3
import java.util.Locale

// devices 1-3 from Storm death: time until a click sent now lands once devices work
object DevStartCountdown {
    // Storm death line -> first credit 60t; Goldor line at 62t
    private const val START_TICKS = 60
    private const val SON_TICKS = 42
    private const val STORM_DEAD = "[BOSS] Storm: I should have known that I stood no chance."
    private const val SON = "[BOSS] Storm: At least my son died by your hands."
    private val spots = listOf(Vec3(110.5, 122.0, 91.5), Vec3(60.5, 134.0, 142.5), Vec3(-1.5, 122.0, 74.5))

    private var active = false
    private var ticksLeft = 0
    private var shownTicks = Int.MIN_VALUE
    private var shown = ""

    private fun start(ticks: Int) {
        if (!DungeonUtils.inBoss) return
        active = true; ticksLeft = ticks
    }

    fun install() {
        on<MessageEvent.Chat>(chat = com.adm.events.core.ChatKeys.exact(STORM_DEAD, SON, F7Boss.GOLDOR_START)) {
            when (message) {
                STORM_DEAD -> start(START_TICKS)
                // SON fixed 42t after death line -> resyncs to server ticks
                SON -> start(START_TICKS - SON_TICKS)
                F7Boss.GOLDOR_START -> active = false
            }
        }
        on<TickEvent.Server> { if (ticksLeft > 0) ticksLeft-- }

        on<RenderExtractEvent> {
            if (!active) return@on
            // click lands ping/2 after send, ticks arrive ping/2 late; lowest ping -> click on GO never early
            val ticks = ticksLeft - ServerUtils.lowestPingTicks
            if (ticks != shownTicks) {
                shownTicks = ticks
                shown = if (ticks <= 0) "§a§lGO!" else "§b${String.format(Locale.ROOT, "%.2f", ticks / 20.0)}s"
            }
            for (p in spots) drawText(shown, p, 1.2f, false)
        }
        SubscribeWhile.add(this, { active = false; ticksLeft = 0 }) {
            Devices.startCountdownOn && DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7
        }
    }
}
