package com.engineerclient.waterboard

// one Water Board plane in room coords (ADM frame, DungeonRoom.getRealCoords): open cells, lever-driven slots + their lever, outlets,
// inlet; plus 1.8 neighbour visit orders (depend on room turn). parsed from world rows, not a known-board list
class Geometry private constructor(
    val rotation: String,
    val open: IntArray, // water-able cells w/o block: board air, inlet column, channel, outlet pits
    val slotCell: IntArray,
    val slotLever: IntArray, // per slot: index into LEVERS
) {
    val w = X1 - X0 + 1
    val h = Y1 - Y0 + 1
    val source = cell(15, 82)
    // outlet pits, ADM colour order: purple, orange, blue, green, red
    val outletCell = IntArray(OUTLET_X.size) { cell(OUTLET_X[it], 58) }

    // 1.8 EnumFacing.Plane.HORIZONTAL order (N,E,S,W) as cell offsets on board axis (+1 = room +x)
    val horizontal: IntArray
    // EnumSet order (N,S,W,E): order water spreads to chosen dirs
    val setOrder: IntArray
    // World.notifyNeighborsOfStateChange order (W,E,down,up,N,S), board's 4
    val notifyOrder: IntArray

    init {
        val plus = when (rotation) { "NORTH" -> 'W'; "WEST" -> 'S'; "SOUTH" -> 'E'; "EAST" -> 'N'; else -> error("rotation $rotation") }
        val minus = mapOf('N' to 'S', 'S' to 'N', 'E' to 'W', 'W' to 'E')[plus]!!
        fun rel(f: Char): Int? = if (f == plus) 1 else if (f == minus) -1 else null
        horizontal = "NESW".mapNotNull { rel(it) }.toIntArray()
        setOrder = "NSWE".mapNotNull { rel(it) }.toIntArray()
        notifyOrder = "WEDUNS".mapNotNull { f -> when (f) { 'D' -> -w; 'U' -> w; else -> rel(f) } }.toIntArray()
    }

    fun cell(x: Int, y: Int): Int = (y - Y0) * w + (x - X0)
    fun x(c: Int): Int = c % w + X0
    fun y(c: Int): Int = c / w + Y0
    fun slotAt(c: Int): Int = slotCell.indexOf(c)

    fun turned(rot: String) = Geometry(rot, open, slotCell, slotLever)

    companion object {
        // X0..Y1: plane padded w/ solid ring (every neighbour exists); BX/BY: board proper x5..25 (walls at ends) y57..80
        const val X0 = 4; const val X1 = 26; const val Y0 = 56; const val Y1 = 83
        const val BX0 = 5; const val BX1 = 25; const val BY0 = 57; const val BY1 = 80
        const val PLANE_Z = 26
        val OUTLET_X = intArrayOf(24, 20, 15, 10, 6)
        val COLORS = arrayOf("purple", "orange", "blue", "green", "red")
        // gate wool by colour at (15, 56, z)
        val GATE_Z = intArrayOf(19, 18, 17, 16, 15)
        val LEVERS = arrayOf("quartz", "gold", "coal", "diamond", "emerald", "clay", "water")
        val LEVER_POS = arrayOf(intArrayOf(20, 61, 20), intArrayOf(20, 61, 15), intArrayOf(20, 61, 10), intArrayOf(10, 61, 20),
            intArrayOf(10, 61, 15), intArrayOf(10, 61, 10), intArrayOf(15, 60, 5))
        // upper = slot in board, lower = pulled back
        const val SLOT_CHARS = "QGCDET"

        // rows top (y80) first, x5..25: '#' solid, '.' open, SLOT_CHARS letter = lever block. returns geometry + slots in
        fun parse(rows: List<String>, rotation: String): Pair<Geometry, BooleanArray> {
            require(rows.size == BY1 - BY0 + 1 && rows.all { it.length == BX1 - BX0 + 1 }) { "board rows" }
            val w = X1 - X0 + 1
            fun c(x: Int, y: Int) = (y - Y0) * w + (x - X0)
            val open = ArrayList<Int>(); val slots = ArrayList<Int>(); val levers = ArrayList<Int>(); val inn = ArrayList<Boolean>()
            for ((i, row) in rows.withIndex()) {
                val y = BY1 - i
                for ((j, ch) in row.withIndex()) {
                    val x = BX0 + j
                    when {
                        ch == '.' -> if (y <= 78 || x == 15) open += c(x, y)
                        ch.uppercaseChar() in SLOT_CHARS -> { slots += c(x, y); levers += SLOT_CHARS.indexOf(ch.uppercaseChar()); inn += ch.isUpperCase() }
                    }
                }
            }
            // inlet: only x=15 column above board is plane water
            for (y in 79..81) if (c(15, y) !in open) open += c(15, y)
            return Geometry(rotation, open.toIntArray(), slots.toIntArray(), levers.toIntArray()) to inn.toBooleanArray()
        }
    }
}
