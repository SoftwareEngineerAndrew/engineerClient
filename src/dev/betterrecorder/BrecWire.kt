package com.devgineerclient.betterrecorder

import com.devgineerclient.recorder.Rec
import com.devgineerclient.recorder.RecorderSession
import com.devgineerclient.recorder.WireTap
import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufUtil
import net.minecraft.network.ConnectionProtocol
import net.minecraft.network.ProtocolInfo
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.network.protocol.cookie.ServerboundCookieResponsePacket
import net.minecraft.network.protocol.game.ClientboundRespawnPacket
import net.minecraft.network.protocol.login.ServerboundKeyPacket

// Raw copy of every game-connection frame both ways, on the netty thread; the lock is only held for a list append.
// The prelude (configuration phase and play login) is kept per connection so a mid-world recording still decodes.
// The world buffer keeps play frames since the world began, so chunks sent before ADR knows it's a run are recorded.
object BrecWire {
    class Frame(val seq: Long, val ns: Long, val tick: Int, val dir: Int, val phase: Int, val bytes: ByteArray?, val len: Int)

    private val lock = Any()
    private val prelude = ArrayList<Frame>()
    private var preludeBytes = 0L
    private val world = ArrayList<Frame>()
    private var worldBytes = 0L
    var worldDropped = 0L; private set
    private var lastPhase: ConnectionProtocol? = null
    private var lastIn: Frame? = null

    @Volatile var on = false
    @Volatile var buffering = false
    @Volatile var tick = 0

    private var live: RecorderSession? = null
    private var times = LongArray(1024)
    private var timesN = 0

    fun inbound(info: ProtocolInfo<*>, buf: ByteBuf) {
        if (!on || info.flow() != PacketFlow.CLIENTBOUND) return
        val phase = info.id()
        if (phase == ConnectionProtocol.STATUS || phase == ConnectionProtocol.HANDSHAKING) return
        frame(0, phase, buf, buf.readerIndex(), buf.readableBytes(), false)
    }

    fun decoded(out: List<Any?>) {
        if (on && out.lastOrNull() is ClientboundRespawnPacket) respawned()
    }

    fun outbound(info: ProtocolInfo<*>, packet: Packet<*>, out: ByteBuf, start: Int) {
        if (!on || info.flow() != PacketFlow.SERVERBOUND) return
        val phase = info.id()
        if (phase == ConnectionProtocol.STATUS || phase == ConnectionProtocol.HANDSHAKING) return
        val len = out.writerIndex() - start
        if (len < 0) return
        // The encryption key and cookies are left out (their length kept); everything else is the record.
        val withheld = packet is ServerboundKeyPacket || packet is ServerboundCookieResponsePacket
        frame(1, phase, out, start, len, withheld)
    }

    private fun frame(dir: Int, phase: ConnectionProtocol, buf: ByteBuf, at: Int, len: Int, withheld: Boolean) {
        synchronized(lock) {
            val was = lastPhase
            lastPhase = phase
            if (phase == ConnectionProtocol.LOGIN) {
                // A new connection: nothing from the last one applies.
                if (was != ConnectionProtocol.LOGIN) { clearPrelude(); clearWorld() }
                return
            }
            // A play frame nobody wants (not live, the world buffer off or full) is not even copied.
            val s = live
            if (phase == ConnectionProtocol.PLAY && was == ConnectionProtocol.PLAY && s == null) {
                if (dir == 0) lastIn = null
                if (!buffering) return
                if (worldBytes + len > WORLD_CAP) {
                    worldDropped++
                    // Still kept aside if small: it may be the respawn that starts the next world (warping from a full hub).
                    if (dir == 0 && len <= 1024) lastIn = Frame(Rec.nextSeq(), System.nanoTime(), tick, 0, WireTap.phaseId(phase), ByteBufUtil.getBytes(buf, at, len), len)
                    return
                }
            }
            val bytes = if (withheld) null else ByteBufUtil.getBytes(buf, at, len)
            val f = Frame(Rec.nextSeq(), System.nanoTime(), tick, dir, WireTap.phaseId(phase), bytes, len)
            if (phase == ConnectionProtocol.CONFIGURATION) {
                // A reconfiguration starts the prelude over.
                if (was == ConnectionProtocol.PLAY) { clearPrelude(); clearWorld() }
                addPrelude(f)
                if (s != null) toLive(s, f, withheld)
                return
            }
            if (was == ConnectionProtocol.CONFIGURATION) {
                // The first play frame is the login packet: the world starts with it.
                addPrelude(f)
                clearWorld()
                if (s != null) toLive(s, f, withheld)
                return
            }
            if (dir == 0) lastIn = f
            if (s != null) { toLive(s, f, withheld); return }
            world += f; worldBytes += len + 48
        }
    }

    private fun toLive(s: RecorderSession, f: Frame, withheld: Boolean) {
        s.raw(f.seq, f.dir, f.phase, f.bytes, withheld, f.len)
        if (timesN + 2 > times.size) times = times.copyOf(times.size * 2)
        times[timesN++] = f.seq; times[timesN++] = f.ns
    }

    private fun respawned() {
        synchronized(lock) {
            clearWorld()
            val f = lastIn
            if (live == null && buffering && f != null) { world += f; worldBytes = f.len + 48L }
        }
    }

    // All under the frame lock so nothing is missed or reordered between the buffers and live frames.
    fun goLive(s: RecorderSession): Pair<List<Frame>, Long> = synchronized(lock) {
        val out = ArrayList<Frame>(prelude.size + world.size)
        out += prelude; out += world
        for (f in out) s.raw(f.seq, f.dir, f.phase, f.bytes, f.bytes == null && f.len > 0, f.len)
        val dropped = worldDropped
        clearWorld()
        live = s
        timesN = 0
        out to dropped
    }

    fun stopLive(s: RecorderSession) = synchronized(lock) { if (live === s) { live = null; timesN = 0 } }

    fun drainTimes(): LongArray = synchronized(lock) { times.copyOf(timesN).also { timesN = 0 } }

    fun dropWorld() { if (worldBytes > 0) synchronized(lock) { if (live == null) clearWorld() } }

    fun reset() = synchronized(lock) { clearPrelude(); clearWorld(); lastPhase = null; lastIn = null; live = null; timesN = 0 }

    private fun addPrelude(f: Frame) {
        if (preludeBytes + f.len > PRELUDE_CAP) return
        prelude += f; preludeBytes += f.len + 48
    }

    private fun clearPrelude() { prelude.clear(); preludeBytes = 0; lastIn = null }
    private fun clearWorld() { world.clear(); worldBytes = 0; worldDropped = 0 }

    private const val PRELUDE_CAP = 16L shl 20
    private const val WORLD_CAP = 48L shl 20
}
