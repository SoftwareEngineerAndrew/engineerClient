package com.adm.features.impl.render

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.*
import com.engineerclient.misc.Zpew
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.core.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.game.*
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.Pose
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.piston.PistonHeadBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.*
import kotlin.math.*

object Etherwarp : Module(name = "Etherwarp", description = "Provides configurable visual feedback for Etherwarp.") {
    private val render by BooleanSetting("Show Guess", true, desc = "Shows where Etherwarp will take you.")
    private val color by ColorSetting("Success Color", Colors.MINECRAFT_GREEN, desc = "Color of the box.").withDependency { render }
    private val renderFail by BooleanSetting("Show when failed", true, desc = "Shows the box even when the guess failed.").withDependency { render }
    private val failColor by ColorSetting("Fail Color", Colors.MINECRAFT_RED, desc = "Color of the box if guess failed.").withDependency { renderFail }
    private val renderStyle by SelectorSetting("Box Style", BoxStyle.FILLED_OUTLINE, desc = "Style of the box.").withDependency { render }
    private val fillOpacity by NumberSetting("Fill Opacity", 50, 0..100, 5, desc = "Opacity of the box fill.", unit = "%").withDependency { render && renderStyle != BoxStyle.OUTLINE }
    private val outlineOpacity by NumberSetting("Outline Opacity", 100, 0..100, 5, desc = "Opacity of the box outline.", unit = "%").withDependency { render && renderStyle != BoxStyle.FILLED }
    private val outlineThickness by NumberSetting("Outline Thickness", 3f, 0.5..10.0, 0.5, desc = "Width of the box outline.").withDependency { render && renderStyle != BoxStyle.FILLED }
    private val useServerPosition by BooleanSetting("Use Server Position", false, desc = "Casts from the last position and look sent to the server.").withDependency { render }
    private val fullBlock by BooleanSetting("Full Block", false, desc = "Renders the the 1x1x1 block instead of it's actual size.").withDependency { render }
    private val depth by BooleanSetting("Depth", false, desc = "Renders the box through walls.").withDependency { render }
    private val dropdown by DropdownSetting("Sounds", desc = "Shows settings for playing a custom sound when you etherwarp.")
    private val sounds by BooleanSetting("Custom Sounds", false, desc = "Plays the selected custom sound when you etherwarp.").withDependency { dropdown }
    private val soundSettings = createSoundSettings("Etherwarp Sound", "entity.experience_orb.pickup") { sounds && dropdown }

    private var etherPos: EtherPos? = null; private var cachedTick = Long.MIN_VALUE; private var cachedFlags = -1
    private var cachedX = Double.NaN; private var cachedY = Double.NaN; private var cachedZ = Double.NaN
    private var cachedYaw = Float.NaN; private var cachedPitch = Float.NaN; private var cachedDist = Double.NaN
    private var cachedBox: AABB? = null; private var cachedFilledBox: AABB? = null
    private var cachedItem: ItemStack? = null; private var cachedDistance: Double? = null; private var cachedConduit = false
    private val blockFlags by lazy { IntArray(Block.BLOCK_STATE_REGISTRY.size()) }

    init {
        // First listener must stay onReceive<ClientboundSoundPacket> (EtherSoundCoreMixin targets Etherwarp$1).
        onReceive<ClientboundSoundPacket> { if (sounds && sound.value() == SoundEvents.ENDER_DRAGON_HURT && volume == 1f && pitch == 0.53968257f) { playSoundSettings(soundSettings()); it.cancel() } }
        on<RenderExtractEvent>(EventPriority.LOW) {
            if (mc.gui.screen() != null || !render) return@on; val p = mc.player ?: return@on
            if (cachedItem !== p.mainHandItem) { cachedItem = p.mainHandItem; val d = cachedItem!!.isEtherwarpItem(); cachedDistance = d?.let(::getEtherwarpDistance); cachedConduit = d?.itemId == "ETHERWARP_CONDUIT" }
            val dist = cachedDistance ?: return@on; if (!p.isShiftKeyDown && !cachedConduit) return@on
            val tick = mc.level?.gameTime ?: 0L; val srv = useServerPosition; val cam = if (srv) Zpew.cameraPos() else null
            val px = if (srv) (cam?.x ?: p.xLast) else p.x; val py = if (srv) (cam?.y ?: p.yLast) else p.y; val pz = if (srv) (cam?.z ?: p.zLast) else p.z
            val shift = p.lastSentInput.shift(); val fb = fullBlock; val flags = (if (shift) 1 else 0) or (if (srv) 2 else 0) or (if (fb) 4 else 0)
            if (tick != cachedTick || px != cachedX || py != cachedY || pz != cachedZ || p.yRot != cachedYaw || p.xRot != cachedPitch || flags != cachedFlags || dist != cachedDist || etherPos == null) {
                etherPos = if (srv) castEther(Vec3(px, py, pz), dist, false, true, shift, p.lookAngle) else getEtherPos(p.position(), dist, etherWarp = true)
                val pos = etherPos!!.pos; cachedBox = if (pos == null) null else if (fb) AABB(pos) else pos.getBlockBounds()?.move(pos) ?: AABB(pos)
                cachedFilledBox = cachedBox?.inflate(0.00005); cachedTick = tick; cachedX = px; cachedY = py; cachedZ = pz; cachedYaw = p.yRot; cachedPitch = p.xRot; cachedFlags = flags; cachedDist = dist
            }
            val ep = etherPos!!; val box = cachedBox ?: return@on; if (!ep.succeeded && !renderFail) return@on
            val rgb = (if (ep.succeeded) color else failColor).rgba and 0x00FFFFFF
            if (renderStyle != BoxStyle.OUTLINE) drawFilledBox(cachedFilledBox!!, rgb or ((fillOpacity * 255 / 100) shl 24), depth)
            if (renderStyle != BoxStyle.FILLED) drawWireFrameBox(box, rgb or ((outlineOpacity * 255 / 100) shl 24), outlineThickness, depth)
        }
        on<InputEvent> {
            if (key.type != InputConstants.Type.MOUSE || key.value != InputConstants.MOUSE_BUTTON_RIGHT || !LocationUtils.isCurrentArea(Island.SinglePlayer)) return@on
            if (cachedDistance == null || (mc.player?.isShiftKeyDown == false && !cachedConduit)) return@on
            etherPos?.pos?.takeIf { etherPos?.succeeded != false }?.let {
                val p = mc.player ?: return@let
                p.connection?.send(ServerboundMovePlayerPacket.PosRot(it.x + 0.5, it.y + 1.05, it.z + 0.5, p.yRot, p.xRot, false, false))
                p.setPos(it.x + 0.5, it.y + 1.05, it.z + 0.5); p.setDeltaMovement(0.0, 0.0, 0.0)
                if (sounds) playSoundSettings(soundSettings()) else playSoundAtPlayer(SoundEvents.ENDER_DRAGON_HURT, pitch = 0.53968257f)
            }
        }
    }

