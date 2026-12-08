package com.engineerclient.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleSolvers
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.*
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.engineerclient.practice.*
import com.google.gson.*
import com.mojang.brigadier.arguments.*
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.*
import net.minecraft.core.component.DataComponents
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.*
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.*
import net.minecraft.world.item.MapItem
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.*
import java.lang.ref.WeakReference
import java.nio.file.*
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.*

object Relics : Module("Relics", null, Category.BOSS, "P5 relics: correct cauldron beacon and highlight, wrong cauldron click block, place times, PBs and a leap highlight.") {
    private val relicBeacon by BooleanSetting("Relic Beacon", true, desc = "Draws a beacon at your relic's cauldron.")
    private val cauldronHighlight by BooleanSetting("Cauldron Highlight", true, desc = "Boxes your relic's cauldron, seen through walls.")
    private val cauldronTracer by BooleanSetting("Cauldron Tracer", false, desc = "Draws a line to your relic's cauldron.")
    private val spawnHud by HUD("Relic Spawn HUD", "Time until the relics appear, from Necron's death throes.") { ex ->
        val pref = com.adm.features.impl.render.ClickGUIModule.timerPrefixes && spawnPrefix
        if (ex) return@HUD textDim(if (pref) "§dRelics: §a2.95s" else "§a2.95s", 0, 0, Colors.WHITE)
        val t = spawnIn; if (!enabled || t <= 0) 0 to 0 else textDim((if (pref) spawnTexts else bareSpawnTexts)((t - ServerUtils.pingTicks).coerceAtLeast(0).toDouble()), 0, 0, Colors.WHITE)
    }.withStateHash { EngineerHudCache.tickWhile(spawnIn > 0) }
    private val spawnPrefix by BooleanSetting("Relic Spawn Prefix", true, desc = "\"Relics:\" in front of the spawn time.")
    private val blockWrong by BooleanSetting("Block Wrong Cauldron", true, desc = "Right clicks on a cauldron that isn't your relic's do nothing.")
    private val allTimes by BooleanSetting("All Relic Times", true, desc = "Once all five relics are in, says in chat when each was placed.")
    private val leapHighlight by BooleanSetting("Relic Leap Highlight", true, desc = "Before P5, where the teammate below Necron's platform is in the leap menu.")
    private val look = LeapHighlightLook(this, "Relic Leap Look", { leapHighlight }, "someone is below Necron's platform", "Shows the highlight now, top right, as if someone were below Necron's platform. Turn it off after.", Color(170, 0, 255, 121 / 255f))
    private val relicPBs = PersonalBest(this, "Relics")
    private enum class Relic(val id: String, val colorCode: Char, val color: Color, val cauldron: BlockPos) {
        Green("GREEN_KING_RELIC", 'a', Colors.MINECRAFT_GREEN, BlockPos(49, 7, 44)), Red("RED_KING_RELIC", 'c', Colors.MINECRAFT_RED, BlockPos(51, 7, 42)),
        Purple("PURPLE_KING_RELIC", '5', Colors.MINECRAFT_DARK_PURPLE, BlockPos(54, 7, 41)), Orange("ORANGE_KING_RELIC", '6', Colors.MINECRAFT_GOLD, BlockPos(57, 7, 42)),
        Blue("BLUE_KING_RELIC", 'b', Colors.MINECRAFT_BLUE, BlockPos(59, 7, 44));
        val box = AABB(cauldron); val fill = color.withAlpha(0.3f)
    }
    private val PICKED = Regex("^(.+) picked the Corrupted (Red|Purple|Orange|Green|Blue) Relic!$")
    private val RELIC_BOX = AABB(51.5, 3.0, 73.5, 57.5, 8.0, 79.5)
    private var currentRelic: Relic? = null; private var relicPlaceTick = -1; private var p5At = -1
    private val placed = HashMap<Relic, Int>(); private var sent = false; private val inBoxSince = LinkedHashMap<String, Long>(); @Volatile private var spawnIn = 0
    private val spawnTexts = FormatCache(4) { "§dRelics: §a${String.format(Locale.ROOT, "%.2f", it / 20.0)}s" }
    private val bareSpawnTexts = FormatCache(4) { "§a${String.format(Locale.ROOT, "%.2f", it / 20.0)}s" }
    private fun relicAt(pos: BlockPos) = Relic.entries.firstOrNull { pos.x == it.cauldron.x && pos.z == it.cauldron.z && (pos.y == 7 || pos.y == 6) }
    private fun reset() { currentRelic = null; relicPlaceTick = -1; p5At = -1; placed.clear(); sent = false; inBoxSince.clear(); spawnIn = 0 }
    private fun drawHighlight(gfx: GuiGraphicsExtractor) {
        val self = mc.player ?: return
        val targets = if (look.preview) listOf(LeapHighlightLook.Target(1, "Teammate", "mage", self.skin, System.currentTimeMillis() / 3000 * 3000))
        else { val mates = DungeonUtils.leapTeammates; inBoxSince.entries.sortedBy { it.value }.mapNotNull { (n, s) -> mates.indexOfFirst { it.name == n }.takeIf { it in 0..3 }?.let { i -> LeapHighlightLook.Target(i, mates[i].name, mates[i].clazz.name.lowercase(), mates[i].playerSkin ?: self.skin, s) } } }
        look.draw(gfx, targets)
    }
    init {
        on<SetSlotEvent> { if (DungeonUtils.getF7Phase() == M7Phases.P5 && menu === mc.player?.inventoryMenu && slotIndex == 44) { currentRelic = Relic.entries.find { it.id == itemStack.itemId }; if (currentRelic != null && relicPlaceTick == -1) relicPlaceTick = 0 } }
        on<MessageEvent.Chat> { if (message.contains(" picked the Corrupted ")) PICKED.matchEntire(message)?.let { m -> if (m.groupValues[1] == mc.user.name) currentRelic = Relic.entries.find { it.name == m.groupValues[2] } } }
        on<BlockInteractEvent> {
            if (DungeonUtils.getF7Phase() != M7Phases.P5) return@on; val relic = currentRelic ?: return@on; val clicked = relicAt(pos) ?: return@on
            val name = mc.player?.mainHandItem?.hoverName?.string ?: ""; val holdingRelic = name.contains("Relic") || name.contains("SkyBlock Menu", true) || name.contains("Arrow")
            if (blockWrong && !(holdingRelic && clicked == relic)) { cancel(); EngineerClient.chat("§cBlocked a click on the wrong cauldron."); return@on }
            if (clicked == relic && relicPlaceTick >= 0 && mc.level?.getBlockState(pos)?.block.equalsOneOf(Blocks.CAULDRON, Blocks.ANVIL)) {
                relicPBs.time(relic.name, relicPlaceTick / 20f, message = "§${relic.colorCode}${relic.name} relic §7placed in §6"); relicPlaceTick = -2
            }
        }
        on<RenderExtractEvent> {
            if (DungeonUtils.getF7Phase() != M7Phases.P5) return@on; val r = currentRelic ?: return@on
            if (relicBeacon) drawCustomBeacon("", r.cauldron, r.color, distance = false); if (cauldronTracer) drawTracer(r.box.center, r.color, depth = false)
            if (cauldronHighlight) { drawFilledBox(r.box, r.fill, depth = false); drawWireFrameBox(r.box, r.color, depth = false) }
        }
        onReceive<ClientboundSoundPacket> { if (spawnIn == 0 && volume == 15f && pitch == 1f && y <= 100.0 && sound.value() == SoundEvents.WITHER_HURT && DungeonUtils.floor == Floor.M7 && DungeonUtils.inBoss) spawnIn = 59 }
        on<TickEvent.Server> {
            if (spawnIn > 0 && --spawnIn == 0) spawnIn = -1
            if (DungeonUtils.getF7Phase() == M7Phases.P5) { if (relicPlaceTick >= 0) relicPlaceTick++; if (p5At < 0 && DungeonUtils.floor == Floor.M7 && DungeonUtils.inBoss) p5At = F7Boss.ticks }
        }
        on<TickEvent.End> {
            val level = mc.level
            if (!leapHighlight || level == null || !(DungeonUtils.isFloor(7) && DungeonUtils.inBoss && DungeonUtils.getF7Phase() != M7Phases.P5)) inBoxSince.clear()
            else {
                val now = System.currentTimeMillis()
                for (m in DungeonUtils.leapTeammates) if (m.name != "Empty") {
                    val p = LeapTeammates.entity(m, level)
                    if (p == null || DeadPlayers.isDead(m) || !RELIC_BOX.contains(p.position())) inBoxSince.remove(m.name) else if (!LeapTeammates.inFlight(p)) inBoxSince.putIfAbsent(m.name, now)
                }
            }
            val p5Ticks = if (p5At < 0) -1 else F7Boss.ticks - p5At
            if (!allTimes || sent || p5Ticks < 0 || F7Boss.ended || !DungeonUtils.inBoss || level == null) return@on
            for (e in level.entitiesForRendering()) {
                if (e !is ArmorStand || Relic.entries.none { it !in placed && hypot(e.x - it.cauldron.x - 0.5, e.z - it.cauldron.z - 0.5) < 1.5 }) continue
                if (!e.getItemBySlot(EquipmentSlot.MAINHAND).itemId.ifEmpty { e.getItemBySlot(EquipmentSlot.HEAD).itemId }.contains("RELIC")) continue
                for (r in Relic.entries) if (r !in placed && hypot(e.x - r.cauldron.x - 0.5, e.z - r.cauldron.z - 0.5) < 1.5) placed[r] = p5Ticks
            }
            if (placed.size < Relic.entries.size) return@on; sent = true
            for (r in Relic.entries.sortedBy { placed[it] }) EngineerClient.chat("§${r.colorCode}${r.name} §aRelic placed in §e${String.format(Locale.ROOT, "%.2f", placed.getValue(r) / 20.0)}s§a.")
        }
        on<LevelEvent.Load> { reset() }
        EngineerHudCache.overlay("relic leap", { EngineerHudCache.tickWhile(enabled && leapHighlight && (look.preview || inBoxSince.isNotEmpty()) && look.screenAllows()) }, ::drawHighlight)
    }
}
object BossWaypoints {
    private var editMode = false
    private class Waypoint(val x: Double, val y: Double, val z: Double, val dx: Double, val dy: Double, val dz: Double, val color: String, val throughWall: Boolean, val floor: Int? = null, val phase: String? = null, var label: String? = null) {
        @Transient private var box: AABB? = null; @Transient private var parsed: Color? = null; @Transient private var top: Vec3? = null
        fun box() = box ?: AABB(x, y, z, x + dx, y + dy, z + dz).also { box = it }; fun color() = parsed ?: Color(color).also { parsed = it }
        fun top() = top ?: Vec3(x + dx / 2, y + dy + 0.5, z + dz / 2).also { top = it }
        fun showsIn(f: Int?, p: String?) = (floor == null || floor == f) && (phase == null || phase == p)
        fun at(px: Double, py: Double, pz: Double) = x == px && y == py && z == pz
        fun near(px: Double, py: Double, pz: Double, r: Double) = (x - px) * (x - px) + (y - py) * (y - py) + (z - pz) * (z - pz) < r * r
    }
    private class Saved(val waypoints: List<Waypoint>?)
    private val waypoints = CopyOnWriteArrayList<Waypoint>(); private val gson = GsonBuilder().create()
    private val dir get() = EngineerClient.mc.gameDirectory.toPath().resolve("config"); private val file get() = dir.resolve("engineerclient").resolve("boss-waypoints.json")
    private fun shown() = DungeonUtils.inDungeons && DungeonUtils.inBoss; private fun floorNow() = DungeonUtils.floor?.floorNumber; private fun phaseNow() = DungeonUtils.getF7Phase().takeIf { it != M7Phases.Unknown }?.name
    init {
        load()
        on<RenderExtractEvent> { if (shown() && waypoints.isNotEmpty()) { val f = floorNow(); val p = phaseNow(); for (w in waypoints) if (w.showsIn(f, p)) { drawFilledBox(w.box(), w.color(), depth = !w.throughWall); w.label?.let { drawText(it, w.top(), DungeonWaypoints.titleScale, !w.throughWall) } } } }
        on<BlockInteractEvent> { if (editMode && shown()) { val x = pos.x.toDouble(); val y = pos.y.toDouble(); val z = pos.z.toDouble(); val ex = waypoints.firstOrNull { it.at(x, y, z) }; if (ex != null) waypoints.remove(ex) else add(x, y, z, 1.0, 1.0, 1.0); save() } }
        registerAdm {
            then(literal("waypoint")
                .then(literal("add").then(xyz({ (x, y, z) -> add(x, y, z, 1.0, 1.0, 1.0); save() }, num("dx").then(num("dy").then(num("dz").executes { c -> val (x, y, z) = coords(c); add(x, y, z, d(c, "dx"), d(c, "dy"), d(c, "dz")); save(); 1 })))))
                .then(literal("remove").then(xyz({ (x, y, z) -> remove(x, y, z, 0.5) }, num("radius").executes { c -> val (x, y, z) = coords(c); remove(x, y, z, d(c, "radius")); 1 })))
                .then(literal("label").then(num("x").then(num("y").then(num("z").executes { c -> val (x, y, z) = coords(c); label(x, y, z, null); 1 }
                    .then(argument("text", StringArgumentType.greedyString()).executes { c -> val (x, y, z) = coords(c); label(x, y, z, StringArgumentType.getString(c, "text")); 1 })))))
                .then(literal("edit").executes { editMode = !editMode; EngineerClient.msg("§7Waypoint edit mode: ${if (editMode) "§aon" else "§coff"}"); 1 })
                .then(literal("clear").executes { waypoints.clear(); save(); EngineerClient.msg("§7Boss waypoints cleared."); 1 }))
        }
        EngineerClient.HELP += "§f /adm waypoint§7 add|remove <x y z> [dx dy dz | radius], label <x y z> [text], edit, clear — boss waypoints (Waypoints)"
    }
    private fun d(ctx: CommandContext<FabricClientCommandSource>, name: String) = DoubleArgumentType.getDouble(ctx, name)
    private fun coords(ctx: CommandContext<FabricClientCommandSource>) = Triple(d(ctx, "x"), d(ctx, "y"), d(ctx, "z"))
    private fun num(name: String) = argument(name, DoubleArgumentType.doubleArg())
    private fun xyz(run: (Triple<Double, Double, Double>) -> Unit, more: ArgumentBuilder<FabricClientCommandSource, *>) = num("x").then(num("y").then(num("z").executes { run(coords(it)); 1 }.then(more)))
    private fun add(x: Double, y: Double, z: Double, dx: Double, dy: Double, dz: Double) { if (waypoints.none { it.at(x, y, z) }) waypoints += Waypoint(x, y, z, dx, dy, dz, DungeonWaypoints.color.hex(true), !DungeonWaypoints.depthCheck, floorNow(), phaseNow()) }
    private fun label(x: Double, y: Double, z: Double, text: String?) { val w = waypoints.minByOrNull { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) + (it.z - z) * (it.z - z) }?.takeIf { it.near(x, y, z, 1.5) } ?: return EngineerClient.msg("§cNo waypoint there."); w.label = text; save() }
    private fun remove(x: Double, y: Double, z: Double, r: Double) { val before = waypoints.size; waypoints.removeIf { it.near(x, y, z, r) }; save(); EngineerClient.msg("§7Removed ${before - waypoints.size} waypoint(s).") }
    private fun save() { runCatching { Files.createDirectories(file.parent); val tmp = file.resolveSibling("boss-waypoints.json.tmp"); Files.writeString(tmp, gson.toJson(mapOf("waypoints" to waypoints))); Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }.onFailure { EngineerClient.logger.warn("[ec] Couldn't save boss waypoints", it) } }
    private fun load() {
        runCatching {
            if (Files.exists(file)) { gson.fromJson(Files.readString(file), Saved::class.java)?.waypoints?.let { waypoints += it }; return }
            val legacy = dir.resolve("blade-addons-waypoints.json"); if (!Files.exists(legacy)) return
            for (e in JsonParser.parseString(Files.readString(legacy)).asJsonObject.getAsJsonArray("waypoints")) {
                val o = e.asJsonObject
                fun f(k: String) = o.get(k).asDouble
                fun c(k: String) = (o.get(k).asFloat * 255).toInt().coerceIn(0, 255)
                waypoints += Waypoint(f("x"), f("y"), f("z"), f("dx"), f("dy"), f("dz"), Color(c("r"), c("g"), c("b"), o.get("a").asFloat).hex(true), o.get("throughWall")?.asBoolean ?: false)
            }; save()
        }.onFailure { EngineerClient.logger.error("[ec] Couldn't read boss waypoints", it); runCatching { if (Files.exists(file)) Files.copy(file, file.resolveSibling("boss-waypoints.json.bak"), StandardCopyOption.REPLACE_EXISTING) } }
    }
}
object TicTacToeSolver {
    enum class Target(private val label: String) { PARTY("Party"), SELF("Self"); override fun toString() = label }
    private val dropdown = DropdownSetting("Tic Tac Toe", desc = "Shows settings for the Tic Tac Toe puzzle solver.")
    private val solver = BooleanSetting("Tic Tac Toe Solver", true, desc = "Highlights the best button to press.").withDependency { dropdown.value }
    private val bestColorSetting = ColorSetting("Tic Tac Toe Best Color", Color(0, 255, 0, 0.6f), true, desc = "The move to make.").withDependency { dropdown.value && solver.value }
    private val showNextSetting = BooleanSetting("Tic Tac Toe Show Next", true, desc = "Shows your next move while the room thinks.").withDependency { dropdown.value && solver.value }
    private val nextColorSetting = ColorSetting("Tic Tac Toe Next Color", Color(255, 255, 0, 0.6f), true, desc = "Used when your next move depends on the room's.").withDependency { dropdown.value && solver.value && showNextSetting.value }
    private val countdownSetting = BooleanSetting("Tic Tac Toe Countdown", false, desc = "Shows the time until the room answers.").withDependency { dropdown.value && solver.value }
    private val sendMessageSetting = BooleanSetting("Tic Tac Toe Send Message", false, desc = "Says \"Tic Tac Toe done\" once the game can't be lost.").withDependency { dropdown.value && solver.value }
    private val blockWrongSetting = BooleanSetting("Tic Tac Toe Block Wrong Clicks", true, desc = "Blocks clicks that would lose the game.").withDependency { dropdown.value }
    private val messageToSetting = SelectorSetting("Tic Tac Toe Message To", Target.PARTY, desc = "Party chat or only you.").withDependency { dropdown.value && solver.value && sendMessageSetting.value }
    private val mc: Minecraft get() = Minecraft.getInstance()
    private val LINES = arrayOf(intArrayOf(0, 1, 2), intArrayOf(3, 4, 5), intArrayOf(6, 7, 8), intArrayOf(0, 3, 6), intArrayOf(1, 4, 7), intArrayOf(2, 5, 8), intArrayOf(0, 4, 8), intArrayOf(2, 4, 6))
    private var best: List<BlockPos> = emptyList(); private var next: List<BlockPos> = emptyList(); private var planned: Map<String, Int> = emptyMap()
    private var cells: Map<BlockPos, Int> = emptyMap(); private var above: Vec3? = null; private var lastBoard = ""; private var sent = false; private var replyAt = 0L
    private val countdownText = FormatCache(1) { "%.1f".format(it / 20.0) }; private var offIn = WeakReference<Any?>(null)
    private val values = HashMap<String, Int>(); private val chances = HashMap<String, Double>(); private val plans = HashMap<String, Pair<Double, Int>>()
    fun install() {
        for (s in arrayOf(dropdown, solver, bestColorSetting, showNextSetting, nextColorSetting, countdownSetting, sendMessageSetting, messageToSetting, blockWrongSetting)) PuzzleSolvers.registerSetting(s)
        on<LevelEvent.Load> { reset(); sent = false }
        on<TickEvent.End> { if (!PuzzleSolvers.enabled || !solver.value || !DungeonUtils.inClear || DungeonUtils.currentRoomName != "Tic Tac Toe") reset() else EngineerClient.safely("tic tac toe") { scan() } }
        on<BlockInteractEvent> { if (PuzzleSolvers.enabled && blockWrongSetting.value && DungeonUtils.inClear && DungeonUtils.currentRoomName == "Tic Tac Toe" && loses(lastBoard, cells[pos] ?: return@on)) { cancel(); PuzzleSolvers.blocked() } }
        on<RenderExtractEvent> {
            if (!PuzzleSolvers.enabled || !solver.value) return@on
            if (showNextSetting.value) for (p in next) buttonBox(p)?.let { drawFilledBox(it, if (next.size == 1) bestColorSetting.value else nextColorSetting.value, depth = true) }
            for (p in best) buttonBox(p)?.let { drawFilledBox(it, bestColorSetting.value, depth = true) }
            val left = replyAt - ServerUtils.serverTicks.toLong() - ServerUtils.pingTicks; if (countdownSetting.value && left > 0) above?.let { drawText(countdownText(left.toDouble()), it, 1.5f, false) }
        }
        SubscribeWhile.add(this, { if (offIn.get() !== mc.level) sent = false }, { reset(); offIn = WeakReference(mc.level) }) { PuzzleSolvers.enabled && solver.value }
    }
    private fun reset() { clear(); planned = emptyMap(); cells = emptyMap(); lastBoard = "" }
    private fun clear() { best = emptyList(); next = emptyList(); above = null; replyAt = 0 }
    private fun buttonBox(pos: BlockPos): AABB? { val level = mc.level ?: return null; val state = level.getBlockState(pos); if (!state.`is`(Blocks.STONE_BUTTON)) return null; val shape = state.getShape(level, pos); return if (shape.isEmpty) null else shape.bounds().move(pos).inflate(0.01) }
    private fun scan() {
        val level = mc.level ?: return; val me = mc.player ?: return
        val cx = Math.floorDiv(me.blockX + 200, 32) * 32 - 185; val cz = Math.floorDiv(me.blockZ + 200, 32) * 32 - 185
        val frames = level.getEntitiesOfClass(ItemFrame::class.java, AABB(cx - 9.0, 65.0, cz - 9.0, cx + 10.0, 74.0, cz + 10.0)) { it.item.item is MapItem && it.item.has(DataComponents.MAP_ID) }
        val board = CharArray(9) { ' ' }; var corner: BlockPos? = null; var alongX = true; var sign = 1
        for (frame in frames) {
            val data = level.getMapData(frame.item.get(DataComponents.MAP_ID) ?: continue) ?: continue
            sign = if (frame.direction == Direction.SOUTH || frame.direction == Direction.WEST) -1 else 1
            val at = frame.blockPosition(); alongX = frame.x % 0.5 == 0.0; var col = 0
            for (i in 2 downTo 0) { val p = if (alongX) at.offset(i * sign, 0, 0) else at.offset(0, 0, i * sign); val st = level.getBlockState(p); if (st.`is`(Blocks.STONE_BUTTON) || st.isAir) { corner = p; col = i; break } }
            val row = (72 - frame.y.toInt()).takeIf { it in 0..2 } ?: continue
            when (data.colors[8256].toInt() and 0xFF) { 114 -> board[row * 3 + col] = 'X'; 33 -> board[row * 3 + col] = 'O' }
        }
        if (board.count { it != ' ' } != frames.size) return; val now = String(board); if (now == lastBoard) return; lastBoard = now
        if (frames.size == 8) { if (!won(now, 'X')) { done(); PuzzleSolvers.onPuzzleComplete("Tic Tac Toe") }; clear(); return }
        if (won(now, 'O')) PuzzleSolvers.onPuzzleComplete("Tic Tac Toe")
        val origin = corner ?: return clear(); if (frames.isEmpty() || won(now, 'X') || won(now, 'O')) { clear(); return }
        fun toPos(i: Int) = BlockPos(if (alongX) origin.x - sign * (i % 3) else origin.x, 72 - i / 3, if (alongX) origin.z else origin.z - sign * (i % 3))
        cells = (0..8).associateBy(::toPos)
        if (frames.size % 2 == 0) { planned = answers(now); best = emptyList(); next = planned.values.distinct().map(::toPos); above = toPos(1).let { Vec3(it.x + 0.5, it.y + 1.5, it.z + 0.5) }; replyAt = ServerUtils.serverTicks.toLong() + 59 }
        else { best = (planned[now]?.let(::listOf) ?: moves(now)).map(::toPos); next = emptyList(); replyAt = 0 }
    }
    private fun loses(b: String, i: Int): Boolean {
        if (b.length != 9 || b[i] != ' ' || won(b, 'X') || won(b, 'O')) return false
        if (b.count { it != ' ' } % 2 == 1) return value(put(b, i, 'O'), 'X') == 1
        return replies(b).any { r -> val a = put(b, r, 'X'); r != i && !won(a, 'X') && value(put(a, i, 'O'), 'X') == 1 }
    }
    private fun done() { if (!sent && sendMessageSetting.value) { sent = true; if (messageToSetting.value == Target.PARTY) PartyChat.say("Tic Tac Toe done") else EngineerClient.chat("§aTic Tac Toe done") } }
    private fun won(b: String, p: Char) = LINES.any { (a, c, d) -> b[a] == p && b[c] == p && b[d] == p }
    private fun free(b: String) = b.indices.filter { b[it] == ' ' }
    private fun put(b: String, i: Int, p: Char) = b.replaceRange(i, i + 1, p.toString())
    private fun value(b: String, turn: Char): Int = values.getOrPut(b) {
        when { won(b, 'X') -> 1; won(b, 'O') -> -1; else -> free(b).map { value(put(b, it, turn), if (turn == 'X') 'O' else 'X') }.let { if (it.isEmpty()) 0 else if (turn == 'X') it.max() else it.min() } }
    }
    private fun bestMoves(b: String, turn: Char, wantMax: Boolean): List<Int> {
        val scores = free(b).associateWith { value(put(b, it, turn), if (turn == 'X') 'O' else 'X') }
        val target = (if (wantMax) scores.values.maxOrNull() else scores.values.minOrNull()) ?: return emptyList()
        return scores.filterValues { it == target }.keys.toList()
    }
    private fun replies(b: String) = bestMoves(b, 'X', true); private fun holds(b: String) = bestMoves(b, 'O', false)
    private fun moves(b: String): List<Int> { val scores = holds(b).associateWith { plan(put(b, it, 'O')).first }; val top = scores.values.maxOrNull() ?: return emptyList(); return scores.filterValues { it >= top - 1e-9 }.keys.toList() }
    private fun answers(b: String): Map<String, Int> {
        val spam = plan(b).second; val picked = LinkedHashMap<String, Int>()
        for (reply in replies(b)) { val after = put(b, reply, 'X'); if (won(after, 'X')) continue; val opts = moves(after); picked[after] = if (spam != reply && spam in holds(after)) spam else opts.firstOrNull { it in picked.values } ?: opts.firstOrNull() ?: continue }
        return picked
    }
    private fun chance(b: String): Double = chances.getOrPut(b) { if (won(b, 'X') || won(b, 'O')) 0.0 else holds(b).maxOfOrNull { plan(put(b, it, 'O')).first } ?: 0.0 }
    private fun plan(b: String): Pair<Double, Int> = plans.getOrPut(b) {
        val replies = replies(b); if (won(b, 'O') || free(b).size < 2) return@getOrPut 0.0 to -1
        var top = replies.sumOf { chance(put(b, it, 'X')) } / replies.size to -1
        for (cell in free(b)) {
            if (!replies.all { r -> r == cell || put(b, r, 'X').let { !won(it, 'X') && cell in holds(it) } }) continue
            val score = replies.sumOf { r -> val a = put(b, r, 'X'); if (r == cell) chance(a) else 1 + plan(put(a, cell, 'O')).first } / replies.size
            if (score > top.first + 1e-9) top = score to cell
        }
        top
    }
}
object CreeperBeamsDing {
    private val solverOn get() = PuzzleSolvers.settings["Creeper Beams"]?.value == true
    private val on = BooleanSetting("Creeper Beams Ding", false, desc = "Your own sound when you hit a lantern.").withDependency { solverOn }
    private val removeCreeperHurt = BooleanSetting("Remove Creeper Hurt", false, desc = "Mutes the creeper when two lanterns connect.").withDependency { solverOn && on.value }
    private val removeExplosion = BooleanSetting("Remove Explosion", false, desc = "Mutes the explosion when the puzzle is done.").withDependency { solverOn && on.value }
    private lateinit var ding: SoundOption; private val playDing = Runnable { ding.play() }
    fun install() {
        PuzzleSolvers.insertSettings("Reset Beams") { PuzzleSolvers.registerSetting(on); PuzzleSolvers.registerSetting(removeCreeperHurt); PuzzleSolvers.registerSetting(removeExplosion); ding = SoundOption(PuzzleSolvers, "minecraft:block.note_block.iron_xylophone", prefix = "Ding ") { solverOn && on.value } }
        onReceive<ClientboundSoundPacket> {
            if (!on.value || !PuzzleSolvers.enabled || DungeonUtils.currentRoomName != "Creeper Beams") return@onReceive
            val s = sound.value()
            when {
                s == SoundEvents.CREEPER_HURT || s == SoundEvents.CREEPER_PRIMED -> if (removeCreeperHurt.value) it.cancel()
                s == SoundEvents.GENERIC_EXPLODE.value() -> if (removeExplosion.value) it.cancel()
                ((s == SoundEvents.EXPERIENCE_ORB_PICKUP && abs(pitch - 0.7936508f) < 1e-3f) || (s == SoundEvents.ELDER_GUARDIAN_HURT && (abs(pitch - 1.3968254f) < 1e-3f || abs(pitch - 2f) < 1e-3f))) && ding.enabled -> { it.cancel(); Minecraft.getInstance().execute(playDing) }
            }
        }
        SubscribeWhile.add(this) { on.value && PuzzleSolvers.enabled }
    }
}
