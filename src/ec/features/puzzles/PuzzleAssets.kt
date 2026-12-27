package adm.ec.features.puzzles

import adm.ec.utils.Color
import adm.ec.utils.modMessage
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.toFixed
import adm.kit.Alert
import adm.kit.WorldRender
import adm.line.Dungeon
import adm.line.Pose
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.io.InputStreamReader
import kotlin.math.floor

enum class IceFillRouteMode(val displayName: String) {
    EASY("Easy"),
    WARP("Warp"),
}

enum class DraftMode(val displayName: String) {
    CHAT("Chat"),
    TITLE("Title"),
    AUTO_COMMAND("Auto Command"),
}

data class GridPoint(val x: Int, val y: Int, val z: Int)

data class BeamPairKey(val a: GridPoint, val b: GridPoint) {
    fun normalized(): BeamPairKey {
        val cmp = compareValuesBy(a, b, GridPoint::x, GridPoint::y, GridPoint::z)
        return if (cmp <= 0) this else BeamPairKey(b, a)
    }
}

data class BeamPairStats(
    val key: BeamPairKey,
    val keptBefore: Int,
    val revBefore: Int,
    val llKeptBefore: Int,
    val llRevBefore: Int,
    val keptAfter: Int,
    val revAfter: Int,
    val pWrong: Double,
)

data class CreeperBeamsTable(
    val lanterns: List<GridPoint>,
    val valid: List<BeamPairStats>,
    val wrong: List<BeamPairStats>,
    val maybe: List<BeamPairStats>,
    val decoys: List<BeamPairKey>,
)

data class BoulderStep(val clickX: Int, val clickZ: Int, val boxX: Int, val boxZ: Int)

data class IceFillData(
    val identifiers: List<List<Pair<GridPoint, GridPoint>>>,
    val easy: List<List<List<GridPoint>>>,
    val warp: List<List<List<GridPoint>>>,
)

/**
 * Loads the extracted puzzle JSON datasets from `/assets/engineerclient/puzzles/`.
 */
object PuzzleAssets {
    private const val BASE = "/assets/engineerclient/puzzles"

    val boulderSolutions: Map<String, List<BoulderStep>> by lazy { loadBoulder() }
    val quizAnswers: Map<String, List<String>> by lazy { loadQuiz() }
    val iceFill: IceFillData by lazy { loadIceFill() }
    val creeperBeams: CreeperBeamsTable by lazy { loadCreeperBeams() }

    private fun readJson(filename: String): JsonElement? {
        val stream = PuzzleAssets::class.java.getResourceAsStream("$BASE/$filename") ?: return null
        return runCatching {
            stream.use { ins -> InputStreamReader(ins, Charsets.UTF_8).use { JsonParser.parseReader(it) } }
        }.getOrNull()
    }

    private fun loadBoulder(): Map<String, List<BoulderStep>> {
        val obj = readJson("boulder-solutions.json")?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyMap()
        val out = LinkedHashMap<String, List<BoulderStep>>(obj.size())
        for ((key, value) in obj.entrySet()) {
            if (!value.isJsonArray) continue
            val steps = ArrayList<BoulderStep>()
            for (el in value.asJsonArray) {
                if (!el.isJsonArray) continue
                val a = el.asJsonArray
                if (a.size() >= 4) {
                    steps += BoulderStep(a[0].asInt, a[1].asInt, a[2].asInt, a[3].asInt)
                }
            }
            out[key] = steps
        }
        return out
    }

    private fun loadQuiz(): Map<String, List<String>> {
        val obj = readJson("quiz-answers.json")?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyMap()
        val out = LinkedHashMap<String, List<String>>(obj.size())
        for ((question, value) in obj.entrySet()) {
            if (!value.isJsonArray) continue
            val answers = ArrayList<String>()
            for (el in value.asJsonArray) {
                if (el.isJsonPrimitive) answers += el.asString
            }
            out[question] = answers
        }
        return out
    }

    private fun loadIceFill(): IceFillData {
        val root = readJson("ice-fill-floors.json")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return IceFillData(emptyList(), emptyList(), emptyList())

        fun point(el: JsonElement): GridPoint {
            val o = el.asJsonObject
            return GridPoint(o["x"].asInt, o["y"].asInt, o["z"].asInt)
        }

        val ids = ArrayList<List<Pair<GridPoint, GridPoint>>>()
        root.getAsJsonArray("identifier")?.forEach { floorEl ->
            val variants = ArrayList<Pair<GridPoint, GridPoint>>()
            floorEl.asJsonArray.forEach { pairEl ->
                val arr = pairEl.asJsonArray
                if (arr.size() >= 2) variants += point(arr[0]) to point(arr[1])
            }
            ids += variants
        }

        fun loadRoutes(key: String): List<List<List<GridPoint>>> {
            val floors = ArrayList<List<List<GridPoint>>>()
            root.getAsJsonArray(key)?.forEach { floorEl ->
                val variants = ArrayList<List<GridPoint>>()
                floorEl.asJsonArray.forEach { pathEl ->
                    val pts = ArrayList<GridPoint>()
                    pathEl.asJsonArray.forEach { pts += point(it) }
                    variants += pts
                }
                floors += variants
            }
            return floors
        }

        return IceFillData(ids, loadRoutes("easy"), loadRoutes("warp"))
    }

