package adm.features.damage

import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Core
import adm.line.Encoder
import adm.line.Login
import adm.line.TextPlain
import adm.line.World
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.decoration.ArmorStand
import java.util.ArrayDeque

object DamageInfo : Feature("damageinfo") {
    val dpsHud by toggle("DPS HUD", false, moveable = true)
    val peakHit by toggle("Show peak hit", true)

    private val DMG_RE = Regex("""^[\d,]+(?:\.\d+)?([kmbKMB])?$""")
    private const val WINDOW_MS = 5_000L

    private val hits = ArrayDeque<Pair<Long, Long>>() // (ms, dmg)
    private val seenIds = HashSet<Int>()
    var peakDamage = 0L; private set

    fun reset() {
        hits.clear()
        seenIds.clear()
        peakDamage = 0L
    }

    fun parseDamageTag(raw: String): Long? {
        val clean = TextPlain.strip(raw).replace("✧", "").replace("✯", "").replace("❤", "").trim()
        val m = DMG_RE.matchEntire(clean) ?: return null
        val suffix = m.groupValues[1].uppercase()
        val numStr = clean.removeSuffix(m.groupValues[1]).replace(",", "")
        val base = numStr.toDoubleOrNull() ?: return null
        val mult = when (suffix) {
            "K" -> 1_000.0
            "M" -> 1_000_000.0
            "B" -> 1_000_000_000.0
            else -> 1.0
        }
        val v = (base * mult).toLong()
        return if (v > 0L) v else null
    }

    fun recordHit(dmg: Long, nowMs: Long = Core.ms) {
        if (dmg <= 0L) return
        hits.addLast(nowMs to dmg)
        if (dmg > peakDamage) peakDamage = dmg
        prune(nowMs)
    }

    fun dps(nowMs: Long = Core.ms): Long {
        prune(nowMs)
        var sum = 0L
        for ((_, d) in hits) sum += d
        return sum / (WINDOW_MS / 1000L)
    }

    private fun prune(nowMs: Long) {
        while (hits.isNotEmpty() && nowMs - hits.first.first > WINDOW_MS) {
            hits.removeFirst()
        }
    }

    fun formatCompact(v: Long): String = when {
        v >= 1_000_000_000L -> String.format("%.2fB", v / 1_000_000_000.0)
        v >= 1_000_000L -> String.format("%.2fM", v / 1_000_000.0)
        v >= 1_000L -> String.format("%.1fK", v / 1_000.0)
        else -> v.toString()
    }

    init {
        on<Login> { reset() }
        on<World> { reset() }
        tick {
            if (!Encoder.live) return@tick
            val level = Minecraft.getInstance().level ?: run {
                reset()
                return@tick
            }
            if (Core.tick % 4 != 0) return@tick
            val now = Core.ms
            prune(now)
            for (e in level.entitiesForRendering()) {
                if (e !is ArmorStand || e.id in seenIds) continue
                val name = e.customName?.string ?: continue
                val dmg = parseDamageTag(name) ?: continue
                seenIds += e.id
                recordHit(dmg, now)
            }
            if (seenIds.size > 4000) seenIds.clear()
        }

        hudElement(
            id = "dps",
            label = "DPS",
            phase = HudPhase.BOTH,
            x = 12,
            y = 280,
            enabledWhen = { dpsHud },
            stateHash = {
                val cur = dps()
                if (cur == 0L && peakDamage == 0L) 0L
                else HudEngine.mix(HudEngine.mix(0x55AA33CC11223344UL.toLong(), cur), peakDamage)
            },
        ) { c, example ->
            val l1 = if (example) "DPS: 14.2M" else "DPS: ${formatCompact(dps())}"
            c.text(l1, 0, 0, 0xFFFFAA55.toInt(), shadow = true)
            var w = c.width(l1)
            var h = c.line
            if (peakHit) {
                val l2 = if (example) "Peak: 68.4M" else "Peak: ${formatCompact(peakDamage)}"
                c.text(l2, 0, h, 0xFFFF5555.toInt(), shadow = true)
                w = maxOf(w, c.width(l2))
                h += c.line
            }
            w to h
        }
    }
}
