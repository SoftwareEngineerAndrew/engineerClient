package com.engineerclient.misc

import com.engineerclient.party.PartyChat
import com.mojang.blaze3d.platform.InputConstants
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.MessageEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.sendCommand
import com.adm.utils.skyblock.LocationUtils
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress

object RandomStuff : Module(
    name = "Random Stuff",
    category = Category.custom("Engineer Client", 860, 10),
    description = "A collection of small unrelated QoL toggles.",
    key = null,
) {
    private val autoSprint by BooleanSetting("Auto Sprint", false, desc = "Always sprints.")
    fun sprints() = enabled && autoSprint
    private val noCursorReset by BooleanSetting("No Cursor Reset", false, desc = "Keeps the cursor where it was when a menu opens.")
    private val unhookTimeout by NumberSetting("Unhook Timeout", 150, 0..1000, 10, desc = "How long after a menu opens the cursor is kept.", unit = "ms").withDependency { noCursorReset }
    private var cursorClock = 0L
    private var hadScreen = false

    @JvmStatic
    fun shouldHookMouse(): Boolean = enabled && noCursorReset && System.currentTimeMillis() - cursorClock < unhookTimeout
    private val signEnterConfirms by BooleanSetting("Enter Confirms Sign", true, desc = "On a sign edit screen, Enter finishes it; Shift+Enter starts a new line.")

    private val blessOnLeave by BooleanSetting("Bless On Party Leave", true, desc = "Sends \"bless\" in party chat whenever someone leaves the party.")

    private val autoJoinSkyblock by BooleanSetting("Auto Join Skyblock", false, desc = "Each time you connect to Hypixel (Prism's join on launch, the server list...), /skyblock goes out right after you land, and again until you're on Skyblock.")
    private val skyblockDelay by NumberSetting("Skyblock Join Delay", 0.2, 0.0..3.0, 0.05, desc = "How long after landing on Hypixel the first /skyblock goes out.", unit = "s").withDependency { autoJoinSkyblock }

    private val partyLeaveRegex = Regex("^(?:\\[[^]]*?] ?)?\\w{1,16} has left the party\\.$")
    private const val BLESS_COOLDOWN_MS = 10_000L
    private var lastBless = 0L

    private var pendingSkyblockJoin = false
    private var skyblockConnection: net.minecraft.network.Connection? = null
    private var ticksUntilSkyblock = -1
    private var attempts = 0

    fun joinHypixel(screen: net.minecraft.client.gui.screens.Screen) = connect(screen)

    private fun connect(screen: net.minecraft.client.gui.screens.Screen) {
        ConnectScreen.startConnecting(
            screen,
            mc,
            ServerAddress.parseString(HYPIXEL_ADDRESS),
            ServerData("Hypixel", HYPIXEL_ADDRESS, ServerData.Type.OTHER),
            false,
            // null, not an empty TransferState: any non-null value tells the server this is a transfer,
            // which it rejects with "you cannot transfer to this server".
            null,
        )
    }

    private const val HYPIXEL_ADDRESS = "hypixel.net"
    // A retry sent while the transfer is under way gets "Please don't spam the command!", so they're far apart.
    private const val RETRY_TICKS = 60
    private const val TRANSFER_TICKS = 60   // a server switch mid-way means the transfer is happening
    private const val MAX_ATTEMPTS = 5

    // Smooth sampling only in ADM's menu, and only where a font pixel doesn't land on whole screen pixels.
    fun inClickGui(): Boolean = mc.gui.screen() === com.engineerclient.gui.AdmClickGui

    fun smoothsGuiText(scale: Float): Boolean {
        val px = scale * mc.window.guiScale
        return kotlin.math.abs(px - kotlin.math.round(px)) > 0.01f
    }

    // Skyblock only: every sign edit screen there is a search box, never a sign you're writing four lines on.
    fun signEnterFinishes(key: Int): Boolean =
        enabled && signEnterConfirms && LocationUtils.isInSkyblock &&
            (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER)

    init {
        on<com.adm.events.TickEvent.End> {
            val open = mc.gui.screen() != null
            if (open || hadScreen) cursorClock = System.currentTimeMillis()
            hadScreen = open
        }
        on<MessageEvent.Chat> {
            // Rate limited: a party filling and emptying would otherwise get you muted for spam.
            if (blessOnLeave && partyLeaveRegex.matches(message) && System.currentTimeMillis() - lastBless >= BLESS_COOLDOWN_MS) {
                lastBless = System.currentTimeMillis(); PartyChat.say("bless")
            }
        }

        // Hypixel moves you to Skyblock through the configuration phase, which fires JOIN again on the same
        // connection: that's the transfer, not a new connection.
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.JOIN.register { handler, _, client ->
            val ip = client.currentServer?.ip?.lowercase().orEmpty()
            val wasPending = pendingSkyblockJoin
            val countdown = ticksUntilSkyblock
            // A countdown cut short by a disconnect must not carry on into the next world.
            pendingSkyblockJoin = false
            ticksUntilSkyblock = -1
            if (!enabled || !autoJoinSkyblock || !ip.contains("hypixel")) return@register
            val connection = handler.connection
            if (connection === skyblockConnection) {
                if (wasPending) {
                    pendingSkyblockJoin = true
                    ticksUntilSkyblock = if (attempts > 0) TRANSFER_TICKS else countdown
                }
                return@register
            }
            skyblockConnection = connection
            pendingSkyblockJoin = true
            attempts = 0
            ticksUntilSkyblock = (skyblockDelay * 20).toInt()
            // Sent as a packet: Fabric's client commands aren't set up this early and would swallow it.
            if (ticksUntilSkyblock == 0) {
                attempts = 1
                handler.send(net.minecraft.network.protocol.game.ServerboundChatCommandPacket("skyblock"))
                ticksUntilSkyblock = RETRY_TICKS
            }
        }

        // Lobby to Skyblock is the same dimension, so no LevelEvent.Load comes, only the respawn packet.
        onReceive<net.minecraft.network.protocol.game.ClientboundRespawnPacket> {
            if (!enabled || !autoJoinSkyblock || !pendingSkyblockJoin || attempts == 0) return@onReceive
            ticksUntilSkyblock = TRANSFER_TICKS
        }

        // The lobby can ignore a command sent before it's ready, so /skyblock is retried every 3 s. Raw client ticks
        // because ADM's TickEvent.End needs a world, and they also run with the module off to end the countdown.
        ClientTickEvents.END_CLIENT_TICK.register { client ->
            if (!pendingSkyblockJoin || ticksUntilSkyblock < 0) return@register
            if (!enabled || !autoJoinSkyblock || LocationUtils.isInSkyblock || attempts >= MAX_ATTEMPTS) { pendingSkyblockJoin = false; ticksUntilSkyblock = -1; return@register }
            if (client.player == null || ticksUntilSkyblock-- > 0) return@register
            attempts++
            sendCommand("skyblock")
            ticksUntilSkyblock = RETRY_TICKS
        }
    }
}
