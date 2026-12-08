package com.adm.commands

import com.adm.AdmMod.mc; import com.adm.AdmMod.scope; import com.adm.clickgui.HudManager; import com.adm.clickgui.settings.impl.label
import com.adm.config.DungeonWaypointConfig; import com.adm.config.Profiles; import com.adm.config.WaypointPackFileUtils
import com.adm.features.ModuleManager; import com.adm.features.impl.dungeon.dungeonwaypoints.*; import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.*; import com.adm.utils.network.WebUtils.fetchString; import com.adm.utils.network.hypixelapi.HypixelData; import com.adm.utils.network.hypixelapi.RequestUtils
import com.adm.utils.skyblock.PartyUtils; import com.adm.utils.skyblock.dungeon.DungeonUtils; import com.engineerclient.chat.ChatHider
import com.github.stivais.commodore.Commodore; import com.github.stivais.commodore.parsers.CommandParsable; import com.github.stivais.commodore.utils.GreedyString; import com.github.stivais.commodore.utils.SyntaxException
import kotlinx.coroutines.launch; import net.minecraft.network.chat.Component; import net.minecraft.network.chat.HoverEvent

private val SACK_ITEMS = listOf("ep" to (16 to "ENDER_PEARL"), "ij" to (64 to "INFLATABLE_JERRY"), "sl" to (16 to "SPIRIT_LEAP"), "sb" to (64 to "SUPERBOOM_TNT"), "dd" to (64 to "DUNGEON_DECOY"), "tap" to (64 to "TOXIC_ARROW_POISON"), "twap" to (64 to "TWILIGHT_ARROW_POISON"))
private fun findModule(name: String) = ModuleManager.modules[name.replace("_", " ")] ?: throw SyntaxException("Module not found.")

val mainCommand = Commodore("adm") {
    literal("edithud").runs { mc.schedule { mc.setScreenAndShow(HudManager) } }
    literal("tps").runs { modMessage(ServerUtils.getTpsString()) }; literal("ping").runs { modMessage("§aPing: §f${ServerUtils.averagePing}ms") }
    for ((cmd, spec) in SACK_ITEMS) literal(cmd).runs { amount: Int? -> fillItemFromSack(amount ?: spec.first, spec.second, spec.second.lowercase(), true) }
    literal("chathide") { literal("list").runs { ChatHider.listRules() }; literal("remove").runs { index: Int -> ChatHider.removeRule(index) }; runs { regex: GreedyString -> ChatHider.addRule(regex.string) } }
    literal("sendcoords").runs { message: GreedyString? -> sendChatMessage(getPositionString() + (message?.let { " ${it.string}" } ?: "")) }
    literal("leaporder").executable {
        for (i in 1..4) param("member$i").suggests { PartyUtils.members.map { it.lowercase() } }
        runs { m1: String?, m2: String?, m3: String?, m4: String? -> DungeonUtils.customLeapOrder = listOfNotNull(m1, m2, m3, m4).map { it.lowercase() }; modMessage("§aCustom leap order set to: §f$m1, $m2, $m3, $m4") }
    }
    literal("paul") {
        for ((name, value, label) in listOf(Triple("auto", null, "set to §fauto"), Triple("on", true, "forced §fon"), Triple("off", false, "forced §foff"))) {
            literal(name).runs { DungeonUtils.paulOverride = value; modMessage("§aPaul bonus $label§a.") }
        }
    }
    literal("toggle").literal("module").executable {
        param("moduleName").suggests { ModuleManager.modules.keys.map { it.replace(" ", "_") } }
        runs { moduleName: String -> val m = findModule(moduleName).apply { toggle() }; modMessage("§aModule §f${m.name} §ahas been ${if (m.enabled) "enabled" else "disabled"}.") }
    }
    literal("profile") {
        literal("list").runs { Profiles.list().let { modMessage(if (it.isEmpty()) "§7No saved profiles." else "§aProfiles: §f${it.joinToString(", ")}") } }
        literal("save").runs { name: String -> if (!Profiles.valid(name)) throw SyntaxException("Use letters, digits, _ or -."); Profiles.save(name); modMessage("§aSaved profile §f$name§a.") }
        literal("load").executable { param("name").suggests { Profiles.list() }; runs { name: String -> if (!Profiles.valid(name) || !Profiles.load(name)) throw SyntaxException("Profile not found."); modMessage("§aLoaded profile §f$name§a.") } }
        literal("delete").executable { param("name").suggests { Profiles.list() }; runs { name: String -> if (!Profiles.valid(name) || !Profiles.delete(name)) throw SyntaxException("Profile not found."); modMessage("§aDeleted profile §f$name§a.") } }
    }
    literal("reset") {
        literal("module").executable {
            param("moduleName").suggests { ModuleManager.modules.keys.map { it.replace(" ", "_") } }
            runs { moduleName: String -> val m = findModule(moduleName); m.settings.forEach { (_, s) -> s.reset() }; modMessage("§aSettings for module §f${m.name} §ahas been reset to default values.") }
        }
        literal("clickgui").runs { ClickGUIModule.resetPositions(); modMessage("Reset click gui positions.") }
        literal("hud").runs { HudManager.resetHUDS(); modMessage("Reset HUD positions.") }
    }
    runs { tier: KuudraTier -> sendCommand("joininstance ${tier.instance()}") }
}

