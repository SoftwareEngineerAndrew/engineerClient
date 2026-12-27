package com.engineerclient.dungeon

import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Colors
import adm.ec.utils.render.text
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.F7Boss.CORE_OPEN
import com.engineerclient.dungeon.F7Boss.GOLDOR_DEAD
import com.engineerclient.dungeon.F7Boss.MAXOR_START
import com.engineerclient.dungeon.F7Boss.NECRON_START
import com.engineerclient.dungeon.F7Boss.STORM_START
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.Witherborn
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundBossEventPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.BossEvent
import java.util.UUID

// Kill tick per boss (Boss Recorder, M7): Maxor synced health -> 0 (~3t before Storm's first line); Storm first
// wither.hurt vol 15 in P2 (death line same tick or up to 5t later, held by his line queue); Goldor first of: bar after core
// open <= 0.01 (20t updates, 0-19t after last hit; alive never under 0.02) or "...." (1t after last hit, but queued behind
// his core lines in 94/107 runs, up to ~9s late);
// Necron (health never sent) first wither.hurt vol 15 of P4, 58-60t before his TNT burst (107 M7 runs).
internal class WitherDeaths {
    enum class Boss(val text: String) { MAXOR("§aMaxor Dead!"), STORM("§aStorm Dead!"), GOLDOR("§aGoldor Dead!"), NECRON("§aNecron Dead!") }

    private var alive: Boss? = null

    fun line(s: String): Boss? {
        when (s) {
            MAXOR_START -> alive = Boss.MAXOR
            STORM_START -> alive = Boss.STORM
            CORE_OPEN -> alive = Boss.GOLDOR
            GOLDOR_DEAD -> return dead(Boss.GOLDOR)
            in NECRON_START -> alive = Boss.NECRON
        }
        return null
    }

    fun health(boss: Boolean, hp: Float): Boss? = if (boss && hp <= 0f) dead(Boss.MAXOR) else null

    fun goldorBar(progress: Float): Boss? = if (progress < EMPTY_BAR) dead(Boss.GOLDOR) else null

    fun deathSound(): Boss? = alive?.takeIf { it == Boss.STORM || it == Boss.NECRON }?.let(::dead)

    fun reset() { alive = null }

    private fun dead(b: Boss): Boss? {
        if (alive != b) return null
        alive = null
        return b
    }

    private companion object {
        // bar moves in 0.01 steps; dead Goldor reads 0 or 0.01
        const val EMPTY_BAR = 0.015f
    }
}

object BossDead : Module(
    name = "Boss Dead",
    category = Category.BOSS,
    description = "An alert the tick Maxor, Storm, Goldor or Necron takes the killing hit, before his death animation.",
    key = null,
) {
    private val maxor by BooleanSetting("Maxor", true, desc = "\"Maxor Dead!\"")
    private val storm by BooleanSetting("Storm", true, desc = "\"Storm Dead!\"")
    private val goldor by BooleanSetting("Goldor", true, desc = "\"Goldor Dead!\"")
    private val necron by BooleanSetting("Necron", true, desc = "\"Necron Dead!\"")
    private val seconds by NumberSetting("Alert Time", 1.5, 0.5..5.0, 0.1, desc = "How long the alert stays up.", unit = "s")
    private val ding = SoundOption(this, "block.note_block.pling", 2f)

    private const val HEALTH_INDEX = 9

    private val deaths = WitherDeaths()
    private var shown: WitherDeaths.Boss? = null
    private var ticksLeft = 0
    @Volatile private var goldorBar: UUID? = null

    private val hud by HUD("Boss Dead Alert", "The alert.", false, 300, 110, 3f) { example ->
        val b = if (example) WitherDeaths.Boss.NECRON else shown?.takeIf { ticksLeft > 0 } ?: return@HUD 0 to 0
        text(b.text, 0, 0, Colors.WHITE, true)
        mc.font.width(b.text) to mc.font.lineHeight
    }.withStateHash { shown?.takeIf { ticksLeft > 0 }?.let { EngineerHudCache.mix(1L, it.ordinal) } ?: 0L }.withActiveWhen { maxor || storm || goldor || necron }.withPhase(adm.kit.HudPhase.BOSS)

    private fun show(b: WitherDeaths.Boss?) {
        val on = when (b ?: return) {
            WitherDeaths.Boss.MAXOR -> maxor
            WitherDeaths.Boss.STORM -> storm
            WitherDeaths.Boss.GOLDOR -> goldor
            WitherDeaths.Boss.NECRON -> necron
        }
        if (!on) return
        shown = b
        ticksLeft = (seconds * 20).toInt().coerceAtLeast(1)
        ding.play()
    }

    init {
        on<MessageEvent.Chat> { show(deaths.line(text)) }

        onReceive<ClientboundSetEntityDataPacket> {
            val hp = packedItems().firstOrNull { it.id() == HEALTH_INDEX }?.value() as? Float ?: return@onReceive
            if (hp > 0f) return@onReceive
            val id = id()
            mc.execute { EngineerClient.safely("boss dead health") { show(deaths.health(Witherborn.isBoss(mc.level?.getEntity(id)), hp)) } }
        }

        // Storm's death (as TickTimers reads it) and Necron's death throes (as Relics reads them)
        onReceive<ClientboundSoundPacket> {
            if (sound.value() != SoundEvents.WITHER_HURT || volume != 15f || pitch != 1f) return@onReceive
            mc.execute { EngineerClient.safely("boss dead sound") { show(deaths.deathSound()) } }
        }

        onReceive<ClientboundBossEventPacket> {
            dispatch(object : ClientboundBossEventPacket.Handler {
                override fun add(id: UUID, name: Component, progress: Float, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay, darken: Boolean, music: Boolean, fog: Boolean) =
                    updateName(id, name)

                override fun updateName(id: UUID, name: Component) {
                    if ("Goldor" in name.string) goldorBar = id else if (goldorBar == id) goldorBar = null
                }

                override fun updateProgress(id: UUID, progress: Float) {
                    if (id == goldorBar) mc.execute { EngineerClient.safely("boss dead goldor") { show(deaths.goldorBar(progress)) } }
                }
            })
        }

        on<TickEvent.End> { if (ticksLeft > 0) ticksLeft-- }

        on<LevelEvent.Load> { deaths.reset(); ticksLeft = 0; goldorBar = null }
    }
}
