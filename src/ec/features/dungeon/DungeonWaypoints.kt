package adm.ec.features.dungeon

import adm.ec.events.BlockInteractEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.MapCheckmark
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

object DungeonWaypoints : Module(
    name = "Dungeon Waypoints",
    category = Category.DUNGEON,
    description = "Renders customizable room, secret, etherwarp, boss, and chat waypoints across dungeon runs.",
) {
    enum class WaypointType { NONE, NORMAL, SECRET, ETHERWARP }

    data class Waypoint(
        val x: Double,
        val y: Double,
        val z: Double,
        val color: Color,
        val filled: Boolean,
        val depth: Boolean,
        val sizeX: Double = 1.0,
        val sizeY: Double = 1.0,
        val sizeZ: Double = 1.0,
        val type: WaypointType = WaypointType.NORMAL,
        var title: String? = null,
    )

    private data class ChatWaypoint(
        val name: String,
        val x: Double,
        val y: Double,
        val z: Double,
        val color: Color,
        val createdAtMs: Long,
    )

    // Core settings (6)
    val allowEdits = +BooleanSetting("Allow Edits", false, desc = "Allows clicking blocks in rooms to place or remove waypoints.")
    val allowTextEdit = +BooleanSetting("Allow Text Edit", true, desc = "Allows attaching text titles to newly edited waypoints.")
    val titleScale = +NumberSetting("Title Scale", 1f, 0.4..3.0, 0.1, desc = "Scale multiplier for waypoint title labels.")
    val globalDepth = +BooleanSetting("Global Depth", false, desc = "Forces all waypoints to respect wall depth checks.")
    val hideInGreenRooms = +BooleanSetting("Hide In Green Rooms", true, desc = "Hides room waypoints once the room has a green checkmark.")
    val numberEtherwarps = +BooleanSetting("Number Etherwarps", true, desc = "Labels etherwarp waypoints sequentially in order.")

    // Next Waypoint Settings group (1 + 8 = 9)
    private val nextWaypointGroup = +DropdownSetting("Next Waypoint Settings", default = false, desc = "Properties applied to the next waypoint you place.")
    val waypointType = +SelectorSetting("Waypoint Type", WaypointType.NORMAL, desc = "Category for the next placed waypoint.").withDependency { nextWaypointGroup.value }
    val nextColor = +ColorSetting("Color", Color(85, 255, 255, 0.75f), allowAlpha = true, desc = "Color for the next placed waypoint.").withDependency { nextWaypointGroup.value }
    val nextFilled = +BooleanSetting("Filled", true, desc = "Renders the next placed waypoint as a filled box.").withDependency { nextWaypointGroup.value }
    val nextDepthCheck = +BooleanSetting("Depth check", false, desc = "Depth check preference for the next placed waypoint.").withDependency { nextWaypointGroup.value }
    val useBlockSize = +BooleanSetting("Use block size", true, desc = "Uses the block's full 1x1x1 bounds instead of custom sizes.").withDependency { nextWaypointGroup.value }
    val sizeX = +NumberSetting("Size X", 1f, 0.1..5.0, 0.1, desc = "Width of the next waypoint box.").withDependency { nextWaypointGroup.value && !useBlockSize.value }
    val sizeY = +NumberSetting("Size Y", 1f, 0.1..5.0, 0.1, desc = "Height of the next waypoint box.").withDependency { nextWaypointGroup.value && !useBlockSize.value }
    val sizeZ = +NumberSetting("Size Z", 1f, 0.1..5.0, 0.1, desc = "Length of the next waypoint box.").withDependency { nextWaypointGroup.value && !useBlockSize.value }

    // Edit Mode Settings group (1 + 8 = 9)
    private val editModeGroup = +DropdownSetting("Edit Mode Settings", default = false, desc = "Colors and tools used while editing room waypoints.")
    val noneColor = +ColorSetting("None Color", Colors.GRAY, allowAlpha = true, desc = "Color used for untyped waypoints.").withDependency { editModeGroup.value }
    val normalColor = +ColorSetting("Normal Color", Colors.MINECRAFT_AQUA, allowAlpha = true, desc = "Color used for normal waypoints.").withDependency { editModeGroup.value }
    val secretColor = +ColorSetting("Secret Color", Colors.MINECRAFT_GREEN, allowAlpha = true, desc = "Color used for secret waypoints.").withDependency { editModeGroup.value }
    val etherwarpColor = +ColorSetting("Etherwarp Color", Colors.MINECRAFT_LIGHT_PURPLE, allowAlpha = true, desc = "Color used for etherwarp waypoints.").withDependency { editModeGroup.value }
    val cycleWaypoint = +KeybindSetting("Cycle Waypoint", InputConstants.UNKNOWN, desc = "Cycles the active waypoint type when pressed.").onPress {
        waypointType.step(1)
        modMessage("§bWaypoint type: §f${waypointType.value.name}")
    }.withDependency { editModeGroup.value }
    val selectedWaypointPacks = +StringSetting("Selected Waypoint Packs", "default", length = 128, desc = "Comma-separated list of active waypoint pack names.").withDependency { editModeGroup.value }
    val editWaypointPack = +ActionSetting("Edit Waypoint Pack", desc = "Logs the currently active waypoint packs for quick editing.") {
        modMessage("§bActive waypoint packs: §f${selectedWaypointPacks.value.ifBlank { "default" }}")
    }.withDependency { editModeGroup.value }
    val resetCurrentRoom = +ActionSetting("Reset Current Room", desc = "Removes all waypoints stored for the current dungeon room.") {
        val room = DungeonUtils.currentRoomName
        roomWaypoints.remove(room)
        saveWaypoints()
        modMessage("§eCleared waypoints for room §f$room§e.")
    }.withDependency { editModeGroup.value }

    // Boss & Chat Waypoints settings (9)
    val bossWaypointsOutsideBoss = +BooleanSetting("Boss Waypoints Outside Boss", false, desc = "Displays boss waypoints even while outside the boss arena.")
    val bossWaypointManager = +ActionSetting("Boss Waypoint Manager", desc = "Reports the count of configured boss waypoints.") {
        modMessage("§bBoss waypoints loaded: §f${bossWaypoints.size}§b (use /ec waypoint for editor).")
    }
    val partyWaypoints = +BooleanSetting("Party Waypoints", true, desc = "Parses coordinate waypoints posted in party chat.")
    val fromAllChat = +BooleanSetting("From All Chat", false, desc = "Also parses coordinate waypoints posted in all chat.")
    val personalWaypoints = +BooleanSetting("Personal Waypoints", true, desc = "Renders your own saved room and boss waypoints.")
    val chatWaypointDuration = +NumberSetting("Chat Waypoint Duration", 20f, 5.0..120.0, 1.0, desc = "Lifetime of parsed chat waypoints in seconds.", unit = "s")
    val removeOnArrival = +BooleanSetting("Remove On Arrival", true, desc = "Automatically removes chat waypoints when you walk close to them.")
    val randomWaypointColor = +BooleanSetting("Random Waypoint Color", false, desc = "Assigns a random bright color to each chat waypoint.")
    val chatWaypointColor = +ColorSetting("Chat Waypoint Color", Colors.MINECRAFT_YELLOW, allowAlpha = true, desc = "Default color for parsed chat waypoints.").withDependency { !randomWaypointColor.value }

    private val roomWaypoints = ConcurrentHashMap<String, CopyOnWriteArrayList<Waypoint>>()
    private val bossWaypoints = CopyOnWriteArrayList<Waypoint>()
    private val chatWaypoints = CopyOnWriteArrayList<ChatWaypoint>()

    private val COORD_RE = Regex("""x:\s*(-?\d+(?:\.\d+)?),?\s*y:\s*(-?\d+(?:\.\d+)?),?\s*z:\s*(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    init {
        on<LevelEvent.Load> {
            chatWaypoints.clear()
        }
        on<LevelEvent.Unload> {
            chatWaypoints.clear()
        }

        on<BlockInteractEvent> {
            if (!allowEdits.value || !DungeonUtils.inDungeons) return@on
            if (hand != net.minecraft.world.InteractionHand.MAIN_HAND) return@on
            val room = DungeonUtils.currentRoom ?: return@on
            val roomName = room.name
            val rel = room.getRelativeCoords(pos)
            val list = roomWaypoints.computeIfAbsent(roomName) { CopyOnWriteArrayList() }
            val px = rel.x.toDouble()
            val py = rel.y.toDouble()
            val pz = rel.z.toDouble()
            val existing = list.firstOrNull { it.x == px && it.y == py && it.z == pz }
            if (existing != null) {
                list.remove(existing)
                saveWaypoints()
                modMessage("§cRemoved waypoint in §f$roomName")
            } else {
                val col = when (waypointType.value) {
                    WaypointType.NONE -> noneColor.value
                    WaypointType.NORMAL -> normalColor.value
                    WaypointType.SECRET -> secretColor.value
                    WaypointType.ETHERWARP -> etherwarpColor.value
                }
                val sx = if (useBlockSize.value) 1.0 else sizeX.value.toDouble()
                val sy = if (useBlockSize.value) 1.0 else sizeY.value.toDouble()
                val sz = if (useBlockSize.value) 1.0 else sizeZ.value.toDouble()
                val wp = Waypoint(px, py, pz, col, nextFilled.value, nextDepthCheck.value, sx, sy, sz, waypointType.value)
                list.add(wp)
                saveWaypoints()
                modMessage("§aAdded ${waypointType.value.name} waypoint in §f$roomName")
            }
        }

        on<MessageEvent> {
            val clean = text.noControlCodes.trim()
            val isParty = clean.startsWith("Party >", ignoreCase = true)
            if (isParty && !partyWaypoints.value) return@on
            if (!isParty && !fromAllChat.value) return@on
            val match = COORD_RE.find(clean) ?: return@on
            val x = match.groupValues[1].toDoubleOrNull() ?: return@on
            val y = match.groupValues[2].toDoubleOrNull() ?: return@on
            val z = match.groupValues[3].toDoubleOrNull() ?: return@on
            val label = clean.substringAfter(":", "Waypoint").substringBefore(match.value).trim().take(24).ifEmpty { "Waypoint" }
            val color = if (randomWaypointColor.value) {
                Color(Random.nextInt(80, 256), Random.nextInt(80, 256), Random.nextInt(80, 256), 0.9f)
            } else {
                chatWaypointColor.value
            }
            chatWaypoints.add(ChatWaypoint(label, x, y, z, color, System.currentTimeMillis()))
        }

        on<TickEvent.End> {
            if (chatWaypoints.isEmpty()) return@on
            val now = System.currentTimeMillis()
            val ttlMs = (chatWaypointDuration.value * 1000f).toLong().coerceAtLeast(1000L)
            val player = mc.player
            chatWaypoints.removeAll { cw ->
                if (now - cw.createdAtMs >= ttlMs) return@removeAll true
                if (removeOnArrival.value && player != null) {
                    val dx = player.x - cw.x
                    val dy = player.y - cw.y
                    val dz = player.z - cw.z
                    if (dx * dx + dy * dy + dz * dz <= 9.0) return@removeAll true
                }
                false
            }
        }

        on<RenderExtractEvent> {
            if (!DungeonUtils.inDungeons && chatWaypoints.isEmpty() && !bossWaypointsOutsideBoss.value) return@on
            val tScale = titleScale.value
            val forceDepth = globalDepth.value

            if (personalWaypoints.value && DungeonUtils.inDungeons && !DungeonUtils.inBoss) {
                val room = DungeonUtils.currentRoom
                if (room != null && !(hideInGreenRooms.value && room.checkmark == MapCheckmark.GREEN)) {
                    val list = roomWaypoints[room.name]
                    if (list != null) {
                        var ewIndex = 0
                        for (wp in list) {
                            val real = room.getRealCoords(Vec3(wp.x, wp.y, wp.z))
                            val box = AABB(real.x, real.y, real.z, real.x + wp.sizeX, real.y + wp.sizeY, real.z + wp.sizeZ)
                            val style = if (wp.filled) BoxStyle.FILLED_OUTLINE else BoxStyle.OUTLINE
                            renderBoundingBox(box, wp.color, style, lineWidth = 2f, depth = forceDepth || wp.depth)
                            val label = when {
                                wp.type == WaypointType.ETHERWARP && numberEtherwarps.value -> "§d#${++ewIndex}"
                                else -> wp.title
                            }
                            if (!label.isNullOrEmpty()) {
                                drawText(label, Vec3(real.x + wp.sizeX / 2.0, real.y + wp.sizeY + 0.3, real.z + wp.sizeZ / 2.0), tScale, depth = forceDepth || wp.depth)
                            }
                        }
                    }
                }
            }

            if (personalWaypoints.value && (DungeonUtils.inBoss || bossWaypointsOutsideBoss.value)) {
                for (wp in bossWaypoints) {
                    val box = AABB(wp.x, wp.y, wp.z, wp.x + wp.sizeX, wp.y + wp.sizeY, wp.z + wp.sizeZ)
                    val style = if (wp.filled) BoxStyle.FILLED_OUTLINE else BoxStyle.OUTLINE
                    renderBoundingBox(box, wp.color, style, lineWidth = 2f, depth = forceDepth || wp.depth)
                    wp.title?.let { label ->
                        drawText(label, Vec3(wp.x + wp.sizeX / 2.0, wp.y + wp.sizeY + 0.3, wp.z + wp.sizeZ / 2.0), tScale, depth = forceDepth || wp.depth)
                    }
                }
            }

            for (cw in chatWaypoints) {
                val box = AABB(cw.x - 0.5, cw.y, cw.z - 0.5, cw.x + 0.5, cw.y + 1.0, cw.z + 0.5)
                renderBoundingBox(box, cw.color, BoxStyle.FILLED_OUTLINE, lineWidth = 2f, depth = false)
                drawText(cw.name, Vec3(cw.x, cw.y + 1.5, cw.z), tScale, depth = false)
            }
        }
    }

    fun addRoomWaypoint(roomName: String, waypoint: Waypoint) {
        roomWaypoints.computeIfAbsent(roomName) { CopyOnWriteArrayList() }.add(waypoint)
        saveWaypoints()
    }

    fun addBossWaypoint(waypoint: Waypoint) {
        bossWaypoints.add(waypoint)
        saveWaypoints()
    }

    fun waypointsForRoom(roomName: String): List<Waypoint> = roomWaypoints[roomName] ?: emptyList()

    fun clearRoom(roomName: String) {
        roomWaypoints.remove(roomName)
        saveWaypoints()
    }

    private fun waypointsFile(): java.nio.file.Path =
        adm.kit.Settings.configDir.resolve("engineerclient").resolve("dungeon-waypoints.json")

    internal fun toJson(): String {
        val root = com.google.gson.JsonObject()
        val roomsObj = com.google.gson.JsonObject()
        for ((name, list) in roomWaypoints) {
            val arr = com.google.gson.JsonArray()
            for (wp in list) arr.add(encodeWaypoint(wp))
            roomsObj.add(name, arr)
        }
        root.add("rooms", roomsObj)
        val bossArr = com.google.gson.JsonArray()
        for (wp in bossWaypoints) bossArr.add(encodeWaypoint(wp))
        root.add("boss", bossArr)
        return com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(root)
    }

    internal fun fromJson(raw: String) {
        if (raw.isBlank()) return
        val root = runCatching { com.google.gson.JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return
        roomWaypoints.clear()
        bossWaypoints.clear()
        root.getAsJsonObject("rooms")?.entrySet()?.forEach { (name, elem) ->
            if (!elem.isJsonArray) return@forEach
            val list = CopyOnWriteArrayList<Waypoint>()
            for (item in elem.asJsonArray) {
                decodeWaypoint(item)?.let { list.add(it) }
            }
            if (list.isNotEmpty()) roomWaypoints[name] = list
        }
        root.getAsJsonArray("boss")?.forEach { item ->
            decodeWaypoint(item)?.let { bossWaypoints.add(it) }
        }
    }

    private fun encodeWaypoint(wp: Waypoint): com.google.gson.JsonObject = com.google.gson.JsonObject().apply {
        addProperty("x", wp.x)
        addProperty("y", wp.y)
        addProperty("z", wp.z)
        addProperty("color", wp.color.rgba)
        addProperty("filled", wp.filled)
        addProperty("depth", wp.depth)
        addProperty("sizeX", wp.sizeX)
        addProperty("sizeY", wp.sizeY)
        addProperty("sizeZ", wp.sizeZ)
        addProperty("type", wp.type.name)
        wp.title?.let { addProperty("title", it) }
    }

    private fun decodeWaypoint(elem: com.google.gson.JsonElement): Waypoint? {
        if (!elem.isJsonObject) return null
        val o = elem.asJsonObject
        val x = o.get("x")?.asDouble ?: return null
        val y = o.get("y")?.asDouble ?: return null
        val z = o.get("z")?.asDouble ?: return null
        val color = Color(o.get("color")?.asInt ?: Colors.MINECRAFT_AQUA.rgba)
        val filled = o.get("filled")?.asBoolean ?: true
        val depth = o.get("depth")?.asBoolean ?: false
        val sizeX = o.get("sizeX")?.asDouble ?: 1.0
        val sizeY = o.get("sizeY")?.asDouble ?: 1.0
        val sizeZ = o.get("sizeZ")?.asDouble ?: 1.0
        val type = runCatching { WaypointType.valueOf(o.get("type")?.asString ?: "NORMAL") }.getOrDefault(WaypointType.NORMAL)
        val title = o.get("title")?.takeIf { !it.isJsonNull }?.asString
        return Waypoint(x, y, z, color, filled, depth, sizeX, sizeY, sizeZ, type, title)
    }

    fun saveWaypoints() {
        runCatching {
            val file = waypointsFile()
            java.nio.file.Files.createDirectories(file.parent)
            java.nio.file.Files.writeString(file, toJson())
        }.onFailure { adm.ec.AdmMod.logger.warn("Failed to save dungeon waypoints", it) }
    }

    fun loadWaypoints() {
        runCatching {
            val file = waypointsFile()
            if (java.nio.file.Files.isRegularFile(file)) {
                fromJson(java.nio.file.Files.readString(file))
            }
        }.onFailure { adm.ec.AdmMod.logger.warn("Failed to load dungeon waypoints", it) }
    }
}
