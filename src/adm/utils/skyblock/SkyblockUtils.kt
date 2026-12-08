package com.adm.utils.skyblock

import com.adm.AdmMod.mc; import com.adm.events.*; import com.adm.events.core.*
import com.adm.utils.NameMemo; import com.adm.utils.handlers.TickTask; import com.adm.utils.handlers.schedule; import com.adm.utils.noControlCodes; import com.adm.utils.startsWithOneOf
import net.hypixel.data.type.GameType; import net.hypixel.modapi.HypixelModAPI
import net.hypixel.modapi.packet.impl.clientbound.*; import net.hypixel.modapi.packet.impl.clientbound.event.ClientboundLocationPacket; import net.hypixel.modapi.packet.impl.serverbound.ServerboundPartyInfoPacket
import net.minecraft.core.BlockPos; import net.minecraft.network.protocol.game.*; import net.minecraft.world.entity.EquipmentSlot; import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.decoration.ArmorStand; import net.minecraft.world.entity.monster.Giant; import net.minecraft.world.entity.monster.cubemob.MagmaCube; import kotlin.jvm.optionals.getOrNull

enum class Island(val displayName: String) {
    SinglePlayer("Singleplayer"), PrivateIsland("Private Island"), Garden("Garden"), SpiderDen("Spider's Den"), CrimsonIsle("Crimson Isle"), TheEnd("The End"),
    GoldMine("Gold Mine"), DeepCaverns("Deep Caverns"), DwarvenMines("Dwarven Mines"), CrystalHollows("Crystal Hollows"), FarmingIsland("The Farming Islands"),
    ThePark("The Park"), Dungeon("Catacombs"), DungeonHub("Dungeon Hub"), Hub("Hub"), DarkAuction("Dark Auction"), JerryWorkshop("Jerry's Workshop"),
    Kuudra("Kuudra"), Mineshaft("Mineshaft"), Rift("The Rift"), BackwaterBayou("Backwater Bayou"), MoongladeMarsh("Moonglade Marsh"),
    LotusAtoll("Lotus Atoll"), TorrhusCanyon("Torrhus Canyon"), Safari("Safari"), Unknown("(Unknown)");
}

object LocationUtils {
    var isInSkyblock = false; private set; var currentArea: Island = Island.Unknown; private set(v) { field = v; if (v !== Island.Unknown) LocationChangeEvent.postAndCatch() }
    var lobbyId: String? = null; private set; private val lobbyRegex = Regex("\\d\\d/\\d\\d/\\d\\d (\\w{0,6}) *")
    private var pendingArea: Island? = null; private var pendingSkyblock = false; private var pendingKnown = false; @Volatile private var apiKnown = false

    init {
        HypixelModAPI.getInstance().subscribeToEventPacket(ClientboundLocationPacket::class.java)
        HypixelModAPI.getInstance().createHandler(ClientboundLocationPacket::class.java) { packet ->
            val sb = packet.serverType.getOrNull() == GameType.SKYBLOCK
            val area = if (sb) packet.map.getOrNull()?.let { if (it == "Dungeon") Island.Dungeon else Island.entries.firstOrNull { e -> e.displayName.equals(it, true) } ?: Island.Unknown } ?: Island.Unknown else Island.Unknown
            val known = !sb || area !== Island.Unknown
            if (mc.player == null) { pendingArea = area; pendingSkyblock = sb; pendingKnown = known; return@createHandler }
            if (known) apiKnown = true; if (sb) isInSkyblock = true; if (area !== Island.Unknown && currentArea !== area) currentArea = area
        }
        onReceive<ClientboundPlayerInfoUpdatePacket> {
            if (apiKnown || !isCurrentArea(Island.Unknown) || actions().none { it == ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME }) return@onReceive
            val area = entries().find { it.displayName?.string?.startsWithOneOf("Area: ", "Dungeon: ") == true }?.displayName?.string ?: return@onReceive
            currentArea = Island.entries.firstOrNull { area.contains(it.displayName, true) } ?: Island.Unknown
        }
        onReceive<ClientboundSetObjectivePacket> { if (!isInSkyblock) isInSkyblock = objectiveName == "SBScoreboard" }
        onReceive<ClientboundSetPlayerTeamPacket>(EventPriority.LOW) {
            val text = parameters.getOrNull()?.let { (it.playerPrefix.string + it.playerSuffix.string).noControlCodes } ?: return@onReceive
            lobbyRegex.find(text)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() && it.length >= (lobbyId?.length ?: 0) }?.let { lobbyId = it }
        }
        on<LevelEvent.Load> { currentArea = if (mc.hasSingleplayerServer()) Island.SinglePlayer else pendingArea ?: Island.Unknown; isInSkyblock = pendingSkyblock; apiKnown = pendingKnown; lobbyId = null; pendingArea = null; pendingSkyblock = false; pendingKnown = false }
    }
    fun isCurrentArea(area: Island) = currentArea == Island.SinglePlayer || currentArea == area
    fun isCurrentArea(vararg areas: Island) = currentArea == Island.SinglePlayer || areas.any { currentArea == it }
}