    private fun loadCreeperBeams(): CreeperBeamsTable {
        val root = readJson("creeper-beams-pairs.json")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return CreeperBeamsTable(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

        val lanterns = ArrayList<GridPoint>()
        root.getAsJsonArray("lanterns")?.forEach { el ->
            val a = el.asJsonArray
            if (a.size() >= 3) lanterns += GridPoint(a[0].asInt, a[1].asInt, a[2].asInt)
        }

        val decoys = ArrayList<BeamPairKey>()
        root.getAsJsonArray("decoy")?.forEach { el ->
            val a = el.asJsonArray
            if (a.size() >= 6) {
                decoys += BeamPairKey(GridPoint(a[0].asInt, a[1].asInt, a[2].asInt), GridPoint(a[3].asInt, a[4].asInt, a[5].asInt)).normalized()
            }
        }

        fun loadRows(name: String): List<BeamPairStats> {
            val out = ArrayList<BeamPairStats>()
            root.getAsJsonArray(name)?.forEach { el ->
                val a = el.asJsonArray
                if (a.size() >= 13) {
                    val key = BeamPairKey(
                        GridPoint(a[0].asInt, a[1].asInt, a[2].asInt),
                        GridPoint(a[3].asInt, a[4].asInt, a[5].asInt),
                    ).normalized()
                    out += BeamPairStats(
                        key = key,
                        keptBefore = a[6].asInt,
                        revBefore = a[7].asInt,
                        llKeptBefore = a[8].asInt,
                        llRevBefore = a[9].asInt,
                        keptAfter = a[10].asInt,
                        revAfter = a[11].asInt,
                        pWrong = a[12].asDouble,
                    )
                }
            }
            return out
        }

        return CreeperBeamsTable(
            lanterns = lanterns,
            valid = loadRows("valid"),
            wrong = loadRows("wrong"),
            maybe = loadRows("maybe"),
            decoys = decoys,
        )
    }
}

/**
 * Pure 1x1 room coordinate transform matching `adm.line.Catalogue.Kind.placed`
 * and `adm.line.Dungeon` (origin -200,-200, stride 32, interior 0..30).
 */
data class RoomFrame(val originX: Int, val originZ: Int, val turn: Int) {
    fun toWorld(rx: Int, ry: Int, rz: Int): BlockPos {
        val (wx, wz) = rotateForward(rx, rz, turn)
        return BlockPos(originX + wx, ry, originZ + wz)
    }

    fun toWorld(p: GridPoint): BlockPos = toWorld(p.x, p.y, p.z)

    fun toWorldVec(rx: Double, ry: Double, rz: Double): Vec3 {
        val (wx, wz) = rotateForwardD(rx, rz, turn)
        return Vec3(originX + wx, ry, originZ + wz)
    }

    fun toCanonical(worldX: Int, worldY: Int, worldZ: Int): GridPoint {
        val lx = worldX - originX
        val lz = worldZ - originZ
        val (cx, cz) = rotateInverse(lx, lz, turn)
        return GridPoint(cx, worldY, cz)
    }

    fun toCanonical(pos: BlockPos): GridPoint = toCanonical(pos.x, pos.y, pos.z)

    fun contains(worldX: Double, worldZ: Double): Boolean =
        worldX >= originX && worldX < originX + 32.0 && worldZ >= originZ && worldZ < originZ + 32.0

