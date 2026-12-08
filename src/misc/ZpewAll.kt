package com.engineerclient.misc

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.features.impl.render.Etherwarp
import com.adm.utils.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.*
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.*
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.Pose
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.*
import java.io.Writer
import java.nio.file.*
import java.util.*
import kotlin.collections.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.*

object LegitZpew : Module("Legit Zpew", null, Category.DUNGEON, "Zero ping camera: your view jumps to where a teleport lands as you click.") {
    val etherwarp by BooleanSetting("Etherwarp", true, desc = "Sneaking etherwarps.")
    val etherwarpSound by BooleanSetting("0 Ping Etherwarp Sound", true, desc = "The etherwarp sound plays as your camera warps, not when the server's arrives.").withDependency { etherwarp }
    val aotv by BooleanSetting("AOTE / AOTV", true, desc = "Aspect of the End and Aspect of the Void teleports (unsneaked).")
    val aotvSound by BooleanSetting("0 Ping AOTV Sound", true, desc = "The teleport sound plays as your camera teleports, not when the server's arrives.").withDependency { aotv }
    val hyperion by BooleanSetting("Hyperion", true, desc = "Wither Impact teleports: Hyperion, Valkyrie, Astraea, Scylla, Necron's Blade with all three scrolls.")
    val hyperionSound by BooleanSetting("0 Ping Hyperion Sound", true, desc = "The teleport and Implosion sounds play as your camera teleports, not when the server's arrive.").withDependency { hyperion }
    val inPuzzles by BooleanSetting("In Puzzles", false, desc = "Also in puzzle rooms, except ones you can't teleport in.")
    val debug by BooleanSetting("Debug Log", false, desc = "Writes every click, teleport and camera jump to config/engineerclient/zpew-debug.log, for checking the predictions.")
    val capture by BooleanSetting("Capture Misses", false, desc = "When a prediction is wrong (warps where the server refuses, lands elsewhere, or refuses where the server warps), saves the click and the blocks around it to config/engineerclient/zpew-misses.txt, to fix the law from.")
    val captureHits by BooleanSetting("Capture Hits", false, desc = "Also saves every right prediction to zpew-misses.txt.").withDependency { capture }
}
object EtherSound {
    enum class Kind { ETHER, AOTV, HYPE }
    private enum class Server(val matches: (ClientboundSoundPacket) -> Boolean) {
        DRAGON({ it.sound.value() == SoundEvents.ENDER_DRAGON_HURT && abs(it.pitch - 34f / 63f) <= 0.01f }),
        TELEPORT({ it.sound.value() == SoundEvents.ENDERMAN_TELEPORT && it.volume == 1f && it.pitch == 1f }),
        EXPLODE({ it.sound.value() == SoundEvents.GENERIC_EXPLODE.value() && it.volume == 1f && it.pitch == 1f }),
    }
    private val owed = Server.entries.associateWith { ArrayDeque<Long>() }
    private fun owe(s: Server, at: Long) = synchronized(owed) { owed.getValue(s).addLast(at) }
    fun played(kind: Kind = Kind.ETHER) {
        val now = System.currentTimeMillis()
        when (kind) {
            Kind.ETHER -> {
                try {
                    val core = if (Etherwarp.enabled && Etherwarp::class.java.getMethod("access\$getSounds", Etherwarp::class.java).invoke(null, Etherwarp) as Boolean)
                        @Suppress("UNCHECKED_CAST") ((Etherwarp::class.java.getMethod("access\$getSoundSettings\$p").invoke(null) as? () -> Any?)?.invoke() as? Triple<String, Float, Float>) else null
                    if (core != null) playSoundSettings(core) else playSoundAtPlayer(SoundEvents.ENDER_DRAGON_HURT, 1f, 34f / 63f)
                } catch (_: Throwable) { playSoundAtPlayer(SoundEvents.ENDER_DRAGON_HURT, 1f, 34f / 63f) }
                owe(Server.DRAGON, now)
            }
            Kind.AOTV -> { if (!com.engineerclient.visual.Sounds.mutesAotv()) playSoundAtPlayer(SoundEvents.ENDERMAN_TELEPORT, 1f, 1f); owe(Server.TELEPORT, now) }
            Kind.HYPE -> { playSoundAtPlayer(SoundEvents.ENDERMAN_TELEPORT, 1f, 1f); if (!com.engineerclient.visual.Sounds.mutesHype()) playSoundAtPlayer(SoundEvents.GENERIC_EXPLODE.value(), 1f, 1f); owe(Server.TELEPORT, now); owe(Server.EXPLODE, now) }
        }
    }
    fun clear() = synchronized(owed) { owed.values.forEach { it.clear() } }
    @JvmStatic fun swallow(packet: ClientboundSoundPacket): Boolean {
        val s = Server.entries.firstOrNull { it.matches(packet) } ?: return false; val now = System.currentTimeMillis()
        synchronized(owed) { val q = owed.getValue(s); while (q.isNotEmpty() && now - q.first() > 3000L) q.removeFirst(); return q.removeFirstOrNull() != null }
    }
}
class ZpewQueue<C>(private val predict: (from: DoubleArray, click: C) -> DoubleArray?) {
    private class Waiting<C>(val click: C, val tick: Long, val wall: Long, var counts: Boolean, var from: DoubleArray, val ms: Long = System.currentTimeMillis()) { var blockedAt = -1L }
    private val waiting = ArrayDeque<Waiting<C>>(); private var lastTeleportTick = -1L
    var camera: DoubleArray? = null; private set; val isEmpty get() = waiting.isEmpty(); var onDrop: ((C) -> Unit)? = null
    var lastMatch = -1; private set; var lastExpected: DoubleArray? = null; private set; var lastAnswered: C? = null; private set
    private val answers = ArrayDeque<Long>(); val answerMs: Long? get() = if (answers.size < 5) null else answers.sorted()[answers.size / 2]
    val p95AnswerMs: Long? get() = if (answers.size < 5) null else answers.sorted()[((answers.size - 1) * 95) / 100]
    val size get() = waiting.size
    fun synced(to: DoubleArray) { if (waiting.isNotEmpty()) { for (w in waiting) w.from = to; rechain() } }
    fun matches(to: DoubleArray) = answers(to) >= 0
    fun oldestCounting(): C? = waiting.firstOrNull { it.counts }?.click
    private fun answers(to: DoubleArray): Int {
        var pos: DoubleArray? = null
        for ((i, w) in waiting.withIndex()) {
            val own = predict(w.from, w.click); val chained = pos?.let { predict(it, w.click) }
            if (same(own, to) || same(chained, to)) return i
            if (w.counts) (if (pos == null) own else chained)?.let { pos = it }
        }
        return -1
    }
    fun click(click: C, tick: Long, player: DoubleArray, counts: Boolean, wall: Long = tick) { waiting.addLast(Waiting(click, tick, wall, counts, player)); rechain() }
    fun teleport(to: DoubleArray, tick: Long): Boolean {
        lastTeleportTick = tick; if (waiting.isEmpty()) return false
        var i = answers(to); lastMatch = i; lastExpected = waiting.firstOrNull { it.counts }?.let { predict(it.from, it.click) }
        if (i >= 0) { answers.addLast(System.currentTimeMillis() - waiting[i].ms); if (answers.size > 20) answers.removeFirst() }
        if (i < 0) i = waiting.indexOfFirst { it.counts }; lastAnswered = waiting.getOrNull(i)?.click
        repeat(i + 1) { waiting.removeFirst() }; for (w in waiting) w.from = to; rechain(); return true
    }
    fun blocked(tick: Long) { if (lastTeleportTick != tick) waiting.firstOrNull { it.counts && it.blockedAt < 0 }?.blockedAt = tick }
    fun settleBlocked(tick: Long): Boolean {
        val i = waiting.indexOfFirst { it.counts }; if (i < 0) return false
        val w = waiting[i]; if (w.blockedAt < 0 || tick - w.blockedAt <= 2) return false
        waiting.removeAt(i); rechain(); return true
    }
    fun refuse() { val i = waiting.indexOfFirst { it.counts }; if (i >= 0) { waiting.removeAt(i); rechain() } }
    fun expire(tick: Long, wall: Long, now: Long, limitMs: Long, hardLimitMs: Long = 1000L): Boolean {
        var changed = false; val effHard = maxOf(hardLimitMs, limitMs)
        for (w in waiting) if (w.counts) { val e = now - w.ms; if ((e >= limitMs && tick - w.tick >= 3L) || e >= effHard) { w.counts = false; changed = true } }
        while (waiting.isNotEmpty() && (tick - waiting.first().tick >= KEEP || wall - waiting.first().wall >= HARD + KEEP)) {
            val w = waiting.removeFirst(); if (!w.counts) onDrop?.invoke(w.click)
        }
        if (!changed) return false; rechain(); return true
    }
    fun clear() { waiting.clear(); camera = null }
    private fun rechain() { var pos: DoubleArray? = null; for (w in waiting) if (w.counts) predict(pos ?: w.from, w.click)?.let { pos = it }; camera = pos }
    private fun same(a: DoubleArray?, b: DoubleArray) = a != null && (0..2).all { abs(a[it] - b[it]) < 1e-6 }
    companion object {
        const val KEEP = 60; const val HARD = 200
        @JvmStatic fun isCenteredTeleportLanding(x: Double, y: Double, z: Double): Boolean {
            if (abs(x - floor(x) - 0.5) > 1e-4 || abs(z - floor(z) - 0.5) > 1e-4) return false
            val fy = y - floor(y); return fy < 1e-4 || fy > 1.0 - 1e-4 || abs(fy - 0.05) < 1e-4
        }
    }
}
object TeleportLaw {
    const val STAND_EYE = 1.62; const val SNEAK_EYE = 1.27; const val SWIM_EYE = 0.4
    interface Cells {
        fun id(x: Int, y: Int, z: Int): String; fun top(x: Int, y: Int, z: Int): Double
        fun boxes(x: Int, y: Int, z: Int): List<DoubleArray> = top(x, y, z).let { if (it > 0.0) listOf(doubleArrayOf(0.0, 0.0, 0.0, 1.0, it, 1.0)) else emptyList() }
    }
    private fun box(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double) = doubleArrayOf(x0, y0, z0, x1, y1, z1)
    private val FULL = listOf(box(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
    private val HALF = mapOf("north" to box(0.0, 0.0, 0.0, 1.0, 1.0, 0.5), "south" to box(0.0, 0.0, 0.5, 1.0, 1.0, 1.0), "west" to box(0.0, 0.0, 0.0, 0.5, 1.0, 1.0), "east" to box(0.5, 0.0, 0.0, 1.0, 1.0, 1.0))
    private val LEFT = mapOf("north" to "west", "west" to "south", "south" to "east", "east" to "north")
    private val OPP = mapOf("north" to "south", "south" to "north", "east" to "west", "west" to "east")
    private fun inter(a: DoubleArray, b: DoubleArray) = DoubleArray(6) { if (it < 3) max(a[it], b[it]) else min(a[it], b[it]) }
    fun shapes(id: String, prop: (String) -> String?): List<DoubleArray> {
        if (!isSolid(id)) return emptyList()
        fun on(k: String) = prop(k).let { it != null && it != "none" && it != "false" }
        return when {
            id.endsWith("_slab") -> when (prop("type")) { "double" -> FULL; "top" -> listOf(box(0.0, 0.5, 0.0, 1.0, 1.0, 1.0)); else -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0)) }
            id.endsWith("_stairs") -> {
                val top = prop("half") == "top"; val slab = if (top) box(0.0, 0.5, 0.0, 1.0, 1.0, 1.0) else box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0)
                val f = prop("facing") ?: "north"; val l = LEFT.getValue(f); val r = OPP.getValue(l); val h = HALF.getValue(f)
                val up = when (prop("shape")) { "outer_left" -> listOf(inter(h, HALF.getValue(l))); "outer_right" -> listOf(inter(h, HALF.getValue(r))); "inner_left" -> listOf(h, inter(HALF.getValue(OPP.getValue(f)), HALF.getValue(l))); "inner_right" -> listOf(h, inter(HALF.getValue(OPP.getValue(f)), HALF.getValue(r))); else -> listOf(h) }
                listOf(slab) + up.map { it.copyOf().also { b -> b[1] = if (top) 0.0 else 0.5; b[4] = if (top) 0.5 else 1.0 } }
            }
            id.endsWith("_wall") -> {
                val n = on("north"); val s = on("south"); val w = on("west"); val e = on("east")
                var x0 = 0.25; var x1 = 0.75; var z0 = 0.25; var z1 = 0.75
                if (n) z0 = 0.0; if (s) z1 = 1.0; if (w) x0 = 0.0; if (e) x1 = 1.0
                if (n && s && !w && !e) { x0 = 0.3125; x1 = 0.6875 } else if (!n && !s && w && e) { z0 = 0.3125; z1 = 0.6875 }
                listOf(box(x0, 0.0, z0, x1, 1.5, z1))
            }
            id.endsWith("_fence") -> mutableListOf(box(0.375, 0.0, 0.375, 0.625, 1.5, 0.625)).apply {
                val n = on("north"); val s = on("south"); val w = on("west"); val e = on("east")
                if (n || s) this += box(0.375, 0.0, if (n) 0.0 else 0.375, 0.625, 1.5, if (s) 1.0 else 0.625)
                if (w || e) this += box(if (w) 0.0 else 0.375, 0.0, 0.375, if (e) 1.0 else 0.625, 1.5, 0.625)
            }
            id.endsWith("_fence_gate") -> when { prop("open") == "true" -> emptyList(); prop("facing") == "north" || prop("facing") == "south" -> listOf(box(0.0, 0.0, 0.375, 1.0, 1.5, 0.625)); else -> listOf(box(0.375, 0.0, 0.0, 0.625, 1.5, 1.0)) }
            id == "iron_bars" || id.endsWith("glass_pane") -> mutableListOf<DoubleArray>().apply {
                val n = on("north"); val s = on("south"); val w = on("west"); val e = on("east"); val any = n || s || w || e
                if ((!w || !e) && any) { if (w) this += box(0.0, 0.0, 0.4375, 0.5, 1.0, 0.5625) else if (e) this += box(0.5, 0.0, 0.4375, 1.0, 1.0, 0.5625) } else this += box(0.0, 0.0, 0.4375, 1.0, 1.0, 0.5625)
                if ((!n || !s) && any) { if (n) this += box(0.4375, 0.0, 0.0, 0.5625, 1.0, 0.5) else if (s) this += box(0.4375, 0.0, 0.5, 0.5625, 1.0, 1.0) } else this += box(0.4375, 0.0, 0.0, 0.5625, 1.0, 1.0)
            }
            id.endsWith("_trapdoor") -> listOf(if (prop("open") == "true") when (prop("facing")) { "north" -> box(0.0, 0.0, 0.8125, 1.0, 1.0, 1.0); "south" -> box(0.0, 0.0, 0.0, 1.0, 1.0, 0.1875); "west" -> box(0.8125, 0.0, 0.0, 1.0, 1.0, 1.0); else -> box(0.0, 0.0, 0.0, 0.1875, 1.0, 1.0) } else if (prop("half") == "top") box(0.0, 0.8125, 0.0, 1.0, 1.0, 1.0) else box(0.0, 0.0, 0.0, 1.0, 0.1875, 1.0))
            id.endsWith("_door") -> {
                val t = 0.1875; val r = prop("hinge") == "right"; val f = prop("facing")
                listOf(if (prop("open") != "true") when (f) { "east" -> box(0.0, 0.0, 0.0, t, 1.0, 1.0); "west" -> box(1 - t, 0.0, 0.0, 1.0, 1.0, 1.0); "south" -> box(0.0, 0.0, 0.0, 1.0, 1.0, t); else -> box(0.0, 0.0, 1 - t, 1.0, 1.0, 1.0) }
                else when (f) { "east" -> if (r) box(0.0, 0.0, 1 - t, 1.0, 1.0, 1.0) else box(0.0, 0.0, 0.0, 1.0, 1.0, t); "west" -> if (r) box(0.0, 0.0, 0.0, 1.0, 1.0, t) else box(0.0, 0.0, 1 - t, 1.0, 1.0, 1.0); "south" -> if (r) box(0.0, 0.0, 0.0, t, 1.0, 1.0) else box(1 - t, 0.0, 0.0, 1.0, 1.0, 1.0); else -> if (r) box(1 - t, 0.0, 0.0, 1.0, 1.0, 1.0) else box(0.0, 0.0, 0.0, t, 1.0, 1.0) })
            }
            (flags(id) and 16) != 0 -> listOf(box(0.0625, 0.0, 0.0625, 0.9375, 0.875, 0.9375))
            id == "hopper" || id == "cauldron" || id == "water_cauldron" || id == "lava_cauldron" -> listOf(box(0.0, 0.0, 0.0, 1.0, if (id == "hopper") 0.625 else 0.3125, 1.0), box(0.0, 0.0, 0.0, 0.125, 1.0, 1.0), box(0.0, 0.0, 0.0, 1.0, 1.0, 0.125), box(0.875, 0.0, 0.0, 1.0, 1.0, 1.0), box(0.0, 0.0, 0.875, 1.0, 1.0, 1.0))
            id.endsWith("anvil") -> listOf(if (prop("facing") == "east" || prop("facing") == "west") box(0.0, 0.0, 0.125, 1.0, 1.0, 0.875) else box(0.125, 0.0, 0.0, 0.875, 1.0, 1.0))
            id == "end_portal_frame" -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.8125, 1.0)) + (if (prop("eye") == "true") listOf(box(0.3125, 0.8125, 0.3125, 0.6875, 1.0, 0.6875)) else emptyList())
            id == "enchanting_table" -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.75, 1.0)); id.endsWith("daylight_detector") -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.375, 1.0))
            id == "brewing_stand" -> listOf(box(0.4375, 0.0, 0.4375, 0.5625, 0.875, 0.5625), box(0.0, 0.0, 0.0, 1.0, 0.125, 1.0))
            id == "cake" -> listOf(box(0.0625 + 0.125 * (prop("bites")?.toIntOrNull() ?: 0), 0.0, 0.0625, 0.9375, 0.5, 0.9375))
            id.endsWith("_bed") -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.5625, 1.0)); id == "soul_sand" -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.875, 1.0))
            id == "dragon_egg" -> listOf(box(0.0625, 0.0, 0.0625, 0.9375, 1.0, 0.9375)); id == "cactus" -> listOf(box(0.0625, 0.0, 0.0625, 0.9375, 0.9375, 0.9375))
            id == "cobweb" || id.endsWith("_sign") || id.endsWith("_banner") || id.endsWith("_pressure_plate") || id == "moving_piston" -> emptyList(); else -> FULL
        }
    }
    fun look(yaw: Float, pitch: Float): DoubleArray { val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble()); return doubleArrayOf(-sin(y) * cos(p), -sin(p), cos(y) * cos(p)) }
    fun blink(fx: Double, fy: Double, fz: Double, yaw: Float, pitch: Float, sneaking: Boolean, distance: Int, w: Cells, eye: Double? = null): DoubleArray? {
        val d = look(yaw, pitch); val ey = fy + (eye ?: if (sneaking) SNEAK_EYE else STAND_EYE)
        fun solid(x: Int, y: Int, z: Int) = isSolid(w.id(x, y, z))
        fun tall(x: Int, y: Int, z: Int) = w.top(x, y - 1, z) > 1.0
        var land: DoubleArray? = null
        for (i in 1..distance) {
            if (lineHits(fx + d[0] * (i - 1), ey + d[1] * (i - 1), fz + d[2] * (i - 1), fx + d[0] * i, ey + d[1] * i, fz + d[2] * i, w)) break
            val x = floor(fx + d[0] * i).toInt(); val y = floor(ey + d[1] * i).toInt(); val z = floor(fz + d[2] * i).toInt()
            if (solid(x, y, z) || tall(x, y, z)) break
            val f = if (solid(x, y - 1, z) || tall(x, y - 1, z)) y else y - 1
            if (solid(x, f, z) || tall(x, f, z) || solid(x, f + 1, z)) continue
            land = doubleArrayOf(x + 0.5, f.toDouble(), z + 0.5)
        }
        val to = land ?: return null
        if (to[0] == floor(fx) + 0.5 && to[2] == floor(fz) + 0.5) { val dy = to[1] - fy; if (if (dy >= 0) dy < 1.5 else -dy < 0.55) return null }
        return to
    }
    private fun lineHits(ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double, w: Cells): Boolean {
        val sx = bx - ax; val sy = by - ay; val sz = bz - az
        for (x in floor(min(ax, bx)).toInt()..floor(max(ax, bx)).toInt())
            for (y in floor(min(ay, by)).toInt()..floor(max(ay, by)).toInt())
                for (z in floor(min(az, bz)).toInt()..floor(max(az, bz)).toInt()) {
                    if (!isSolid(w.id(x, y, z))) continue
                    for (k in w.boxes(x, y, z)) {
                        var t0 = 0.0; var t1 = 1.0
                        fun slab(a: Double, s: Double, lo: Double, hi: Double) = if (abs(s) < 1e-9) a >= lo && a <= hi else { val u = (lo - a) / s; val v = (hi - a) / s; t0 = max(t0, min(u, v)); t1 = min(t1, max(u, v)); t0 < t1 }
                        if (slab(ax, sx, x + k[0], x + k[3]) && slab(ay, sy, y + k[1], y + k[4]) && slab(az, sz, z + k[2], z + k[5])) return true
                    }
                }
        return false
    }
    fun etherwarp(fx: Double, fy: Double, fz: Double, yaw: Float, pitch: Float, distance: Double, w: Cells, eye: Double = SNEAK_EYE): DoubleArray? {
        val d = look(yaw, pitch); val e = doubleArrayOf(fx, fy + eye, fz); val c = IntArray(3) { floor(e[it]).toInt() }; val s = IntArray(3) { sign(d[it]).toInt() }
        val inv = DoubleArray(3) { if (d[it] != 0.0) abs(1 / d[it]) else Double.POSITIVE_INFINITY }
        val tn = DoubleArray(3) { k -> if (s[k] > 0) (c[k] + 1 - e[k]) * inv[k] else if (s[k] < 0) (e[k] - c[k]) * inv[k] else Double.POSITIVE_INFINITY }
        var hit = false
        while (true) {
            val k = if (tn[0] < tn[1]) (if (tn[0] < tn[2]) 0 else 2) else (if (tn[1] < tn[2]) 1 else 2)
            if (tn[k] > distance) break; c[k] += s[k]; tn[k] += inv[k]
            val f = flags(w.id(c[0], c[1], c[2])); if (((f and 2) != 0 || w.top(c[0], c[1], c[2]) > 0.0) && (f and 4) == 0) { hit = true; break }
        }
        if (!hit || (flags(w.id(c[0], c[1], c[2])) and 8) != 0) return null
        val f = if (w.top(c[0], c[1], c[2]) > 1.0) c[1] + 2 else c[1] + 1
        if (w.top(c[0], f, c[2]) > 0.0 || w.top(c[0], f + 1, c[2]) > 0.0) return null
        return doubleArrayOf(c[0] + 0.5, f + 0.05, c[2] + 0.5)
    }
    private val STOPS_ANYWAY = Regex("_sign$|_banner$|^tripwire_hook$|_pressure_plate$"); private val NEVER_STOPS = Regex("(_head|_skull)$|^ladder$|^(flower_pot|potted_)|_button$|^lever$")
    private val NO_FLOOR = Regex("_sign$|^tripwire_hook$"); private val CHEST = Regex("^(chest|trapped_chest|ender_chest)$")
    private val NOT_SOLID = arrayOf(Regex("^(air|cave_air|void_air|water|lava|fire|soul_fire|nether_portal|end_portal|end_gateway)$"), Regex("(^|_)(torch|wall_torch)$"), Regex("^lever$"), Regex("_button$"), Regex("(^|_)rail$"), Regex("^redstone_wire$"), Regex("^tripwire(_hook)?$"), Regex("^ladder$"), Regex("(_head|_skull|_wall_head|_wall_skull)$"), Regex("^(flower_pot|potted_.*)$"), Regex("^(repeater|comparator)$"), Regex("_carpet$"), Regex("^snow$"), Regex("^vine$"), Regex("^(short_grass|tall_grass|grass|fern|large_fern|dead_bush|dandelion|poppy|blue_orchid|allium|azure_bluet|.*_tulip|oxeye_daisy|sunflower|lilac|rose_bush|peony|brown_mushroom|red_mushroom|wheat|carrots|potatoes|sugar_cane|lily_pad|.*_sapling|nether_wart|melon_stem|pumpkin_stem|attached_.*_stem|cocoa)$"))
    private val FLAGS = ConcurrentHashMap<String, Int>()
    fun isSolid(blockId: String) = (flags(blockId) and 1) != 0
    private fun flags(id: String): Int = FLAGS[id] ?: FLAGS.getOrPut(id) {
        (if (NOT_SOLID.none { it.containsMatchIn(id) }) 1 else 0) or (if (STOPS_ANYWAY.containsMatchIn(id)) 2 else 0) or
            (if (NEVER_STOPS.containsMatchIn(id)) 4 else 0) or (if (NO_FLOOR.containsMatchIn(id)) 8 else 0) or (if (CHEST.containsMatchIn(id)) 16 else 0)
    }
}
object Zpew {
    private val enabled get() = LegitZpew.enabled; private val debug get() = LegitZpew.debug; private val capture get() = LegitZpew.capture
    private var lastTeleportMs = 0L; private var wasEnabled = false; private var logOut: Writer? = null; private val startMs = System.currentTimeMillis()
    private val started = Collections.synchronizedSet(HashSet<Path>())
    private fun log(line: String) {
        if (!debug || !com.engineerclient.adr.ADR.onHypixel()) return
        val text = "${System.currentTimeMillis() - startMs} t=$ticks st=${serverTicks.get()} $line\n"
        val path = mc.gameDirectory.toPath().resolve("config/engineerclient/zpew-debug.log")
        DiskWrites.write { try { (logOut ?: path.also(::fresh).let { Files.newBufferedWriter(it, StandardOpenOption.CREATE, StandardOpenOption.APPEND) }.also { logOut = it }).apply { write(text); flush() } } catch (_: Throwable) {} }
    }
    private fun fresh(path: Path) { if (started.add(path)) { Files.createDirectories(path.parent); if (Files.exists(path)) Files.move(path, path.resolveSibling(path.fileName.toString().let { it.substringBeforeLast('.') + ".old." + it.substringAfterLast('.') }), StandardCopyOption.REPLACE_EXISTING) } }
    private fun fmt(p: DoubleArray?) = p?.joinToString(",") { "%.3f".format(it) } ?: "-"; private fun fmt(p: Vec3?) = p?.let { "%.3f,%.3f,%.3f".format(it.x, it.y, it.z) } ?: "-"
    private class Click(val ether: Boolean, val yaw: Float, val pitch: Float, val sneaking: Boolean, val distance: Double, val witherImpact: Boolean = false, val swimming: Boolean = false) {
        val eye get() = if (swimming) TeleportLaw.SWIM_EYE else if (ether || sneaking) TeleportLaw.SNEAK_EYE else TeleportLaw.STAND_EYE
        var from: DoubleArray? = null; var predicted: DoubleArray? = null; var cells: String? = null; var player: DoubleArray? = null; var sinceTeleport = -1L; var own = "-"; var block = "-"
    }
    private val queue = ZpewQueue<Click>(::land); @Volatile private var camera: Vec3? = null
    private var ticks = 0L; private var lastTpTick = -1L; private var lastSneakStartTick = -100L; private var wasSneaking = false
    private val serverTicks = AtomicLong(); private var lastWitherImpactTick = -10L; private var lastWitherImpactMs = 0L
    private var moveYaw = Float.NaN; private var movePitch = Float.NaN; private var lastSentX = Double.NaN; private var lastSentY = Double.NaN; private var lastSentZ = Double.NaN
    private var blockClick: Boolean? = null; private var clickedBlockPos: BlockPos? = null; private var clickedBlock = "-"; private var before: DoubleArray? = null
    private val WITHER_BLADES = setOf("NECRON_BLADE", "SCYLLA", "HYPERION", "VALKYRIE", "ASTRAEA")
    val ACTS = Regex("^(chest|trapped_chest|ender_chest|lever|barrier)$|_button$|_sign$|_fence_gate$|(_head|_skull)$")
    private val NO_TELEPORT = setOf("Teleport Maze", "Boulder")
    private val REFUSALS = arrayOf("You cannot use abilities in this room!", "You cannot do that in this room!", "A mystical force in this room prevents you from using that ability!")
    private val SHAPES = IdentityHashMap<BlockState, List<DoubleArray>>()
    @JvmStatic fun cameraPos(): Vec3? = com.adm.features.impl.dungeon.LeapMenu.visualPos() ?: if (enabled) camera else null
    @JvmStatic fun beforeTeleport(x: Double, y: Double, z: Double) { before = doubleArrayOf(x, y, z) }
    internal fun isMovementSync(tp: DoubleArray, was: DoubleArray) = (0..2).sumOf { (tp[it] - was[it]).let { d -> d * d } }.let { d2 -> d2 < 36.0 && (d2 < 1e-4 || !ZpewQueue.isCenteredTeleportLanding(tp[0], tp[1], tp[2])) }
    internal fun inServerReach(ox: Double, oy: Double, oz: Double, eye: Double, b: BlockPos, maxReach: Double = 4.5) = (ox.coerceIn(b.x.toDouble(), b.x + 1.0) - ox).let { dx -> (oy + eye).let { ey -> ey.coerceIn(b.y.toDouble(), b.y + 1.0) - ey }.let { dy -> (oz.coerceIn(b.z.toDouble(), b.z + 1.0) - oz).let { dz -> dx * dx + dy * dy + dz * dz <= maxReach * maxReach } } }
    internal fun canRecastWitherImpact(ticks: Long, lastTick: Long, nowMs: Long, lastMs: Long) = (ticks - lastTick >= 2L) && (nowMs - lastMs >= 85L)
    internal fun tileIndex(coord: Double): Int = Math.floorDiv(floor(coord).toInt() + 200, 32)
    internal fun useMoveLook(effectiveBlockClick: Boolean?, moveYaw: Float, onTpTick: Boolean, movedFromCamera: Boolean): Boolean =
        effectiveBlockClick == false && !moveYaw.isNaN() && !onTpTick && !movedFromCamera
    private fun lastSentPos(p: net.minecraft.client.player.LocalPlayer) = if (!lastSentX.isNaN() && !lastSentY.isNaN() && !lastSentZ.isNaN()) doubleArrayOf(lastSentX, lastSentY, lastSentZ) else doubleArrayOf(p.x, p.y, p.z)
    @JvmStatic fun onTeleportApplied(x: Double, y: Double, z: Double) {
        lastSentX = x; lastSentY = y; lastSentZ = z; lastTpTick = ticks; val waited = queue.size; val was = before.also { before = null }; val tp = doubleArrayOf(x, y, z)
        if (was != null && !queue.isEmpty && !queue.matches(tp) && isMovementSync(tp, was)) { log("SYNC to=${fmt(tp)} was=${fmt(was)} waiting=$waited"); queue.synced(tp); sync("server-sync"); return }
        val oldest = queue.oldestCounting()
        if (queue.teleport(tp, ticks)) {
            if (queue.lastMatch < 0 && oldest != null) miss(if (queue.lastExpected == null) "law-refused" else "wrong-landing", oldest, queue.lastExpected, tp)
            val e = queue.lastExpected; val off = e?.let { sqrt((it[0] - x) * (it[0] - x) + (it[1] - y) * (it[1] - y) + (it[2] - z) * (it[2] - z)) }
            if (LegitZpew.captureHits && queue.lastMatch >= 0) queue.lastAnswered?.let { miss("hit", it, tp, tp) }
            lastTeleportMs = System.currentTimeMillis(); log("TP to=${fmt(tp)} expected=${fmt(e)} off=${off?.let { "%.3f".format(it) } ?: "-"} match=${queue.lastMatch} waiting=$waited left=${queue.size}"); sync("tp")
        } else log("TP-UNASKED to=${fmt(tp)}")
    }
    private fun sync(why: String = "") {
        val old = camera; camera = queue.camera?.let { Vec3(it[0], it[1], it[2]) }
        if (debug) { val p = mc.player?.position(); val a = old ?: p; val b = camera ?: p; log("CAM $why ${fmt(old)} -> ${fmt(camera)} player=${fmt(p)} jump=${"%.3f".format(if (a != null && b != null) a.distanceTo(b) else 0.0)}") }
    }
    private fun miss(kind: String, c: Click, predicted: DoubleArray?, actual: DoubleArray?) {
        if (!capture || !com.engineerclient.adr.ADR.onHypixel()) return
        val from = c.from ?: return; val cells = c.cells ?: return; val f = mc.gameDirectory.toPath().resolve("config/engineerclient/zpew-misses.txt")
        fun p(a: DoubleArray?) = a?.joinToString(",") { it.toString() } ?: "-"
        val line = "$kind\t${if (c.ether) "ether" else "blink"}\t${c.sneaking}\t${c.distance}\t${p(from)}\t${c.yaw} ${c.pitch}\t${p(predicted)}\t${p(actual)}\t$cells\t${c.sinceTeleport}\t${p(c.player)}\t${c.own}\t${c.block}\n"
        if (kind != "hit") mc.player?.sendSystemMessage(Component.literal("§7Legit Zpew: saved a $kind miss to zpew-misses.txt"))
        DiskWrites.write { try { fresh(f); Files.writeString(f, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND) } catch (_: Throwable) {} }
    }
    private fun snapshot(from: DoubleArray, c: Click): String? {
        val level = mc.level ?: return null; val look = TeleportLaw.look(c.yaw, c.pitch); val ey = from[1] + c.eye
        val seen = HashSet<Long>(); val out = StringBuilder(); val pos = BlockPos.MutableBlockPos(); val cells = LevelCells(level); var t = 0.0
        while (t <= c.distance + 1.5) {
            val bx = floor(from[0] + look[0] * t).toInt(); val by = floor(ey + look[1] * t).toInt(); val bz = floor(from[2] + look[2] * t).toInt()
            for (dx in -1..1) for (dz in -1..1) for (dy in -2..3) {
                val x = bx + dx; val y = by + dy; val z = bz + dz; if (!seen.add(BlockPos.asLong(x, y, z))) continue
                val st = level.getBlockState(pos.set(x, y, z)); if (st.isAir) continue; if (out.isNotEmpty()) out.append(';')
                val s = st.toString(); out.append("$x $y $z ${cells.id(x, y, z)} ${cells.top(x, y, z)} ${s.substringAfter('{').substringBefore('}')}${s.substringAfter('}', "")}")
            }
            t += 0.25
        }
        return out.toString()
    }
    private fun reset() { queue.clear(); camera = null; lastWitherImpactTick = -10L; lastWitherImpactMs = 0L; lastSentX = Double.NaN; lastSentY = Double.NaN; lastSentZ = Double.NaN; lastTpTick = -1L; lastSneakStartTick = -100L; wasSneaking = false; blockClick = null; clickedBlockPos = null; clickedBlock = "-" }
    private fun live() = enabled.also { if (wasEnabled && !it) reset(); wasEnabled = it }
    private class LevelCells(val level: ClientLevel) : TeleportLaw.Cells {
        private val pos = BlockPos.MutableBlockPos()
        override fun id(x: Int, y: Int, z: Int) = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos.set(x, y, z)).block).path
        override fun top(x: Int, y: Int, z: Int) = level.getBlockState(pos.set(x, y, z)).getCollisionShape(level, pos).let { if (it.isEmpty) 0.0 else it.max(Direction.Axis.Y) }
        override fun boxes(x: Int, y: Int, z: Int) = level.getBlockState(pos.set(x, y, z)).let { st ->
            SHAPES.getOrPut(st) { val props = HashMap<String, String>(); st.values.forEach { props[it.property().name] = it.valueName() }; TeleportLaw.shapes(BuiltInRegistries.BLOCK.getKey(st.block).path) { props[it] } }
        }
    }
    private fun land(from: DoubleArray, c: Click): DoubleArray? {
        val cells = LevelCells(mc.level ?: return null); if (nearRoom(from) { it.type == RoomType.TRAP || it.data?.name in NO_TELEPORT }) return null
        val to = if (c.ether) TeleportLaw.etherwarp(from[0], from[1], from[2], c.yaw, c.pitch, c.distance, cells, c.eye) else TeleportLaw.blink(from[0], from[1], from[2], c.yaw, c.pitch, c.sneaking, c.distance.toInt(), cells, c.eye)
        return to?.takeUnless { nearRoom(it) { r -> r.data?.name in NO_TELEPORT } }
    }
    private fun nearRoom(p: DoubleArray, test: (DungeonRoom) -> Boolean): Boolean {
        val tx = tileIndex(p[0]); val tz = tileIndex(p[2])
        return DungeonScan.rooms.any { room -> test(room) && room.tiles.any { t -> t.x == tx && t.z == tz } }
    }
    fun blinkLanding(): Vec3? {
        val p = mc.player ?: return null; val stack = p.mainHandItem; if (p.isShiftKeyDown && stack.isEtherwarpItem() != null) return null; val id = stack.itemId
        val dist = when { id == "ASPECT_OF_THE_END" || id == "ASPECT_OF_THE_VOID" -> 8 + stack.customData.getInt("tuned_transmission").orElse(0); id in WITHER_BLADES && stack.customData.getListOrEmpty("ability_scroll").size == 3 -> 10; else -> return null }
        return land(doubleArrayOf(p.x, p.y, p.z), Click(false, p.yRot, p.xRot, p.isShiftKeyDown, dist.toDouble(), id in WITHER_BLADES, p.pose == Pose.SWIMMING))?.let { Vec3(it[0], it[1], it[2]) }
    }
    private fun click(packet: ServerboundUseItemPacket): Click? {
        val p = mc.player ?: return null; val sneaking = p.lastSentInput.shift(); val swimming = p.pose == Pose.SWIMMING
        val eye = if (swimming) TeleportLaw.SWIM_EYE else if (sneaking) TeleportLaw.SNEAK_EYE else TeleportLaw.STAND_EYE
        val pos = clickedBlockPos; val cam = camera
        val ox = cam?.x ?: if (!lastSentX.isNaN()) lastSentX else p.x; val oy = cam?.y ?: if (!lastSentY.isNaN()) lastSentY else p.y; val oz = cam?.z ?: if (!lastSentZ.isNaN()) lastSentZ else p.z
        val effBlock = if (pos != null && !inServerReach(ox, oy, oz, eye, pos)) null else blockClick
        if (effBlock == true || (DungeonUtils.inBoss && DungeonUtils.isFloor(7)) || (!LegitZpew.inPuzzles && DungeonUtils.currentRoom?.type == RoomType.PUZZLE)) return null
        val stack = p.getItemInHand(packet.hand)
        val movedFromCamera = cam != null && (if (!lastSentX.isNaN() && !lastSentY.isNaN() && !lastSentZ.isNaN()) cam.distanceToSqr(lastSentX, lastSentY, lastSentZ) > 1e-4 else cam.distanceToSqr(p.x, p.y, p.z) > 1e-4)
        val (yaw, pitch) = if (useMoveLook(effBlock, moveYaw, lastTpTick == ticks, movedFromCamera)) moveYaw to movePitch else packet.yRot to packet.xRot
        if (sneaking) stack.isEtherwarpItem()?.let { return if (LegitZpew.etherwarp) Click(true, yaw, pitch, true, Etherwarp.getEtherwarpDistance(it), swimming = swimming) else null }
        val id = stack.itemId
        val dist = when { id == "ASPECT_OF_THE_END" || id == "ASPECT_OF_THE_VOID" -> if (LegitZpew.aotv) 8 + stack.customData.getInt("tuned_transmission").orElse(0) else return null; id in WITHER_BLADES && stack.customData.getListOrEmpty("ability_scroll").size == 3 -> if (LegitZpew.hyperion) 10 else return null; else -> return null }
        return Click(false, yaw, pitch, sneaking, dist.toDouble(), id in WITHER_BLADES, swimming)
    }
    fun register() {
        queue.onDrop = { c -> if (capture) c.predicted?.let { miss("server-refused", c, it, null) } }
        on<LevelEvent.Load> { if (live()) { reset(); EtherSound.clear() } }
        on<MessageEvent.Chat> { refused(message) }; on<MessageEvent.Overlay> { refused(message) }
        on<TickEvent.Server> { if (enabled) serverTicks.incrementAndGet() }
        on<TickEvent.End> {
            if (!live()) return@on; blockClick = null; clickedBlockPos = null; clickedBlock = "-"; ticks++
            val sneakingNow = mc.player?.lastSentInput?.shift() == true; if (sneakingNow && !wasSneaking) lastSneakStartTick = ticks; wasSneaking = sneakingNow
            val ping = ServerUtils.currentPing.takeIf { it in 1..1000 } ?: 250
            val limit = maxOf(queue.p95AnswerMs?.plus(350) ?: 0L, ping + 400L).coerceIn(300L, 2500L)
            if (queue.expire(serverTicks.get(), ticks, System.currentTimeMillis(), limit, hardLimitMs = 2500L)) sync("expire limit=$limit")
            queue.oldestCounting()?.let { c -> if (queue.settleBlocked(ticks)) { if (capture) c.predicted?.let { miss("server-refused", c, it, null) }; sync("blocked") } }
        }
        onSend<ServerboundMovePlayerPacket> {
            if (!enabled) return@onSend
            if (hasPosition()) { lastSentX = getX(lastSentX); lastSentY = getY(lastSentY); lastSentZ = getZ(lastSentZ) }
            if (hasRotation()) { moveYaw = getYRot(0f); movePitch = getXRot(0f) }
        }
        onSend<ServerboundUseItemOnPacket> {
            if (!enabled) return@onSend; val level = mc.level ?: return@onSend; clickedBlockPos = hitResult.blockPos
            clickedBlock = BuiltInRegistries.BLOCK.getKey(level.getBlockState(hitResult.blockPos).block).path; blockClick = ACTS.containsMatchIn(clickedBlock)
        }
        onSend<ServerboundUseItemPacket> {
            if (!enabled) return@onSend
            val usedBlock = clickedBlock; val usedBlockClick = blockClick; val c = click(this); blockClick = null; clickedBlockPos = null; clickedBlock = "-"; if (c == null) return@onSend
            c.own = "$yRot $xRot"; c.block = (mc.hitResult as? EntityHitResult)?.entity?.let { "entity:" + BuiltInRegistries.ENTITY_TYPE.getKey(it.type).path } ?: usedBlock
            val p = mc.player ?: return@onSend; var counts = true
            if (c.witherImpact) { val now = System.currentTimeMillis(); counts = canRecastWitherImpact(ticks, lastWitherImpactTick, now, lastWitherImpactMs); if (counts) { lastWitherImpactTick = ticks; lastWitherImpactMs = now } }
            val serverFrom = lastSentPos(p)
            if (capture && counts) { val from = camera?.let { doubleArrayOf(it.x, it.y, it.z) } ?: serverFrom; c.from = from; c.predicted = land(from, c); c.cells = snapshot(from, c); c.player = serverFrom; c.sinceTeleport = System.currentTimeMillis() - lastTeleportMs }
            val sound = when { c.ether -> EtherSound.Kind.ETHER.takeIf { LegitZpew.etherwarpSound }; c.witherImpact -> EtherSound.Kind.HYPE.takeIf { LegitZpew.hyperionSound }; else -> EtherSound.Kind.AOTV.takeIf { LegitZpew.aotvSound } }
            if (sound != null && counts) { val from = camera?.let { doubleArrayOf(it.x, it.y, it.z) } ?: serverFrom; if (land(from, c) != null) EtherSound.played(sound) }
            queue.click(c, serverTicks.get(), serverFrom, counts, ticks)
            log("CLICK ${if (c.ether) "ether" else if (c.witherImpact) "hype" else "aotv"} yaw=${c.yaw} pitch=${c.pitch} sneak=${c.sneaking}${if (c.ether) " sneakAge=${ticks - lastSneakStartTick}" else ""}${if (c.swimming) " swim" else ""} dist=${c.distance} counts=$counts block=$usedBlockClick on=${c.block} hit=${mc.hitResult?.type} own=${c.own.replace(' ', ',')} player=${fmt(serverFrom)} ping=${ServerUtils.currentPing}")
            sync("click")
        }
        SubscribeWhile.add(this, { reset(); wasEnabled = false }) { enabled }
    }
    private fun refused(message: String) {
        if (!enabled || queue.isEmpty) return
        if (REFUSALS.any { message.contains(it) }) { log("REFUSED $message"); queue.refuse(); sync("refuse") }
        if (message.contains("There are blocks in the way!")) { val mark = { log("BLOCKED"); queue.blocked(ticks) }; if (mc.isSameThread) mark() else mc.execute { mark() } }
    }
}