object PartyUtils {
    private const val RANK = "(?:\\[[^]]*?])? ?"
    private val joinedSelf = Regex("^You have joined ($RANK)(\\w{1,16})'s? party!$")
    private val addPatterns = listOf(Regex("^($RANK)(\\w{1,16}) joined the party\\.$"), Regex("^Party Finder > ($RANK)(\\w{1,16}) joined the group! \\(Combat Level (\\d+)\\)$"), Regex("^Party Finder > ()(\\w{1,16}) joined the dungeon group! \\((\\w+) Level (\\d+)\\)$"))
    private val removePatterns = listOf(Regex("^($RANK)(\\w{1,16}) has left the party\\.$"), Regex("^($RANK)(\\w{1,16}) has been removed from the party\\.$"), Regex("^Kicked ($RANK)(\\w{1,16}) because they were offline\\.$"), Regex("^($RANK)(\\w{1,16}) was removed from your party because they disconnected\\.$"))
    private val transferLeave = Regex("^The party was transferred to ($RANK)(\\w{1,16}) because ($RANK)(\\w{1,16}) left$"); private val transferBy = Regex("^The party was transferred to ($RANK)(\\w{1,16}) by ($RANK)(\\w{1,16})$")
    private val partyChat = Regex("^Party > ($RANK)(\\w{1,16}): (.+)$"); private val partyInvite = Regex("^($RANK)(\\w{1,16}) invited ($RANK)(\\w{1,16}) to the party! They have 60 seconds to accept.$")
    private val leaderPatterns = listOf(Regex("^The party leader, ($RANK)(\\w{1,16}) has disconnected, they have 5 minutes to rejoin before the party is disbanded\\.$"), Regex("^The party leader ($RANK)(\\w{1,16}) has rejoined\\.$"))
    private val memberFormat = Regex("^($RANK)(\\w{1,16})$"); private val partyWith = Regex("^You'll be partying with: (.+)$")
    private val queuedInFinder = Regex("^Party Finder > Your party has been queued in the dungeon finder!$")
    private val membersList = Regex("^Party (Leader|Moderators|Members): (.+)$")
    private val disbandPatterns = listOf(Regex("^($RANK)(\\w{1,16}) has disbanded the party!$"), Regex("^You have been kicked from the party by ($RANK)(\\w{1,16})$"), Regex("^The party was disbanded because all invites expired and the party was empty.$"), Regex("^The party was disbanded because the party leader disconnected.$"), Regex("^You left the party.$"), Regex("^You are not currently in a party.$"))

    val members = mutableListOf<String>(); var partyLeader: String? = null; private set; var isInParty = false; private set; private var lastRequest = 0L; private var requestQueued = false

    init {
        on<MessageEvent.Chat> { if (parseChat(message)) requestPartyInfo() }; on<LevelEvent.Load> { requestPartyInfo() }
        HypixelModAPI.getInstance().createHandler(ClientboundHelloPacket::class.java) { if (mc.player != null) requestPartyInfo() }
        HypixelModAPI.getInstance().createHandler(ClientboundPartyInfoPacket::class.java, ::onPartyInfo)
    }

