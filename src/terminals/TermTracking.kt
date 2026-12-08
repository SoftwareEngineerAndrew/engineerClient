package com.engineerclient.terminals

import com.adm.events.*
import com.adm.events.core.*
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.mixin.HudTitleAccessor
import com.engineerclient.p3sim.Fight
import com.engineerclient.p3sim.GoldorPhase
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.p3sim.Station
import com.engineerclient.party.PartyChat
import com.engineerclient.party.TermProgress
import com.engineerclient.pov.PoseShare
import com.engineerclient.practice.TermInfo
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.fabricmc.fabric.api.event.player.UseEntityCallback
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.entity.EntityTypeTest
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.nio.ByteBuffer
import java.util.Locale
import java.util.Optional
import kotlin.math.abs

private fun GuiGraphicsExtractor.drawLine(s: String): Pair<Int, Int> {
    text(s, 0, 0, Colors.WHITE, true)
    return mc.font.width(s) to 9
}

private fun drawTimedWarning(g: GuiGraphicsExtractor, on: Boolean, until: Long, text: String): Pair<Int, Int> =
    if (on && System.currentTimeMillis() < until) g.drawLine(text) else 0 to 0

object P3Progress {
    enum class Kind { Terminal, Lever, Device; val word = name.lowercase() }

    class Task(val name: String, val activated: Boolean, val kind: Kind, val done: Int, val total: Int) {
        val action get() = if (activated) "activated" else "completed"
        val last get() = done == total
    }

    interface P3Event : Event
    object Start : P3Event
    class Done(val task: Task) : P3Event
    object Gate : P3Event
    class SectionEnd(val section: Int) : P3Event
    object Core : P3Event

    var running = false; private set
    var section = 1; private set
    var gate = false; private set
    private var last = false
    private var count = 0
    private var lastLine: String? = null
    private var lastTask: Task? = null

    private fun digits(s: String, end: Int): Int {
        var i = end; while (i > 0 && s[i - 1] in '0'..'9') i--; return i
    }

    private fun nameChar(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

    fun parse(s: String): Task? {
        if (s.length < 20 || s[s.length - 1] != ')') return null
        val totalAt = digits(s, s.length - 1)
        if (totalAt == s.length - 1 || s[totalAt - 1] != '/') return null
        val doneAt = digits(s, totalAt - 1)
        if (doneAt == totalAt - 1 || doneAt < 3 || s[doneAt - 1] != '(' || s[doneAt - 2] != ' ' || s[doneAt - 3] != '!') return null
        val space = s.indexOf(' ')
        if (space !in 1..16) return null
        for (c in 0 until space) if (!nameChar(s[c])) return null
        val activated = s.startsWith("activated a ", space + 1)
        if (!activated && !s.startsWith("completed a ", space + 1)) return null
        val word = s.substring(space + 13, doneAt - 3)
        val kind = Kind.entries.firstOrNull { it.word == word } ?: return null
        val done = s.substring(doneAt, totalAt - 1).toIntOrNull() ?: return null
        val total = s.substring(totalAt, s.length - 1).toIntOrNull() ?: return null
        return Task(s.substring(0, space), activated, kind, done, total)
    }

    fun taskOf(s: String): Task? = lastTask?.takeIf { lastLine == s }

    fun line(s: String, task: Task?) {
        if (DungeonUtils.getF7Phase() == M7Phases.Unknown) return
        when (s) {
            F7Boss.GOLDOR_START -> if (!running) start()
            F7Boss.CORE_OPEN -> { running = false; Core.postAndCatch() }
            F7Boss.GATE -> { if (!running) start(); gate = true; Gate.postAndCatch(); if (last) end() }
            else -> {
                val t = task ?: return
                lastLine = s; lastTask = t
                if (!running) start()
                if (t.done < count) end()
                count = t.done
                Done(t).postAndCatch()
                if (t.last) { if (gate || section == 4) end() else last = true }
            }
        }
    }

    private fun start() { running = true; section = 1; gate = false; last = false; count = 0; Start.postAndCatch() }
    private fun end() { val ended = section; section++; gate = false; last = false; count = 0; SectionEnd(ended).postAndCatch() }
    fun simStart(n: Int) { running = n in 1..4; section = n.coerceIn(1, 5); gate = false; last = false; count = 0 }
    fun reset() { running = false; section = 1; gate = false; last = false; count = 0; lastLine = null; lastTask = null }
}

internal class TermWindow {
    private var open = -1
    private var closedAt = NEVER
    private var lineAt = NEVER

