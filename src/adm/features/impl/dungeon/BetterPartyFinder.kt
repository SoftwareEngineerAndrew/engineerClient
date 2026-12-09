package com.adm.features.impl.dungeon

import com.engineerclient.party.PartyChat
import com.engineerclient.ClassDetect
import com.adm.AdmMod.scope
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.ActionSetting
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.commands.fetchAndDisplayCataStats
import com.adm.events.GuiEvent
import com.adm.events.MessageEvent
import com.adm.events.ScreenCloseEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.formatNumber
import com.adm.utils.alert
import com.adm.utils.formatTime
import com.adm.utils.handlers.schedule
import com.adm.utils.lore
import com.adm.utils.modMessage
import com.adm.utils.hexText
import com.adm.utils.network.hypixelapi.HypixelData
import com.adm.utils.network.hypixelapi.RequestUtils
import com.adm.utils.noControlCodes
import com.adm.utils.romanToInt
import com.adm.utils.toFixed
import com.adm.utils.sendCommand
import com.adm.utils.skyblock.PartyUtils
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.Floor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import net.minecraft.util.FormattedCharSequence
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object BetterPartyFinder : Module(
    name = "Better Party Finder",
    description = "Party Finder overlay, stats of players who join your party and autokick.",
) {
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
    private val magicalPowerReq by NumberSetting("Magical Power", 1300, 0..2000, 20, desc = "Magical power minimum for kicking.").withDependency { autoKickToggle  }
    private val apiOffKick by BooleanSetting("Api Off Kick", false, desc = "Kicks if the player's api is off. If this setting is disabled, it will ignore the item check when players have api disabled.").withDependency { autoKickToggle }

    private val kickCache by BooleanSetting("Kick Cache", true, desc = "Caches kicked players to automatically kick when they attempt to rejoin.").withDependency { autoKickToggle }
    private val action by ActionSetting("Clear Cache", desc = "Clears the kick list cache.") { kickedList.clear() }.withDependency { autoKickToggle && kickCache }

    //https://regex101.com/r/XYnAVm/2
    private val pfRegex = Regex("^Party Finder > (?:\\[.{1,7}])? ?(.{1,16}) joined the dungeon group! \\(.*\\)$")

    private val kickedList = ConcurrentHashMap.newKeySet<String>()
    private var selfJoinedLast = false

    private val partyMemberRegex = Regex("^\\s*(\\w{1,16}):?\\s+(Archer|Tank|Berserk|Healer|Mage)\\s*\\((\\d+)\\)\\s*$")
    private val levelRequiredRegex = Regex("Dungeon Level Required:\\s*(\\d+)")
    private val floorRegex = Regex("Floor:\\s*Floor\\s+(\\w+)")
    private val classes = DungeonClass.entries.filter { it != DungeonClass.EMPTY }
    private val listingSlots = setOf(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34)

    // pb/pbMaster indexed by floor; NaN = none
    private class Stats(val cata: Int, val secrets: Long, val avgSecrets: Double, val mp: Int?, val pb: DoubleArray, val pbMaster: DoubleArray)
    private class Fetched(val stats: Stats?, val until: Long)

    private fun pbs(t: HypixelData.DungeonTypeData) = DoubleArray(8) { t.fastestTimeSPlus["$it"] ?: Double.NaN }

    private fun statsOf(member: HypixelData.MemberData): Stats {
        val types = member.dungeons.dungeonTypes
        return Stats(
            types.catacombs.level.toInt(), member.dungeons.secrets, member.dungeons.avrSecrets,
            if (member.inventoryApi) member.magicalPower else null, pbs(types.catacombs), pbs(types.mastermode),
        )
    }
    private val profiles = ConcurrentHashMap<String, Fetched>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val fetches = AtomicInteger()
    private var shownUntil = Long.MAX_VALUE
    private val fetchPermits = Semaphore(5)
    // listed members waiting for a background fetch; key -> name, guarded by itself
    private val queued = LinkedHashMap<String, String>()
    private var draining = false
    private val seen = arrayOfNulls<ItemStack>(35)

    private const val STATS_TTL_MS = 2 * 60 * 60 * 1000L
    private const val FAILED_TTL_MS = 60 * 1000L
    // proxy limit unpublished: paced like one Hypixel key (120/min)
    private const val PREFETCH_GAP_MS = 500L

    init {
        // tooltip lines change when a fetch lands or a shown stat expires
        io.github.aeterna.gui.TooltipCache.registerContributor("Better Party Finder", java.util.function.IntSupplier {
            fetches.get() * 2 + (if (System.currentTimeMillis() >= shownUntil) 1 else 0)
        })
        on<MessageEvent.Chat> {
            if (message == "Party Finder > Your dungeon group is full! Click here to warp to the dungeon!") {
                if (fullTitle && !selfJoinedLast) alert("§aParty Full")
                return@on
            }
            if (!statsDisplay && !autoKickToggle && !joinTitle && !fullTitle) return@on
            val (name) = pfRegex.find(message)?.destructured ?: return@on
            selfJoinedLast = name == mc.player?.name?.string
            if (selfJoinedLast) return@on
            if (joinTitle) alert("§b$name §ajoined")
            if (!statsDisplay && !autoKickToggle) return@on

            scope.launch {
                val profile = RequestUtils.getProfile(name)
                if (statsDisplay) fetchAndDisplayCataStats(profile)
                if (sendKickLine) modMessage(Component.literal("§aPress to kick $name").withStyle {
                    it.withClickEvent(ClickEvent.RunCommand("/party kick $name"))
                })

                if (autoKickToggle && PartyUtils.isLeader()) {
                    if (kickCache && name in kickedList ) {
                        sendCommand("party kick $name")
                        modMessage("Kicked $name since they have been kicked previously.")
                        return@launch
                    }

                    val kickedReasons = mutableListOf<String>()

                    val member = profile.getOrNull()?.memberData ?: return@launch modMessage("Could not find member data for $name")

                    val dungeons = member.dungeons
                    val floorName = "${if (mmToggle) "m" else "f"}${floor.floorNumber}"
                    val dungeon = if (mmToggle) dungeons.dungeonTypes.mastermode else dungeons.dungeonTypes.catacombs
                    dungeon.fastestTimeSPlus["${floor.floorNumber}"]?.let {
                        if (maximumSeconds < it / 1000)
                            kickedReasons.add(
                                "Did not meet time req for $floorName: ${formatTime(it.toLong())}/${formatTime(maximumSeconds * 1000L, 0)}"
                            )
                    } ?: kickedReasons.add("Couldn't confirm completion status for $floorName")

                    (dungeons.secrets + member.playerStats.bloodMobKills / 4).let {
                        if (it < (secretsMin * 1000)) kickedReasons.add("Did not meet secret req: ${formatNumber(it.toString())}/${secretsMin}k")
                    }

                    if (member.inventoryApi) {
                        val mp = member.magicalPower
                        if (mp < magicalPowerReq) kickedReasons.add("Did not meet mp req: ${mp}/$magicalPowerReq")
                    } else if (apiOffKick) kickedReasons.add("Inventory API is off")

                    if (kickedReasons.isNotEmpty()) {
                        if (informKicked) {
                            schedule(6) { sendCommand("party kick $name") }
                            PartyChat.say("Kicked $name for: ${kickedReasons.joinToString(", ")}")
                        } else sendCommand("party kick $name")

                        kickedList.add(name)
                        return@launch modMessage("Kicking $name for: \n${kickedReasons.joinToString(" \n")}")
                    }
                }
            }
        }

        on<TickEvent.End> {
            if (!wantStats()) return@on
            val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return@on
            if (inDungeonFinder(screen)) prefetchListed(screen)
        }

        on<ScreenCloseEvent> {
            seen.fill(null)
            // fresh() already ignores these; dropped so the map doesn't grow with every listed player
            val now = System.currentTimeMillis()
            profiles.values.removeIf { now >= it.until }
            synchronized(queued) {
                pending.removeAll(queued.keys)
                queued.clear()
            }
        }

        on<GuiEvent.SlotClick> {
            if (!autoKickToggle || !fromListing) return@on
            val screen = screen as? AbstractContainerScreen<*> ?: return@on
            if (screen.title.string != "Group Builder") return@on
            if (screen.menu.slots.getOrNull(slotIndex)?.item?.hoverName?.string != "Confirm Group") return@on
            readListing(screen)
        }
    }

    private val noteSub = Regex("""(?i)\bsub\s*(\d{1,2})(?:[:.]([0-5]\d))?\b""")
    private val noteTime = Regex("""\b(\d{1,2}):([0-5]\d)\b""")

    private fun selected(screen: AbstractContainerScreen<*>, name: String): String? =
        screen.menu.slots.firstOrNull { it.item.hoverName.string == name }?.item?.lore
            ?.firstNotNullOfOrNull { it.string.noControlCodes.substringAfter("Currently Selected: ", "").takeIf(String::isNotEmpty) }

    // Group Builder confirm: dungeon type + floor + time in note -> auto-kick reqs
    private fun readListing(screen: AbstractContainerScreen<*>) {
        val type = selected(screen, "Select Dungeon Type") ?: return
        val number = selected(screen, "Select Floor")?.substringAfter("Floor ", "")?.takeIf { it.isNotEmpty() }?.let(::romanToInt) ?: return
        if (number !in 1..7) return
        floorSetting.value = Floor.entries[number]
        mmSetting.value = type.startsWith("Master Mode")
        val note = screen.menu.slots.firstOrNull { it.item.hoverName.string == "Set Group Note" }?.item?.lore
            ?.joinToString(" ") { it.string.noControlCodes }.orEmpty()
        val seconds = noteSub.find(note)?.let { it.groupValues[1].toInt() * 60 + (it.groupValues[2].toIntOrNull() ?: 0) }
            ?: noteTime.find(note)?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
        if (seconds != null && seconds in 60..480) pbSetting.value = seconds
        modMessage("§aAuto Kick set to ${if (mmToggle) "M" else "F"}$number, ${formatTime(maximumSeconds * 1000L, 0)}.")
    }

    private var finderScreen: AbstractContainerScreen<*>? = null
    private var finderStar: ItemStack? = null
    private var finderOpen = false
    private var finderClass: DungeonClass? = null

    private fun inDungeonFinder(screen: AbstractContainerScreen<*>): Boolean {
        val star = screen.menu.slots.getOrNull(50)?.item
        if (screen !== finderScreen || star !== finderStar) {
            finderScreen = screen
            finderStar = star
            finderOpen = isDungeonFinder(screen, star)
            finderClass = ClassDetect.myClass()
        }
        return finderOpen
    }

    // other activities' PF share title "Party Finder"; dungeon PF = nether star lore lacks "Combat Level"
    private fun isDungeonFinder(screen: AbstractContainerScreen<*>, star: ItemStack?): Boolean {
        if (star == null || !star.`is`(Items.NETHER_STAR) || screen.title.string != "Party Finder") return false
        val line = star.lore.getOrNull(5)?.string ?: return false
        return !line.contains("Combat Level: ")
    }

    private fun listing(screen: AbstractContainerScreen<*>, stack: ItemStack): Boolean =
        enabled && stack.`is`(Items.PLAYER_HEAD) && inDungeonFinder(screen) &&
            screen.menu.slots.any { it.index in listingSlots && it.item === stack }

    private fun classNamed(name: String) = classes.firstOrNull { it.name.equals(name, ignoreCase = true) }

    private class Marks(
        val stack: ItemStack, val levelReq: String?, val missingTop: FormattedCharSequence?, val missingBottom: FormattedCharSequence?, val count: String,
        val taken: Set<DungeonClass>, val lockedOut: Boolean, val lowCata: Boolean, val lowClass: Boolean,
    )
    private val marks = arrayOfNulls<Marks>(35)

    private fun marksOf(index: Int, stack: ItemStack): Marks {
        marks[index]?.takeIf { it.stack === stack }?.let { return it }
        var levelRequired = 0
        var members = 0
        var lockedOut = false
        var lowCata = false
        var lowClass = false
        val taken = HashSet<DungeonClass>()
        for (line in stack.lore) {
            val clean = line.string.noControlCodes
            levelRequiredRegex.find(clean)?.let { levelRequired = it.groupValues[1].toInt() }
            partyMemberRegex.matchEntire(clean)?.let { m -> members++; classNamed(m.groupValues[2])?.let(taken::add) }
            when {
                clean.startsWith("Complete previous floor first") -> lockedOut = true
                clean.startsWith("Requires Catacombs Level") -> lowCata = true
                clean.startsWith("Requires a Class at Level") -> lowClass = true
            }
        }
        val missing = classes.filter { it !in taken }.map { "${it.hexCode}§l${it.name[0]}" }
        return Marks(
            stack,
            if (levelRequired != 0) "§c$levelRequired" else null,
            missing.take(2).joinToString("").takeIf { it.isNotEmpty() }?.let { hexText(it).visualOrderText },
            missing.drop(2).take(2).joinToString("").takeIf { it.isNotEmpty() }?.let { hexText(it).visualOrderText },
            members.toString(),
            taken, lockedOut, lowCata, lowClass,
        ).also { marks[index] = it }
    }

    private fun canJoin(m: Marks): Boolean =
        !m.lockedOut && (ignoreCata || !m.lowCata) && (ignoreClassLevel || !m.lowClass) &&
            (ignoreOwnClass || finderClass.let { it == null || it !in m.taken })

    // Listing fill (behind the head) and texts (over it) planned per slot (SlotPlan) instead of per-slot extractSlot injects.
    // epoch = settings + the finder's identity star (inDungeonFinder/finderClass are re-read when it changes).
    val slotPlanProvider = object : com.engineerclient.gui.SlotPlan.Provider {
        override val name = "Better Party Finder"
        override fun epoch(screen: AbstractContainerScreen<*>): Long {
            if (!enabled) return 0L
            var e = 1L + (if (canJoinHighlight) 2 else 0) + (if (showLevelReq) 4 else 0) + (if (showMissingOverlay) 8 else 0) +
                (if (showMemberCount) 16 else 0) + (if (ignoreCata) 32 else 0) + (if (ignoreClassLevel) 64 else 0) + (if (ignoreOwnClass) 128 else 0)
            val slots = screen.menu.slots
            e = e * 31 + System.identityHashCode(if (slots.size > 50) slots[50].item else null)
            return e
        }

        override fun decorate(screen: AbstractContainerScreen<*>, slot: Slot, stack: ItemStack, out: com.engineerclient.gui.SlotPlan.Deco) {
            if (!enabled || slot.index !in listingSlots || stack.isEmpty || !stack.`is`(Items.PLAYER_HEAD)) return
            if (!canJoinHighlight && !showLevelReq && !showMissingOverlay && !showMemberCount) return
            if (!inDungeonFinder(screen)) return
            val m = marksOf(slot.index, stack)
            if (canJoinHighlight) out.fill(0, 0, 16, 16, if (canJoin(m)) 0xA055FF55.toInt() else 0xA0FF5555.toInt())
            if (showLevelReq && m.levelReq != null) out.textOver(m.levelReq, 16f - mc.font.width(m.levelReq) * 0.6f, 0f, 0.6f, -1)
            if (showMissingOverlay) {
                m.missingTop?.let { out.textOver(it, 0f, 10f, 0.65f, -1) }
                m.missingBottom?.let { out.textOver(it, 0f, 4f, 0.65f, -1) }
            }
            if (showMemberCount) out.textOver(m.count, 16f - mc.font.width(m.count) * 0.65f, 10f, 0.65f, -1)
        }
    }

    private class Member(val name: String, val prefix: String, val floor: Int, val master: Boolean) {
        val plain: Component = Component.literal(prefix)
    }
    private class Parsed(val stack: ItemStack, val size: Int, val members: Array<Member?>, val missing: List<DungeonClass>) {
        var missingFor: DungeonClass? = null
        var missingHex: String? = null
        var missingLine: Component? = null
        var requested = false
        var out: List<Component>? = null
        var outKey = 0
        var outMissing: Component? = null
        var outUntil = 0L
    }
    private var parsed: Parsed? = null

    // tooltip queries every frame; cache per stack
    private fun parse(stack: ItemStack, lines: List<Component>): Parsed {
        parsed?.let { if (it.stack === stack && it.size == lines.size) return it }
        var floor = 0
        var master = false
        val missing = classes.toMutableList()
        val members = arrayOfNulls<Member>(lines.size)
        for (i in lines.indices) {
            val clean = lines[i].string.noControlCodes
            if (clean.contains("Dungeon: Master Mode")) master = true
            floorRegex.find(clean)?.let { floor = romanToInt(it.groupValues[1]) }
            val m = partyMemberRegex.matchEntire(clean) ?: continue
            val (name, className, level) = m.destructured
            classNamed(className)?.let(missing::remove)
            members[i] = Member(name, " §b$name: §e$className ${levelColor(level.toInt())}$level ", floor, master)
        }
        return Parsed(stack, lines.size, members, missing).also { parsed = it }
    }

    private fun missingLine(p: Parsed): Component {
        val mine = ClassDetect.myClass()
        val hex = mine?.hexCode
        p.missingLine?.let { if (p.missingFor == mine && p.missingHex === hex) return it }
        return hexText("§cMissing: §7" + p.missing.joinToString(", ") { clazz ->
            val label = clazz.name.lowercase().replaceFirstChar(Char::titlecase)
            if (clazz == mine) "$hex§l$label§7" else label
        }).also { p.missingLine = it; p.missingFor = mine; p.missingHex = hex }
    }

    fun decorateTooltip(screen: AbstractContainerScreen<*>, stack: ItemStack, lines: List<Component>): List<Component> {
        if (!listing(screen, stack)) return lines
        val p = parse(stack, lines)
        val wantStats = wantStats()
        val missing = if (showMissingTooltip) missingLine(p) else null
        if (wantStats && !p.requested) {
            p.requested = true
            requestStats(p)
        }

        val key = fetches.get() * 32 + (if (tooltipCata) 1 else 0) + (if (tooltipSecrets) 2 else 0) + (if (tooltipMp) 4 else 0) + (if (tooltipPb) 8 else 0) + (if (wantStats) 16 else 0)
        p.out?.let { if (p.outKey == key && p.outMissing === missing && System.currentTimeMillis() < p.outUntil) return it }
        shownUntil = Long.MAX_VALUE
        val out = ArrayList<Component>(lines.size + 1)
        for (i in lines.indices) {
            val m = p.members[i]
            out += if (m == null) lines[i] else if (wantStats) Component.literal(m.prefix + memberStats(m.name, m.floor, m.master)) else m.plain
        }
        if (missing != null) out += missing
        p.out = out; p.outKey = key; p.outMissing = missing; p.outUntil = shownUntil
        return out
    }

    private fun wantStats() = tooltipCata || tooltipSecrets || tooltipMp || tooltipPb

    private fun fresh(key: String) = profiles[key]?.takeIf { System.currentTimeMillis() < it.until }

    // failures retry soon so a capped proxy doesn't pin "Failed" for the whole TTL
    private suspend fun fetch(name: String, key: String): Fetched {
        val result = fetchPermits.withPermit { RequestUtils.getProfile(name) }
        val now = System.currentTimeMillis()
        val fetched = if (result.isSuccess) Fetched(result.getOrNull()?.memberData?.let(::statsOf), now + STATS_TTL_MS)
            else Fetched(null, now + FAILED_TTL_MS)
        profiles[key] = fetched
        pending.remove(key)
        fetches.incrementAndGet()
        return fetched
    }

    // hovered: jumps the background queue
    private fun claim(key: String): Boolean =
        fresh(key) == null && (synchronized(queued) { queued.remove(key) != null } || pending.add(key))

    private fun prefetchListed(screen: AbstractContainerScreen<*>) {
        var names: ArrayList<String>? = null
        for (i in listingSlots) {
            val stack = screen.menu.slots.getOrNull(i)?.item ?: continue
            if (stack === seen[i]) continue
            seen[i] = stack
            if (!stack.`is`(Items.PLAYER_HEAD)) continue
            for (line in stack.lore) {
                val m = partyMemberRegex.matchEntire(line.string.noControlCodes) ?: continue
                val list = names ?: ArrayList<String>().also { names = it }
                list.add(m.groupValues[1])
            }
        }
        val listed = names ?: return
        synchronized(queued) {
            for (name in listed) {
                val key = name.lowercase()
                if (fresh(key) == null && pending.add(key)) queued[key] = name
            }
            if (draining || queued.isEmpty()) return
            draining = true
        }
        scope.launch { drain() }
    }

    private suspend fun drain() {
        RequestUtils.prefetchUuids(synchronized(queued) { queued.values.toList() })
        while (true) {
            val (key, name) = synchronized(queued) {
                val k = queued.keys.firstOrNull() ?: run { draining = false; return }
                k to queued.remove(k)!!
            }
            fetch(name, key)
            delay(PREFETCH_GAP_MS)
        }
    }

    // one batched name->uuid lookup per party before profile reqs
    private fun requestStats(p: Parsed) {
        val names = p.members.mapNotNull { m -> m?.name?.takeIf { claim(it.lowercase()) } }
        if (names.isEmpty()) return
        scope.launch {
            RequestUtils.prefetchUuids(names)
            for (name in names) scope.launch { fetch(name, name.lowercase()) }
        }
    }

    fun lookup(name: String) {
        val key = name.lowercase()
        fresh(key)?.let { return printStats(name, it.stats) }
        modMessage("§aFetching Party Finder stats for §6$name§a...")
        synchronized(queued) { queued.remove(key) }
        pending.add(key)
        scope.launch { printStats(name, fetch(name, key).stats) }
    }

    private fun printStats(name: String, stats: Stats?) {
        if (stats == null) return modMessage("§cNo stats for §6$name§c.")
        val pbs = buildString {
            for (f in 1..7) if (!stats.pb[f].isNaN()) append(" §eF$f §7${mmss(stats.pb[f].toLong())}")
            for (f in 1..7) if (!stats.pbMaster[f].isNaN()) append(" §cM$f §7${mmss(stats.pbMaster[f].toLong())}")
        }
        modMessage("§b$name§7: Cata §6${stats.cata} §8| §7Secrets §a${formatNumber(stats.secrets.toString())} " +
            "§8(§b${stats.avgSecrets.toFixed(1)}§7/run§8) §8| §7MP §d${stats.mp ?: "API off"}\n§7S+ PB:${pbs.ifEmpty { " §8none" }}")
    }

    private fun memberStats(name: String, floor: Int, master: Boolean): String {
        val key = name.lowercase()
        val fetched = fresh(key)
        if (fetched == null) {
            if (claim(key)) scope.launch { fetch(name, key) }
            return "§7(Loading...)"
        }
        shownUntil = minOf(shownUntil, fetched.until)
        val stats = fetched.stats ?: return "§c(Failed)"
        return buildString {
            if (tooltipCata) append("§b(§6${stats.cata}§b)§r ")
            if (tooltipSecrets) append("§8[§a${stats.secrets}§8, §b${"%.1f".format(stats.avgSecrets)}§7/run§8]§r ")
            if (tooltipMp) append("§8[§d${stats.mp ?: "API off"}§8]§r ")
            if (tooltipPb) {
                val pb = (if (master) stats.pbMaster else stats.pb).getOrNull(floor) ?: Double.NaN
                append("§8[§9${if (pb.isNaN()) "N/A" else mmss(pb.toLong())}§8]§r ")
            }
        }
    }

    private fun mmss(ms: Long): String {
        val secs = ms / 1000
        return "${secs / 60}:${(secs % 60).toString().padStart(2, '0')}"
    }

    private fun levelColor(level: Int) = when {
        level >= 50 -> "§c§l"
        level >= 45 -> "§c"
        level >= 40 -> "§6"
        level >= 35 -> "§d"
        level >= 30 -> "§9"
        level >= 25 -> "§b"
        level >= 20 -> "§2"
        level >= 15 -> "§a"
        level >= 10 -> "§e"
        level >= 5 -> "§f"
        else -> "§7"
    }
}
