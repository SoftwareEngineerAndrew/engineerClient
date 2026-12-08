package com.adm.events

import com.adm.AdmMod.mc; import com.adm.events.core.*
import com.adm.features.impl.dungeon.map.tile.DungeonRoom; import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.utils.containsOneOf; import com.adm.utils.noControlCodes; import com.adm.utils.render.flushFrameBoxes
import com.adm.utils.skyblock.dungeon.DungeonUtils; import com.adm.utils.skyblock.dungeon.DungeonUtils.isSecret; import com.adm.utils.skyblock.dungeon.Floor
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents; import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents; import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext; import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.fabricmc.fabric.api.client.screen.v1.*
import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.client.gui.screens.Screen; import net.minecraft.client.input.KeyEvent; import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.multiplayer.ClientLevel; import net.minecraft.core.BlockPos; import net.minecraft.core.particles.ParticleOptions
import net.minecraft.network.chat.Component; import net.minecraft.network.protocol.Packet; import net.minecraft.network.protocol.game.*
import net.minecraft.network.syncher.SynchedEntityData; import net.minecraft.sounds.SoundEvents; import net.minecraft.world.BossEvent; import net.minecraft.world.InteractionHand; import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity; import net.minecraft.world.entity.EquipmentSlot; import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.inventory.AbstractContainerMenu; import net.minecraft.world.inventory.Slot; import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.SkullBlock; import net.minecraft.world.level.block.state.BlockState; import net.minecraft.world.phys.BlockHitResult; import net.minecraft.world.phys.Vec3

class InputEvent(val key: InputConstants.Key) : CancellableEvent()
class BlockUpdateEvent(val pos: BlockPos, val old: BlockState, val updated: BlockState) : Event
class ParticleEvent(val particle: ParticleOptions, val overrideLimiter: Boolean, val alwaysShowParticles: Boolean, val x: Double, val y: Double, val z: Double, val xd: Double, val yd: Double, val zd: Double) : CancellableEvent()
class BlockInteractEvent(val pos: BlockPos) : CancellableEvent(); class BlockClickEvent(val pos: BlockPos) : Event
class EntityInteractEvent(val pos: Vec3, val entity: Entity) : CancellableEvent()
class UseItemOnPostEvent(val hand: InteractionHand, val hitResult: BlockHitResult, val interactionResult: InteractionResult) : Event
class MessageSentEvent(val message: String) : CancellableEvent(); class RenderBossBarEvent(val bossBar: BossEvent) : CancellableEvent()
class RenderExtractEvent(val context: LevelRenderContext) : Event; class RoomEnterEvent(val room: DungeonRoom?) : Event
class FloorEnterEvent(val floor: Floor) : Event; class ScoreUpdateEvent(val score: Int) : Event; data object MapUpdateEvent : Event
class CheckmarkUpdateEvent(val room: DungeonRoom, val checkmark: MapCheckmark) : Event; class SecretsUpdateEvent(val room: DungeonRoom, val foundSecrets: Int) : Event
object LocationChangeEvent : Event; object ScreenCloseEvent : Event
class SetSlotEvent(val slotIndex: Int, val itemStack: ItemStack, val slots: List<Slot>, val menu: AbstractContainerMenu) : Event