    fun opened(id: Int) { open = id; closedAt = NEVER }
    fun closed(id: Int, tick: Int): Boolean {
        if (id != open) return false
        open = -1; closedAt = tick; return done()
    }
    fun line(tick: Int): Boolean { lineAt = tick; return done() }
    private fun done(): Boolean {
        if (closedAt == NEVER || lineAt == NEVER || abs(closedAt - lineAt) > 1) return false
        closedAt = NEVER; return true
    }
    private companion object { const val NEVER = Int.MIN_VALUE }
}

internal class DoneList(size: Int, private val told: (Int, String) -> Unit) {
    private val done = BooleanArray(size)
    private val by = arrayOfNulls<String>(size)
    operator fun get(i: Int) = done[i]
    fun mark(i: Int, name: String? = null) {
        if (i !in done.indices) return
        done[i] = true
        if (name == null || by[i] != null) return
        by[i] = name; told(i, name)
    }
    fun clear() { done.fill(false); by.fill(null) }
}

object P3Terminals {
    class DoneBy(val terminal: Int, val name: String) : Event

    val all by lazy { Station.all().filter { it.kind == Station.Kind.TERMINAL } }
    private val done = DoneList(17) { i, name -> DoneBy(i, name).postAndCatch() }
    private var lastClicked = -1
    private var opened = -1
    private val window = TermWindow()
    private val DOOR_PROBES = listOf(BlockPos(100, 115, 122), BlockPos(18, 115, 132), BlockPos(8, 115, 50))
    private val STANDS = EntityTypeTest.forClass<Entity, ArmorStand>(ArmorStand::class.java)
    private val SEARCH by lazy { all.map { AABB(it.at.x - 0.1, it.at.y - 0.5, it.at.z - 0.1, it.at.x + 0.1, it.at.y + 0.1, it.at.z + 0.1) } }
    val stands = Array(17) { ArrayList<ArmorStand>(2) }
    var tracking = false; private set
    private object Stands
    private val TITLE = Regex("^(Click in order!|Select all the .+ items!|What starts with: '.+'\\?|Correct all the panes!|Change all to same color!|Click the button on time!)$")

    fun isDone(i: Int): Boolean {
        if (!P3Sim.localSim) return done[i]
        val t = all[i]
        return (Fight.phase as? GoldorPhase)?.stations?.firstOrNull { it.kind == t.kind && it.section == t.section && it.label == t.label }?.done == true
    }

    fun indexOf(section: Int, n: Int) = all.indexOfFirst { it.section == section && it.label == "T$n" }
    fun mark(i: Int, name: String? = null) = done.mark(i, name)
    fun reset() = done.clear()

    fun of(e: Entity): Int {
        if (e !is ArmorStand) return -1
        return all.indexOfFirst { abs(e.x - it.at.x) < 0.01 && abs(e.z - it.at.z) < 0.01 && e.y > it.at.y - 0.5 && e.y < it.at.y + 0.1 }
    }

    private fun doorSection(level: Level): Int {
        var s = 1
        for (p in DOOR_PROBES) { if (!level.isLoaded(p) || level.getBlockState(p).`is`(Blocks.BARRIER)) break; s++ }
        return s
    }

    fun liveSection(): Int {
        val chat = TermInfo.liveSection()
        if (P3Sim.localSim) return chat
        val level = mc.level ?: return 0
        var doneBound = 0
        for (i in all.indices) if (done[i]) doneBound = maxOf(doneBound, all[i].section)
        return if (TermInfo.coreOpened || chat == 0 && doneBound == 0) 0 else maxOf(chat, doneBound, doorSection(level))
    }

    fun inFight() = P3Sim.inSim || (DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7)

    private fun findStands() {
        val level = mc.level
        tracking = level != null && inFight() && (P3Sim.inSim || !TermInfo.coreOpened && (TermInfo.liveSection() != 0 || DungeonUtils.getF7Phase() == M7Phases.P3))
        if (!tracking) { for (s in stands) s.clear(); return }
        for (i in all.indices) {
            stands[i].clear()
            level!!.getEntities(STANDS, SEARCH[i], { of(it) == i }, stands[i])
            if (!P3Sim.localSim && (stands[i].any { it.customName?.string?.contains("Terminal Active") == true } || (stands[i].size >= 2 && stands[i].maxOf { it.y } - stands[i].minOf { it.y } < 0.1))) mark(i)
        }
    }

