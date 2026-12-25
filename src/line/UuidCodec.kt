package adm.line

import java.io.EOFException

// Lossless offline codec for Hypixel non-player entity UUIDs (ADMP CODEC_UUID_LCG = 8).
//
// On Hypixel's 1.8 server, every non-player entity creates a fresh `new java.util.Random()` seeded with
// `seedUniquifier() ^ System.nanoTime()` and sets `UUID(rand.nextLong(), rand.nextLong())`.
// That 128-bit UUID is a 100% exact bijection of a single 48-bit seed `seed48 = (U ^ T) & MASK48`,
// where `U` steps by `* UNIQ (1181783497276652981L)` per `new Random()` call and `T` is `System.nanoTime() & MASK48`.
//
// Because LogPack already decodes the `id:int` column before the `uuid:uuid` column, both encoder and decoder
// deterministically sort rows by `eid` ascending (exact server creation order!) with zero extra metadata.
// Walking in ascending `eid` order turns 128 bits/entity into `(extra_k, dT)` (~20-24 bits/entity), with
// lookahead-verified anchor tracking (zero anchor poisoning), fast re-anchoring (mode 1), and 100% lossless
// fallbacks for isolated jumps (mode 2: 6B seed48) and non-LCG/v4 UUIDs (mode 3: 16B raw UUID).
object UuidCodec {
    private const val MASK48 = (1L shl 48) - 1L
    private const val SIGN48 = 1L shl 47
    private const val MUL = 0x5DEECE66DL
    private const val ADD = 0xBL
    private const val MUL_INV = 0xDFE05BCB1365L // MUL^-1 mod 2^48
    private const val UNIQ = 1181783497276652981L

    private const val MAX_EXTRA = 8192
    private const val ANCHOR_DT_K0 = 1L shl 36       // ~68.7 s for k == 0 (single candidate)
    private const val ANCHOR_DT_TIGHT = 1L shl 24    // ~16.7 ms forward for k > 0 (safe without lookahead)
    private const val ANCHOR_DT_WIDE = 1L shl 34     // ~17.2 s forward for k > 0 (verified by 1-entity lookahead)
    private const val ANCHOR_DT_NEG = 1L shl 20      // ~1.05 ms backward jitter
    private const val LOOKAHEAD_K = 256
    private const val LOOKAHEAD_DT = 1L shl 27       // ~134 ms (covers 2+ MC server ticks)
    private const val MAX_SOLVE_ATTEMPTS = 128

    private const val MODE_ANCHOR = 0
    private const val MODE_SET_ANCHOR = 1
    private const val MODE_SEED48 = 2
    private const val MODE_RAW16 = 3

    private val POW_UNIQ = LongArray(MAX_EXTRA).apply {
        var cur = 1L
        for (i in indices) {
            this[i] = cur
            cur = (cur * UNIQ) and MASK48
        }
    }

    init {
        check(((MUL * MUL_INV) and MASK48) == 1L) { "invalid MUL_INV" }
    }

    fun powUniqMod48(exp: Long): Long {
        if (exp == 0L) return 1L
        if (exp in 1L until MAX_EXTRA.toLong()) return POW_UNIQ[exp.toInt()]
        var e = exp
        var base = UNIQ and MASK48
        var res = 1L
        while (e > 0L) {
            if ((e and 1L) != 0L) res = (res * base) and MASK48
            base = (base * base) and MASK48
            e = e ushr 1
        }
        return res
    }

    fun uuidOfSeed(seed48: Long, out: ByteArray, off: Int) {
        var s = (seed48 xor MUL) and MASK48
        s = (s * MUL + ADD) and MASK48; val a1 = (s ushr 16).toInt()
        s = (s * MUL + ADD) and MASK48; val b1 = (s ushr 16).toInt()
        val msb = (a1.toLong() shl 32) + b1.toLong()
        s = (s * MUL + ADD) and MASK48; val a2 = (s ushr 16).toInt()
        s = (s * MUL + ADD) and MASK48; val b2 = (s ushr 16).toInt()
        val lsb = (a2.toLong() shl 32) + b2.toLong()
        writeLongBE(out, off, msb)
        writeLongBE(out, off + 8, lsb)
    }

