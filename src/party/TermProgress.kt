package com.engineerclient.party

import com.adm.events.RenderExtractEvent
import com.adm.events.core.*
import com.adm.features.impl.boss.MelodyMessage
import com.adm.utils.Colors
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.misc.MelodyChat
import com.engineerclient.pov.PoseShare
import com.engineerclient.practice.*
import com.engineerclient.terminals.*
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.phys.Vec3
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

object TermProgress {
    private const val STALE_NS = 2_500_000_000L
    private val SS_DEVICE = Vec3(110.5, 121.5, 93.5)
    private val TERMINALS by lazy { P3Terminals.all.map { it.at } }

    private class Term(val terminal: Int, val type: TerminalTypes, val left: Int, val total: Int, val openedAt: Long, val stepAt: Long, val at: Long) { val done get() = total - left }
    private class Ss(val rounds: Int, val pressed: Int, val startedAt: Long, val stepAt: Long, val at: Long) { val done get() = rounds * (rounds + 1) / 2 + pressed }
    private class Countdown(val id: String, val steps: DoubleArray) { var shownMs = Double.MAX_VALUE; var done = 0 }

    private val terms = ConcurrentHashMap<String, Term>()
    private val closed = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val sses = ConcurrentHashMap<String, Ss>()
    private val countdowns = ConcurrentHashMap<String, Countdown>()

    private var sentTerm: Any? = null; private var termMax = 0; private var termFrame: ByteArray? = null; private var termAt = 0L
    private var ssStart = 0L; private var ssRounds = 0; private var ssShown = 0; private var ssPressed = 0; private var ssFrame: ByteArray? = null; private var ssAt = 0L
    private var inP3 = false; private var framesOut = 0; private var mostDirect = 0; private var mostLinked = 0
    private val heardFrom = ConcurrentHashMap<String, Int>()

    fun install() {
        PoseShare.onExtra(7) { sender, b -> heard(sender, 7, b) }
        PoseShare.onExtra(8) { sender, b -> heard(sender, 8, b) }
        ClientTickEvents.END_CLIENT_TICK.register { EngineerClient.safely("term progress") { tick() } }
        listen({ TerminalSection.progressOn && TerminalSection.progressLabels }) {
            on<RenderExtractEvent> { EngineerClient.safely("term progress labels") { drawLabels(this) } }
        }
    }

    private fun share(frame: ByteArray) {
        framesOut++; mostDirect = maxOf(mostDirect, PoseShare.shareExtra(frame)); mostLinked = maxOf(mostLinked, PoseShare.linkedCount)
    }

    private fun tick() {
        val me = mc.player
        if (me == null || !DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P3) {
            if (inP3) {
                inP3 = false
                EngineerClient.safely("term progress report") {
                    val heard = heardFrom.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.value} from ${it.key}" }.ifEmpty { "nothing" }
                    val relay = if (PoseShare.relayTakes(7)) "the relay takes them too" else "the relay doesn't take them yet, TURN only"
                    EngineerClient.logger.info("[term progress] P3: $framesOut frames out, TURN reached up to $mostDirect of up to $mostLinked linked teammates ($relay); heard $heard")
                }
            }
            terms.clear(); sses.clear(); countdowns.clear(); closed.clear()
            sentTerm = null; termFrame = null; ssStart = 0L; ssRounds = 0; ssShown = 0; ssFrame = null; return
        }
        if (!inP3) { inP3 = true; framesOut = 0; mostDirect = 0; mostLinked = 0; heardFrom.clear() }
        val now = System.nanoTime(); val nowMs = System.currentTimeMillis()
        terms.values.removeIf { now - it.at > STALE_NS }; sses.values.removeIf { now - it.at > STALE_NS }
        if (TermInfo.deviceDone(1)) sses.clear()
        countdowns.keys.removeIf { k -> if (k.startsWith("t:")) !terms.containsKey(k.substring(2)) else !sses.containsKey(k.substring(2)) }

        val term = TerminalUtils.currentTerm
        val near = TERMINALS.indices.minByOrNull { TERMINALS[it].distanceToSqr(me.position()) }?.takeIf { TERMINALS[it].distanceTo(me.position()) <= 6.0 }
        if (term != null && near != null && me.containerMenu !== me.inventoryMenu) {
            val melody = term.type == TerminalTypes.MELODY
            val left = if (melody) 0 else term.solution.size.coerceIn(0, 40)
            if (term !== sentTerm) { sentTerm = term; termMax = 0 }
            termMax = maxOf(termMax, left)
            val total = if (melody) 0 else termMax
            val open = ((nowMs - term.timeOpened) / 100).coerceIn(0, 255)
            val f = byteArrayOf(7, near.toByte(), term.type.ordinal.toByte(), left.toByte(), total.toByte(), open.toByte())
            if (!f.copyOf(5).contentEquals(termFrame?.copyOf(5)) || nowMs - termAt > 1000L) { termFrame = f; termAt = nowMs; share(f) }
        } else if (sentTerm != null) { sentTerm = null; termFrame = null; share(byteArrayOf(7, 255.toByte(), 0, 0, 0, 0)) }