    @JvmStatic fun tap(packet: Packet<*>) {
        EngineerClient.safely("terminals tap") { if (packet is ClientboundBundlePacket) packet.subPackets().forEach(::read) else read(packet) }
    }

    private fun read(packet: Packet<*>) {
        when (packet) {
            is ClientboundOpenScreenPacket -> windowOpened(packet)
            is ClientboundContainerClosePacket -> if (window.closed(packet.containerId, ServerUtils.serverTicks)) mc.execute { mark(opened) }
            is ClientboundSystemChatPacket -> if (!packet.overlay()) {
                val t = P3Progress.parse(EventDispatcher.chatText(packet)) ?: return
                if (t.activated && t.kind == P3Progress.Kind.Terminal && window.line(ServerUtils.serverTicks)) mc.execute { mark(opened) }
            }
            else -> {}
        }
    }

    private fun windowOpened(packet: ClientboundOpenScreenPacket) {
        if (!TITLE.matches(packet.title.string)) return
        window.opened(packet.containerId)
        mc.execute { opened = lastClicked; TermOpenGuard.onTerminalOpened() }
    }

    private fun clicked(level: Level, e: Entity): InteractionResult {
        if (level.isClientSide) of(e).let { if (it >= 0) lastClicked = it }
        return InteractionResult.PASS
    }

    fun install() {
        UseEntityCallback.EVENT.register { _, level, _, entity, _ -> clicked(level, entity) }
        AttackEntityCallback.EVENT.register { _, level, _, entity, _ -> clicked(level, entity) }
        listen {
            onReceive<ClientboundOpenScreenPacket>(priority = 1000, ignoreCancelled = true) { windowOpened(this) }
            on<LevelEvent.Load> { lastClicked = -1; opened = -1 }
            on<P3Progress.Done> {
                if (!task.activated || task.kind != P3Progress.Kind.Terminal) return@on
                val name = task.name
                mark(if (name == mc.player?.name?.string) opened else TermProgress.lastTerminalOf(name.lowercase()) ?: -1, name)
            }
        }
        Stands.listen({ TerminalSection.hitboxesOn || TerminalSection.tracerOn || TerminalSection.lastWarningOn || TerminalSection.stackAlertOn || (Terminals.enabled && Terminals.instantGui) || Terminals.termOpenOn }, { tracking = false; for (s in stands) s.clear() }) {
            on<TickEvent.End> { EngineerClient.safely("terminal stands") { findStands() } }
        }
    }
}

object TermTimes {
    private val decimal = Regex("\\d+\\.\\d+")
    private val legacyPrefix = Regex("^(§.)+")
    private val times = mutableListOf<Float>()
    private var sectionTimer = 0L
    private var currentTick = 0L
    private var phaseTimer = 0L
    private var lastSplit = ""

    @JvmStatic fun format(message: Any?): Any? =
        if (!TerminalSection.twoDecimals || message !is String) message else decimal.replace(message) { String.format(Locale.ROOT, "%.2f", it.value.toDouble()) }

    fun install() = listen({ TerminalSection.timesOn }) {
        on<TerminalEvent.Solve> {
            if (!TerminalSection.timesOn) return@on
            val sim = mc.gui.screen() is com.engineerclient.terminals.sim.TermSimGUI
            val pbs = if (sim) Terminals.termSimPBs else TerminalSection.terminalPBs
            pbs.time(terminal.type.name, (System.currentTimeMillis() - terminal.timeOpened) / 1000f, "s§7!",
                "§a${terminal.type.termName}${if (sim) " §7(termsim)" else ""} §7solved in §6", sendMessage = TerminalSection.chatTimes)
        }
        on<P3Progress.Done> { if (splitsOn()) lastSplit = split() }
        on<P3Progress.Gate> { if (splitsOn()) lastSplit = split() }
        on<P3Progress.SectionEnd> { if (splitsOn() && section < 4) resetSection() }
        on<P3Progress.Start> { if (splitsOn()) resetSection(true) }
        on<P3Progress.Core> {
            if (!splitsOn()) return@on
            resetSection()
            modMessage(format("§bTimes: §a${times.joinToString(" §8| ") { "§a${it}s" }}§8, §bTotal: §a${phaseTimer.seconds}s") as String)
        }
        on<MessageEvent.ModifyChat> {
            if (!splitsOn()) return@on
            F7Boss.drain()
            if (message == F7Boss.GATE) { component = component.copy().append(" $lastSplit"); return@on }
            val t = P3Progress.taskOf(message) ?: return@on
            component = Component.empty().append(nameOf(component, t.name))
                .append("§a ${t.action} a ${t.kind.word}! (§c${t.done}§a/${t.total}) $lastSplit")
        }
        on<TickEvent.Server> { if (!TerminalSection.realTime) currentTick += 50 }
        on<LevelEvent.Load> { resetSection(true) }
    }