    fun seedOfUuid(msb: Long, lsb: Long): Long {
        val b1 = msb.toInt()
        val a1 = (msb ushr 32).toInt() + if (b1 < 0) 1 else 0
        val base = (a1.toLong() and 0xFFFFFFFFL) shl 16
        for (lo in 0 until 65536) {
            val s1 = base or lo.toLong()
            val s2 = (s1 * MUL + ADD) and MASK48
            if ((s2 ushr 16).toInt() == b1) {
                val s3 = (s2 * MUL + ADD) and MASK48
                val s4 = (s3 * MUL + ADD) and MASK48
                val lsbCheck = ((s3 ushr 16).toInt().toLong() shl 32) + (s4 ushr 16).toInt().toLong()
                if (lsbCheck == lsb) {
                    val s0 = ((s1 - ADD) * MUL_INV) and MASK48
                    return (s0 xor MUL) and MASK48
                }
            }
        }
        return -1L
    }

    private fun signExtend48(v: Long): Long {
        val m = v and MASK48
        return if ((m and SIGN48) != 0L) m - (1L shl 48) else m
    }

    // Bit-lifting solver for the 48-bit seedUniquifier X at seeds[0], given 4 seeds with known small eid gaps ds[0..2]
    // whose nanoTimes agree on bits [lowBits..47].
    private fun solveUniquifier(seeds: LongArray, ds: IntArray, lowBits: Int): Long {
        val ex1 = ds[0].toLong()
        val ex2 = ex1 + ds[1].toLong()
        val ex3 = ex2 + ds[2].toLong()
        val m1 = powUniqMod48(ex1)
        val m2 = powUniqMod48(ex2)
        val m3 = powUniqMod48(ex3)
        val s0 = seeds[0]; val s1 = seeds[1]; val s2 = seeds[2]; val s3 = seeds[3]

        // Java's seedUniquifier starts at 8682522807148012L (divisible by 4) and multiplies by odd UNIQ,
        // so U & 3 == 0 ALWAYS — cuts the search space by 4x!
        val lowSize = 1 shl (lowBits - 2)
        var cand = LongArray(lowSize) { it.toLong() shl 2 }
        var cnt = lowSize
        var next = LongArray(lowSize)

        for (bit in lowBits until 48) {
            val bitMask = 1L shl bit
            val needed = cnt * 2
            if (next.size < needed) next = LongArray(needed)
            var out = 0
            for (i in 0 until cnt) {
                val x0 = cand[i]
                val r0 = (x0 xor s0) and bitMask
                if ((((x0 * m1) xor s1) and bitMask) == r0 &&
                    (((x0 * m2) xor s2) and bitMask) == r0 &&
                    (((x0 * m3) xor s3) and bitMask) == r0
                ) {
                    next[out++] = x0
                }
                val x1 = x0 or bitMask
                val r1 = (x1 xor s0) and bitMask
                if ((((x1 * m1) xor s1) and bitMask) == r1 &&
                    (((x1 * m2) xor s2) and bitMask) == r1 &&
                    (((x1 * m3) xor s3) and bitMask) == r1
                ) {
                    next[out++] = x1
                }
            }
            if (out == 0) return -1L
            val tmp = cand
            cand = next
            next = tmp
            cnt = out
        }

        for (i in 0 until cnt) {
            val x = cand[i] and MASK48
            val t0 = (x xor s0) and MASK48
            val t1 = (((x * m1) and MASK48) xor s1) and MASK48
            val t2 = (((x * m2) and MASK48) xor s2) and MASK48
            val t3 = (((x * m3) and MASK48) xor s3) and MASK48
            val d1 = signExtend48(t1 - t0)
            val d2 = signExtend48(t2 - t1)
            val d3 = signExtend48(t3 - t2)
            if (d1 in 0L until (1L shl 24) && d2 in 0L until (1L shl 24) && d3 in 0L until (1L shl 24)) {
                return x
            }
        }
        return -1L
    }

    private fun stableOrderByEid(eids: IntArray): IntArray {
        val n = eids.size
        val keys = LongArray(n) { i ->
            ((eids[i].toLong() xor 0x80000000L) shl 32) or (i.toLong() and 0xFFFFFFFFL)
        }
        keys.sort()
        return IntArray(n) { (keys[it] and 0xFFFFFFFFL).toInt() }
    }

