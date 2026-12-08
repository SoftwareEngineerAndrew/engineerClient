package com.adm.features.impl.dungeon.dungeonwaypoints

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.config.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.render.*
import com.adm.utils.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.dungeon.BossWaypoints
import com.engineerclient.hud.EngineerHudCache
import com.github.stivais.commodore.parsers.CommandParsable
import com.mojang.blaze3d.platform.InputConstants
import kotlinx.coroutines.*
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.phys.AABB
import java.util.concurrent.atomic.AtomicInteger

internal typealias PackRooms = MutableMap<String, MutableList<DungeonWaypoints.DungeonWaypoint>>

object DungeonWaypoints : Module("Waypoints", description = "Room, boss and party waypoints.") {
    var allowEdits by BooleanSetting("Allow Edits", false, desc = "Allows you to edit waypoints.")
    val allowTextEdit by BooleanSetting("Allow Text Edit", false, desc = "Allows you to set the text of a waypoint while sneaking.").withDependency { allowEdits }
    val titleScale by NumberSetting("Title Scale", 1f, 0.1..4.0, increment = 0.1f, desc = "The scale of the titles of waypoints.")
    val disableDepth by BooleanSetting("Global Depth", false, desc = "Disables depth testing for all waypoints.")
    val hideWhenDone by BooleanSetting("Hide In Green Rooms", false, desc = "Hides a room's waypoints once its checkmark is green.")
    val numberEtherwarps by BooleanSetting("Number Etherwarps", false, desc = "Labels etherwarp waypoints with their order in the room.")

    private val editorHud by HUD("Editor HUD", "Shows information about the waypoint you're placing or looking at.", false) { EditorHud.draw(this, it) }.withStateHash { EngineerHudCache.tickWhile(allowEdits && DungeonUtils.currentRoom != null) }
    private val settingsDropDown by DropdownSetting("Next Waypoint Settings", desc = "Shows settings for the next waypoint you place.")
    var waypointType by SelectorSetting("Waypoint Type", WaypointType.NONE, desc = "The type of waypoint you want to place.").withDependency { settingsDropDown }
    var color by ColorSetting("Color", Colors.MINECRAFT_GREEN, true, desc = "The color of the next waypoint you place.").withDependency { settingsDropDown }
    var filled by BooleanSetting("Filled", false, desc = "If the next waypoint you place should be 'filled'.").withDependency { settingsDropDown }
    var depthCheck by BooleanSetting("Depth check", false, desc = "Whether the next waypoint you place should have a depth check.").withDependency { settingsDropDown }
    var useBlockSize by BooleanSetting("Use block size", true, desc = "Use the size of the block you click for waypoint size.").withDependency { settingsDropDown }
    var sizeX by NumberSetting("Size X", 1.0, .1..5.0, 0.01, desc = "The X size of the next waypoint you place.").withDependency { !useBlockSize && settingsDropDown }
    var sizeY by NumberSetting("Size Y", 1.0, .1..5.0, 0.01, desc = "The Y size of the next waypoint you place.").withDependency { !useBlockSize && settingsDropDown }
    var sizeZ by NumberSetting("Size Z", 1.0, .1..5.0, 0.01, desc = "The Z size of the next waypoint you place.").withDependency { !useBlockSize && settingsDropDown }

    private val editModeSettings by DropdownSetting("Edit Mode Settings", desc = "Shows color settings for the cyclable edit-mode presets.")
    private var presetNone by ColorSetting("None Color", Colors.MINECRAFT_GREEN, true, "Color for \"None\" Waypoints").withDependency { editModeSettings }
    private var presetNormal by ColorSetting("Normal Color", Colors.MINECRAFT_RED, true, "Color for Normal Waypoints").withDependency { editModeSettings }
    private var presetSecret by ColorSetting("Secret Color", Colors.MINECRAFT_BLUE, true, "Color for cyclable preset 3.").withDependency { editModeSettings }
    private var presetEtherwarp by ColorSetting("Etherwarp Color", Colors.MINECRAFT_GOLD, true, "Color for cyclable preset 4.").withDependency { editModeSettings }
    private var cycleWaypointType by KeybindSetting("Cycle Waypoint", InputConstants.UNKNOWN, "Keybind to cycle the waypoint type.").withDependency { editModeSettings }.onPress { if (allowEdits) cycleType() }

