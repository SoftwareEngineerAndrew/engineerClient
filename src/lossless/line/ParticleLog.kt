package adm.line

import io.netty.buffer.Unpooled
import net.minecraft.core.particles.BlockParticleOption
import net.minecraft.core.particles.ColorParticleOption
import net.minecraft.core.particles.DustParticleOptions
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.particles.ParticleType
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.particles.SimpleParticleType
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.world.level.block.Block

// Stateful 100%-bit-exact encoder and lockstep Reader for ClientboundLevelParticlesPacket:
//   - Drops pure visual/ambient server-RNG particles unless Encoder.extras is on.
//   - Per-run BaseStyle table (part.style) with inlineDist for Gaussian-dist poof and inlineColor for ColorParticleOption.
//   - Consecutive same-style burst batching (part.burst) with 256-slot fixed-ID LRU position cache,
//     per-style previous-position + linear beam extrapolation (2*p1 - p2), and signed-LE ordered-int float32 residuals.
object ParticleLog {
    var stats: HashMap<String, Int>? = null
    // Verification tap for ParticleCheck (null during ADM_TIME / live play -> zero overhead).
    var rawTap: ((ClientboundLevelParticlesPacket) -> Unit)? = null

    private const val FLAG_OVERRIDE = 1
    private const val FLAG_INLINE_DIST = 2
    private const val FLAG_INLINE_COLOR = 4

    private val EMPTY_BYTES = ByteArray(0)
    private val write = Encoder.write

    private class StyleKey(
        var typeId: Int,
        var opt: ByteArray,
        var flags: Int,
        var count: Int,
        var dxBits: Int,
        var dyBits: Int,
        var dzBits: Int,
        var spdBits: Int,
    ) {
        var hash = computeHash()

        fun computeHash(): Int {
            var h = typeId
            h = h * 31 + opt.contentHashCode()
            h = h * 31 + flags
            h = h * 31 + count
            h = h * 31 + dxBits
            h = h * 31 + dyBits
            h = h * 31 + dzBits
            h = h * 31 + spdBits
            return h
        }

        fun set(
            typeId: Int,
            opt: ByteArray,
            flags: Int,
            count: Int,
            dxBits: Int,
            dyBits: Int,
            dzBits: Int,
            spdBits: Int,
        ) {
            this.typeId = typeId
            this.opt = opt
            this.flags = flags
            this.count = count
            this.dxBits = dxBits
            this.dyBits = dyBits
            this.dzBits = dzBits
            this.spdBits = spdBits
            this.hash = computeHash()
        }

        fun copy(): StyleKey = StyleKey(typeId, opt, flags, count, dxBits, dyBits, dzBits, spdBits)

        override fun hashCode() = hash
        override fun equals(other: Any?): Boolean =
            other is StyleKey &&
                typeId == other.typeId &&
                flags == other.flags &&
                count == other.count &&
                dxBits == other.dxBits &&
                dyBits == other.dyBits &&
                dzBits == other.dzBits &&
                spdBits == other.spdBits &&
                opt.contentEquals(other.opt)
    }

    private class StyleHist {
        var seen = 0
        var px = 0
        var py = 0
        var pz = 0
        var p2x = 0
        var p2y = 0
        var p2z = 0

        fun record(ox: Int, oy: Int, oz: Int) {
            p2x = px
            p2y = py
            p2z = pz
            px = ox
            py = oy
            pz = oz
            if (seen < 2) seen++
        }
    }

    // 256-slot fixed-ID LRU cache of ordered-int (ox, oy, oz) positions.
    // Slot IDs never move on hit (only LRU eviction order changes), keeping slot bytes stable for compression.
    internal class PosCache(private val withHash: Boolean) {
        val cx = IntArray(256)
        val cy = IntArray(256)
        val cz = IntArray(256)
        private val prev = IntArray(256)
        private val next = IntArray(256)
        private val buckets = if (withHash) IntArray(512) { -1 } else IntArray(0)
        private val hashNext = if (withHash) IntArray(256) { -1 } else IntArray(0)
        private var count = 0
        private var head = -1
        private var tail = -1

