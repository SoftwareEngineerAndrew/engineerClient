package com.adm.utils

import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.PostGuard
import com.adm.events.core.onReceive
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.network.protocol.PacketType
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.resources.Identifier
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundRespawnPacket
import net.minecraft.network.protocol.game.ClientboundSetTimePacket
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket
import net.minecraft.util.Util

object ServerUtils {
    @JvmField @Volatile var lastPacketAt = System.currentTimeMillis()
    private const val SECOND_NANOS = 1_000_000_000L
    private const val TPS_WINDOW_NANOS = 10_000_000_000L
    private const val BURST_GAP_NANOS = 40_000_000L
    private const val PING_WAIT_NANOS = 250_000_000L
    private const val TICK_MASK = 255

    private val tickTimes = LongArray(256)
    @Volatile
    private var tickCount = 0
    @Volatile
    private var worldStartCount = 0
    @Volatile
    private var worldStart = 0L

    val serverTicks: Int
        get() = tickCount

    private var pingsThisWorld = false
    private var lastBurst = 0L
    private var burstTicks = 0
    private var lastGameTime = -1L

    val averageTps: Float
        get() {
            val now = System.nanoTime()
            val count = tickCount
            val available = (count - worldStartCount).coerceIn(0, tickTimes.size)
            var ticks = 0
            for (i in 1..available) {
                if (now - tickTimes[(count - i) and TICK_MASK] > TPS_WINDOW_NANOS) break
                ticks++
            }
            val span = (now - worldStart).coerceAtMost(TPS_WINDOW_NANOS)
            if (span < SECOND_NANOS / 2) return 20f
            return ((ticks.toDouble() * SECOND_NANOS) / span.toDouble()).toFloat().coerceIn(0f, 20f)
        }

    // Hypixel sends ping packet every tick; other servers only flush a packet burst per tick + time update per second.
    @JvmStatic
    fun onPacket(packet: Packet<*>) {
        lastPacketAt = System.currentTimeMillis()
        val now = System.nanoTime()
        when (packet) {
            is ClientboundPingPacket -> if (packet.id != 0) {
                pingsThisWorld = true
                serverTick(now)
                return
            }
            is ClientboundLoginPacket, is ClientboundRespawnPacket -> {
                pingsThisWorld = false
                lastGameTime = -1L
                burstTicks = 0
                worldStartCount = tickCount
                worldStart = now
                return
            }
        }
        if (pingsThisWorld || now - worldStart < PING_WAIT_NANOS) return
        if (packet is ClientboundSetTimePacket) {
            val gameTime = packet.gameTime()
            if (lastGameTime >= 0) repeat((gameTime - lastGameTime - burstTicks).coerceIn(0L, 40L).toInt()) { serverTick(now) }
            lastGameTime = gameTime
            burstTicks = 0
            lastBurst = now
            return
        }
        if (now - lastBurst < BURST_GAP_NANOS) return
        lastBurst = now
        burstTicks++
        serverTick(now)
    }

    private fun serverTick(now: Long) {
        val count = tickCount
        tickTimes[count and TICK_MASK] = now
        tickCount = count + 1
        TickEvent.Server.postAndCatch()
        if (EventBus.hasListeners(TickEvent.ServerClient::class.java)) queueClientTick(count + 1)
    }

    // Queued on the client's packet queue ahead of the packet that marked the tick (this runs before Connection hands it
    // on), so TickEvent.ServerClient runs on the client thread exactly where that tick's packets are handled.
    private class ServerTickMarker(val tick: Int, val arrivedMs: Long) : Packet<ClientGamePacketListener> {
        override fun type(): PacketType<ServerTickMarker> = MARKER_TYPE
        override fun handle(listener: ClientGamePacketListener) { if (PostGuard.wants(TickEvent.ServerClient::class.java)) TickEvent.ServerClient(tick, arrivedMs).postAndCatch() }
    }
    private val MARKER_TYPE = PacketType<ServerTickMarker>(PacketFlow.CLIENTBOUND, Identifier.fromNamespaceAndPath("engineerclient", "server_tick"))

    // client-side only, never on the wire: packet loggers skip it
    @JvmStatic
    fun isTickMarker(p: Packet<*>): Boolean = p is ServerTickMarker

    private fun queueClientTick(tick: Int) {
        val mc = Minecraft.getInstance()
        val listener = mc.connection ?: return
        try { mc.packetProcessor().scheduleIfPossible<ClientGamePacketListener>(listener, ServerTickMarker(tick, System.currentTimeMillis())) }
        catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private val pings = PingSamples()
    val currentPing: Int get() = pings.newest
    val averagePing: Int get() = pings.average
    val lowestPing: Int get() = pings.lowest
    val lowestPingTicks: Int get() = pings.lowestTicks

    // Server event arrives ping/2 late, click takes ping/2 to arrive: act this many ticks early.
    val pingTicks: Int get() = (averagePing + 25) / 50

    private const val TPS_HISTORY = 20

    private val tpsLog = FloatArray(TPS_HISTORY)
    private var tpsIndex = 0
    private var tpsCount = 0

    private fun addTpsSample(tps: Float) {
        tpsLog[tpsIndex] = tps
        tpsIndex = (tpsIndex + 1) % TPS_HISTORY
        if (tpsCount < TPS_HISTORY) tpsCount++
    }

    fun getTpsString(): String {
        val tps = averageTps
        if (tpsCount == 0) return "Current: ${tps.toFixed(1)}"
        val log = tpsLog.copyOf(tpsCount)
        return "Current: ${tps.toFixed(1)} (max/min/avg) ${log.max().toFixed(1)}/${log.min().toFixed(1)}/${log.average().toFloat().toFixed(1)}"
    }

    init {
        onReceive<ClientboundSetTimePacket> { addTpsSample(averageTps) }

        onReceive<ClientboundPongResponsePacket> { pings.add(Util.getMillis(), time) }
    }
}