    var selectedPackIds by ListSetting("Selected Waypoint Packs", mutableListOf<String>())
    var editPackId by StringSetting("Edit Waypoint Pack", "", length = 256, desc = "", placeholder = "").hide()
    private val resetButton by ActionSetting("Reset Current Room", desc = "Resets the waypoints for the current room.") {
        val room = DungeonUtils.currentRoom ?: return@ActionSetting modMessage("§cRoom not found!")
        val own = WaypointStore.editable(room)?.takeIf { it.isNotEmpty() } ?: return@ActionSetting modMessage("§cCurrent room does not have any editable waypoints!")
        own.clear(); WaypointStore.roomEdited(room); modMessage("§aSuccessfully reset current room!")
    }

    val partyWaypoints by BooleanSetting("Party Waypoints", true, desc = "Adds waypoints from coordinates party members send.")
    val allChatWaypoints by BooleanSetting("From All Chat", false, desc = "Also from coordinates sent in all and co-op chat.").withDependency { partyWaypoints }
    val personalWaypoints by BooleanSetting("Personal Waypoints", false, desc = "Also from coordinates you send.").withDependency { partyWaypoints }
    val chatWaypointSeconds by NumberSetting("Chat Waypoint Duration", 60, 5..600, 5, desc = "How long a chat waypoint stays.", unit = "s").withDependency { partyWaypoints }
    val removeOnArrival by BooleanSetting("Remove On Arrival", true, desc = "A chat waypoint goes once you are within 5 blocks.").withDependency { partyWaypoints }
    val randomChatColor by BooleanSetting("Random Waypoint Color", true, desc = "Each chat waypoint gets its own color.").withDependency { partyWaypoints }
    val chatWaypointColor by ColorSetting("Chat Waypoint Color", Colors.MINECRAFT_GOLD, true, desc = "Color of chat waypoints.").withDependency { partyWaypoints && !randomChatColor }

    init {
        BossWaypoints; TemporaryWaypoints
        onReceive<ClientboundPlayerPositionPacket> { SecretWaypoints.onTeleport(this) }
        on<SecretPickupEvent.Interact> { SecretWaypoints.onPickup(blockPos, 0) }
        on<SecretPickupEvent.Item> { SecretWaypoints.onPickup(entity.blockPosition(), 3) }
        on<SecretPickupEvent.Bat> { SecretWaypoints.onPickup(BlockPos.containing(packet.x, packet.y, packet.z), 5) }
        on<LevelEvent.Load> { if (!WaypointStore.loaded) WaypointStore.reloadIfChanged(); WaypointStore.clearClicks(); SecretWaypoints.forgetEtherwarp() }
        on<LocationChangeEvent> { if (DungeonUtils.inDungeons) WaypointStore.reloadIfChanged() }
        on<RenderExtractEvent>(EventPriority.HIGHEST) { WaypointView.render(this) }
        on<InputEvent> { WaypointEditor.onInput(this) }
    }