    fun encode(eids: IntArray, rawUuids: ByteArray, rawLen: Int): ByteArray {
        val n = eids.size
        require(rawLen == n * 16) { "uuid col size mismatch: $rawLen vs ${n * 16}" }
        val ord = stableOrderByEid(eids)
        val ee = IntArray(n) { eids[ord[it]] }
        val se = LongArray(n) { p ->
            val off = ord[p] * 16
            seedOfUuid(readLongBE(rawUuids, off), readLongBE(rawUuids, off + 8))
        }

        val modes = ByteArray(n)
        val extras = ByteBuf(maxOf(64, n))
        val dts = ByteBuf(maxOf(128, n * 3))
        val escapes = ByteBuf(maxOf(128, n))

        var anchored = false
        var curEid = 0
        var curU = 0L
        var curT = 0L
        var solveAttempts = 0
        val winSeeds = LongArray(4)
        val winDs = IntArray(3)

        // Check if a candidate (eid, u, t) also locks the next LCG entity (zero false-positive anchor poisoning).
        fun verifiesNext(p: Int, eid: Int, u: Long, t: Long): Boolean {
            var q = p + 1
            while (q < n && se[q] < 0L) q++
            if (q >= n) return false
            val deid2 = ee[q].toLong() - eid.toLong()
            if (deid2 < 0L) return false
            val uBase2 = (u * powUniqMod48(deid2)) and MASK48
            val s2 = se[q]
            // k2 == 0 up to 1s
            val dt0 = signExtend48(((s2 xor uBase2) and MASK48) - t)
            if (dt0 in -ANCHOR_DT_NEG until (1L shl 30)) return true
            for (k2 in 1 until LOOKAHEAD_K) {
                val u2 = (uBase2 * POW_UNIQ[k2]) and MASK48
                val dt2 = signExtend48(((s2 xor u2) and MASK48) - t)
                if (dt2 in -ANCHOR_DT_NEG until LOOKAHEAD_DT) return true
            }
            return false
        }

        fun tryLockAt(start: Int, strictConsec: Boolean): Pair<Long, Long>? {
            if (solveAttempts >= MAX_SOLVE_ATTEMPTS) return null
            if (start + 3 >= n) return null
            for (q in 0 until 4) {
                if (se[start + q] < 0L) return null
                winSeeds[q] = se[start + q]
            }
            val maxD = if (strictConsec) 1 else 4
            for (q in 0 until 3) {
                val d = ee[start + q + 1] - ee[start + q]
                if (d < 1 || d > maxD) return null
                winDs[q] = d
            }
            solveAttempts++
            val x = solveUniquifier(winSeeds, winDs, 20)
            if (x < 0L) return null
            val t0 = (x xor winSeeds[0]) and MASK48
            return x to t0
        }

        var escapeStreak = 0
        for (p in 0 until n) {
            val seed = se[p]
            if (seed < 0L) {
                modes[p] = MODE_RAW16.toByte()
                escapes.raw(rawUuids, ord[p] * 16, 16)
                continue
            }

            val eid = ee[p]
            if (anchored) {
                val deid = eid.toLong() - curEid.toLong()
                val uBase = (curU * powUniqMod48(deid)) and MASK48

                var bestK = -1
                var bestDt = 0L
                var bestU = 0L
                var bestT = 0L
                var bestCost = Int.MAX_VALUE

                // 1) Fast path: k == 0 (single candidate — odds 2^-12 even up to 68s; NEVER clobber with k > 0!)
                val t0 = (seed xor uBase) and MASK48
                val dt0 = signExtend48(t0 - curT)
                if (dt0 in -ANCHOR_DT_NEG until ANCHOR_DT_K0) {
                    bestK = 0
                    bestDt = dt0
                    bestU = uBase
                    bestT = t0
                    bestCost = 8 + zigzagLen(dt0)
                }

                // 2) Only when k == 0 did NOT match: search k in 1 until MAX_EXTRA.
                //    Small k <= 64 within 4 ms is safe directly (64 * 2^22 / 2^48 = 2^-20);
                //    larger k or wider dT (up to 2.15 s) MUST pass 1-entity lookahead verification!
                if (bestK < 0) {
                    for (k in 1 until MAX_EXTRA) {
                        val u = (uBase * POW_UNIQ[k]) and MASK48
                        val t = (seed xor u) and MASK48
                        val dt = signExtend48(t - curT)
                        if (dt in -ANCHOR_DT_NEG until ANCHOR_DT_WIDE) {
                            val safeDirect = k <= 64 && dt in -ANCHOR_DT_NEG until (1L shl 22)
                            if (safeDirect || verifiesNext(p, eid, u, t)) {
                                bestK = k
                                bestDt = dt
                                bestU = u
                                bestT = t
                                bestCost = varintLen(k) + zigzagLen(dt)
                                break
                            }
                        }
                    }
                }

                if (bestK >= 0) {
                    modes[p] = MODE_ANCHOR.toByte()
                    extras.varint(bestK)
                    dts.zzLong(bestDt)
                    curEid = eid
                    curU = bestU
                    curT = bestT
                    escapeStreak = 0
                    continue
                }
                escapeStreak++
            }

            // Re-lock on a strictly consecutive [1, 1, 1] cluster first; allow [1..4] if unanchored or stuck.
            val locked = if (!anchored) {
                tryLockAt(p, strictConsec = true) ?: tryLockAt(p, strictConsec = false)
            } else if (escapeStreak >= 3) {
                tryLockAt(p, strictConsec = true) ?: if (escapeStreak >= 12) tryLockAt(p, strictConsec = false) else null
            } else null

            if (locked != null) {
                curEid = eid
                curU = locked.first
                curT = locked.second
                anchored = true
                escapeStreak = 0
                modes[p] = MODE_SET_ANCHOR.toByte()
                escapes.u48(curU)
                escapes.u48(curT)
                continue
            }

            modes[p] = MODE_SEED48.toByte()
            escapes.u48(seed)
        }

        val out = ByteBuf(16 + n + extras.size + dts.size + escapes.size)
        out.varint(extras.size)
        out.varint(dts.size)
        out.varint(escapes.size)
        out.raw(modes, 0, n)
        out.raw(extras.b, 0, extras.size)
        out.raw(dts.b, 0, dts.size)
        out.raw(escapes.b, 0, escapes.size)
        return out.toByteArray()
    }