@CommandParsable private enum class KuudraTier(private val test: String) { T1("normal"), T2("hot"), T3("burning"), T4("fiery"), T5("infernal"); fun instance() = "kuudra_$test" }

val cataCommand = Commodore("cata", "catacombs", "catacomb") {
    runs { playerName: GreedyString? -> val name = playerName?.string ?: mc.user.name; modMessage("§aFetching dungeon stats for §6$name§a..."); scope.launch { fetchAndDisplayCataStats(RequestUtils.getProfile(name)) } }
}
fun fetchAndDisplayCataStats(result: Result<HypixelData.PlayerInfo>) = result.fold(
    onSuccess = { info -> info.memberData?.let { displayCataStats(info.name, it) } ?: modMessage("§cNo profile found for §6${info.name}§c!") }, onFailure = { modMessage("§c${it.message}") }
)
private fun hover(text: String, hover: Component) = hexText(text).withStyle { it.withHoverEvent(HoverEvent.ShowText(hover)) }
private fun lit(s: String) = Component.literal(s)

private fun displayCataStats(name: String, member: HypixelData.MemberData) {
    val d = member.dungeons; val cata = d.dungeonTypes.catacombs; val secrets = formatNumber(d.secrets.toString()); val watcherKills = formatNumber(cata.watcherKillCount.toString())
    val cataLine = hover("§7Cata: §e${cata.level.toFixed()}", lit("§7Catacombs Level\n§7XP: §b${formatNumber(cata.experience.toString())}"))
        .append(hover(" §8| §7Secrets: §e$secrets §8(§b${d.avrSecrets.toFixed(1)}§8)", lit("§7Total Secrets: §e$secrets\n§7Total Runs: §b${d.totalRuns}\n§7Average: §a${d.avrSecrets.toFixed()}")))
        .append(hover(" §8| §7Blood: §c$watcherKills", lit("§7Total Watcher Kills: §c$watcherKills\n§7Blood Mobs Killed: §5${formatNumber(member.playerStats.bloodMobKills.toString())}"))).append(lit("\n"))
    val classLine = lit("§7Classes: ").apply {
        d.classLevels.forEachIndexed { i, (dc, xp, lvl) -> if (i > 0) append(lit("§8/")); append(hover("${dc.hexCode}${lvl.toFixed()}", hexText("${dc.hexCode}${dc.name} ${dc.hexCode}Level\n§7XP: §b${formatNumber(xp.toString())}"))) }
        append(hover(" §8(§7Avg: §a${d.classAverage.toFixed(1)}§8)", lit("§7Class Average\n§7Total Class XP: §b${formatNumber(d.totalClassXp.toString())}"))).append(lit("\n"))
    }
    val floorsLine = lit("§7Floors: ").append(hover("§6Normal", buildFloorHover(d.dungeonTypes.catacombs, "§6§lNormal Floors", "§eF"))).append(lit(" §8| "))
        .append(hover("§cMaster", buildFloorHover(d.dungeonTypes.mastermode, "§c§lMaster Floors", "§cM"))).append(lit(" §8| "))
        .append(hover("§7MP: §d${formatNumber(member.assumedMagicalPower.toString())}", lit("§bTunings").apply { member.currentTunings.forEach { (k, v) -> append(lit("\n§7- §e${k.replace("_", " ").capitalizeWords()}§7: $v")) } })).append(lit("\n"))
    lit("§d§m${" ".repeat(11)}§r §b$name §d§m${" ".repeat(11)}§r\n").append(cataLine).append(classLine).append(floorsLine).append(lit("§d§m${" ".repeat(27)}§r")).let { modMessage(it, "") }
}
private fun buildFloorHover(type: HypixelData.DungeonTypeData, title: String, prefix: String) = lit(title).apply { (1..7).forEach { append(lit("\n" + floorLine(type, it, prefix))) } }
fun floorLine(type: HypixelData.DungeonTypeData, floor: Int, prefix: String): String {
    val key = "$floor"; val sPlusMs = type.fastestTimeSPlus[key]?.toLong() ?: 0; val bestMs = type.fastestTimes[key]?.toLong() ?: 0; val comps = type.tierComps[key]?.toInt() ?: 0
    return "$prefix$floor: ${when { sPlusMs > 0 -> "§a${formatTime(sPlusMs, 2)}"; bestMs > 0 -> "§7${formatTime(bestMs, 2)}"; else -> "§8None" }} §8(§b$comps§8)"
}