open class MessageEvent(val message: String, open val component: Component) : CancellableEvent() {
    class Chat(value: String, component: Component) : MessageEvent(value, component); class Overlay(value: String, component: Component) : MessageEvent(value, component)
    class ModifyChat(value: String, override var component: Component) : MessageEvent(value, component); class ModifyOverlay(value: String, override var component: Component) : MessageEvent(value, component)
}
interface SecretPickupEvent : Event {
    class Interact(val blockPos: BlockPos, val blockState: BlockState) : SecretPickupEvent; class Item(val entity: ItemEntity) : SecretPickupEvent; class Bat(val packet: ClientboundSoundPacket) : SecretPickupEvent
}
interface TickEvent : Event { class End(val level: ClientLevel) : TickEvent; object Server : TickEvent }
interface LevelEvent : Event { object Load : LevelEvent; object Unload : LevelEvent }
abstract class PartyEvent(val members: List<String>) : Event { class Leave(members: List<String>) : PartyEvent(members) }
abstract class PacketEvent(val packet: Packet<*>) : CancellableEvent() {
    class Receive(packet: Packet<*>) : PacketEvent(packet) { val chatText: String get() = EventDispatcher.chatText(packet as ClientboundSystemChatPacket) }
    class Send(packet: Packet<*>) : PacketEvent(packet)
}
abstract class EntityEvent(val entity: Entity) : Event {
    class Add(entity: Entity) : EntityEvent(entity); class Remove(entity: Entity) : EntityEvent(entity)
    class Move(entity: Entity, val newPos: Vec3, val yRot: Float, val xRot: Float, val onGround: Boolean) : EntityEvent(entity)
    class SetItemSlot(entity: Entity, val slot: EquipmentSlot, val stack: ItemStack) : EntityEvent(entity)
    class SetData(entity: Entity, val synchedDataValues: List<SynchedEntityData.DataValue<*>>) : EntityEvent(entity)
    class Event(entity: Entity, val id: Byte) : EntityEvent(entity)
}
abstract class GuiEvent(val screen: Screen) : CancellableEvent() {
    class Render(screen: Screen, val guiGraphics: GuiGraphicsExtractor, val mouseX: Int, val mouseY: Int) : GuiEvent(screen)
    class SlotClick(screen: Screen, val slotIndex: Int, val button: Int) : GuiEvent(screen)
    class RenderSlot(screen: Screen, val guiGraphics: GuiGraphicsExtractor, val slot: Slot) : GuiEvent(screen)
    class DrawTooltip(screen: Screen, val guiGraphics: GuiGraphicsExtractor, val mouseX: Int, val mouseY: Int) : GuiEvent(screen)
}
abstract class ScreenEvent(val screen: Screen) : CancellableEvent() {
    class Open(screen: Screen) : ScreenEvent(screen); class MouseClick(screen: Screen, val click: MouseButtonEvent) : ScreenEvent(screen)
    class MouseRelease(screen: Screen, val click: MouseButtonEvent) : ScreenEvent(screen); class KeyPress(screen: Screen, val input: KeyEvent) : ScreenEvent(screen)
    class KeyRelease(screen: Screen, val input: KeyEvent) : ScreenEvent(screen); class Render(screen: Screen, val guiGraphics: GuiGraphicsExtractor, val mouseX: Int, val mouseY: Int) : ScreenEvent(screen)
}