    private fun parseChat(message: String): Boolean {
        if (!message.contains("arty") && !message.startsWith("Kicked ")) return false
        for (r in addPatterns) r.find(message)?.let { addMember(it.groupValues[2]); return true }
        joinedSelf.find(message)?.let { addMember(it.groupValues[2]); partyLeader = it.groupValues[2]; addMember(mc.player?.gameProfile?.name ?: return true); return true }
        for (r in removePatterns) r.find(message)?.let { removeMember(it.groupValues[2]); return true }
        transferBy.find(message)?.let { addMember(it.groupValues[2]); addMember(it.groupValues[4]); partyLeader = it.groupValues[2]; return true }
        transferLeave.find(message)?.let { addMember(it.groupValues[2]); partyLeader = it.groupValues[2]; removeMember(it.groupValues[4]); return true }
        for (r in leaderPatterns) r.find(message)?.let { partyLeader = it.groupValues[2]; return true }
        partyChat.find(message)?.let { addMember(it.groupValues[2]); return false }
        partyInvite.find(message)?.let { addMember(it.groupValues[2]); if (partyLeader == null) partyLeader = it.groupValues[2]; return false }
        queuedInFinder.find(message)?.let { val me = mc.player?.gameProfile?.name ?: return true; addMember(me); if (partyLeader == null) partyLeader = me; return true }
        if (disbandPatterns.any { it.containsMatchIn(message) }) { disband(); return true }
        membersList.find(message)?.let { m -> val isL = m.groupValues[1] == "Leader"; m.groupValues[2].split(" ●").forEach { seg -> memberFormat.find(seg.trim())?.groupValues?.get(2)?.let { addMember(it); if (isL) partyLeader = it } }; return true }
        partyWith.find(message)?.let { m -> m.groupValues[1].split(", ").forEach { s -> memberFormat.find(s.trim())?.let { addMember(it.groupValues[2]) } }; return true }
        return false
    }

    private fun requestPartyInfo() {
        val wait = lastRequest + 5000 - System.currentTimeMillis()
        if (wait > 0) { if (!requestQueued) { requestQueued = true; schedule((wait / 50).toInt() + 1) { requestQueued = false; requestPartyInfo() } }; return }
        if (runCatching { HypixelModAPI.getInstance().sendPacket(ServerboundPartyInfoPacket()) }.getOrDefault(false)) lastRequest = System.currentTimeMillis()
    }
    private fun onPartyInfo(packet: ClientboundPartyInfoPacket) {
        if (!packet.isInParty) { if (isInParty) disband(); return }; val conn = mc.connection ?: return
        val names = packet.members.mapNotNull { conn.getPlayerInfo(it)?.profile?.name }
        if (names.size == packet.members.size && members.retainAll(names)) PartyEvent.Leave(members).postAndCatch()
        names.forEach(::addMember); packet.leader.getOrNull()?.let { conn.getPlayerInfo(it)?.profile?.name }?.let { partyLeader = it }
    }
    private fun addMember(name: String) { if (!isInParty) isInParty = true; if (name !in members) members.add(name) }
    private fun removeMember(name: String) { if (name !in members) return; members.remove(name); PartyEvent.Leave(members).postAndCatch(); if (members.isEmpty()) disband() }
    private fun disband() { PartyEvent.Leave(members).postAndCatch(); members.clear(); partyLeader = null; isInParty = false }
    fun isLeader() = partyLeader == mc.player?.gameProfile?.name
}

enum class Supply(val pickUpSpot: BlockPos, val dropOffSpot: BlockPos, var isActive: Boolean = true) {
    Triangle(BlockPos(-67, 77, -122), BlockPos(-94, 78, -106)), X(BlockPos(-142, 77, -151), BlockPos(-106, 78, -112)),
    Equals(BlockPos(-65, 76, -87), BlockPos(-98, 78, -99)), Slash(BlockPos(-113, 77, -68), BlockPos(-106, 78, -99)),
    Shop(BlockPos(-81, 76, -143), BlockPos(-98, 78, -112)), xCannon(BlockPos(-143, 76, -125), BlockPos(-110, 78, -106)),
    Square(BlockPos(-143, 76, -80), BlockPos(0, 0, 0)), None(BlockPos(0, 0, 0), BlockPos(0, 0, 0));
}

object KuudraUtils {
    inline val inKuudra get() = LocationUtils.isCurrentArea(Island.Kuudra)
    val freshers = LinkedHashMap<String, Long>(); val giantZombies = ArrayList<Giant>(); val buildingPiles = ArrayList<ArmorStand>()
    var kuudraEntity: MagmaCube? = null; private set; var phase = 0; private set; var playersBuildingAmount = 0; private set; var buildDonePercentage = 0; private set; @Volatile var kuudraTier = 0; private set
    private val partyFresh = Regex("^Party > (\\[[^]]*?])? ?(\\w{1,16}): FRESH$"); private val pileProgress = Regex("PROGRESS: (\\d+)%")
    private val ballistaProgress = Regex("Building Progress (\\d+)% \\((\\d+) Players Helping\\)"); private val tierLine = Regex("Kuudra's Hollow \\(T(\\d)\\)$")

    private class Stand(val pile: Boolean, val received: Boolean, val build: Int, val helpers: Int)
    private val plainStand = Stand(false, false, -1, 0)
    private val stands = NameMemo { name ->
        val s = name.string; val build = ballistaProgress.find(s)
        when { build != null -> Stand(pileProgress.matches(s), false, build.groupValues[1].toIntOrNull() ?: 0, build.groupValues[2].toIntOrNull() ?: 0); pileProgress.matches(s) -> Stand(true, false, -1, 0); s == "✓ SUPPLIES RECEIVED ✓" -> Stand(false, true, -1, 0); else -> plainStand }
    }
    private val carriesSupply = NameMemo { it.string.endsWith("Head") }