    private fun splitsOn() = TerminalSection.timesOn && TerminalSection.sectionSplits
    private fun split() = format("§8(§7${sectionTimer.seconds}s §8| §7${phaseTimer.seconds}s§8)") as String

    private fun nameOf(original: Component, name: String): Component {
        val (style, text) = original.visit({ style, text -> if (text.isEmpty()) Optional.empty() else Optional.of(style to text) }, Style.EMPTY)
            .orElse(null) ?: return Component.literal("§6$name")
        return Component.literal(legacyPrefix.find(text)?.value.orEmpty() + name).setStyle(style)
    }

    private val Long.seconds get() = ((if (TerminalSection.realTime) System.currentTimeMillis() else currentTick) - this) / 1000f

    private fun resetSection(full: Boolean = false) {
        val now = if (TerminalSection.realTime) System.currentTimeMillis() else currentTick
        if (full) { times.clear(); phaseTimer = now } else times.add(sectionTimer.seconds)
        sectionTimer = now
    }
}

object TermTitles {
    private val gateOpens = Regex("^The gate will open in (\\d+) seconds?!$")
    private val revived = Regex("^You will be revived in \\ds$")
    private val deathTitles = setOf("You became a ghost!", "Hopefully your teammates will be able to revive you!", "BEING REVIVED")
    private val colorCode = Regex("&([0-9A-FK-ORa-fk-or])")
    private val ssPosition = Vec3(108.0, 119.0, 94.0)
    private var replacedAt = 0L

    @JvmStatic fun intercept(text: Component): Boolean {
        if (!TerminalSection.titlesOn || !DungeonUtils.inDungeons) return false
        val plain = text.string.noControlCodes
        if (DungeonUtils.getF7Phase() == M7Phases.P3 && hiddenHere() && plain !in deathTitles && !revived.matches(plain)) return true
        if (plain.isBlank()) return System.currentTimeMillis() - replacedAt < 250
        if (TerminalSection.replaceGate) {
            if (plain == F7Boss.GATE) return show("§aGate destroyed!")
            gateOpens.find(plain)?.let { return show("§aGate opens in §f${it.groupValues[1]}s") }
        }
        val t = P3Progress.parse(plain) ?: return false
        val name = t.name
        if ((TerminalSection.selfOnly || TerminalSection.hideOthers) && name != mc.player?.name?.string) return TerminalSection.hideOthers
        if (TerminalSection.phaseDone && t.last) return show("§aPhase Done!")
        val replace = when (t.kind) {
            P3Progress.Kind.Terminal -> TerminalSection.replaceTerminal
            P3Progress.Kind.Lever -> TerminalSection.replaceLever
            P3Progress.Kind.Device -> TerminalSection.replaceDevice
        }
        if (!replace) return false
        val clazz = DungeonUtils.dungeonTeammates.firstOrNull { it.name == name }?.clazz?.takeIf { it != DungeonClass.EMPTY }
        val cur = if (TerminalSection.progressColor) (if (t.done >= t.total) "§a" else if (t.done * 2 >= t.total) "§e" else "§c") + t.done else t.done.toString()
        val title = TerminalSection.customTitle
            .replace("{name}", name).replace("{action}", t.action).replace("{type}", t.kind.word)
            .replace("{current}", cur).replace("{total}", t.total.toString())
            .replace("{class}", clazz?.let { "${it.hexCode}${it.name.lowercase().replaceFirstChar(Char::uppercase)}" } ?: "")
            .replace(colorCode, "§$1")
        return if (title.isEmpty()) true else show(title)
    }

