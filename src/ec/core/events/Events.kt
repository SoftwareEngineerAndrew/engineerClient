package adm.ec.events

import adm.ec.events.core.CancellableEvent
import adm.ec.events.core.Event
import adm.ec.events.core.EventBus
import adm.ec.skyblock.DungeonRoom
import adm.ec.skyblock.DungeonScan
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.Island
import adm.ec.skyblock.LocationUtils
import adm.ec.skyblock.MapCheckmark
import adm.ec.utils.handlers.TickScheduler
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.FrameBoxPool
import adm.ec.utils.render.WorldDrawState
import adm.kit.Bus
import adm.kit.Feature
import adm.kit.WorldRender
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents
import net.fabricmc.fabric.api.event.player.UseBlockCallback
import net.fabricmc.fabric.api.event.player.UseEntityCallback
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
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
    private var cachedText: String? = null
    val text: String
        get() = cachedText ?: adm.line.TextPlain.strip(message.string).also { cachedText = it }
    val component: Component get() = message
    val messageString: String get() = text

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
            get() = adm.line.TextPlain.strip((packet as? net.minecraft.network.protocol.game.ClientboundSystemChatPacket)?.content()?.string ?: "")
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
    private var lastLevel: ClientLevel? = null
    private var lastScreen: Screen? = null
    private var lastRoom: DungeonRoom? = null
    private var lastIsland: Island = Island.Unknown
    private var lastScore: Int = -1
    private val sendingChat = ThreadLocal.withInitial { false }
    @PublishedApi internal val localSystemMessage = ThreadLocal.withInitial { false }
    private val busBridge = object : Feature("ec_event_bus_bridge", true) {}
    @Volatile var beforeTick: ((Long) -> Unit)? = null

    fun isPostingLocalSystemMessage(): Boolean = localSystemMessage.get()

    inline fun <T> withLocalSystemMessage(block: () -> T): T {
        val prev = localSystemMessage.get()
        localSystemMessage.set(true)
        return try {
            block()
        } finally {
            localSystemMessage.set(prev)
        }
    }

    fun install() {
        if (installed) return
        installed = true

        // TickEvent.Server is now posted from ServerUtils.onServerTickPacket on Hypixel server tick pings.
        Bus.on(busBridge, adm.line.Time::class.java) {
            adm.ec.utils.ServerUtils.onServerTimePacket()
        }
        Bus.on(busBridge, adm.line.World::class.java) {
            adm.ec.events.core.GateState.refresh()
        }
        Bus.on(busBridge, adm.line.Login::class.java) {
            adm.ec.events.core.GateState.refresh()
        }
        Bus.rebuild()

        ClientTickEvents.START_CLIENT_TICK.register {
            com.engineerclient.EngineerClient.safely("event dispatcher start tick") {
                beforeTick?.invoke(System.nanoTime())
                if (adm.ec.AdmMod.mc.level != null && EventBus.hasListeners(TickEvent.Start::class.java)) {
                    EventBus.post(TickEvent.Start)
                }
            }
        }
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register { _, level ->
            val prev = lastLevel
            if (prev != null && prev !== level) {
                EventBus.post(LevelEvent.Unload(prev))
            }
            lastLevel = level
            lastRoom = null
            lastScore = -1
            clearSecretDedupe()
            DungeonScan.reset()
            adm.ec.features.impl.dungeon.map.tile.DungeonRoom.version = adm.line.Dungeon.changes
            adm.ec.features.impl.dungeon.DoorHighlight.sourceChanges = adm.line.Dungeon.changes.toLong()
            EventBus.post(LevelEvent.Load(level))
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ ->
            val prev = lastLevel
            if (prev != null) {
                EventBus.post(LevelEvent.Unload(prev))
            }
            lastLevel = null
            lastRoom = null
            lastScore = -1
            clearSecretDedupe()
            DungeonScan.reset()
            adm.ec.utils.ServerUtils.reset()
            adm.line.Core.reset()
        }
        ClientChunkEvents.CHUNK_LOAD.register { _, chunk ->
            if (EventBus.hasListeners(ChunkEvent.Load::class.java)) {
                EventBus.post(ChunkEvent.Load(chunk))
            }
        }
        ClientEntityEvents.ENTITY_LOAD.register { entity, _ ->
            if (EventBus.hasListeners(EntityEvent.Add::class.java)) {
                EventBus.post(EntityEvent.Add(entity))
            }
            if (EventBus.hasListeners(EntityEvent.Join::class.java)) {
                EventBus.post(EntityEvent.Join(entity))
            }
        }
        ClientEntityEvents.ENTITY_UNLOAD.register { entity, _ ->
            if (DungeonUtils.inDungeons && entity is net.minecraft.world.entity.item.ItemEntity) {
                val player = adm.ec.AdmMod.mc.player
                if (player != null && entity.distanceToSqr(player) <= 36.0) {
                    onSecretItemEntityRemoved(entity)
                }
            }
            if (EventBus.hasListeners(EntityEvent.Remove::class.java)) {
                EventBus.post(EntityEvent.Remove(entity))
            }
            if (EventBus.hasListeners(EntityEvent.Leave::class.java)) {
                EventBus.post(EntityEvent.Leave(entity))
            }
        }
        ClientReceiveMessageEvents.ALLOW_GAME.register { message, overlay ->
            if (localSystemMessage.get()) return@register true
            val wantBase = EventBus.hasListeners(MessageEvent::class.java)
            val wantChat = !overlay && EventBus.hasListeners(MessageEvent.Chat::class.java)
            if (!wantBase && !wantChat) return@register true
            val baseCancelled = if (wantBase) EventBus.post(MessageEvent(message, overlay)).isCancelled else false
            val chatCancelled = if (wantChat) EventBus.post(MessageEvent.Chat(message, false)).isCancelled else false
            !(baseCancelled || chatCancelled)
        }
        ClientReceiveMessageEvents.MODIFY_GAME.register { message, overlay ->
            if (localSystemMessage.get()) return@register message
            if (!overlay && EventBus.hasListeners(MessageEvent.ModifyChat::class.java)) {
                val ev = EventBus.post(MessageEvent.ModifyChat(message, false))
                if (ev.isCancelled) message else ev.mutableComponent
            } else {
                message
            }
        }
        ClientSendMessageEvents.ALLOW_CHAT.register { message ->
            if (sendingChat.get() || !EventBus.hasListeners(MessageSentEvent::class.java)) {
                true
            } else {
                sendingChat.set(true)
                try {
                    !EventBus.post(MessageSentEvent(message)).isCancelled
                } finally {
                    sendingChat.set(false)
                }
            }
        }
        UseBlockCallback.EVENT.register { player, level, hand, hitResult ->
            if (level.isClientSide && player === adm.ec.AdmMod.mc.player) {
                if (EventBus.hasListeners(BlockInteractEvent::class.java)) {
                    val ev = EventBus.post(BlockInteractEvent(hitResult.blockPos, level.getBlockState(hitResult.blockPos), hand))
                    if (ev.isCancelled) return@register InteractionResult.FAIL
                }
                if (EventBus.hasListeners(UseItemOnPostEvent::class.java)) {
                    EventBus.post(UseItemOnPostEvent(hand, hitResult))
                }
            }
            InteractionResult.PASS
        }
        UseEntityCallback.EVENT.register { player, level, hand, entity, _ ->
            if (level.isClientSide && player === adm.ec.AdmMod.mc.player && EventBus.hasListeners(EntityInteractEvent::class.java)) {
                val ev = EventBus.post(EntityInteractEvent(entity, hand))
                if (ev.isCancelled) return@register InteractionResult.FAIL
            }
            InteractionResult.PASS
        }
        ScreenEvents.BEFORE_INIT.register { _, screen, _, _ ->
            if (screen !== lastScreen) {
                lastScreen = screen
                if (EventBus.hasListeners(ScreenEvent.Open::class.java)) {
                    EventBus.post(ScreenEvent.Open(screen))
                }
            }
        }
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (EventBus.hasListeners(ScreenEvent.Init::class.java)) {
                EventBus.post(ScreenEvent.Init(screen))
            }
            ScreenEvents.remove(screen).register { s ->
                if (lastScreen === s) lastScreen = null
                if (EventBus.hasListeners(ScreenEvent.Close::class.java)) {
                    EventBus.post(ScreenEvent.Close(s))
                }
                if (EventBus.hasListeners(ScreenCloseEvent::class.java)) {
                    EventBus.post(ScreenCloseEvent(s))
                }
            }
            ScreenEvents.afterExtract(screen).register { s, g, mx, my, pt ->
                if (EventBus.hasListeners(ScreenEvent.Render::class.java)) {
                    EventBus.post(ScreenEvent.Render(s, g, mx, my, pt))
                }
                if (EventBus.hasListeners(GuiEvent.Render::class.java)) {
                    EventBus.post(GuiEvent.Render(s, g, mx, my, pt))
                }
            }
            ScreenKeyboardEvents.allowKeyPress(screen).register { s, input ->
                val c1 = if (EventBus.hasListeners(ScreenEvent.KeyPress::class.java)) {
                    EventBus.post(ScreenEvent.KeyPress(s, input)).isCancelled
                } else {
                    false
                }
                val c2 = if (EventBus.hasListeners(GuiEvent.KeyPress::class.java)) {
                    EventBus.post(GuiEvent.KeyPress(s, input.key(), input.keycode(), input.modifiers())).isCancelled
                } else {
                    false
                }
                !(c1 || c2)
            }
            ScreenKeyboardEvents.allowKeyRelease(screen).register { s, input ->
                if (EventBus.hasListeners(ScreenEvent.KeyRelease::class.java)) {
                    !EventBus.post(ScreenEvent.KeyRelease(s, input)).isCancelled
                } else {
                    true
                }
            }
            ScreenMouseEvents.allowMouseClick(screen).register { s, click ->
                if (EventBus.hasListeners(ScreenEvent.MouseClick::class.java)) {
                    !EventBus.post(ScreenEvent.MouseClick(s, click)).isCancelled
                } else {
                    true
                }
            }
        }
    }

    private var lastDungeonChanges = -1
    private var tabPollTicks = 10

    // Called from Adm.kt's single END_CLIENT_TICK listener to avoid duplicate Fabric tick registrations.
    fun onEndClientTick() {
        TickScheduler.tick()
        adm.ec.events.core.GateState.refresh()
        if (adm.line.Core.inDungeon && adm.line.Encoder.live) {
            if (++tabPollTicks >= 10) {
                tabPollTicks = 0
                val conn = adm.ec.AdmMod.mc.connection
                if (conn != null) {
                    for (info in conn.onlinePlayers) {
                        val raw = info.tabListDisplayName?.string ?: continue
                        if (raw.isNotBlank()) {
                            adm.line.DungeonState.readTabLine(adm.line.TextPlain.strip(raw))
                        }
                    }
                }
            }
            if (!DungeonUtils.inBoss) {
                adm.ec.AdmMod.mc.player?.let { p ->
                    adm.ec.features.map.DungeonMap.updatePlayerCell(p.x, p.z)
                    adm.ec.features.map.DungeonMapItemTracker.updateIfDue(p.tickCount)
                }
            }
        } else {
            tabPollTicks = 10
        }
        val ch = adm.line.Dungeon.changes
        if (ch != lastDungeonChanges) {
            lastDungeonChanges = ch
            adm.ec.features.impl.dungeon.map.tile.DungeonRoom.version = ch
            adm.ec.features.impl.dungeon.DoorHighlight.sourceChanges = ch.toLong()
            if (DungeonUtils.inDungeons) DungeonScan.syncFromLine()
        }
        val island = LocationUtils.currentArea
        if (island != lastIsland) {
            val old = lastIsland
            lastIsland = island
            if (EventBus.hasListeners(LocationChangeEvent::class.java)) {
                EventBus.post(LocationChangeEvent(old, island))
            }
        }
        if (DungeonUtils.inDungeons) {
            val room = DungeonUtils.currentRoom
            if (room !== lastRoom) {
                lastRoom = room
                if (room != null) {
                    room.walkedInto = true
                    room.isViewable = true
                    room.shouldShowName = true
                    adm.ec.features.map.DungeonMap.markWalkedInto(room)
                }
                if (EventBus.hasListeners(RoomEnterEvent::class.java)) {
                    EventBus.post(RoomEnterEvent(room))
                }
            }
            val sc = adm.line.DungeonScore.total
            if (sc != lastScore) {
                lastScore = sc
                if (EventBus.hasListeners(ScoreUpdateEvent::class.java)) {
                    EventBus.post(ScoreUpdateEvent(sc))
                }
            }
        } else if (lastRoom != null || lastScore != -1) {
            lastRoom = null
            lastScore = -1
        }
        if (adm.ec.AdmMod.mc.level != null && EventBus.hasListeners(TickEvent.End::class.java)) {
            EventBus.post(TickEvent.End)
        }
    }

    fun chatText(packet: net.minecraft.network.protocol.game.ClientboundSystemChatPacket): String =
        adm.line.TextPlain.strip(packet.content().string)

    private val seenSecretItemIds = java.util.Collections.synchronizedSet(HashSet<Int>())
    private val seenSecretBatIds = java.util.Collections.synchronizedSet(HashSet<Int>())

    fun clearSecretDedupe() {
        seenSecretItemIds.clear()
        seenSecretBatIds.clear()
    }

    fun onSecretItemEntityRemoved(entity: net.minecraft.world.entity.item.ItemEntity) {
        if (!DungeonUtils.inDungeons || !EventBus.hasListeners(SecretPickupEvent.Item::class.java)) return
        val stack = entity.item
        if (!DungeonUtils.isSecretItem(stack)) return
        if (!seenSecretItemIds.add(entity.id)) return
        val name = stack.hoverName.string.noControlCodes
        EventBus.post(SecretPickupEvent.Item(entity, name))
    }

    fun onSecretBatEntityRemoved(entity: Entity) {
        if (!DungeonUtils.inDungeons || !EventBus.hasListeners(SecretPickupEvent.Bat::class.java)) return
        if (!DungeonUtils.isSecretBat(entity)) return
        if (!seenSecretBatIds.add(entity.id)) return
        EventBus.post(SecretPickupEvent.Bat(entity))
    }

    fun dispatchRender(ctx: WorldRender.Context, delta: Float = 0f) {
        val d = if (delta != 0f) delta else runCatching {
            adm.ec.AdmMod.mc.deltaTracker.getGameTimeDeltaPartialTick(false)
        }.getOrDefault(0f)
        FrameBoxPool.beginFrame()
        WorldDrawState.active = ctx
        try {
            EventBus.post(RenderExtractEvent(ctx, d))
        } finally {
            WorldDrawState.active = null
        }
    }
}
