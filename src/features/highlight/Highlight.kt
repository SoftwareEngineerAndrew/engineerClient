package adm.features.highlight

import adm.kit.Feature
import adm.kit.WorldRender
import adm.line.Core
import adm.line.Encoder
import adm.line.TextPlain
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.skeleton.WitherSkeleton
import net.minecraft.world.entity.monster.zombie.Zombie

object Highlight : Feature("highlight") {
    val starredMobs by toggle("Starred mobs", true)
    val minibosses by toggle("Minibosses", true)
    val bats by toggle("Bats", true)
    val keys by toggle("Wither/Blood keys", true)
    val mimic by toggle("Mimic", true)

    private const val COL_STAR = 0xFFFFAA00.toInt()
    private const val COL_MINI = 0xFFFF5555.toInt()
    private const val COL_BAT = 0xFF55FF55.toInt()
    private const val COL_KEY = 0xFF55FFFF.toInt()
    private const val COL_MIMIC = 0xFFFF55FF.toInt()

    init {
        WorldRender.register(this) { ctx ->
            if (!Encoder.live || !Core.inDungeon || ecOn("highlight")) return@register
            val level = Minecraft.getInstance().level ?: return@register
            for (e in level.entitiesForRendering()) {
                if (bats && e is Bat) {
                    ctx.outlineBox(e.x - 0.35, e.y, e.z - 0.35, e.x + 0.35, e.y + 0.9, e.z + 0.35, COL_BAT)
                    continue
                }
                if (e is ArmorStand) {
                    val raw = e.customName?.string ?: continue
                    val name = TextPlain.strip(raw)
                    when {
                        keys && !ecOn("door highlight") && (name.contains("Wither Key") || name.contains("Blood Key")) -> {
                            ctx.outlineBox(e.x - 0.5, e.y + 0.5, e.z - 0.5, e.x + 0.5, e.y + 1.8, e.z + 0.5, COL_KEY, 3f)
                        }
                        starredMobs && raw.contains("✯") -> {
                            ctx.outlineBox(e.x - 0.45, e.y - 2.0, e.z - 0.45, e.x + 0.45, e.y, e.z + 0.45, COL_STAR)
                        }
                        minibosses && (
                            name.contains("Shadow Assassin") ||
                                name.contains("Lost Adventurer") ||
                                name.contains("Angry Archaeologist") ||
                                name.contains("King Midas")
                            ) -> {
                            ctx.outlineBox(e.x - 0.5, e.y - 2.0, e.z - 0.5, e.x + 0.5, e.y, e.z + 0.5, COL_MINI, 3f)
                        }
                    }
                    continue
                }
                if (mimic && (e is Zombie || e is WitherSkeleton)) {
                    val n = e.customName?.string?.let(TextPlain::strip).orEmpty()
                    if (n.contains("Mimic", ignoreCase = true)) {
                        ctx.outlineBox(e.x - 0.5, e.y, e.z - 0.5, e.x + 0.5, e.y + 1.9, e.z + 0.5, COL_MIMIC, 3f)
                    }
                }
            }
        }
    }
}
