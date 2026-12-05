package com.devgineerclient.misc

import com.devgineerclient.DevgineerClient
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.ServerList
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket

// Connects to launch quick-play server (--quickPlayMultiplayer) during first resource load: resolve, login, session join, config phase need no textures.
// Only switch to play held till load done (EarlyJoinHoldMixin -> hold); play packets wait in socket (conn stops reading at config end).
// QuickPlayMixin skips vanilla connect via skipQuickPlay. Off: Fast Launch > Early Join or -Ddc.earlyJoin=false.
object EarlyJoin {
    @JvmStatic var started = false
        private set
    private var held: Pair<ClientConfigurationPacketListenerImpl, ClientboundFinishConfigurationPacket>? = null
    private var heldAt = 0L

    fun install() {
        if (System.getProperty("dc.earlyJoin") == "false") return
        val args = FabricLoader.getInstance().getLaunchArguments(false)
        val address = args.indexOf("--quickPlayMultiplayer").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) } ?: return
        ClientLifecycleEvents.CLIENT_STARTED.register { mc -> if (!mc.isGameLoadFinished && FastLaunch.earlyJoin) connect(mc, address) }
        ClientTickEvents.END_CLIENT_TICK.register { mc ->
            val (listener, packet) = held ?: return@register
            if (!mc.isGameLoadFinished) return@register
            held = null
            DevgineerClient.logger.info("[dc] early join: the switch to play waited {} ms for the resource load", (System.nanoTime() - heldAt) / 1_000_000)
            if (listener.isAcceptingMessages) listener.handleConfigurationFinished(packet)
        }
    }

    private fun connect(mc: Minecraft, address: String) = runCatching {
        // ~QuickPlay.joinMultiplayerWorld but unlisted server not saved: name would be untranslated key (langs load w/ resources).
        val list = ServerList(mc).apply { load() }
        val data = list.get(address) ?: ServerData(address, address, ServerData.Type.OTHER)
        ConnectScreen.startConnecting(JoinMultiplayerScreen(TitleScreen()), mc, ServerAddress.parseString(address), data, true, null)
        started = true
        DevgineerClient.logger.info("[dc] early join: connecting to {} during the resource load", address)
    }.onFailure { DevgineerClient.logger.warn("[dc] early join failed, quick play will connect after the load", it) }

    @JvmStatic
    fun hold(listener: ClientConfigurationPacketListenerImpl, packet: ClientboundFinishConfigurationPacket): Boolean {
        if (Minecraft.getInstance().isGameLoadFinished) return false
        held = listener to packet
        heldAt = System.nanoTime()
        return true
    }

    @JvmStatic
    fun skipQuickPlay() = started && Minecraft.getInstance().gui.screen() !is DisconnectedScreen
}
