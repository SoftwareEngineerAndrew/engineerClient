package adm.ec.features.boss

import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.drawAtHud
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Colors
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.drawText
import adm.ec.utils.render.textDim
import adm.ec.utils.toFixed
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import java.util.concurrent.CopyOnWriteArrayList

object TerracottaTimer : Module(
    name = "Terracotta Timer",
    category = Category.BOSS,
    description = "Shows F6/M6 terracotta respawn countdown timers.",
) {
    private data class RespawnEntry(val pos: Vec3, var ticksLeft: Int)

    private val entries = CopyOnWriteArrayList<RespawnEntry>()
    private var phaseActive = false
    private var phaseTicksLeft = 0

    private val hud = hudElement(
        name = "Terracotta Timer",
        x = 200,
        y = 140,
        scale = 1f,
        toggleable = true,
        desc = "Displays active terracotta respawn countdown.",
    ) { g, example ->
        val txt = if (example) {
            "§6Terracotta: §e11.4s"
        } else {
            if (!phaseActive && entries.isEmpty()) return@hudElement 0 to 0
            val next = entries.minOfOrNull { it.ticksLeft } ?: phaseTicksLeft
            if (next <= 0) return@hudElement 0 to 0
            val color = when {
                next <= 40 -> "§c"
                next <= 100 -> "§e"
                else -> "§a"
            }
            "§6Terracotta: $color${(next / 20.0).toFixed(1)}s §7(${entries.size})"
        }
        var dim = 0 to 0
        g.drawAtHud(this) {
            dim = g.textDim(txt, 0, 0, Colors.WHITE, shadow = true)
        }
        dim
    }

    private const val F6_RESPAWN_TICKS = 300 // 15.0s
    private const val M6_RESPAWN_TICKS = 240 // 12.0s

    init {
        on<LevelEvent.Load> { resetState() }
        on<LevelEvent.Unload> { resetState() }

        on<MessageEvent.Chat> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(6)) return@on
            val clean = text.noControlCodes.trim()
            if (clean.contains("[BOSS] Sadan:", ignoreCase = true)) {
                when {
                    clean.contains("So you managed to get past", ignoreCase = true) ||
                        clean.contains("wake", ignoreCase = true) ||
                        clean.contains("Terracotta", ignoreCase = true) -> {
                        phaseActive = true
                        phaseTicksLeft = respawnDuration()
                    }
                    clean.contains("Giants", ignoreCase = true) ||
                        clean.contains("You did it. I understand now", ignoreCase = true) -> {
                        resetState()
                    }
                }
            }
        }

        on<EntityEvent.Leave> {
            if (!phaseActive || !DungeonUtils.inBoss || !DungeonUtils.isFloor(6)) return@on
            val mob = entity as? LivingEntity ?: return@on
            if (!mob.name.string.noControlCodes.contains("Terracotta", ignoreCase = true)) return@on
            entries.add(RespawnEntry(mob.position(), respawnDuration()))
        }

        on<TickEvent.End> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(6)) {
                if (phaseActive || entries.isNotEmpty()) resetState()
                return@on
            }
            if (phaseTicksLeft > 0) phaseTicksLeft--
            val expired = ArrayList<RespawnEntry>()
            for (e in entries) {
                e.ticksLeft--
                if (e.ticksLeft <= 0) expired += e
            }
            if (expired.isNotEmpty()) entries.removeAll(expired.toSet())
        }

        on<RenderExtractEvent> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(6) || entries.isEmpty()) return@on
            for (e in entries) {
                val sec = (e.ticksLeft / 20.0).toFixed(1)
                val colorCode = when {
                    e.ticksLeft <= 40 -> "§c"
                    e.ticksLeft <= 100 -> "§e"
                    else -> "§a"
                }
                drawText("$colorCode${sec}s", e.pos.add(0.0, 1.2, 0.0), scale = 1.25f, depth = false)
            }
        }
    }

    private fun respawnDuration(): Int =
        if (DungeonUtils.floor?.isMM == true) M6_RESPAWN_TICKS else F6_RESPAWN_TICKS

    private fun resetState() {
        entries.clear()
        phaseActive = false
        phaseTicksLeft = 0
    }
}
