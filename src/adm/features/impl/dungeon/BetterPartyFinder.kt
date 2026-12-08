package com.adm.features.impl.dungeon

import com.adm.AdmMod.scope
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.commands.fetchAndDisplayCataStats
import com.adm.events.*
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.handlers.schedule
import com.adm.utils.network.hypixelapi.*
import com.adm.utils.skyblock.PartyUtils
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.ClassDetect
import com.engineerclient.party.PartyChat
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.*
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.*
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object BetterPartyFinder : Module("Better Party Finder", description = "Party Finder overlay, stats of players who join your party and autokick.") {
    private val showLevelReq by BooleanSetting("Show Level Req", true, desc = "Red level requirement on each party.")
    private val showMissingOverlay by BooleanSetting("Show Missing Classes", true, desc = "Missing classes on each party's head.")
    private val showMemberCount by BooleanSetting("Show Member Count", false, desc = "Member count on each party's head.")
    private val canJoinHighlight by BooleanSetting("Can Join Highlight", false, desc = "Fills each party green if you can join it, red if not.")
    private val ignoreCata by BooleanSetting("Ignore Cata Level", false, desc = "Don't count a too low Catacombs level.").withDependency { canJoinHighlight }
    private val ignoreClassLevel by BooleanSetting("Ignore Class Level", false, desc = "Don't count a too low class level.").withDependency { canJoinHighlight }
    private val ignoreOwnClass by BooleanSetting("Ignore Own Class", false, desc = "Don't count your class being taken.").withDependency { canJoinHighlight }
    private val showMissingTooltip by BooleanSetting("Show Missing List", true, desc = "Missing classes at the bottom of the tooltip, yours in colour.")
    private val tooltipCata by BooleanSetting("Tooltip Cata Level", false, desc = "Each member's Catacombs level in the tooltip.")
    private val tooltipSecrets by BooleanSetting("Tooltip Secrets", false, desc = "Each member's total and average secrets in the tooltip.")
    private val tooltipMp by BooleanSetting("Tooltip Magical Power", false, desc = "Each member's magical power in the tooltip.")
    private val tooltipPb by BooleanSetting("Tooltip PB", false, desc = "Each member's S+ PB on the party's floor in the tooltip.")
    private val statsDisplay by BooleanSetting("Stats display", true, desc = "Displays stats of players who join your party")
    private val joinTitle by BooleanSetting("Join Title", false, desc = "Title the moment someone joins through the Party Finder.")
    private val fullTitle by BooleanSetting("Party Full Title", false, desc = "Title when your Party Finder group is full.")
    private val sendKickLine by BooleanSetting("Send Kick Line", true, desc = "Sends a line in party chat to kick a player.").withDependency { statsDisplay }
    private val autoKickToggle by BooleanSetting("Auto Kick", desc = "Automatically kicks players who don't meet requirements.")
    private val floorSetting = SelectorSetting("Floor", Floor.F7, desc = "Determines which floor to check pb.", options = Floor.entries.filter { !it.isMM }).withDependency { autoKickToggle }
    private val floor by floorSetting
    private val mmSetting = BooleanSetting("Master Mode", true, desc = "Use master mode times").withDependency { autoKickToggle }
    private val mmToggle by mmSetting
    private val informKicked by BooleanSetting("Inform Kicked", desc = "Informs the player why they were kicked.").withDependency { autoKickToggle }
    private val pbSetting = NumberSetting("Minimum PB", 400, 60..480, 5, desc = "Minimum amount of seconds before kicking.", unit = "s").withDependency { autoKickToggle }
    private val maximumSeconds by pbSetting
    private val fromListing by BooleanSetting("Kick From Listing", true, desc = "Takes the floor and a time in the note from the party you list.").withDependency { autoKickToggle }
    private val secretsMin by NumberSetting("Minimum Secrets", 0, 0..200, desc = "Secret minimum in thousands for kicking.", unit = "k").withDependency { autoKickToggle }
    private val magicalPowerReq by NumberSetting("Magical Power", 1300, 0..2000, 20, desc = "Magical power minimum for kicking.").withDependency { autoKickToggle }
    private val apiOffKick by BooleanSetting("Api Off Kick", false, desc = "Kicks if the player's api is off. If this setting is disabled, it will ignore the item check when players have api disabled.").withDependency { autoKickToggle }
    private val kickCache by BooleanSetting("Kick Cache", true, desc = "Caches kicked players to automatically kick when they attempt to rejoin.").withDependency { autoKickToggle }
    private val action by ActionSetting("Clear Cache", desc = "Clears the kick list cache.") { kickedList.clear() }.withDependency { autoKickToggle && kickCache }

    private val pfRegex = Regex("^Party Finder > (?:\\[.{1,7}])? ?(.{1,16}) joined the dungeon group! \\(.*\\)$")
    private val partyMemberRegex = Regex("^\\s*(\\w{1,16}):?\\s+(Archer|Tank|Berserk|Healer|Mage)\\s*\\((\\d+)\\)\\s*$")
    private val levelRequiredRegex = Regex("Dungeon Level Required:\\s*(\\d+)")
    private val floorRegex = Regex("Floor:\\s*Floor\\s+(\\w+)")
    private val noteSub = Regex("""(?i)\bsub\s*(\d{1,2})(?:[:.]([0-5]\d))?\b""")
    private val noteTime = Regex("""\b(\d{1,2}):([0-5]\d)\b""")
    private val classes = DungeonClass.entries.filter { it != DungeonClass.EMPTY }
    private val LEVEL_COLORS = arrayOf("§7", "§f", "§e", "§a", "§2", "§b", "§9", "§d", "§6", "§c", "§c§l")

    private class Stats(val cata: Int, val secrets: Long, val avgSecrets: Double, val mp: Int?, val pb: DoubleArray, val pbMaster: DoubleArray)
    private class Fetched(val stats: Stats?, val time: Long = System.currentTimeMillis())
    private fun pbs(t: HypixelData.DungeonTypeData) = DoubleArray(8) { t.fastestTimeSPlus["$it"] ?: Double.NaN }
    private fun statsOf(m: HypixelData.MemberData) = Stats(m.dungeons.dungeonTypes.catacombs.level.toInt(), m.dungeons.secrets, m.dungeons.avrSecrets, if (m.inventoryApi) m.magicalPower else null, pbs(m.dungeons.dungeonTypes.catacombs), pbs(m.dungeons.dungeonTypes.mastermode))

    private val kickedList = ConcurrentHashMap.newKeySet<String>(); private var selfJoinedLast = false
    private val profiles = ConcurrentHashMap<String, Fetched>(); private val pending = ConcurrentHashMap.newKeySet<String>()
    private val fetches = AtomicInteger(); private var shownUntil = Long.MAX_VALUE; private val fetchPermits = Semaphore(5)
    private var finderScreen: AbstractContainerScreen<*>? = null; private var finderStar: ItemStack? = null
    private var finderOpen = false; private var finderClass: DungeonClass? = null
    private val marks = arrayOfNulls<Marks>(35); private var parsed: Parsed? = null
    private fun isListingSlot(i: Int) = (i in 10..16) || (i in 19..25) || (i in 28..34)

    init {
        on<MessageEvent.Chat> {
            if (message == "Party Finder > Your dungeon group is full! Click here to warp to the dungeon!") { if (fullTitle && !selfJoinedLast) alert("§aParty Full"); return@on }
            if (!statsDisplay && !autoKickToggle && !joinTitle && !fullTitle) return@on
            val (name) = pfRegex.find(message)?.destructured ?: return@on
            selfJoinedLast = name == mc.player?.name?.string; if (selfJoinedLast) return@on
            if (joinTitle) alert("§b$name §ajoined"); if (!statsDisplay && !autoKickToggle) return@on
            scope.launch {
                val profile = RequestUtils.getProfile(name)
                if (statsDisplay) fetchAndDisplayCataStats(profile)
                if (sendKickLine) modMessage(Component.literal("§aPress to kick $name").withStyle { it.withClickEvent(ClickEvent.RunCommand("/party kick $name")) })
                if (!autoKickToggle || !PartyUtils.isLeader()) return@launch
                if (kickCache && name in kickedList) { sendCommand("party kick $name"); return@launch modMessage("Kicked $name since they have been kicked previously.") }
                val member = profile.getOrNull()?.memberData ?: return@launch modMessage("Could not find member data for $name")
                val reasons = ArrayList<String>(4); val d = member.dungeons
                val fn = "${if (mmToggle) "m" else "f"}${floor.floorNumber}"; val dt = if (mmToggle) d.dungeonTypes.mastermode else d.dungeonTypes.catacombs
                dt.fastestTimeSPlus["${floor.floorNumber}"]?.let { if (maximumSeconds < it / 1000) reasons += "Did not meet time req for $fn: ${formatTime(it.toLong())}/${formatTime(maximumSeconds * 1000L, 0)}" } ?: reasons.add("Couldn't confirm completion status for $fn")
                val sec = d.secrets + member.playerStats.bloodMobKills / 4
                if (sec < secretsMin * 1000) reasons += "Did not meet secret req: ${formatNumber(sec.toString())}/${secretsMin}k"
                if (member.inventoryApi) { if (member.magicalPower < magicalPowerReq) reasons += "Did not meet mp req: ${member.magicalPower}/$magicalPowerReq" } else if (apiOffKick) reasons += "Inventory API is off"
                if (reasons.isNotEmpty()) {
                    if (informKicked) { schedule(6) { sendCommand("party kick $name") }; PartyChat.say("Kicked $name for: ${reasons.joinToString(", ")}") } else sendCommand("party kick $name")
                    kickedList.add(name); modMessage("Kicking $name for: \n${reasons.joinToString(" \n")}")
                }
            }
        }
        on<GuiEvent.SlotClick> {
            if (!autoKickToggle || !fromListing) return@on; val s = screen as? AbstractContainerScreen<*> ?: return@on
            if (s.title.string == "Group Builder" && s.menu.slots.getOrNull(slotIndex)?.item?.hoverName?.string == "Confirm Group") readListing(s)
        }
        on<ScreenCloseEvent> { clearScreenCache() }; on<LevelEvent.Load> { clearScreenCache() }
    }

    private fun clearScreenCache() { finderScreen = null; finderStar = null; finderOpen = false; parsed = null; marks.fill(null) }
    private fun selected(s: AbstractContainerScreen<*>, name: String) = s.menu.slots.firstOrNull { it.item.hoverName.string == name }?.item?.lore?.firstNotNullOfOrNull { it.string.noControlCodes.substringAfter("Currently Selected: ", "").takeIf(String::isNotEmpty) }
    private fun readListing(screen: AbstractContainerScreen<*>) {
        val type = selected(screen, "Select Dungeon Type") ?: return; val number = selected(screen, "Select Floor")?.substringAfter("Floor ", "")?.takeIf(String::isNotEmpty)?.let(::romanToInt)?.takeIf { it in 1..7 } ?: return
        floorSetting.value = Floor.entries[number]; mmSetting.value = type.startsWith("Master Mode")
        val note = screen.menu.slots.firstOrNull { it.item.hoverName.string == "Set Group Note" }?.item?.lore?.joinToString(" ") { it.string.noControlCodes }.orEmpty()
        val sec = noteSub.find(note)?.let { it.groupValues[1].toInt() * 60 + (it.groupValues[2].toIntOrNull() ?: 0) } ?: noteTime.find(note)?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
        if (sec != null && sec in 60..480) pbSetting.value = sec; modMessage("§aAuto Kick set to ${if (mmToggle) "M" else "F"}$number, ${formatTime(maximumSeconds * 1000L, 0)}.")
    }
    private fun inDungeonFinder(screen: AbstractContainerScreen<*>): Boolean {
        val star = screen.menu.slots.getOrNull(50)?.item
        if (screen !== finderScreen || star !== finderStar) {
            finderScreen = screen; finderStar = star; finderClass = ClassDetect.myClass()
            finderOpen = star != null && star.`is`(Items.NETHER_STAR) && screen.title.string == "Party Finder" && star.lore.getOrNull(5)?.string?.contains("Combat Level: ") == false
        }
        return finderOpen
    }
    private fun classNamed(name: String) = classes.firstOrNull { it.name.equals(name, ignoreCase = true) }
    private class Marks(val stack: ItemStack, val levelReq: String?, val missingTop: FormattedCharSequence?, val missingBottom: FormattedCharSequence?, val count: String, val taken: Set<DungeonClass>, val lockedOut: Boolean, val lowCata: Boolean, val lowClass: Boolean)
    private fun marksOf(index: Int, stack: ItemStack): Marks {
        marks[index]?.takeIf { it.stack === stack }?.let { return it }
        var levelReq = 0; var members = 0; var lockedOut = false; var lowCata = false; var lowClass = false; val taken = HashSet<DungeonClass>()
        for (line in stack.lore) {
            val clean = line.string.noControlCodes; levelRequiredRegex.find(clean)?.let { levelReq = it.groupValues[1].toInt() }
            partyMemberRegex.matchEntire(clean)?.let { members++; classNamed(it.groupValues[2])?.let(taken::add) }
            when { clean.startsWith("Complete previous floor first") -> lockedOut = true; clean.startsWith("Requires Catacombs Level") -> lowCata = true; clean.startsWith("Requires a Class at Level") -> lowClass = true }
        }
        val missing = classes.filter { it !in taken }.map { "${it.hexCode}§l${it.name[0]}" }
        return Marks(stack, if (levelReq != 0) "§c$levelReq" else null, missing.take(2).joinToString("").takeIf(String::isNotEmpty)?.let { hexText(it).visualOrderText }, missing.drop(2).take(2).joinToString("").takeIf(String::isNotEmpty)?.let { hexText(it).visualOrderText }, members.toString(), taken, lockedOut, lowCata, lowClass).also { marks[index] = it }
    }
    private fun listingHead(screen: AbstractContainerScreen<*>, slot: Slot) = if (enabled && isListingSlot(slot.index)) slot.item.takeIf { !it.isEmpty && it.`is`(Items.PLAYER_HEAD) && inDungeonFinder(screen) } else null
    fun drawSlotBack(screen: AbstractContainerScreen<*>, graphics: GuiGraphicsExtractor, slot: Slot) {
        if (!canJoinHighlight) return; val m = marksOf(slot.index, listingHead(screen, slot) ?: return)
        val ok = !m.lockedOut && (ignoreCata || !m.lowCata) && (ignoreClassLevel || !m.lowClass) && (ignoreOwnClass || finderClass.let { it == null || it !in m.taken })
        graphics.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, if (ok) 0xA055FF55.toInt() else 0xA0FF5555.toInt())
    }
    fun drawSlot(screen: AbstractContainerScreen<*>, graphics: GuiGraphicsExtractor, slot: Slot) {
        if (!showLevelReq && !showMissingOverlay && !showMemberCount) return; val m = marksOf(slot.index, listingHead(screen, slot) ?: return)
        if (showLevelReq && m.levelReq != null) drawScaled(graphics, m.levelReq, slot.x + 16f - mc.font.width(m.levelReq) * 0.6f, slot.y.toFloat(), 0.6f)
        if (showMissingOverlay) { m.missingTop?.let { drawScaled(graphics, it, slot.x.toFloat(), slot.y + 10f, 0.65f) }; m.missingBottom?.let { drawScaled(graphics, it, slot.x.toFloat(), slot.y + 4f, 0.65f) } }
        if (showMemberCount) drawScaled(graphics, m.count, slot.x + 16f - mc.font.width(m.count) * 0.65f, slot.y + 10f, 0.65f)
    }
    private fun drawScaled(g: GuiGraphicsExtractor, text: Any, x: Float, y: Float, scale: Float) {
        val pose = g.pose(); pose.pushMatrix(); pose.translate(x, y); pose.scale(scale)
        if (text is String) g.text(mc.font, text, 0, 0, -1, true) else g.text(mc.font, text as FormattedCharSequence, 0, 0, -1, true); pose.popMatrix()
    }
    private class Member(val name: String, val prefix: String, val floor: Int, val master: Boolean) { val plain: Component = Component.literal(prefix) }
    private class Parsed(val stack: ItemStack, val size: Int, val members: Array<Member?>, val missing: List<DungeonClass>) {
        var missingFor: DungeonClass? = null; var missingHex: String? = null; var missingLine: Component? = null
        var requested = false; var out: List<Component>? = null; var outKey = 0; var outMissing: Component? = null; var outUntil = 0L
    }
    private fun parse(stack: ItemStack, lines: List<Component>): Parsed {
        parsed?.let { if (it.stack === stack && it.size == lines.size) return it }
        var floor = 0; var master = false; val missing = classes.toMutableList(); val members = arrayOfNulls<Member>(lines.size)
        for (i in lines.indices) {
            val clean = lines[i].string.noControlCodes; if ("Dungeon: Master Mode" in clean) master = true; floorRegex.find(clean)?.let { floor = romanToInt(it.groupValues[1]) }
            val (name, className, level) = partyMemberRegex.matchEntire(clean)?.destructured ?: continue
            classNamed(className)?.let(missing::remove); members[i] = Member(name, " §b$name: §e$className ${LEVEL_COLORS[(level.toInt() / 5).coerceIn(0, 10)]}$level ", floor, master)
        }
        return Parsed(stack, lines.size, members, missing).also { parsed = it }
    }
    private fun missingLine(p: Parsed): Component {
        val mine = ClassDetect.myClass(); val hex = mine?.hexCode; p.missingLine?.let { if (p.missingFor == mine && p.missingHex === hex) return it }
        return hexText("§cMissing: §7" + p.missing.joinToString(", ") { val l = it.name.lowercase().replaceFirstChar(Char::titlecase); if (it == mine) "$hex§l$l§7" else l }).also { p.missingLine = it; p.missingFor = mine; p.missingHex = hex }
    }
    fun decorateTooltip(screen: AbstractContainerScreen<*>, stack: ItemStack, lines: List<Component>): List<Component> {
        if (!enabled || !stack.`is`(Items.PLAYER_HEAD) || !inDungeonFinder(screen) || screen.menu.slots.none { isListingSlot(it.index) && it.item === stack }) return lines
        val p = parse(stack, lines); val wantStats = tooltipCata || tooltipSecrets || tooltipMp || tooltipPb; val missing = if (showMissingTooltip) missingLine(p) else null
        if (wantStats && !p.requested) {
            p.requested = true; val names = p.members.mapNotNull { m -> m?.name?.takeIf { fresh(it.lowercase()) == null && pending.add(it.lowercase()) } }
            if (names.isNotEmpty()) scope.launch { RequestUtils.prefetchUuids(names); for (n in names) fetchStats(n, n.lowercase()) }
        }
        val key = fetches.get() * 32 + (if (tooltipCata) 1 else 0) + (if (tooltipSecrets) 2 else 0) + (if (tooltipMp) 4 else 0) + (if (tooltipPb) 8 else 0) + (if (wantStats) 16 else 0)
        p.out?.let { if (p.outKey == key && p.outMissing === missing && System.currentTimeMillis() < p.outUntil) return it }
        shownUntil = Long.MAX_VALUE; val out = ArrayList<Component>(lines.size + 1)
        for (i in lines.indices) out += p.members[i]?.let { m -> if (wantStats) Component.literal(m.prefix + memberStats(m.name, m.floor, m.master)) else m.plain } ?: lines[i]
        if (missing != null) out += missing; return out.also { p.out = it; p.outKey = key; p.outMissing = missing; p.outUntil = shownUntil }
    }
    private fun fresh(key: String) = profiles[key]?.takeIf { System.currentTimeMillis() - it.time < 600_000L }
    private fun fetchStats(name: String, key: String) = scope.launch {
        fetchPermits.withPermit {
            val res = RequestUtils.getProfile(name)
            if (profiles.size >= 256) { val cut = System.currentTimeMillis() - 600_000L; profiles.entries.removeIf { it.value.time < cut }; if (profiles.size >= 256) profiles.clear() }
            profiles[key] = Fetched(res.getOrNull()?.memberData?.let(::statsOf)); pending.remove(key); fetches.incrementAndGet()
        }
    }
    private fun memberStats(name: String, floor: Int, master: Boolean): String {
        val key = name.lowercase(); val fetched = fresh(key) ?: run { if (pending.add(key)) fetchStats(name, key); return "§7(Loading...)" }
        shownUntil = minOf(shownUntil, fetched.time + 600_000L); val s = fetched.stats ?: return "§c(Failed)"
        return buildString {
            if (tooltipCata) append("§b(§6${s.cata}§b)§r "); if (tooltipSecrets) append("§8[§a${s.secrets}§8/§b${"%.2f".format(s.avgSecrets)}§8]§r "); if (tooltipMp) append("§8[§d${s.mp ?: "API off"}§8]§r ")
            if (tooltipPb) { val pb = (if (master) s.pbMaster else s.pb).getOrNull(floor) ?: Double.NaN; val sec = pb.toLong() / 1000; append("§8[§9${if (pb.isNaN()) "N/A" else "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"}§8]§r ") }
        }
    }
}
