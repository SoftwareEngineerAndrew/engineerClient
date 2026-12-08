package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Module
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.*
import com.adm.utils.network.WebUtils.gson
import com.adm.utils.network.webSocket
import com.adm.utils.render.*
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.dungeon.ClearInfo
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.engineerclient.terminals.*
import com.engineerclient.terminals.sim.TermSimGUI
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.*
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.*
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.Ghast
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.*
import net.minecraft.world.level.block.*
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap

object TerracottaTimer : Module(name = "Terracotta Timer", description = "Displays the time until the terracotta respawns.") {
    private class Pot(val key: Long, val label: Vec3, @Volatile var ticks: Int) { var shown = -1; var text = "" }
    @Volatile private var pots = emptyArray<Pot>(); private var giants = false
    init {
        on<BlockUpdateEvent> { if (!giants && updated.block is FlowerPotBlock && DungeonUtils.inBoss) DungeonUtils.floor?.takeIf { it.floorNumber == 6 }?.let { f -> val k = pos.asLong(); if (pots.none { it.key == k }) pots = pots + Pot(k, Vec3.atCenterOf(pos), if (f.isMM) 240 else 300) } }
        on<TickEvent.Server> { val c = pots; if (c.isNotEmpty()) { var e = 0; for (p in c) if (--p.ticks <= 0) e++; if (e > 0) pots = c.filter { it.ticks > 0 }.toTypedArray() } }
        on<RenderExtractEvent> { val c = pots; if (c.isNotEmpty() && DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 6) for (p in c) { val t = p.ticks; if (t <= 0) continue; if (t != p.shown) { p.shown = t; p.text = "§${if (t > 100) 'a' else if (t > 40) '6' else 'c'}${t / 20}.${((t % 20) * 5).toString().padStart(2, '0')}s" }; drawText(p.text, p.label, 2f, false) } }
        on<MessageEvent.Chat> { if (message == "[BOSS] Sadan: ENOUGH!" && DungeonUtils.floor?.floorNumber == 6) { giants = true; pots = emptyArray() } }
        on<LevelEvent.Load> { pots = emptyArray(); giants = false }
    }
}

object LividSolver : Module(name = "Livid Solver", description = "Provides a visual cue for the correct Livid's location in the boss fight.") {
    private val hud by HUD("Invulnerability Timer", "Shows time remaining on Livid's invulnerability.") { ex ->
        val t = if (ex) 340 else if (inF5Boss() && invulnTicks > 0) (invulnTicks - ServerUtils.pingTicks).coerceAtLeast(0) else return@HUD 0 to 0; textDim(timerText(t), 0, 0)
    }.withStateHash { EngineerHudCache.tickWhile(inF5Boss() && invulnTicks > 0) }
    private val timerPrefix by BooleanSetting("Timer Prefix", true, desc = "\"Livid:\" in front of the timer."); private val highlightColor by ColorSetting("Highlight Color", Colors.MINECRAFT_LIGHT_PURPLE, true, desc = "Color of the highlight box around Livid.")
    private val tracer by BooleanSetting("Tracer", false, desc = "Draws a line to the correct Livid."); private val tracerColor by ColorSetting("Tracer Color", Colors.MINECRAFT_LIGHT_PURPLE, true, desc = "Color of the tracer.").withDependency { tracer }
    private val hideWrong by BooleanSetting("Hide Wrong Livids", false, desc = "Hides the other Livids once the correct one is known."); private val iceSprayAlert by BooleanSetting("Ice Spray Alert", false, desc = "Title and sound when Livid's invulnerability ends.")

