package com.engineerclient.pov

import java.net.*
import java.nio.ByteBuffer
import java.security.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import javax.crypto.*
import javax.crypto.spec.*

// PoseShare transport over Cloudflare TURN (RFC 8656 subset, ChannelData + AES-GCM).
class TurnLink(
    private val sink: (slot: Int, kind: Int, body: ByteArray) -> Unit,
    private val log: (String) -> Unit,
    private val host: String = "turn.cloudflare.com",
    private val port: Int = 3478,
    private val anyOrder: Set<Int> = emptySet(),
) {
    enum class State { OFF, ALLOCATING, READY, FAILED }

    class Peer(val slot: Int, val addr: InetSocketAddress, val key: SecretKeySpec) {
        val channel = 0x4000 + slot; val sent = AtomicLong(); val pings = ConcurrentHashMap<Int, Long>()
        @Volatile var heard = 0L; @Volatile var heardAt = 0L; @Volatile var rttMs = -1.0; @Volatile var theirRelayMs = -1
        @Volatile var bound = false; @Volatile var framesIn = 0L; @Volatile var lost = 0L; @Volatile var missedAt = Long.MIN_VALUE / 2
        var bindAt = 0L; var lastOut = 0L; var seen = 0L
        fun live(now: Long) = now - heardAt < LIVE_MS
        fun sure(now: Long) = now - heardAt < SURE_MS && now - missedAt >= MISSED_FOR_MS
        fun fresh(ctr: Long, late: Boolean) = ctr > heard || (late && (heard - ctr) in 1..63 && (seen ushr (heard - ctr).toInt()) and 1L == 0L)
        fun mark(ctr: Long) {
            if (ctr > heard) {
                val shift = ctr - heard; if (heard > 0 && shift > 1) lost += shift - 1
                seen = (if (shift >= 64) 0L else seen shl shift.toInt()) or 1L; heard = ctr
            } else { seen = seen or (1L shl (heard - ctr).toInt()); if (lost > 0) lost-- }
        }
    }

    private class Tx(val method: Int, val slot: Int, val sentAt: Long, val tries: Int)
    @Volatile var state = State.OFF; private set; @Volatile var problem: String? = null; private set
    @Volatile var serverRttMs = -1.0; private set; @Volatile var relayed: String? = null; private set
    @Volatile var lifetimeS = 0; private set; @Volatile var needsCredentials = false; private set; @Volatile var myRelayMs = -1
    val framesOut = AtomicLong(); val bytesOut = AtomicLong(); val bytesIn = AtomicLong()

    private val peers = ConcurrentHashMap<Int, Peer>(); private val byChannel = ConcurrentHashMap<Int, Peer>()
    private val txs = ConcurrentHashMap<ByteBuffer, Tx>(); @Volatile private var socket: DatagramSocket? = null
    private var mySlot = 0; private var user = ""; private var pass = ""
    @Volatile private var realm: ByteArray? = null; @Volatile private var nonce: ByteArray? = null; @Volatile private var authKey: ByteArray? = null
    private var authTried = false; private var refreshAt = 0L; private var bindingAt = 0L; private var retryAt = 0L
    private var backoff = 5_000L; private var opens = 0; private var reported: String? = null
    private val random = SecureRandom(); private var window = 0L; private var count = 0
    private val ciphers = ThreadLocal.withInitial { Cipher.getInstance("AES/GCM/NoPadding") }
    private val nonces = ThreadLocal.withInitial { ByteArray(12) }
    @Volatile private var mapped: InetSocketAddress? = null; private var quietCheckAt = 0L; private var sendFailed = 0
    val running get() = state != State.OFF; val ready get() = state == State.READY

    @Synchronized fun start(user: String, pass: String, slot: Int) {
        mySlot = slot; if (state != State.OFF && user == this.user && pass == this.pass) return
        stop(); this.user = user; this.pass = pass; needsCredentials = false; backoff = 5_000L; open()
    }

    @Synchronized private fun open() {
        state = State.ALLOCATING; problem = null; realm = null; nonce = null; authKey = null; authTried = false
        mapped = null; relayed = null; txs.clear(); peers.values.forEach { it.bound = false }; val gen = ++opens
        fun failIfCurrent(why: String) = synchronized(this) { if (state == State.ALLOCATING && socket == null && gen == opens) fail(why) }
        Thread.ofPlatform().name("engineerclient-pov-turn").daemon(true).start {
            val addr = runCatching { InetAddress.getAllByName(host).let { a -> a.firstOrNull { it is Inet4Address } ?: a.first() } }.getOrNull() ?: return@start failIfCurrent("couldn't look up $host")
            val s = runCatching { DatagramSocket().also { it.connect(InetSocketAddress(addr, port)) } }.getOrNull() ?: return@start failIfCurrent("couldn't open a UDP socket")
            synchronized(this) { if (state != State.ALLOCATING || socket != null || gen != opens) { s.close(); return@start }; socket = s; request(ALLOCATE) }
            val buf = ByteArray(1500)
            while (socket === s) {
                val pk = DatagramPacket(buf, buf.size)
                try { s.receive(pk) } catch (e: Exception) { synchronized(this) { if (socket === s) fail("read failed: ${e.message}") }; break }
                try { packet(pk.data, pk.length) } catch (e: Exception) { log("TURN: ${e.message}") }
            }
        }
    }

    @Synchronized fun stop() {
        val s = socket; if (s != null && state == State.READY) runCatching { send(s, buildMsg(REFRESH) { attr(LIFETIME, beInt(0)) }) }
        socket = null; state = State.OFF; relayed = null; reported = null; peers.clear(); byChannel.clear(); txs.clear(); runCatching { s?.close() }
    }

    @Synchronized private fun fail(why: String, now: Boolean = false) {
        log("TURN: $why"); problem = why; val s = socket; socket = null; relayed = null; txs.clear(); peers.values.forEach { it.bound = false }
        runCatching { s?.close() }; state = State.FAILED; retryAt = System.currentTimeMillis() + (if (now) 0L else backoff)
        if (!now) backoff = (backoff * 2).coerceAtMost(120_000L)
    }

    fun add(slot: Int, address: String, keyHex: String) {
        if (slot == mySlot || slot !in 1..15 || !HEX64.matches(keyHex)) return
        val addr = runCatching {
            val i = address.lastIndexOf(':'); val h = address.substring(0, i); val p = address.substring(i + 1).toInt()
            if (!IPV4.matches(h) || p !in 1024..65535) null else InetSocketAddress(InetAddress.ofLiteral(h), p)
        }.getOrNull() ?: return
        Peer(slot, addr, SecretKeySpec(ByteArray(32) { keyHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, "AES")).let { peers[slot] = it; byChannel[it.channel] = it }
    }
    fun remove(slot: Int) { peers.remove(slot)?.let { byChannel.remove(it.channel) } }
    fun retain(slots: Set<Int>) { for (s in peers.keys.toList()) if (s !in slots) remove(s) }
    fun peer(slot: Int) = peers[slot]; fun live(slot: Int) = peers[slot]?.live(System.currentTimeMillis()) == true
    fun rttMs(slot: Int) = peers[slot]?.rttMs ?: -1.0; fun sure(slot: Int) = peers[slot]?.let { it.bound && it.sure(System.currentTimeMillis()) } == true

    fun tick(report: (String) -> Unit) {
        val now = System.currentTimeMillis(); val addr = relayed ?: ""; if (addr != (reported ?: "")) { reported = addr; report(addr) }
        if (state == State.OFF) return else if (state == State.FAILED) { if (!needsCredentials && now >= retryAt) open(); return }
        val s = socket ?: return
        synchronized(this) {
            for ((id, t) in txs) {
                if (now - t.sentAt < RETRY_MS shl t.tries) continue; txs.remove(id)
                if (t.tries >= 5) when (t.method) {
                    ALLOCATE -> return fail("no answer from $host"); REFRESH -> return fail("the allocation's renewal went unanswered")
                    CHANNEL_BIND -> peers[t.slot]?.bindAt = 0L
                } else request(t.method, t.slot, t.tries + 1)
            }
            if (state != State.READY) return
            if (now >= refreshAt) { refreshAt = now + 30_000L; request(REFRESH) }
            for (p in peers.values) if (now - p.bindAt > (if (p.bound) BIND_MS else 2_000L)) { p.bindAt = now; request(CHANNEL_BIND, p.slot) }
            if (now - bindingAt > BINDING_MS) { bindingAt = now; request(BINDING) }
            val heardOf = peers.values.filter { it.bound && it.heardAt > 0 }
            if (heardOf.isNotEmpty() && heardOf.all { now - it.heardAt in QUIET_MS..QUIET_MS + 5_000L } && now - quietCheckAt > 10_000L) {
                quietCheckAt = now; bindingAt = now; request(BINDING); request(REFRESH)
            }
        }
        for (p in peers.values) {
            if (!p.bound || now - p.lastOut < (if (p.live(now)) KEEP_MS else PUNCH_MS)) continue
            p.lastOut = now; val n = random.nextInt(); p.pings[n] = System.nanoTime()
            if (p.pings.size > 8) p.pings.keys.firstOrNull()?.let { p.pings.remove(it) }
            frame(s, p, PING, ByteArray(6).apply { writeInt(this, 0, n); writeShort(this, 4, myRelayMs.coerceIn(-1, 65534)) })
            val silent = now - p.heardAt
            if (p.heardAt > 0 && silent > MISS_MS) silent.coerceAtMost(65_535L).toInt().let { frame(s, p, MISSING, byteArrayOf((it shr 8).toByte(), it.toByte())) }
        }
    }

    fun broadcast(kind: Int, body: ByteArray, to: Set<Int>? = null): Set<Int> {
        val s = socket ?: return emptySet(); if (state != State.READY) return emptySet()
        val now = System.currentTimeMillis(); val out = HashSet<Int>()
        for (p in peers.values) if (p.bound && p.live(now) && (to == null || p.slot in to)) { frame(s, p, kind, body); if (p.sure(now)) out += p.slot }
        return out
    }

    private fun frame(s: DatagramSocket, p: Peer, kind: Int, body: ByteArray) {
        runCatching {
            val ctr = p.sent.incrementAndGet(); val n = HEAD + body.size + TAG; val out = ByteArray(4 + n)
            writeShort(out, 0, p.channel); writeShort(out, 2, n)
            out[4] = ((mySlot shl 4) or kind).toByte(); out[5] = (ctr shr 16).toByte(); out[6] = (ctr shr 8).toByte(); out[7] = ctr.toByte()
            ciphers.get().run { init(Cipher.ENCRYPT_MODE, p.key, GCMParameterSpec(TAG * 8, nonce(mySlot, ctr))); updateAAD(out, 4, HEAD); doFinal(body, 0, body.size, out, 4 + HEAD) }
            send(s, out); framesOut.incrementAndGet()
        }.onFailure { if (sendFailed++ == 0) log("TURN: couldn't send: $it") }
    }

    private fun nonce(slot: Int, ctr: Long) = nonces.get().also { writeInt(it, 0, slot); writeInt(it, 4, (ctr ushr 32).toInt()); writeInt(it, 8, ctr.toInt()) }
    private fun send(s: DatagramSocket, bytes: ByteArray) { s.send(DatagramPacket(bytes, bytes.size)); bytesOut.addAndGet(bytes.size + 28L) }

    private fun packet(d: ByteArray, len: Int) {
        val now = System.currentTimeMillis(); if (now / 1000 != window) { window = now / 1000; count = 0 }; if (++count > 1500 || len < 4) return
        bytesIn.addAndGet(len + 28L); val first = d[0].toInt() and 255
        if (first in 0x40..0x7F) { val n = readU16(d, 2); if (n <= len - 4) byChannel[readU16(d, 0)]?.let { opened(it, d, 4, n, now) }; return }
        if (first >= 0x40 || len < 20 || readInt(d, 4) != COOKIE) return
        val b = ByteBuffer.wrap(d, 0, len); val type = b.short.toInt() and 0x3FFF; val n = b.short.toInt() and 0xFFFF; if (20 + n > len) return
        b.int; val tx = ByteArray(12).also { b.get(it) }; val end = 20 + n
        var error = 0; var rlm: ByteArray? = null; var nnc: ByteArray? = null; var rel: InetSocketAddress? = null
        var peer: InetSocketAddress? = null; var map: InetSocketAddress? = null; var life: Int? = null; var data: ByteArray? = null
        while (b.position() + 4 <= end) {
            val at = b.short.toInt() and 0xFFFF; val alen = b.short.toInt() and 0xFFFF; val start = b.position(); if (start + alen > end) return
            val v = ByteArray(alen).also { b.get(it) }
            when (at) {
                ERROR_CODE -> if (alen >= 4) error = (v[2].toInt() and 7) * 100 + (v[3].toInt() and 255)
                REALM -> rlm = v; NONCE -> nnc = v; XOR_RELAYED_ADDRESS -> rel = xorAddress(v, tx); XOR_PEER_ADDRESS -> peer = xorAddress(v, tx)
                XOR_MAPPED_ADDRESS -> map = xorAddress(v, tx); LIFETIME -> if (alen == 4) life = readInt(v, 0); DATA -> data = v
            }
            b.position(start + ((alen + 3) and 3.inv()).coerceAtMost(end - start))
        }
        if (type == DATA_INDICATION) { peers.values.firstOrNull { it.addr == (peer ?: return) }?.let { opened(it, data ?: return, 0, data.size, now) }; return }
        val t = txs.remove(ByteBuffer.wrap(tx)) ?: return
        synchronized(this) {
            val cls = type and 0x0110
            if (cls == ERROR) when (error) {
                401 -> if (authTried) { needsCredentials = true; fail("credentials turned down") } else {
                    authTried = true; realm = rlm ?: return@synchronized; nonce = nnc ?: return@synchronized
                    authKey = MessageDigest.getInstance("MD5").digest("$user:${String(realm!!)}:$pass".toByteArray()); request(t.method, t.slot)
                }
                438 -> { nonce = nnc ?: return@synchronized; request(t.method, t.slot, t.tries + 1) }
                437 -> fail("allocation mismatch", now = true)
                else -> if (t.method == CHANNEL_BIND) { log("TURN: channel to teammate ${t.slot} refused ($error)"); peers[t.slot]?.bindAt = now + 30_000L }
                else fail("${methodName(t.method)} refused ($error)")
            } else if (cls == SUCCESS) when (t.method) {
                ALLOCATE -> {
                    val r = rel ?: return@synchronized fail("no relayed address")
                    relayed = "${r.address.hostAddress}:${r.port}"; lifetimeS = life ?: 600; refreshAt = now + lifetimeS * 500L
                    state = State.READY; backoff = 5_000L
                    log("TURN: allocated (lifetime ${lifetimeS}s, server ${"%.0f".format((now - t.sentAt).toDouble())} ms away)")
                }
                REFRESH -> { lifetimeS = life ?: lifetimeS; refreshAt = now + lifetimeS * 500L }
                CHANNEL_BIND -> peers[t.slot]?.let { it.bound = true; it.bindAt = now }
                BINDING -> {
                    val ms = (now - t.sentAt).toDouble(); serverRttMs = if (serverRttMs < 0) ms else serverRttMs * 0.7 + ms * 0.3
                    val was = mapped; if (map != null) mapped = map; if (was != null && map != null && map != was) fail("the network changed (the server sees us at another address now)", now = true)
                }
            }
        }
    }

    private fun opened(p: Peer, d: ByteArray, off: Int, n: Int, now: Long) {
        if (n < HEAD + TAG || n > MAX_PACKET) return
        val slot = (d[off].toInt() and 255) ushr 4; val kind = d[off].toInt() and 15; if (slot != p.slot) return
        val ctr = counter(p.heard, ((d[off + 1].toLong() and 255) shl 16) or ((d[off + 2].toLong() and 255) shl 8) or (d[off + 3].toLong() and 255))
        if (!p.fresh(ctr, kind in anyOrder)) return
        val body = runCatching {
            ciphers.get().run { init(Cipher.DECRYPT_MODE, p.key, GCMParameterSpec(TAG * 8, nonce(slot, ctr))); updateAAD(d, off, HEAD); doFinal(d, off + HEAD, n - HEAD) }
        }.getOrNull() ?: return
        p.mark(ctr); p.heardAt = now; p.framesIn++
        when (kind) {
            PING -> if (body.size == 6) { p.theirRelayMs = readU16(body, 4).toShort().toInt(); socket?.let { frame(it, p, PONG, body.copyOf().apply { writeShort(this, 4, myRelayMs.coerceIn(-1, 65534)) }) } }
            PONG -> if (body.size == 6) {
                p.theirRelayMs = readU16(body, 4).toShort().toInt()
                val sent = p.pings.remove(readInt(body, 0)) ?: return; val ms = (System.nanoTime() - sent) / 1e6
                p.rttMs = if (p.rttMs < 0) ms else p.rttMs * 0.7 + ms * 0.3
            }
            MISSING -> if (body.size == 2) p.missedAt = now
            else -> sink(slot, kind, body)
        }
    }

    private fun request(method: Int, slot: Int = 0, tries: Int = 0) {
        val s = socket ?: return
        val bytes = when (method) {
            ALLOCATE -> buildMsg(method) { attr(REQUESTED_TRANSPORT, byteArrayOf(17, 0, 0, 0)) }
            CHANNEL_BIND -> { val p = peers[slot] ?: return; buildMsg(method) { attr(CHANNEL_NUMBER, byteArrayOf((p.channel shr 8).toByte(), p.channel.toByte(), 0, 0)); xorAttr(p.addr) } }
            else -> buildMsg(method, method != BINDING) {}
        }
        txs[ByteBuffer.wrap(bytes, 8, 12).slice()] = Tx(method, slot, System.currentTimeMillis(), tries)
        runCatching { send(s, bytes) }
    }

    private class MsgBuilder(val b: ByteBuffer) {
        fun attr(type: Int, v: ByteArray) { b.putShort(type.toShort()).putShort(v.size.toShort()).put(v); repeat((4 - v.size % 4) % 4) { b.put(0) } }
        fun xorAttr(a: InetSocketAddress) {
            val ip = a.address.address; val arr = b.array(); val v = ByteArray(4 + ip.size)
            v[1] = if (ip.size == 4) 1 else 2; writeShort(v, 2, a.port xor (COOKIE ushr 16))
            for (i in ip.indices) v[4 + i] = (ip[i].toInt() xor arr[4 + i].toInt()).toByte()
            attr(XOR_PEER_ADDRESS, v)
        }
    }

    private fun buildMsg(method: Int, signed: Boolean = true, body: MsgBuilder.() -> Unit): ByteArray {
        val tx = ByteArray(12).also { random.nextBytes(it) }
        val b = ByteBuffer.allocate(512).apply { putShort(method.toShort()); putShort(0); putInt(COOKIE); put(tx) }
        val mb = MsgBuilder(b).apply(body); val key = authKey
        if (signed && key != null) {
            mb.attr(USERNAME, user.toByteArray()); mb.attr(REALM, realm!!); mb.attr(NONCE, nonce!!)
            b.putShort(2, (b.position() - 20 + 24).toShort())
            mb.attr(MESSAGE_INTEGRITY, Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(key, "HmacSHA1")); update(b.array(), 0, b.position()) }.doFinal())
        }
        b.putShort(2, (b.position() - 20 + 8).toShort())
        mb.attr(FINGERPRINT, beInt(CRC32().apply { update(b.array(), 0, b.position()) }.value.toInt() xor 0x5354554E))
        return b.array().copyOf(b.position())
    }

    private fun xorAddress(v: ByteArray, tx: ByteArray): InetSocketAddress? {
        if (v.size < 8) return null; val port = readU16(v, 2) xor (COOKIE ushr 16); val size = if (v[1].toInt() == 1) 4 else 16
        if (v.size < 4 + size) return null
        val ip = ByteArray(size) { i -> (v[4 + i].toInt() xor (if (i < 4) COOKIE ushr (24 - i * 8) else tx[i - 4].toInt())).toByte() }
        return runCatching { InetSocketAddress(InetAddress.getByAddress(ip), port) }.getOrNull()
    }

    private fun methodName(m: Int) = when (m) { ALLOCATE -> "allocation"; REFRESH -> "renewal"; CHANNEL_BIND -> "channel"; else -> "binding" }

    companion object {
        const val PING = 0; const val PONG = 1; const val MISSING = 2
        const val MISS_MS = 450L; const val MISSED_FOR_MS = 700L; const val PUNCH_MS = 200L; const val KEEP_MS = 250L; const val LIVE_MS = 2500L; const val SURE_MS = 700L
        private const val HEAD = 4; private const val TAG = 12; private const val MAX_PACKET = 300
        private const val QUIET_MS = 3000L; private const val RETRY_MS = 250L; private const val BIND_MS = 120_000L; private const val BINDING_MS = 10_000L; private const val COOKIE = 0x2112A442
        private const val BINDING = 0x0001; private const val ALLOCATE = 0x0003; private const val REFRESH = 0x0004; private const val CHANNEL_BIND = 0x0009
        private const val DATA_INDICATION = 0x0017; private const val SUCCESS = 0x0100; private const val ERROR = 0x0110
        private const val USERNAME = 0x0006; private const val MESSAGE_INTEGRITY = 0x0008; private const val ERROR_CODE = 0x0009; private const val CHANNEL_NUMBER = 0x000C
        private const val LIFETIME = 0x000D; private const val XOR_PEER_ADDRESS = 0x0012; private const val DATA = 0x0013; private const val REALM = 0x0014
        private const val NONCE = 0x0015; private const val XOR_RELAYED_ADDRESS = 0x0016; private const val XOR_MAPPED_ADDRESS = 0x0020
        private const val REQUESTED_TRANSPORT = 0x0019; private const val FINGERPRINT = 0x8028
        private val IPV4 = Regex("\\d{1,3}(\\.\\d{1,3}){3}"); private val HEX64 = Regex("[0-9a-f]{64}")
        fun counter(heard: Long, low: Long): Long {
            var ctr = (heard and 0xFFFFFFL.inv()) or low
            if (ctr < heard - 0x800000) ctr += 0x1000000 else if (ctr > heard + 0x800000 && ctr >= 0x1000000) ctr -= 0x1000000
            return ctr
        }
        private fun readU16(b: ByteArray, o: Int) = ((b[o].toInt() and 255) shl 8) or (b[o + 1].toInt() and 255)
        private fun readInt(b: ByteArray, o: Int) = (b[o].toInt() shl 24) or ((b[o + 1].toInt() and 255) shl 16) or ((b[o + 2].toInt() and 255) shl 8) or (b[o + 3].toInt() and 255)
        private fun writeShort(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 8).toByte(); b[o + 1] = v.toByte() }
        private fun writeInt(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 24).toByte(); b[o + 1] = (v shr 16).toByte(); b[o + 2] = (v shr 8).toByte(); b[o + 3] = v.toByte() }
        private fun beInt(v: Int) = ByteArray(4).also { writeInt(it, 0, v) }
    }
}
