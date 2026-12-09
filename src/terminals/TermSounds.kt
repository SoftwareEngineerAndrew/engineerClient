package com.engineerclient.terminals

import com.engineerclient.dungeon.F7Boss
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.utils.playSoundAtPlayer
import com.adm.utils.playSoundSettings
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.SoundEvents

object TermSounds {
    private var lastPlayed = 0L
    private var totalClicks = 0

    @JvmStatic val replacesClicks get() = Terminals.soundsOn && Terminals.clickSounds

    @JvmStatic val silencesClicks get() = replacesClicks || Terminals.mutesClicks

    private val replacing get() = replacesClicks && TerminalUtils.currentTerm != null

    fun install() {
        // melody alert repeats while lined-up pane clickable
        var melodyTicks = 0
        listen({ Terminals.soundsOn || Terminals.melodyAlert || Terminals.mutesClicks || Terminals.researchRisingPitch || Terminals.researchClickGauge }, { melodyTicks = 0; totalClicks = 0 }) {
            on<TickEvent.End> {
                val m = TerminalUtils.currentTerm as? MelodyHandler
                if (m == null || !Terminals.melodyAlert || !m.alerting()) { melodyTicks = 0; return@on }
                if (melodyTicks++ % Terminals.melodyRepeat == 0) playSoundSettings(Terminals.melodySound(), loud = true)
            }

            val glow = ScreenEvents.AfterExtract { _, graphics, _, _, _ ->
                val m = TerminalUtils.currentTerm as? MelodyHandler ?: return@AfterExtract
                if (Terminals.melodyAlert && Terminals.melodyVignette && m.alerting()) {
                    val c = Terminals.melodyVignetteColor
                    com.engineerclient.render.Vignette.draw(graphics, c.rgba, (c.alphaFloat * 255).toInt())
                }
            }
            // every init/resize gives screen fresh events -> re-register each time; settings can't change while a container is open
            ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
                if (screen is AbstractContainerScreen<*> && Terminals.melodyAlert && Terminals.melodyVignette) ScreenEvents.afterExtract(screen).register(glow)
            }

            on<TerminalEvent.Open> { totalClicks = 0 }

            on<TerminalEvent.Solve> {
                if (!Terminals.soundsOn) return@on
                if (replacing && !Terminals.completeSounds) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 8f, 4f)
            }

            on<TerminalEvent.Click> {
                if (com.engineerclient.EngineerClient.mc.gui.screen() is com.engineerclient.terminals.sim.TermSimGUI) {
                    ClickLimit.noteSimClick()
                }
                if (Terminals.researchRisingPitch && terminal.type != TerminalTypes.MELODY) {
                    val rem = solution.size
                    totalClicks = maxOf(totalClicks, rem + 1)
                    if (rem > 0) {
                        val pitch = TermSpeedAids.risingPitch(rem, totalClicks)
                        if (rem == 1) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 0.85f * Terminals.risingPitchVolume, pitch, loud = true)
                        else playSoundAtPlayer(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.75f * Terminals.risingPitchVolume, pitch, loud = true)
                    }
                }
                if (!Terminals.soundsOn) return@on
                val last = solution.isEmpty() || (terminal.type == TerminalTypes.MELODY && slotIndex == 34)
                if (last && Terminals.completeSounds) playSoundSettings(Terminals.completeSound())
                else if (Terminals.clickSounds && !Terminals.mutesClicks && System.currentTimeMillis() - lastPlayed > 2) {
                    playSoundSettings(Terminals.clickSound())
                    lastPlayed = System.currentTimeMillis()
                }
            }

            onReceive<ClientboundSoundPacket> {
                if (!silencesClicks || TerminalUtils.currentTerm == null) return@onReceive
                // Hypixel's click (orb) + completion pling; replaced incl. simulator's
                if (sound.value() == SoundEvents.EXPERIENCE_ORB_PICKUP ||
                    replacesClicks && sound.value() == SoundEvents.NOTE_BLOCK_PLING.value() && volume == 8f && pitch == 4.047619f) it.cancel()
            }

            on<MessageEvent.Chat>(gate = com.adm.events.core.GateState.DUNGEON, chat = com.adm.events.core.ChatKeys.exact(F7Boss.GATE, F7Boss.CORE_OPEN)) {
                if (!replacing || !DungeonUtils.inDungeons) return@on
                if (message == F7Boss.GATE || message == F7Boss.CORE_OPEN) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value())
            }
        }
    }
}