    private fun hiddenHere(): Boolean {
        val p = mc.player ?: return false
        if (TerminalSection.hideAtSs && p.position().distanceTo(ssPosition) <= 3.0) return true
        return TerminalSection.hideAtPre4 && p.x in 63.0..64.0 && p.y == 127.0 && p.z in 35.0..36.0
    }

    private fun show(title: String): Boolean {
        val hud = mc.gui.hud as HudTitleAccessor
        val text = hexText(title)
        hud.`ec$setTitle`(if (TerminalSection.useSubtitle) Component.empty() else text)
        hud.`ec$setSubtitle`(if (TerminalSection.useSubtitle) text else Component.empty())
        hud.`ec$setFadeIn`(0); hud.`ec$setStay`(TerminalSection.titleDuration); hud.`ec$setFadeOut`(5); hud.`ec$setTitleTime`(TerminalSection.titleDuration + 5)
        replacedAt = System.currentTimeMillis()
        return true
    }
}

object TermStatus {
    enum class Show(private val label: String, val terminals: Boolean, val devices: Boolean, val levers: Boolean) {
        All("All", true, true, true), TermsAndLevers("Terms & Levers", true, false, true),
        Terminals("Terminals", true, false, false), Devices("Devices", false, true, false), Levers("Levers", false, false, true);
        override fun toString() = label
    }

    enum class Look(private val label: String, val box: Boolean, val text: Boolean, val beacon: Boolean) {
        Full("Box, Text & Beacon", true, true, true), BoxText("Box & Text", true, true, false), Box("Box", true, false, false), Text("Text", false, true, false);
        override fun toString() = label
    }

    private enum class Kind(val label: String?) {
        Terminal("Terminal"), Device("Device"), Lever("Lever"), Other(null);
        val shown get() = when (this) {
            Terminal -> TerminalSection.waypointsFor.terminals; Device -> TerminalSection.waypointsFor.devices
            Lever -> TerminalSection.waypointsFor.levers; Other -> false
        }
        companion object {
            fun of(name: String): Kind? = when (name) {
                "Inactive Terminal" -> Terminal; "Inactive" -> Device; "Not Activated" -> Lever
                else -> if (name.containsOneOf("Inactive", "Not Activated", "CLICK HERE", ignoreCase = true)) Other else null
            }
        }
    }

    private val inactive = hashMapOf<ArmorStand, Kind>()
    private var firstInSection = false
    private var shouldRender = false
    private var lastCompleted = 0
    private var device = false
    private var terminals = 0
    private var levers = 0
    private var wasOn = false
    private var namesHidden = false
    private object Live

    fun drawInfo(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        if (!example && !(TerminalSection.statusOn && DungeonUtils.inBoss && shouldRender)) return 0 to 0
        val width = g.textDim("§6Levers ${if (levers == 2) "§a" else "§c"}${levers}§8/§a2", 0, 0, Colors.WHITE).first
        val needed = if (P3Progress.section == 2) 5 else 4
        g.text("§6Terms ${if (terminals == needed) "§a" else "§c"}${terminals}§8/§a$needed", 0, 9, Colors.WHITE)
        g.text("§6Device ${if (device) "§a✔" else "§c✘"}", 0, 18, Colors.WHITE)
        g.text("§6Gate ${if (P3Progress.gate) "§a✔" else "§c✘"}", 0, 27, Colors.WHITE)
        return width to 36
    }

    fun drawSection(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val n = if (example) 1 else if (!TerminalSection.statusOn) return 0 to 0 else TermInfo.sectionNumber() ?: return 0 to 0
        return g.drawLine("§5Section: §f$n")
    }

    fun drawProgress(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val (done, total) = if (example) 3 to 7 else if (!TerminalSection.statusOn) return 0 to 0 else TermInfo.sectionProgress() ?: return 0 to 0
        if (!TerminalSection.colorProgress) return g.drawLine("§a(§c$done§a/$total)")
        val c = when { done >= total -> "§6§l"; total - done == 1 -> "§a"; done >= 3 -> "§e"; else -> "§c" }
        return g.drawLine("§f($c$done§f/§a$total§f)")
    }

