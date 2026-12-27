package adm.features.map

import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudPhase
import adm.kit.menu.Canvas
import adm.line.Core
import adm.line.Dungeon
import adm.line.Pose
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.Identifier
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

// The map is drawn into a small texture only when core's map changes (~100 times a run), and each frame is that one
// texture and your dot: nothing per room, nothing allocated.
// Visual style credit: "bettermap" map style option inspired by BetterMap by Soopyboo32 and BetterMap contributors (github.com/BetterMap/BetterMap). Clean-room implementation.
object DungeonMap : Feature("map") {
    val style by choice("style", listOf("adm", "classic", "bettermap"))
    val showTeammates by toggle("show teammates", true)

    private const val CELL = 16
    private const val GAP = 4
    private const val PAD = 2
    const val SIZE = 6 * CELL + 5 * GAP + 2 * PAD
    private val resource = Identifier.fromNamespaceAndPath("adm", "map")
    private var image: NativeImage? = null
    private var texture: DynamicTexture? = null
    private var drawn = -1
    private var drawnMapVer = -1

    private val rooms = mapOf(
        "normal" to 0xFF6B3A11, "rare" to 0xFF6B3A11, "puzzle" to 0xFF75289F, "trap" to 0xFFD87F33, "yellow" to 0xFFE5E533,
        "blood" to 0xFFFF0000, "entrance" to 0xFF148500, "fairy" to 0xFFF27FA5,
    ).mapValues { it.value.toInt() }
    private val doors = mapOf("wither" to 0xFF000000, "blood" to 0xFFFF0000, "blood-open" to 0xFFFF0000, "entrance" to 0xFF148500)
        .mapValues { it.value.toInt() }
    private const val DOOR = 0xFF6B3A11.toInt()

    init {
        hudElement(
            id = "map",
            label = "Map",
            phase = HudPhase.CLEAR,
            x = 190,
            y = 20,
            enabledWhen = { !ecOn("dungeon map") },
            stateHash = {
                if (!Core.inDungeon || Dungeon.rooms.isEmpty()) 0L
                else if (!Pose.known || Pose.x + 200 !in 0.0..192.0 || Pose.z + 200 !in 0.0..192.0) 0L
                else (Dungeon.changes.toLong() + 1L) * 31L + adm.ec.features.map.DungeonMapItemTracker.version
            },
            live = ::drawLive,
        ) { c, example ->
            if (example) drawExample(c)
            SIZE to SIZE
        }
    }

    private fun drawLive(g: GuiGraphicsExtractor, hud: HudElement) {
        if (!Core.inDungeon || Dungeon.rooms.isEmpty()) return
        if (!Pose.known || Pose.x + 200 !in 0.0..192.0 || Pose.z + 200 !in 0.0..192.0) return
        val mapVer = adm.ec.features.map.DungeonMapItemTracker.version
        if (drawn != Dungeon.changes || drawnMapVer != mapVer) bake()
        g.pose().pushMatrix()
        g.pose().translate(hud.x.toFloat(), hud.y.toFloat())
        g.pose().scale(hud.scale, hud.scale)
        g.blit(RenderPipelines.GUI_TEXTURED, resource, 0, 0, 0f, 0f, SIZE, SIZE, SIZE, SIZE)
        if (showTeammates) {
            val level = Minecraft.getInstance().level
            val self = Minecraft.getInstance().player
            if (level != null) {
                for (mate in level.players()) {
                    if (mate === self) continue
                    if (mate.uuid.version() != 4 || adm.line.DungeonParty.find(mate.gameProfile.name) == null) continue
                    if (mate.x + 200 !in 0.0..192.0 || mate.z + 200 !in 0.0..192.0) continue
                    val mx = at(mate.x)
                    val mz = at(mate.z)
                    g.fill(mx - 1, mz - 1, mx + 2, mz + 2, 0xFF55FFFF.toInt())
                }
            }
        }
        val px = at(Pose.x)
        val pz = at(Pose.z)
        g.fill(px - 1, pz - 1, px + 2, pz + 2, -1)
        if (!Pose.yaw.isNaN()) {
            val r = Math.toRadians(Pose.yaw.toDouble())
            for (k in 2..4) {
                val ax = px + Math.round(-sin(r) * k).toInt()
                val az = pz + Math.round(cos(r) * k).toInt()
                g.fill(ax, az, ax + 1, az + 1, -1)
            }
        }
        g.pose().popMatrix()
    }