    private val WOOL_POS = BlockPos(5, 108, 43); private val names = arrayOf("Vendetta", "Crossed", "Arcade", "Smile", "Doctor", "Purple", "Scream", "Frog", "Hockey"); private val codes = charArrayOf('f', 'd', 'e', 'a', '7', '5', '9', '2', 'c')
    private val wools = arrayOf(DyeColor.WHITE, DyeColor.MAGENTA, DyeColor.YELLOW, DyeColor.LIME, DyeColor.GRAY, DyeColor.PURPLE, DyeColor.BLUE, DyeColor.GREEN, DyeColor.RED).map { Blocks.WOOL.pick(it) }.toTypedArray()
    private val bodyNames = Array(names.size) { "${names[it]} Livid" }; private var livid = 8; private var known = false; private val bodies = arrayOfNulls<Player>(names.size)
    private var invulnTicks = 0; private var shownTicks = -1; private var shownText = ""; private var shownPrefix = true
    private fun inF5Boss() = DungeonUtils.inBoss && DungeonUtils.floor?.floorNumber == 5
    private fun found(i: Int) { if (!known || i != livid) { livid = i; known = true; modMessage("Found Livid: §${codes[i]}${names[i]}") } }
    @JvmStatic fun hidesWrong(e: Entity) = enabled && hideWrong && known && e is Player && inF5Boss() && e.plainTextName.let { it != bodyNames[livid] && it.endsWith(" Livid") && it in bodyNames }
    private fun timerText(t: Int): String { val p = ClickGUIModule.timerPrefixes && timerPrefix; if (t != shownTicks || p != shownPrefix) { shownText = "${if (p) "§bLivid: " else ""}${if (t > 260) "§a" else if (t > 130) "§e" else "§c"}${t}t "; shownTicks = t; shownPrefix = p }; return shownText }
    init {
        on<MessageEvent.Chat> { if (message == "[BOSS] Livid: Welcome, you've arrived right on time. I am Livid, the Master of Shadows." && DungeonUtils.inDungeons && DungeonUtils.floor?.floorNumber == 5) invulnTicks = 340 }
        on<BlockUpdateEvent> { if (pos == WOOL_POS && inF5Boss()) wools.indexOfFirst { it === updated.block }.takeIf { it >= 0 }?.let(::found) }
        on<TickEvent.End> { if (inF5Boss()) { wools.indexOfFirst { it === level.getBlockState(WOOL_POS).block }.takeIf { it >= 0 }?.let(::found); if (bodies[livid]?.isRemoved != false) bodies[livid] = level.players().firstOrNull { it.plainTextName == bodyNames[livid] } } }
        on<EntityEvent.SetData> { val p = entity as? Player ?: return@on; if (inF5Boss() && p.plainTextName == bodyNames[livid]) bodies[livid] = p }
        on<RenderExtractEvent> { if (known && inF5Boss() && mc.player?.getEffect(MobEffects.BLINDNESS) == null) bodies[livid]?.renderBoundingBox?.let { b -> drawStyledBox(b, highlightColor, BoxStyle.FILLED_OUTLINE, true); if (tracer && bodies[livid]?.isDeadOrDying == false) drawTracer(b.center, tracerColor, false) } }
        on<TickEvent.Server> { if (invulnTicks >= 0 && DungeonUtils.floor?.floorNumber == 5 && --invulnTicks == ServerUtils.pingTicks.coerceAtMost(339) && iceSprayAlert) mc.execute { alert("§bIce Spray Livid!") } }
        on<LevelEvent.Load> { livid = 8; known = false; bodies.fill(null); invulnTicks = 0 }
    }
}

object ExtraStats {
    enum class TeamStats(val personal: Boolean = false, val team: Boolean = false) { OFF, PERSONAL(personal = true), TEAM(team = true), BOTH(personal = true, team = true) }
    private const val SHOW_EXTRA_STATS = "                             > EXTRA STATS <"; private const val LEADS = "☠T+MCS▬ADE"
    private val defeated = Regex("^\\s*☠ Defeated (.+) in 0?([\\dhms ]+?)\\s*(\\(NEW RECORD!\\))?$"); private val teamScore = Regex("^\\s*Team Score: (\\d+) \\((.{1,2})\\)\\s?(\\(NEW RECORD!\\))?$")
    private val experience = Regex("^\\s*(\\+[\\d,.]+\\s?\\w+ Experience)\\s?(?:\\(.+\\))?$"); private val bitsLine = Regex("^\\s*(\\+\\d+ Bits)$")
    private val damageLine = Regex("^\\s*(Total Damage as .+: ([\\d,.]+)\\s?(\\(NEW RECORD!\\))?)$"); private val healLine = Regex("^\\s*(Ally Healing: ([\\d,.]+)\\s?(\\(NEW RECORD!\\))?)$")
    private val killsLine = Regex("^\\s*(Enemies Killed: (\\d+)\\s?(\\(NEW RECORD!\\))?)$"); private val deathsLine = Regex("^\\s*(Deaths: (\\d+))$"); private val secretsLine = Regex("^\\s*(Secrets Found: (\\d+))$")
    private val hiddenOnly = arrayOf(Regex("^\\s*(Master Mode)? ?(?:The)? Catacombs - (Entrance|Floor .{1,3})$"), Regex("^▬+$"), Regex("^\\s*\\+0 Experience \\(No Class Milestone Reached\\)$"), Regex("^\\s*The Catacombs - .+ Stats$"), Regex("^\\s*Master Mode Catacombs - .+ Stats$"), Regex("^\\s*Master Mode The Catacombs - .+ Stats$"))
    private var score = 0; private var scoreLetter: String? = null; private var bossKilled: String? = null; private val xp = ArrayList<String>(); private var timePB = false; private var scorePB = false
    private val combatStats = ArrayList<String>(); private var damage = "0"; private var enemyKill = "0"; private var heal = "0"; private val skillStats = ArrayList<String>(); private var deaths = 0; private var secretsFound = 0; private var bits: String? = null
    @Volatile var summaries = 0; private set

