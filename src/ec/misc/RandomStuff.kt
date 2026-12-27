package com.engineerclient.misc

import com.engineerclient.party.PartyChat
import com.mojang.blaze3d.platform.InputConstants
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.events.MessageEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.sendCommand
import adm.ec.skyblock.LocationUtils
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
    private val unhookTimeout by NumberSetting("Unhook Timeout", 400, 0..2000, 10, desc = "How long after a menu opens the cursor is kept.", unit = "ms").withDependency { noCursorReset }
    private var cursorClock = 0L
    private var hadScreen = false

    @JvmStatic
    fun markCursorClosed() {
        cursorClock = System.currentTimeMillis()
    }

    @JvmStatic
    fun shouldHookMouse(): Boolean = enabled && noCursorReset && System.currentTimeMillis() - cursorClock < unhookTimeout
    private val signEnterConfirms by BooleanSetting("Enter Confirms Sign", true, desc = "On a sign edit screen, Enter finishes it; Shift+Enter starts a new line.")

    private val blessOnLeave by BooleanSetting("Bless On Party Leave", true, desc = "Sends \"bless\" in party chat whenever someone leaves the party.")

    private val autoJoinSkyblock by BooleanSetting("Auto Join Skyblock", false, desc = "Each time you connect to Hypixel (Prism's join on launch, the server list...), /skyblock goes out right after you land, and again until you're on Skyblock.")
    private val skyblockDelay by NumberSetting("Skyblock Join Delay", 0.2, 0.0..3.0, 0.05, desc = "How long after landing on Hypixel the first /skyblock goes out.", unit = "s").withDependency { autoJoinSkyblock }

    private val partyLeaveRegex = Regex("^(?:\\[[^]]*?] ?)?\\w{1,16} has left the party\\.$")
    private const val BLESS_COOLDOWN_MS = 10_000L
    private var lastBless = 0L

    @Volatile private var pendingSkyblockJoin = false
    @Volatile private var skyblockConnection: net.minecraft.network.Connection? = null
    @Volatile private var ticksUntilSkyblock = -1
    @Volatile private var attempts = 0

    fun joinHypixel(screen: net.minecraft.client.gui.screens.Screen) = connect(screen)

    private fun connect(screen: net.minecraft.client.gui.screens.Screen) {
        ConnectScreen.startConnecting(
            screen,
            mc,
            ServerAddress.parseString(HYPIXEL_ADDRESS),
            ServerData("Hypixel", HYPIXEL_ADDRESS, ServerData.Type.OTHER),
            false,
            // must be null, not empty TransferState: ConnectScreen$1.run() null-checks it for transferConnection flag; any non-null -> server rejects "you cannot transfer to this server"
            null,
        )
    }

    private const val HYPIXEL_ADDRESS = "hypixel.net"
    // retry during transfer gets "Please don't spam the command!" -> spaced 3s apart
    private const val RETRY_TICKS = 60
    private const val TRANSFER_TICKS = 60   // a server switch mid-way means the transfer is happening
    private const val MAX_ATTEMPTS = 5

    // smooth text sampling (ClickGuiTextMixin): only in ADM menu, only where font px isn't whole screen px
    fun inClickGui(): Boolean = mc.gui.screen() is adm.kit.menu.MenuScreen

    fun smoothsGuiText(scale: Float): Boolean {
        val px = scale * mc.window.guiScale
        return kotlin.math.abs(px - kotlin.math.round(px)) > 0.01f
    }

    // read by SignEnterMixin. Skyblock only = safety: every sign screen there is a search box (Bazaar, AH...), never a 4-line sign. Arrow keys still move lines
    fun signEnterFinishes(key: Int): Boolean =
        enabled && signEnterConfirms && LocationUtils.isInSkyblock &&
            (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER)

    init {
        on<adm.ec.events.TickEvent.End> {
            val open = mc.gui.screen() != null
            if (open || hadScreen) cursorClock = System.currentTimeMillis()
            hadScreen = open
        }
        on<MessageEvent.Chat> {
            // rate limited (BLESS_COOLDOWN_MS): party churn would get you muted for spam
            if (blessOnLeave && partyLeaveRegex.matches(text) && System.currentTimeMillis() - lastBless >= BLESS_COOLDOWN_MS) {
                lastBless = System.currentTimeMillis(); PartyChat.say("bless")
            }
        }

        // Auto Join Skyblock: new Hypixel connection starts countdown. Hypixel moves you to SB via config phase (resource pack then) -> JOIN fires again on same connection = transfer, not new connection
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.JOIN.register { handler, _, client ->
            val ip = client.currentServer?.ip?.lowercase().orEmpty()
            val wasPending = pendingSkyblockJoin
            val countdown = ticksUntilSkyblock
            // any new connection drops pending countdown: must not carry into next world
            pendingSkyblockJoin = false
            ticksUntilSkyblock = -1
            if (!enabled || !autoJoinSkyblock || (!ip.contains("hypixel") && !adm.line.Core.server.contains("hypixel", ignoreCase = true))) return@register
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
            // immediate, as packet: Fabric client commands not set up this early, would swallow it
            if (ticksUntilSkyblock == 0) {
                attempts = 1
                handler.send(net.minecraft.network.protocol.game.ServerboundChatCommandPacket("skyblock"))
                ticksUntilSkyblock = RETRY_TICKS
            }
        }

        // post-/skyblock server switch = transfer; lobby->SB same dimension so no LevelEvent.Load, only respawn packet
        onReceive<net.minecraft.network.protocol.game.ClientboundRespawnPacket> {
            if (!enabled || !autoJoinSkyblock || !pendingSkyblockJoin || attempts == 0) return@onReceive
            ticksUntilSkyblock = TRANSFER_TICKS
        }

        // lobby may ignore early cmd -> /skyblock after skyblockDelay, then every 3s until ADM sees SB scoreboard. Raw client ticks: ADM TickEvent.End needs a world; also run w/ module off -> turning off ends countdown
        ClientTickEvents.END_CLIENT_TICK.register { client ->
            com.engineerclient.EngineerClient.safely("auto join skyblock") {
                if (!pendingSkyblockJoin || ticksUntilSkyblock < 0) return@safely
                if (!enabled || !autoJoinSkyblock || LocationUtils.isInSkyblock || attempts >= MAX_ATTEMPTS) { pendingSkyblockJoin = false; ticksUntilSkyblock = -1; return@safely }
                if (client.player == null || ticksUntilSkyblock-- > 0) return@safely
                attempts++
                sendCommand("skyblock")
                ticksUntilSkyblock = RETRY_TICKS
            }
        }
    }
}
