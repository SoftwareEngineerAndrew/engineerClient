package com.adm.utils

import com.adm.clickgui.settings.impl.MapSetting
import com.adm.events.TickEvent
import com.adm.events.core.onReceive
import com.adm.features.Module
import com.adm.features.ModuleManager
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.*
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket
import net.minecraft.util.Util

class PersonalBest(private val module: Module, name: String) {
    private val mapSetting = module.registerSetting(MapSetting(name, mutableMapOf<String, Float>()))
    fun time(name: String, time: Float, unit: String = "s§7!", message: String, sendMessage: Boolean = true) {
        val oldPB = mapSetting.value[name] ?: 9999f
        val msg = if (oldPB > time) { set(name, time); "§7(§d§lNew PB§r§7) Old PB was §8$oldPB" } else "§8(§7$oldPB§8)"
        if (sendMessage) modMessage("$message$time$unit $msg")
    }
    fun get(index: String): Float? = mapSetting.value[index]
    fun set(index: String, time: Float) { mapSetting.value[index] = time; ModuleManager.saveModule(module) }
    fun reset() { mapSetting.value.clear(); ModuleManager.saveConfigurations() }
}

class PingSamples {
    private val log = IntArray(40); private var count = 0
    @Volatile var newest = 0; private set; @Volatile var average = 0; private set; @Volatile var lowest = 0; private set
    val lowestTicks get() = (lowest + 49) / 50
    fun add(now: Long, sent: Long) {
        val ms = now - sent; if (ms !in 0..10_000L) return
        newest = ms.toInt(); log[count++ % 40] = newest
        val averaged = minOf(count, 20)
        average = (1..averaged).sumOf { log[(count - it) % 40] } / averaged
        lowest = (1..minOf(count, 40)).minOf { log[(count - it) % 40] }
    }
}

object ServerUtils {
    @JvmField @Volatile var lastPacketAt = System.currentTimeMillis()
    private const val SECOND_NANOS = 1_000_000_000L; private const val TPS_WINDOW_NANOS = 10_000_000_000L
    private val tickTimes = LongArray(256)
    @Volatile private var tickCount = 0; @Volatile private var worldStartCount = 0; @Volatile private var worldStart = 0L
    val serverTicks: Int get() = tickCount
    private var pingsThisWorld = false; private var lastBurst = 0L; private var burstTicks = 0; private var lastGameTime = -1L

    val averageTps: Float get() {
        val now = System.nanoTime(); val count = tickCount; val available = (count - worldStartCount).coerceIn(0, 256); var ticks = 0
        for (i in 1..available) { if (now - tickTimes[(count - i) and 255] > TPS_WINDOW_NANOS) break; ticks++ }
        val span = (now - worldStart).coerceAtMost(TPS_WINDOW_NANOS)
        return if (span < SECOND_NANOS / 2) 20f else ((ticks.toDouble() * SECOND_NANOS) / span.toDouble()).toFloat().coerceIn(0f, 20f)
    }

    @JvmStatic fun onPacket(packet: Packet<*>) {
        lastPacketAt = System.currentTimeMillis(); val now = System.nanoTime()
        when (packet) {
            is ClientboundPingPacket -> if (packet.id != 0) { pingsThisWorld = true; serverTick(now); return }
            is ClientboundLoginPacket, is ClientboundRespawnPacket -> { pingsThisWorld = false; lastGameTime = -1L; burstTicks = 0; worldStartCount = tickCount; worldStart = now; return }
        }
        if (pingsThisWorld || now - worldStart < 250_000_000L) return
        if (packet is ClientboundSetTimePacket) {
            val gt = packet.gameTime(); if (lastGameTime >= 0) repeat((gt - lastGameTime - burstTicks).coerceIn(0L, 40L).toInt()) { serverTick(now) }
            lastGameTime = gt; burstTicks = 0; lastBurst = now; return
        }
        if (now - lastBurst < 40_000_000L) return
        lastBurst = now; burstTicks++; serverTick(now)
    }

    private fun serverTick(now: Long) { val count = tickCount; tickTimes[count and 255] = now; tickCount = count + 1; TickEvent.Server.postAndCatch() }

    private val pings = PingSamples()
    val currentPing: Int get() = pings.newest; val averagePing: Int get() = pings.average
    val lowestPing: Int get() = pings.lowest; val lowestPingTicks: Int get() = pings.lowestTicks; val pingTicks: Int get() = (averagePing + 25) / 50
    private val tpsLog = FloatArray(20); private var tpsIndex = 0; private var tpsCount = 0

    fun getTpsString(): String {
        val tps = averageTps; if (tpsCount == 0) return "Current: ${tps.toFixed(1)}"
        val log = tpsLog.copyOf(tpsCount)
        return "Current: ${tps.toFixed(1)} (max/min/avg) ${log.max().toFixed(1)}/${log.min().toFixed(1)}/${log.average().toFloat().toFixed(1)}"
    }

    init {
        onReceive<ClientboundSetTimePacket> { tpsLog[tpsIndex] = averageTps; tpsIndex = (tpsIndex + 1) % 20; if (tpsCount < 20) tpsCount++ }
        onReceive<ClientboundPongResponsePacket> { pings.add(Util.getMillis(), time) }
    }
}