    fun decode(eids: IntArray, src: ByteArray, off: Int, len: Int): ByteArray {
        val n = eids.size
        val ord = stableOrderByEid(eids)
        val hdr = ByteCur(src, off, off + len)
        val extrasLen = hdr.varint()
        val dtsLen = hdr.varint()
        val escapesLen = hdr.varint()
        val modesOff = hdr.pos
        val extrasOff = modesOff + n
        val dtsOff = extrasOff + extrasLen
        val escapesOff = dtsOff + dtsLen
        if (escapesOff + escapesLen > off + len) throw EOFException("truncated CODEC_UUID_LCG payload")

        val extras = ByteCur(src, extrasOff, extrasOff + extrasLen)
        val dts = ByteCur(src, dtsOff, dtsOff + dtsLen)
        val escapes = ByteCur(src, escapesOff, escapesOff + escapesLen)

        val out = ByteArray(n * 16)
        var curEid = 0
        var curU = 0L
        var curT = 0L

        for (p in 0 until n) {
            val row = ord[p]
            val dstOff = row * 16
            when (src[modesOff + p].toInt() and 0xff) {
                MODE_ANCHOR -> {
                    val eid = eids[row]
                    val k = extras.varint()
                    val dt = dts.zzLong()
                    val step = (eid.toLong() - curEid.toLong()) + k.toLong()
                    curU = (curU * powUniqMod48(step)) and MASK48
                    curT = (curT + dt) and MASK48
                    curEid = eid
                    uuidOfSeed((curU xor curT) and MASK48, out, dstOff)
                }
                MODE_SET_ANCHOR -> {
                    curEid = eids[row]
                    curU = escapes.u48()
                    curT = escapes.u48()
                    uuidOfSeed((curU xor curT) and MASK48, out, dstOff)
                }
                MODE_SEED48 -> {
                    val seed = escapes.u48()
                    uuidOfSeed(seed, out, dstOff)
                }
                MODE_RAW16 -> {
                    escapes.copyTo(out, dstOff, 16)
                }
                else -> error("unknown UuidCodec mode ${src[modesOff + p].toInt() and 0xff}")
            }
        }
        return out
    }