        fun reset() {
            count = 0
            head = -1
            tail = -1
            if (withHash) {
                buckets.fill(-1)
                hashNext.fill(-1)
            }
        }

        private fun bucket(ox: Int, oy: Int, oz: Int): Int {
            var h = (ox * -1640531527) xor (oy * -2048144777) xor (oz * -1028477379)
            h = h xor (h ushr 16)
            return h and 511
        }

        private fun hashRemove(s: Int, ox: Int, oy: Int, oz: Int) {
            val b = bucket(ox, oy, oz)
            var cur = buckets[b]
            var prv = -1
            while (cur != -1) {
                if (cur == s) {
                    if (prv == -1) buckets[b] = hashNext[cur] else hashNext[prv] = hashNext[cur]
                    hashNext[cur] = -1
                    return
                }
                prv = cur
                cur = hashNext[cur]
            }
        }

        fun find(ox: Int, oy: Int, oz: Int): Int {
            var s = buckets[bucket(ox, oy, oz)]
            while (s != -1) {
                if (cx[s] == ox && cy[s] == oy && cz[s] == oz) return s
                s = hashNext[s]
            }
            return -1
        }

        fun touch(s: Int) {
            if (s == head) return
            val p = prev[s]
            val n = next[s]
            if (p != -1) next[p] = n
            if (n != -1) prev[n] = p else tail = p
            prev[s] = -1
            next[s] = head
            if (head != -1) prev[head] = s else tail = s
            head = s
        }

        fun insert(ox: Int, oy: Int, oz: Int): Int {
            val s: Int
            if (count < 256) {
                s = count++
            } else {
                s = tail
                val p = prev[s]
                if (p != -1) next[p] = -1 else head = -1
                tail = p
                if (withHash) hashRemove(s, cx[s], cy[s], cz[s])
            }
            cx[s] = ox
            cy[s] = oy
            cz[s] = oz
            prev[s] = -1
            next[s] = head
            if (head != -1) prev[head] = s else tail = s
            head = s
            if (withHash) {
                val b = bucket(ox, oy, oz)
                hashNext[s] = buckets[b]
                buckets[b] = s
            }
            return s
        }
    }

    private fun toOrdered(bits: Int): Int = bits xor (if (bits < 0) 0x7fffffff else 0)
    private fun fromOrdered(o: Int): Int = o xor (if (o < 0) 0x7fffffff else 0)

    private fun linearPred(o1: Int, o2: Int): Int {
        val f1 = Float.fromBits(fromOrdered(o1))
        val f2 = Float.fromBits(fromOrdered(o2))
        return toOrdered((2.0f * f1 - f2).toRawBits())
    }

    private fun signedLELen(v: Int): Int = when {
        v == 0 -> 0
        v in -128..127 -> 1
        v in -32768..32767 -> 2
        v in -8388608..8388607 -> 3
        else -> 4
    }

    private fun writeSignedLE(out: LogOut, v: Int, len: Int) {
        if (len >= 1) out.u8(v and 0xff)
        if (len >= 2) out.u8((v ushr 8) and 0xff)
        if (len >= 3) out.u8((v ushr 16) and 0xff)
        if (len >= 4) out.u8((v ushr 24) and 0xff)
    }

    private fun readSignedLE(r: LogIn, len: Int): Int = when (len) {
        0 -> 0
        1 -> r.u8().toByte().toInt()
        2 -> {
            val b0 = r.u8()
            val b1 = r.u8()
            ((b0 or (b1 shl 8)) shl 16) shr 16
        }
        3 -> {
            val b0 = r.u8()
            val b1 = r.u8()
            val b2 = r.u8()
            ((b0 or (b1 shl 8) or (b2 shl 16)) shl 8) shr 8
        }
        else -> {
            val b0 = r.u8()
            val b1 = r.u8()
            val b2 = r.u8()
            val b3 = r.u8()
            b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }
    }

