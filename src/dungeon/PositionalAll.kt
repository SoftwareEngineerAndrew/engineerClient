package com.engineerclient.dungeon

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.on
import com.adm.features.*
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.dungeon.PositionalMessages.PosMsg
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.engineerclient.practice.TermInfo
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.brigadier.arguments.*
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.phys.*
import java.util.*
import kotlin.math.*

object PositionalMessages : Module("Positional Messages", null, Category.BOSS, "Says where you are in P3 in party chat, and shows teammates' locations on screen.") {
    private val positional by BooleanSetting("Positional Messages", true, desc = "Says in party chat when you reach SS, an early enter, core or tunnel.")
    private val locationAlerts by BooleanSetting("Location Alerts", true, desc = "Shows teammates' \"At ...\" party messages on screen.")
    private val hideOwn by BooleanSetting("Hide Your Own", true, desc = "No location alert for your own messages.").withDependency { locationAlerts }
    private val alertTicks by NumberSetting("Alert Duration", 15, 1..20, 1, desc = "How long a location alert stays, in client ticks.").withDependency { locationAlerts }
    private val soundRepeats by NumberSetting("Sound Repeats", 10, 0..20, 1, desc = "How many times the alert sound plays.").withDependency { locationAlerts }
    private val sound = SoundOption(this, "minecraft:block.note_block.pling")
    private val customOn by BooleanSetting("Custom Messages", true, desc = "Your own messages from /posmsg, said in party chat when you reach their spot.")
    private val onlyDungeons by BooleanSetting("Only In Dungeons", true, desc = "Custom messages only in dungeons.").withDependency { customOn }
    private val oncePerWorld by BooleanSetting("Once Per World", false, desc = "Each custom message at most once per world.").withDependency { customOn }
    private val showPositions by BooleanSetting("Show Positions", true, desc = "Draws the custom messages' spots.").withDependency { customOn }
    private val throughWalls by BooleanSetting("Through Walls", false, desc = "Spots show through walls.").withDependency { customOn && showPositions }
    private val showText by BooleanSetting("Show Message Text", true, desc = "The message over its spot.").withDependency { customOn && showPositions }
    private val manager by ActionSetting("Open Message Manager", desc = "Add, edit and remove custom messages.") { val prev = mc.gui.screen(); mc.schedule { mc.gui.setScreen(PosMsgScreen(prev)) } }.withDependency { customOn }
    class PosMsg(var x: Double, var y: Double, var z: Double, var x2: Double? = null, var y2: Double? = null, var z2: Double? = null, var delay: Long = 0, var distance: Double? = 1.0, var color: String = "WHITE", var message: String = "") {
        val isBox get() = x2 != null && y2 != null && z2 != null
        fun box() = AABB(x, y, z, x2 ?: x, y2 ?: y, z2 ?: z)
        fun contains(px: Double, py: Double, pz: Double) = if (isBox) box().contains(px, py, pz) else Vec3(x, y, z).distanceTo(Vec3(px, py, pz)) <= (distance ?: 0.0)
    }
    val messages by ListSetting("Pos Messages", mutableListOf<PosMsg>())
    private val sent = IdentityHashMap<PosMsg, Boolean>(); private val due = IdentityHashMap<PosMsg, Long>()
    private val COLORS = mapOf("DARKBLUE" to 0x0000AA, "DARKGREEN" to 0x00AA00, "DARKAQUA" to 0x00AAAA, "DARKRED" to 0xAA0000, "DARKPURPLE" to 0xAA00AA, "GOLD" to 0xFFAA00, "GRAY" to 0xAAAAAA, "DARKGRAY" to 0x555555, "BLUE" to 0x5555FF, "GREEN" to 0x55FF55, "AQUA" to 0x55FFFF, "RED" to 0xFF5555, "LIGHTPURPLE" to 0xFF55FF, "YELLOW" to 0xFFFF55, "WHITE" to 0xFFFFFF, "BLACK" to 0x000000)
    val colorNames get() = COLORS.keys; private val colorCache = HashMap<String, Color>(); private val HEX = Regex("^#?([A-Fa-f0-9]{6}|[A-Fa-f0-9]{8})$")
    fun parseColor(text: String): Int? {
        HEX.matchEntire(text.trim())?.groupValues?.get(1)?.let { h -> return if (h.length == 6) (0xFF000000 or h.toLong(16)).toInt() else (h.substring(6).toLong(16) shl 24 or h.substring(0, 6).toLong(16)).toInt() }
        return COLORS[text.trim().uppercase().replace(" ", "").replace("_", "")]?.let { it or 0xFF000000.toInt() }
    }
    fun changed() { sent.clear(); due.clear(); colorCache.clear(); ModuleManager.saveConfigurations() }
    private const val EXAMPLE = "§6Someone§e is At <location>!"
    private val locationHud by HUD("Location Alert", "A teammate's location message.", false, 300, 90, 2.1f) { ex ->
        when { ex -> { text(EXAMPLE, 0, 0, Colors.WHITE, true); mc.font.width(EXAMPLE) to 9 }; !locationAlerts || alertTicksLeft <= 0 -> 0 to 0; else -> { text(alert, 0, 0, Colors.WHITE, true); alertSize } }
    }.withStateHash { if (locationAlerts && alertTicksLeft > 0) EngineerHudCache.mix(1L, System.identityHashCode(alert)) else 0L }
    private class Place(val call: String, val box: AABB, val phases: Int, vararg val names: String) { var heard = true; var said = true }
    private fun sec(vararg n: Int) = n.fold(0) { acc, s -> acc or (1 shl s) }
    private val SS = Place("At SS!", AABB(107.0, 120.0, 93.0, 110.0, 121.0, 95.0), sec(0, 1), "ss")
    private val PLACES = arrayOf(
        SS, Place("At EE2!", AABB(57.0, 109.0, 130.0, 59.0, 110.0, 132.0), sec(1, 2), "ee2", "early enter 2"),
        Place("At High EE2!", AABB(59.0, 132.0, 138.0, 62.0, 133.0, 140.0), sec(1, 2), "high ee2", "highee2", "hee2"),
        Place("At EE3!", AABB(1.0, 109.0, 103.0, 3.0, 110.0, 106.0), sec(2, 3), "ee3", "early enter 3", "early entry 3"),
        Place("At Core!", AABB(53.0, 115.0, 51.0, 56.0, 116.0, 54.0), sec(2, 3, 4), "core"),
        Place("Inside Goldor Tunnel!", AABB(52.0, 114.0, 55.0, 57.0, 116.0, 58.0), sec(4, 5), "tunnel"),
        Place("At 2 Safespot!", AABB(46.0, 109.0, 121.987, 49.0, 110.0, 121.988), sec(1, 2), "2 safespot", "ee2 safespot", "safespot ee2", "s2 safespot", "safespot s2"),
        Place("At 3 Safespot!", AABB(18.0, 121.0, 91.0, 19.0, 126.0, 99.0), sec(2, 3), "3 safespot", "ee3 safespot", "freaky ee3", "freak ee", "safespot s3", "safespot 3"),
        Place("At Split ee2!", AABB(58.0, 119.0, 124.0, 60.0, 123.0, 126.0), sec(1, 2), "split ee2", "splitee2", "mage term"),
        Place("At High 2 Safespot!", AABB(57.0, 127.0, 143.7, 70.0, 133.0, 146.7), sec(1, 2), "high 2 safespot", "high2 safespot", "h2 safespot"),
    )
    private val PARTY = Regex("^Party > (?:\\[[^]]*] )?(\\w{1,16}): (.*)$"); private val COLOR_CODE = Regex("§.")
    private var phase = 0; private var alert = ""; private var alertSize = 0 to 0; private var alertTicksLeft = 0; private var soundsLeft = 0
    private fun markAll(v: Boolean) { for (p in PLACES) { p.heard = v; p.said = v } }
    private fun placeIn(text: String): Place? { var best: Place? = null; var len = 0; for (p in PLACES) for (n in p.names) if (n.length > len && text.contains(n)) { best = p; len = n.length }; return best }
    private fun onPartyLine(sender: String, said: String) {
        if (!locationAlerts || !DungeonUtils.inDungeons) return; val body = said.trim()
        val line = if (body.length < 2) said else body.substring(0, 1).uppercase() + body.substring(1).lowercase()
        val verb = when { line.startsWith("At ") -> "At "; line.startsWith("Inside ") -> "Inside "; else -> return }
        val where = COLOR_CODE.replace(line.substring(verb.length), "")
        placeIn(where.lowercase())?.let { if (it.heard) return; it.heard = true }; if (hideOwn && sender == mc.user.name) return
        val code = DungeonUtils.dungeonTeammates.firstOrNull { it.name == sender }?.clazz?.takeIf { it != DungeonClass.EMPTY }?.colorCode ?: '6'
        alert = "§$code$sender§e is $verb$where!"; alertSize = mc.font.width(alert) to 9; alertTicksLeft = alertTicks; soundsLeft = soundRepeats
    }
    private fun activePhases() = when (phase) { 2 -> 1; 3 -> TermInfo.sectionNumber()?.takeIf { it in 1..30 }?.let { 1 or (1 shl it) } ?: 1; else -> 0 }
    init {
        on<MessageEvent.Chat> {
            when (message) {
                F7Boss.STORM_START -> { phase = 2; SS.heard = false; SS.said = false }
                F7Boss.GOLDOR_START -> { phase = 3; for (p in PLACES) if (p !== SS) { p.heard = false; p.said = false } }
                F7Boss.CORE_OPEN -> { phase = 0; markAll(true) }
                else -> if (message.startsWith("Party > ")) PARTY.matchEntire(message)?.let { onPartyLine(it.groupValues[1], it.groupValues[2]) }
            }
        }
        on<RenderExtractEvent> {
            if (!customOn || !showPositions || (onlyDungeons && !DungeonUtils.inDungeons)) return@on
            for (m in messages) {
                if (colorCache.size > 256) colorCache.clear(); val c = colorCache.getOrPut(m.color) { Color(parseColor(m.color) ?: -1) }
                val top = if (m.isBox) m.box().let { drawWireFrameBox(it, c, 2f, !throughWalls); Vec3(it.center.x, it.maxY + 0.3, it.center.z) }
                else { drawCylinder(Vec3(m.x, m.y, m.z), (m.distance ?: 0.0).toFloat(), 0.2f, c, thickness = 2f, depth = !throughWalls); Vec3(m.x, m.y + 0.5, m.z) }
                if (showText && m.message.isNotBlank()) drawText(m.message, top, 1f, !throughWalls)
            }
        }
        on<TickEvent.End> {
            val player = mc.player
            if (customOn && player != null && (!onlyDungeons || DungeonUtils.inDungeons)) {
                val now = System.currentTimeMillis()
                for (m in messages) {
                    if (m.contains(player.x, player.y, player.z)) { if (sent[m] != true) { sent[m] = true; due[m] = now + m.delay }; val at = due[m] ?: continue; if (now >= at) { due.remove(m); if (m.message.isNotBlank()) PartyChat.say(m.message) } }
                    else if (due.remove(m) != null || !oncePerWorld) sent[m] = false
                }
            }
            if (alertTicksLeft > 0) alertTicksLeft--; if (soundsLeft > 0) { soundsLeft--; sound.play() }
            if (!positional || phase == 0 || player == null) return@on; var active = -1
            for (p in PLACES) { if (p.heard || p.said) continue; if (active == -1) active = activePhases(); if ((p.phases and active) != 0 && p.box.contains(player.x, player.y, player.z)) { PartyChat.say(p.call); p.said = true } }
        }
        on<LevelEvent.Load> { sent.clear(); due.clear(); phase = 0; alertTicksLeft = 0; soundsLeft = 0; markAll(true) }
    }
}
class PosMsgScreen(private val previous: Screen?) : Screen(Component.literal("Positional Messages")) {
    private val list get() = PositionalMessages.messages; private var scroll = 0; private var scrollLeft = 0.0
    private val winW get() = min(620, width - 20); private val winH get() = min(300, height - 20)
    private val winX get() = (width - winW) / 2; private val winY get() = (height - winH) / 2
    private val listX get() = winX + 10; private val listY get() = winY + 38; private val listW get() = winW - 30; private val listH get() = winH - 74
    private val visible get() = max(1, listH / 24); private val msgW get() = listW - 366
    private val colorX get() = listX + msgW + 254; private val hereX get() = colorX + 74; private val delX get() = hereX + 36
    private val bottomY get() = winY + winH - 26; private val addBoxX get() = winX + winW - 104; private val addX get() = addBoxX - 94
    override fun init() {
        scroll = scroll.coerceIn(0, max(0, list.size - visible))
        for (i in scroll until min(list.size, scroll + visible)) {
            val m = list[i]; val y = listY + (i - scroll) * 24 + 4; var x = listX + 4
            fun box(w: Int, value: String, hint: String, max: Int, valid: (String) -> Boolean, set: (String) -> Unit) {
                EditBox(font, x, y, w, 16, Component.literal(hint)).apply {
                    setMaxLength(max); this.value = value; setHint(Component.literal("§8$hint")); setTextColor(if (valid(value)) -1 else 0xFFFF5555.toInt())
                    setResponder { t -> val ok = valid(t); setTextColor(if (ok) -1 else 0xFFFF5555.toInt()); if (ok) set(t) }; addRenderableWidget(this)
                }; x += w + 4
            }
            box(msgW, m.message, "Message", 256, { true }) { m.message = it }
            box(150, posText(m), "x y z or x y z x2 y2 z2", 120, { parsePos(it) != null }) { t -> val p = parsePos(t)!!; m.x = p[0]; m.y = p[1]; m.z = p[2]; if (p.size == 6) { m.x2 = p[3]; m.y2 = p[4]; m.z2 = p[5] } else { m.x2 = null; m.y2 = null; m.z2 = null } }
            box(44, m.delay.toString(), "ms", 6, { it.toLongOrNull()?.let { d -> d >= 0 } == true }) { m.delay = it.toLong() }
            box(40, m.distance?.let(::num) ?: "", "radius", 6, { it.isEmpty() || it.toDoubleOrNull()?.let { d -> d > 0 } == true }) { m.distance = it.toDoubleOrNull() }
            box(70, m.color, "color", 16, { PositionalMessages.parseColor(it) != null }) { m.color = it }
        }
    }
    override fun extractRenderState(g: GuiGraphicsExtractor, mx: Int, my: Int, a: Float) {
        val x = winX; val y = winY; val w = winW; val h = winH
        g.fill(x, y, x + w, y + h, 0xF0141414.toInt()); g.fill(x, y, x + w, y + 2, 0xFF55AAFF.toInt()); g.centeredText(font, "§lPositional Messages", x + w / 2, y + 8, -1)
        var hx = listX + 4; for ((l, cw) in arrayOf("Message" to msgW, "Position" to 150, "Delay" to 44, "Radius" to 40, "Color" to 70)) { g.text(font, l, hx + 2, listY - 11, 0xFF808080.toInt()); hx += cw + 4 }
        if (list.isEmpty()) g.centeredText(font, "§7No messages yet. Add one at where you stand.", x + w / 2, listY + listH / 2 - 4, -1)
        for (i in scroll until min(list.size, scroll + visible)) {
            val ry = listY + (i - scroll) * 24; if (mx in listX..listX + listW && my in ry until ry + 24) g.fill(listX, ry, listX + listW, ry + 24, 0x0FFFFFFF)
            PositionalMessages.parseColor(list[i].color)?.let { g.fill(colorX - 8, ry + 8, colorX - 2, ry + 14, it) }
            btn(g, "Here", hereX, ry + 4, 32, mx, my); btn(g, "§cX", delX, ry + 4, 16, mx, my)
        }
        if (list.size > visible) { val bx = x + w - 14; val th = max(20, listH * visible / list.size); val ty = listY + (listH - th) * scroll / (list.size - visible); g.fill(bx, listY, bx + 5, listY + listH, 0x18FFFFFF); g.fill(bx, ty, bx + 5, ty + th, 0xFF55AAFF.toInt()) }
        btn(g, "+ Add Here", addX, bottomY, 90, mx, my); btn(g, "+ Add Box Here", addBoxX, bottomY, 90, mx, my); g.text(font, "§8/posmsg add, list, remove, clear, colors", listX, bottomY + 4, -1)
        super.extractRenderState(g, mx, my, a)
    }
    private fun btn(g: GuiGraphicsExtractor, l: String, bx: Int, by: Int, bw: Int, mx: Int, my: Int) { val over = hit(mx, my, bx, by, bw); g.fill(bx, by, bx + bw, by + 16, if (over) 0x6455AAFF else 0x12FFFFFF); g.centeredText(font, l, bx + bw / 2, by + 4, if (over) -1 else 0xFFC0C0C0.toInt()) }
    private fun hit(mx: Int, my: Int, bx: Int, by: Int, bw: Int) = mx in bx..bx + bw && my in by..by + 16
    override fun mouseClicked(e: MouseButtonEvent, dbl: Boolean): Boolean {
        if (e.button() != InputConstants.MOUSE_BUTTON_LEFT) return super.mouseClicked(e, dbl)
        val mx = e.x().toInt(); val my = e.y().toInt(); val p = mc.player
        if (p != null && (hit(mx, my, addX, bottomY, 90) || hit(mx, my, addBoxX, bottomY, 90))) {
            val x = round(p.x); val y = round(p.y); val z = round(p.z)
            list.add(if (hit(mx, my, addBoxX, bottomY, 90)) PosMsg(x - 1, y, z - 1, x + 1, y + 2, z + 1, distance = null) else PosMsg(x, y, z))
            scroll = max(0, list.size - visible); PositionalMessages.changed(); click(); rebuildWidgets(); return true
        }
        for (i in scroll until min(list.size, scroll + visible)) {
            val ry = listY + (i - scroll) * 24 + 4
            if (hit(mx, my, delX, ry, 16)) { list.removeAt(i); PositionalMessages.changed(); click(); rebuildWidgets(); return true }
            if (p != null && hit(mx, my, hereX, ry, 32)) {
                val m = list[i]; val x = round(p.x); val y = round(p.y); val z = round(p.z)
                if (m.isBox) { val dx = m.x2!! - m.x; val dy = m.y2!! - m.y; val dz = m.z2!! - m.z; m.x = x - dx / 2; m.y = y; m.z = z - dz / 2; m.x2 = m.x + dx; m.y2 = y + dy; m.z2 = m.z + dz } else { m.x = x; m.y = y; m.z = z }
                PositionalMessages.changed(); click(); rebuildWidgets(); return true
            }
        }
        return super.mouseClicked(e, dbl)
    }
    override fun mouseScrolled(mx: Double, my: Double, h: Double, v: Double): Boolean {
        scrollLeft += v; val steps = scrollLeft.toInt(); scrollLeft -= steps; val to = (scroll - steps).coerceIn(0, max(0, list.size - visible)); if (to != scroll) { scroll = to; rebuildWidgets() }; return true
    }
    private fun click() = mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1f))
    override fun isPauseScreen() = false; override fun onClose() { PositionalMessages.changed(); mc.gui.setScreen(previous) }
    companion object {
        private val SEP = Regex("[\\s,]+")
        fun round(v: Double) = Math.round(v * 100) / 100.0
        fun num(v: Double) = if (v == floor(v)) v.toLong().toString() else String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')
        fun posText(m: PosMsg) = if (m.isBox) "${num(m.x)} ${num(m.y)} ${num(m.z)} ${num(m.x2!!)} ${num(m.y2!!)} ${num(m.z2!!)}" else "${num(m.x)} ${num(m.y)} ${num(m.z)}"
        fun parsePos(text: String): List<Double>? = text.trim().split(SEP).filter(String::isNotEmpty).takeIf { it.size == 3 || it.size == 6 }?.let { parts -> parts.map { it.toDoubleOrNull() ?: return null } }
    }
}
object PosMsgCommand {
    private typealias Ctx = CommandContext<FabricClientCommandSource>
    private typealias Node = ArgumentBuilder<FabricClientCommandSource, *>
    private val cachedNodes by lazy {
        val posmsg = tree("posmsg").build()
        buildList(EngineerClient.COMMANDS.size + 1) {
            add(posmsg)
            for (name in EngineerClient.COMMANDS) add(literal(name).then(posmsg).build())
        }
    }
    fun install() { ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ -> for (node in cachedNodes) dispatcher.root.addChild(node) } }
    private fun d(name: String) = argument(name, DoubleArgumentType.doubleArg()); private fun d(ctx: Ctx, name: String) = DoubleArgumentType.getDouble(ctx, name)
    private fun tail(withDistance: Boolean, add: (Ctx, Long, Double?, String, String) -> Unit): Node {
        val msg = argument("message", StringArgumentType.greedyString()).executes { ctx -> add(ctx, LongArgumentType.getLong(ctx, "delay"), if (withDistance) d(ctx, "distance") else null, StringArgumentType.getString(ctx, "color"), StringArgumentType.getString(ctx, "message")); 1 }
        val color = argument("color", StringArgumentType.word()).then(msg)
        return argument("delay", LongArgumentType.longArg(0)).then(if (withDistance) d("distance").then(color) else color)
    }
    private fun add(m: PosMsg, where: String) {
        if (PositionalMessages.parseColor(m.color) == null) return EngineerClient.msg("§cUnknown color ${m.color}§7, see /posmsg colors.")
        val list = PositionalMessages.messages; if (list.any { PosMsgScreen.posText(it) == PosMsgScreen.posText(m) && it.message == m.message }) return EngineerClient.msg("§cThis message already exists!")
        list.add(m); PositionalMessages.changed(); EngineerClient.msg("§7Message \"§f${m.message}§7\" added $where, with ${m.delay}ms delay.")
    }
    private fun tree(name: String) = literal(name).executes { mc.schedule { mc.gui.setScreen(PosMsgScreen(null)) }; 1 }.then(literal("gui").executes { mc.schedule { mc.gui.setScreen(PosMsgScreen(null)) }; 1 })
        .then(literal("add")
            .then(literal("at").then(d("x").then(d("y").then(d("z").then(tail(true) { c, dl, ds, col, msg -> val (x, y, z) = Triple(d(c, "x"), d(c, "y"), d(c, "z")); add(PosMsg(x, y, z, delay = dl, distance = ds, color = col, message = msg), "at $x, $y, $z, triggered up to $ds blocks away") })))))
            .then(literal("in").then(d("x").then(d("y").then(d("z").then(d("x2").then(d("y2").then(d("z2").then(tail(false) { c, dl, _, col, msg -> val x = d(c, "x"); val y = d(c, "y"); val z = d(c, "z"); val x2 = d(c, "x2"); val y2 = d(c, "y2"); val z2 = d(c, "z2"); add(PosMsg(x, y, z, x2, y2, z2, dl, null, col, msg), "in $x, $y, $z to $x2, $y2, $z2") }))))))))
            .then(literal("atself").then(tail(true) { _, dl, ds, col, msg -> val p = mc.player ?: return@tail; val x = PosMsgScreen.round(p.x); val y = PosMsgScreen.round(p.y); val z = PosMsgScreen.round(p.z); add(PosMsg(x, y, z, delay = dl, distance = ds, color = col, message = msg), "at $x, $y, $z, triggered up to $ds blocks away") })))
        .then(literal("remove").then(argument("index", IntegerArgumentType.integer(1)).executes { ctx -> val i = IntegerArgumentType.getInteger(ctx, "index"); val list = PositionalMessages.messages; if (i > list.size) EngineerClient.msg("§cThere's no message #$i.") else { list.removeAt(i - 1); PositionalMessages.changed(); EngineerClient.msg("§7Removed positional message #$i.") }; 1 }))
        .then(literal("clear").executes { PositionalMessages.messages.clear(); PositionalMessages.changed(); EngineerClient.msg("§7Cleared positional messages."); 1 })
        .then(literal("list").executes { val list = PositionalMessages.messages; EngineerClient.msg(if (list.isEmpty()) "§7No positional messages." else "§7Positional messages:\n" + list.withIndex().joinToString("\n") { (i, m) -> "§f${i + 1}§7: ${PosMsgScreen.posText(m)}, ${m.delay}ms${m.distance?.takeIf { !m.isBox }?.let { ", ${PosMsgScreen.num(it)} blocks" } ?: ""}, ${m.color}, \"§f${m.message}§7\"" }); 1 })
        .then(literal("colors").executes { EngineerClient.msg("§7Colors: §f${PositionalMessages.colorNames.joinToString(", ")}§7, or hex like #FF0000."); 1 })
}
