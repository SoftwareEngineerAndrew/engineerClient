package com.devgineerclient.betterrecorder

import com.devgineerclient.recorder.*
import io.netty.buffer.*
import net.minecraft.network.*
import net.minecraft.network.protocol.*
import net.minecraft.network.protocol.cookie.ServerboundCookieResponsePacket
import net.minecraft.network.protocol.game.ClientboundRespawnPacket
import net.minecraft.network.protocol.login.ServerboundKeyPacket

object BrecWire {
    class Frame(val seq: Long, val ns: Long, val tick: Int, val dir: Int, val phase: Int, val bytes: ByteArray?, val len: Int)
    private val lock = Any(); private val prelude = ArrayList<Frame>(); private var preludeBytes = 0L
    private val world = ArrayList<Frame>(); private var worldBytes = 0L; var worldDropped = 0L; private set
    private var lastPhase: ConnectionProtocol? = null; private var lastIn: Frame? = null
    private val overflowBuf = ByteArray(1024); private var overflowLen = -1; private var overflowSeq = 0L; private var overflowNs = 0L; private var overflowTick = 0; private var overflowPhase = 0
    @Volatile var on = false; @Volatile var buffering = false; @Volatile var tick = 0
    private var live: RecorderSession? = null; private var times = LongArray(1024); private var timesN = 0

    fun inbound(info: ProtocolInfo<*>, buf: ByteBuf) { if (on && info.flow() == PacketFlow.CLIENTBOUND) info.id().takeIf { it != ConnectionProtocol.STATUS && it != ConnectionProtocol.HANDSHAKING }?.let { frame(0, it, buf, buf.readerIndex(), buf.readableBytes(), false) } }
    fun decoded(out: List<Any?>) { if (on && out.lastOrNull() is ClientboundRespawnPacket) respawned() }
    fun outbound(info: ProtocolInfo<*>, packet: Packet<*>, out: ByteBuf, start: Int) {
        if (!on || info.flow() != PacketFlow.SERVERBOUND) return
        val phase = info.id(); if (phase == ConnectionProtocol.STATUS || phase == ConnectionProtocol.HANDSHAKING) return
        val len = out.writerIndex() - start; if (len >= 0) frame(1, phase, out, start, len, packet is ServerboundKeyPacket || packet is ServerboundCookieResponsePacket)
    }

    private fun frame(dir: Int, phase: ConnectionProtocol, buf: ByteBuf, at: Int, len: Int, withheld: Boolean): Unit = synchronized(lock) {
        val was = lastPhase; lastPhase = phase
        if (phase == ConnectionProtocol.LOGIN) { if (was != ConnectionProtocol.LOGIN) { clearPrelude(); clearWorld() }; return }
        val s = live
        if (phase == ConnectionProtocol.PLAY && was == ConnectionProtocol.PLAY && s == null) {
            if (dir == 0) { lastIn = null; overflowLen = -1 }; if (!buffering) return
            if (worldBytes + len > 48L shl 20) { worldDropped++; if (dir == 0 && len in 0..1024) { buf.getBytes(at, overflowBuf, 0, len); overflowLen = len; overflowSeq = Rec.nextSeq(); overflowNs = System.nanoTime(); overflowTick = tick; overflowPhase = WireTap.phaseId(phase) }; return }
        }
        val f = Frame(Rec.nextSeq(), System.nanoTime(), tick, dir, WireTap.phaseId(phase), if (withheld) null else ByteBufUtil.getBytes(buf, at, len), len)
        if (phase == ConnectionProtocol.CONFIGURATION || was == ConnectionProtocol.CONFIGURATION) {
            if (phase == ConnectionProtocol.CONFIGURATION && was == ConnectionProtocol.PLAY) { clearPrelude(); clearWorld() } else if (was == ConnectionProtocol.CONFIGURATION) clearWorld()
            if (preludeBytes + f.len <= 16L shl 20) { prelude += f; preludeBytes += f.len + 48 }; if (s != null) toLive(s, f, withheld); return
        }
        if (dir == 0) { lastIn = f; overflowLen = -1 }
        if (s != null) toLive(s, f, withheld) else { world += f; worldBytes += len + 48 }
    }

    private fun toLive(s: RecorderSession, f: Frame, withheld: Boolean) { s.raw(f.seq, f.dir, f.phase, f.bytes, withheld, f.len); if (timesN + 2 > times.size) times = times.copyOf(times.size * 2); times[timesN++] = f.seq; times[timesN++] = f.ns }
    private fun respawned() = synchronized(lock) { clearWorld(); if (live == null && buffering) { val f = lastIn ?: if (overflowLen >= 0) Frame(overflowSeq, overflowNs, overflowTick, 0, overflowPhase, overflowBuf.copyOf(overflowLen), overflowLen) else null; overflowLen = -1; if (f != null) { world += f; worldBytes = f.len + 48L } } }
    fun goLive(s: RecorderSession): Pair<List<Frame>, Long> = synchronized(lock) { val out = ArrayList<Frame>(prelude.size + world.size); out += prelude; out += world; for (f in out) s.raw(f.seq, f.dir, f.phase, f.bytes, f.bytes == null && f.len > 0, f.len); val d = worldDropped; clearWorld(); live = s; timesN = 0; out to d }
    fun stopLive(s: RecorderSession) = synchronized(lock) { if (live === s) { live = null; timesN = 0 } }
    fun drainTimes(): LongArray = synchronized(lock) { times.copyOf(timesN).also { timesN = 0 } }
    fun dropWorld() { if (worldBytes > 0) synchronized(lock) { if (live == null) clearWorld() } }
    fun reset() = synchronized(lock) { clearPrelude(); clearWorld(); lastPhase = null; lastIn = null; live = null; timesN = 0 }
    private fun clearPrelude() { prelude.clear(); preludeBytes = 0; lastIn = null }; private fun clearWorld() { world.clear(); worldBytes = 0; worldDropped = 0 }
}
