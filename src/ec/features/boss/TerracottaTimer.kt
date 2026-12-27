package adm.ec.features.boss

import adm.ec.events.BlockUpdateEvent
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
import net.minecraft.world.level.block.FlowerPotBlock
import net.minecraft.world.phys.Vec3

object TerracottaTimer : Module(
    name = "Terracotta Timer",
    category = Category.BOSS,
    description = "Displays the time until F6/M6 terracottas respawn.",
) {
    private class Pot(val key: Long, val label: Vec3, @Volatile var ticks: Int) {
        var shownTicks = -1
        var text = ""
    }

    // Written by block updates on the client thread and counted down on the network thread, so swapped whole.
    @Volatile
    private var pots = emptyArray<Pot>()

    @Volatile
    private var giants = false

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
            val current = pots
            if (current.isEmpty()) return@hudElement 0 to 0
            val next = current.minOfOrNull { it.ticks } ?: 0
            if (next <= 0) return@hudElement 0 to 0
            val color = when {
                next <= 40 -> "§c"
                next <= 100 -> "§6"
                else -> "§a"
            }
            "§6Terracotta: $color${(next / 20.0).toFixed(1)}s §7(${current.size})"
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

        on<BlockUpdateEvent> {
            if (!DungeonUtils.inBoss) return@on
            val floor = DungeonUtils.floor ?: return@on
            if (floor.floorNumber != 6) return@on
            val key = pos.asLong()
            val current = pots
            if (updated.block is FlowerPotBlock) {
                if (giants) return@on
                for (p in current) if (p.key == key) return@on
                val duration = if (floor.isMM) M6_RESPAWN_TICKS else F6_RESPAWN_TICKS
                pots = current + Pot(key, Vec3.atCenterOf(pos), duration)
            } else if (old.block is FlowerPotBlock) {
                if (current.any { it.key == key }) {
                    pots = current.filter { it.key != key }.toTypedArray()
                }
            }
        }

        on<TickEvent.Server> {
            val current = pots
            if (current.isEmpty()) return@on
            var expired = 0
            for (p in current) if (--p.ticks <= 0) expired++
            if (expired > 0) pots = current.filter { it.ticks > 0 }.toTypedArray()
        }

        on<RenderExtractEvent> {
            val current = pots
            if (current.isEmpty() || !DungeonUtils.inBoss || DungeonUtils.floor?.floorNumber != 6) return@on
            for (p in current) {
                val t = p.ticks
                if (t <= 0) continue
                if (t != p.shownTicks) {
                    p.shownTicks = t
                    val color = if (t > 100) 'a' else if (t > 40) '6' else 'c'
                    p.text = "§$color${t / 20}.${((t % 20) * 5).toString().padStart(2, '0')}s"
                }
                drawText(p.text, p.label, 2f, false)
            }
        }

        on<MessageEvent.Chat> {
            if (text.noControlCodes.trim() != "[BOSS] Sadan: ENOUGH!" || DungeonUtils.floor?.floorNumber != 6) return@on
            giants = true
            pots = emptyArray()
        }
    }

    internal fun activePotCount(): Int = pots.size
    internal fun nextPotTicks(): Int = pots.minOfOrNull { it.ticks } ?: 0
    internal fun isGiantsPhase(): Boolean = giants
    internal fun resetForTest() = resetState()

    private fun resetState() {
        pots = emptyArray()
        giants = false
    }
}
