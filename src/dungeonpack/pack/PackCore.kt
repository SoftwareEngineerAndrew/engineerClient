package com.engineerclient.dungeonpack.pack

import com.google.gson.*
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.zip.GZIPInputStream

internal fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.asArr(): JsonArray? = this as? JsonArray
internal fun JsonElement?.asStr(): String? = (this as? JsonPrimitive)?.asString
internal fun JsonElement?.asIntOrNull(): Int? = (this as? JsonPrimitive)?.takeIf { it.isNumber }?.asDouble?.toInt()
internal fun JsonElement?.asLongOrNull(): Long? = (this as? JsonPrimitive)?.takeIf { it.isNumber }?.asLong
internal fun JsonElement?.asDoubleOrNull(): Double? = (this as? JsonPrimitive)?.takeIf { it.isNumber }?.asDouble
internal fun JsonElement?.asBoolOrNull(): Boolean? = (this as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean
internal fun JsonObject.obj(k: String) = get(k).asObj()
internal fun JsonObject.arr(k: String) = get(k).asArr()
internal fun JsonObject.str(k: String) = get(k).asStr()
internal fun JsonObject.int(k: String) = get(k).asIntOrNull()
internal fun JsonObject.long(k: String) = get(k).asLongOrNull()
internal fun JsonObject.dbl(k: String) = get(k).asDoubleOrNull()
internal fun JsonObject.bool(k: String) = get(k).asBoolOrNull()
internal fun JsonArray?.objects() = this?.mapNotNull { it.asObj() }.orEmpty()
internal fun JsonArray?.strings() = this?.mapNotNull { it.asStr() }.orEmpty()
internal fun JsonArray?.doubles() = this?.mapNotNull { it.asDoubleOrNull() }?.toDoubleArray() ?: DoubleArray(0)
internal fun JsonArray?.ints() = this?.mapNotNull { it.asIntOrNull() }?.toIntArray() ?: IntArray(0)
internal fun JsonElement?.asTile(): Tile? = asArr()?.takeIf { it.size() >= 2 }?.let { Tile(it[0].asIntOrNull() ?: return null, it[1].asIntOrNull() ?: return null) }
internal fun JsonElement?.asPos(): Pos? = asArr()?.takeIf { it.size() >= 3 }?.let { Pos(it[0].asIntOrNull() ?: return null, it[1].asIntOrNull() ?: return null, it[2].asIntOrNull() ?: return null) }
internal fun JsonElement?.asTiles() = asArr()?.mapNotNull { it.asTile() }.orEmpty()
internal fun JsonElement?.asPosList() = asArr()?.mapNotNull { it.asPos() }.orEmpty()
internal fun readGzipJson(stream: InputStream): JsonObject = GZIPInputStream(stream.buffered(), 1 shl 16).use { JsonParser.parseReader(it.reader(StandardCharsets.UTF_8)).asObj() ?: error("the top level is not a JSON object") }

data class Tile(val x: Int, val z: Int)
data class Pos(val x: Int, val y: Int, val z: Int)
enum class Rot(val q: Int) { SOUTH(0), WEST(1), NORTH(2), EAST(3); companion object { fun fromWord(word: String?) = word?.let { w -> entries.firstOrNull { it.name.equals(w, true) } } } }
enum class DoorKind { NONE, NORMAL, WITHER, BLOOD, ENTRANCE, FAIRY, UNKNOWN; val connected get() = this != NONE && this != UNKNOWN; companion object { fun fromWord(w: String?) = entries.firstOrNull { it.name.equals(w, true) } ?: UNKNOWN } }
class PackFormatException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class PackReport {
    private val lines = ArrayList<Line>()
    class Line(val level: Level, val text: String)
    enum class Level { INFO, WARNING, ERROR }
    @Synchronized fun info(text: String) { lines += Line(Level.INFO, text) }
    @Synchronized fun warn(text: String) { lines += Line(Level.WARNING, text) }
    @Synchronized fun error(text: String) { lines += Line(Level.ERROR, text) }
    @Synchronized fun all() = lines.toList()
    @Synchronized fun errors() = lines.filter { it.level == Level.ERROR }.map { it.text }
    @Synchronized fun warnings() = lines.filter { it.level == Level.WARNING }.map { it.text }
}

object PackFiles {
    const val ROOMS_INDEX = "rooms.index.json.gz"; const val ROOMS_BLOCKS = "rooms.blocks.bin"; const val MOBS = "mobs.json.gz"; const val TRAPS = "traps.json"
    val BUNDLED = listOf(ROOMS_INDEX, ROOMS_BLOCKS, MOBS, TRAPS); const val RESOURCE_ROOT = "assets/engineerclient/dungeonpack/packs"
    fun cacheRootFor(packsDir: Path): Path = packsDir.resolveSibling("packs-bundled")
    fun dirFor(gameDir: Path): Path = gameDir.resolve("config").resolve("engineerclient").resolve("ads").resolve("packs")
    fun defaultDir(): Path = dirFor(net.fabricmc.loader.api.FabricLoader.getInstance().gameDir)
}

object DungeonFrame {
    const val ORIGIN = -200; const val PITCH = 32; const val TILE_SIZE = 31; const val TILES = 6; const val TILE_COUNT = 36
    const val DUNGEON_MAX = ORIGIN + PITCH * (TILES - 1) + TILE_SIZE - 1; const val DOOR_Y_MIN = 69; const val DOOR_Y_MAX = 72
    fun tileMin(t: Int) = ORIGIN + PITCH * t
    fun tileCentre(t: Int) = tileMin(t) + 15
    fun roomTileIndexOrNull(v: Double): Int? { val b = Math.floor(v).toInt(); val t = Math.floorDiv(b - ORIGIN, PITCH); return if (t in 0 until TILES && b - tileMin(t) < TILE_SIZE) t else null }
    fun tileOf(x: Double, z: Double): Tile? = Tile(roomTileIndexOrNull(x) ?: return null, roomTileIndexOrNull(z) ?: return null)
    fun doorSpot(axis: Char, tx: Int, tz: Int) = when (axis) { 'E' -> (ORIGIN + 31 + PITCH * tx) to tileCentre(tz); 'S' -> tileCentre(tx) to (ORIGIN + 31 + PITCH * tz); else -> throw IllegalArgumentException("door axis must be E or S, not '$axis'") }
    fun slotTiles(axis: Char, tx: Int, tz: Int) = when (axis) { 'E' -> Tile(tx, tz) to Tile(tx + 1, tz); 'S' -> Tile(tx, tz) to Tile(tx, tz + 1); else -> throw IllegalArgumentException("door axis must be E or S, not '$axis'") }
    fun isSlot(axis: Char, tx: Int, tz: Int) = when (axis) { 'E' -> tx in 0..TILES - 2 && tz in 0 until TILES; 'S' -> tx in 0 until TILES && tz in 0..TILES - 2; else -> false }
}

object DoorModel {
    const val BODY_Y_MIN = DungeonFrame.DOOR_Y_MIN; const val BODY_Y_MAX = DungeonFrame.DOOR_Y_MAX; const val HALF = 1; const val BODY_SIZE = 36
    const val FALLING_BLOCK = "minecraft:barrier"; const val AIR = "minecraft:air"
    fun bodyBlock(kind: DoorKind) = when (kind) { DoorKind.WITHER, DoorKind.FAIRY -> "minecraft:coal_block"; DoorKind.BLOOD -> "minecraft:red_terracotta"; DoorKind.ENTRANCE -> "minecraft:infested_chiseled_stone_bricks"; else -> null }
    fun bodyCells(cx: Int, cz: Int): List<Pos> = buildList(BODY_SIZE) { for (y in BODY_Y_MIN..BODY_Y_MAX) for (z in cz - HALF..cz + HALF) for (x in cx - HALF..cx + HALF) add(Pos(x, y, z)) }
}
