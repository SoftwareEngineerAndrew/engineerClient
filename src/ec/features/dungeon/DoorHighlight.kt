package adm.ec.features.dungeon

import adm.ec.events.BlockUpdateEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.map.DungeonMapItemTracker
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.skyblock.DoorType
import adm.ec.skyblock.DungeonDoor
import adm.ec.skyblock.DungeonScan
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.RoomType
import adm.ec.utils.Color
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import adm.ec.utils.sendCommand
import adm.ec.utils.setTitle
import adm.line.Catalogue
import adm.line.Dungeon
import adm.line.Run
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3f

object DoorHighlight : Module(
    name = "Door Highlight",
    category = Category.DUNGEON,
    description = "Highlights wither, blood, and normal dungeon doors with tracers and key alerts.",
    toggled = true,
) {
    enum class DoorStyle(private val label: String) {
        GLASS("Glass"), FILLED_OUTLINE("Solid & Outline"), OUTLINE("Outline");
        override fun toString() = label
    }

    private val announceKeySpawn = +BooleanSetting("Announce Key Spawn", true, desc = "Announces in party chat when a Wither or Blood Key spawns.")
    private val doorStyle = +SelectorSetting("Door Style", DoorStyle.GLASS, desc = "How highlighted doors are drawn. Glass renders sleek translucent tinted glass panes.")
    internal val doorThroughWalls = +BooleanSetting("Doors Through Walls", true, desc = "Shows highlighted doors through walls.")
    private val doorHighlightColor = +ColorSetting("Door Highlight Color", Color(255, 255, 255, 0.8f), allowAlpha = true, desc = "Fallback color for highlighted doors.")
    private val openableDoorColor = +ColorSetting("Openable Door Color", Color(85, 255, 85, 0.85f), allowAlpha = true, desc = "Color for a Wither or Blood door when you hold its key.")
    private val witherColor = +ColorSetting("Wither Color", Color(40, 40, 40, 0.85f), allowAlpha = true, desc = "Color for locked Wither doors.")
    private val bloodColor = +ColorSetting("Blood Color", Color(255, 64, 64, 0.85f), allowAlpha = true, desc = "Color for locked Blood doors.")
    private val highlightFairyPath = +BooleanSetting("Highlight Fairy Path", true, desc = "Highlights the doorway leading into Fairy room while you are in the room before it, and hides Fairy's exit door until you enter Fairy.")
    private val fairyDoorColor = +ColorSetting("Fairy Door Color", Color(242, 127, 165, 0.85f), allowAlpha = true, desc = "Color for the doorway leading into Fairy room.").withDependency { highlightFairyPath.value }
    private val predictedDoors = +BooleanSetting("Predicted Doors", false, desc = "Includes doors inferred from the dungeon room grid.")
    private val onlyCurrentRoom = +BooleanSetting("Only Current Room", true, desc = "Only highlights doors directly connected to the room you are currently standing in.")
    private val highlightCurrentRoomDoors = +BooleanSetting("Current Room Doors", true, desc = "Always highlights every door connected to the room you are standing in.")
    private val highlightNormalDoors = +BooleanSetting("Highlight Normal Doors", false, desc = "Highlights normal doorways between rooms.")
    private val hideDoneDoors = +BooleanSetting("Hide Done Doors", true, desc = "Hides Wither and Blood doors that have already been opened.")
    private val normalDoorColor = +ColorSetting("Normal Door Color", Color(170, 170, 170, 0.55f), allowAlpha = true, desc = "Color for normal doorways.").withDependency { highlightNormalDoors.value || highlightCurrentRoomDoors.value }
    private val normalDoorLabels = +BooleanSetting("Normal Door Labels", false, desc = "Renders labels above normal doorways.").withDependency { highlightNormalDoors.value || highlightCurrentRoomDoors.value }
    private val doorTracer = +BooleanSetting("Door Tracer", true, desc = "Draws a tracer line toward the nearest locked door when holding a key.")
    private val alwaysShowTracer = +BooleanSetting("Always Show Tracer", false, desc = "Draws door tracers even when not holding a key.").withDependency { doorTracer.value }
    private val keyTracer = +BooleanSetting("Key Tracer", true, desc = "Draws a tracer line to dropped Wither and Blood keys.")
    private val keyPickupTitle = +BooleanSetting("Key Pickup Title", true, desc = "Shows a title when a Wither or Blood key is picked up.")

    private data class TrackedDoor(
        val x: Double,
        val y: Double,
        val z: Double,
        val type: DoorType,
        val opened: Boolean,
        val predicted: Boolean,
        val inCurrentRoom: Boolean = false,
        val leadsToFairy: Boolean = false,
    )

    internal fun isFairyExitWhileOutsideFairy(
        roomA: adm.ec.skyblock.DungeonRoom?,
        roomB: adm.ec.skyblock.DungeonRoom?,
        currentRoom: adm.ec.skyblock.DungeonRoom?,
    ): Boolean {
        if (currentRoom?.type == RoomType.FAIRY) return false
        val aFairy = roomA?.type == RoomType.FAIRY
        val bFairy = roomB?.type == RoomType.FAIRY
        if (aFairy == bFairy) return false
        val other = if (aFairy) roomB else roomA
        return currentRoom == null || other !== currentRoom
    }

    internal fun isFairyEntryFromCurrent(
        roomA: adm.ec.skyblock.DungeonRoom?,
        roomB: adm.ec.skyblock.DungeonRoom?,
        currentRoom: adm.ec.skyblock.DungeonRoom?,
    ): Boolean {
        if (currentRoom == null || currentRoom.type == RoomType.FAIRY) return false
        return (roomA === currentRoom && roomB?.type == RoomType.FAIRY) ||
            (roomB === currentRoom && roomA?.type == RoomType.FAIRY)
    }

    private var trackedKeyEntity: Entity? = null
    private var trackedKeyKind: String = ""
    private val announcedKeyKeys = HashSet<String>()
    private val openedDoorKeys = HashSet<Long>()
    private var scanTick = 0
    private val redTerracotta by lazy { Blocks.DYED_TERRACOTTA.red() }

    private fun doorKey(x: Int, z: Int): Long = (x.toLong() shl 32) xor (z.toLong() and 0xFFFFFFFFL)

    internal fun renderDoorFillAlpha(baseAlpha: Float, style: DoorStyle = doorStyle.value): Float = when (style) {
        DoorStyle.GLASS -> (baseAlpha * 0.25f).coerceIn(0.16f, 0.24f)
        DoorStyle.FILLED_OUTLINE -> (baseAlpha * 0.4f).coerceIn(0f, 1f)
        DoorStyle.OUTLINE -> 0f
    }

    internal fun shouldRenderDoorBox(
        inCurrentRoom: Boolean,
        opened: Boolean,
        predicted: Boolean,
        type: DoorType,
        runOpen: Boolean,
        onlyCurrent: Boolean = onlyCurrentRoom.value,
        forceCurrentEnabled: Boolean = highlightCurrentRoomDoors.value,
        hideDone: Boolean = hideDoneDoors.value,
        allowPredicted: Boolean = predictedDoors.value,
        allowNormal: Boolean = highlightNormalDoors.value,
    ): Boolean {
        if (onlyCurrent && !inCurrentRoom) return false
        val forceCurrent = forceCurrentEnabled && inCurrentRoom
        if (!runOpen && !forceCurrent) return false
        if (!forceCurrent) {
            if (hideDone && opened && (type == DoorType.WITHER || type == DoorType.BLOOD)) return false
            if (!allowPredicted && predicted) return false
            if (type == DoorType.NORMAL && !allowNormal) return false
            if (type == DoorType.ENTRANCE || type == DoorType.UNKNOWN) return false
        }
        return true
    }

    init {
        on<LevelEvent.Load> {
            trackedKeyEntity = null
            trackedKeyKind = ""
            announcedKeyKeys.clear()
            openedDoorKeys.clear()
        }
        on<LevelEvent.Unload> {
            trackedKeyEntity = null
            trackedKeyKind = ""
            announcedKeyKeys.clear()
            openedDoorKeys.clear()
        }

        on<BlockUpdateEvent> {
            if (!DungeonUtils.inDungeons || pos.y !in 69..72) return@on
            val wasLocked = old.block === Blocks.COAL_BLOCK || old.block === redTerracotta
            val nowOpen = updated.isAir || updated.block === Blocks.BARRIER
            if (!wasLocked || !nowOpen) return@on
            for (d in DungeonScan.doors) {
                if (kotlin.math.abs(pos.x - d.x) <= 1 && kotlin.math.abs(pos.z - d.z) <= 1) {
                    d.opened = true
                    openedDoorKeys.add(doorKey(d.x, d.z))
                }
            }
        }

        on<MessageEvent> {
            if (!DungeonUtils.inDungeons) return@on
            val clean = text.noControlCodes.trim()
            if (clean.contains("BLOOD DOOR has been opened!", ignoreCase = true)) {
                for (d in DungeonScan.doors) {
                    if (d.type == DoorType.BLOOD) {
                        d.opened = true
                        openedDoorKeys.add(doorKey(d.x, d.z))
                    }
                }
            }
            if (keyPickupTitle.value) {
                when {
                    clean.contains("Wither Key!", ignoreCase = true) || clean.equals("A Wither Key was picked up!", ignoreCase = true) ->
                        setTitle("§8Wither Key", "§7Picked up!", fadeIn = 2, stay = 25, fadeOut = 6)
                    clean.contains("Blood Key!", ignoreCase = true) || clean.equals("A Blood Key was picked up!", ignoreCase = true) ->
                        setTitle("§cBlood Key", "§7Picked up!", fadeIn = 2, stay = 25, fadeOut = 6)
                }
            }
        }

        on<TickEvent.End> {
            if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) {
                trackedKeyEntity = null
                return@on
            }
            scanForKeys()
            if (++scanTick < 4) return@on
            scanTick = 0
            refreshOpenedDoorsFromWorld()
        }

        on<RenderExtractEvent> {
            if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return@on
            val runOpen = Run.reached("open")
            if (!runOpen && !highlightCurrentRoomDoors.value) return@on
            val cam = context.cam
            val forward = Vector3f(0f, 0f, -1f).rotate(context.state.cameraRenderState.orientation)
            val origin = Vec3(cam.x + forward.x * 0.5, cam.y + forward.y * 0.5, cam.z + forward.z * 0.5)

            val doors = collectDoors()
            val hasWitherKey = Run.witherKeys > 0
            val hasBloodKey = Run.bloodKey

            var tracerTarget: TrackedDoor? = null
            var tracerDistSq = Double.MAX_VALUE

            for (d in doors) {
                val openable = !d.opened && ((d.type == DoorType.WITHER && hasWitherKey) || (d.type == DoorType.BLOOD && hasBloodKey))
                val isFairyEntry = d.leadsToFairy && highlightFairyPath.value
                if (doorTracer.value && !d.opened && (alwaysShowTracer.value || openable) && (d.type == DoorType.WITHER || d.type == DoorType.BLOOD || isFairyEntry)) {
                    val distSq = cam.distanceToSqr(d.x + 0.5, d.y + 2.0, d.z + 0.5)
                    if (distSq < tracerDistSq) {
                        tracerDistSq = distSq
                        tracerTarget = d
                    }
                }
                if (!isFairyEntry && !shouldRenderDoorBox(d.inCurrentRoom, d.opened, d.predicted, d.type, runOpen)) continue

                val color = when {
                    openable -> openableDoorColor.value
                    isFairyEntry -> fairyDoorColor.value
                    !d.opened && d.type == DoorType.WITHER -> witherColor.value
                    !d.opened && d.type == DoorType.BLOOD -> bloodColor.value
                    d.opened && (d.type == DoorType.WITHER || d.type == DoorType.BLOOD) -> normalDoorColor.value
                    d.type == DoorType.NORMAL -> normalDoorColor.value
                    d.type == DoorType.ENTRANCE -> doorHighlightColor.value
                    else -> doorHighlightColor.value
                }

                // Exact 3x4x3 door block volume centered at (d.x + 0.5, 71.0, d.z + 0.5), slightly inflated to avoid Z-fighting.
                val box = AABB(d.x - 1.0, d.y, d.z - 1.0, d.x + 2.0, d.y + 4.0, d.z + 2.0).inflate(0.015)
                val depth = !doorThroughWalls.value
                when (doorStyle.value) {
                    DoorStyle.GLASS -> {
                        val fillAlpha = renderDoorFillAlpha(color.alphaFloat, DoorStyle.GLASS)
                        renderBoundingBox(box, color.withAlpha(fillAlpha), BoxStyle.FILLED, depth = depth)
                        renderBoundingBox(box, color.withAlpha(0.92f), BoxStyle.OUTLINE, lineWidth = 2.0f, depth = depth)
                    }
                    DoorStyle.FILLED_OUTLINE -> renderBoundingBox(box, color, BoxStyle.FILLED_OUTLINE, lineWidth = 2f, depth = depth)
                    DoorStyle.OUTLINE -> renderBoundingBox(box, color, BoxStyle.OUTLINE, lineWidth = 2f, depth = depth)
                }

                if (d.type == DoorType.NORMAL && normalDoorLabels.value) {
                    drawText("§7Door", Vec3(d.x + 0.5, d.y + 4.4, d.z + 0.5), scale = 0.8f, depth = depth)
                }
            }

            if (tracerTarget != null) {
                val tc = if ((tracerTarget.type == DoorType.WITHER && hasWitherKey) || (tracerTarget.type == DoorType.BLOOD && hasBloodKey)) {
                    openableDoorColor.value
                } else if (tracerTarget.type == DoorType.BLOOD) bloodColor.value else witherColor.value
                context.line(origin.x, origin.y, origin.z, tracerTarget.x + 0.5, tracerTarget.y + 2.0, tracerTarget.z + 0.5, tc.rgba, lineWidth = 2f, depth = false)
            }

            val keyEnt = trackedKeyEntity
            if (keyTracer.value && keyEnt != null && keyEnt.isAlive) {
                val kc = if (trackedKeyKind == "Blood") bloodColor.value else openableDoorColor.value
                val kBox = AABB(keyEnt.x - 0.5, keyEnt.y + 0.6, keyEnt.z - 0.5, keyEnt.x + 0.5, keyEnt.y + 1.8, keyEnt.z + 0.5)
                renderBoundingBox(kBox, kc, BoxStyle.FILLED_OUTLINE, lineWidth = 2.5f, depth = false)
                drawText(if (trackedKeyKind == "Blood") "§c§lBlood Key" else "§a§lWither Key", Vec3(keyEnt.x, keyEnt.y + 2.2, keyEnt.z), scale = 1.0f, depth = false)
                context.line(origin.x, origin.y, origin.z, keyEnt.x, keyEnt.y + 1.2, keyEnt.z, kc.rgba, lineWidth = 2.5f, depth = false)
            }
        }
    }

    private fun refreshOpenedDoorsFromWorld() {
        val level = mc.level ?: return
        val probe = BlockPos.MutableBlockPos()
        for (d in DungeonScan.doors) {
            if (d.opened || (d.type != DoorType.WITHER && d.type != DoorType.BLOOD)) continue
            probe.set(d.x, 70, d.z)
            if (!level.isLoaded(probe)) continue
            val block = level.getBlockState(probe).block
            val stillLocked = if (d.type == DoorType.WITHER) block === Blocks.COAL_BLOCK else block === redTerracotta
            if (!stillLocked) {
                d.opened = true
                openedDoorKeys.add(doorKey(d.x, d.z))
            }
        }
    }

    private fun scanForKeys() {
        val level = mc.level ?: return
        var found: Entity? = null
        var kind = ""
        for (entity in level.entitiesForRendering()) {
            if (entity !is ArmorStand || !entity.isAlive) continue
            val name = entity.customName?.string?.noControlCodes ?: entity.displayName.string.noControlCodes
            when {
                name.contains("Wither Key", ignoreCase = true) -> {
                    found = entity
                    kind = "Wither"
                    break
                }
                name.contains("Blood Key", ignoreCase = true) -> {
                    found = entity
                    kind = "Blood"
                    break
                }
            }
        }
        trackedKeyEntity = found
        trackedKeyKind = kind
        if (found != null && announceKeySpawn.value) {
            val announceKey = "$kind:${found.blockX shr 4}:${found.blockZ shr 4}"
            if (announcedKeyKeys.add(announceKey)) {
                sendCommand("pc $kind Key Spawned!")
            }
        }
    }

    private fun collectDoors(): List<TrackedDoor> {
        val out = ArrayList<TrackedDoor>()
        val seen = HashSet<Long>()
        val currentRoom = DungeonUtils.currentRoom
        val curCellI: Int
        val curCellJ: Int
        val player = mc.player
        if (player != null) {
            curCellI = kotlin.math.floor((player.x - (DungeonScan.startX - 16)).toDouble() / DungeonScan.roomGap).toInt()
            curCellJ = kotlin.math.floor((player.z - (DungeonScan.startY - 16)).toDouble() / DungeonScan.roomGap).toInt()
        } else {
            curCellI = -1
            curCellJ = -1
        }
        val level = mc.level
        val probe = BlockPos.MutableBlockPos()

        // Source 1: Freshgineer live edge door table filtered to legit/visible doors only.
        for (edge in Dungeon.doors.indices) {
            val stamp = Dungeon.doors[edge]
            if (stamp < 0) continue
            val cellIdx = edge / 2
            val isEast = (edge and 1) == 1
            val i = cellIdx / 6
            val j = cellIdx % 6
            val ni = if (isEast) i + 1 else i
            val nj = if (isEast) j else j + 1
            val roomA = DungeonScan.tiles.getOrNull(j * 6 + i)?.room
            val roomB = if (ni in 0..5 && nj in 0..5) DungeonScan.tiles.getOrNull(nj * 6 + ni)?.room else null
            if (highlightFairyPath.value && isFairyExitWhileOutsideFairy(roomA, roomB, currentRoom)) continue
            val fairyEntry = highlightFairyPath.value && isFairyEntryFromCurrent(roomA, roomB, currentRoom)
            val inCurrent = (currentRoom != null && (roomA === currentRoom || roomB === currentRoom)) ||
                (curCellI in 0..5 && curCellJ in 0..5 && ((i == curCellI && j == curCellJ) || (ni == curCellI && nj == curCellJ)))

            // Hide doors behind unopened rooms unless visible on map or adjacent to an explored/current room.
            val visibleOnMap = DungeonMapItemTracker.hasMapData && DungeonMapItemTracker.isDoorVisible(edge)
            val adjExplored = inCurrent ||
                (roomA != null && (roomA.isExplored || roomA.type == RoomType.ENTRANCE)) ||
                (roomB != null && (roomB.isExplored || roomB.type == RoomType.ENTRANCE))
            if (!predictedDoors.value && !visibleOnMap && !adjExplored) continue

            val ix = DungeonScan.startX + i * DungeonScan.roomGap + (if (isEast) 16 else 0)
            val iz = DungeonScan.startY + j * DungeonScan.roomGap + (if (isEast) 0 else 16)
            val kind = runCatching { Catalogue.door(stamp).lowercase() }.getOrDefault("")
            val isOpenStamp = kind.endsWith("-open") || kind == "opening"
            val type = when {
                kind.contains("blood") -> DoorType.BLOOD
                kind.contains("wither") -> DoorType.WITHER
                kind.contains("entrance") -> DoorType.ENTRANCE
                else -> DoorType.NORMAL
            }
            val key = doorKey(ix, iz)
            var opened = isOpenStamp || key in openedDoorKeys
            if (!opened && level != null && (type == DoorType.WITHER || type == DoorType.BLOOD)) {
                probe.set(ix, 70, iz)
                if (level.isLoaded(probe)) {
                    val block = level.getBlockState(probe).block
                    val stillLocked = if (type == DoorType.WITHER) block === Blocks.COAL_BLOCK else block === redTerracotta
                    if (!stillLocked) {
                        opened = true
                        openedDoorKeys.add(key)
                    }
                }
            }
            if (seen.add(key)) {
                out.add(TrackedDoor(ix.toDouble(), 69.0, iz.toDouble(), type, opened = opened, predicted = !visibleOnMap && !adjExplored, inCurrentRoom = inCurrent, leadsToFairy = fairyEntry))
            }
        }

        // Source 2: DungeonScan doors list (predicted)
        if (predictedDoors.value || highlightCurrentRoomDoors.value) {
            for (d: DungeonDoor in DungeonScan.doors) {
                val roomA = DungeonScan.tiles.getOrNull(d.originTileIndex)?.room
                val roomB = DungeonScan.tiles.getOrNull(d.destinationTileIndex)?.room
                if (highlightFairyPath.value && isFairyExitWhileOutsideFairy(roomA, roomB, currentRoom)) continue
                val fairyEntry = highlightFairyPath.value && isFairyEntryFromCurrent(roomA, roomB, currentRoom)
                val inCurrent = currentRoom != null && (roomA === currentRoom || roomB === currentRoom)
                if (!predictedDoors.value && !inCurrent && !fairyEntry) continue
                val key = doorKey(d.x, d.z)
                if (seen.add(key)) {
                    out.add(TrackedDoor(d.x.toDouble(), 69.0, d.z.toDouble(), d.type, d.opened || key in openedDoorKeys, predicted = !inCurrent && !fairyEntry, inCurrentRoom = inCurrent, leadsToFairy = fairyEntry))
                }
            }
        }
        return out
    }

    override fun onDisable() {
        trackedKeyEntity = null
        trackedKeyKind = ""
        announcedKeyKeys.clear()
        openedDoorKeys.clear()
    }
}
