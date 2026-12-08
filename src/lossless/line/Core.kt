package adm.line

object Core {
    var tick = 0
        private set
    var server = ""
        private set
    var mode: String? = null
        private set
    val inDungeon get() = mode == "dungeon"

    fun read(tick: Int, l: Line) {
        this.tick = tick
        when (l) {
            is SessionLocation -> {
                if (l.mode == "dungeon" && l.server != server) { Dungeon.reset(); Pose.reset() }
                server = l.server!!
                mode = l.mode
            }
            is YouSense, is YouAt, is YouAtg, is YouAta, is YouLook, is YouLookd, is YouAngle -> Pose.take(l)
            is RoomPlaced, is RoomPuzzle, is DoorSeen, is DoorFloor -> Dungeon.take(l)
            else -> {}
        }
        Bus.post(l)
    }
}
