package adm.line

import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ColorParticleOption
import net.minecraft.core.particles.DustParticleOptions
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket
import net.minecraft.network.protocol.game.ClientboundGameEventPacket
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ClientboundPlayerLookAtPacket
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket
import net.minecraft.network.protocol.game.ClientboundSetCameraPacket
import net.minecraft.world.level.block.entity.BlockEntityType
import java.lang.reflect.Field
import java.util.EnumSet

object Peek {
    private fun f(c: Class<*>, name: String): Field = c.getDeclaredField(name).apply { isAccessible = true }

    private val move = f(ClientboundMoveEntityPacket::class.java, "entityId")
    private val head = f(ClientboundRotateHeadPacket::class.java, "entityId")
    private val event = f(ClientboundEntityEventPacket::class.java, "entityId")
    private val camera = f(ClientboundSetCameraPacket::class.java, "cameraId")
    private val game = f(ClientboundGameEventPacket.Type::class.java, "id")
    private val look = ClientboundPlayerLookAtPacket::class.java.let { c -> listOf("x", "y", "z", "entity", "toAnchor", "atEntity").map { f(c, it) } }
    private val beCtor = ClientboundBlockEntityDataPacket::class.java
        .getDeclaredConstructor(BlockPos::class.java, BlockEntityType::class.java, CompoundTag::class.java)
        .apply { isAccessible = true }
    private val dustColor = f(DustParticleOptions::class.java, "color")
    private val colorOptColor = f(ColorParticleOption::class.java, "color")
    private val playerInfoEntries = f(ClientboundPlayerInfoUpdatePacket::class.java, "entries")

    fun id(p: ClientboundMoveEntityPacket) = move.getInt(p)
    fun id(p: ClientboundRotateHeadPacket) = head.getInt(p)
    fun id(p: ClientboundEntityEventPacket) = event.getInt(p)
    fun id(p: ClientboundSetCameraPacket) = camera.getInt(p)
    fun id(t: ClientboundGameEventPacket.Type) = game.getInt(t)
    fun lookAt(p: ClientboundPlayerLookAtPacket) = LookAt(look[0].getDouble(p), look[1].getDouble(p), look[2].getDouble(p), look[3].getInt(p),
        p.getFromAnchor().name, (look[4].get(p) as Enum<*>).name, look[5].getBoolean(p))
    fun blockEntityData(pos: BlockPos, type: BlockEntityType<*>, tag: CompoundTag): ClientboundBlockEntityDataPacket =
        beCtor.newInstance(pos, type, tag)
    fun color(p: DustParticleOptions) = dustColor.getInt(p)
    fun color(p: ColorParticleOption) = colorOptColor.getInt(p)
    fun playerInfoUpdate(
        actions: EnumSet<ClientboundPlayerInfoUpdatePacket.Action>,
        entries: List<ClientboundPlayerInfoUpdatePacket.Entry>,
    ): ClientboundPlayerInfoUpdatePacket {
        val p = ClientboundPlayerInfoUpdatePacket(actions, emptyList())
        playerInfoEntries.set(p, entries)
        return p
    }
}