    private fun reset() { score = 0; scoreLetter = null; bossKilled = null; timePB = false; scorePB = false; xp.clear(); combatStats.clear(); skillStats.clear(); damage = "0"; enemyKill = "0"; heal = "0"; deaths = 0; secretsFound = 0; bits = null }
    fun install() {
        on<MessageEvent.Chat> { if (DungeonUtils.inDungeons && ClearInfo.extraStatsOn) if (message == SHOW_EXTRA_STATS) sendCommand("showextrastats") else if (mayBeStatsLine(message) && (read(message) || hiddenOnly.any { it.matches(message) })) cancel() }
        on<LevelEvent.Load> { reset() }; EventBus.subscribe(this)
    }
    private fun mayBeStatsLine(s: String): Boolean { for (c in s) if (c != ' ' && c != '\t' && c != '\n' && c != '\u000B' && c != '\u000C' && c != '\r') return LEADS.indexOf(c) >= 0; return false }
    private fun pb(r: String) = if (r.isNotEmpty()) "(NEW PB!)" else ""

    private fun read(line: String): Boolean {
        defeated.find(line)?.let { timePB = it.groupValues[3].isNotEmpty(); bossKilled = it.groupValues[1]; return it.value.length == line.length }
        teamScore.find(line)?.let { score = it.groupValues[1].toIntOrNull() ?: 0; scorePB = it.groupValues[3].isNotEmpty(); scoreLetter = it.groupValues[2]; return it.value.length == line.length }
        experience.find(line)?.let { xp.add("§3${it.groupValues[1].replace("Experience", "EXP").replace("Catacombs", "Cata")}"); return it.value.length == line.length }
        bitsLine.find(line)?.let { bits = it.groupValues[1]; return it.value.length == line.length }
        damageLine.find(line)?.let { damage = formatNumber(it.groupValues[2]) + pb(it.groupValues[3]); combatStats.add("§e${it.groupValues[1]}"); return it.value.length == line.length }
        healLine.find(line)?.let { heal = formatNumber(it.groupValues[2]) + pb(it.groupValues[3]); combatStats.add("§a${it.groupValues[1]}"); return it.value.length == line.length }
        killsLine.find(line)?.let { enemyKill = (it.groupValues[2].toIntOrNull() ?: 0).toString() + pb(it.groupValues[3]); combatStats.add(minOf(1, combatStats.size), "§b${it.groupValues[1]}"); return it.value.length == line.length }
        deathsLine.find(line)?.let { deaths = it.groupValues[2].toIntOrNull() ?: 0; if (ClearInfo.teamStats.personal) skillStats.add("§c${it.groupValues[1]}"); return it.value.length == line.length }
        secretsLine.find(line)?.let {
            secretsFound = it.groupValues[2].toIntOrNull() ?: 0; val mode = ClearInfo.teamStats
            if (mode.personal) skillStats.add(0, "§b${it.groupValues[1]}"); if (mode == TeamStats.BOTH) skillStats.add("")
            if (mode.team) { skillStats.add("§bTeam Secrets Found: ${DungeonUtils.secretCount}"); skillStats.add("§6Crypt: ${DungeonUtils.cryptCount}"); skillStats.add("§cTeam Deaths: ${DungeonUtils.deathCount}") }
            printSummary(); return it.value.length == line.length
        }
        return false
    }
    private fun withDetails(text: String, details: List<String>) = details.joinToString("\n").let { j -> Component.literal(getCenteredText(text)).withStyle { it.withClickEvent(ClickEvent.SuggestCommand(j)).withHoverEvent(HoverEvent.ShowText(Component.literal(j))) } }
    private fun printSummary() {
        val floor = DungeonUtils.floor; val time = DungeonUtils.dungeonTime; val boss = bossKilled
        val result = if (boss == null) "§c§lFAILED §a- §e$time" else "§aDefeated §c$boss §ain §e$time${if (timePB) " §d§l(NEW RECORD!)" else ""}"
        val scoreText = "§aScore: §6$score §a(§b$scoreLetter§a)${if (scorePB) " §d§l(NEW RECORD!)" else ""}" + if (bits != null && ClearInfo.showBits) "    §b$bits" else ""
        val out = Component.literal(getChatBreak()).append("\n\n").append(getCenteredText((if (floor?.isMM == true) "§cMaster Mode" else "§cThe Catacombs") + " §r- §e${floor?.name}")).append("\n\n").append(getCenteredText(result)).append("\n").append(getCenteredText(scoreText)).append("\n").append(withDetails("${xp.firstOrNull() ?: ""}${if (ClearInfo.showClassEXP) "  ${xp.getOrNull(1) ?: ""}" else ""}", xp)).append("\n")
        if (ClearInfo.showCombatStats) out.append(withDetails("§e$damage§r-§b$enemyKill§r-§a$heal", combatStats)).append("\n")
        val personal = "§b$secretsFound§r-§c$deaths"; val team = "§b${DungeonUtils.secretCount}§r-§6${DungeonUtils.cryptCount}§r-§c${DungeonUtils.deathCount}"
        when (ClearInfo.teamStats) { TeamStats.OFF -> null; TeamStats.PERSONAL -> personal; TeamStats.TEAM -> team; TeamStats.BOTH -> "$personal §r/ $team" }?.let { out.append(withDetails(it, skillStats)).append("\n") }
        if (ClearInfo.showTeammates) out.append(hexText(getCenteredText(DungeonUtils.dungeonTeammatesNoSelf.let { if (it.isEmpty()) "§3Solo" else it.joinToString("§r§f, ") { m -> "${m.clazz.hexCode}${m.name}" } }))).append("\n")
        modMessage(out.append("\n").append(Component.literal(getChatBreak())), ""); summaries++; reset()
    }
}

