package adm.ec.events

import adm.ec.events.core.CancellableEvent
import adm.ec.events.core.Event
import adm.ec.events.core.EventBus
import adm.ec.skyblock.DungeonRoom
import adm.ec.skyblock.Island
import adm.ec.skyblock.MapCheckmark
import adm.ec.utils.handlers.TickScheduler
import adm.ec.utils.render.FrameBoxPool
import adm.ec.utils.render.WorldDrawState
import adm.kit.WorldRender
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

// --- Event classes ---

sealed class TickEvent : Event {
    val level: ClientLevel get() = adm.ec.AdmMod.mc.level!!
    data object Start : TickEvent()
    data object End : TickEvent()
    data object Server : TickEvent()
    data object ServerClient : TickEvent()
}

sealed class LevelEvent : Event {
    class Load(val level: ClientLevel?) : LevelEvent()
    class Unload(val level: ClientLevel?) : LevelEvent()
}

sealed class ChunkEvent : Event {
    class Load(val chunk: net.minecraft.world.level.chunk.LevelChunk?) : ChunkEvent()
}

class MapUpdateEvent(val mapData: net.minecraft.world.level.saveddata.maps.MapItemSavedData? = null) : Event

class RenderExtractEvent(
    val context: WorldRender.Context,
    val delta: Float = 0f,
) : Event {
    fun drawBoxes(batch: adm.ec.utils.render.BoxBatch, tint: Int = -1) {
        batch.draw(context, tint)
    }
}

open class MessageEvent(
    val message: Component,
    val overlay: Boolean = false,
) : CancellableEvent() {
    val text: String get() = message.string
    val component: Component get() = message
    val messageString: String get() = message.string

    class Chat(
        message: Component,
        overlay: Boolean = false,
    ) : MessageEvent(message, overlay)

    class ModifyChat(
        var mutableComponent: Component,
        overlay: Boolean = false,
    ) : MessageEvent(mutableComponent, overlay) {
        var newComponent: Component
            get() = mutableComponent
            set(v) { mutableComponent = v }
    }
}

class MessageSentEvent(val message: String) : CancellableEvent()

sealed class PacketEvent(val packet: Packet<*>) : CancellableEvent() {
    class Receive(packet: Packet<*>) : PacketEvent(packet) {
        val chatText: String
            get() = (packet as? net.minecraft.network.protocol.game.ClientboundSystemChatPacket)?.content()?.string ?: ""
        val overlay: Boolean
            get() = (packet as? net.minecraft.network.protocol.game.ClientboundSystemChatPacket)?.overlay() ?: false
    }
    class Send(packet: Packet<*>) : PacketEvent(packet)
}

sealed class EntityEvent(val entity: Entity) : Event {
    class SetData(
        entity: Entity,
        val synchedDataValues: List<net.minecraft.network.syncher.SynchedEntityData.DataValue<*>> = emptyList(),
    ) : EntityEvent(entity)
    class SetItemSlot(entity: Entity, val slot: EquipmentSlot, val stack: ItemStack) : EntityEvent(entity)
    class Join(entity: Entity) : EntityEvent(entity)
    class Leave(entity: Entity) : EntityEvent(entity)
    class Add(entity: Entity) : EntityEvent(entity)
    class Remove(entity: Entity) : EntityEvent(entity)
    class Move(entity: Entity, val newPos: Vec3 = entity.position()) : EntityEvent(entity)
}

class EntityInteractEvent(
    val entity: Entity,
    val hand: InteractionHand = InteractionHand.MAIN_HAND,
) : CancellableEvent()

class BlockUpdateEvent(
    val pos: BlockPos,
    val old: BlockState,
    val updated: BlockState,
) : Event

class BlockInteractEvent(
    val pos: BlockPos,
    val state: BlockState? = null,
    val hand: InteractionHand = InteractionHand.MAIN_HAND,
) : CancellableEvent()

class UseItemOnPostEvent(
    val hand: InteractionHand,
    val hitResult: BlockHitResult,
) : Event

sealed class ScreenEvent(val screen: Screen) : CancellableEvent() {
    class Open(screen: Screen) : ScreenEvent(screen)
    class Close(screen: Screen) : ScreenEvent(screen)
    class Init(screen: Screen) : ScreenEvent(screen)
    class Render(
        screen: Screen,
        val guiGraphics: GuiGraphicsExtractor,
        val mouseX: Int,
        val mouseY: Int,
        val partialTick: Float,
    ) : ScreenEvent(screen)
    class MouseClick(
        screen: Screen,
        val click: net.minecraft.client.input.MouseButtonEvent,
    ) : ScreenEvent(screen)
    class KeyPress(
        screen: Screen,
        val input: net.minecraft.client.input.KeyEvent,
    ) : ScreenEvent(screen)
    class KeyRelease(
        screen: Screen,
        val input: net.minecraft.client.input.KeyEvent,
    ) : ScreenEvent(screen)
}

class ScreenCloseEvent(val screen: Screen?) : Event

