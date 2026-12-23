package adm.line

import java.io.EOFException

// Lossless offline codec for ClientboundSoundPacket 64-bit ThreadLocalRandom seeds (ADMP CODEC_SOUND_SEED = 9).
//
// JDK 17+ ThreadLocalRandom computes `state += GOLDEN_GAMMA + 2 * threadId; output = mix64(state)`.
// Because `mix64` is a bijection on 64-bit longs, `unmix64(seed)` recovers the exact state, and consecutive
// sounds from the same server/proxy thread differ by `k * gamma(tid)` where `k` is a small positive integer.
// Tracking up to 8 LRU streams compresses 64-bit seeds down to ~5-6 bits/sound (~3.5-5 KB/run) with 99.9-100%
// lock rate and 100% bit-exact 64-bit reconstruction.
object SoundSeedCodec {
    private const val GOLDEN_GAMMA = -7046029254386353131L // 0x9E3779B97F4A7C15L
    private const val MIX1 = -49064778989728563L           // 0xFF51AFD7ED558CCDL
    private const val MIX2 = -4265267296055464877L         // 0xC4CEB9FE1A85EC53L
    private val UNMIX1 = inv64(MIX2)
    private val UNMIX2 = inv64(MIX1)

    private const val MAX_STREAMS = 8
    private const val MAX_TID = 4096
    private const val UNKNOWN_TTL = 40
    private const val KMAX = 1L shl 24

    private val TID_INV = LongArray(MAX_TID) { t -> inv64(GOLDEN_GAMMA + 2L * t) }

    private fun inv64(a: Long): Long {
        var x = 1L
        repeat(6) { x *= (2L - a * x) }
        check(a * x == 1L) { "invalid inv64" }
        return x
    }

    fun mix64(z0: Long): Long {
        var z = z0
        z = (z xor (z ushr 33)) * MIX1
        z = (z xor (z ushr 33)) * MIX2
        return z xor (z ushr 33)
    }

    fun unmix64(z0: Long): Long {
        var z = z0
        z = z xor (z ushr 33)
        z *= UNMIX1
        z = z xor (z ushr 33)
        z *= UNMIX2
        z = z xor (z ushr 33)
        return z
    }

    private fun gamma(tid: Int): Long = GOLDEN_GAMMA + 2L * tid.toLong()

    private class Stream(var tid: Int, var gInv: Long, var lastState: Long, val openedAt: Int)

    fun encode(rawVarlongs: ByteArray, rawLen: Int, n: Int): ByteArray {
        val cur = Cur(rawVarlongs, 0, rawLen)
        val states = LongArray(n) { unmix64(cur.varlong()) }

        val streams = ArrayList<Stream>(MAX_STREAMS)
        val ranks = ByteArray(n)
        val ks = Buf(maxOf(64, n * 2))
        val resets = Buf(maxOf(64, n / 4))

        for (i in 0 until n) {
            val st = states[i]
            var hitRank = -1
            var hitNewTid = -1
            var hitK = 0L

            for (rank in 0 until streams.size) {
                val s = streams[rank]
                val d = st - s.lastState
                if (s.tid >= 0) {
                    val k = d * s.gInv
                    if (k > 0L && k < KMAX) {
                        hitRank = rank
                        hitK = k
                        break
                    }
                } else if (i - s.openedAt <= UNKNOWN_TTL) {
                    for (t in 0 until MAX_TID) {
                        val k = d * TID_INV[t]
                        if (k > 0L && k < KMAX) {
                            s.tid = t
                            s.gInv = TID_INV[t]
                            hitRank = rank
                            hitNewTid = t
                            hitK = k
                            break
                        }
                    }
                    if (hitRank >= 0) break
                }
            }

            if (hitRank >= 0) {
                val s = streams.removeAt(hitRank)
                s.lastState = st
                streams.add(0, s)
                if (hitNewTid >= 0) {
                    ranks[i] = (8 + hitRank).toByte()
                    resets.u16(hitNewTid)
                } else {
                    ranks[i] = hitRank.toByte()
                }
                ks.varlong(hitK)
            } else {
                ranks[i] = 255.toByte()
                resets.u64(st)
                if (streams.size >= MAX_STREAMS) streams.removeAt(streams.size - 1)
                streams.add(0, Stream(-1, 0L, st, i))
            }
        }

        val out = Buf(16 + n + ks.size + resets.size)
        out.varint(ks.size)
        out.varint(resets.size)
        out.raw(ranks, 0, n)
        out.raw(ks.b, 0, ks.size)
        out.raw(resets.b, 0, resets.size)
        return out.toByteArray()
    }