object MelodyMessage : Module(name = "Melody Message", description = "Helpful messages for the melody terminal in floor 7.") {
    private val melodyProgress by BooleanSetting("Melody Progress", false, desc = "Tells the party about melody terminal progress.")
    private val melodySendCoords by BooleanSetting("Melody Send Coords", false, desc = "Sends the coordinates of the melody terminal.").withDependency { melodyProgress }
    private val melodyOpen by BooleanSetting("Melody Open", false, desc = "Tells the party when you open the melody terminal.")
    private val melodyOpenText by StringSetting("Melody Open Text", "Melody open!", 64, desc = "The party message sent when you open melody.", placeholder = "Melody open!").withDependency { melodyOpen }
    private val melodyGui by HUD("Progress GUI", "Each teammate's melody: from the party link, Odin's socket, else party chat.", true) { ex ->
        var rows = 0; var cw = 0; val self = mc.user.name; if (ex) { cw = drawRow(preview, 0, self); rows = 1 }
        if (melodyWebSocket.connected || melodies.isNotEmpty()) { var r = 0; for ((n, d) in melodies) if (n != self) { cw = maxOf(cw, drawRow(d, r, n)); rows = maxOf(rows, r + 1); r++ } }
        (cell * 5 + 2 + cw) to (cell * rows)
    }.withStateHash { EngineerHudCache.tickWhile(melodies.isNotEmpty()) }
    private val showPlayer by SelectorSetting("Show Player", ShowPlayer.NONE, desc = "How player details should be rendered in the Melody GUI.")

    private val melodies = ConcurrentHashMap<String, MelodyData>(); private val socketNames = ConcurrentHashMap.newKeySet<String>()
    private val sent = MelodyData(null, null, null, DungeonClass.EMPTY); private val preview = MelodyData(3, 1, 2, DungeonClass.ARCHER); private val cell by lazy { getStringWidth("§d■") }

    val melodyWebSocket = webSocket {
        onMessage { message ->
            val u = try { gson.fromJson(message, UpdateMessage::class.java) } catch (_: Exception) { return@onMessage }
            val clazz = DungeonUtils.dungeonTeammates.find { it.name == u.username }?.clazz ?: return@onMessage
            val data = melodies[u.username]?.takeIf { !it.chat } ?: MelodyData(null, null, null, clazz).also { melodies[u.username] = it }
            socketNames += u.username; when (u.type) { 0 -> { melodies.remove(u.username); socketNames -= u.username }; 1 -> data.clay = u.slot; 2 -> data.purple = u.slot; 5 -> data.pane = u.slot }
        }
    }

