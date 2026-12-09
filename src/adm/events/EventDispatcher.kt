package com.adm.events

import com.adm.AdmMod.mc
import com.adm.events.core.PostGuard
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.utils.containsOneOf
import com.adm.utils.render.flushFrameBoxes
import com.adm.utils.render.frameBoxesPending
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils.isSecret
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.level.block.SkullBlock
import net.minecraft.world.phys.Vec3

object EventDispatcher {

    // Before each TickEvent.End dispatch (positional gates, per-tick indexes); set by TickWave.
    @JvmField var beforeTick: ((net.minecraft.client.multiplayer.ClientLevel) -> Unit)? = null

    init {
        com.adm.events.core.BusStats.mainThread = Thread.currentThread()
        com.adm.utils.skyblock.GateSource.install()

        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> LevelEvent.Load.postAndCatch() }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> LevelEvent.Unload.postAndCatch() }

        ClientTickEvents.END_LEVEL_TICK.register { world ->
            // positional gate bits (F7 phase) as getF7Phase() reads them now, before any tick handler runs
            com.adm.events.core.GateState.refreshAll()
            beforeTick?.let { try { it(world) } catch (t: Throwable) { com.adm.utils.logError(t, "TickWave beforeTick") } }
            if (PostGuard.wants<TickEvent.End>()) TickEvent.End(world).postAndCatch()
        }

        LevelRenderEvents.COLLECT_SUBMITS.register { context ->
            com.adm.events.core.GateState.refreshAll()
            // retained world overlays: frame camera / level / phases before any handler queues a layer
            try { com.engineerclient.render.overlay.WorldOverlays.beginFrame(context) } catch (t: Throwable) { com.adm.utils.logError(t, "WorldOverlays beginFrame") }
            // frame boxes may be queued outside a listener: the event (their draw context) is still built to flush them
            val heard = PostGuard.wants<RenderExtractEvent>()
            if (heard || frameBoxesPending()) RenderExtractEvent(context).apply { if (heard) postAndCatch(); flushFrameBoxes() }
        }

        ScreenEvents.BEFORE_INIT.register { _, screen, _, _ ->
            ScreenMouseEvents.allowMouseClick(screen).register { screen, event ->
                !(PostGuard.wants<ScreenEvent.MouseClick>() && ScreenEvent.MouseClick(screen, event).postAndCatch())
            }
            ScreenMouseEvents.allowMouseRelease(screen).register { screen, event ->
                !(PostGuard.wants<ScreenEvent.MouseRelease>() && ScreenEvent.MouseRelease(screen, event).postAndCatch())
            }
            ScreenKeyboardEvents.allowKeyPress(screen).register { screen, event ->
                !(PostGuard.wants<ScreenEvent.KeyPress>() && ScreenEvent.KeyPress(screen, event).postAndCatch())
            }
            ScreenKeyboardEvents.allowKeyRelease(screen).register { screen, event ->
                !(PostGuard.wants<ScreenEvent.KeyRelease>() && ScreenEvent.KeyRelease(screen, event).postAndCatch())
            }
        }

        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_LOAD.register { _, chunk ->
            if (com.adm.events.core.EventBus.hasListeners(ChunkEvent.Load::class.java)) ChunkEvent.Load(chunk).postAndCatch()
        }
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_UNLOAD.register { _, chunk ->
            if (com.adm.events.core.EventBus.hasListeners(ChunkEvent.Unload::class.java)) ChunkEvent.Unload(chunk).postAndCatch()
        }

        ClientEntityEvents.ENTITY_LOAD.register { entity, _ -> if (PostGuard.wants<EntityEvent.Add>()) EntityEvent.Add(entity).postAndCatch() }
        ClientEntityEvents.ENTITY_UNLOAD.register { entity, _ -> if (PostGuard.wants<EntityEvent.Remove>()) EntityEvent.Remove(entity).postAndCatch() }

        ClientReceiveMessageEvents.MODIFY_GAME.register { message, overlay ->
            if (overlay) { if (PostGuard.wants<MessageEvent.ModifyOverlay>()) MessageEvent.ModifyOverlay(plain(message), message).apply { postAndCatch() }.component else message }
            else if (PostGuard.wants<MessageEvent.ModifyChat>()) MessageEvent.ModifyChat(plain(message), message).apply { postAndCatch() }.component else message
        }

        ClientReceiveMessageEvents.ALLOW_GAME.register { message, overlay ->
            if (overlay) !(PostGuard.wants<MessageEvent.Overlay>() && MessageEvent.Overlay(plain(message), message).postAndCatch())
            else !(PostGuard.wants<MessageEvent.Chat>() && MessageEvent.Chat(plain(message), message).postAndCatch())
        }

        onReceive<ClientboundTakeItemEntityPacket> {
            if (!DungeonUtils.inClear) return@onReceive
            val pid = playerId; val iid = itemId
            // entity and world reads belong to the client thread
            mc.execute {
                val player = mc.player ?: return@execute
                if (pid != player.id) return@execute
                val itemEntity = mc.level?.getEntity(iid) as? ItemEntity ?: return@execute
                if (itemEntity.item.hoverName.string.containsOneOf(dungeonItemDrops, true) && itemEntity.distanceTo(player) <= 6 &&
                    PostGuard.wants<SecretPickupEvent.Item>()) SecretPickupEvent.Item(itemEntity).postAndCatch()
            }
        }

        on<EntityEvent.Remove> {
            if (!DungeonUtils.inClear) return@on
            val entity = entity as? ItemEntity ?: return@on
            if (
                entity.distanceTo(mc.player ?: return@on) <= 6 &&
                entity.item.hoverName.string.containsOneOf(dungeonItemDrops, true)
            ) { if (PostGuard.wants<SecretPickupEvent.Item>()) SecretPickupEvent.Item(entity).postAndCatch() }
        }

        onReceive<ClientboundSoundPacket> {
            if (!DungeonUtils.inClear) return@onReceive
            if (volume == 0.1f) {
                val s = sound.value()
                if ((s == SoundEvents.BAT_HURT || s == SoundEvents.BAT_DEATH) && PostGuard.wants<SecretPickupEvent.Bat>()) SecretPickupEvent.Bat(this).postAndCatch()
            }
        }

        on<BlockInteractEvent> {
            if (!DungeonUtils.inDungeons) return@on
            val blockState = mc.level?.getBlockState(pos) ?: return@on
            if (blockState.block is SkullBlock) {
                val distance = mc.player?.eyePosition?.distanceToSqr(Vec3(pos)) ?: return@on
                if (distance > 23) return@on
            }

            if (isSecret(blockState, pos) && PostGuard.wants<SecretPickupEvent.Interact>()) SecretPickupEvent.Interact(pos, blockState).postAndCatch()
        }
    }

    // allow+modify and the packet listeners before them share one flatten per line (ChatLines)
    private fun plain(message: Component): String = ChatLines.of(message).plain

    // = replace(Regex("§."), "") (line ends kept); one flatten per line for all listeners on every thread
    @JvmStatic
    fun chatText(packet: ClientboundSystemChatPacket): String = ChatLines.of(packet.content()).stripped

    private val dungeonItemDrops = listOf(
        "Health Potion VIII Splash Potion", "Healing Potion 8 Splash Potion", "Healing Potion VIII Splash Potion", "Healing VIII Splash Potion", "Healing 8 Splash Potion",
        "Decoy", "Inflatable Jerry", "Spirit Leap", "Trap", "Training Weights", "Defuse Kit", "Dungeon Chest Key", "Treasure Talisman", "Revive Stone", "Architect's First Draft",
        "Secret Dye", "Candycomb"
    )
}