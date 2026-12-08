package com.engineerclient.dungeon

import com.adm.AdmMod.mc as admMc
import kotlin.collections.ArrayDeque
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.boss.ExtraStats
import com.adm.features.impl.dungeon.MapInfo
import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.handlers.schedule
import com.adm.utils.render.text
import com.adm.utils.skyblock.PartyUtils
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.clearbreakdown.*
import com.engineerclient.hud.*
import com.engineerclient.lcm.*
import com.engineerclient.party.PartyChat
import com.engineerclient.render.Vignette
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.brigadier.arguments.*
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import java.lang.ref.WeakReference
import java.util.*
import kotlin.math.ceil

internal fun showTitle(text: String, seconds: Double) = mc.gui.hud.run { setTimes(0, (seconds * 20).toInt().coerceAtLeast(1), 0); setTitle(Component.literal(text.replace('&', '§'))) }
private var alphaIp: String? = null; private var alphaHost = false
internal fun onAlpha(): Boolean {
    if (mc.hasSingleplayerServer()) return false; val ip = mc.currentServer?.ip ?: return false
    if (ip != alphaIp) { val h = ip.trim().lowercase().substringBefore(':').trimEnd('.'); alphaHost = h == "alpha.hypixel.net" || h.endsWith(".alpha.hypixel.net"); alphaIp = ip }
    return alphaHost
}
internal fun registerAdm(build: LiteralArgumentBuilder<FabricClientCommandSource>.() -> Unit) = ClientCommandRegistrationCallback.EVENT.register { d, _ -> for (n in EngineerClient.COMMANDS) d.register(literal(n).apply(build)) }
internal class SoundOption(module: Module, default: String, pitch: Float = 1f, prefix: String = "", start: Boolean = true, shown: () -> Boolean = { true }) {
    private val on = module.registerSetting(BooleanSetting("${prefix}Sound", start, desc = "Play a sound with it.").withDependency { shown() })
    private val id = module.registerSetting(StringSetting("${prefix}Sound Id", default, 64, desc = "Sound id, as /playsound takes it.", placeholder = "").withDependency { shown() && on.value })
    private val pitch = module.registerSetting(NumberSetting("${prefix}Sound Pitch", pitch, 0.1..2.0, 0.01f, desc = "Pitch.").withDependency { shown() && on.value })
    private val volume = module.registerSetting(NumberSetting("${prefix}Sound Volume", 1f, 0.1..1.0, 0.01f, desc = "Volume.").withDependency { shown() && on.value })
    init { module.registerSetting(ActionSetting("${prefix}Play Sound", desc = "Plays it.") { force() }.withDependency { shown() && on.value }) }
    val enabled get() = on.value; fun play() { if (on.value) force() }; private fun force() = playSoundSettings(Triple(id.value, volume.value, pitch.value))
}

