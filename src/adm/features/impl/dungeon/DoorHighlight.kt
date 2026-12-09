package com.adm.features.impl.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.events.BlockUpdateEvent
import com.adm.events.EntityEvent
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.MessageEvent
import com.adm.events.core.GateState
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.features.impl.dungeon.map.DoorEdits
import com.adm.features.impl.dungeon.map.DoorGraph
import com.adm.features.impl.dungeon.map.DoorScan
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonDoor
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.Color
import com.adm.utils.Color.Companion.multiplyAlphaRgba
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.Colors
import com.adm.utils.NameMemo
import com.adm.utils.alert
import com.adm.utils.render.BoxBatch
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.drawText
import com.engineerclient.render.overlay.OverlayDynamic
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.mappred.MapPrediction
import com.engineerclient.misc.DoorOutline
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.Collections
import java.util.IdentityHashMap

object DoorHighlight : Module(
    name = "Door Highlight",
    description = "Highlights wither, blood and normal doors and keys in dungeons."
) {
    private val announceKeySpawn by BooleanSetting("Announce Key Spawn", true, desc = "Announces when a key is spawned.")
    private val doorHighlightColor by ColorSetting("Door Highlight Color", Colors.MINECRAFT_RED.withAlpha(0.8f), true, desc = "Color for locked doors.")
    private val openableColor by ColorSetting("Openable Door Color", Colors.MINECRAFT_GREEN.withAlpha(0.8f), true, desc = "Color for doors that can be opened with a held key.")
    private val witherColor by ColorSetting("Wither Color", Colors.BLACK.withAlpha(0.8f), true, desc = "The color of the box.")
    private val bloodColor by ColorSetting("Blood Color", Colors.MINECRAFT_RED.withAlpha(0.8f), true, desc = "The color of the box.")
    private val predictedDoors by BooleanSetting("Predicted Doors", true, desc = "Also boxes wither and blood doors Map Prediction is sure of.")
    private val normalDoors by BooleanSetting("Highlight Normal Doors", false, desc = "Also boxes the normal doors of the room you're in.")
    private val hideDone by BooleanSetting("Hide Done Doors", true, desc = "No box on a door when every room past it is green.").withDependency { normalDoors }
    private val normalColor by ColorSetting("Normal Door Color", Color(0, 128, 128, 0.8f), true, desc = "Color for normal doors.").withDependency { normalDoors }
    private val doorLabels by BooleanSetting("Normal Door Labels", false, desc = "Names the room past each exit and its found/total secrets.").withDependency { normalDoors }
    private val doorTracer by BooleanSetting("Door Tracer", false, desc = "A line to the nearest door the party's key opens.")
    private val alwaysTracer by BooleanSetting("Always Show Tracer", false, desc = "Also without a key: green = key, red = none.").withDependency { doorTracer }
    private val keyTracer by BooleanSetting("Key Tracer", false, desc = "A line to the key while you're in its room.")
    private val keyPickupTitle by BooleanSetting("Key Pickup Title", false, desc = "A title naming who picked up a key.")

    private const val WITHER_KEY = "Wither Key"
    private const val BLOOD_KEY = "Blood Key"

    private var witherKeys = 0
    private var bloodKey = false
    private var bloodOpened = false

    private var keyStand: ArmorStand? = null
    private var keyName: String? = null
    private val keyNames = NameMemo { name -> name.string.takeIf { it == WITHER_KEY || it == BLOOD_KEY } }

    private val witherKeyObtainRegex = Regex("^(\\[[^]]*?])? ?(\\w{1,16}) has obtained Wither Key!?$")
    private val witherDoorOpenRegex = Regex("^(\\[[^]]*?])? ?(\\w{1,16}) opened a WITHER door!$")
    private val bloodKeyObtainRegex = Regex("^(\\[[^]]*?])? ?(\\w{1,16}) has obtained Blood Key!$")

    private val doorBoxes = Long2ObjectOpenHashMap<AABB>()
    private val doorCenters = Long2ObjectOpenHashMap<Vec3>()
    private class Label(val found: Int?, val text: String)
    private val labels = IdentityHashMap<DungeonRoom, Label>()
    private val scannedDoors = LongOpenHashSet()
    // Cached per-door lock state updated on block/room/key changes so RenderExtractEvent performs 0 chunk reads & 0 AABB allocs.
    private val doorLocks = Long2ObjectOpenHashMap<Any>()
    private val UNLOCKED = Any()
    // every lock-state invalidation bumps locksEpoch: part of the retained door/exit layers' keys
    private var locksEpoch = 0
    private var locksDirty = true
        set(v) { if (v) locksEpoch++; field = v }
    // retained world overlays (World Overlays): doors/exits rebuilt only when their key changes; key box follows its stand
    private val doorsLayer = OverlayLayer(OverlayOwner.DOOR_HIGHLIGHT, "doors")
    private val exitsLayer = OverlayLayer(OverlayOwner.DOOR_HIGHLIGHT, "exits")
    private val doorTracerLayer = OverlayTracer(OverlayOwner.DOOR_HIGHLIGHT, "doorTracer")
    private val keyTracerLayer = OverlayTracer(OverlayOwner.KEY_BOX, "keyTracer")
    private val keyBox = OverlayDynamic(OverlayOwner.KEY_BOX, "keyStand")
    private val keyBoxBatch = BoxBatch()
    // content versions of the door layer's sources, compared every frame at draw time (same frame as the write): scanned doors
    // (DoorEdits: add/remove/in-place type change), Map Prediction's certain doors (a new snapshot per pass, published by its
    // worker thread), and room state (DungeonRoom.version: fairy entrance / viewable rooms change what lock() returns). Any change
    // clears the lock cache (locksDirty -> locksEpoch) and is mixed into the door key. Was: door/prediction COUNTS compared on
    // TickEvent.End (up to a tick late; same-count swaps and in-place type changes stayed stale until shadow verify).
    private var seenDoorsVersion = Int.MIN_VALUE
    private var seenPredictedVersion = Int.MIN_VALUE
    private var seenRoomVersion = Int.MIN_VALUE
    @JvmField var sourceChanges = 0L

    private var links: Map<DungeonRoom, Set<DungeonRoom>> = emptyMap()
    private val exits = ArrayList<DungeonDoor>()
    private val pastExits = ArrayList<DungeonRoom>()
    private val visited: MutableSet<DungeonRoom> = Collections.newSetFromMap(IdentityHashMap())
    private var exitsKey = 0L

    init {
        // gates: each handler below (not LevelEvent.Load) returns at once unless inClear
        on<MessageEvent.Chat>(gate = GateState.CLEAR) {
            if (DungeonUtils.inClear) onChat(message)
        }

        on<EntityEvent.SetData>(gate = GateState.CLEAR) {
            if (!DungeonUtils.inClear) return@on
            val stand = entity as? ArmorStand ?: return@on
            if (stand === keyStand) return@on
            val name = keyNames[stand, stand.name] ?: return@on
            keyStand = stand
            keyName = name
            if (announceKeySpawn) alert("§${if (name == WITHER_KEY) '8' else 'c'}$name§7 spawned!")
        }

        on<BlockUpdateEvent>(gate = GateState.CLEAR) {
            if (DungeonUtils.inClear && pos.y in 68..72) locksDirty = true
        }

        on<TickEvent.End>(gate = GateState.CLEAR) {
            if (!DungeonUtils.inClear) return@on
            if (normalDoors) findExits()
        }

        on<RenderExtractEvent>(gate = GateState.CLEAR) {
            if (!DungeonUtils.inClear) return@on
            val style = DoorOutline.style(BoxStyle.FILLED_OUTLINE)
            // certainDoors() is an identity-cached snapshot (a few field reads): read every frame so a new prediction pass is seen now
            val predicted = if (predictedDoors) MapPrediction.certainDoors() else emptyList()
            val doorsVersion = DoorEdits.version
            val predictedVersion = if (predictedDoors) MapPrediction.certainDoorsVersion else 0
            val roomVersion = DungeonRoom.version
            if (doorsVersion != seenDoorsVersion || predictedVersion != seenPredictedVersion || roomVersion != seenRoomVersion) {
                seenDoorsVersion = doorsVersion
                seenPredictedVersion = predictedVersion
                seenRoomVersion = roomVersion
                sourceChanges++
                locksDirty = true
            }
            // block/chat lock changes and source content changes all set locksDirty (-> locksEpoch); the source versions are mixed in too
            val doorsKey = OverlayKeys.doors(
                witherKeys, bloodKey, bloodOpened, predictedDoors, style.ordinal, doorHighlightColor.rgba, openableColor.rgba, locksEpoch,
                doorsVersion, predictedVersion,
            )
            doorsLayer.draw(this, doorsKey) { batch ->
                scannedDoors.clear()
                for (door in DungeonScan.doors.values) {
                    scannedDoors.add(spot(door))
                    lock(door)?.let { addBatchStyledBox(batch, boxOf(door), lockedColor(it), style) }
                }
                if (predictedDoors) for (door in predicted) {
                    if (!scannedDoors.contains(spot(door))) lock(door)?.let { addBatchStyledBox(batch, boxOf(door), lockedColor(it), style) }
                }
            }

            if (normalDoors) drawNormalDoors()
            if (doorTracer && (alwaysTracer || witherKeys > 0 || bloodKey)) traceDoor()

            val stand = keyStand ?: return@on
            if (!stand.isAlive) {
                keyStand = null
                keyName = null
                return@on
            }
            val x = stand.x + -0.5
            val y = stand.y + 1.0
            val z = stand.z + -0.5
            val color = if (keyName == WITHER_KEY) witherColor else bloodColor
            keyBoxBatch.clear()
            keyBoxBatch.styled(x, y, z, x + 1.0, y + 1.0, z + 1.0, color, style, true)
            keyBox.draw(this, keyBoxBatch)
            if (keyTracer && roomAt(stand.blockX, stand.blockZ).let { it != null && it === DungeonUtils.currentRoom })
                keyTracerLayer.draw(this, stand.x, y + 0.5, stand.z, color.rgba, false)
        }

        on<LevelEvent.Load> {
            keyStand = null
            keyName = null
            witherKeys = 0
            bloodKey = false
            bloodOpened = false
            doorBoxes.clear()
            doorCenters.clear()
            doorLocks.clear()
            locksDirty = true
            doorsLayer.invalidate()
            exitsLayer.invalidate()
            seenDoorsVersion = Int.MIN_VALUE
            seenPredictedVersion = Int.MIN_VALUE
            seenRoomVersion = Int.MIN_VALUE
            labels.clear()
            links = emptyMap()
            exits.clear()
            pastExits.clear()
            exitsKey = 0L
        }
    }

    private var lastWitherKey = 0L

    // Both pickup lines can arrive for one key.
    private fun witherKey() {
        val now = System.currentTimeMillis()
        if (now - lastWitherKey > 1000) witherKeys++
        lastWitherKey = now
    }

    private fun onChat(message: String) {
        when {
            message == "A Wither Key was picked up!" -> witherKey()
            (message.endsWith(" has obtained Wither Key!") || message.endsWith(" has obtained Wither Key")) && witherKeyObtainRegex.matches(message) -> {
                witherKey()
                pickedUp(witherKeyObtainRegex, message, "§8$WITHER_KEY")
            }
            message.endsWith(" opened a WITHER door!") && witherDoorOpenRegex.matches(message) -> {
                witherKeys = (witherKeys - 1).coerceAtLeast(0)
                locksDirty = true
            }
            message == "A Blood Key was picked up!" -> bloodKey = true
            message.endsWith(" has obtained Blood Key!") && bloodKeyObtainRegex.matches(message) -> {
                bloodKey = true
                pickedUp(bloodKeyObtainRegex, message, "§c$BLOOD_KEY")
            }
            message == "The BLOOD DOOR has been opened!" -> {
                bloodKey = false
                bloodOpened = true
                locksDirty = true
            }
        }
    }

    private fun pickedUp(regex: Regex, message: String, key: String) {
        if (!keyPickupTitle) return
        val name = regex.find(message)?.groupValues?.get(2) ?: return
        alert("§a$name §7has the $key")
    }

    private fun roomAt(x: Int, z: Int): DungeonRoom? {
        val col = (x + 201) shr 5
        val row = (z + 201) shr 5
        if (col !in 0..5 || row !in 0..5) return null
        return roomAt(row * 6 + col)
    }

    private fun traceable(door: DungeonDoor): DoorType? = lock(door)?.takeIf { alwaysTracer || hasKey(it) }

    private fun RenderExtractEvent.traceDoor() {
        val player = mc.player ?: return
        var best: DungeonDoor? = null
        var bestLock: DoorType? = null
        var bestDist = Double.MAX_VALUE
        for (door in DungeonScan.doors.values) {
            val lock = traceable(door) ?: continue
            val d = player.distanceToSqr(door.worldX + 0.5, 70.0, door.worldZ + 0.5)
            if (d < bestDist) { bestDist = d; best = door; bestLock = lock }
        }
        if (predictedDoors) for (door in MapPrediction.certainDoors()) {
            if (scannedDoors.contains(spot(door))) continue
            val lock = traceable(door) ?: continue
            val d = player.distanceToSqr(door.worldX + 0.5, 70.0, door.worldZ + 0.5)
            if (d < bestDist) { bestDist = d; best = door; bestLock = lock }
        }
        val door = best ?: return
        val center = centerOf(door)
        doorTracerLayer.draw(this, center.x, center.y, center.z, lockedColor(bestLock ?: return).rgba, false)
    }

    private fun centerOf(door: DungeonDoor): Vec3 {
        val key = spot(door)
        doorCenters.get(key)?.let { return it }
        val center = Vec3(door.worldX + 0.5, 71.0, door.worldZ + 0.5)
        doorCenters.put(key, center)
        return center
    }

    private fun labelOf(room: DungeonRoom): String? {
        val data = room.data ?: return null
        val found = room.foundSecrets
        labels[room]?.let { if (it.found == found) return it.text }
        val secrets = if (data.maxSecrets > 0) " §7(§b${found ?: "?"}§7/§b${data.maxSecrets}§7)" else ""
        val text = "§f${data.name}$secrets"
        labels[room] = Label(found, text)
        return text
    }

    private fun addBatchStyledBox(batch: BoxBatch, aabb: AABB, color: Color, style: BoxStyle) {
        when (style) {
            BoxStyle.FILLED -> batch.filled(aabb, color, depth = false)
            BoxStyle.OUTLINE -> batch.outline(aabb, color, depth = false)
            BoxStyle.FILLED_OUTLINE -> {
                batch.filled(aabb.inflate(0.00005), color.multiplyAlphaRgba(0.5f), depth = false)
                batch.outline(aabb, color, depth = false)
            }
        }
    }

    private fun lock(door: DungeonDoor): DoorType? {
        if (locksDirty) {
            doorLocks.clear()
            locksDirty = false
        }
        val key = spot(door)
        val cached = doorLocks.get(key)
        if (cached != null) {
            return (cached as? DoorType)?.takeIf { it != DoorType.Blood || !bloodOpened }
        }
        val computed = mc.level?.let { DoorScan.lock(it, door) }
        doorLocks.put(key, computed ?: UNLOCKED)
        return computed
    }

    private fun hasKey(lock: DoorType): Boolean = if (lock == DoorType.Wither) witherKeys > 0 else bloodKey

    private fun lockedColor(lock: DoorType): Color = if (hasKey(lock)) openableColor else doorHighlightColor

    private fun spot(door: DungeonDoor): Long = (door.worldX.toLong() shl 32) or (door.worldZ.toLong() and 0xFFFFFFFFL)

    private fun boxOf(door: DungeonDoor): AABB {
        val key = spot(door)
        doorBoxes.get(key)?.let { return it }
        val box = AABB(door.worldX - 1.0, 69.0, door.worldZ - 1.0, door.worldX + 2.0, 73.0, door.worldZ + 2.0)
        doorBoxes.put(key, box)
        return box
    }

    private fun roomAt(tile: Int): DungeonRoom? = DungeonScan.tiles.getOrNull(tile)?.room

    // Recomputed only on door/room/checkmark change.
    private fun findExits() {
        val here = DungeonUtils.currentRoom
        val graph = DoorGraph.links()
        var key = (DoorGraph.version.toLong() * 31 + System.identityHashCode(here)) * 31 + if (hideDone) 1 else 0
        val rooms = DungeonScan.rooms
        for (i in rooms.indices) key = key * 31 + rooms[i].checkmark.ordinal * 16 + rooms[i].type.ordinal
        if (key == exitsKey) return
        exitsKey = key
        links = graph
        exits.clear()
        pastExits.clear()
        if (here == null) return
        for (door in DungeonScan.doors.values) {
            if (door.type == DoorType.Blood) continue
            val a = roomAt(door.originTileIndex) ?: continue
            val b = roomAt(door.destinationTileIndex) ?: continue
            val past = if (a === here) b else if (b === here) a else continue
            if (hideDone) {
                visited.clear()
                visited.add(here)
                visited.add(past)
                if (!leadsSomewhere(past)) continue
            }
            exits.add(door)
            pastExits.add(past)
        }
    }

    private fun RenderExtractEvent.drawNormalDoors() {
        if (DungeonUtils.currentRoom == null) return
        // exits only change in findExits (exitsKey); their lock state with locksEpoch / bloodOpened
        exitsLayer.draw(this, OverlayKeys.exits(exitsKey, locksEpoch, bloodOpened, normalColor.rgba)) { batch ->
            for (i in exits.indices) if (lock(exits[i]) == null) batch.styled(boxOf(exits[i]), normalColor, BoxStyle.OUTLINE, false)
        }
        if (doorLabels) for (i in exits.indices) {
            if (lock(exits[i]) != null) continue
            labelOf(pastExits[i])?.let { drawText(it, centerOf(exits[i]).add(0.0, 2.5, 0.0), 1.5f, false) }
        }
    }

    // True while room or any room reachable only past it isn't green.
    private fun leadsSomewhere(room: DungeonRoom): Boolean {
        if (room.type == RoomType.ENTRANCE) return false
        if (room.checkmark != MapCheckmark.GREEN) return true
        val next = links[room] ?: return false
        for (n in next) if (visited.add(n) && leadsSomewhere(n)) return true
        return false
    }
}