sealed class GuiEvent(val screen: Screen) : CancellableEvent() {
    class Draw(screen: Screen, val graphics: GuiGraphicsExtractor, val mouseX: Int, val mouseY: Int, val delta: Float) : GuiEvent(screen)
    class DrawSlot(screen: Screen, val graphics: GuiGraphicsExtractor, val slot: Slot) : GuiEvent(screen)
    class MouseClick(screen: Screen, val x: Double, val y: Double, val button: Int) : GuiEvent(screen)
    class KeyPress(screen: Screen, val keyCode: Int, val scanCode: Int, val modifiers: Int) : GuiEvent(screen)
    class Render(
        screen: Screen,
        val guiGraphics: GuiGraphicsExtractor,
        val mouseX: Int,
        val mouseY: Int,
        val partialTick: Float,
    ) : GuiEvent(screen)
    class RenderSlot(
        screen: Screen,
        val guiGraphics: GuiGraphicsExtractor,
        val slot: Slot,
    ) : GuiEvent(screen)
    class SlotClick(
        screen: Screen,
        val slotId: Int,
        val button: Int,
    ) : GuiEvent(screen)
    class DrawTooltip(
        screen: Screen,
        val guiGraphics: GuiGraphicsExtractor,
        val mouseX: Int,
        val mouseY: Int,
    ) : GuiEvent(screen)
}

class SetSlotEvent(
    val containerId: Int,
    val slot: Int,
    val stack: ItemStack,
    val menu: net.minecraft.world.inventory.AbstractContainerMenu? = null,
    val slots: List<Slot> = emptyList(),
) : Event {
    val slotIndex: Int get() = slot
    val itemStack: ItemStack get() = stack
}

class ContainerContentEvent(val containerId: Int, val items: List<ItemStack>) : Event
class ContainerContentsEvent(val menu: net.minecraft.world.inventory.AbstractContainerMenu) : Event

class RoomEnterEvent(val room: DungeonRoom?) : Event
class CheckmarkUpdateEvent(val room: DungeonRoom, val old: MapCheckmark, val checkmark: MapCheckmark) : Event
class ChatLines(val lines: List<String>) : Event {
    companion object {
        @Volatile var contentCheck: Boolean = true
        @Volatile var ringSize: Int = 16
        @Volatile var hits: Long = 0L
        @Volatile var misses: Long = 0L
        @Volatile var staleRejects: Long = 0L

        fun of(text: String): List<String> = text.lines()
    }
}
class LocationChangeEvent(val old: Island, val current: Island) : Event
open class PartyEvent(val members: List<String> = emptyList()) : Event {
    class Leave(val name: String = "") : PartyEvent()
}
class ScoreUpdateEvent(val score: Int) : Event
open class SecretPickupEvent(val kind: String = "", val pos: BlockPos? = null) : Event {
    class Interact(val blockPos: BlockPos, val blockState: BlockState? = null) : SecretPickupEvent("interact", blockPos)
    class Item(val entity: Entity? = null, val itemName: String = "") : SecretPickupEvent("item")
    class Bat(val entity: Entity? = null) : SecretPickupEvent("bat")
}
class SecretsUpdateEvent(val found: Int, val total: Int) : Event
class ParticleEvent(
    val type: String,
    val pos: Vec3,
    val particle: net.minecraft.core.particles.ParticleOptions? = null,
    val overrideLimiter: Boolean = false,
    val alwaysShowParticles: Boolean = false,
) : CancellableEvent() {
    val x: Double get() = pos.x
    val y: Double get() = pos.y
    val z: Double get() = pos.z
}
class RenderBossBarEvent(val name: String, val progress: Float) : CancellableEvent()

// --- Dispatcher wiring Freshgineer/Fabric lifecycle into EventBus ---

object EventDispatcher {
    private var installed = false
    @Volatile var beforeTick: ((Long) -> Unit)? = null

    fun install() {
        if (installed) return
        installed = true

        ClientTickEvents.START_CLIENT_TICK.register {
            beforeTick?.invoke(System.nanoTime())
            EventBus.post(TickEvent.Start)
        }
        ClientTickEvents.END_CLIENT_TICK.register {
            TickScheduler.tick()
            EventBus.post(TickEvent.End)
        }
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register { _, level ->
            EventBus.post(LevelEvent.Load(level))
        }
        ClientReceiveMessageEvents.ALLOW_GAME.register { message, overlay ->
            val ev = EventBus.post(MessageEvent(message, overlay))
            !ev.isCancelled
        }
    }

    fun chatText(packet: net.minecraft.network.protocol.game.ClientboundSystemChatPacket): String =
        packet.content().string

    fun dispatchRender(ctx: WorldRender.Context, delta: Float = 0f) {
        FrameBoxPool.beginFrame()
        WorldDrawState.active = ctx
        try {
            EventBus.post(RenderExtractEvent(ctx, delta))
        } finally {
            WorldDrawState.active = null
        }
    }
}