    private fun drawExample(c: Canvas) {
        c.fill(0, 0, SIZE, SIZE, 0x80000000.toInt())
        fun cell(i: Int, j: Int, col: Int) {
            val x = PAD + i * (CELL + GAP)
            val z = PAD + j * (CELL + GAP)
            c.fill(x, z, x + CELL, z + CELL, col)
        }
        fun hDoor(i: Int, j: Int, col: Int) {
            val x = PAD + i * (CELL + GAP) + CELL
            val z = PAD + j * (CELL + GAP) + 6
            c.fill(x, z, x + GAP, z + 4, col)
        }
        fun vDoor(i: Int, j: Int, col: Int) {
            val x = PAD + i * (CELL + GAP) + 6
            val z = PAD + j * (CELL + GAP) + CELL
            c.fill(x, z, x + 4, z + GAP, col)
        }
        val norm = rooms.getValue("normal")
        cell(1, 0, rooms.getValue("entrance"))
        vDoor(1, 0, doors.getValue("entrance"))
        cell(1, 1, norm); cell(2, 1, norm); c.fill(PAD + CELL + GAP + CELL, PAD + CELL + GAP, PAD + 2 * (CELL + GAP), PAD + 2 * CELL + GAP, norm)
        cell(3, 1, rooms.getValue("puzzle")); hDoor(2, 1, DOOR)
        vDoor(2, 1, doors.getValue("wither"))
        cell(2, 2, rooms.getValue("fairy"))
        hDoor(2, 2, doors.getValue("wither"))
        cell(3, 2, norm); cell(3, 3, rooms.getValue("trap")); vDoor(3, 2, DOOR)
        vDoor(2, 2, doors.getValue("blood"))
        cell(2, 3, rooms.getValue("blood"))
        cell(1, 2, rooms.getValue("yellow")); hDoor(1, 2, DOOR)
        // Player dot in fairy room
        val px = PAD + 2 * (CELL + GAP) + 8
        val pz = PAD + 2 * (CELL + GAP) + 8
        c.fill(px - 1, pz - 1, px + 2, pz + 2, -1)
    }

    // A block coordinate to the map's pixels: a cell's 31 blocks across its 16, the block between cells across the gap.
    private fun at(v: Double): Int {
        val b = v + 200
        val c = floor(b / 32).toInt().coerceIn(0, 5)
        return PAD + c * (CELL + GAP) + (minOf(b - 32 * c, 31.0) * CELL / 31).toInt()
    }

    private fun bake() {
        val img = image ?: NativeImage(SIZE, SIZE, true).also {
            image = it
            texture = DynamicTexture({ "adm map" }, it).also { t -> Minecraft.getInstance().textureManager.register(resource, t) }
        }
        paint(img)
        texture!!.upload()
        drawn = Dungeon.changes
        drawnMapVer = adm.ec.features.map.DungeonMapItemTracker.version
    }

    fun paint(img: NativeImage) {
        img.fillRect(0, 0, SIZE, SIZE, 0x80000000.toInt())
        val cells = Dungeon.cells
        val tracker = adm.ec.features.map.DungeonMapItemTracker
        val hasMap = tracker.hasMapData
        val opened = BooleanArray(36)
        for (r in Dungeon.rooms) {
            val isEntrance = r.kind.type.equals("entrance", ignoreCase = true)
            if (!isEntrance && !(hasMap && tracker.isRoomExplored(r.cells))) continue
            val c = rooms[r.kind.type] ?: DOOR
            for (n in r.cells) {
                if (n in 0..35) opened[n] = true
                val i = n / 6
                val j = n % 6
                val x = PAD + i * (CELL + GAP)
                val z = PAD + j * (CELL + GAP)
                img.fillRect(x, z, CELL, CELL, c)
                val east = i < 5 && cells[n + 6] === r
                val south = j < 5 && cells[n + 1] === r
                if (east) img.fillRect(x + CELL, z, GAP, CELL, c)
                if (south) img.fillRect(x, z + CELL, CELL, GAP, c)
                if (east && south && cells[n + 7] === r) img.fillRect(x + CELL, z + CELL, GAP, GAP, c)
            }
        }
        if (hasMap) {
            for (n in 0 until 36) {
                if (opened[n] || !tracker.isCellOnMap(n) || tracker.isCellExplored(n)) continue
                val x = PAD + (n / 6) * (CELL + GAP)
                val z = PAD + (n % 6) * (CELL + GAP)
                img.fillRect(x, z, CELL, CELL, 0xFF3A3A44.toInt())
            }
        }
        for (e in 0 until 72) {
            val kind = Dungeon.door(e) ?: continue
            val n = e / 2
            val i = n / 6
            val j = n % 6
            val isEast = (e % 2) != 0
            val ni = if (isEast) i + 1 else i
            val nj = if (isEast) j else j + 1
            val neighbor = if (ni in 0..5 && nj in 0..5) ni * 6 + nj else -1
            if (!opened[n] && (neighbor < 0 || !opened[neighbor])) continue
            val x = PAD + i * (CELL + GAP)
            val z = PAD + j * (CELL + GAP)
            val c = doors[kind] ?: DOOR
            if (!isEast) img.fillRect(x + 6, z + CELL, 4, GAP, c) else img.fillRect(x + CELL, z + 6, GAP, 4, c)
        }
    }
}
