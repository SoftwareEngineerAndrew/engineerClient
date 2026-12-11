package com.adm.events

import com.mojang.blaze3d.platform.InputConstants
import com.adm.events.core.CancellableEvent
import com.adm.events.core.Event
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.utils.skyblock.dungeon.Floor
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.world.BossEvent
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

class InputEvent(val key: InputConstants.Key) : CancellableEvent()

class BlockUpdateEvent(val pos: BlockPos, val old: BlockState, val updated: BlockState) : Event

// Client chunk (un)load (Fabric ClientChunkEvents, client thread): whole-chunk block state changes no BlockUpdateEvent sees.
abstract class ChunkEvent(val chunk: net.minecraft.world.level.chunk.LevelChunk) : Event {
    class Load(chunk: net.minecraft.world.level.chunk.LevelChunk) : ChunkEvent(chunk)
    class Unload(chunk: net.minecraft.world.level.chunk.LevelChunk) : ChunkEvent(chunk)
}

// Posted per particle spawn (ClientLevelMixin): one reused instance on the client thread (EventReuse), fields set per post.
class ParticleEvent private constructor() : CancellableEvent() {
    lateinit var particle: ParticleOptions
        private set
    var overrideLimiter = false
        private set
    var alwaysShowParticles = false
        private set
    var x = 0.0
        private set
    var y = 0.0
        private set
    var z = 0.0
        private set
    var xd = 0.0
        private set
    var yd = 0.0
        private set
    var zd = 0.0
        private set

    constructor(
        particle: ParticleOptions, overrideLimiter: Boolean, alwaysShowParticles: Boolean,
        x: Double, y: Double, z: Double, xd: Double, yd: Double, zd: Double,
    ) : this() {
        set(particle, overrideLimiter, alwaysShowParticles, x, y, z, xd, yd, zd)
    }

    private fun set(p: ParticleOptions, o: Boolean, a: Boolean, x: Double, y: Double, z: Double, xd: Double, yd: Double, zd: Double) {
        particle = p; overrideLimiter = o; alwaysShowParticles = a
        this.x = x; this.y = y; this.z = z; this.xd = xd; this.yd = yd; this.zd = zd
    }

    companion object {
        private val shared = ParticleEvent()
        private var sharedInUse = false

        // pair with release() in a finally
        @JvmStatic
        fun acquire(p: ParticleOptions, o: Boolean, a: Boolean, x: Double, y: Double, z: Double, xd: Double, yd: Double, zd: Double): ParticleEvent {
            if (!com.adm.events.core.EventReuse.canReuse(sharedInUse)) return ParticleEvent(p, o, a, x, y, z, xd, yd, zd)
            sharedInUse = true
            shared.resetCancelled()
            shared.set(p, o, a, x, y, z, xd, yd, zd)
            return shared
        }

        @JvmStatic
        fun release(e: ParticleEvent) {
            if (e === shared) sharedInUse = false
        }
    }
}

class BlockInteractEvent(val pos: BlockPos) : CancellableEvent()
class BlockClickEvent(val pos: BlockPos) : Event
class EntityInteractEvent(val pos: Vec3, val entity: Entity) : CancellableEvent()
class UseItemOnPostEvent(val hand: InteractionHand, val hitResult: BlockHitResult, val interactionResult: InteractionResult) : Event

open class MessageEvent(val message: String, open val component: Component) : CancellableEvent() {
    class Chat(value: String, component: Component) : MessageEvent(value, component)
    class Overlay(value: String, component: Component) : MessageEvent(value, component)
    class ModifyChat(value: String, override var component: Component) : MessageEvent(value, component)
    class ModifyOverlay(value: String, override var component: Component) : MessageEvent(value, component)
}

class MessageSentEvent(val message: String) : CancellableEvent()
// Posted per boss bar per HUD extract (BossBarHealthOverlayMixin): one reused instance on the client thread (EventReuse).
class RenderBossBarEvent(bossBar: BossEvent) : CancellableEvent() {
    var bossBar: BossEvent = bossBar
        private set

    companion object {
        private var shared: RenderBossBarEvent? = null
        private var sharedInUse = false

        // pair with release() in a finally
        @JvmStatic
        fun acquire(bar: BossEvent): RenderBossBarEvent {
            if (!com.adm.events.core.EventReuse.canReuse(sharedInUse)) return RenderBossBarEvent(bar)
            sharedInUse = true
            val e = shared ?: RenderBossBarEvent(bar).also { shared = it }
            e.resetCancelled()
            e.bossBar = bar
            return e
        }

        @JvmStatic
        fun release(e: RenderBossBarEvent) {
            if (e === shared) sharedInUse = false
        }
    }
}

interface SecretPickupEvent : Event {
    class Interact(val blockPos: BlockPos, val blockState: BlockState) : SecretPickupEvent
    class Item(val entity: ItemEntity) : SecretPickupEvent
    class Bat(val packet: ClientboundSoundPacket) : SecretPickupEvent
}

interface TickEvent : Event {
    class End(val level: ClientLevel) : TickEvent
    // network thread, as each server tick is detected
    object Server : TickEvent
    // client thread, once per server tick, just before that tick's packets are handled; values as of the network thread
    class ServerClient(@JvmField val serverTick: Int, @JvmField val arrivedMs: Long) : TickEvent
}

interface LevelEvent : Event {
    object Load : LevelEvent
    object Unload : LevelEvent
}

class RenderExtractEvent(val context: LevelRenderContext) : Event

abstract class PartyEvent(val members: List<String>) : Event {
    class Leave(members: List<String>) : PartyEvent(members)
}

abstract class PacketEvent(val packet: Packet<*>) : CancellableEvent() {
    class Receive(packet: Packet<*>) : PacketEvent(packet) {
        val chatText: String get() = EventDispatcher.chatText(packet as ClientboundSystemChatPacket)
    }
    class Send(packet: Packet<*>) : PacketEvent(packet)
}

class RoomEnterEvent(val room: DungeonRoom?) : Event
class FloorEnterEvent(val floor: Floor) : Event
class ScoreUpdateEvent(val score: Int) : Event
data object MapUpdateEvent : Event
class CheckmarkUpdateEvent(val room: DungeonRoom, val checkmark: MapCheckmark) : Event
class SecretsUpdateEvent(val room: DungeonRoom, val foundSecrets: Int) : Event

object LocationChangeEvent : Event
object ScreenCloseEvent : Event
class SetSlotEvent(val slotIndex: Int, val itemStack: ItemStack, val slots: List<Slot>, val menu: AbstractContainerMenu) : Event
// a whole container's contents (warp/join inventory, a menu opening) APPLIED, on the client thread: unlike PacketEvent.Receive
// (network thread, before the packet is applied), the menu and the player's inventory already hold the new items
class ContainerContentEvent(val containerId: Int, val items: List<ItemStack>) : Event

abstract class EntityEvent(val entity: Entity) : Event {
    class Add(entity: Entity) : EntityEvent(entity)
    class Remove(entity: Entity) : EntityEvent(entity)
    class Move(entity: Entity, val newPos: Vec3, val yRot: Float, val xRot: Float, val onGround: Boolean) : EntityEvent(entity)
    class SetItemSlot(entity: Entity, val slot: EquipmentSlot, val stack: ItemStack) : EntityEvent(entity)
    class SetData(entity: Entity, val synchedDataValues: List<SynchedEntityData.DataValue<*>>) : EntityEvent(entity)
    class Event(entity: Entity, val id: Byte) : EntityEvent(entity)
}