    companion object {
        private const val ORIGIN = -200
        private const val STRIDE = 32
        private const val MAX = 30

        fun fromRoom(room: Dungeon.Room?): RoomFrame? {
            if (room == null || room.cells.isEmpty()) return null
            val minI = room.cells.minOf { it / 6 }
            val minJ = room.cells.minOf { it % 6 }
            return RoomFrame(ORIGIN + minI * STRIDE, ORIGIN + minJ * STRIDE, room.turn and 3)
        }

        fun currentRoom(): Dungeon.Room? {
            val px: Double
            val pz: Double
            if (Pose.known) {
                px = Pose.x
                pz = Pose.z
            } else {
                val player = adm.ec.AdmMod.mc.player ?: return null
                px = player.x
                pz = player.z
            }
            val ci = floor((px - ORIGIN) / STRIDE).toInt()
            val cj = floor((pz - ORIGIN) / STRIDE).toInt()
            if (ci !in 0..5 || cj !in 0..5) return null
            return Dungeon.cells[ci * 6 + cj]
        }

        fun findRoom(name: String): Pair<Dungeon.Room, RoomFrame>? {
            val r = Dungeon.rooms.firstOrNull { it.kind.name.equals(name, ignoreCase = true) } ?: return null
            val f = fromRoom(r) ?: return null
            return r to f
        }

        fun rotateForward(rx: Int, rz: Int, turn: Int): Pair<Int, Int> = when (turn and 3) {
            0 -> rx to rz
            1 -> (MAX - rz) to rx
            2 -> (MAX - rx) to (MAX - rz)
            else -> rz to (MAX - rx)
        }

        fun rotateInverse(wx: Int, wz: Int, turn: Int): Pair<Int, Int> = when (turn and 3) {
            0 -> wx to wz
            1 -> wz to (MAX - wx)
            2 -> (MAX - wx) to (MAX - wz)
            else -> (MAX - wz) to wx
        }

        fun rotateForwardD(rx: Double, rz: Double, turn: Int): Pair<Double, Double> = when (turn and 3) {
            0 -> rx to rz
            1 -> (31.0 - rz) to rx
            2 -> (31.0 - rx) to (31.0 - rz)
            else -> rz to (31.0 - rx)
        }
    }
}

/**
 * Shared world render helpers wrapping Freshgineer `WorldRender.Context`.
 */
internal object PuzzleDraw {
    fun box(ctx: WorldRender.Context, box: AABB, color: Color, style: BoxStyle, depth: Boolean = true, lineWidth: Float = 2f) {
        if (color.isTransparent) return
        when (style) {
            BoxStyle.FILLED -> ctx.filledBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, color.rgba, depth)
            BoxStyle.OUTLINE -> ctx.outlineBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, color.rgba, lineWidth, depth)
            BoxStyle.FILLED_OUTLINE -> {
                val fill = color.withAlpha((color.alphaFloat * 0.42f).coerceIn(0f, 1f))
                ctx.filledBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, fill.rgba, depth)
                ctx.outlineBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, color.rgba, lineWidth, depth)
            }
        }
    }

    fun block(ctx: WorldRender.Context, pos: BlockPos, color: Color, style: BoxStyle, depth: Boolean = true, lineWidth: Float = 2f) {
        box(ctx, AABB(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(), pos.x + 1.0, pos.y + 1.0, pos.z + 1.0), color, style, depth, lineWidth)
    }

    fun tracer(ctx: WorldRender.Context, target: Vec3, color: Color, lineWidth: Float = 2f) {
        if (color.isTransparent) return
        val cam = ctx.cam
        val forward = org.joml.Vector3f(0f, 0f, -1f).rotate(ctx.state.cameraRenderState.orientation)
        val startX = cam.x + forward.x * 0.5
        val startY = cam.y + forward.y * 0.5
        val startZ = cam.z + forward.z * 0.5
        ctx.line(startX, startY, startZ, target.x, target.y, target.z, color.rgba, lineWidth, depth = false)
    }
}

/**
 * Tracks per-puzzle solve duration in milliseconds for the `Puzzle Timers` setting.
 */
class PuzzleTimerTracker {
    private val starts = HashMap<String, Long>()
    private val completed = HashSet<String>()

    fun enter(roomName: String, nowMs: Long = System.currentTimeMillis()) {
        if (roomName !in completed && roomName !in starts) {
            starts[roomName] = nowMs
        }
    }

    fun complete(roomName: String, report: Boolean, nowMs: Long = System.currentTimeMillis()): Double? {
        if (!completed.add(roomName)) return null
        val start = starts.remove(roomName) ?: return null
        val secs = ((nowMs - start).coerceAtLeast(0L)) / 1000.0
        if (report) {
            modMessage("§a$roomName §7solved in §e${secs.toFixed(2)}s§7.")
        }
        return secs
    }

    fun reset() {
        starts.clear()
        completed.clear()
    }
}

/**
 * Handles fail-reminder alerts/commands for the `Draft` & `Draft Mode` settings.
 */
object DraftReminder {
    private const val COOLDOWN_MS = 3_000L
    @Volatile private var lastRemindAtMs = 0L

    internal fun resetForTest() {
        lastRemindAtMs = 0L
    }

    fun onPuzzleFailed(enabled: Boolean, mode: DraftMode, puzzleName: String) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        if (now - lastRemindAtMs < COOLDOWN_MS) return
        lastRemindAtMs = now
        val msg = "Puzzle failed ($puzzleName) — use Architect's First Draft!"
        when (mode) {
            DraftMode.CHAT -> modMessage("§c$msg")
            DraftMode.TITLE -> Alert.title("§cPuzzle Failed!", "§eUse Architect's First Draft", 2, 40, 8)
            DraftMode.AUTO_COMMAND -> {
                modMessage("§c$msg")
                Alert.sendCommand("pc $msg")
            }
        }
    }
}
