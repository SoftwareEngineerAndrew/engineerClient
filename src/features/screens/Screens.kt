package adm.features.screens

import adm.kit.Feature
import adm.line.Log
import adm.line.SessionLocation
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.ServerList
import net.minecraft.client.multiplayer.resolver.ServerAddress

object Screens : Feature("screens") {
    private const val HYPIXEL_HOST = "mc.hypixel.net"

    val fullbright by toggle("Fullbright", true)
    val cleanLoadingScreen by toggle("clean loading screen", true)
    val cleanMenus by toggle("clean menus", false)

    @Volatile private var pendingSkyblock = false
    @Volatile private var sendSkyblockNow = false
    private var joinedWorld = false
    private var inWorldTicks = 0
    private var pendingStartedAt = 0L

    init {
        on<SessionLocation> { loc ->
            if (!pendingSkyblock) return@on
            if (loc.type.equals("SKYBLOCK", ignoreCase = true)) {
                pendingSkyblock = false
                sendSkyblockNow = false
            } else {
                sendSkyblockNow = true
            }
        }

        tick {
            if (!pendingSkyblock) return@tick
            val mc = Minecraft.getInstance()
            val conn = mc.connection
            if (mc.level == null || mc.player == null || conn == null) {
                val elapsed = System.currentTimeMillis() - pendingStartedAt
                if (joinedWorld || elapsed > 30_000L || (elapsed > 1_000L && mc.gui.screen() is TitleScreen)) {
                    clearPendingSkyblock()
                }
                return@tick
            }
            joinedWorld = true
            if (!Log.isHypixelHost(mc.currentServer?.ip)) {
                clearPendingSkyblock()
                return@tick
            }
            inWorldTicks++
            if ((sendSkyblockNow && inWorldTicks >= 2) || inWorldTicks >= 30) {
                clearPendingSkyblock()
                conn.sendCommand("skyblock")
            }
        }
    }

    private fun clearPendingSkyblock() {
        pendingSkyblock = false
        sendSkyblockNow = false
        joinedWorld = false
        inWorldTicks = 0
    }

    @JvmStatic
    fun fullbrightOn(): Boolean = enabled && fullbright && !ecOn("visibility")

    @JvmStatic
    fun hidesLoadingScreen(): Boolean = enabled && cleanLoadingScreen && !ecOn("visibility")

    @JvmStatic
    fun cleansMenus(): Boolean = enabled && cleanMenus && !ecOn("visibility")

    @JvmStatic
    fun joinHypixel(parent: Screen, skyblock: Boolean) {
        val mc = Minecraft.getInstance()
        clearPendingSkyblock()
        if (skyblock) {
            pendingSkyblock = true
            pendingStartedAt = System.currentTimeMillis()
        }
        val data = findHypixelServer(mc) ?: ServerData("Hypixel", HYPIXEL_HOST, ServerData.Type.OTHER)
        ConnectScreen.startConnecting(parent, mc, ServerAddress.parseString(data.ip), data, false, null)
    }

    private fun findHypixelServer(mc: Minecraft): ServerData? = runCatching {
        val list = ServerList(mc).apply { load() }
        for (i in 0 until list.size()) {
            val s = list.get(i)
            val host = ServerAddress.parseString(s.ip).host.lowercase()
            if (host == HYPIXEL_HOST) return@runCatching s
        }
        null
    }.getOrNull()

    @JvmStatic
    fun modsScreen(parent: Screen): Screen? = runCatching {
        Class.forName("com.terraformersmc.modmenu.gui.ModsScreen")
            .getConstructor(Screen::class.java)
            .newInstance(parent) as Screen
    }.getOrNull()
}