        if (!TermInfo.deviceDone(1) && SimonSaysTracker.active() && me.position().distanceTo(SS_DEVICE) <= 10.0) {
            val shown = SimonSaysTracker.shownRound; val pressed = SimonSaysTracker.pressedInRound
            if (shown < ssShown && ssPressed < ssShown) ssRounds = 0
            if (shown > 0) { if (ssStart == 0L) ssStart = nowMs; if (pressed >= shown && shown > ssRounds) ssRounds = shown.coerceAtMost(4) }
            ssShown = shown; ssPressed = pressed
            if (ssStart != 0L) {
                val into = if (shown > ssRounds) pressed.coerceIn(0, shown) else 0
                val since = ((nowMs - ssStart) / 100).coerceIn(0, 65535)
                val f = byteArrayOf(8, ssRounds.toByte(), into.toByte(), (since shr 8).toByte(), since.toByte())
                if (!f.copyOf(3).contentEquals(ssFrame?.copyOf(3)) || nowMs - ssAt > 1000L) { ssFrame = f; ssAt = nowMs; share(f) }
            }
        }
    }

    fun heard(sender: String, kind: Int, b: ByteBuffer) {
        val now = System.nanoTime(); heardFrom.merge(sender, 1, Int::plus)
        when (kind) {
            7 -> {
                if (b.remaining() != 5) return
                val terminal = b.get().toInt() and 255
                if (terminal == 255) { terms.remove(sender)?.let { closed[sender] = it.terminal to now }; return }
                val type = TerminalTypes.entries.getOrNull(b.get().toInt() and 255) ?: return
                val left = b.get().toInt() and 255; val total = b.get().toInt() and 255; val open = b.get().toInt() and 255
                if (terminal >= TERMINALS.size || total > 40 || left > total || (type == TerminalTypes.MELODY && total != 0)) return
                terms[sender] = termOf(terminal, type, left, total, now - open * 100_000_000L, terms[sender], now)
            }
            8 -> {
                if (b.remaining() != 4) return
                val rounds = b.get().toInt() and 255; val pressed = b.get().toInt() and 255
                val since = ((b.get().toInt() and 255) shl 8) or (b.get().toInt() and 255)
                if (rounds > 4 || pressed > 4 || (rounds < 4 && pressed > rounds + 1)) return
                sses[sender] = ssOf(rounds, pressed, now - since * 100_000_000L, sses[sender], now)
            }
        }
    }

    fun melodyTerminal(): Pair<String, Int>? = terms.entries.firstOrNull { it.value.type == TerminalTypes.MELODY }?.let { it.key to it.value.terminal }
    fun lastTerminalOf(name: String): Int? = terms[name]?.terminal ?: closed[name]?.takeIf { System.nanoTime() - it.second < 3_000_000_000L }?.first

    private fun termOf(terminal: Int, type: TerminalTypes, left: Int, total: Int, openedAt: Long, was: Term?, now: Long): Term {
        val same = was?.takeIf { it.terminal == terminal && it.type == type && abs(it.openedAt - openedAt) < 1_500_000_000L }
        val opened = same?.openedAt ?: openedAt
        val stepAt = when { same == null -> if (total - left > 0) now else opened; total - left != same.done -> now; else -> same.stepAt }
        return Term(terminal, type, left, total, opened, stepAt, now)
    }

    private fun ssOf(rounds: Int, pressed: Int, startedAt: Long, was: Ss?, now: Long): Ss {
        val same = was?.takeIf { abs(it.startedAt - startedAt) < 1_500_000_000L }
        val started = same?.startedAt ?: startedAt; val done = rounds * (rounds + 1) / 2 + pressed
        val stepAt = when { same == null -> if (done > 0) now else started; done != same.done -> now; else -> same.stepAt }
        return Ss(rounds, pressed, started, stepAt, now)
    }

    private fun countdown(key: String, id: String, done: Int, stepAt: Long, now: Long, steps: () -> DoubleArray): Pair<Double, Boolean> {
        val c = countdowns[key]?.takeIf { it.id == id } ?: Countdown(id, steps()).also { countdowns[key] = it }
        val s = c.steps; var after = 0.0; for (i in done + 1 until s.size) after += s[i]
        val inStep = if (done < s.size) s[done] - (now - stepAt) / 1e6 else 0.0
        val left = after + inStep.coerceAtLeast(0.0)
        c.shownMs = if (done < c.done) left else minOf(c.shownMs, left); c.done = done
        return c.shownMs to (inStep <= 0.0 && done < s.size)
    }

    private fun termSteps(name: String, t: Term): DoubleArray {
        val solve = PartySkill.solveMs(name, t.type) ?: 2000.0
        if (t.type == TerminalTypes.MELODY || t.total == 0) return doubleArrayOf(solve)
        val first = PartySkill.firstMs(name, t.type) ?: (solve * 0.3)
        val click = PartySkill.clickMs(name, t.type) ?: (solve * 0.7 / maxOf(1, t.total - 1))
        return DoubleArray(t.total) { if (it == 0) first else click }
    }

    private fun ssSteps(name: String): DoubleArray {
        val press = PartySkill.pressMs(name) ?: 300.0
        return ArrayList<Double>(10).apply {
            for (r in 1..4) { add(((if (r == 1) 4 else 6) + 8 * (r - 1) + 10) * 50.0 + press); repeat(r - 1) { add(press) } }
        }.toDoubleArray()
    }

    private fun termCountdown(name: String, t: Term, now: Long) =
        countdown("t:$name", "${t.terminal}@${t.openedAt}/${t.total}", if (t.total == 0) 0 else t.done, t.stepAt, now) { termSteps(name, t) }

    private fun clock(c: Pair<Double, Boolean>) = (if (c.second) "§6" else "§e") + String.format(Locale.ROOT, "%.1f", c.first / 1000.0)
    private fun shown(name: String) = DungeonUtils.dungeonTeammates.firstOrNull { it.name.equals(name, true) }?.name ?: name

    private fun drawLabels(ev: RenderExtractEvent) {
        if (terms.isEmpty()) return
        val now = System.nanoTime()
        for ((name, t) in terms) {
            val at = TERMINALS.getOrNull(t.terminal) ?: continue
            val text = if (TerminalSection.progressCountdown) "§b${shown(name)} ${clock(termCountdown(name, t, now))}" else "§b${shown(name)}"
            ev.drawText(text, Vec3(at.x, at.y + 2.9, at.z), TerminalSection.progressLabelSize, false)
        }
    }

    private fun rows(gfx: GuiGraphicsExtractor, rows: List<Triple<String, Double, String?>>): Pair<Int, Int> {
        if (rows.isEmpty()) return 0 to 0
        val nameW = rows.maxOf { gfx.textDim(it.first, 0, 0, Colors.WHITE).first }; var w = 0
        rows.forEachIndexed { i, (name, fraction, clock) ->
            val y = i * 10; gfx.text(name, 0, y, Colors.WHITE); val bx = nameW + 4
            gfx.fill(bx, y + 2, bx + 40, y + 7, 0x80000000.toInt())
            gfx.fill(bx, y + 2, bx + (40 * fraction.coerceIn(0.0, 1.0)).toInt(), y + 7, 0xFF55FF55.toInt())
            var end = bx + 40
            if (clock != null) { gfx.text(clock, end + 4, y, Colors.WHITE); end += 4 + gfx.textDim(clock, end + 4, y, Colors.WHITE).first }
            w = maxOf(w, end)
        }
        return w to rows.size * 10
    }

    fun drawTerms(gfx: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        if (!example && !TerminalSection.progressOn) return 0 to 0
        if (example) return rows(gfx, listOf(Triple("§bSoloF7", 0.6, "§e0.9"), Triple("§bTheBadOne", 0.3, "§63.2")))
        val now = System.nanoTime()
        val fromSocket = MelodyMessage.socketProgress().filterKeys { name -> terms.keys.none { it.equals(name, true) } }
        val fromChat = if (!TerminalSection.progressChatMelody) emptyList() else MelodyChat.heard().entries
            .filter { (name, h) -> now - h.at <= 10_000_000_000L && terms.keys.none { it.equals(name, true) } && fromSocket.keys.none { it.equals(name, true) } }
            .sortedBy { it.key }.map { (name, h) -> Triple("§b${shown(name)}", h.percent / 100.0, null as String?) }
        val socketRows = fromSocket.entries.sortedBy { it.key }.map { (name, f) -> Triple("§b${shown(name)}", f, null as String?) }
        if (terms.isEmpty() && fromChat.isEmpty() && socketRows.isEmpty()) return 0 to 0
        return rows(gfx, terms.entries.sortedBy { it.value.terminal }.map { (name, t) ->
            val c = if (TerminalSection.progressCountdown) termCountdown(name, t, now) else null
            val frac = if (t.total > 0) t.done.toDouble() / t.total else (now - t.openedAt) / 1e6 / (PartySkill.solveMs(name, t.type) ?: 5000.0)
            Triple("§b${shown(name)}", frac, c?.let(::clock))
        } + socketRows + fromChat)
    }

    fun drawSs(gfx: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        if (!example && !TerminalSection.progressOn) return 0 to 0
        if (example) return rows(gfx, listOf(Triple("§7SS §bp3wr", 0.6, "§e3.1")))
        val (name, s) = sses.entries.maxByOrNull { it.value.done } ?: return 0 to 0
        val c = if (TerminalSection.progressCountdown) countdown("s:$name", "${s.startedAt}", s.done, s.stepAt, System.nanoTime()) { ssSteps(name) } else null
        return rows(gfx, listOf(Triple("§7SS §b${shown(name)}", s.done / 10.0, c?.let(::clock))))
    }
}