    private fun varintLen(v: Int): Int {
        val x = v.toLong() and 0xFFFFFFFFL
        return when {
            x < (1L shl 7) -> 8
            x < (1L shl 14) -> 16
            x < (1L shl 21) -> 24
            x < (1L shl 28) -> 32
            else -> 40
        }
    }

    private fun zigzagLen(v: Long): Int {
        val zz = (v shl 1) xor (v shr 63)
        return when {
            zz == 0L -> 8
            else -> ((64 - java.lang.Long.numberOfLeadingZeros(zz) + 6) / 7) * 8
        }
    }

    private fun readLongBE(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xffL) shl 56) or
            ((b[o + 1].toLong() and 0xffL) shl 48) or
            ((b[o + 2].toLong() and 0xffL) shl 40) or
            ((b[o + 3].toLong() and 0xffL) shl 32) or
            ((b[o + 4].toLong() and 0xffL) shl 24) or
            ((b[o + 5].toLong() and 0xffL) shl 16) or
            ((b[o + 6].toLong() and 0xffL) shl 8) or
            (b[o + 7].toLong() and 0xffL)

    private fun writeLongBE(b: ByteArray, o: Int, v: Long) {
        b[o] = (v ushr 56).toByte()
        b[o + 1] = (v ushr 48).toByte()
        b[o + 2] = (v ushr 40).toByte()
        b[o + 3] = (v ushr 32).toByte()
        b[o + 4] = (v ushr 24).toByte()
        b[o + 5] = (v ushr 16).toByte()
        b[o + 6] = (v ushr 8).toByte()
        b[o + 7] = v.toByte()
    }

    private class ByteBuf(cap: Int) {
        var b = ByteArray(cap)
        var size = 0

        private fun ensure(n: Int) {
            if (size + n <= b.size) return
            var c = b.size
            while (c < size + n) c *= 2
            b = b.copyOf(c)
        }

        fun u8(v: Int) { ensure(1); b[size++] = v.toByte() }

        fun u48(v: Long) {
            ensure(6)
            b[size++] = (v ushr 40).toByte()
            b[size++] = (v ushr 32).toByte()
            b[size++] = (v ushr 24).toByte()
            b[size++] = (v ushr 16).toByte()
            b[size++] = (v ushr 8).toByte()
            b[size++] = v.toByte()
        }

        fun raw(src: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            ensure(len)
            System.arraycopy(src, off, b, size, len)
            size += len
        }

        fun varint(v: Int) {
            var x = v
            while ((x and -0x80) != 0) {
                u8((x and 0x7f) or 0x80)
                x = x ushr 7
            }
            u8(x)
        }

        fun varlong(v: Long) {
            var x = v
            while ((x and -0x80L) != 0L) {
                u8(((x and 0x7fL) or 0x80L).toInt())
                x = x ushr 7
            }
            u8(x.toInt())
        }

        fun zzLong(v: Long) = varlong((v shl 1) xor (v shr 63))

        fun toByteArray(): ByteArray = b.copyOf(size)
    }

    private class ByteCur(val b: ByteArray, var pos: Int, val end: Int) {
        fun u8(): Int {
            if (pos >= end) throw EOFException()
            return b[pos++].toInt() and 0xff
        }

        fun u48(): Long {
            if (pos + 6 > end) throw EOFException()
            val v = ((b[pos].toLong() and 0xffL) shl 40) or
                ((b[pos + 1].toLong() and 0xffL) shl 32) or
                ((b[pos + 2].toLong() and 0xffL) shl 24) or
                ((b[pos + 3].toLong() and 0xffL) shl 16) or
                ((b[pos + 4].toLong() and 0xffL) shl 8) or
                (b[pos + 5].toLong() and 0xffL)
            pos += 6
            return v
        }

        fun copyTo(dst: ByteArray, dstOff: Int, len: Int) {
            if (pos + len > end) throw EOFException()
            System.arraycopy(b, pos, dst, dstOff, len)
            pos += len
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

        fun zzLong(): Long {
            val raw = varlong()
            return (raw ushr 1) xor -(raw and 1L)
        }
    }
}