    // Encoder state
    private val styleMap = HashMap<StyleKey, Int>()
    private val styleHist = ArrayList<StyleHist>()
    private val probeKey = StyleKey(0, EMPTY_BYTES, 0, 0, 0, 0, 0, 0)

    private val cache = PosCache(withHash = true)
    private var globalX = 0
    private var globalY = 0
    private var globalZ = 0
    private var hasGlobal = false

    private var burstStyle = -1
    private var burstCount = 0
    private val burstOut = LogOut()
    private var flushing = false

    // Scratch / option byte caches
    private val encBuf = Unpooled.buffer(64)
    private val dustOptCache = HashMap<Long, ByteArray>()
    private val blockOptCache = HashMap<Long, ByteArray>()

    fun reset() {
        styleMap.clear()
        styleHist.clear()
        cache.reset()
        globalX = 0
        globalY = 0
        globalZ = 0
        hasGlobal = false
        burstStyle = -1
        burstCount = 0
        burstOut.clear()
        flushing = false
        if (dustOptCache.size > 4096) dustOptCache.clear()
        if (blockOptCache.size > 4096) blockOptCache.clear()
    }

    fun away() {
        flush()
    }

    fun flush() {
        if (flushing || burstStyle < 0) return
        flushing = true
        try {
            val sid = burstStyle
            val cnt = burstCount
            val data = burstOut.b.copyOf(burstOut.size)
            burstStyle = -1
            burstCount = 0
            burstOut.clear()
            write(PartBurst(sid, data))
            stats?.merge("particles: burst", 1, Int::plus)
            stats?.merge("particles: kept", cnt, Int::plus)
        } finally {
            flushing = false
        }
    }