    init {
        TickTask(10) {
            if (!inKuudra) return@TickTask; if (!Live.active) Live.start()
            for (e in mc.level?.entitiesForRendering() ?: return@TickTask) if (e is MagmaCube && e.size == 30 && e.getAttributeBaseValue(Attributes.MAX_HEALTH) == 100000.0) kuudraEntity = e
        }
        on<MessageEvent.Chat> {
            if (!inKuudra) return@on; val was = phase
            when (message) {
                "[NPC] Elle: Okay adventurers, I will go and fish up Kuudra!" -> phase = 1; "[NPC] Elle: OMG! Great work collecting my supplies!" -> phase = 2
                "[NPC] Elle: Phew! The Ballista is finally ready! It should be strong enough to tank Kuudra's blows now!" -> phase = 3
                "[NPC] Elle: POW! SURELY THAT'S IT! I don't think he has any more in him!" -> phase = 4
                "Your Fresh Tools Perk bonus doubles your building speed for the next 10 seconds!" -> freshers[mc.player?.name?.string ?: "self"] = System.currentTimeMillis()
                else -> if (message.startsWith("Party > ") && message.endsWith(": FRESH")) partyFresh.find(message)?.let { freshers[it.groupValues[2]] = System.currentTimeMillis() }
            }
            if (phase != was && Live.active) Live.readStands()
        }
        onReceive<ClientboundSetPlayerTeamPacket> {
            if (kuudraTier != 0 || !inKuudra) return@onReceive
            val line = parameters.orElse(null)?.let { (it.playerPrefix.string + it.playerSuffix.string).noControlCodes } ?: return@onReceive
            if (line.contains("Kuudra's Hollow")) tierLine.find(line)?.let { kuudraTier = it.groupValues[1].toInt() }
        }
        on<LevelEvent.Load> { Live.stop(); for (s in Supply.entries) s.isActive = true; giantZombies.clear(); buildingPiles.clear(); freshers.clear(); kuudraEntity = null; playersBuildingAmount = 0; buildDonePercentage = 0; kuudraTier = 0; phase = 0 }
    }

    private object Live {
        var active = false; private set
        init {
            on<EntityEvent.Add> { when (val e = entity) { is Giant -> update(e); is ArmorStand -> readStand(e); else -> {} } }
            on<EntityEvent.SetData> { (entity as? ArmorStand)?.let(::readStand) }
            on<EntityEvent.SetItemSlot> { if (slot == EquipmentSlot.MAINHAND) (entity as? Giant)?.let(::update) }
            on<EntityEvent.Remove> { when (val e = entity) { is Giant -> giantZombies.remove(e); is ArmorStand -> buildingPiles.remove(e); else -> {} } }
        }
        fun start() { giantZombies.clear(); buildingPiles.clear(); mc.level?.entitiesForRendering()?.forEach { when (it) { is Giant -> update(it); is ArmorStand -> readStand(it) } }; EventBus.subscribe(this); active = true }
        fun readStands() { mc.level?.entitiesForRendering()?.forEach { if (it is ArmorStand) readStand(it) } }
        fun stop() { if (active) { EventBus.unsubscribe(this); active = false } }
        private fun update(giant: Giant) { if (carriesSupply[giant, giant.mainHandItem.hoverName]) { if (giant !in giantZombies) giantZombies.add(giant) } else giantZombies.remove(giant) }
    }

    private fun readStand(stand: ArmorStand) {
        val info = stands[stand, stand.name]; if (!info.pile) buildingPiles.remove(stand) else if (stand !in buildingPiles) buildingPiles.add(stand)
        if (info === plainStand) return; if (info.build >= 0 && phase == 2) { playersBuildingAmount = info.helpers; buildDonePercentage = info.build }
        if (info.received && phase == 1) supplyAt(stand.x.toInt(), stand.z.toInt())?.isActive = false
    }
    private fun supplyAt(x: Int, z: Int): Supply? = when { x == -98 && z == -112 -> Supply.Shop; x == -98 && z == -99 -> Supply.Equals; x == -110 && z == -106 -> Supply.xCannon; x == -106 && z == -112 -> Supply.X; x == -94 && z == -106 -> Supply.Triangle; x == -106 && z == -99 -> Supply.Slash; else -> null }
}
