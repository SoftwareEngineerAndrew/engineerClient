package com.engineerclient.dungeonpack.pack

import java.nio.file.Path

// No MC deps: whole pack package runs in headless unit tests.

// world tile (tx,tz) 0..5, or canonical room tile (ix,iz)
data class Tile(val x: Int, val z: Int)

// rooms pack: canonical room-frame (x,z), absolute y
data class Pos(val x: Int, val y: Int, val z: Int)

// ADM rotation words. q = CW quarter turns from canonical SOUTH frame (rooms pack placement law, FORMAT-rooms 4.1).
enum class Rot(val q: Int) {
    SOUTH(0), WEST(1), NORTH(2), EAST(3);

    companion object {
        fun fromWord(word: String?): Rot? = word?.let { w -> entries.firstOrNull { it.name.equals(w, ignoreCase = true) } }
    }
}

// FORMAT-layouts 6.1 final door kind. FAIRY = free wither door into Fairy room (no key, no chat line).
enum class DoorKind {
    NONE, NORMAL, WITHER, BLOOD, ENTRANCE, FAIRY, UNKNOWN;

    val connected: Boolean get() = this != NONE && this != UNKNOWN

    companion object {
        fun fromWord(w: String?): DoorKind = entries.firstOrNull { it.name.equals(w, ignoreCase = true) } ?: UNKNOWN
    }
}

// Loaders run off-thread + in tests: never throw or chat; report lines here, caller shows them.
class PackReport {
    private val lines = ArrayList<Line>()

    class Line(val level: Level, val text: String)
    enum class Level { INFO, WARNING, ERROR }

    @Synchronized fun info(text: String) { lines += Line(Level.INFO, text) }
    @Synchronized fun warn(text: String) { lines += Line(Level.WARNING, text) }
    @Synchronized fun error(text: String) { lines += Line(Level.ERROR, text) }

    @Synchronized fun all(): List<Line> = lines.toList()
    @Synchronized fun errors(): List<String> = lines.filter { it.level == Level.ERROR }.map { it.text }
    @Synchronized fun warnings(): List<String> = lines.filter { it.level == Level.WARNING }.map { it.text }
}

// Packs bundled in jar; copy in packs folder overrides per file. Rooms library = 2 files.
object PackFiles {
    const val ROOMS_INDEX = "rooms.index.json.gz"
    const val ROOMS_BLOCKS = "rooms.blocks.bin"
    const val MOBS = "mobs.json.gz"
    const val TRAPS = "traps.json"

    val BUNDLED: List<String> = listOf(ROOMS_INDEX, ROOMS_BLOCKS, MOBS, TRAPS)

    const val RESOURCE_ROOT = "assets/engineerclient/dungeonpack/packs"

    // <gameDir>/config/engineerclient/ads/packs-bundled/<content hash>/
    fun cacheRootFor(packsDir: Path): Path = packsDir.resolveSibling("packs-bundled")

    fun dirFor(gameDir: Path): Path = gameDir.resolve("config").resolve("engineerclient").resolve("ads").resolve("packs")

    // game runtime only; tests pass a folder to loaders directly
    fun defaultDir(): Path = dirFor(net.fabricmc.loader.api.FabricLoader.getInstance().gameDir)
}

// malformed file; loaders catch -> PackReport line
class PackFormatException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
