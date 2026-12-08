package com.adm.features.impl.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.mappred.MapPrediction
import com.engineerclient.misc.DoorOutline
import it.unimi.dsi.fastutil.longs.*
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.*
import java.util.*

object DoorHighlight : Module("Door Highlight", description = "Highlights wither, blood and normal doors and keys in dungeons.") {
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

    private var witherKeys = 0; private var bloodKey = false; private var bloodOpened = false; private var lastWitherKey = 0L
    private var keyStand: ArmorStand? = null; private var keyName: String? = null
    private val keyNames = NameMemo { it.string.takeIf { s -> s == "Wither Key" || s == "Blood Key" } }
    private val witherKeyObtainRegex = Regex("^(\\[[^]]*?])? ?(\\w{1,16}) has obtained Wither Key!?$")
    private val witherDoorOpenRegex = Regex("^(\\[[^]]*?])? ?(\\w{1,16}) opened a WITHER door!$")
    private val bloodKeyObtainRegex = Regex("^(\\[[^]]*?])? ?(\\w{1,16}) has obtained Blood Key!$")
    private val doorBoxes = Long2ObjectOpenHashMap<AABB>(); private val doorCenters = Long2ObjectOpenHashMap<Vec3>()
    private class Label(val found: Int?, val text: String)
    private val labels = IdentityHashMap<DungeonRoom, Label>(); private val scannedDoors = LongOpenHashSet()
    private val doorLocks = Long2ObjectOpenHashMap<Any>(); private val UNLOCKED = Any(); private var locksDirty = true
    private var links: Map<DungeonRoom, Set<DungeonRoom>> = emptyMap()
    private val exits = ArrayList<DungeonDoor>(); private val pastExits = ArrayList<DungeonRoom>()
    private val visited: MutableSet<DungeonRoom> = Collections.newSetFromMap(IdentityHashMap()); private var exitsKey = 0L

    init {
        on<MessageEvent.Chat> {
            if (!DungeonUtils.inClear) return@on
            when {
                message == "A Wither Key was picked up!" -> witherKey()
                (message.endsWith(" has obtained Wither Key!") || message.endsWith(" has obtained Wither Key")) && witherKeyObtainRegex.matches(message) -> {
                    witherKey(); if (keyPickupTitle) witherKeyObtainRegex.find(message)?.groupValues?.get(2)?.let { alert("§a$it §7has the §8Wither Key") }
                }
                message.endsWith(" opened a WITHER door!") && witherDoorOpenRegex.matches(message) -> witherKeys = (witherKeys - 1).coerceAtLeast(0)
                message == "A Blood Key was picked up!" -> bloodKey = true
                message.endsWith(" has obtained Blood Key!") && bloodKeyObtainRegex.matches(message) -> {
                    bloodKey = true; if (keyPickupTitle) bloodKeyObtainRegex.find(message)?.groupValues?.get(2)?.let { alert("§a$it §7has the §cBlood Key") }
                }
                message == "The BLOOD DOOR has been opened!" -> { bloodKey = false; bloodOpened = true }
            }
        }
        on<EntityEvent.SetData> {
            if (!DungeonUtils.inClear) return@on
            val stand = (entity as? ArmorStand)?.takeIf { it !== keyStand } ?: return@on
            val name = keyNames[stand, stand.name] ?: return@on
            keyStand = stand; keyName = name; if (announceKeySpawn) alert("§${if (name == "Wither Key") '8' else 'c'}$name§7 spawned!")
        }
        on<BlockUpdateEvent> { if (DungeonUtils.inClear && pos.y in 68..72) locksDirty = true }
        on<TickEvent.End> { if (DungeonUtils.inClear) { locksDirty = true; if (normalDoors) findExits() } }
        on<RenderExtractEvent> {
            if (!DungeonUtils.inClear) return@on
            val style = DoorOutline.style(BoxStyle.FILLED_OUTLINE); scannedDoors.clear()
            for (d in DungeonScan.doors.values) { scannedDoors.add(spot(d)); lock(d)?.let { drawStyledBox(boxOf(d), if (hasKey(it)) openableColor else doorHighlightColor, style, false) } }
            if (predictedDoors) for (d in MapPrediction.certainDoors()) if (!scannedDoors.contains(spot(d))) lock(d)?.let { drawStyledBox(boxOf(d), if (hasKey(it)) openableColor else doorHighlightColor, style, false) }
            if (normalDoors && DungeonUtils.currentRoom != null) for (i in exits.indices) if (lock(exits[i]) == null) {
                drawStyledBox(boxOf(exits[i]), normalColor, BoxStyle.OUTLINE, false)
                if (doorLabels) labelOf(pastExits[i])?.let { drawText(it, centerOf(exits[i]).add(0.0, 2.5, 0.0), 1.5f, false) }
            }
            if (doorTracer && (alwaysTracer || witherKeys > 0 || bloodKey)) traceDoor()
            val stand = keyStand ?: return@on
            if (!stand.isAlive) { keyStand = null; keyName = null; return@on }
            val x = stand.x - 0.5; val y = stand.y + 1.0; val z = stand.z - 0.5; val color = if (keyName == "Wither Key") witherColor else bloodColor
            drawStyledBox(AABB(x, y, z, x + 1.0, y + 1.0, z + 1.0), color, style, true)
            if (keyTracer) {
                val col = (stand.blockX + 201) shr 5; val row = (stand.blockZ + 201) shr 5
                if (col in 0..5 && row in 0..5 && roomAt(row * 6 + col) === DungeonUtils.currentRoom) drawTracer(Vec3(stand.x, y + 0.5, stand.z), color, false)
            }
        }
        on<LevelEvent.Load> { keyStand = null; keyName = null; witherKeys = 0; bloodKey = false; bloodOpened = false; doorBoxes.clear(); doorCenters.clear(); doorLocks.clear(); locksDirty = true; labels.clear(); links = emptyMap(); exits.clear(); pastExits.clear(); exitsKey = 0L }
    }