    private fun isDroppedCosmetic(p: ClientboundLevelParticlesPacket): Boolean {
        val opt = p.particle()
        val type = opt.type
        return when {
            type === ParticleTypes.POOF && !p.overrideLimiter() -> true
            type === ParticleTypes.DRIPPING_LAVA -> true
            type === ParticleTypes.ANGRY_VILLAGER -> true
            type === ParticleTypes.ENCHANT -> true
            type === ParticleTypes.ENTITY_EFFECT -> true
            opt is DustParticleOptions && (Peek.color(opt) and 0xffffff) == 0x00c800 -> true
            else -> false
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun encodeOptions(type: ParticleType<*>, opt: ParticleOptions): ByteArray? {
        val reg = Values.registries ?: return null
        encBuf.clear()
        val codec = type.streamCodec() as StreamCodec<RegistryFriendlyByteBuf, ParticleOptions>
        codec.encode(RegistryFriendlyByteBuf(encBuf, reg), opt)
        val out = ByteArray(encBuf.readableBytes())
        encBuf.readBytes(out)
        return out
    }

    private fun optBytesFor(typeId: Int, type: ParticleType<*>, opt: ParticleOptions, inlineColor: Boolean): ByteArray? {
        if (inlineColor || type is SimpleParticleType) return EMPTY_BYTES
        if (opt is DustParticleOptions) {
            val k = ((Peek.color(opt).toLong() and 0xffffffffL) shl 32) or (opt.scale.toRawBits().toLong() and 0xffffffffL)
            return dustOptCache[k] ?: encodeOptions(type, opt)?.also { dustOptCache[k] = it }
        }
        if (opt is BlockParticleOption) {
            val k = (typeId.toLong() shl 32) or (Block.getId(opt.state).toLong() and 0xffffffffL)
            return blockOptCache[k] ?: encodeOptions(type, opt)?.also { blockOptCache[k] = it }
        }
        return encodeOptions(type, opt)
    }

    // Returns 0 = fallback to raw, 1 = claimed, 2 = dropped.
    fun particle(p: ClientboundLevelParticlesPacket): Int {
        if (!Rooms.on) return 0
        if (!Encoder.extras && isDroppedCosmetic(p)) {
            stats?.merge("particles: dropped", 1, Int::plus)
            return 2
        }

        // Verify bit-exact invariants before claiming.
        val x = p.x()
        val y = p.y()
        val z = p.z()
        val fx = x.toFloat()
        val fy = y.toFloat()
        val fz = z.toFloat()
        if (java.lang.Double.doubleToRawLongBits(x) != java.lang.Double.doubleToRawLongBits(fx.toDouble()) ||
            java.lang.Double.doubleToRawLongBits(y) != java.lang.Double.doubleToRawLongBits(fy.toDouble()) ||
            java.lang.Double.doubleToRawLongBits(z) != java.lang.Double.doubleToRawLongBits(fz.toDouble())
        ) return 0

        val spd = p.xMaxSpeed()
        val spdBits = spd.toRawBits()
        if (spdBits != p.yMaxSpeed().toRawBits() || spdBits != p.zMaxSpeed().toRawBits()) return 0
        if (!p.alwaysShow() || p.randomizationType() !== ClientboundLevelParticlesPacket.RandomizationType.DEFAULT) return 0
        val count = p.count()
        if (count < 0) return 0

        val opt = p.particle()
        val type = opt.type
        val typeId = BuiltInRegistries.PARTICLE_TYPE.getId(type)
        if (typeId < 0) return 0

        val inlineDist = type === ParticleTypes.POOF && !p.overrideLimiter()
        val inlineColor = opt is ColorParticleOption
        val optBytes = optBytesFor(typeId, type, opt, inlineColor) ?: return 0

        val flags = (if (p.overrideLimiter()) FLAG_OVERRIDE else 0) or
            (if (inlineDist) FLAG_INLINE_DIST else 0) or
            (if (inlineColor) FLAG_INLINE_COLOR else 0)

        val dx = if (inlineDist) 0f else p.xDist()
        val dy = if (inlineDist) 0f else p.yDist()
        val dz = if (inlineDist) 0f else p.zDist()
        val dxBits = dx.toRawBits()
        val dyBits = dy.toRawBits()
        val dzBits = dz.toRawBits()

        rawTap?.invoke(p)

        probeKey.set(typeId, optBytes, flags, count, dxBits, dyBits, dzBits, spdBits)
        var styleId = styleMap[probeKey]
        if (styleId == null) {
            flush()
            styleId = styleHist.size
            styleMap[probeKey.copy()] = styleId
            styleHist += StyleHist()
            write(PartStyle(typeId, optBytes, flags, count, dx, dy, dz, spd))
            stats?.merge("particles: style", 1, Int::plus)
        } else if (burstStyle >= 0 && burstStyle != styleId) {
            flush()
        }

        if (burstStyle < 0) {
            burstStyle = styleId
            burstCount = 0
            burstOut.clear()
        }

        val sh = styleHist[styleId]
        val hasRef = sh.seen > 0 || hasGlobal
        val refX = if (sh.seen > 0) sh.px else globalX
        val refY = if (sh.seen > 0) sh.py else globalY
        val refZ = if (sh.seen > 0) sh.pz else globalZ

        val ox = toOrdered(fx.toRawBits())
        val oy = toOrdered(fy.toRawBits())
        val oz = toOrdered(fz.toRawBits())

        if (hasRef && ox == refX && oy == refY && oz == refZ) {
            burstOut.u8(1)
            stats?.merge("particles: pos same", 1, Int::plus)
        } else {
            val slot = cache.find(ox, oy, oz)
            if (slot >= 0) {
                cache.touch(slot)
                if (slot < 128) {
                    burstOut.u8(128 + slot)
                } else {
                    burstOut.u8(0)
                    burstOut.u8(slot)
                }
                stats?.merge("particles: pos cache", 1, Int::plus)
            } else {
                val rdx = ox - refX
                val rdy = oy - refY
                val rdz = oz - refZ
                val xl = signedLELen(rdx)
                val yl = signedLELen(rdy)
                val zl = signedLELen(rdz)
                var wroteLin = false
                if (sh.seen >= 2) {
                    val ldx = ox - linearPred(sh.px, sh.p2x)
                    val ldy = oy - linearPred(sh.py, sh.p2y)
                    val ldz = oz - linearPred(sh.pz, sh.p2z)
                    if (ldx == 0 && ldy == 0 && ldz == 0) {
                        burstOut.u8(127)
                        wroteLin = true
                        stats?.merge("particles: pos lin0", 1, Int::plus)
                    } else {
                        val lxl = signedLELen(ldx)
                        val lyl = signedLELen(ldy)
                        val lzl = signedLELen(ldz)
                        if (1 + lxl + lyl + lzl < xl + yl + zl) {
                            burstOut.u8(126)
                            burstOut.u8(lxl + 5 * lyl + 25 * lzl)
                            writeSignedLE(burstOut, ldx, lxl)
                            writeSignedLE(burstOut, ldy, lyl)
                            writeSignedLE(burstOut, ldz, lzl)
                            wroteLin = true
                            stats?.merge("particles: pos lin", 1, Int::plus)
                        }
                    }
                }
                if (!wroteLin) {
                    burstOut.u8(1 + xl + 5 * yl + 25 * zl)
                    writeSignedLE(burstOut, rdx, xl)
                    writeSignedLE(burstOut, rdy, yl)
                    writeSignedLE(burstOut, rdz, zl)
                    stats?.merge("particles: pos delta", 1, Int::plus)
                }
                cache.insert(ox, oy, oz)
            }
        }

        sh.record(ox, oy, oz)
        globalX = ox
        globalY = oy
        globalZ = oz
        hasGlobal = true

        if (inlineDist) {
            burstOut.f32(p.xDist())
            burstOut.f32(p.yDist())
            burstOut.f32(p.zDist())
        }
        if (inlineColor) {
            burstOut.u32(Peek.color(opt as ColorParticleOption))
        }

        burstCount++
        return 1
    }

    // Lockstep decoder mirroring ParticleLog's state machine to reconstruct exact ClientboundLevelParticlesPacket instances.
    class Reader {
        private class Style(
            val options: ParticleOptions?,
            val colorType: ParticleType<ColorParticleOption>?,
            val overrideLimiter: Boolean,
            val inlineDist: Boolean,
            val inlineColor: Boolean,
            val count: Int,
            val dx: Float,
            val dy: Float,
            val dz: Float,
            val spd: Float,
        ) {
            val hist = StyleHist()
        }

        private val styles = ArrayList<Style>()
        private val cache = PosCache(withHash = false)
        private val reader = LogIn()
        private var globalX = 0
        private var globalY = 0
        private var globalZ = 0
        private var hasGlobal = false

        fun reset() {
            styles.clear()
            cache.reset()
            globalX = 0
            globalY = 0
            globalZ = 0
            hasGlobal = false
        }

        @Suppress("UNCHECKED_CAST")
        private fun decodeStyle(l: PartStyle): Style {
            val type = BuiltInRegistries.PARTICLE_TYPE.byId(l.type)
                ?: error("unknown particle type id ${l.type}")
            val overrideLimiter = (l.flags and FLAG_OVERRIDE) != 0
            val inlineDist = (l.flags and FLAG_INLINE_DIST) != 0
            val inlineColor = (l.flags and FLAG_INLINE_COLOR) != 0
            val options: ParticleOptions?
            val colorType: ParticleType<ColorParticleOption>?
            if (inlineColor) {
                options = null
                colorType = type as ParticleType<ColorParticleOption>
            } else if (type is SimpleParticleType && l.opt.isEmpty()) {
                options = type
                colorType = null
            } else {
                val reg = Values.registries ?: error("ParticleLog.Reader decode without registries")
                val codec = type.streamCodec() as StreamCodec<RegistryFriendlyByteBuf, ParticleOptions>
                options = codec.decode(RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(l.opt), reg))
                colorType = null
            }
            return Style(options, colorType, overrideLimiter, inlineDist, inlineColor, l.count, l.dx, l.dy, l.dz, l.spd)
        }

        fun expand(l: Line, out: MutableList<ClientboundLevelParticlesPacket>): Boolean {
            when (l) {
                is PartStyle -> styles += decodeStyle(l)
                is PartBurst -> {
                    val st = styles[l.style]
                    val sh = st.hist
                    val r = reader
                    r.of(l.data, l.data.size)
                    while (r.hasMore) {
                        val hasRef = sh.seen > 0 || hasGlobal
                        val refX = if (sh.seen > 0) sh.px else globalX
                        val refY = if (sh.seen > 0) sh.py else globalY
                        val refZ = if (sh.seen > 0) sh.pz else globalZ

                        val tag = r.u8()
                        val ox: Int
                        val oy: Int
                        val oz: Int
                        when {
                            tag == 0 -> {
                                val slot = r.u8()
                                ox = cache.cx[slot]
                                oy = cache.cy[slot]
                                oz = cache.cz[slot]
                                cache.touch(slot)
                            }
                            tag >= 128 -> {
                                val slot = tag - 128
                                ox = cache.cx[slot]
                                oy = cache.cy[slot]
                                oz = cache.cz[slot]
                                cache.touch(slot)
                            }
                            tag == 1 -> {
                                ox = refX
                                oy = refY
                                oz = refZ
                                if (!hasRef) cache.insert(ox, oy, oz)
                            }
                            tag in 2..125 -> {
                                val c = tag - 1
                                val xl = c % 5
                                val yl = (c / 5) % 5
                                val zl = c / 25
                                ox = refX + readSignedLE(r, xl)
                                oy = refY + readSignedLE(r, yl)
                                oz = refZ + readSignedLE(r, zl)
                                cache.insert(ox, oy, oz)
                            }
                            tag == 126 -> {
                                val c = r.u8()
                                val xl = c % 5
                                val yl = (c / 5) % 5
                                val zl = c / 25
                                ox = linearPred(sh.px, sh.p2x) + readSignedLE(r, xl)
                                oy = linearPred(sh.py, sh.p2y) + readSignedLE(r, yl)
                                oz = linearPred(sh.pz, sh.p2z) + readSignedLE(r, zl)
                                cache.insert(ox, oy, oz)
                            }
                            tag == 127 -> {
                                ox = linearPred(sh.px, sh.p2x)
                                oy = linearPred(sh.py, sh.p2y)
                                oz = linearPred(sh.pz, sh.p2z)
                                cache.insert(ox, oy, oz)
                            }
                            else -> error("invalid particle burst tag $tag")
                        }

                        sh.record(ox, oy, oz)
                        globalX = ox
                        globalY = oy
                        globalZ = oz
                        hasGlobal = true

                        val dx = if (st.inlineDist) r.f32() else st.dx
                        val dy = if (st.inlineDist) r.f32() else st.dy
                        val dz = if (st.inlineDist) r.f32() else st.dz
                        val opt = if (st.inlineColor) ColorParticleOption.create(st.colorType!!, r.u32()) else st.options!!

                        val x = Float.fromBits(fromOrdered(ox)).toDouble()
                        val y = Float.fromBits(fromOrdered(oy)).toDouble()
                        val z = Float.fromBits(fromOrdered(oz)).toDouble()

                        out += ClientboundLevelParticlesPacket(
                            opt,
                            st.overrideLimiter,
                            true,
                            x,
                            y,
                            z,
                            dx,
                            dy,
                            dz,
                            st.spd,
                            st.count,
                        )
                    }
                }
                else -> return false
            }
            return true
        }
    }
}