private val hexColor = Regex("[0-9A-Fa-f]{8}")
val dungeonWaypointsCommand = Commodore("dwp", "dungeonwaypoints") {
    runs { mc.schedule { mc.setScreenAndShow(WaypointPackSelectorScreen(mc.gui.screen())) } }
    literal("fill").runs { DungeonWaypoints.filled = !DungeonWaypoints.filled; modMessage("Fill status changed to: ${DungeonWaypoints.filled}") }
    literal("useblocksize").runs { DungeonWaypoints.useBlockSize = !DungeonWaypoints.useBlockSize; modMessage("Use block size status changed to: ${DungeonWaypoints.useBlockSize}") }
    literal("depth").runs { DungeonWaypoints.depthCheck = !DungeonWaypoints.depthCheck; modMessage("Next waypoint will be added with depth check: ${DungeonWaypoints.depthCheck}") }
    literal("resetsecrets").runs { SecretWaypoints.resetSecrets(); modMessage("§aSecrets have been reset!") }
    literal("type").runs { type: DungeonWaypoints.WaypointType -> DungeonWaypoints.waypointType = type; modMessage("Waypoint type changed to: ${type.label}") }
    literal("size").runs { sx: Double, sy: Double, sz: Double ->
        if (sx !in 0.1..1.0 || sy !in 0.1..1.0 || sz !in 0.1..1.0) return@runs modMessage("§cSize must be between 0.1 and 1.0!")
        DungeonWaypoints.sizeX = sx; DungeonWaypoints.sizeY = sy; DungeonWaypoints.sizeZ = sz; modMessage("Size changed to: $sx, $sy, $sz")
    }
    literal("color").executable {
        param("hex").parser { hex: String -> if (!hex.matches(hexColor)) throw SyntaxException("Color hex not properly formatted! Use format RRGGBBAA"); Color(hex) }
        runs { hex: Color -> DungeonWaypoints.color = hex; modMessage("Color changed to: ${hex.hex()}") }
    }
    literal("export").runs {
        val pack = WaypointStore.editPackCopy(); scope.launch {
            val encoded = DungeonWaypointConfig.encodeWaypoints(pack)
            mc.execute { if (encoded == null) modMessage("Failed to write waypoint config to clipboard.") else { setClipboardContent(encoded); modMessage("Wrote waypoint config to clipboard.") } }
        }
    }
    literal("import").runs { importString: GreedyString? ->
        val clipboard = mc.keyboardHandler.clipboard; scope.launch {
            val waypoints = DungeonWaypointConfig.decodeWaypoints(importString?.string, clipboard) ?: return@launch modMessage("§cFailed to decode waypoints from clipboard. §fIs the data valid?")
            val taken = WaypointPackFileUtils.packNames(); var n = 1; while ((if (n == 1) "Imported" else "Imported $n") in taken) n++
            val name = if (n == 1) "Imported" else "Imported $n"
            if (!WaypointStore.importPack(name, waypoints)) return@launch modMessage("§cFailed to create pack '$name'.")
            modMessage("Imported waypoints as new pack '$name'!${if (!DungeonWaypoints.enabled) " §7(Make sure to enable the Waypoints module)" else ""}")
        }
    }
}

val soopyCommand = Commodore("soopycmd", "spcmd", "spc") {
    val commands = hashSetOf("auctions", "bestiary", "bank", "classaverage", "currdungeon", "dojo", "dungeon", "essence", "faction", "guildof", "kuudra", "nucleus", "nw", "overflowskillaverage", "overflowskills", "pet", "rtca", "sblvl", "secrets", "skillaverage", "skills")
    literal("help").runs { modMessage("Available commands for /spcmd:\n ${commands.joinToString()}") }
    executable {
        param("command") { parser { s: String -> if (s !in commands) throw SyntaxException("Invalid command."); s }; suggests { commands } }
        runs { command: String, user: String? ->
            val player = user ?: mc.player?.name; modMessage("Running command...")
            scope.launch { fetchString("https://soopy.dev/api/soopyv2/botcommand?m=$command&u=$player").fold({ modMessage(it) }, { e -> modMessage("Failed to fetch data: ${e.message}") }) }
        }
    }
}