    private fun cycleType() {
        val next = WaypointType.entries[(waypointType.ordinal + 1) % WaypointType.entries.size]; waypointType = next
        color = when (next) { WaypointType.NONE -> presetNone; WaypointType.NORMAL -> presetNormal; WaypointType.SECRET -> presetSecret; WaypointType.ETHERWARP -> presetEtherwarp }.copy()
        modMessage("§aWaypoint type changed to §c${next.label}§a.")
    }
    @CommandParsable enum class WaypointType { NONE, NORMAL, SECRET, ETHERWARP }
    data class DungeonWaypoint(val blockPos: BlockPos, val color: Color, val filled: Boolean, val depth: Boolean, val aabb: AABB, val title: String? = null, var type: WaypointType? = null, @Transient var isClicked: Boolean = false) { inline val isSecret get() = type == WaypointType.SECRET }
    override fun onEnable() { super.onEnable(); EventBus.subscribe(BossWaypoints); EventBus.subscribe(TemporaryWaypoints) }
    override fun onDisable() { super.onDisable(); EventBus.unsubscribe(BossWaypoints); EventBus.unsubscribe(TemporaryWaypoints) }
    override fun onKeybind() { allowEdits = !allowEdits; modMessage("Waypoint editing ${if (allowEdits) "§aenabled" else "§cdisabled"}§r!") }
}
internal object WaypointStore {
    @Volatile private var packs: MutableMap<String, PackRooms> = LinkedHashMap(); @Volatile private var merged: HashMap<String, ArrayList<DungeonWaypoints.DungeonWaypoint>> = HashMap()
    private val version = AtomicInteger(); @Volatile private var loadedStamp: List<Long>? = null
    val revision get() = version.get(); val loaded get() = loadedStamp != null; fun changed() { version.incrementAndGet() }
    fun roomWaypoints(room: DungeonRoom): MutableList<DungeonWaypoints.DungeonWaypoint>? = merged[room.data?.name ?: return null]
    fun editable(room: DungeonRoom) = room.data?.name?.let { packs.getOrPut(DungeonWaypoints.editPackId) { LinkedHashMap() }.getOrPut(it) { ArrayList() } }
    fun waypointCount(packId: String) = packs[packId]?.values?.sumOf { it.size } ?: -1
    fun roomEdited(room: DungeonRoom) {
        val name = room.data?.name ?: return; val list = ArrayList<DungeonWaypoints.DungeonWaypoint>()
        for (id in DungeonWaypoints.selectedPackIds) packs[id]?.get(name)?.let(list::addAll); for (w in list) w.isClicked = false
        if (list.isEmpty()) merged.remove(name) else merged[name] = list; changed(); WaypointPackFileUtils.saveLater(DungeonWaypoints.editPackId, editPackCopy())
    }
    fun editPackCopy(): PackRooms = LinkedHashMap<String, MutableList<DungeonWaypoints.DungeonWaypoint>>().also { c -> packs[DungeonWaypoints.editPackId]?.forEach { (r, l) -> c[r] = ArrayList(l) } }
    fun clearClicks() { for (list in merged.values) for (w in list) w.isClicked = false; changed() }
    fun reloadIfChanged() { AdmMod.scope.launch { if (withContext(WaypointPackFileUtils.io) { WaypointPackFileUtils.stamp(DungeonWaypoints.selectedPackIds) } != loadedStamp) load() } }
    suspend fun load() {
        val selected = settle(); val (loaded, stamp) = withContext(WaypointPackFileUtils.io) { LinkedHashMap<String, PackRooms>().also { for (id in selected) it[id] = WaypointPackFileUtils.read(id) } to WaypointPackFileUtils.stamp(selected) }
        loadedStamp = stamp; val rooms = HashMap<String, ArrayList<DungeonWaypoints.DungeonWaypoint>>()
        for (id in selected) loaded[id]?.forEach { (r, l) -> if (l.isNotEmpty()) rooms.getOrPut(r) { ArrayList() }.addAll(l) }; packs = loaded; merged = rooms; changed()
    }
    suspend fun createPack(name: String) = WaypointPackFileUtils.create(name).also { if (it) { settle(DungeonWaypoints.selectedPackIds + name, name); load() } }
    suspend fun importPack(name: String, wp: PackRooms) = WaypointPackFileUtils.create(name).also { if (it) { withContext(WaypointPackFileUtils.io) { WaypointPackFileUtils.write(name, wp) }; settle(DungeonWaypoints.selectedPackIds + name, name); load() } }
    suspend fun deletePack(name: String): Boolean {
        if (withContext(WaypointPackFileUtils.io) { WaypointPackFileUtils.packNames().size } <= 1) { modMessage("§cCannot delete the only pack!"); return false }
        if (!WaypointPackFileUtils.delete(name)) return false; settle(DungeonWaypoints.selectedPackIds.filter { it != name }, DungeonWaypoints.editPackId.takeIf { it != name } ?: ""); load(); return true
    }
    suspend fun renamePack(from: String, to: String): Boolean {
        if (!WaypointPackFileUtils.rename(from, to)) return false; val edit = DungeonWaypoints.editPackId; settle(DungeonWaypoints.selectedPackIds.map { if (it == from) to else it }, if (edit == from) to else edit); load(); return true
    }
    suspend fun selectPacks(selected: List<String>, edit: String) { settle(selected, edit, persist = true); load() }
    private suspend fun settle(selected: List<String> = DungeonWaypoints.selectedPackIds, edit: String = DungeonWaypoints.editPackId, persist: Boolean = false): List<String> {
        val available = withContext(WaypointPackFileUtils.io) { WaypointPackFileUtils.packNames() }; val res = settlePackSelection(selected.ifEmpty { DungeonWaypoints.selectedPackIds }, edit.ifBlank { DungeonWaypoints.editPackId }, available)
        val ch = res.selected != DungeonWaypoints.selectedPackIds || res.edit != DungeonWaypoints.editPackId; if (ch) { DungeonWaypoints.selectedPackIds = res.selected.toMutableList(); DungeonWaypoints.editPackId = res.edit }
        if (ch || persist) ModuleManager.saveConfigurations(); return res.selected
    }
}
object SecretWaypoints {
    @Volatile private var etherTarget: BlockPos? = null; @Volatile private var etherTime = 0L
    internal fun aimEtherwarp() {
        if (!DungeonUtils.inClear) return; val p = mc.player ?: return; val data = p.mainHandItem.isEtherwarpItem() ?: return
        val res = Etherwarp.getEtherPos(p.position(), Etherwarp.getEtherwarpDistance(data)); val pos = res.pos?.takeIf { res.succeeded } ?: return; etherTime = System.currentTimeMillis(); etherTarget = pos
    }
    internal fun forgetEtherwarp() { etherTarget = null; etherTime = 0L }
    internal fun onTeleport(packet: ClientboundPlayerPositionPacket) {
        val t = etherTarget ?: return; if (System.currentTimeMillis() - etherTime > 1000) return
        val to = packet.change.position; val dx = to.x - t.x; val dy = to.y - t.y; val dz = to.z - t.z
        if (dx * dx + dy * dy + dz * dz <= 9.0) mc.execute {
            if (!DungeonUtils.inClear) return@execute; val r = DungeonUtils.currentRoom ?: return@execute
            val hit = WaypointStore.roomWaypoints(r)?.firstOrNull { it.type == DungeonWaypoints.WaypointType.ETHERWARP && it.blockPos == r.getRelativeCoords(t) } ?: return@execute
            hit.isClicked = true; if (etherTarget == t) forgetEtherwarp(); WaypointStore.changed()
        }
    }
    internal fun onPickup(pos: BlockPos, reach: Int) {
        mc.execute {
            if (!DungeonUtils.inClear) return@execute; val r = DungeonUtils.currentRoom ?: return@execute; val list = WaypointStore.roomWaypoints(r) ?: return@execute
            val rel = r.getRelativeCoords(pos); var hit: DungeonWaypoints.DungeonWaypoint? = null
            if (reach == 0) hit = list.firstOrNull { it.isSecret && !it.isClicked && it.blockPos == rel }
            else { var best = Double.MAX_VALUE; for (w in list) if (w.isSecret && !w.isClicked) { val d = w.blockPos.distSqr(rel); if (d <= reach && d < best) { best = d; hit = w } } }
            hit?.let { it.isClicked = true; WaypointStore.changed(); devMessage("clicked ${it.blockPos}") }
        }
    }
    fun resetSecrets() { WaypointStore.clearClicks() }
}