    private fun witherKey() { val now = System.currentTimeMillis(); if (now - lastWitherKey > 1000) witherKeys++; lastWitherKey = now }
    private fun traceable(door: DungeonDoor) = lock(door)?.takeIf { alwaysTracer || hasKey(it) }
    private fun lockedColor(lock: DoorType) = if (hasKey(lock)) openableColor else doorHighlightColor
    private fun RenderExtractEvent.traceDoor() {
        val p = mc.player ?: return; var best: DungeonDoor? = null; var bestLock: DoorType? = null; var bd = Double.MAX_VALUE
        fun check(d: DungeonDoor) { val lk = traceable(d) ?: return; val dist = p.distanceToSqr(d.worldX + 0.5, 70.0, d.worldZ + 0.5); if (dist < bd) { bd = dist; best = d; bestLock = lk } }
        for (d in DungeonScan.doors.values) check(d)
        if (predictedDoors) for (d in MapPrediction.certainDoors()) if (!scannedDoors.contains(spot(d))) check(d)
        val door = best ?: return; drawTracer(centerOf(door), lockedColor(bestLock ?: return), false)
    }
    private fun centerOf(d: DungeonDoor) = doorCenters.get(spot(d)) ?: Vec3(d.worldX + 0.5, 71.0, d.worldZ + 0.5).also { doorCenters.put(spot(d), it) }
    private fun labelOf(room: DungeonRoom): String? {
        val data = room.data ?: return null; val found = room.foundSecrets; labels[room]?.let { if (it.found == found) return it.text }
        return "§f${data.name}${if (data.maxSecrets > 0) " §7(§b${found ?: "?"}§7/§b${data.maxSecrets}§7)" else ""}".also { labels[room] = Label(found, it) }
    }
    private fun lock(door: DungeonDoor): DoorType? {
        if (locksDirty) { doorLocks.clear(); locksDirty = false }
        val key = spot(door); val cached = doorLocks.get(key)
        if (cached != null) return (cached as? DoorType)?.takeIf { it != DoorType.Blood || !bloodOpened }
        val computed = mc.level?.let { DoorScan.lock(it, door) }; doorLocks.put(key, computed ?: UNLOCKED); return computed
    }
    private fun hasKey(lock: DoorType) = if (lock == DoorType.Wither) witherKeys > 0 else bloodKey
    private fun spot(door: DungeonDoor) = (door.worldX.toLong() shl 32) or (door.worldZ.toLong() and 0xFFFFFFFFL)
    private fun boxOf(d: DungeonDoor) = doorBoxes.get(spot(d)) ?: AABB(d.worldX - 1.0, 69.0, d.worldZ - 1.0, d.worldX + 2.0, 73.0, d.worldZ + 2.0).also { doorBoxes.put(spot(d), it) }
    private fun roomAt(tile: Int) = DungeonScan.tiles.getOrNull(tile)?.room
    private fun findExits() {
        val here = DungeonUtils.currentRoom; val graph = DoorGraph.links()
        var key = (DoorGraph.version.toLong() * 31 + System.identityHashCode(here)) * 31 + if (hideDone) 1 else 0
        for (r in DungeonScan.rooms) key = key * 31 + r.checkmark.ordinal * 16 + r.type.ordinal
        if (key == exitsKey) return; exitsKey = key; links = graph; exits.clear(); pastExits.clear(); if (here == null) return
        for (d in DungeonScan.doors.values) {
            if (d.type == DoorType.Blood) continue; val a = roomAt(d.originTileIndex) ?: continue; val b = roomAt(d.destinationTileIndex) ?: continue
            val past = if (a === here) b else if (b === here) a else continue
            if (hideDone) { visited.clear(); visited.add(here); visited.add(past); if (!leadsSomewhere(past)) continue }
            exits.add(d); pastExits.add(past)
        }
    }
    private fun leadsSomewhere(r: DungeonRoom): Boolean = r.type != RoomType.ENTRANCE && (r.checkmark != MapCheckmark.GREEN || links[r]?.any { visited.add(it) && leadsSomewhere(it) } == true)
}