    data class EtherPos(val succeeded: Boolean, val pos: BlockPos?, val state: BlockState?) { companion object { val NONE = EtherPos(false, null, null) } }
    fun getEtherwarpDistance(data: CompoundTag) = 57.0 + data.getInt("tuned_transmission").orElse(0)
    fun getEtherPos(position: Vec3?, distance: Double, returnEnd: Boolean = false, etherWarp: Boolean = false, sneaking: Boolean = mc.player?.lastSentInput?.shift() == true): EtherPos =
        castEther(position, distance, returnEnd, etherWarp, sneaking, mc.player?.lookAngle ?: return EtherPos.NONE)

    private fun castEther(position: Vec3?, distance: Double, returnEnd: Boolean, etherWarp: Boolean, sneaking: Boolean, look: Vec3): EtherPos {
        val p = mc.player ?: return EtherPos.NONE; if (position == null) return EtherPos.NONE
        val fy = position.y + if (p.pose == Pose.SWIMMING) 0.4 else if (sneaking) 1.27 else 1.62
        val tx = position.x + look.x * distance; val ty = fy + look.y * distance; val tz = position.z + look.z * distance
        val hit = traverseVoxels(position.x, fy, position.z, tx, ty, tz, etherWarp)
        return if (hit === EtherPos.NONE && returnEnd) EtherPos(true, BlockPos.containing(tx, ty, tz), null) else hit
    }

    private fun traverseVoxels(fx: Double, fy: Double, fz: Double, tx: Double, ty: Double, tz: Double, ew: Boolean): EtherPos {
        val level = mc.level ?: return EtherPos.NONE
        var x = floor(fx).toInt(); var y = floor(fy).toInt(); var z = floor(fz).toInt()
        val sx = sign(tx - fx).toInt(); val sy = sign(ty - fy).toInt(); val sz = sign(tz - fz).toInt()
        val dx = abs(1.0 / (tx - fx)); val dy = abs(1.0 / (ty - fy)); val dz = abs(1.0 / (tz - fz))
        var nx = (if (sx < 0) fx - x else x + 1 - fx) * dx; var ny = (if (sy < 0) fy - y else y + 1 - fy) * dy; var nz = (if (sz < 0) fz - z else z + 1 - fz) * dz
        var left = abs(floor(tx).toInt() - x) + abs(floor(ty).toInt() - y) + abs(floor(tz).toInt() - z); val c = BlockPos.MutableBlockPos()
        while (true) {
            val chunk = level.chunkSource.getChunkNow(x shr 4, z shr 4) ?: return EtherPos.NONE
            val st = chunk.getBlockState(c.set(x, y, z)); val fl = flagsOf(st)
            if (if (ew) fl and 2 == 0 else fl and 1 == 0) {
                val hit = c.immutable(); if (fl and 2 != 0) return EtherPos(false, hit, st); val feet = y + (fl ushr 3)
                return EtherPos(flagsOf(chunk.getBlockState(c.set(x, feet, z))) and 4 == 0 && flagsOf(chunk.getBlockState(c.set(x, feet + 1, z))) and 4 == 0, hit, st)
            }
            if (left-- == 0) return if (fl and 1 != 0) EtherPos.NONE else EtherPos(false, c.immutable(), st)
            if (nx <= ny && nx <= nz) { nx += dx; x += sx } else if (ny <= nz) { ny += dy; y += sy } else { nz += dz; z += sz }
        }
    }

    private fun flagsOf(s: BlockState): Int { val id = Block.getId(s); val t = blockFlags; return if (id !in t.indices) computeFlags(s) else t[id].let { if (it == 0) computeFlags(s).also { f -> t[id] = f } else it } }
    private fun computeFlags(s: BlockState): Int {
        val b = s.block; val col = s.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
        val noHit = b is SignBlock || b is AbstractBannerBlock || b is TripWireHookBlock || b is BasePressurePlateBlock
        val feet = b is SkullBlock || b is WallSkullBlock || b is ComparatorBlock || b is RepeaterBlock || b is FlowerPotBlock || b is LadderBlock
        val pass = !noHit && (feet || b is ButtonBlock || b is BubbleColumnBlock || b is PistonHeadBlock || b is LeverBlock || b is NetherWartBlock || b is RedstoneTorchBlock || col.isEmpty)
        return (max(1, ceil(col.max(Direction.Axis.Y)).toInt()) shl 3) or (if (s.isAir) 1 else 0) or (if (pass) 2 else 0) or (if ((!pass && !noHit) || feet) 4 else 0)
    }
}
