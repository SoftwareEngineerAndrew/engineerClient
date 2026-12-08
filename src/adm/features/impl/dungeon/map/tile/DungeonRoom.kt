package com.adm.features.impl.dungeon.map.tile

import com.adm.AdmMod.mc
import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints
import com.adm.features.impl.dungeon.map.RoomLabel
import com.adm.utils.*
import com.google.gson.annotations.SerializedName
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.*
import net.minecraft.world.phys.AABB

@ConsistentCopyVisibility
data class RoomData private constructor(
    val name: String, val type: RoomType, val shape: RoomShape, val cores: List<Int>,
    val crypts: Int, val maxSecrets: Int, val trappedChests: Int,
) {
    companion object {
        private val byCore by lazy {
            HashMap<Int, RoomData>(1024).also { index ->
                JsonResourceLoader.loadJson<ArrayList<RoomData>>(Identifier.fromNamespaceAndPath("engineerclient", "rooms.json"))?.forEach { r -> for (c in r.cores) index[c] = r }
            }
        }
        fun preload() { byCore }
        fun getRoomData(core: Int): RoomData? = byCore[core]
    }
}

enum class RoomType(val mapColor: Byte) {
    ENTRANCE(30), FAIRY(82), NORMAL(63), RARE(63), BLOOD(18), CHAMPION(74), UNKNOWN(85), PUZZLE(66), TRAP(62), UNDISCOVERED(-1);
    companion object {
        private val byColor = arrayOfNulls<RoomType>(256).also { t -> for (e in entries) t[e.mapColor.toInt() and 0xFF] = e }
        fun fromMapColor(color: Byte): RoomType? = byColor[color.toInt() and 0xFF]
    }
}

enum class RoomShape(val tileAmount: Int) {
    @SerializedName("L") L(3), @SerializedName("1x1") OneByOne(1), @SerializedName("1x2") TwoByOne(2),
    @SerializedName("1x3") ThreeByOne(3), @SerializedName("1x4") FourByOne(4), @SerializedName("2x2") TwoByTwo(4);
}
enum class RoomRotation(val dx: Int, val dz: Int) { NORTH(15, 15), SOUTH(-15, -15), WEST(15, -15), EAST(-15, 15) }
data class DungeonTile(val position: IVec2, var room: DungeonRoom? = null)
enum class MapCheckmark {
    NONE, WHITE, GREEN, RED, QUESTION_MARK, UNDISCOVERED;
    companion object { fun fromMapColor(color: Byte) = when (color.toInt()) { 30 -> GREEN; 34 -> WHITE; 18 -> RED; 119 -> QUESTION_MARK; else -> null } }
}

class DungeonDoor(val position: IVec2, val rotation: DoorRotation, var type: DoorType, var color: Color) {
    val originTileIndex = position.z * 6 + position.x
    val destinationTileIndex = originTileIndex + rotation.offset.z * 6 + rotation.offset.x
    val worldX = position.x * 32 - 185 + rotation.offset.x * 16
    val worldZ = position.z * 32 - 185 + rotation.offset.z * 16
}
enum class DoorType {
    Normal, Wither, Blood, Fairy;
    companion object { fun fromColor(color: Byte) = when (color) { 119.toByte() -> Wither; RoomType.BLOOD.mapColor -> Blood; RoomType.FAIRY.mapColor -> Fairy; else -> Normal } }
}
enum class DoorRotation(val offset: IVec2) { Horizontal(IVec2(1, 0)), Vertical(IVec2(0, 1)) }

class DungeonRoom(var type: RoomType, initialPosition: IVec2, var data: RoomData? = null) {
    val tiles: ArrayList<IVec2> = ArrayList(4); var topLeft: IVec2 = initialPosition
    var rotation: RoomRotation? = null; set(value) { field = value; placeCenter() }
    var shape: RoomShape = RoomShape.OneByOne; var walkedInto = false; var clayPos: BlockPos? = null; var highestBlock: Int? = null
    @Transient var waypoints: MutableSet<DungeonWaypoints.DungeonWaypoint> = mutableSetOf()
    var checkmark: MapCheckmark = MapCheckmark.UNDISCOVERED; var isKnown1x1 = false; var mapSeen = false
    var center: IVec2? = null; private set; var foundSecrets: Int? = null; var playerWalkedInto = false
    @Transient internal var label: RoomLabel? = null
    val isViewable get() = walkedInto || checkmark != MapCheckmark.UNDISCOVERED
    val shouldShowName get() = walkedInto || playerWalkedInto
    val name get() = data?.name

