package adm.ec.features.dungeon

import adm.ec.events.LevelEvent
import adm.ec.events.ParticleEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import net.minecraft.world.phys.Vec3
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

object MageBeam : Module(
    name = "Mage Beam",
    category = Category.DUNGEON,
    description = "Replaces noisy Mage beam particles with a clean 3D fading beam line.",
) {
    private val onlyCancelParticles = +BooleanSetting("Only Cancel Particles", false, desc = "Hides Mage beam particles without rendering the replacement beam.")
    private val lineWidth = +NumberSetting("Line Width", 3f, 1.0..10.0, 0.5, desc = "Thickness of the rendered beam line.").withDependency { !onlyCancelParticles.value }
    private val beamStartColor = +ColorSetting("Beam Start Color", Color(85, 255, 255, 0.95f), allowAlpha = true, desc = "Color at the origin of the beam.").withDependency { !onlyCancelParticles.value }
    private val beamEndColor = +ColorSetting("Beam End Color", Color(85, 170, 255, 0.35f), allowAlpha = true, desc = "Color at the tip of the beam.").withDependency { !onlyCancelParticles.value }
    private val beamTimeToFade = +NumberSetting("Beam Time To Fade", 0.6f, 0.1..5.0, 0.05, desc = "Duration in seconds before a rendered beam fades out.", unit = "s").withDependency { !onlyCancelParticles.value }

    private class BeamCluster(
        val points: MutableList<Vec3>,
        var createdAtMs: Long,
        var lastUpdatedMs: Long,
    )

    private val clusters = CopyOnWriteArrayList<BeamCluster>()
    private const val CLUSTER_WINDOW_MS = 120L
    private const val MAX_CLUSTER_POINTS = 64

    init {
        on<LevelEvent.Load> {
            clusters.clear()
        }
        on<LevelEvent.Unload> {
            clusters.clear()
        }

        on<ParticleEvent> {
            if (!DungeonUtils.inDungeons) return@on
            if (!isMageBeamParticle(type)) return@on
            cancel()
            if (onlyCancelParticles.value) return@on

            val now = System.currentTimeMillis()
            val last = clusters.lastOrNull()
            if (last != null) {
                synchronized(last.points) {
                    if (now - last.lastUpdatedMs <= CLUSTER_WINDOW_MS && last.points.size in 1 until MAX_CLUSTER_POINTS) {
                        val prev = last.points.last()
                        if (prev.distanceToSqr(pos) <= 9.0) {
                            last.points.add(pos)
                            last.lastUpdatedMs = now
                            return@on
                        }
                    }
                }
            }
            clusters.add(BeamCluster(mutableListOf(pos), now, now))
        }

        on<RenderExtractEvent> {
            if (!DungeonUtils.inDungeons || onlyCancelParticles.value || clusters.isEmpty()) return@on
            val now = System.currentTimeMillis()
            val fadeMs = (beamTimeToFade.value * 1000f).coerceAtLeast(100f)
            val width = lineWidth.value
            val startCol = beamStartColor.value
            val endCol = beamEndColor.value

            val expired = ArrayList<BeamCluster>()
            for (cluster in clusters) {
                val age = now - cluster.createdAtMs
                if (age >= fadeMs) {
                    expired.add(cluster)
                    continue
                }
                val pts = synchronized(cluster.points) { ArrayList(cluster.points) }
                if (pts.size < 2) continue
                val fadeFactor = (1f - age / fadeMs).coerceIn(0f, 1f)
                val segCount = pts.size - 1
                for (i in 0 until segCount) {
                    val t = if (segCount <= 1) 0f else i.toFloat() / segCount.toFloat()
                    val color = lerpColor(startCol, endCol, t, fadeFactor)
                    val a = pts[i]
                    val b = pts[i + 1]
                    context.line(a.x, a.y, a.z, b.x, b.y, b.z, color.rgba, lineWidth = width, depth = true)
                }
            }
            if (expired.isNotEmpty()) clusters.removeAll(expired.toSet())
        }
    }

    private fun isMageBeamParticle(particleType: String): Boolean {
        val lower = particleType.lowercase()
        return lower == "minecraft:enchanted_hit" || lower == "enchanted_hit" ||
            (lower.contains("crit") && lower.contains("magic"))
    }

    private fun lerpColor(a: Color, b: Color, t: Float, alphaScale: Float): Color {
        val k = t.coerceIn(0f, 1f)
        val r = (a.red + (b.red - a.red) * k).roundToInt().coerceIn(0, 255)
        val g = (a.green + (b.green - a.green) * k).roundToInt().coerceIn(0, 255)
        val bl = (a.blue + (b.blue - a.blue) * k).roundToInt().coerceIn(0, 255)
        val al = ((a.alpha + (b.alpha - a.alpha) * k) * alphaScale).roundToInt().coerceIn(0, 255)
        return Color(r, g, bl, al)
    }

    fun pushBeamSegment(start: Vec3, end: Vec3) {
        if (onlyCancelParticles.value) return
        val now = System.currentTimeMillis()
        clusters.add(BeamCluster(mutableListOf(start, end), now, now))
    }

    override fun onDisable() {
        clusters.clear()
    }
}