    init {
        on<TerminalEvent.Open> { if (inLiveMelody(terminal.type)) { if (melodyOpen && melodyOpenText.isNotBlank()) PartyChat.say(melodyOpenText); if (melodySendCoords) sendChatMessage(getPositionString()) } }
        on<MessageEvent.Chat> { when (message) { "The Core entrance is opening!" -> { melodyWebSocket.shutdown(); melodies.clear(); socketNames.clear() }; "[BOSS] Goldor: Who dares trespass into my domain?" -> LocationUtils.lobbyId?.let { melodyWebSocket.connect("${ClickGUIModule.webSocketUrl}$it") } } }
        on<SetSlotEvent> { if (melodyProgress) onMelodySlot(slotIndex, itemStack.item) }
        on<LevelEvent.Load> { melodyWebSocket.shutdown(); melodies.clear(); socketNames.clear(); sent.clay = null; sent.purple = null; sent.pane = null }
        on<TerminalEvent.Close> { if (terminal.type == TerminalTypes.MELODY) melodyWebSocket.send(update(0, 0)) }
    }

    fun chatProgress(name: String, percent: Int) {
        val have = melodies[name]; if (have != null && !have.chat) return; val clay = when { percent >= 75 -> 4; percent >= 50 -> 3; percent >= 25 -> 2; else -> 1 }
        if (have == null) { val clazz = DungeonUtils.dungeonTeammates.firstOrNull { it.name.equals(name, true) }?.clazz ?: return; melodies[name] = MelodyData(null, null, clay, clazz).apply { chat = true } }
        else if ((have.clay ?: 1) < clay) have.clay = clay
    }
    fun socketProgress(): Map<String, Double> = buildMap { val self = mc.user.name; for ((n, d) in melodies) d.clay?.let { if (!d.chat && n != self) put(n, (it - 1).coerceIn(0, 4) / 4.0) } }
    fun socketMelody(): Set<String> = socketNames; fun chatDone(name: String? = null) { melodies.entries.removeIf { it.value.chat && (name == null || it.key.equals(name, true)) } }
    private fun inLiveMelody(type: TerminalTypes) = type == TerminalTypes.MELODY && DungeonUtils.getF7Phase() == M7Phases.P3 && mc.gui.screen() !is TermSimGUI

    private fun onMelodySlot(slot: Int, item: Item) {
        val term = TerminalUtils.currentTerm ?: return; if (!inLiveMelody(term.type)) return
        if (item == Items.DYED_TERRACOTTA.pick(DyeColor.LIME)) { val row = slot / 9; if (sent.clay == row) return; melodyWebSocket.send(update(1, row)); if (row == 2) PartyChat.say("Melody 33%") else if (row == 3) PartyChat.say("Melody 67%"); sent.clay = row; return }
        val purple = item == Items.STAINED_GLASS_PANE.pick(DyeColor.MAGENTA); if (!purple && item != Items.STAINED_GLASS_PANE.pick(DyeColor.LIME)) return
        val col = slot % 9 - 1; if (col !in 0..4 || slot >= 36) return
        if (purple && sent.purple != col) { sent.purple = col; melodyWebSocket.send(update(2, col)) } else if (!purple && sent.pane != col) { sent.pane = col; melodyWebSocket.send(update(5, col)) }
    }
    private fun update(type: Int, slot: Int) = gson.toJson(UpdateMessage(mc.user.name, type, slot))

    private fun GuiGraphicsExtractor.drawRow(data: MelodyData, row: Int, name: String): Int {
        val y = cell * row - 1; for (col in 0 until 5) text(if (data.chat) "§8■" else if (col == data.pane) "§a■" else if (col == data.purple) "§d■" else "§f■", cell * col, y)
        val clay = data.clay ?: return 0; val mode = showPlayer; val key = clay * 4 + mode.ordinal; val hex = data.dungeonClass.hexCode
        if (data.captionKey != key || data.captionName !== name || data.captionHex !== hex) {
            data.captionKey = key; data.captionName = name; data.captionHex = hex
            val tag = when (mode) { ShowPlayer.NONE -> ""; ShowPlayer.CLASS -> "$hex${data.dungeonClass.name.lowercase()}"; ShowPlayer.NAME -> "§6$name"; ShowPlayer.CLASS_AND_NAME -> "§6$name §8($hex${data.dungeonClass.name.lowercase()}§8)" }
            data.caption = hexText("$clay $tag").visualOrderText; data.captionWidth = mc.font.width(data.caption)
        }
        text(data.caption, cell * 5 + 2, y); return data.captionWidth
    }

    private data class UpdateMessage(val username: String, val type: Int, val slot: Int)
    private data class MelodyData(var purple: Int?, var pane: Int?, var clay: Int?, val dungeonClass: DungeonClass) { var chat = false; var captionKey = -1; var captionName: String? = null; var captionHex: String? = null; var caption: FormattedCharSequence = FormattedCharSequence.EMPTY; var captionWidth = 0 }
    private enum class ShowPlayer(private val label: String) { NONE("None"), CLASS("Class"), NAME("Name"), CLASS_AND_NAME("Class & Name"); override fun toString() = label }
}