    fun install() {
        listen({ TerminalSection.statusOn || (DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 7) }, { shouldRender = false; resetState() }) {
            on<P3Progress.Done> {
                val completed = task.done.also { if (it == 1) firstInSection = true }
                when (task.kind) {
                    P3Progress.Kind.Lever -> levers++
                    P3Progress.Kind.Terminal -> terminals++
                    P3Progress.Kind.Device -> if (!firstInSection || lastCompleted != completed) device = true
                }
                lastCompleted = completed
            }
            on<P3Progress.SectionEnd> { if (section < 4) newSection() }
            on<P3Progress.Start> { shouldRender = true; resetState() }
            on<P3Progress.Core> { inactive.clear(); shouldRender = false; resetState() }
            on<LevelEvent.Load> { inactive.clear(); shouldRender = false; resetState() }
        }
        Live.listen({ TerminalSection.statusOn }, ::off) {
            on<EntityEvent.SetData> { (entity as? ArmorStand)?.let { if (DungeonUtils.getF7Phase() == M7Phases.P3) track(it) } }
            on<EntityEvent.Remove> { (entity as? ArmorStand)?.let { inactive.remove(it) } }
            on<RenderExtractEvent> {
                if (!wasOn) { wasOn = true; if (DungeonUtils.getF7Phase() == M7Phases.P3) mc.level?.entitiesForRendering()?.forEach { (it as? ArmorStand)?.let(::track) } }
                if (inactive.isEmpty()) return@on
                val hide = TerminalSection.hideDefaultNames
                if (hide != namesHidden) { namesHidden = hide; for (stand in inactive.keys) stand.isCustomNameVisible = !hide }
                if (!TerminalSection.waypoints || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
                inactive.forEach { (stand, kind) ->
                    val label = kind.label?.takeIf { kind.shown } ?: return@forEach
                    val look = TerminalSection.waypointStyle
                    if (look.box) {
                        val box = if (kind == Kind.Lever) AABB.unitCubeFromLowerCorner(stand.position().addVec(-0.5, z = -0.5)) else stand.boundingBox
                        drawWireFrameBox(box, TerminalSection.waypointColor, depth = !TerminalSection.waypointsThroughWalls)
                    }
                    val n = if (TerminalSection.waypointNumbers && kind == Kind.Terminal) P3Terminals.of(stand) else -1
                    if (n >= 0) {
                        val number = P3Terminals.all[n].label.removePrefix("T")
                        drawText(if (look.text) "$label $number" else number, stand.position().addVec(y = 2.0), 1.5f, !TerminalSection.waypointsThroughWalls)
                    } else if (look.text) drawText(label, stand.position().addVec(y = 2.0), 1.5f, true)
                    if (look.beacon) drawBeaconBeam(stand.blockPosition(), TerminalSection.waypointColor)
                }
            }
        }
    }

    private fun off() {
        if (namesHidden || TerminalSection.hideDefaultNames) for (stand in inactive.keys) stand.isCustomNameVisible = true
        inactive.clear(); namesHidden = false; wasOn = false
    }

    private fun track(stand: ArmorStand) {
        val kind = Kind.of(stand.name.string) ?: return run { inactive.remove(stand) }
        inactive[stand] = kind
        if (TerminalSection.hideDefaultNames) stand.isCustomNameVisible = false
    }

    private fun resetState() { newSection(); lastCompleted = 0 }
    private fun newSection() { firstInSection = false; device = false; terminals = 0; levers = 0 }
}

object GateWarning {
    private var warned = false
    private var shownUntil = 0L
    private var progress = ""

    fun draw(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> =
        if (example) g.drawLine("§c§lGate not blown! §7(5/7)")
        else drawTimedWarning(g, TerminalSection.gateWarningOn, shownUntil, "§c§lGate not blown! §7($progress)")

    fun install() = listen({ TerminalSection.gateWarningOn }, ::reset) {
        on<P3Progress.Done> {
            val left = task.total - task.done
            if (P3Progress.section <= 3 && !P3Progress.gate && !warned && left in 1..TerminalSection.gateWarningLeft) {
                warned = true; progress = "${task.done}/${task.total}"
                shownUntil = System.currentTimeMillis() + (TerminalSection.gateWarningTime * 1000).toLong()
                if (TerminalSection.gateWarningSound) playSoundSettings(TerminalSection.gateSound())
            }
        }
        on<P3Progress.Gate> { shownUntil = 0 }
        on<P3Progress.SectionEnd> { reset() }
        on<P3Progress.Start> { reset() }
        on<P3Progress.Core> { reset() }
        on<LevelEvent.Load> { reset() }
    }

    private fun reset() { warned = false; shownUntil = 0 }
}

object LastWarning {
    private const val WAIT = 25
    private val devices by lazy { Station.all().filter { it.kind == Station.Kind.DEVICE }.associate { it.section to it.label } }
    private var waited = 0
    private var warned = false
    private var shown = ""
    private var shownUntil = 0L

