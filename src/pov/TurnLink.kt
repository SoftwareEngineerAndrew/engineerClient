package com.engineerclient.pov

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// PoseShare transport over Cloudflare TURN (turn.cloudflare.com, anycast): each game allocates at nearest location, sends to teammate's relayed
// addr -> shortest Cloudflare path; neither learns the other's real addr (relay gives only relayed addr + fresh key). Socket talks only to own TURN server.
// Frame in ChannelData(4 B): [slot<<4 | kind][counter low 24 bits][AES-GCM(body), tag 12 B (Java min)]; header = AAD; nonce = slot + full counter
// (from low bits + last heard) -> directions never share. Seen counter dropped (replay); older than newest dropped unless kind in anyOrder (<=64 back, once).
// Kinds: PING/PONG (carry sender's one-way ms to pose relay, to pick faster path), MISSING, PoseShare D_*. Peer not heard SURE_MS or saying MISSING ->
// not sure -> caller also sends via relay. All quiet at once, or Binding shows new mapped addr (NAT moved) -> new allocation now.
// TURN RFC 8656 subset: Allocate (long-term creds, MESSAGE-INTEGRITY), Refresh, ChannelBind per teammate (grants permission), periodic Binding (NAT keepalive + RTT).
class TurnLink(
    private val sink: (slot: Int, kind: Int, body: ByteArray) -> Unit,
    private val log: (String) -> Unit,
    private val host: String = "turn.cloudflare.com",
    private val port: Int = 3478,
    // Kinds still useful late (poses: PoseTrack orders by own time). Others late = dropped like replays, never undo newer.
    private val anyOrder: Set<Int> = emptySet(),
) {
    enum class State { OFF, ALLOCATING, READY, FAILED }

    class Peer(val slot: Int, val addr: InetSocketAddress, val key: SecretKeySpec) {
        val channel = 0x4000 + slot
        val sent = AtomicLong()
        @Volatile var heard = 0L
        @Volatile var heardAt = 0L
        @Volatile var rttMs = -1.0
        @Volatile var theirRelayMs = -1
        @Volatile var bound = false
        var bindAt = 0L
        var lastOut = 0L
        val pings = ConcurrentHashMap<Int, Long>()
        @Volatile var framesIn = 0L
        @Volatile var lost = 0L
        // Last 64 counters up to heard; bit i = heard - i -> late taken once, replay never.
        var seen = 0L
        fun live(now: Long) = now - heardAt < LIVE_MS
        fun sure(now: Long) = now - heardAt < SURE_MS && now - missedAt >= MISSED_FOR_MS
        @Volatile var missedAt = Long.MIN_VALUE / 2

        fun fresh(ctr: Long, late: Boolean): Boolean {
            if (ctr > heard) return true
            val d = heard - ctr
            return late && d in 1..63 && (seen ushr d.toInt()) and 1L == 0L
        }

        fun mark(ctr: Long) {
            if (ctr > heard) {
                val shift = ctr - heard
                if (heard > 0 && shift > 1) lost += shift - 1
                seen = (if (shift >= 64) 0L else seen shl shift.toInt()) or 1L
                heard = ctr
            } else {
                seen = seen or (1L shl (heard - ctr).toInt())
                if (lost > 0) lost--
            }
        }
    }

    private class Tx(val method: Int, val slot: Int, val sentAt: Long, val tries: Int)

    @Volatile var state = State.OFF; private set
    @Volatile var problem: String? = null; private set
    @Volatile var serverRttMs = -1.0; private set
    @Volatile var relayed: String? = null; private set
    @Volatile var lifetimeS = 0; private set
    @Volatile var needsCredentials = false; private set
    @Volatile var myRelayMs = -1
    val framesOut = AtomicLong()
    val bytesOut = AtomicLong()
    val bytesIn = AtomicLong()

    private val peers = ConcurrentHashMap<Int, Peer>()
    private val byChannel = ConcurrentHashMap<Int, Peer>()
    private val txs = ConcurrentHashMap<ByteBuffer, Tx>()
    @Volatile private var socket: DatagramSocket? = null
    private var mySlot = 0
    private var user = ""
    private var pass = ""
    @Volatile private var realm: ByteArray? = null
    @Volatile private var nonce: ByteArray? = null
    @Volatile private var authKey: ByteArray? = null
    private var authTried = false
    private var refreshAt = 0L
    private var bindingAt = 0L
    private var retryAt = 0L
    private var backoff = 5_000L
    private var opens = 0
    private var reported: String? = null
    private val random = SecureRandom()
    private var window = 0L
    private var count = 0
    private val ciphers = ThreadLocal.withInitial { Cipher.getInstance("AES/GCM/NoPadding") }

    val running get() = state != State.OFF
    val ready get() = state == State.READY

    // Once signed in to relay (slot = ours). Same creds again keeps allocation.
    @Synchronized
    fun start(user: String, pass: String, slot: Int) {
        mySlot = slot
        if (state != State.OFF && user == this.user && pass == this.pass) return
        stop()
        this.user = user; this.pass = pass
        needsCredentials = false; backoff = 5_000L
        open()
    }

    @Synchronized
    private fun open() {
        state = State.ALLOCATING; problem = null
        realm = null; nonce = null; authKey = null; authTried = false; mapped = null
        relayed = null; txs.clear()
        for (p in peers.values) p.bound = false
        val gen = ++opens
        // Only this open's failures count: stop()/newer open() since makes them moot.
        fun failIfCurrent(why: String) = synchronized(this) { if (state == State.ALLOCATING && socket == null && gen == opens) fail(why) }
        Thread.ofPlatform().name("engineerclient-pov-turn").daemon(true).start {
            // Server addr (prefer IPv4: relayed addrs are), socket connected to it alone.
            val addr = runCatching { InetAddress.getAllByName(host).let { a -> a.firstOrNull { it is Inet4Address } ?: a.first() } }.getOrNull()
            if (addr == null) { failIfCurrent("couldn't look up $host"); return@start }
            val s = runCatching { DatagramSocket().also { it.connect(InetSocketAddress(addr, port)) } }.getOrNull()
            if (s == null) { failIfCurrent("couldn't open a UDP socket"); return@start }
            synchronized(this) {
                if (state != State.ALLOCATING || socket != null || gen != opens) { s.close(); return@start }
                socket = s
                request(ALLOCATE)
            }
            read(s)
        }
    }

    @Synchronized
    fun stop() {
        val s = socket
        // Release allocation now, not in 10 min.
        if (s != null && state == State.READY) runCatching { send(s, message(REFRESH, 0) { attr(LIFETIME, int(0)) }) }
        socket = null
        state = State.OFF; relayed = null; reported = null
        peers.clear(); byChannel.clear(); txs.clear()
        runCatching { s?.close() }
    }

    // Down until retry; now = skip backoff (network changed; new allocation fixes).
    @Synchronized
    private fun fail(why: String, now: Boolean = false) {
        log("TURN: $why")
        problem = why
        val s = socket
        socket = null; relayed = null; txs.clear()
        for (p in peers.values) p.bound = false
        runCatching { s?.close() }
        state = State.FAILED
        retryAt = System.currentTimeMillis() + (if (now) 0L else backoff)
        if (!now) backoff = (backoff * 2).coerceAtMost(120_000L)
    }

    // Our addr per server's Binding answers; change = NAT moved us, allocation lost.
    @Volatile private var mapped: InetSocketAddress? = null
    private var quietCheckAt = 0L

    fun add(slot: Int, address: String, keyHex: String) {
        if (slot == mySlot || slot !in 1..15) return
        val addr = parse(address) ?: return
        if (!Regex("[0-9a-f]{64}").matches(keyHex)) return
        val key = SecretKeySpec(ByteArray(32) { keyHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, "AES")
        val p = Peer(slot, addr, key)
        peers[slot] = p; byChannel[p.channel] = p
    }

    fun remove(slot: Int) { peers.remove(slot)?.let { byChannel.remove(it.channel) } }
    fun retain(slots: Set<Int>) { for (s in peers.keys.toList()) if (s !in slots) remove(s) }

    fun peer(slot: Int) = peers[slot]
    fun live(slot: Int) = peers[slot]?.live(System.currentTimeMillis()) == true
    fun rttMs(slot: Int) = peers[slot]?.rttMs ?: -1.0

    // "a.b.c.d:port" as relay writes; literal IPv4 only, never DNS.
    private fun parse(a: String): InetSocketAddress? = runCatching {
        val i = a.lastIndexOf(':')
        val host = a.substring(0, i)
        val p = a.substring(i + 1).toInt()
        if (!Regex("\\d{1,3}(\\.\\d{1,3}){3}").matches(host) || p !in 1024..65535) return null
        InetSocketAddress(InetAddress.ofLiteral(host), p)
    }.getOrNull()

    // Every t: retries/renewals (allocation, channels), occasional Binding, pings (faster until live), report relayed addr on change ("" = none).
    fun tick(report: (String) -> Unit) {
        val now = System.currentTimeMillis()
        val addr = relayed ?: ""
        if (addr != (reported ?: "")) { reported = addr; report(addr) }
        when (state) {
            State.OFF -> return
            State.FAILED -> { if (!needsCredentials && now >= retryAt) open(); return }
            else -> {}
        }
        val s = socket ?: return
        synchronized(this) {
            // Unanswered requests: retry w/ growing delay, then give up.
            for ((id, t) in txs) {
                if (now - t.sentAt < RETRY_MS shl t.tries) continue
                txs.remove(id)
                if (t.tries >= 5) {
                    when (t.method) {
                        ALLOCATE -> { fail("no answer from $host"); return }
                        REFRESH -> { fail("the allocation's renewal went unanswered"); return }
                        CHANNEL_BIND -> peers[t.slot]?.bindAt = 0L
                    }
                } else request(t.method, t.slot, t.tries + 1)
            }
            if (state != State.READY) return
            if (now >= refreshAt) { refreshAt = now + 30_000L; request(REFRESH) }
            for (p in peers.values) if (now - p.bindAt > (if (p.bound) BIND_MS else 2_000L)) { p.bindAt = now; request(CHANNEL_BIND, p.slot) }
            if (now - bindingAt > BINDING_MS) { bindingAt = now; request(BINDING) }
            // All live teammates quiet at once: likelier ours -> check allocation now (Refresh -> "allocation mismatch" if NAT dropped us), not at renewal.
            val heardOf = peers.values.filter { it.bound && it.heardAt > 0 }
            if (heardOf.isNotEmpty() && heardOf.all { now - it.heardAt in QUIET_MS..QUIET_MS + 5_000L } && now - quietCheckAt > 10_000L) {
                quietCheckAt = now; bindingAt = now
                request(BINDING); request(REFRESH)
            }
        }
        for (p in peers.values) {
            if (!p.bound || now - p.lastOut < (if (p.live(now)) KEEP_MS else PUNCH_MS)) continue
            p.lastOut = now
            val n = random.nextInt()
            p.pings[n] = System.nanoTime()
            if (p.pings.size > 8) p.pings.keys.firstOrNull()?.let { p.pings.remove(it) }
            frame(s, p, PING, pingBody(n))
            // Not hearing them (they may hear us and think all fine): tell them, so they also send via relay.
            val silent = now - p.heardAt
            if (p.heardAt > 0 && silent > MISS_MS) frame(s, p, MISSING, ByteBuffer.allocate(2).putShort(silent.coerceAtMost(65_535L).toInt().toShort()).array())
        }
    }

    private fun pingBody(n: Int) = ByteBuffer.allocate(6).putInt(n).putShort(myRelayMs.coerceIn(-1, 65534).toShort()).array()

    // Sends to live teammates in to (null = all); returns surely-reached slots. Live-but-unsure still gets it + caller relays: TURN going quiet costs <1s, not LIVE_MS.
    fun broadcast(kind: Int, body: ByteArray, to: Set<Int>? = null): Set<Int> {
        val s = socket ?: return emptySet()
        if (state != State.READY) return emptySet()
        val now = System.currentTimeMillis()
        val out = HashSet<Int>()
        for (p in peers.values) if (p.bound && p.live(now) && (to == null || p.slot in to)) { frame(s, p, kind, body); if (p.sure(now)) out += p.slot }
        return out
    }

    fun sure(slot: Int) = peers[slot]?.let { it.bound && it.sure(System.currentTimeMillis()) } == true

    private fun frame(s: DatagramSocket, p: Peer, kind: Int, body: ByteArray) {
        runCatching {
            val ctr = p.sent.incrementAndGet()
            val n = HEAD + body.size + TAG
            val out = ByteArray(4 + n)
            out[0] = (p.channel shr 8).toByte(); out[1] = p.channel.toByte(); out[2] = (n shr 8).toByte(); out[3] = n.toByte()
            out[4] = ((mySlot shl 4) or kind).toByte()
            out[5] = (ctr shr 16).toByte(); out[6] = (ctr shr 8).toByte(); out[7] = ctr.toByte()
            val c = ciphers.get()
            c.init(Cipher.ENCRYPT_MODE, p.key, GCMParameterSpec(TAG * 8, nonce(mySlot, ctr)))
            c.updateAAD(out, 4, HEAD)
            c.doFinal(body, 0, body.size, out, 4 + HEAD)
            s.send(DatagramPacket(out, out.size))
            framesOut.incrementAndGet(); bytesOut.addAndGet(out.size + 28L)
        }.onFailure { if (sendFailed++ == 0) log("TURN: couldn't send: $it") }
    }

    private var sendFailed = 0

    private fun nonce(slot: Int, ctr: Long) = ByteBuffer.allocate(12).putInt(slot).putLong(ctr).array()

    private fun send(s: DatagramSocket, bytes: ByteArray) { s.send(DatagramPacket(bytes, bytes.size)); bytesOut.addAndGet(bytes.size + 28L) }

    private fun read(s: DatagramSocket) {
        val buf = ByteArray(1500)
        while (socket === s) {
            val pk = DatagramPacket(buf, buf.size)
            try { s.receive(pk) } catch (e: Exception) {
                // E.g. ICMP error from server: sole reader -> drop + reallocate.
                synchronized(this) { if (socket === s) fail("read failed: ${e.message}") }
                break
            }
            try { packet(pk.data, pk.length) } catch (e: Exception) { log("TURN: ${e.message}") }
        }
    }

    private fun packet(d: ByteArray, len: Int) {
        val now = System.currentTimeMillis()
        if (now / 1000 != window) { window = now / 1000; count = 0 }
        if (++count > 1500 || len < 4) return
        bytesIn.addAndGet(len + 28L)
        val first = d[0].toInt() and 255
        if (first in 0x40..0x7F) {
            // ChannelData: teammate frame on their bound channel.
            val ch = ((d[0].toInt() and 255) shl 8) or (d[1].toInt() and 255)
            val n = ((d[2].toInt() and 255) shl 8) or (d[3].toInt() and 255)
            if (n > len - 4) return
            byChannel[ch]?.let { opened(it, d, 4, n, now) }
            return
        }
        if (first >= 0x40 || len < 20 || ByteBuffer.wrap(d, 4, 4).int != COOKIE) return
        val m = parseMessage(d, len) ?: return
        if (m.type == DATA_INDICATION) {
            // Frame before channel bound: identify by source addr.
            val from = m.peer ?: return; val data = m.data ?: return
            peers.values.firstOrNull { it.addr == from }?.let { opened(it, data, 0, data.size, now) }
            return
        }
        val t = txs.remove(ByteBuffer.wrap(m.tx)) ?: return
        synchronized(this) { answered(t, m, now) }
    }

    private fun opened(p: Peer, d: ByteArray, off: Int, n: Int, now: Long) {
        if (n < HEAD + TAG || n > MAX_PACKET) return
        val slot = (d[off].toInt() and 255) ushr 4
        val kind = d[off].toInt() and 15
        if (slot != p.slot) return
        // Full counter: low 24 bits sent, rest from last heard (nearest fit).
        val low = ((d[off + 1].toLong() and 255) shl 16) or ((d[off + 2].toLong() and 255) shl 8) or (d[off + 3].toLong() and 255)
        val ctr = counter(p.heard, low)
        if (!p.fresh(ctr, kind in anyOrder)) return
        val body = runCatching {
            val c = ciphers.get()
            c.init(Cipher.DECRYPT_MODE, p.key, GCMParameterSpec(TAG * 8, nonce(slot, ctr)))
            c.updateAAD(d, off, HEAD)
            c.doFinal(d, off + HEAD, n - HEAD)
        }.getOrNull() ?: return
        p.mark(ctr); p.heardAt = now; p.framesIn++
        when (kind) {
            PING -> if (body.size == 6) {
                p.theirRelayMs = ByteBuffer.wrap(body, 4, 2).short.toInt()
                socket?.let { s -> frame(s, p, PONG, ByteBuffer.allocate(6).put(body, 0, 4).putShort(myRelayMs.coerceIn(-1, 65534).toShort()).array()) }
            }
            PONG -> if (body.size == 6) {
                p.theirRelayMs = ByteBuffer.wrap(body, 4, 2).short.toInt()
                val sent = p.pings.remove(ByteBuffer.wrap(body, 0, 4).int) ?: return
                val ms = (System.nanoTime() - sent) / 1e6
                p.rttMs = if (p.rttMs < 0) ms else p.rttMs * 0.7 + ms * 0.3
            }
            MISSING -> if (body.size == 2) p.missedAt = now
            else -> sink(slot, kind, body)
        }
    }

    private fun answered(t: Tx, m: Message, now: Long) {
        if (m.cls == ERROR) {
            when (m.error) {
                // 401: realm+nonce to sign with (once; twice = creds wrong/expired).
                401 -> {
                    if (authTried) { needsCredentials = true; fail("credentials turned down"); return }
                    authTried = true
                    realm = m.realm ?: return; nonce = m.nonce ?: return
                    authKey = MessageDigest.getInstance("MD5").digest("$user:${String(realm!!)}:$pass".toByteArray())
                    request(t.method, t.slot)
                }
                // 438 stale nonce: take new, retry.
                438 -> { nonce = m.nonce ?: return; request(t.method, t.slot, t.tries + 1) }
                // 437: allocation from before (quick restart) -> new socket, new allocation.
                437 -> fail("allocation mismatch", now = true)
                else -> when (t.method) {
                    ALLOCATE, REFRESH -> fail("${methodName(t.method)} refused (${m.error})")
                    CHANNEL_BIND -> { log("TURN: channel to teammate ${t.slot} refused (${m.error})"); peers[t.slot]?.bindAt = now + 30_000L }
                }
            }
            return
        }
        if (m.cls != SUCCESS) return
        when (t.method) {
            ALLOCATE -> {
                val r = m.relayed ?: return fail("no relayed address")
                relayed = "${r.address.hostAddress}:${r.port}"
                lifetimeS = m.lifetime ?: 600
                refreshAt = now + lifetimeS * 500L
                state = State.READY; backoff = 5_000L
                log("TURN: allocated (lifetime ${lifetimeS}s, server ${"%.0f".format((now - t.sentAt).toDouble())} ms away)")
            }
            REFRESH -> { lifetimeS = m.lifetime ?: lifetimeS; refreshAt = now + lifetimeS * 500L }
            CHANNEL_BIND -> peers[t.slot]?.let { it.bound = true; it.bindAt = now }
            BINDING -> {
                val ms = (now - t.sentAt).toDouble(); serverRttMs = if (serverRttMs < 0) ms else serverRttMs * 0.7 + ms * 0.3
                val was = mapped
                m.mapped?.let { mapped = it }
                if (was != null && m.mapped != null && m.mapped != was) fail("the network changed (the server sees us at another address now)", now = true)
            }
        }
    }

    private fun request(method: Int, slot: Int = 0, tries: Int = 0) {
        val s = socket ?: return
        val bytes = when (method) {
            ALLOCATE -> message(method, 0) { attr(REQUESTED_TRANSPORT, byteArrayOf(17, 0, 0, 0)) }
            REFRESH -> message(method, 0) {}
            CHANNEL_BIND -> {
                val p = peers[slot] ?: return
                message(method, 0) { attr(CHANNEL_NUMBER, byteArrayOf((p.channel shr 8).toByte(), p.channel.toByte(), 0, 0)); xorAddress(XOR_PEER_ADDRESS, p.addr) }
            }
            else -> message(method, 0, signed = false) {}
        }
        txs[ByteBuffer.wrap(bytes, 8, 12).slice()] = Tx(method, slot, System.currentTimeMillis(), tries)
        runCatching { send(s, bytes) }
    }

    private inner class Builder(type: Int) {
        val b: ByteBuffer = ByteBuffer.allocate(512)
        init {
            val tx = ByteArray(12).also { random.nextBytes(it) }
            b.putShort(type.toShort()).putShort(0).putInt(COOKIE).put(tx)
        }
        fun attr(type: Int, v: ByteArray) {
            b.putShort(type.toShort()).putShort(v.size.toShort()).put(v)
            repeat((4 - v.size % 4) % 4) { b.put(0) }
        }
        fun xorAddress(type: Int, a: InetSocketAddress) {
            val ip = a.address.address
            val v = ByteBuffer.allocate(4 + ip.size)
            v.put(0).put(if (ip.size == 4) 1 else 2).putShort((a.port xor (COOKIE ushr 16)).toShort())
            val mask = ByteBuffer.allocate(16).putInt(COOKIE).put(b.array(), 8, 12).array()
            for (i in ip.indices) v.put((ip[i].toInt() xor mask[i].toInt()).toByte())
            attr(type, v.array())
        }
    }

    private fun int(v: Int) = ByteBuffer.allocate(4).putInt(v).array()

    private fun message(method: Int, cls: Int, signed: Boolean = true, body: Builder.() -> Unit): ByteArray {
        val m = Builder(method or cls)
        m.body()
        val b = m.b
        val key = authKey
        if (signed && key != null) {
            m.attr(USERNAME, user.toByteArray()); m.attr(REALM, realm!!); m.attr(NONCE, nonce!!)
            // MESSAGE-INTEGRITY over all before it; length already counts it.
            b.putShort(2, (b.position() - 20 + 24).toShort())
            val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(key, "HmacSHA1")) }
            mac.update(b.array(), 0, b.position())
            m.attr(MESSAGE_INTEGRITY, mac.doFinal())
        }
        b.putShort(2, (b.position() - 20 + 8).toShort())
        val crc = CRC32().apply { update(b.array(), 0, b.position()) }
        m.attr(FINGERPRINT, int(crc.value.toInt() xor 0x5354554E))
        return b.array().copyOf(b.position())
    }

    private class Message(val type: Int, val tx: ByteArray) {
        val cls get() = type and 0x0110
        var error = 0
        var realm: ByteArray? = null
        var nonce: ByteArray? = null
        var relayed: InetSocketAddress? = null
        var peer: InetSocketAddress? = null
        var lifetime: Int? = null
        var mapped: InetSocketAddress? = null
        var data: ByteArray? = null
    }

    private fun parseMessage(d: ByteArray, len: Int): Message? {
        val b = ByteBuffer.wrap(d, 0, len)
        val type = b.short.toInt() and 0x3FFF
        val n = b.short.toInt() and 0xFFFF
        if (20 + n > len) return null
        b.int
        val tx = ByteArray(12).also { b.get(it) }
        val m = Message(type, tx)
        val end = 20 + n
        while (b.position() + 4 <= end) {
            val at = b.short.toInt() and 0xFFFF; val alen = b.short.toInt() and 0xFFFF
            val start = b.position()
            if (start + alen > end) return null
            val v = ByteArray(alen).also { b.get(it) }
            when (at) {
                ERROR_CODE -> if (alen >= 4) m.error = (v[2].toInt() and 7) * 100 + (v[3].toInt() and 255)
                REALM -> m.realm = v
                NONCE -> m.nonce = v
                XOR_RELAYED_ADDRESS -> m.relayed = xorAddress(v, tx)
                XOR_PEER_ADDRESS -> m.peer = xorAddress(v, tx)
                XOR_MAPPED_ADDRESS -> m.mapped = xorAddress(v, tx)
                LIFETIME -> if (alen == 4) m.lifetime = ByteBuffer.wrap(v).int
                DATA -> m.data = v
            }
            b.position(start + ((alen + 3) and 3.inv()).coerceAtMost(end - start))
        }
        return m
    }

    private fun xorAddress(v: ByteArray, tx: ByteArray): InetSocketAddress? {
        if (v.size < 8) return null
        val port = (((v[2].toInt() and 255) shl 8) or (v[3].toInt() and 255)) xor (COOKIE ushr 16)
        val size = if (v[1].toInt() == 1) 4 else 16
        if (v.size < 4 + size) return null
        val mask = ByteBuffer.allocate(16).putInt(COOKIE).put(tx).array()
        val ip = ByteArray(size) { (v[4 + it].toInt() xor mask[it].toInt()).toByte() }
        return runCatching { InetSocketAddress(InetAddress.getByAddress(ip), port) }.getOrNull()
    }

    private fun methodName(m: Int) = when (m) { ALLOCATE -> "allocation"; REFRESH -> "renewal"; CHANNEL_BIND -> "channel"; else -> "binding" }

    companion object {
        const val PING = 0
        const val PONG = 1
        // "Nothing from you for [u16 ms]", sent w/ each ping while silent > MISS_MS; older games ignore kind.
        const val MISSING = 2
        // Ping gap + jitter.
        const val MISS_MS = 450L
        // Peer unsure this long after saying it misses us (repeats every KEEP_MS).
        const val MISSED_FOR_MS = 700L
        private const val HEAD = 4

        fun counter(heard: Long, low: Long): Long {
            var ctr = (heard and 0xFFFFFFL.inv()) or low
            if (ctr < heard - 0x800000) ctr += 0x1000000 else if (ctr > heard + 0x800000 && ctr >= 0x1000000) ctr -= 0x1000000
            return ctr
        }
        private const val TAG = 12
        private const val MAX_PACKET = 300
        // Ping interval before/after live; each side's pings keep the other's SURE_MS.
        const val PUNCH_MS = 200L
        const val KEEP_MS = 250L
        // Heard within -> live (send this way).
        const val LIVE_MS = 2500L
        // Heard within -> sure; a few lost pings in a row = trouble.
        const val SURE_MS = 700L
        // All live peers silent this long -> check allocation (NAT dropped mapping).
        private const val QUIET_MS = 3000L
        private const val RETRY_MS = 250L
        // Channels last 10 min, their permission 5: renew well inside.
        private const val BIND_MS = 120_000L
        private const val BINDING_MS = 10_000L
        private const val COOKIE = 0x2112A442

        private const val BINDING = 0x0001
        private const val ALLOCATE = 0x0003
        private const val REFRESH = 0x0004
        private const val CHANNEL_BIND = 0x0009
        private const val DATA_INDICATION = 0x0017
        private const val SUCCESS = 0x0100
        private const val ERROR = 0x0110

        private const val USERNAME = 0x0006
        private const val MESSAGE_INTEGRITY = 0x0008
        private const val ERROR_CODE = 0x0009
        private const val CHANNEL_NUMBER = 0x000C
        private const val LIFETIME = 0x000D
        private const val XOR_PEER_ADDRESS = 0x0012
        private const val DATA = 0x0013
        private const val REALM = 0x0014
        private const val NONCE = 0x0015
        private const val XOR_RELAYED_ADDRESS = 0x0016
        private const val XOR_MAPPED_ADDRESS = 0x0020
        private const val REQUESTED_TRANSPORT = 0x0019
        private const val FINGERPRINT = 0x8028
    }
}
