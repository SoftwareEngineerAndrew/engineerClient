package adm.line

import java.io.ByteArrayInputStream
import java.io.DataInputStream

// What Hypixel builds, as the recordings show it: room kinds and their designs, door stamps, puzzle patterns. Read by
// the encoder to match, by the log to write and read lines, by core to know what a line means.
object Catalogue {
    // A room as Hypixel builds it: its cells (tiles, 32 apart, in its own frame), and as it stands facing south.
    class Kind(val name: String, val type: String, val secrets: Int, val tiles: IntArray) {
        val w = tiles.indices.step(2).maxOf { tiles[it] } * 32 + 31
        val d = tiles.indices.step(2).maxOf { tiles[it + 1] } * 32 + 31

        // Where a tile's middle lands, in cells from the room's north-west cell, with the room turned.
        fun placed(turn: Int, tx: Int, tz: Int): Pair<Int, Int> {
            val x = 32 * tx + 15
            val z = 32 * tz + 15
            return when (turn) {
                0 -> x to z
                1 -> d - 1 - z to x
                2 -> w - 1 - x to d - 1 - z
                else -> z to w - 1 - x
            }.let { (a, b) -> a / 32 to b / 32 }
        }

        // The grid's cells (i * 6 + j) the room covers when its tile stands at (i, j); -1 for one off the grid.
        fun cells(i: Int, j: Int, tile: Int, turn: Int): IntArray {
            val (oi, oj) = placed(turn, tiles[2 * tile], tiles[2 * tile + 1])
            return IntArray(tiles.size / 2) { n ->
                val (pi, pj) = placed(turn, tiles[2 * n], tiles[2 * n + 1])
                val ci = i - oi + pi
                val cj = j - oj + pj
                if (ci in 0..5 && cj in 0..5) ci * 6 + cj else -1
            }
        }

        fun tile(tx: Int, tz: Int) = (0 until tiles.size / 2).first { tiles[2 * it] == tx && tiles[2 * it + 1] == tz }
    }

    class Group(val name: String, val at: IntArray, val patterns: List<IntArray>)

    val kinds: Array<Kind>
    val designs: IntArray
    val names = ArrayList<String>()
    val reps: Array<IntArray>
    val base = IntArray(3)
    val row: Int
    val table: ByteArray
    val doorKinds: Array<String>
    val doorKind: IntArray
    val doorProbes: IntArray
    val doorTable: ByteArray
    val floorAt: IntArray
    val puzzles = HashMap<Kind, List<Group>>()
    // how long rooms.bin, grids.bin, puzzles.txt, lines.txt, entities.txt, items.txt, heads.txt, patches.bin, gui_items.bin and skins.txt were
    val sizes: IntArray
    private val index = HashMap<String, Int>()

    init {
        val bin = res("rooms.bin")
        val puz = res("puzzles.txt")
        val countBuf = ByteArray(8192)
        fun resSize(f: String): Int = Catalogue::class.java.getResourceAsStream("/catalogue/$f")!!.use { ins ->
            var total = 0
            while (true) {
                val n = ins.read(countBuf)
                if (n < 0) break
                total += n
            }
            total
        }
        sizes = intArrayOf(
            bin.size,
            resSize("grids.bin"),
            puz.size,
            resSize("lines.txt"),
            resSize("entities.txt"),
            resSize("items.txt"),
            resSize("heads.txt"),
            resSize("patches.bin"),
            resSize("gui_items.bin"),
            resSize("skins.txt"),
        )
        val s = DataInputStream(ByteArrayInputStream(bin))
        s.skipNBytes(5)
        val types = Array(s.readUnsignedByte()) { s.readUTF() }
        kinds = Array(s.readUnsignedByte()) {
            val name = s.readUTF()
            val t = types[s.readUnsignedByte()]
            val secrets = s.readUnsignedByte().let { if (it == 255) -1 else it }
            Kind(name, t, secrets, IntArray(s.readUnsignedByte() * 2) { s.readUnsignedByte() })
        }
        kinds.forEachIndexed { n, k -> index[k.name] = n }
        designs = IntArray(s.readUnsignedShort() * 3) { s.readUnsignedByte() }
        repeat(s.readUnsignedByte()) { names += s.readUTF() }
        reps = Array(3) { IntArray(s.readUnsignedByte() * 3) { s.readUnsignedByte() } }
        var r = 0
        for (t in 0 until 3) { base[t] = r; r += reps[t].size / 3 * 4 }
        row = r
        table = ByteArray(designs.size / 3 * row).also(s::readFully)
        doorKinds = Array(s.readUnsignedByte()) { s.readUTF() }
        doorKind = IntArray(s.readUnsignedByte()) { s.readUnsignedByte() }
        doorProbes = IntArray(s.readUnsignedByte() * 3) { s.readUnsignedByte() }
        doorTable = ByteArray(doorKind.size * doorProbes.size / 3).also(s::readFully)
        floorAt = IntArray(s.readUnsignedByte() * 3) { s.readUnsignedByte() }
        for (l in String(puz).lines().filter(String::isNotBlank)) {
            val (room, name, pal, at, ps) = l.split('|')
            val k = kind(room) ?: continue
            val ids = pal.split(',').map(::nameId)
            puzzles[k] = puzzles[k].orEmpty() + Group(name, at.split(',').map(String::toInt).toIntArray(),
                ps.split(';').map { p -> IntArray(p.length) { ids[p[it].digitToInt(36)] } })
        }
    }

    fun text(f: String) = String(res(f)).lines().filter(String::isNotBlank)
    fun kind(name: String) = index[name]?.let { kinds[it] }
    fun number(k: Kind) = index[k.name]!!
    fun door(stamp: Int) = doorKinds[doorKind[stamp]]

    private fun nameId(n: String): Int = names.indexOf(n).let { if (it >= 0) it else { names += n; names.size - 1 } }
    internal fun res(f: String) = Catalogue::class.java.getResourceAsStream("/catalogue/$f")!!.use { it.readAllBytes() }
}