    fun addSegment(segment: DungeonTile) {
        val pos = segment.position; if (pos in tiles) return; tiles.add(pos)
        var minX = pos.x; var minZ = pos.z; for (t in tiles) { minX = minOf(minX, t.x); minZ = minOf(minZ, t.z) }
        topLeft = IVec2(minX, minZ); highestBlock?.let { if (tiles.size == data?.shape?.tileAmount) inferLayout(it) }; placeCenter()
    }
    fun inferLayoutFromMap() {
        if (tiles.isEmpty()) return; var minX = Int.MAX_VALUE; var minZ = Int.MAX_VALUE; var maxX = Int.MIN_VALUE; var maxZ = Int.MIN_VALUE
        for (t in tiles) { minX = minOf(minX, t.x); maxX = maxOf(maxX, t.x); minZ = minOf(minZ, t.z); maxZ = maxOf(maxZ, t.z) }
        val sq = maxX - minX == 1 && maxZ - minZ == 1
        shape = when (tiles.size) { 2 -> RoomShape.TwoByOne; 3 -> if (sq) RoomShape.L else RoomShape.ThreeByOne; 4 -> if (sq) RoomShape.TwoByTwo else RoomShape.FourByOne; else -> RoomShape.OneByOne }
        orientation()?.let { rotation = it }
    }
    fun inferLayout(highestBlock: Int) {
        val known = data ?: return; if (fairyLayout(highestBlock)) return; shape = known.shape; if (shape == RoomShape.OneByOne) { get1x1Rotation(); return }
        val rot = orientation(); val clay = rot?.let { claySpot(it, highestBlock) }
        if (rot == null || clay == null) modMessage("Failed to resolve geometry for ${data?.name ?: type} at $topLeft with tiles $tiles") else { rotation = rot; clayPos = clay }
    }
    fun get1x1Rotation(): Boolean {
        if (shape != RoomShape.OneByOne) return false; val y = highestBlock ?: return false; if (fairyLayout(y)) return true
        val level = mc.level ?: return false; val bx = topLeft.x * 32 - 185; val bz = topLeft.z * 32 - 185; val probe = BlockPos.MutableBlockPos()
        for (rot in RoomRotation.entries) { probe.set(bx + rot.dx, y, bz + rot.dz); if (level.getBlockState(probe).block === blueClay) { rotation = rot; clayPos = probe.immutable(); return true } }
        return false
    }
    fun getRelativeCoords(pos: BlockPos) = clayPos?.let { c -> rotation?.let { pos.subtract(c.atY(0)).rotateToNorth(it) } } ?: BlockPos.ZERO
    fun getRealCoords(pos: BlockPos) = clayPos?.let { c -> rotation?.let { pos.rotateAroundNorth(it).offset(c.x, 0, c.z) } } ?: BlockPos.ZERO
    fun getRelativeAABB(aabb: AABB) = rotation?.let { r -> AABB(aabb.minPosition.add(-0.5, -0.5, -0.5).rotateToNorth(r).add(0.5, 0.5, 0.5), aabb.maxPosition.add(-0.5, -0.5, -0.5).rotateToNorth(r).add(0.5, 0.5, 0.5)) } ?: aabb
    fun getRealAABB(aabb: AABB) = rotation?.let { r -> AABB(aabb.maxPosition.add(-0.5, -0.5, -0.5).rotateAroundNorth(r).add(0.5, 0.5, 0.5), aabb.minPosition.add(-0.5, -0.5, -0.5).rotateAroundNorth(r).add(0.5, 0.5, 0.5)) } ?: aabb
    private fun placeCenter() {
        val rot = rotation ?: return run { cornerTile(true)?.let { center = IVec2(it.x * 20 + 8, it.z * 20 + 8) } }
        var dx = 0; var dz = 0
        when (shape) { RoomShape.OneByOne -> {}; RoomShape.TwoByTwo -> { dx = 10; dz = 10 }; RoomShape.L -> { dx = 10; dz = if (rot == RoomRotation.NORTH || rot == RoomRotation.WEST) 0 else 20 }; else -> if (rot == RoomRotation.SOUTH) dx = (shape.tileAmount - 1) * 10 else dz = (shape.tileAmount - 1) * 10 }
        center = IVec2(topLeft.x * 20 + 8 + dx, topLeft.z * 20 + 8 + dz)
    }
    private fun cornerTile(lowest: Boolean): IVec2? { if (tiles.isEmpty()) return null; var best = tiles[0]; for (i in 1 until tiles.size) { val t = tiles[i]; if (if (lowest) t.sortKey < best.sortKey else t.sortKey > best.sortKey) best = t }; return best }
    private fun orientation(): RoomRotation? {
        val far = cornerTile(false) ?: return null; if (shape != RoomShape.L) return if (topLeft.x == far.x) RoomRotation.WEST else RoomRotation.SOUTH
        val mid = tiles.firstOrNull { it != topLeft && it != far } ?: return null
        return when { topLeft.x == far.x -> RoomRotation.EAST; topLeft.z == far.z -> RoomRotation.WEST; mid.x == topLeft.x -> RoomRotation.SOUTH; else -> RoomRotation.NORTH }
    }
    private fun claySpot(rot: RoomRotation, y: Int): BlockPos? {
        val far = cornerTile(false) ?: return null; val left = topLeft.x * 32 - 185; val top = topLeft.z * 32 - 185
        if (shape != RoomShape.L) return BlockPos(left + if (rot == RoomRotation.WEST) 15 else -15, y, top - 15)
        val mid = tiles.firstOrNull { it != topLeft && it != far } ?: return null; val right = far.x * 32 - 185; val bottom = far.z * 32 - 185
        return when (rot) { RoomRotation.EAST -> BlockPos(mid.x * 32 - 200, y, top + 15); RoomRotation.WEST -> BlockPos(right + 15, y, bottom - 15); RoomRotation.SOUTH -> BlockPos(left - 15, y, top - 15); RoomRotation.NORTH -> BlockPos(right + 15, y, bottom + 15) }
    }
    private fun fairyLayout(y: Int) = if (data?.name != "Fairy") false else { clayPos = BlockPos(topLeft.x * 32 - 185 + RoomRotation.SOUTH.dx, y, topLeft.z * 32 - 185 + RoomRotation.SOUTH.dz); rotation = RoomRotation.SOUTH; true }
    private companion object { val blueClay: Block by lazy { Blocks.DYED_TERRACOTTA.pick(DyeColor.BLUE) } }
}