    fun draw(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> =
        if (example) g.drawLine("§e§lLast: S2 T4")
        else drawTimedWarning(g, TerminalSection.lastWarningOn, shownUntil, "§e§lLast: $shown")

    fun install() = listen({ TerminalSection.lastWarningOn }, ::reset) { on<TickEvent.End> { check() } }

    private fun check() {
        val left = TermInfo.left()
        if (left == null || left.terminals + (if (left.device) 1 else 0) != 1) return reset()
        val open = if (left.device) emptyList() else P3Terminals.all.indices
            .filter { P3Terminals.all[it].section == left.section && !P3Terminals.isDone(it) }.map { P3Terminals.all[it].label }
        if (!left.device && open.size != 1 && waited++ < WAIT) return
        shown = name(left.section, devices[left.section].takeIf { left.device }, open)
        if (warned) return
        warned = true; shownUntil = System.currentTimeMillis() + (TerminalSection.lastWarningTime * 1000).toLong()
        if (TerminalSection.lastWarningSound) playSoundSettings(TerminalSection.lastSound())
    }

    internal fun name(section: Int, device: String?, open: List<String>) =
        "S$section " + (device?.let { "$it device" } ?: open.joinToString(" or ").ifEmpty { "terminal" })

    private fun reset() { waited = 0; warned = false; shownUntil = 0 }
}

object TermDoneWarning {
    const val KIND = 15
    private const val TERMINAL_DONE = 1
    const val MIMIC = 2

    enum class Pick(private val label: String, val n: Int) {
        Off("Off", -1), Any("Any", 0), T1("T1", 1), T2("T2", 2), T3("T3", 3), T4("T4", 4), T5("T5", 5);
        override fun toString() = label
    }

    private var shown = ""
    private var shownUntil = 0L

    fun draw(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> =
        if (example) g.drawLine("§a§lS2 T4 done §7(Player)")
        else drawTimedWarning(g, TerminalSection.doneWarningOn, shownUntil, shown)

    fun install() {
        PoseShare.onExtra(KIND) { sender, b -> EngineerClient.safely("term done") { heard(sender, b) } }
        listen {
            on<P3Terminals.DoneBy> {
                if (!name.equals(mc.user.name, ignoreCase = true)) warn(terminal, name)
                else if (inP3()) PoseShare.shareReliable(byteArrayOf(KIND.toByte(), TERMINAL_DONE.toByte(), terminal.toByte()))
            }
            on<LevelEvent.Load> { shownUntil = 0 }
        }
    }

    private fun inP3() = DungeonUtils.inBoss && DungeonUtils.getF7Phase() == M7Phases.P3

    private fun heard(sender: String, b: ByteBuffer) {
        if (!b.hasRemaining()) return
        when (b.get().toInt()) {
            MIMIC -> { com.engineerclient.mimic.MimicFinder.heard(b); return }
            com.engineerclient.lcm.LockedChests.LOCKED -> { com.engineerclient.lcm.LockedChests.heard(b); return }
            PartyChat.LINE -> { PartyChat.heard(sender, b); return }
            TERMINAL_DONE -> if (b.remaining() != 1) return
            else -> return
        }
        val t = b.get().toInt() and 255
        if (t >= P3Terminals.all.size) return
        val name = DungeonUtils.dungeonTeammatesNoSelf.firstOrNull { it.name.equals(sender, ignoreCase = true) }?.name ?: return
        mc.execute { if (inP3()) P3Terminals.mark(t, name) }
    }

    private fun warn(t: Int, name: String) {
        if (!TerminalSection.doneWarningOn || !inP3()) return
        val st = P3Terminals.all[t]; val pick = TerminalSection.donePick(st.section)
        if (pick == Pick.Off || (pick != Pick.Any && st.label != "T${pick.n}")) return
        shown = "§a§lS${st.section} ${st.label} done §7($name)"
        shownUntil = System.currentTimeMillis() + (TerminalSection.doneWarningTime * 1000).toLong()
        if (TerminalSection.doneWarningSound) playSoundSettings(TerminalSection.doneSound())
    }
}
