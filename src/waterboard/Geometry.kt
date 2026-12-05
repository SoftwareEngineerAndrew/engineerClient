package com.engineerclient.waterboard

// Read from the world, not a list of known boards. 1.8's neighbour visit order depends on the room's turn.
class Geometry private constructor(
    val rotation: String,
    val open: IntArray,
    val slotCell: IntArray,
    val slotLever: IntArray,
) {
    val w = X1 - X0 + 1
    val h = Y1 - Y0 + 1
    val source = cell(15, 82)
    // ADM's colour order: purple, orange, blue, green, red.
    val outletCell = IntArray(OUTLET_X.size) { cell(OUTLET_X[it], 58) }

    // 1.8's EnumFacing.Plane.HORIZONTAL order (N, E, S, W).
    val horizontal: IntArray
    // EnumSet order (N, S, W, E): the order water spreads to the directions it picked.
    val setOrder: IntArray
    // World.notifyNeighborsOfStateChange order (W, E, down, up, N, S).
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
        // Padded by a solid ring so every neighbour exists.
        const val X0 = 4; const val X1 = 26; const val Y0 = 56; const val Y1 = 83
        const val BX0 = 5; const val BX1 = 25; const val BY0 = 57; const val BY1 = 80
        const val PLANE_Z = 26
        val OUTLET_X = intArrayOf(24, 20, 15, 10, 6)
        val COLORS = arrayOf("purple", "orange", "blue", "green", "red")
        val GATE_Z = intArrayOf(19, 18, 17, 16, 15)
        val LEVERS = arrayOf("quartz", "gold", "coal", "diamond", "emerald", "clay", "water")
        val LEVER_POS = arrayOf(intArrayOf(20, 61, 20), intArrayOf(20, 61, 15), intArrayOf(20, 61, 10), intArrayOf(10, 61, 20),
            intArrayOf(10, 61, 15), intArrayOf(10, 61, 10), intArrayOf(15, 60, 5))
        // Upper case in the board, lower case pulled back.
        const val SLOT_CHARS = "QGCDET"

        // Rows top (y=80) first: '#' solid, '.' open, a [SLOT_CHARS] letter for a lever's block.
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
            // Only the column at x=15 above the board is part of the plane's water.
            for (y in 79..81) if (c(15, y) !in open) open += c(15, y)
            return Geometry(rotation, open.toIntArray(), slots.toIntArray(), levers.toIntArray()) to inn.toBooleanArray()
        }
    }
}