object EventDispatcher {
    init {
        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> LevelEvent.Load.postAndCatch() }; ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> LevelEvent.Unload.postAndCatch() }
        ClientTickEvents.END_LEVEL_TICK.register { TickEvent.End(it).postAndCatch() }; LevelRenderEvents.COLLECT_SUBMITS.register { RenderExtractEvent(it).apply { postAndCatch(); flushFrameBoxes() } }
        ScreenEvents.BEFORE_INIT.register { _, s, _, _ ->
            ScreenMouseEvents.allowMouseClick(s).register { sc, e -> !ScreenEvent.MouseClick(sc, e).postAndCatch() }; ScreenMouseEvents.allowMouseRelease(s).register { sc, e -> !ScreenEvent.MouseRelease(sc, e).postAndCatch() }
            ScreenKeyboardEvents.allowKeyPress(s).register { sc, e -> !ScreenEvent.KeyPress(sc, e).postAndCatch() }; ScreenKeyboardEvents.allowKeyRelease(s).register { sc, e -> !ScreenEvent.KeyRelease(sc, e).postAndCatch() }
        }
        ClientEntityEvents.ENTITY_LOAD.register { e, _ -> EntityEvent.Add(e).postAndCatch() }; ClientEntityEvents.ENTITY_UNLOAD.register { e, _ -> EntityEvent.Remove(e).postAndCatch() }
        ClientReceiveMessageEvents.MODIFY_GAME.register { m, overlay -> (if (overlay) MessageEvent.ModifyOverlay(plain(m), m) else MessageEvent.ModifyChat(plain(m), m)).apply { postAndCatch() }.component }
        ClientReceiveMessageEvents.ALLOW_GAME.register { m, overlay -> !(if (overlay) MessageEvent.Overlay(plain(m), m) else MessageEvent.Chat(plain(m), m)).postAndCatch() }
        onReceive<ClientboundTakeItemEntityPacket> {
            val player = mc.player ?: return@onReceive; if (playerId != player.id || !DungeonUtils.inClear) return@onReceive
            val item = (mc.level?.getEntity(itemId) as? ItemEntity)?.takeIf { isSecretItem(it, player) } ?: return@onReceive
            mc.execute { SecretPickupEvent.Item(item).postAndCatch() }
        }
        on<EntityEvent.Remove> { val player = mc.player ?: return@on; if (DungeonUtils.inClear && entity is ItemEntity && isSecretItem(entity, player)) SecretPickupEvent.Item(entity).postAndCatch() }
        onReceive<ClientboundSoundPacket> { if (DungeonUtils.inClear && volume == 0.1f && (sound.value() == SoundEvents.BAT_HURT || sound.value() == SoundEvents.BAT_DEATH)) SecretPickupEvent.Bat(this).postAndCatch() }
        on<BlockInteractEvent> {
            if (!DungeonUtils.inDungeons) return@on; val state = mc.level?.getBlockState(pos) ?: return@on
            if (state.block is SkullBlock && (mc.player?.eyePosition?.distanceToSqr(Vec3(pos)) ?: return@on) > 23) return@on
            if (isSecret(state, pos)) SecretPickupEvent.Interact(pos, state).postAndCatch()
        }
    }

    private fun isSecretItem(entity: ItemEntity, player: Entity) = entity.distanceTo(player) <= 6 && entity.item.hoverName.string.containsOneOf(dungeonItemDrops, true)
    private var lastMessage: Component? = null; private var lastPlain = ""
    private fun plain(message: Component): String { if (message !== lastMessage) { lastPlain = message.string.noControlCodes; lastMessage = message }; return lastPlain }
    private class ChatText(val packet: ClientboundSystemChatPacket, val text: String)
    @Volatile private var lastChat: ChatText? = null
    @JvmStatic fun chatText(packet: ClientboundSystemChatPacket): String { lastChat?.let { if (it.packet === packet) return it.text }; return stripCodes(packet.content().string).also { lastChat = ChatText(packet, it) } }

    private fun stripCodes(s: String): String {
        var i = s.indexOf('§'); if (i == -1) return s; val out = StringBuilder(s.length).append(s, 0, i); val len = s.length
        while (i < len) { val c = s[i]; if (c == '§' && i + 1 < len && !isLineEnd(s[i + 1])) i += if (s[i + 1].isHighSurrogate() && i + 2 < len && s[i + 2].isLowSurrogate()) 3 else 2 else { out.append(c); i++ } }
        return out.toString()
    }
    private fun isLineEnd(c: Char) = c == '\n' || c == '\r' || c == '\u0085' || c == '\u2028' || c == '\u2029'
    private val dungeonItemDrops = listOf(
        "Health Potion VIII Splash Potion", "Healing Potion 8 Splash Potion", "Healing Potion VIII Splash Potion", "Healing VIII Splash Potion", "Healing 8 Splash Potion",
        "Decoy", "Inflatable Jerry", "Spirit Leap", "Trap", "Training Weights", "Defuse Kit", "Dungeon Chest Key", "Treasure Talisman", "Revive Stone", "Architect's First Draft", "Secret Dye", "Candycomb"
    )
}