    fun decode(src: ByteArray, off: Int, len: Int, n: Int): ByteArray {
        val hdr = Cur(src, off, off + len)
        val ksLen = hdr.varint()
        val resetsLen = hdr.varint()
        val ranksOff = hdr.pos
        val ksOff = ranksOff + n
        val resetsOff = ksOff + ksLen
        if (resetsOff + resetsLen > off + len) throw EOFException("truncated CODEC_SOUND_SEED payload")

        val ks = Cur(src, ksOff, ksOff + ksLen)
        val resets = Cur(src, resetsOff, resetsOff + resetsLen)
        val streams = ArrayList<Stream>(MAX_STREAMS)
        val out = Buf(maxOf(64, n * 9))

        for (i in 0 until n) {
            val tag = src[ranksOff + i].toInt() and 0xff
            val st: Long = when {
                tag < 8 -> {
                    val s = streams.removeAt(tag)
                    val k = ks.varlong()
                    val next = s.lastState + k * gamma(s.tid)
                    s.lastState = next
                    streams.add(0, s)
                    next
                }
                tag in 8..15 -> {
                    val s = streams.removeAt(tag - 8)
                    val tid = resets.u16()
                    val k = ks.varlong()
                    s.tid = tid
                    val next = s.lastState + k * gamma(tid)
                    s.lastState = next
                    streams.add(0, s)
                    next
                }
                tag == 255 -> {
                    val rawSt = resets.u64()
                    if (streams.size >= MAX_STREAMS) streams.removeAt(streams.size - 1)
                    streams.add(0, Stream(-1, 0L, rawSt, i))
                    rawSt
                }
                else -> error("unknown SoundSeedCodec tag $tag")
            }
            out.varlong(mix64(st))
        }
        return out.toByteArray()
    }

    private class Buf(cap: Int) {
        var b = ByteArray(cap)
        var size = 0

        private fun ensure(n: Int) {
            if (size + n <= b.size) return
            var c = b.size
            while (c < size + n) c *= 2
            b = b.copyOf(c)
        }

        fun u8(v: Int) { ensure(1); b[size++] = v.toByte() }
        fun u16(v: Int) { ensure(2); b[size++] = (v ushr 8).toByte(); b[size++] = v.toByte() }
        fun u64(v: Long) {
            ensure(8)
            for (s in 56 downTo 0 step 8) b[size++] = (v ushr s).toByte()
        }

        fun raw(src: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            ensure(len)
            System.arraycopy(src, off, b, size, len)
            size += len
        }

        fun varint(v: Int) {
            var x = v
            while ((x and -0x80) != 0) { u8((x and 0x7f) or 0x80); x = x ushr 7 }
            u8(x)
        }

        fun varlong(v: Long) {
            var x = v
            while ((x and -0x80L) != 0L) { u8(((x and 0x7fL) or 0x80L).toInt()); x = x ushr 7 }
            u8(x.toInt())
        }

        fun toByteArray(): ByteArray = b.copyOf(size)
    }

    private class Cur(val b: ByteArray, var pos: Int, val end: Int) {
        fun u8(): Int {
            if (pos >= end) throw EOFException()
            return b[pos++].toInt() and 0xff
        }

        fun u16(): Int = (u8() shl 8) or u8()

        fun u64(): Long {
            if (pos + 8 > end) throw EOFException()
            var r = 0L
            for (i in 0 until 8) r = (r shl 8) or (b[pos++].toLong() and 0xffL)
            return r
        }

        fun varint(): Int {
            var r = 0; var s = 0
            while (true) {
                val x = u8()
                r = r or ((x and 0x7f) shl s)
                if ((x and 0x80) == 0) return r
                s += 7
            }
        }

        fun varlong(): Long {
            var r = 0L; var s = 0
            while (true) {
                val x = u8()
                r = r or ((x and 0x7f).toLong() shl s)
                if ((x and 0x80) == 0) return r
                s += 7
            }
        }
    }
}