object ClearInfo : Module("Clear Info", null, Category.DUNGEON, "Map info, score times, room alerts, end of run stats and the clear breakdown.") {
    private val mapDrop by DropdownSetting("Map Info", true, desc = "Score, secrets and the missing bonus, as LCM shows them.")
    val mapInfo by BooleanSetting("Enable Map Info", true, desc = "The 300 alert, portal highlight and the HUD.").withDependency { mapDrop }
    private val mapHud by HUD("Map Info HUD", "Secrets found, missing and total, unknown secrets, score and the missing bonus.") { ex -> if (!mapInfo && !ex) 0 to 0 else LcmMapInfo.render(this, ex) }.withStateHash { if (mapInfo) LcmMapInfo.hash() else 0L }.withDependency { mapDrop && mapInfo }
    val disableInBoss by PhaseSetting("Disable in boss", mapHud, HudPhaseRules.CLEAR, true, desc = "No HUD in the boss.").withDependency { mapDrop && mapInfo }
    val scoreAlert by BooleanSetting("300 Score Alert", true, desc = "A title and the run time in chat at 300.").withDependency { mapDrop && mapInfo }
    val scoreAlertText by StringSetting("300 Alert Text", "&c300 Score!", desc = "The 300 title; & for colours.", placeholder = "&c300 Score!").withDependency { mapDrop && mapInfo && scoreAlert }
    val highlightPortal by BooleanSetting("Highlight Portal", true, desc = "Highlights the blood portal, colored by score.").withDependency { mapDrop && mapInfo }
    val portalUnderS by ColorSetting("Portal Under S", Colors.MINECRAFT_RED.withAlpha(0.5f), true, desc = "Portal color under 270. Alpha 0 hides it.").withDependency { mapDrop && mapInfo && highlightPortal }
    val portalS by ColorSetting("Portal S", Colors.MINECRAFT_YELLOW.withAlpha(0.5f), true, desc = "Portal color from 270. Alpha 0 hides it.").withDependency { mapDrop && mapInfo && highlightPortal }
    val portalSPlus by ColorSetting("Portal S+", Colors.MINECRAFT_GREEN.withAlpha(0.5f), true, desc = "Portal color from 300. Alpha 0 hides it.").withDependency { mapDrop && mapInfo && highlightPortal }
    val paulScore by SelectorSetting("Paul Score", PaulScore.Mode.AUTO, desc = "Whether Paul's +10 counts: Auto goes by the mayor.").withDependency { mapDrop }
    private val skipDrop by DropdownSetting("Skip Counter", false, desc = "Secrets skipped against how many 300 lets you skip.")
    private val skipHud by HUD("Skip Counter HUD", "Secrets left behind in rooms you or your team left, and how many you can skip.") { ex -> SkipCounter.render(this, ex) }.withStateHash { SkipCounter.hash() }.withDependency { skipDrop }
    val skipBonusM67 by NumberSetting("Planned Bonus M6/M7", 9.0, 0.0..18.0, 1.0, desc = "Bonus score you plan to get: crypts, Mimic, Prince, bats.").withDependency { skipDrop }
    val skipBonusOther by NumberSetting("Planned Bonus Other", 7.0, 0.0..18.0, 1.0, desc = "The same on other floors.").withDependency { skipDrop }
    val skipHideInBoss by PhaseSetting("Hide Skip Counter In Boss", skipHud, HudPhaseRules.CLEAR, true, desc = "No skip counter in the boss.").withDependency { skipDrop }
    val skipHudActive get() = enabled && skipHud.enabled
    private val scoreDrop by DropdownSetting("Score Time", false, desc = "The run time at S and at the S+ secrets.")
    val scoreTime by BooleanSetting("Enable Score Time", true, desc = "Says the run time at each.").withDependency { scoreDrop }
    val showS by BooleanSetting("S Score", true, desc = "When the score reaches 270.").withDependency { scoreDrop && scoreTime }
    val sText by StringSetting("S Text", "&eS", desc = "What the S line says; & for colours.", placeholder = "&eS").withDependency { scoreDrop && scoreTime && showS }
    val showMinSecrets by BooleanSetting("Min Secrets", false, desc = "When the secrets needed for S+ are found.").withDependency { scoreDrop && scoreTime }
    val scoreTitle by BooleanSetting("Score Time Title", true, desc = "A title as well as the chat line.").withDependency { scoreDrop && scoreTime }
    internal val scoreSound = SoundOption(this, "minecraft:entity.experience_orb.pickup", prefix = "Score Time ") { scoreDrop && scoreTime }
    private val roomDrop by DropdownSetting("Room Alerts", false, desc = "A title when your room is cleared or has all its secrets.")
    val roomAlerts by BooleanSetting("Enable Room Alerts", true, desc = "Titles for the room you are in.").withDependency { roomDrop }
    val cleared by BooleanSetting("Cleared", true, desc = "When your room gets its checkmark.").withDependency { roomDrop && roomAlerts }
    val secretsDone by BooleanSetting("Secrets Done", true, desc = "When your cleared room turns green.").withDependency { roomDrop && roomAlerts }
    val alertStyle by SelectorSetting("Alert Style", RoomAlerts.Style.TITLE, desc = "A title, or the screen's edges glowing in the alert's color.").withDependency { roomDrop && roomAlerts }
    val displayTime by NumberSetting("Display Time", 0.5, 0.1..3.0, 0.1, desc = "How long the alert stays.", unit = "s").withDependency { roomDrop && roomAlerts }
    val keyRooms by SelectorSetting("Key Rooms", RoomAlerts.Rush.NOT, desc = "Key rooms are the ones next to a wither or blood door.").withDependency { roomDrop && roomAlerts }
    val noBlood by BooleanSetting("No Blood Room", false, desc = "No alert for the blood room.").withDependency { roomDrop && roomAlerts }
    val clearedColor by ColorSetting("Cleared Color", Colors.WHITE, false, desc = "Room cleared with secrets left.").withDependency { roomDrop && roomAlerts }
    val allDoneColor by ColorSetting("Cleared All Color", Colors.MINECRAFT_GREEN, false, desc = "Room cleared with every secret found.").withDependency { roomDrop && roomAlerts }
    val secretsColor by ColorSetting("Secrets Done Color", Colors.MINECRAFT_AQUA, false, desc = "Secrets done in a cleared room.").withDependency { roomDrop && roomAlerts }
    internal val roomSound = SoundOption(this, "block.note_block.pling", prefix = "Room Alert ") { roomDrop && roomAlerts }
    private val statsDrop by DropdownSetting("Extra Stats", false, desc = "Hypixel's end of run stats in one message.")
    val extraStats by BooleanSetting("Enable Extra Stats", true, desc = "Replaces the end of run stats in chat.").withDependency { statsDrop }
    val showBits by BooleanSetting("Show Bits", true, desc = "Show bits earned.").withDependency { statsDrop && extraStats }
    val showClassEXP by BooleanSetting("Show Class EXP", true, desc = "Show class experience.").withDependency { statsDrop && extraStats }
    val showCombatStats by BooleanSetting("Show Combat Stats", true, desc = "Show damage, enemy kills and healing.").withDependency { statsDrop && extraStats }
    val teamStats by SelectorSetting("Show Team Stats", ExtraStats.TeamStats.BOTH, desc = "Personal stats, the team's or both.").withDependency { statsDrop && extraStats }
    val showTeammates by BooleanSetting("Show Teammates", false, desc = "Show teammates.").withDependency { statsDrop && extraStats }
    private val breakdownDrop by DropdownSetting("Clear Breakdown", false, desc = "Everyone's secrets at the end of a run, below Extra Stats.")
    val clearBreakdown by BooleanSetting("Enable Clear Breakdown", true, desc = "Each player's secrets at the end of every run.").withDependency { breakdownDrop }
    val breakdownMode by SelectorSetting("Breakdown", ClearBreakdown.Mode.FULL, desc = "Just secret totals, or rooms cleared and secrets by room too.").withDependency { breakdownDrop && clearBreakdown }
    val mapInfoOn get() = enabled && mapInfo; val scoreTimeOn get() = enabled && scoreTime; val roomAlertsOn get() = enabled && roomAlerts
    val extraStatsOn get() = enabled && extraStats; val clearBreakdownOn get() = enabled && clearBreakdown
    fun install() { MapInfo.install(); ScoreTime.install(); RoomAlerts.install(); ExtraStats.install(); ClearBreakdown.install(); SkipCounter.install() }
}
object ScoreTime {
    private var saidS = false; private var saidSecrets = false; private var offIn = WeakReference<Any?>(null)
    fun install() {
        on<LevelEvent.Load> { saidS = false; saidSecrets = false }
        on<ScoreUpdateEvent> {
            if (!saidS && score >= 270 && ClearInfo.showS && DungeonUtils.inDungeons) { saidS = true; mc.execute { say(ClearInfo.sText) } }
            if (!saidSecrets && ClearInfo.showMinSecrets && DungeonUtils.inClear && secretsMet()) { saidSecrets = true; mc.execute { say("&bMin Secrets") } }
        }
        SubscribeWhile.add(this, { if (offIn.get() !== mc.level) { saidS = false; saidSecrets = false } }, { offIn = WeakReference(mc.level) }) { ClearInfo.scoreTimeOn && (ClearInfo.showS || ClearInfo.showMinSecrets) }
    }
    private fun secretsMet() = DungeonUtils.neededSecretsAmount.let { it > 0 && DungeonUtils.secretCount >= it && runSeconds(DungeonUtils.dungeonTime) >= 20 }
    private fun say(what: String) {
        val time = DungeonUtils.dungeonTime; val s = runSeconds(time)
        val text = "$what &breached at &a${if (s < 0) time else "${s / 60}:${(s % 60).toString().padStart(2, '0')}"} &7(${DungeonUtils.floor?.name ?: "?"})"
        EngineerClient.chat(text.replace('&', '§')); if (ClearInfo.scoreTitle) showTitle(text, 1.5); ClearInfo.scoreSound.play()
    }
    private fun runSeconds(time: String): Int {
        var total = 0; var value = 0; var digits = false; var any = false
        for (c in time) {
            if (c in '0'..'9') { value = value * 10 + (c - '0'); digits = true; continue }
            val unit = when (c) { 'h' -> 3600; 'm' -> 60; 's' -> 1; else -> 0 }; if (digits && unit != 0) { total += value * unit; any = true }; value = 0; digits = false
        }
        return if (any) total else -1
    }
}
object RoomAlerts {
    enum class Style(private val label: String) { TITLE("Title"), VIGNETTE("Vignette"); override fun toString() = label }
    enum class Rush(private val label: String) { ANY("Always"), ONLY("Only Key Rooms"), NOT("Not Key Rooms"); override fun toString() = label }
    private var vignetteColor = 0; private var vignetteStart = 0L; private var vignetteMs = 0L
    private val marks: MutableMap<DungeonRoom, MapCheckmark> = Collections.synchronizedMap(IdentityHashMap())
    fun install() {
        on<CheckmarkUpdateEvent> { val r = room; val m = checkmark; val b = marks.put(r, m); mc.execute { onMark(r, b, m) } }
        on<LevelEvent.Load> { marks.clear() }; SubscribeWhile.add(this, { marks.clear() }) { ClearInfo.roomAlertsOn }
        EngineerHudCache.overlay("room alert vignette", { EngineerHudCache.tickWhile(vignetteLeft() > 0) }, ::drawVignette)
    }
    private fun onMark(room: DungeonRoom, before: MapCheckmark?, mark: MapCheckmark) {
        if (!ClearInfo.roomAlertsOn || !DungeonUtils.inClear || DungeonUtils.currentRoom !== room || room.type == RoomType.FAIRY || room.type == RoomType.ENTRANCE || (ClearInfo.noBlood && room.type == RoomType.BLOOD)) return
        val key = DungeonScan.doors.values.any { (it.type == DoorType.Wither || it.type == DoorType.Blood) && (DungeonScan.tiles.getOrNull(it.originTileIndex)?.room === room || DungeonScan.tiles.getOrNull(it.destinationTileIndex)?.room === room) }
        if ((ClearInfo.keyRooms == Rush.ONLY && !key) || (ClearInfo.keyRooms == Rush.NOT && key)) return
        val wasCleared = before == MapCheckmark.WHITE || before == MapCheckmark.GREEN
        val (text, color) = when {
            mark == MapCheckmark.WHITE && !wasCleared && ClearInfo.cleared -> "Room Cleared!" to ClearInfo.clearedColor
            mark == MapCheckmark.GREEN && before == MapCheckmark.WHITE && ClearInfo.secretsDone && (room.data?.maxSecrets ?: 0) > 0 -> "Secrets Done!" to ClearInfo.secretsColor
            mark == MapCheckmark.GREEN && !wasCleared && ClearInfo.cleared -> "Room Cleared!" to ClearInfo.allDoneColor; else -> return
        }
        val rgb = color.rgba and 0xFFFFFF
        if (ClearInfo.alertStyle == Style.VIGNETTE) { vignetteColor = rgb; vignetteStart = System.currentTimeMillis(); vignetteMs = (ClearInfo.displayTime * 1000).toLong() }
        else mc.gui.hud.apply { setTimes(0, (ClearInfo.displayTime * 20).toInt().coerceAtLeast(1), 0); setTitle(Component.literal(text).withColor(rgb)) }
        ClearInfo.roomSound.play()
    }
    private fun vignetteLeft() = vignetteMs - (System.currentTimeMillis() - vignetteStart)
    private fun drawVignette(gfx: GuiGraphicsExtractor) { val left = vignetteLeft(); if (left > 0) Vignette.draw(gfx, vignetteColor, (140f * left / vignetteMs).toInt()) }
}
object SkipCounter {
    private val at = HashMap<String, DungeonRoom>(); private val visited = HashSet<DungeonRoom>(); private val dropped = HashSet<DungeonRoom>()
    private var open: Set<DungeonRoom> = emptySet(); private var back: Map<DungeonRoom, DungeonRoom> = emptyMap(); private var backVersion = -1; private var moved = false
    private var cachedSkipped = Int.MIN_VALUE; private var cachedAllowed = Int.MIN_VALUE; private var cachedLine = ""; private var cachedLineWidth = 0
    private val exampleLine = line(4, 9); private var exampleLineWidth = -1
    fun install() {
        ClientTickEvents.END_CLIENT_TICK.register { if (ClearInfo.enabled) EngineerClient.safely("skip counter") { tick() } }
        on<LevelEvent.Load> { at.clear(); visited.clear(); dropped.clear(); open = emptySet(); back = emptyMap(); backVersion = -1; cachedSkipped = Int.MIN_VALUE; cachedAllowed = Int.MIN_VALUE }
        EventBus.subscribe(this)
    }
    private fun tick() {
        if (!ClearInfo.skipHudActive || !DungeonUtils.inDungeons || DungeonUtils.inBoss) return
        val me = admMc.user.name
        for (p in DungeonUtils.dungeonTeammates) {
            if (p.isDead) { if (at.remove(p.name) != null) moved = true; continue }
            val room = (if (p.name == me) DungeonUtils.currentRoom else roomOf(p)) ?: continue
            if (at.put(p.name, room) !== room) moved = true; visited += room; dropped -= room
        }
        DoorGraph.links(); if (DoorGraph.version != backVersion) { backVersion = DoorGraph.version; back = towardEntrance(); moved = true }
        if (moved) { moved = false; open = openNow() }
    }
    private fun roomOf(p: DungeonPlayer): DungeonRoom? {
        p.entity?.let { return RoomTracker.roomAt(it.x, it.z) }; if (p.mapPos.data == 0L) return null
        return RoomTracker.roomAt(((p.mapPos.x + 128) / 2.0 - DungeonScan.startX) * 32.0 / DungeonScan.roomGap - 200, ((p.mapPos.z + 128) / 2.0 - DungeonScan.startY) * 32.0 / DungeonScan.roomGap - 200)
    }
    private fun towardEntrance(): Map<DungeonRoom, DungeonRoom> {
        val start = DungeonScan.rooms.firstOrNull { it.type == RoomType.ENTRANCE } ?: return emptyMap()
        val links = DoorGraph.links(); val back = HashMap<DungeonRoom, DungeonRoom>(); val q = ArrayDeque(listOf(start)); val seen = hashSetOf(start)
        while (q.isNotEmpty()) { val r = q.removeFirst(); for (n in links[r].orEmpty()) if (seen.add(n)) { back[n] = r; q += n } }
        return back
    }
    private fun openNow(): Set<DungeonRoom> {
        val near = HashSet<DungeonRoom>(); val far = HashSet<DungeonRoom>()
        for (r in at.values) { near += r; if (r.type == RoomType.BLOOD) continue; var p = back[r]; var s = 1; while (p != null) { (if (s <= 3) near else far) += p; p = back[p]; s++ } }
        for (r in far) if (r !in near) dropped += r; return near - dropped
    }
    private fun shown() = DungeonUtils.inDungeons
    val hash = EngineerHudCache.oncePerTick { val f = DungeonUtils.floor; val t = if (f == null || !shown()) 0 else total(); if (f == null || t <= 0) 0L else EngineerHudCache.mix(skipped() + 1L, allowed(f, t)) }
    fun render(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        if (example) { if (exampleLineWidth < 0) exampleLineWidth = admMc.font.width(exampleLine); g.text(exampleLine, 1, 1); return exampleLineWidth + 2 to admMc.font.lineHeight + 1 }
        if (!shown()) return 0 to 0; val floor = DungeonUtils.floor ?: return 0 to 0; val total = total(); if (total <= 0) return 0 to 0
        val s = skipped(); val a = allowed(floor, total)
        if (s != cachedSkipped || a != cachedAllowed) { cachedSkipped = s; cachedAllowed = a; cachedLine = line(s, a); cachedLineWidth = admMc.font.width(cachedLine) }
        g.text(cachedLine, 1, 1); return cachedLineWidth + 2 to admMc.font.lineHeight + 1
    }
    private fun line(skipped: Int, allowed: Int): String { val left = allowed - skipped; val c = if (left < 0) "§c" else if (left <= 1) "§e" else "§a"; return "§7Skipped: $c$skipped§7/§f$allowed" + if (left < 0) " §c(${-left} over)" else " §7($c$left§7 left)" }
    private fun total() = DungeonUtils.totalSecrets.takeIf { it > 0 } ?: DungeonScan.rooms.let { rs -> if (rs.isEmpty() || rs.any { it.data == null }) 0 else rs.sumOf { it.data?.maxSecrets ?: 0 } }
    private fun skipped(): Int {
        val solo = DungeonUtils.dungeonTeammates.size <= 1; val here = DungeonUtils.currentRoom
        return DungeonScan.rooms.sumOf { r -> val max = r.data?.maxSecrets ?: 0; val left = if (solo) r.checkmark == MapCheckmark.WHITE else r in visited || r.walkedInto || r.playerWalkedInto; if (r in open || r === here || max == 0 || !left) 0 else (max - (r.foundSecrets ?: 0)).coerceAtLeast(0) }
    }
    private fun allowed(floor: Floor, total: Int): Int {
        val paul = if (DungeonUtils.isPaul) 10 else 0; val planned = (if (floor.isMM && floor.floorNumber >= 6) ClearInfo.skipBonusM67 else ClearInfo.skipBonusOther).toInt()
        val bonus = maxOf(planned, DungeonUtils.getBonusScore - paul) + paul; val deaths = (DungeonUtils.deathCount * 2 - 1).coerceAtLeast(0)
        return (total - ceil(total * floor.requiredPercentage * (40 - bonus + deaths) / 40.0).toInt().coerceAtLeast(0)).coerceAtLeast(0)
    }
}
object DungeonQueue : Module("Dungeon Queue", null, Category.DUNGEON, "Requeuing, warp cooldowns and the kicked timer.", toggled = true) {
    private val warpCooldownHud by HUD("Warp Cooldown", "Time left until you can warp again.", true, 420, 70, 1f) { ex ->
        val left = if (ex) 2140L else endTime - System.currentTimeMillis(); if (left <= 0) 0 to 0 else cooldownLine.at((left + 50) / 100).let { text(mc.font, it.text, 0, 0, Colors.WHITE.rgba, true); it.size }
    }.withStateHash { (endTime - System.currentTimeMillis()).let { if (it <= 0) 0L else (it + 50) / 100 + 1 } }
    private val kickedHud by HUD("Kicked Timer", "Time since the kick, for a minute.", false, 10, 10, 1f) { ex ->
        val elapsed = if (ex) 12340L else System.currentTimeMillis() - kickedAt; if (!ex && (kickedAt == 0L || elapsed > 60_000)) 0 to 0 else kickedLine.at((elapsed + 5) / 10).let { text(mc.font, it.text, 0, 0, -1); it.size }
    }.withStateHash { EngineerHudCache.tickWhile(kickedAt != 0L && System.currentTimeMillis() - kickedAt <= 60_000) }
    private val warpCooldownPrefix by BooleanSetting("Warp Cooldown Prefix", true, desc = "\"Warp Cooldown:\" in front of its time.")
    private val kickedPrefix by BooleanSetting("Kicked Timer Prefix", true, desc = "\"Time kicked:\" in front of its time.")
    private val announceKick by BooleanSetting("Announce Kick", false, desc = "Announce when you get kicked from skyblock.")
    private val autoRequeue by BooleanSetting("Auto Requeue", false, desc = "Automatically starts a new dungeon at the end of a dungeon.")
    private val requeueDelay by NumberSetting("Requeue Delay", 2, 0..30, 1, desc = "The delay in seconds before requeuing, skipped on alpha.", unit = "s").withDependency { autoRequeue }
    private val disablePartyLeave by BooleanSetting("Disable on leave/kick", true, desc = "Disables the requeue on party leave message.").withDependency { autoRequeue }
    private val requeueMinParty by NumberSetting("Requeue Min Party Size", 1, 1..5, 1, desc = "Skips the requeue when the party is smaller.").withDependency { autoRequeue }
    private val soloClear by BooleanSetting("Solo Clear Queue", false, desc = "Requeues a solo F7 or M7 run that isn't worth finishing.")
    private val autoSend by BooleanSetting("Auto Send", true, desc = "Sends /joininstance when a trigger fires; off only alerts.").withDependency { soloClear }
    private val requeueKey by KeybindSetting("Requeue Key", InputConstants.UNKNOWN, "Sends /joininstance for this floor.").onPress { if (DungeonUtils.inDungeons) joinCommand()?.let { say("§7Sending /$it"); sendCommand(it) } }
    private val fivePuzzles by BooleanSetting("Five Puzzle Trigger", true, desc = "Fires on a 5 puzzle map.").withDependency { soloClear }
    private val mapCycler by BooleanSetting("Map Cycler", false, desc = "At 19.5s, fires on too many secrets or a blacklisted room.").withDependency { soloClear }
    private val max2 by NumberSetting("2 Puzzle Max Secrets", 0, 0..120, 1, desc = "Most total secrets on a 2 puzzle map, 0 for no limit.").withDependency { soloClear && mapCycler }
    private val max3 by NumberSetting("3 Puzzle Max Secrets", 0, 0..120, 1, desc = "Most total secrets on a 3 puzzle map, 0 for no limit.").withDependency { soloClear && mapCycler }
    private val max4 by NumberSetting("4 Puzzle Max Secrets", 0, 0..120, 1, desc = "Most total secrets on a 4 puzzle map, 0 for no limit.").withDependency { soloClear && mapCycler }
    private val max5 by NumberSetting("5 Puzzle Max Secrets", 0, 0..120, 1, desc = "Most total secrets on a 5 puzzle map, 0 for no limit.").withDependency { soloClear && mapCycler }
    private val blacklist by StringSetting("Room Blacklist", "", 256, desc = "Room names, comma separated.", placeholder = "").withDependency { soloClear && mapCycler }
    private val blacklistMin by NumberSetting("Blacklist Min Secrets", 0, 0..120, 1, desc = "Ignore the blacklist on maps with fewer secrets, 0 to always use it.").withDependency { soloClear && mapCycler }
    private val pbTrigger by BooleanSetting("PB Trigger", false, desc = "Fires when the run time passes your PB.").withDependency { soloClear }
    private var pbF7 by StringSetting("F7 PB Time", "", 8, desc = "m:ss, or /scq pb.", placeholder = "5:00").withDependency { soloClear && pbTrigger }
    private var pbM7 by StringSetting("M7 PB Time", "", 8, desc = "m:ss, or /scq pb.", placeholder = "5:00").withDependency { soloClear && pbTrigger }
    private val maxRetries by NumberSetting("Max Retries", 3, 0..10, 1, desc = "Resends after a cooldown reply.").withDependency { soloClear }
    private val retryDelay by NumberSetting("Retry Delay", 2, 1..15, 1, desc = "Wait before a resend.", unit = "s").withDependency { soloClear }
    private val chatMessages by BooleanSetting("Chat Messages", true, desc = "A chat line for each trigger and send.").withDependency { soloClear }
    private val sound = SoundOption(this, "block.note_block.pling")
    private val TIME_PART = Regex("""(\d+)([hms])"""); private val SECONDS = Regex("""(\d{1,3})\s*s(?:ec|econds?)?\b""")
    private val PB_TIME = Regex("""^\s*(\d{1,2}):([0-5]\d)\s*$"""); private val QUEUED = Regex("^You are already queued(?: for (?:this|that) instance)?[.!]?$")
    private val COOLDOWNS = arrayOf(Regex("^Command Failed: This command is on cooldown! Try again in about a second!$"), Regex("^(?:You (?:must|need to|have to) wait|Please wait) .*\\b(?:instance|queue|dungeon|join)\\w*\\b.*[.!]$"), Regex("^You (?:can't|cannot) (?:join|queue|start) .*\\b(?:instance|dungeon)\\b.*(?:so soon|again|cooldown).*[.!]$"))
    private val timeoutRegex = Regex("^Exception Connecting:ReadTimeoutException : null$"); private val extraStatsRegex = Regex(" {29}> EXTRA STATS <")
    private val instanceRegex = Regex("(?:\\[[^]]+] )?\\w+ entered (?:MM )?\\w+ Catacombs, (?:Floor \\w+|Entrance)!"); private val warpRegex = Regex("^Sending to server .+")
    private val floorWords = arrayOf("one", "two", "three", "four", "five", "six", "seven")
    private class TimerLine(private val prefix: String, private val scale: Int, private val shown: () -> Boolean) {
        private var units = Long.MIN_VALUE; private var prefixed = true; var text = ""; var size = 0 to 9
        fun at(v: Long): TimerLine {
            val p = com.adm.features.impl.render.ClickGUIModule.timerPrefixes && shown(); if (v == units && p == prefixed) return this
            units = v; prefixed = p; val frac = (v % scale).toString()
            text = buildString { if (p) append(prefix); append(v / scale).append('.'); repeat(scale.toString().length - 1 - frac.length) { append('0') }; append(frac).append('s') }
            size = mc.font.width(text) to 9; return this
        }
    }
    private val cooldownLine = TimerLine("§bWarp Cooldown: §f", 10) { warpCooldownPrefix }; private val kickedLine = TimerLine("§5Time kicked: §f", 100) { kickedPrefix }
    var disableRequeue = false; private var endTime = 0L; private var kickedAt = 0L; private var fired = false; private var mapChecked = false
    private var startedAt = 0L; private var command: String? = null; private var attempts = 0; private var retryAt = 0L
    private var tabTime = ""; private var tabSeconds = 0; private var pbInput = ""; private var pbParsed = -1
    init {
        on<LevelEvent.Load> { fired = false; mapChecked = false; startedAt = 0L; command = null; attempts = 0; retryAt = 0L; disableRequeue = false }
        on<PartyEvent.Leave> { if (autoRequeue && disablePartyLeave) disableRequeue = true }
        on<MessageEvent.Chat> {
            val kicked = message == "You were kicked while joining that server!" || message == "You are no longer allowed to access this instance!"
            if (kicked && System.currentTimeMillis() - kickedAt > 60_000) kickedAt = System.currentTimeMillis()
            if (message.contains(" Catacombs, ") && instanceRegex.containsMatchIn(message)) endTime = System.currentTimeMillis() + 30_000L
            else if (endTime <= System.currentTimeMillis() && message.startsWith("Sending to server ") && warpRegex.containsMatchIn(message)) endTime = System.currentTimeMillis() + 4_000L
            when {
                announceKick && (kicked || message.matches(timeoutRegex)) -> if (PartyUtils.isInParty) PartyChat.say("I was kicked!")
                autoRequeue && message.matches(extraStatsRegex) && !disableRequeue.also { disableRequeue = false } -> {
                    if (onAlpha()) { if (canRequeue()) sendCommand("instancerequeue") }
                    else schedule(requeueDelay * 20) { if (!disableRequeue && canRequeue()) sendCommand("instancerequeue") }
                }
            }
            if (!soloClear) return@on
            if (message == "[NPC] Mort: Here, I found this map when I first entered the dungeon.") startedAt = System.currentTimeMillis() else if (command != null) onReply(message)
        }
        on<TickEvent.End> {
            if (!soloClear) return@on; retry()
            if (fired || !(DungeonUtils.inDungeons && DungeonUtils.dungeonTeammates.size == 1 && (DungeonUtils.floor == Floor.F7 || DungeonUtils.floor == Floor.M7)) || DungeonUtils.inBoss) return@on
            if (fivePuzzles && puzzles() >= 5) return@on trigger("5 Puzzles")
            val cycle = mapCycler && !mapChecked; if (!cycle && !pbTrigger) return@on; val t = elapsed() ?: return@on
            if (cycle && t >= 19.5) { mapChecked = true; checkMap()?.let { return@on trigger(it) } }
            if (pbTrigger) { val pb = pbSeconds(if (DungeonUtils.floor == Floor.M7) pbM7 else pbF7); if (pb >= 0 && t > pb) trigger("PB Pace Lost") }
        }
        ClientCommandRegistrationCallback.EVENT.register { d, _ -> d.register(literal("scq").then(literal("pb").then(argument("time", StringArgumentType.word()).executes { setPb(StringArgumentType.getString(it, "time")); 1 }))) }
    }
    private fun joinCommand() = DungeonUtils.floor?.let { f -> if (f == Floor.E) "joininstance catacombs_entrance" else "joininstance ${if (f.isMM) "master_" else ""}catacombs_floor_${floorWords[f.floorNumber - 1]}" }
    private fun puzzles() = maxOf(DungeonUtils.puzzleCount, DungeonUtils.puzzles.size)
    private fun pbSeconds(input: String): Int { if (input != pbInput) { pbInput = input; pbParsed = parse(input) ?: -1 }; return pbParsed }
    private fun elapsed(): Double? {
        val time = DungeonUtils.dungeonTime; if (time != tabTime) { tabTime = time; tabSeconds = TIME_PART.findAll(time).sumOf { m -> m.groupValues[1].toInt() * when (m.groupValues[2]) { "h" -> 3600; "m" -> 60; else -> 1 } } }
        return maxOf(tabSeconds.toDouble(), if (startedAt > 0) (System.currentTimeMillis() - startedAt) / 1000.0 else 0.0).takeIf { it > 0 }
    }
    private fun checkMap(): String? {
        val total = DungeonUtils.totalSecrets.takeIf { it > 0 } ?: DungeonScan.rooms.sumOf { it.data?.maxSecrets ?: 0 }
        val limit = when (puzzles()) { 2 -> max2; 3 -> max3; 4 -> max4; 5 -> max5; else -> 0 }; if (limit > 0 && total > limit) return "Too Many Secrets ($total)"
        if (blacklistMin > 0 && total < blacklistMin) return null
        val names = blacklist.split(',').mapNotNull { it.trim().lowercase().takeIf(String::isNotEmpty) }.toSet(); if (names.isEmpty()) return null
        return DungeonScan.rooms.firstNotNullOfOrNull { r -> r.data?.name?.takeIf { it.lowercase() in names } }?.let { "Blacklisted Room: $it" }
    }
    private fun trigger(reason: String) {
        fired = true; showTitle("&c$reason", 2.0); sound.play(); if (!autoSend) { say("§c$reason"); return }
        val cmd = joinCommand() ?: return; say("§c$reason§7, sending /$cmd"); command = cmd; attempts = 1; retryAt = 0L; sendCommand(cmd)
    }
    private fun canRequeue() = if (!PartyUtils.isInParty) requeueMinParty <= 1 else (PartyUtils.partyLeader == null || PartyUtils.isLeader()) && PartyUtils.members.size >= requeueMinParty
    private fun onReply(msg: String) {
        if (command == null || (msg.contains(": ") && !msg.startsWith("Command Failed: "))) return
        if (QUEUED.matches(msg)) { command = null; retryAt = 0L; return }; if (COOLDOWNS.none { it.matches(msg) }) return
        if (attempts > maxRetries) { say("§cGave up after $attempts tries"); command = null; retryAt = 0L; return }
        retryAt = System.currentTimeMillis() + maxOf(retryDelay * 1000L, SECONDS.find(msg)?.groupValues?.get(1)?.toLongOrNull()?.let { it * 1000 + 250 } ?: 0L)
    }
    private fun retry() { val cmd = command ?: return; if (retryAt == 0L || System.currentTimeMillis() < retryAt) return; retryAt = 0L; attempts++; say("§7Retrying /$cmd ($attempts)"); sendCommand(cmd) }
    private fun setPb(input: String) {
        val secs = parse(input) ?: return EngineerClient.msg("§cUse m:ss, like 5:30"); val m7 = DungeonUtils.inDungeons && DungeonUtils.floor == Floor.M7
        val text = "%d:%02d".format(secs / 60, secs % 60); if (m7) pbM7 = text else pbF7 = text
        ModuleManager.saveConfigurations(); EngineerClient.msg("§7${if (m7) "M7" else "F7"} PB set to §a$text")
    }
    private fun parse(s: String) = PB_TIME.find(s)?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
    private fun say(text: String) { if (chatMessages) EngineerClient.msg(text) }
}
object Refill : Module("Refill", null, Category.DUNGEON, "/adm refill tops up the items picked here from your sacks; /adm ep, sl, sb, ij, dd, tap, twap one at a time.") {
    private class Item(val command: String, val name: String, val id: String, val sack: String, val max: Int, on: Boolean) {
        val enabled = BooleanSetting("Refill $name", on, desc = "/adm refill tops up your $name.")
        val amount = NumberSetting("$name Amount", max, 1..max, 1, desc = "How many $name to have.").withDependency { enabled.value }
    }
    private class Pending(val item: Item, val amount: Int, var tries: Int = 0)
    private val items = arrayOf(Item("ep", "Ender Pearls", "ENDER_PEARL", "ender_pearl", 16, true), Item("sl", "Spirit Leaps", "SPIRIT_LEAP", "spirit_leap", 16, true), Item("sb", "Superboom TNT", "SUPERBOOM_TNT", "superboom_tnt", 64, true), Item("ij", "Inflatable Jerrys", "INFLATABLE_JERRY", "inflatable_jerry", 64, false), Item("dd", "Decoys", "DUNGEON_DECOY", "dungeon_decoy", 64, false), Item("tap", "Toxic Arrow Poison", "TOXIC_ARROW_POISON", "toxic_arrow_poison", 64, false), Item("twap", "Twilight Arrow Poison", "TWILIGHT_ARROW_POISON", "twilight_arrow_poison", 64, false))
    private val queue = ArrayDeque<Pending>(); private var sent: Pending? = null; private var wait = 0
    private val movedRegex = Regex("Moved \\d+.+ from your Sacks to your inventory"); private val emptyRegex = Regex("^You have no (.+) in your Sacks!$")
    init {
        for (i in items) { registerSetting(i.enabled); registerSetting(i.amount) }
        ClientTickEvents.END_CLIENT_TICK.register { if (enabled) tick() else { queue.clear(); sent = null } }
        ClientReceiveMessageEvents.GAME.register { message, overlay ->
            val p = sent; if (!enabled || overlay || p == null) return@register; val text = ChatFormatting.stripFormatting(message.string) ?: ""
            if (movedRegex.containsMatchIn(text)) { sent = null; wait = 10; return@register }
            val none = emptyRegex.matchEntire(text)?.groupValues?.get(1) ?: return@register
            if (p.item.name.startsWith(none)) { sent = null; wait = 10; queue.removeAll { it.item === p.item }; EngineerClient.msg("§cNo ${p.item.name} left in your sacks.") }
        }
        registerAdm {
            then(literal("refill").executes { EngineerClient.mc.schedule { refillAll() }; 1 })
            for (i in items) then(literal(i.command).executes { EngineerClient.mc.schedule { refill(i, i.amount.value, true) }; 1 }
                .then(argument("amount", IntegerArgumentType.integer(1, i.max)).executes { c -> val n = IntegerArgumentType.getInteger(c, "amount"); EngineerClient.mc.schedule { refill(i, n, true) }; 1 }))
        }
        EngineerClient.HELP += "§f /adm refill§7 — top up your Refill items; §f/adm ep§7, §fsl§7, §fsb§7, §fij§7, §fdd§7, §ftap§7, §ftwap§7 [amount]"
    }
    private fun off() = (!enabled).also { if (it) EngineerClient.msg("§7Refill is off.") }
    private fun refillAll() { if (off()) return; val picked = items.filter { it.enabled.value }; if (picked.isEmpty()) return EngineerClient.msg("§7Nothing picked in Refill."); if (picked.map { refill(it, it.amount.value, false) }.none { it }) EngineerClient.msg("§7Everything is already full.") }
    private fun tick() {
        if (wait > 0) { wait--; return }; sent?.let { if (it.tries < 2) queue.addFirst(it); sent = null }
        while (true) { val p = queue.removeFirstOrNull() ?: return; val m = p.amount - have(p.item); if (m <= 0) continue; sendCommand("gfs ${p.item.sack} $m"); p.tries++; sent = p; wait = 40; return }
    }
    private fun have(item: Item): Int { val inv = EngineerClient.mc.player?.inventory ?: return Int.MAX_VALUE; var h = 0; for (i in 0 until inv.containerSize) inv.getItem(i).takeIf { it.itemId == item.id }?.let { h += it.count }; return h }
    private fun refill(item: Item, amount: Int, say: Boolean): Boolean { if (say && off()) return false; val have = have(item); if (have >= amount) { if (say) EngineerClient.msg("§7Already have $have ${item.name}."); return false }; queue.removeAll { it.item === item }; if (sent?.item !== item) queue += Pending(item, amount); return true }
}
