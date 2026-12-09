package adm.line

import java.io.EOFException
import kotlin.math.ln

// Lossless outer columnar container for .admlog streams (sits outside Log.write, before zstd).
//
// Format (ADMP v1):
//   - 4B magic "ADMP", 1B version (1), 1B flags (0)
//   - verbatim .admlog header (varint len + bytes) and verbatim trailing/truncated tail (varint len + bytes)
//   - lineCount, activeFormCount, per-active-form (formId, rowCount, groupedByKeyFlag)
//   - per-column metadata (byteLen, codecId) in logical (form, field, subcol) order
//   - formId order stream (dense local 1-byte index when activeFormCount <= 256, else varint)
//   - column payloads sorted by field typeTag for homogeneous zstd entropy blocks & cross-form LZ77 matches
//
// Schema is derived automatically from catalogue/lines.txt (zero hardcoded form names). Multi-field forms whose
// field 0 is a repeated uint/u8 key are stably grouped by first-seen key (zero extra metadata), exposing smooth
// per-entity trajectories for adaptive delta/transpose codecs.
object LogPack {
    private const val ADML_MAGIC = 0x41444d4c
    private const val PACK_MAGIC = 0x41444d50 // "ADMP"
    private const val PACK_VERSION = 1
    private val ADML_HEADER_SIZE get() = 4 + 2 + 4 + 4 * Catalogue.sizes.size + 8

    // Field type codes derived from catalogue/lines.txt
    internal const val T_U8 = 0
    internal const val T_UINT = 1
    internal const val T_INT = 2
    internal const val T_F32 = 3
    internal const val T_F64 = 4
    internal const val T_UUID = 5
    internal const val T_TEXT = 6
    internal const val T_BYTES = 7
    internal const val T_UINTS = 8
    internal const val T_VEC3 = 9
    internal const val T_FRAMES = 10
    internal const val T_DATAS = 11
    internal const val T_ATTRS = 12
    internal const val T_GEAR = 13
    internal const val T_PSPAWN = 14
    internal const val T_SYNCRES = 15
    internal const val T_BITEM = 16
    internal const val T_BCONT = 17
    internal const val T_SBURST = 18
    internal const val T_MCLICK = 19
    internal const val T_ULONG = 20
    internal const val T_FRAMESD = 21
    internal const val T_YOURES = 22
    internal const val T_MSPAWN = 23
    internal const val T_MREFRESH = 24
    internal const val T_MOBMV = 25
    internal const val T_SSPAWN = 26
    internal const val T_PBURST = 27

    // Per-column adaptive lossless codecs
    private const val CODEC_RAW = 0
    private const val CODEC_U8_DELTA = 1
    private const val CODEC_TRANSPOSE = 2
    private const val CODEC_ORD_DELTA1_TR = 4
    private const val CODEC_ORD_DELTA2_TR = 5
    private const val CODEC_INT_DELTA1 = 6
    private const val CODEC_INT_DELTA2 = 7
    private const val CODEC_UUID_LCG = 8
    private const val CODEC_SOUND_SEED = 9

    class FormSchema(
        val id: Int,
        val name: String,
        val family: String,
        val fields: ByteArray,
        val fixedBytes: Int,
    )

    val forms: Array<FormSchema>
    val logTickId: Int
    val logEndId: Int
    val itemDefId: Int
    private val partStyleId: Int
    private val partBurstId: Int
    private val entUuidId: Int
    private val soundSeedId: Int
    private val staticItemFlags: ByteArray

    init {
        val roomFixed = Catalogue.kinds.size <= 256
        val stampFixed = Catalogue.doorKind.size <= 256
        val list = ArrayList<FormSchema>()
        var tickId = -1
        var endId = -1
        var iDefId = -1
        var pStyleId = -1
        var pBurstId = -1
        var eUuidId = -1
        var sSeedId = -1
        for (line in Catalogue.text("lines.txt")) {
            val w = line.trim().split(Regex("\\s+"))
            val id = list.size
            val name = w[0]
            if (name == "log.tick") tickId = id
            if (name == "log.end") endId = id
            if (name == "item.def") iDefId = id
            if (name == "part.style") pStyleId = id
            if (name == "part.burst") pBurstId = id
            if (name == "ent.uuid") eUuidId = id
            if (name == "sound.seed") sSeedId = id
            val fam = name.substringBefore('.')
            val fields = ByteArray(w.size - 1)
            var fixed = 0
            for (i in 1 until w.size) {
                val t = w[i].substringAfter(':').uppercase()
                val code = when (t) {
                    "BYTE", "CELL", "EDGE", "TURN", "TILE" -> T_U8
                    "ROOM" -> if (roomFixed) T_U8 else T_UINT
                    "STAMP" -> if (stampFixed) T_U8 else T_UINT
                    "UINT" -> T_UINT
                    "ULONG" -> T_ULONG
                    "INT" -> T_INT
                    "FLOAT" -> T_F32
                    "DOUBLE" -> T_F64
                    "UUID" -> T_UUID
                    "TEXT" -> T_TEXT
                    "BYTES", "BLOB" -> if (name == "part.burst" && i == 2) T_PBURST else T_BYTES
                    "UINTS" -> T_UINTS
                    "VEC3" -> T_VEC3
                    "FRAMES" -> T_FRAMES
                    "FRAMESD" -> T_FRAMESD
                    "DATAS" -> T_DATAS
                    "ATTRS" -> T_ATTRS
                    "GEAR" -> T_GEAR
                    "PSPAWN" -> T_PSPAWN
                    "MSPAWN" -> T_MSPAWN
                    "MREFRESH" -> T_MREFRESH
                    "MOBMV" -> T_MOBMV
                    "SSPAWN" -> T_SSPAWN
                    "SYNCRES" -> T_SYNCRES
                    "YOURES" -> T_YOURES
                    "BITEM" -> T_BITEM
                    "BCONT" -> T_BCONT
                    "SBURST" -> T_SBURST
                    "MCLICK" -> T_MCLICK
                    else -> error("unknown line type $t in $name")
                }
                fields[i - 1] = code.toByte()
                if (fixed >= 0) {
                    val fw = fixedWidthOf(code)
                    fixed = if (fw >= 0) fixed + fw else -1
                }
            }
            list += FormSchema(id, name, fam, fields, fixed)
        }
        forms = list.toTypedArray()
        logTickId = tickId
        logEndId = endId
        itemDefId = iDefId
        partStyleId = pStyleId
        partBurstId = pBurstId
        entUuidId = eUuidId
        soundSeedId = sSeedId
        staticItemFlags = ByteArray(Items.templates.size) { idx ->
            val k = Items.templates[idx]
            ((if (Items.hasDye(k)) 1 else 0) or (if (Items.hasProfile(k)) 2 else 0)).toByte()
        }
    }

    private fun fixedWidthOf(code: Int): Int = when (code) {
        T_U8 -> 1
        T_F32 -> 4
        T_F64 -> 8
        T_UUID -> 16
        else -> -1
    }

    // Per-stream dynamic item.def flags tracker (mirrors Items.defineTemplate without touching global state).
    class ItemTracker {
        private val runSet = HashSet<String>()
        private var runFlags = ByteArray(64)
        private var runSize = 0

        fun define(key: String?) {
            if (key == null || key in Items.templateAt || !runSet.add(key)) return
            if (runSize == runFlags.size) runFlags = runFlags.copyOf(runSize * 2)
            runFlags[runSize++] = ((if (Items.hasDye(key)) 1 else 0) or (if (Items.hasProfile(key)) 2 else 0)).toByte()
        }

        fun flagsForIndex(idx: Int): Int =
            if (idx < staticItemFlags.size) staticItemFlags[idx].toInt() and 0xff
            else if (idx - staticItemFlags.size < runSize) runFlags[idx - staticItemFlags.size].toInt() and 0xff
            else throw EOFException()
    }

    class Cursor(val b: ByteArray, var pos: Int = 0, val end: Int = b.size) {
        fun u8(): Int {
            if (pos >= end) throw EOFException()
            return b[pos++].toInt() and 0xff
        }

        fun skip(n: Int) {
            if (n < 0 || pos + n > end) throw EOFException()
            pos += n
        }

        fun varint(): Int {
            var v = 0
            var shift = 0
            while (true) {
                if (pos >= end) throw EOFException()
                val c = b[pos++].toInt() and 0xff
                v = v or ((c and 0x7f) shl shift)
                if ((c and 0x80) == 0) return v
                shift += 7
                if (shift >= 35) throw EOFException()
            }
        }

        fun skipVarint() {
            var count = 0
            while (true) {
                if (pos >= end) throw EOFException()
                val c = b[pos++].toInt()
                if ((c and 0x80) == 0) return
                if (++count >= 10) throw EOFException()
            }
        }

        fun skipStr() {
            val l = varint()
            if (l > 0) skip(l - 1)
        }

        fun readStr(): String? {
            val l = varint()
            if (l == 0) return null
            val n = l - 1
            if (pos + n > end) throw EOFException()
            val s = String(b, pos, n)
            pos += n
            return s
        }

        fun skipBlob() = skip(varint())

        fun skipItem(tracker: ItemTracker) {
            if (u8() == 0) return
            skipVarint()
            val k = varint()
            val flags = if (k > 0) {
                tracker.flagsForIndex(k - 1)
            } else {
                val key = readStr() ?: throw EOFException()
                (if (Items.hasDye(key)) 1 else 0) or (if (Items.hasProfile(key)) 2 else 0)
            }
            if ((flags and 1) != 0) skip(3)
            if ((flags and 2) != 0 && varint() == 0) skipStr()
        }

        fun skipValue(tracker: ItemTracker) {
            when (u8()) {
                0, 1, 2 -> {}
                3 -> skip(1)
                4, 5 -> skipVarint()
                6 -> skip(4)
                7 -> skip(8)
                8 -> skipStr()
                9 -> { skipStr(); skipStr() }
                10 -> skipItem(tracker)
                11 -> skipBlob()
                12 -> repeat(varint()) { skipVarint() }
                13 -> skip(varint() * 4)
                else -> throw EOFException()
            }
        }

        fun skipBitem() {
            val flags = u8()
            if (flags == 0) return
            skipVarint()
            if ((flags and 1) != 0) skipVarint()
            if ((flags and 2) != 0) skip(3)
            if ((flags and 4) != 0) skipVarint()
            if ((flags and 8) != 0) skipVarint()
        }

        fun skipClickRef() {
            when (u8()) {
                0, 4 -> {}
                1, 2 -> skipVarint()
                3 -> skipBlob()
                else -> throw EOFException()
            }
        }

        fun skipField(code: Int, tracker: ItemTracker) {
            when (code) {
                T_U8 -> skip(1)
                T_UINT, T_INT, T_ULONG -> skipVarint()
                T_F32 -> skip(4)
                T_F64 -> skip(8)
                T_UUID -> skip(16)
                T_TEXT -> skipStr()
                T_BYTES, T_PBURST -> skipBlob()
                T_UINTS -> repeat(varint()) { skipVarint() }
                T_VEC3 -> { val n = u8(); skip(if (n == 0) 24 else n) }
                T_FRAMES -> repeat(varint()) {
                    val h = varint()
                    if ((h and 1) == 1) skip(8) else { skipVarint(); skipVarint() }
                }
                T_FRAMESD -> {
                    val hdr = varint()
                    val nf = hdr ushr 1
                    if ((hdr and 1) == 0) {
                        repeat(nf * 3) { skipVarint() }
                    } else {
                        val abs = BooleanArray(nf) { (varint() and 1) == 1 }
                        for (i in 0 until nf) if (abs[i]) skip(4) else skipVarint()
                        for (i in 0 until nf) if (abs[i]) skip(4) else skipVarint()
                    }
                }
                T_DATAS -> repeat(varint()) { skip(2); skipValue(tracker) }
                T_ATTRS -> repeat(varint()) {
                    if (varint() == 0) skipStr()
                    skip(8)
                    repeat(varint()) { skipStr() }
                }
                T_GEAR -> repeat(varint()) { skip(1); skipItem(tracker) }
                T_PSPAWN -> {
                    val h0 = u8(); val h1 = u8()
                    skipVarint(); skipVarint(); skipVarint(); skipVarint()
                    if ((h0 and 32) != 0) skip(2)
                    if ((h0 and 64) != 0) { skipVarint(); skipVarint(); skipVarint() }
                    if ((h0 and 128) != 0) skipVarint()
                    if ((h1 and 4) != 0) skipVarint()
                    if (((h1 ushr 3) and 3) == 3) { skipVarint(); skipVarint(); skipVarint() }
                }
                T_SYNCRES -> {
                    val b0 = u8(); val b1 = u8(); val b2 = u8()
                    skip((b0 and 15) + (b0 ushr 4) + (b1 and 15) + (b1 ushr 4) + (b2 and 15))
                }
                T_YOURES -> {
                    val b0 = u8(); val b1 = u8()
                    skip((b0 and 15) + (b0 ushr 4) + (b1 and 15))
                }
                T_MSPAWN -> {
                    val h0 = u8(); val h1 = u8()
                    skipVarint()
                    if ((h1 and 1) != 0) skipVarint()
                    skipVarint(); skipVarint(); skipVarint()
                    when ((h0 ushr 1) and 3) { 1 -> skip(1); 2 -> skip(2); 3 -> skip(3) }
                    if ((h0 and 8) != 0) { skipVarint(); skipVarint(); skipVarint() }
                    if ((h0 and 16) != 0) skipVarint()
                    if ((h0 and 32) != 0) skipVarint()
                    if (((h0 ushr 6) and 3) == 3) { skipVarint(); skipVarint(); skipVarint() }
                    if ((h1 and 2) != 0) skipVarint()
                    if ((h1 and 4) != 0) {
                        skipVarint()
                        if ((h1 and 8) != 0) skipVarint()
                    }
                }
                T_MREFRESH -> {
                    skipVarint()
                    val hdr = u8()
                    if ((hdr and 1) != 0) {
                        skipVarint()
                        if ((hdr and 2) != 0) skipVarint()
                    }
                    if ((hdr and 4) != 0) skipVarint()
                    if (((hdr ushr 3) and 7) == 4) skip(1)
                }
                T_MOBMV -> {
                    skipVarint()
                    val hdr = u8()
                    val kind = hdr and 3
                    val hasY = (hdr and 8) != 0
                    val hasP = (hdr and 16) != 0
                    when (kind) {
                        0 -> { if (hasP) skip(2); if (hasY) skip(1) }
                        1 -> { skip(2); if (hasY) skip(1); skip(1); if (hasP) skip(1) }
                        2 -> { skip(1); if (hasY) skip(1) }
                    }
                    if (((hdr ushr 5) and 7) == 4) skip(1)
                }
                T_SSPAWN -> {
                    val h0 = u8(); val h1 = u8()
                    skipVarint()
                    skipVarint(); skipVarint(); skipVarint()
                    when ((h0 ushr 1) and 3) { 1 -> skip(1); 2 -> skip(2); 3 -> skip(3) }
                    if ((h0 and 8) != 0) { skipVarint(); skipVarint(); skipVarint() }
                    if ((h1 and 4) != 0) skipVarint()
                    if ((h0 and 32) != 0) skipVarint()
                    if ((h0 and 64) != 0) {
                        skipVarint()
                        if ((h1 and 1) != 0) skipVarint()
                    }
                    if ((h1 and 2) != 0) skipVarint()
                }
                T_BITEM -> skipBitem()
                T_BCONT -> {
                    if (u8() != 0) skipBitem()
                    repeat(varint()) { skipVarint(); skipBitem() }
                }
                T_SBURST -> {
                    skipBitem()
                    repeat(varint()) { skipVarint(); skipBitem() }
                }
                T_MCLICK -> {
                    skipClickRef()
                    repeat(varint()) { skipVarint(); skipClickRef() }
                }
                else -> throw EOFException()
            }
        }

        fun skipForm(schema: FormSchema, tracker: ItemTracker) {
            if (schema.id == itemDefId) {
                tracker.define(readStr())
                return
            }
            if (schema.fixedBytes >= 0) {
                skip(schema.fixedBytes)
                return
            }
            for (f in schema.fields) skipField(f.toInt(), tracker)
        }
    }

    class Buf(cap: Int = 256) {
        var b = ByteArray(cap)
        var size = 0

        private fun ensure(n: Int) {
            if (size + n <= b.size) return
            var cap = b.size
            while (cap < size + n) cap = cap shl 1
            b = b.copyOf(cap)
        }

        fun u8(v: Int) { ensure(1); b[size++] = v.toByte() }
        fun u32(v: Int) {
            ensure(4)
            b[size++] = (v ushr 24).toByte()
            b[size++] = (v ushr 16).toByte()
            b[size++] = (v ushr 8).toByte()
            b[size++] = v.toByte()
        }
        fun varint(v: Int) {
            var x = v
            while ((x and 0x7f.inv()) != 0) {
                u8((x and 0x7f) or 0x80)
                x = x ushr 7
            }
            u8(x)
        }
        fun zz(v: Int) = varint((v shl 1) xor (v shr 31))
        fun raw(src: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            ensure(len)
            System.arraycopy(src, off, b, size, len)
            size += len
        }
        fun toByteArray(): ByteArray = b.copyOf(size)
    }

    class ScanResult(
        val headerEnd: Int,
        val lineCount: Int,
        val formIds: IntArray,
        val payloadStarts: IntArray,
        val payloadEnds: IntArray,
        val tailStart: Int,
    )

    fun scan(admlog: ByteArray): ScanResult {
        val hdrSize = ADML_HEADER_SIZE
        if (admlog.size < hdrSize || readIntBE(admlog, 0) != ADML_MAGIC) {
            return ScanResult(admlog.size, 0, IntArray(0), IntArray(0), IntArray(0), admlog.size)
        }
        val cap = maxOf(64, admlog.size / 12)
        var fIds = IntArray(cap)
        var pStarts = IntArray(cap)
        var pEnds = IntArray(cap)
        var count = 0
        val c = Cursor(admlog, hdrSize, admlog.size)
        val tracker = ItemTracker()
        var tailStart = admlog.size
        while (c.pos < c.end) {
            val lineStart = c.pos
            try {
                val fid = c.varint()
                if (fid < 0 || fid >= forms.size) {
                    tailStart = lineStart
                    break
                }
                val pStart = c.pos
                if (fid != logEndId) c.skipForm(forms[fid], tracker)
                val pEnd = c.pos
                if (count == fIds.size) {
                    val n = fIds.size shl 1
                    fIds = fIds.copyOf(n)
                    pStarts = pStarts.copyOf(n)
                    pEnds = pEnds.copyOf(n)
                }
                fIds[count] = fid
                pStarts[count] = pStart
                pEnds[count] = pEnd
                count++
                if (fid == logEndId) {
                    tailStart = c.pos
                    break
                }
            } catch (_: EOFException) {
                tailStart = lineStart
                break
            }
        }
        return ScanResult(hdrSize, count, fIds, pStarts, pEnds, tailStart)
    }

    private fun subColCount(code: Int): Int = when (code) {
        T_PSPAWN -> 16
        T_MSPAWN -> 21
        T_SSPAWN -> 17
        T_MREFRESH -> 6
        T_MOBMV -> 8
        T_VEC3 -> 6 // len, scale(3b), x15, y15, z15, other
        T_FRAMES -> 5 // count, h, dx, dy, abs8
        T_FRAMESD -> 6 // hdr, dt, h_abs, dcy, dcx, abs4
        T_SYNCRES -> 4 // b0, b1, b2, payload
        T_YOURES -> 3 // b0, b1, payload
        T_PBURST -> 5 // len, tags, pos, dist, color
        T_UINTS -> 2 // count, values
        else -> 1
    }

    private fun subColTypeTag(code: Int, sub: Int): Int = when (code) {
        T_PSPAWN -> when (sub) {
            0, 1, 6, 7 -> T_U8
            2, 12 -> T_UINT
            else -> T_INT
        }
        T_MSPAWN -> when (sub) {
            0, 1, 7, 8, 9 -> T_U8
            2, 3, 14, 18, 19 -> T_UINT
            20 -> T_ULONG
            else -> T_INT
        }
        T_SSPAWN -> when (sub) {
            0, 1, 6, 7, 8 -> T_U8
            2, 13, 14, 16 -> T_UINT
            15 -> T_ULONG
            else -> T_INT
        }
        T_MREFRESH -> when (sub) {
            0, 2, 4 -> T_UINT
            3 -> T_ULONG
            else -> T_U8
        }
        T_MOBMV -> if (sub == 0) T_UINT else T_U8
        T_VEC3 -> when (sub) {
            0, 1 -> T_U8
            2, 3, 4 -> T_INT
            else -> T_VEC3
        }
        T_FRAMES -> when (sub) {
            0, 1 -> T_UINT
            2, 3 -> T_INT
            else -> T_F32
        }
        T_FRAMESD -> when (sub) {
            0, 1, 2 -> T_UINT
            3, 4 -> T_INT
            else -> T_F32
        }
        T_SYNCRES -> if (sub < 3) T_U8 else T_SYNCRES
        T_YOURES -> if (sub < 2) T_U8 else T_SYNCRES
        T_PBURST -> when (sub) {
            0 -> T_UINT
            1 -> T_U8
            2 -> T_PBURST
            3 -> T_F32
            else -> T_BYTES
        }
        T_UINTS -> T_UINT
        else -> code
    }

    private fun isKeyPrefixedComposite(code: Int): Boolean = code == T_MOBMV

    private fun splitFieldAfterKey(code: Int, c: Cursor, cols: Array<Buf>, base: Int) {
        fun cpVar(k: Int) { val s = c.pos; c.skipVarint(); cols[k].raw(c.b, s, c.pos - s) }
        when (code) {
            T_MOBMV -> {
                val hdr = c.u8(); cols[base + 1].u8(hdr)
                val kind = hdr and 3
                val hasY = (hdr and 8) != 0
                val hasP = (hdr and 16) != 0
                when (kind) {
                    0 -> {
                        if (hasP) { cols[base + 2].u8(c.u8()); cols[base + 3].u8(c.u8()) }
                        if (hasY) cols[base + 4].u8(c.u8())
                    }
                    1 -> {
                        cols[base + 2].u8(c.u8()); cols[base + 3].u8(c.u8())
                        if (hasY) cols[base + 4].u8(c.u8())
                        cols[base + 5].u8(c.u8())
                        if (hasP) cols[base + 6].u8(c.u8())
                    }
                    2 -> {
                        cols[base + 5].u8(c.u8())
                        if (hasY) cols[base + 6].u8(c.u8())
                    }
                }
                if (((hdr ushr 5) and 7) == 4) cols[base + 7].u8(c.u8())
            }
            T_MREFRESH -> {
                val hdr = c.u8(); cols[base + 1].u8(hdr)
                if ((hdr and 1) != 0) {
                    cpVar(base + 2)
                    if ((hdr and 2) != 0) cpVar(base + 3)
                }
                if ((hdr and 4) != 0) cpVar(base + 4)
                if (((hdr ushr 3) and 7) == 4) cols[base + 5].u8(c.u8())
            }
        }
    }

    private fun unsplitFieldAfterKey(code: Int, cur: Array<Cursor>, base: Int, out: Buf) {
        fun cpVar(k: Int) { val r = cur[k]; val s = r.pos; r.skipVarint(); out.raw(r.b, s, r.pos - s) }
        when (code) {
            T_MOBMV -> {
                val hdr = cur[base + 1].u8(); out.u8(hdr)
                val kind = hdr and 3
                val hasY = (hdr and 8) != 0
                val hasP = (hdr and 16) != 0
                when (kind) {
                    0 -> {
                        if (hasP) { out.u8(cur[base + 2].u8()); out.u8(cur[base + 3].u8()) }
                        if (hasY) out.u8(cur[base + 4].u8())
                    }
                    1 -> {
                        out.u8(cur[base + 2].u8()); out.u8(cur[base + 3].u8())
                        if (hasY) out.u8(cur[base + 4].u8())
                        out.u8(cur[base + 5].u8())
                        if (hasP) out.u8(cur[base + 6].u8())
                    }
                    2 -> {
                        out.u8(cur[base + 5].u8())
                        if (hasY) out.u8(cur[base + 6].u8())
                    }
                }
                if (((hdr ushr 5) and 7) == 4) out.u8(cur[base + 7].u8())
            }
            T_MREFRESH -> {
                val hdr = cur[base + 1].u8(); out.u8(hdr)
                if ((hdr and 1) != 0) {
                    cpVar(base + 2)
                    if ((hdr and 2) != 0) cpVar(base + 3)
                }
                if ((hdr and 4) != 0) cpVar(base + 4)
                if (((hdr ushr 3) and 7) == 4) out.u8(cur[base + 5].u8())
            }
        }
    }

    private fun splitField(code: Int, c: Cursor, tracker: ItemTracker, cols: Array<Buf>, base: Int, styleFlags: Int = 0) {
        fun cpVar(k: Int) { val s = c.pos; c.skipVarint(); cols[k].raw(c.b, s, c.pos - s) }
        fun cpRaw(k: Int, len: Int) { if (len > 0) { cols[k].raw(c.b, c.pos, len); c.skip(len) } }
        when (code) {
            T_PSPAWN -> {
                val h0 = c.u8(); val h1 = c.u8()
                cols[base].u8(h0); cols[base + 1].u8(h1)
                cpVar(base + 2); cpVar(base + 3); cpVar(base + 4); cpVar(base + 5)
                if ((h0 and 32) != 0) { cols[base + 6].u8(c.u8()); cols[base + 7].u8(c.u8()) }
                if ((h0 and 64) != 0) { cpVar(base + 8); cpVar(base + 9); cpVar(base + 10) }
                if ((h0 and 128) != 0) cpVar(base + 11)
                if ((h1 and 4) != 0) cpVar(base + 12)
                if (((h1 ushr 3) and 3) == 3) { cpVar(base + 13); cpVar(base + 14); cpVar(base + 15) }
            }
            T_MSPAWN -> {
                val h0 = c.u8(); val h1 = c.u8()
                cols[base].u8(h0); cols[base + 1].u8(h1)
                cpVar(base + 2)
                if ((h1 and 1) != 0) cpVar(base + 3)
                cpVar(base + 4); cpVar(base + 5); cpVar(base + 6)
                when ((h0 ushr 1) and 3) {
                    1 -> cols[base + 7].u8(c.u8())
                    2 -> { cols[base + 7].u8(c.u8()); cols[base + 8].u8(c.u8()) }
                    3 -> { cols[base + 7].u8(c.u8()); cols[base + 8].u8(c.u8()); cols[base + 9].u8(c.u8()) }
                }
                if ((h0 and 8) != 0) { cpVar(base + 10); cpVar(base + 11); cpVar(base + 12) }
                if ((h0 and 16) != 0) cpVar(base + 13)
                if ((h0 and 32) != 0) cpVar(base + 14)
                if (((h0 ushr 6) and 3) == 3) { cpVar(base + 15); cpVar(base + 16); cpVar(base + 17) }
                if ((h1 and 2) != 0) cpVar(base + 18)
                if ((h1 and 4) != 0) {
                    cpVar(base + 19)
                    if ((h1 and 8) != 0) cpVar(base + 20)
                }
            }
            T_SSPAWN -> {
                val h0 = c.u8(); val h1 = c.u8()
                cols[base].u8(h0); cols[base + 1].u8(h1)
                cpVar(base + 2)
                cpVar(base + 3); cpVar(base + 4); cpVar(base + 5)
                when ((h0 ushr 1) and 3) {
                    1 -> cols[base + 6].u8(c.u8())
                    2 -> { cols[base + 6].u8(c.u8()); cols[base + 7].u8(c.u8()) }
                    3 -> { cols[base + 6].u8(c.u8()); cols[base + 7].u8(c.u8()); cols[base + 8].u8(c.u8()) }
                }
                if ((h0 and 8) != 0) { cpVar(base + 9); cpVar(base + 10); cpVar(base + 11) }
                if ((h1 and 4) != 0) cpVar(base + 12)
                if ((h0 and 32) != 0) cpVar(base + 13)
                if ((h0 and 64) != 0) {
                    cpVar(base + 14)
                    if ((h1 and 1) != 0) cpVar(base + 15)
                }
                if ((h1 and 2) != 0) cpVar(base + 16)
            }
            T_MOBMV, T_MREFRESH -> {
                cpVar(base)
                splitFieldAfterKey(code, c, cols, base)
            }
            T_VEC3 -> {
                val n = c.u8(); cols[base].u8(n)
                if (n == 6) {
                    val b0 = c.u8().toLong(); val b1 = c.u8().toLong()
                    val b2 = c.u8().toLong(); val b3 = c.u8().toLong()
                    val b4 = c.u8().toLong(); val b5 = c.u8().toLong()
                    val u32 = (b2 shl 24) or (b3 shl 16) or (b4 shl 8) or b5
                    val pk = (u32 shl 16) or (b1 shl 8) or b0
                    cols[base + 1].u8((pk and 7L).toInt())
                    cols[base + 2].zz(((pk ushr 3) and 0x7fffL).toInt() - 16383)
                    cols[base + 3].zz(((pk ushr 18) and 0x7fffL).toInt() - 16383)
                    cols[base + 4].zz(((pk ushr 33) and 0x7fffL).toInt() - 16383)
                } else {
                    val plen = if (n == 0) 24 else n
                    cols[base + 5].raw(c.b, c.pos, plen)
                    c.skip(plen)
                }
            }
            T_FRAMES -> {
                val s = c.pos; val n = c.varint(); cols[base].raw(c.b, s, c.pos - s)
                repeat(n) {
                    val hs = c.pos; val h = c.varint(); cols[base + 1].raw(c.b, hs, c.pos - hs)
                    if ((h and 1) == 1) { cols[base + 4].raw(c.b, c.pos, 8); c.skip(8) }
                    else { cpVar(base + 2); cpVar(base + 3) }
                }
            }
            T_FRAMESD -> {
                val hs = c.pos; val hdr = c.varint(); cols[base].raw(c.b, hs, c.pos - hs)
                val nf = hdr ushr 1
                if ((hdr and 1) == 0) {
                    val s1 = c.pos; repeat(nf) { c.skipVarint() }; cols[base + 1].raw(c.b, s1, c.pos - s1)
                    val s3 = c.pos; repeat(nf) { c.skipVarint() }; cols[base + 3].raw(c.b, s3, c.pos - s3)
                    val s4 = c.pos; repeat(nf) { c.skipVarint() }; cols[base + 4].raw(c.b, s4, c.pos - s4)
                } else {
                    val abs = BooleanArray(nf)
                    val s2 = c.pos
                    for (i in 0 until nf) abs[i] = (c.varint() and 1) == 1
                    cols[base + 2].raw(c.b, s2, c.pos - s2)
                    for (i in 0 until nf) {
                        if (abs[i]) { cols[base + 5].raw(c.b, c.pos, 4); c.skip(4) } else cpVar(base + 3)
                    }
                    for (i in 0 until nf) {
                        if (abs[i]) { cols[base + 5].raw(c.b, c.pos, 4); c.skip(4) } else cpVar(base + 4)
                    }
                }
            }
            T_SYNCRES -> {
                val b0 = c.u8(); val b1 = c.u8(); val b2 = c.u8()
                cols[base].u8(b0); cols[base + 1].u8(b1); cols[base + 2].u8(b2)
                cpRaw(base + 3, (b0 and 15) + (b0 ushr 4) + (b1 and 15) + (b1 ushr 4) + (b2 and 15))
            }
            T_YOURES -> {
                val b0 = c.u8(); val b1 = c.u8()
                cols[base].u8(b0); cols[base + 1].u8(b1)
                cpRaw(base + 2, (b0 and 15) + (b0 ushr 4) + (b1 and 15))
            }
            T_PBURST -> {
                val ls = c.pos; val blen = c.varint(); cols[base].raw(c.b, ls, c.pos - ls)
                val endPos = c.pos + blen
                val inlineDist = (styleFlags and 2) != 0
                val inlineColor = (styleFlags and 4) != 0
                while (c.pos < endPos) {
                    val tag = c.u8(); cols[base + 1].u8(tag)
                    when {
                        tag == 0 -> cols[base + 1].u8(c.u8())
                        tag in 2..125 -> {
                            val v = tag - 1
                            cpRaw(base + 2, (v % 5) + ((v / 5) % 5) + (v / 25))
                        }
                        tag == 126 -> {
                            val v = c.u8(); cols[base + 1].u8(v)
                            cpRaw(base + 2, (v % 5) + ((v / 5) % 5) + (v / 25))
                        }
                    }
                    if (inlineDist) cpRaw(base + 3, 12)
                    if (inlineColor) cpRaw(base + 4, 4)
                }
            }
            T_UINTS -> {
                val s = c.pos; val n = c.varint(); cols[base].raw(c.b, s, c.pos - s)
                val vs = c.pos; repeat(n) { c.skipVarint() }; cols[base + 1].raw(c.b, vs, c.pos - vs)
            }
            else -> {
                val s = c.pos
                c.skipField(code, tracker)
                cols[base].raw(c.b, s, c.pos - s)
            }
        }
    }

    private fun unsplitField(code: Int, cur: Array<Cursor>, base: Int, tracker: ItemTracker, out: Buf, styleFlags: Int = 0) {
        fun cpVar(k: Int) { val r = cur[k]; val s = r.pos; r.skipVarint(); out.raw(r.b, s, r.pos - s) }
        fun cpRaw(k: Int, len: Int) { if (len > 0) { val r = cur[k]; out.raw(r.b, r.pos, len); r.skip(len) } }
        fun readZz(k: Int): Int = cur[k].varint().let { (it ushr 1) xor -(it and 1) }
        when (code) {
            T_PSPAWN -> {
                val h0 = cur[base].u8(); val h1 = cur[base + 1].u8()
                out.u8(h0); out.u8(h1)
                cpVar(base + 2); cpVar(base + 3); cpVar(base + 4); cpVar(base + 5)
                if ((h0 and 32) != 0) { out.u8(cur[base + 6].u8()); out.u8(cur[base + 7].u8()) }
                if ((h0 and 64) != 0) { cpVar(base + 8); cpVar(base + 9); cpVar(base + 10) }
                if ((h0 and 128) != 0) cpVar(base + 11)
                if ((h1 and 4) != 0) cpVar(base + 12)
                if (((h1 ushr 3) and 3) == 3) { cpVar(base + 13); cpVar(base + 14); cpVar(base + 15) }
            }
            T_MSPAWN -> {
                val h0 = cur[base].u8(); val h1 = cur[base + 1].u8()
                out.u8(h0); out.u8(h1)
                cpVar(base + 2)
                if ((h1 and 1) != 0) cpVar(base + 3)
                cpVar(base + 4); cpVar(base + 5); cpVar(base + 6)
                when ((h0 ushr 1) and 3) {
                    1 -> out.u8(cur[base + 7].u8())
                    2 -> { out.u8(cur[base + 7].u8()); out.u8(cur[base + 8].u8()) }
                    3 -> { out.u8(cur[base + 7].u8()); out.u8(cur[base + 8].u8()); out.u8(cur[base + 9].u8()) }
                }
                if ((h0 and 8) != 0) { cpVar(base + 10); cpVar(base + 11); cpVar(base + 12) }
                if ((h0 and 16) != 0) cpVar(base + 13)
                if ((h0 and 32) != 0) cpVar(base + 14)
                if (((h0 ushr 6) and 3) == 3) { cpVar(base + 15); cpVar(base + 16); cpVar(base + 17) }
                if ((h1 and 2) != 0) cpVar(base + 18)
                if ((h1 and 4) != 0) {
                    cpVar(base + 19)
                    if ((h1 and 8) != 0) cpVar(base + 20)
                }
            }
            T_SSPAWN -> {
                val h0 = cur[base].u8(); val h1 = cur[base + 1].u8()
                out.u8(h0); out.u8(h1)
                cpVar(base + 2)
                cpVar(base + 3); cpVar(base + 4); cpVar(base + 5)
                when ((h0 ushr 1) and 3) {
                    1 -> out.u8(cur[base + 6].u8())
                    2 -> { out.u8(cur[base + 6].u8()); out.u8(cur[base + 7].u8()) }
                    3 -> { out.u8(cur[base + 6].u8()); out.u8(cur[base + 7].u8()); out.u8(cur[base + 8].u8()) }
                }
                if ((h0 and 8) != 0) { cpVar(base + 9); cpVar(base + 10); cpVar(base + 11) }
                if ((h1 and 4) != 0) cpVar(base + 12)
                if ((h0 and 32) != 0) cpVar(base + 13)
                if ((h0 and 64) != 0) {
                    cpVar(base + 14)
                    if ((h1 and 1) != 0) cpVar(base + 15)
                }
                if ((h1 and 2) != 0) cpVar(base + 16)
            }
            T_MOBMV, T_MREFRESH -> {
                cpVar(base)
                unsplitFieldAfterKey(code, cur, base, out)
            }
            T_VEC3 -> {
                val n = cur[base].u8(); out.u8(n)
                if (n == 6) {
                    val sc = cur[base + 1].u8().toLong()
                    val x = (readZz(base + 2) + 16383).toLong() and 0x7fffL
                    val y = (readZz(base + 3) + 16383).toLong() and 0x7fffL
                    val z = (readZz(base + 4) + 16383).toLong() and 0x7fffL
                    val pk = (sc and 7L) or (x shl 3) or (y shl 18) or (z shl 33)
                    out.u8((pk and 0xffL).toInt())
                    out.u8(((pk ushr 8) and 0xffL).toInt())
                    out.u8(((pk ushr 40) and 0xffL).toInt())
                    out.u8(((pk ushr 32) and 0xffL).toInt())
                    out.u8(((pk ushr 24) and 0xffL).toInt())
                    out.u8(((pk ushr 16) and 0xffL).toInt())
                } else {
                    val plen = if (n == 0) 24 else n
                    val r = cur[base + 5]; out.raw(r.b, r.pos, plen); r.skip(plen)
                }
            }
            T_FRAMES -> {
                val r0 = cur[base]; val s = r0.pos; val n = r0.varint(); out.raw(r0.b, s, r0.pos - s)
                repeat(n) {
                    val r1 = cur[base + 1]; val hs = r1.pos; val h = r1.varint(); out.raw(r1.b, hs, r1.pos - hs)
                    if ((h and 1) == 1) { val r4 = cur[base + 4]; out.raw(r4.b, r4.pos, 8); r4.skip(8) }
                    else { cpVar(base + 2); cpVar(base + 3) }
                }
            }
            T_FRAMESD -> {
                val r0 = cur[base]; val hs = r0.pos; val hdr = r0.varint(); out.raw(r0.b, hs, r0.pos - hs)
                val nf = hdr ushr 1
                if ((hdr and 1) == 0) {
                    val r1 = cur[base + 1]; val s1 = r1.pos; repeat(nf) { r1.skipVarint() }; out.raw(r1.b, s1, r1.pos - s1)
                    val r3 = cur[base + 3]; val s3 = r3.pos; repeat(nf) { r3.skipVarint() }; out.raw(r3.b, s3, r3.pos - s3)
                    val r4 = cur[base + 4]; val s4 = r4.pos; repeat(nf) { r4.skipVarint() }; out.raw(r4.b, s4, r4.pos - s4)
                } else {
                    val r2 = cur[base + 2]; val s2 = r2.pos
                    val abs = BooleanArray(nf) { (r2.varint() and 1) == 1 }
                    out.raw(r2.b, s2, r2.pos - s2)
                    val r5 = cur[base + 5]
                    for (i in 0 until nf) {
                        if (abs[i]) { out.raw(r5.b, r5.pos, 4); r5.skip(4) } else cpVar(base + 3)
                    }
                    for (i in 0 until nf) {
                        if (abs[i]) { out.raw(r5.b, r5.pos, 4); r5.skip(4) } else cpVar(base + 4)
                    }
                }
            }
            T_SYNCRES -> {
                val b0 = cur[base].u8(); val b1 = cur[base + 1].u8(); val b2 = cur[base + 2].u8()
                out.u8(b0); out.u8(b1); out.u8(b2)
                cpRaw(base + 3, (b0 and 15) + (b0 ushr 4) + (b1 and 15) + (b1 ushr 4) + (b2 and 15))
            }
            T_YOURES -> {
                val b0 = cur[base].u8(); val b1 = cur[base + 1].u8()
                out.u8(b0); out.u8(b1)
                cpRaw(base + 2, (b0 and 15) + (b0 ushr 4) + (b1 and 15))
            }
            T_PBURST -> {
                val r0 = cur[base]; val ls = r0.pos; val blen = r0.varint(); out.raw(r0.b, ls, r0.pos - ls)
                val targetEnd = out.size + blen
                val inlineDist = (styleFlags and 2) != 0
                val inlineColor = (styleFlags and 4) != 0
                val r1 = cur[base + 1]
                while (out.size < targetEnd) {
                    val tag = r1.u8(); out.u8(tag)
                    when {
                        tag == 0 -> out.u8(r1.u8())
                        tag in 2..125 -> {
                            val v = tag - 1
                            cpRaw(base + 2, (v % 5) + ((v / 5) % 5) + (v / 25))
                        }
                        tag == 126 -> {
                            val v = r1.u8(); out.u8(v)
                            cpRaw(base + 2, (v % 5) + ((v / 5) % 5) + (v / 25))
                        }
                    }
                    if (inlineDist) cpRaw(base + 3, 12)
                    if (inlineColor) cpRaw(base + 4, 4)
                }
            }
            T_UINTS -> {
                val r0 = cur[base]; val s = r0.pos; val n = r0.varint(); out.raw(r0.b, s, r0.pos - s)
                val r1 = cur[base + 1]; val vs = r1.pos; repeat(n) { r1.skipVarint() }; out.raw(r1.b, vs, r1.pos - vs)
            }
            else -> {
                val r = cur[base]; val s = r.pos; r.skipField(code, tracker); out.raw(r.b, s, r.pos - s)
            }
        }
    }

    private fun readIntBE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xff) shl 24) or
            ((b[off + 1].toInt() and 0xff) shl 16) or
            ((b[off + 2].toInt() and 0xff) shl 8) or
            (b[off + 3].toInt() and 0xff)

    private fun writeIntBE(b: ByteArray, off: Int, v: Int) {
        b[off] = (v ushr 24).toByte()
        b[off + 1] = (v ushr 16).toByte()
        b[off + 2] = (v ushr 8).toByte()
        b[off + 3] = v.toByte()
    }

    private fun readLongBE(b: ByteArray, off: Int): Long =
        (readIntBE(b, off).toLong() shl 32) or (readIntBE(b, off + 4).toLong() and 0xffffffffL)

    private fun writeLongBE(b: ByteArray, off: Int, v: Long) {
        writeIntBE(b, off, (v ushr 32).toInt())
        writeIntBE(b, off + 4, v.toInt())
    }

    private fun f64ToOrd(bits: Long): Long = if (bits < 0L) bits xor 0x7fffffffffffffffL else bits
    private fun ordToF64(ord: Long): Long = if (ord < 0L) ord xor 0x7fffffffffffffffL else ord
    private fun f32ToOrd(bits: Int): Int = if (bits < 0) bits xor 0x7fffffff else bits
    private fun ordToF32(ord: Int): Int = if (ord < 0) ord xor 0x7fffffff else ord

    private fun transpose(src: ByteArray, w: Int, count: Int): ByteArray {
        val tr = ByteArray(w * count)
        for (row in 0 until count) {
            val base = row * w
            for (col in 0 until w) tr[col * count + row] = src[base + col]
        }
        return tr
    }

    private fun untranspose(src: ByteArray, off: Int, w: Int, count: Int): ByteArray {
        val out = ByteArray(w * count)
        for (col in 0 until w) {
            val colBase = off + col * count
            for (row in 0 until count) out[row * w + col] = src[colBase + row]
        }
        return out
    }

    private fun byteEntropy(data: ByteArray, len: Int = data.size, hist: IntArray = IntArray(256)): Double {
        if (len == 0) return 0.0
        hist.fill(0)
        for (i in 0 until len) hist[data[i].toInt() and 0xff]++
        val n = len.toDouble()
        var h = 0.0
        val invLn2 = 1.0 / ln(2.0)
        for (c in hist) if (c > 0) { val p = c / n; h -= p * ln(p) * invLn2 }
        return h
    }

    private fun planesEntropy(tr: ByteArray, w: Int, count: Int, hist: IntArray): Double {
        var sum = 0.0
        val invLn2 = 1.0 / ln(2.0)
        val n = count.toDouble()
        for (col in 0 until w) {
            hist.fill(0)
            val base = col * count
            for (i in 0 until count) hist[tr[base + i].toInt() and 0xff]++
            for (c in hist) if (c > 0) { val p = c / n; sum -= p * ln(p) * invLn2 }
        }
        return sum / w
    }

    // Stable O(N) permutation grouping row indices by first-seen order of keys[i].
    private fun stableGroupPerm(keys: IntArray): IntArray {
        val n = keys.size
        val uniq = HashMap<Int, Int>(minOf(n, 4096))
        val bIds = IntArray(n)
        var nextB = 0
        for (i in 0 until n) {
            val k = keys[i]
            val b = uniq[k] ?: (nextB++).also { uniq[k] = it }
            bIds[i] = b
        }
        val cnt = IntArray(nextB)
        for (b in bIds) cnt[b]++
        var sum = 0
        for (i in 0 until nextB) { val c = cnt[i]; cnt[i] = sum; sum += c }
        val perm = IntArray(n)
        for (i in 0 until n) perm[cnt[bIds[i]]++] = i
        return perm
    }

    private fun canGroupForm(schema: FormSchema): Boolean {
        if (schema.fields.isEmpty()) return false
        val f0 = schema.fields[0].toInt()
        return (schema.fields.size >= 2 && (f0 == T_UINT || f0 == T_U8)) || isKeyPrefixedComposite(f0)
    }

    private fun encodeCol(buf: Buf, fcode: Int, count: Int, isKeyCol: Boolean, hist: IntArray): Pair<Int, ByteArray> {
        val len = buf.size
        val data = buf.b
        if (count < 16 || len == 0 || isKeyCol) return CODEC_RAW to buf.toByteArray()
        if (fcode == T_U8 && len >= 16) {
            hist.fill(0)
            var uniq = 0
            for (i in 0 until len) if (hist[data[i].toInt() and 0xff]++ == 0) uniq++
            if (uniq > 16) {
                val delta = ByteArray(len)
                var prev = 0
                for (i in 0 until len) {
                    val cur = data[i].toInt() and 0xff
                    delta[i] = (cur - prev).toByte()
                    prev = cur
                }
                if (byteEntropy(delta, len, hist) + 0.15 < byteEntropy(data, len, hist)) return CODEC_U8_DELTA to delta
            }
            return CODEC_RAW to buf.toByteArray()
        }
        if (fcode == T_INT) {
            val c = Cursor(data, 0, len)
            val out1 = Buf(len)
            val out2 = Buf(len)
            var prev = 0; var prevD = 0; var nRead = 0
            try {
                while (c.pos < c.end) {
                    val raw = c.varint()
                    val v = (raw ushr 1) xor -(raw and 1)
                    val d1 = v - prev
                    val d2 = d1 - prevD
                    prev = v; prevD = d1
                    out1.zz(d1)
                    out2.zz(d2)
                    nRead++
                }
            } catch (_: EOFException) {
                nRead = 0
            }
            if (nRead >= 16) {
                val rawBits = len * byteEntropy(data, len, hist)
                val b1 = out1.size * byteEntropy(out1.b, out1.size, hist)
                val b2 = out2.size * byteEntropy(out2.b, out2.size, hist)
                if (b2 < b1 && b2 + len * 0.25 < rawBits) return CODEC_INT_DELTA2 to out2.toByteArray()
                if (b1 + len * 0.25 < rawBits) return CODEC_INT_DELTA1 to out1.toByteArray()
            }
            return CODEC_RAW to buf.toByteArray()
        }
        if (fcode == T_F64 && len == count * 8) {
            val uniq = HashSet<Long>(minOf(count, 4096))
            for (i in 0 until count) uniq.add(readLongBE(data, i * 8))
            if (uniq.size.toDouble() / count > 0.55) {
                val tr = transpose(data, 8, count)
                val d1Raw = ByteArray(len)
                val d2Raw = ByteArray(len)
                var prev = 0L; var prevD = 0L
                for (i in 0 until count) {
                    val ord = f64ToOrd(readLongBE(data, i * 8))
                    val d1 = ord - prev; val d2 = d1 - prevD
                    writeLongBE(d1Raw, i * 8, d1); writeLongBE(d2Raw, i * 8, d2)
                    prev = ord; prevD = d1
                }
                val d1Tr = transpose(d1Raw, 8, count)
                val d2Tr = transpose(d2Raw, 8, count)
                val eTr = planesEntropy(tr, 8, count, hist)
                val e1 = planesEntropy(d1Tr, 8, count, hist)
                val e2 = planesEntropy(d2Tr, 8, count, hist)
                return when {
                    e2 < e1 && e2 < eTr -> CODEC_ORD_DELTA2_TR to d2Tr
                    e1 < eTr -> CODEC_ORD_DELTA1_TR to d1Tr
                    else -> CODEC_TRANSPOSE to tr
                }
            }
            return CODEC_RAW to buf.toByteArray()
        }
        if (fcode == T_F32 && len == count * 4) {
            val uniq = HashSet<Int>(minOf(count, 4096))
            for (i in 0 until count) uniq.add(readIntBE(data, i * 4))
            if (uniq.size.toDouble() / count > 0.55) {
                val tr = transpose(data, 4, count)
                val d1Raw = ByteArray(len)
                val d2Raw = ByteArray(len)
                var prev = 0; var prevD = 0
                for (i in 0 until count) {
                    val ord = f32ToOrd(readIntBE(data, i * 4))
                    val d1 = ord - prev; val d2 = d1 - prevD
                    writeIntBE(d1Raw, i * 4, d1); writeIntBE(d2Raw, i * 4, d2)
                    prev = ord; prevD = d1
                }
                val d1Tr = transpose(d1Raw, 4, count)
                val d2Tr = transpose(d2Raw, 4, count)
                val eTr = planesEntropy(tr, 4, count, hist)
                val e1 = planesEntropy(d1Tr, 4, count, hist)
                val e2 = planesEntropy(d2Tr, 4, count, hist)
                return when {
                    e2 < e1 && e2 < eTr -> CODEC_ORD_DELTA2_TR to d2Tr
                    e1 < eTr -> CODEC_ORD_DELTA1_TR to d1Tr
                    else -> CODEC_TRANSPOSE to tr
                }
            }
            return CODEC_RAW to buf.toByteArray()
        }
        return CODEC_RAW to buf.toByteArray()
    }

    private fun decodeCol(src: ByteArray, off: Int, len: Int, fcode: Int, count: Int, codec: Int): Cursor = when (codec) {
        CODEC_RAW -> Cursor(src, off, off + len)
        CODEC_U8_DELTA -> {
            val out = ByteArray(len)
            var prev = 0
            for (i in 0 until len) {
                prev = (prev + (src[off + i].toInt() and 0xff)) and 0xff
                out[i] = prev.toByte()
            }
            Cursor(out, 0, len)
        }
        CODEC_INT_DELTA1, CODEC_INT_DELTA2 -> {
            val c = Cursor(src, off, off + len)
            val out = Buf(len)
            var prev = 0; var prevD = 0
            while (c.pos < c.end) {
                val raw = c.varint()
                val v = (raw ushr 1) xor -(raw and 1)
                val d1 = if (codec == CODEC_INT_DELTA2) prevD + v else v
                prev += d1; prevD = d1
                out.zz(prev)
            }
            Cursor(out.b, 0, out.size)
        }
        CODEC_TRANSPOSE -> {
            val out = untranspose(src, off, if (fcode == T_F64) 8 else 4, count)
            Cursor(out, 0, out.size)
        }
        CODEC_ORD_DELTA1_TR, CODEC_ORD_DELTA2_TR -> {
            if (fcode == T_F64) {
                val raw = untranspose(src, off, 8, count)
                var prev = 0L; var prevD = 0L
                for (i in 0 until count) {
                    val v = readLongBE(raw, i * 8)
                    val d1 = if (codec == CODEC_ORD_DELTA2_TR) prevD + v else v
                    val ord = prev + d1
                    writeLongBE(raw, i * 8, ordToF64(ord))
                    prev = ord; prevD = d1
                }
                Cursor(raw, 0, raw.size)
            } else {
                val raw = untranspose(src, off, 4, count)
                var prev = 0; var prevD = 0
                for (i in 0 until count) {
                    val v = readIntBE(raw, i * 4)
                    val d1 = if (codec == CODEC_ORD_DELTA2_TR) prevD + v else v
                    val ord = prev + d1
                    writeIntBE(raw, i * 4, ordToF32(ord))
                    prev = ord; prevD = d1
                }
                Cursor(raw, 0, raw.size)
            }
        }
        else -> error("unknown ADMP codec $codec")
    }

    private class ColEntry(val formLocal: Int, val colIdx: Int, val typeTag: Int, val codec: Int, val data: ByteArray)

    fun pack(admlog: ByteArray): ByteArray {
        val s = scan(admlog)
        val activeMap = IntArray(forms.size) { -1 }
        val activeList = ArrayList<Int>()
        for (i in 0 until s.lineCount) {
            val fid = s.formIds[i]
            if (activeMap[fid] < 0) {
                activeMap[fid] = 0
                activeList += fid
            }
        }
        activeList.sort()
        val activeCount = activeList.size
        val activeIds = IntArray(activeCount) { activeList[it] }
        for (k in 0 until activeCount) activeMap[activeIds[k]] = k

        val counts = IntArray(activeCount)
        for (i in 0 until s.lineCount) counts[activeMap[s.formIds[i]]]++
        val rowStarts = Array(activeCount) { IntArray(counts[it]) }
        val fillIdx = IntArray(activeCount)
        val order = Buf(maxOf(16, s.lineCount))
        val byteIdx = activeCount <= 256
        for (i in 0 until s.lineCount) {
            val local = activeMap[s.formIds[i]]
            if (byteIdx) order.u8(local) else order.varint(local)
            rowStarts[local][fillIdx[local]++] = s.payloadStarts[i]
        }

        val tracker = ItemTracker()
        val itemDefLocal = if (itemDefId >= 0) activeMap[itemDefId] else -1
        if (itemDefLocal >= 0) {
            val c = Cursor(admlog, 0, admlog.size)
            for (r in 0 until counts[itemDefLocal]) {
                c.pos = rowStarts[itemDefLocal][r]
                tracker.define(c.readStr())
            }
        }
        val partStyleLocal = if (partStyleId >= 0) activeMap[partStyleId] else -1
        val partStyleFlags = if (partStyleLocal >= 0) {
            val sc = counts[partStyleLocal]
            val flags = ByteArray(sc)
            val c0 = Cursor(admlog, 0, admlog.size)
            for (r in 0 until sc) {
                c0.pos = rowStarts[partStyleLocal][r]
                c0.skipVarint()
                c0.skipBlob()
                flags[r] = c0.u8().toByte()
            }
            flags
        } else ByteArray(0)

        val fieldOffsets = Array(activeCount) { k ->
            val f = forms[activeIds[k]].fields
            val offs = IntArray(f.size + 1)
            for (i in f.indices) offs[i + 1] = offs[i] + subColCount(f[i].toInt())
            offs
        }
        val groupedFlags = BooleanArray(activeCount)
        val entries = ArrayList<ColEntry>()
        val hist = IntArray(256)
        val c = Cursor(admlog, 0, admlog.size)

        for (k in 0 until activeCount) {
            val fid = activeIds[k]
            if (fid == logEndId) continue
            val schema = forms[fid]
            val n = counts[k]
            val offs = fieldOffsets[k]
            val fCols = Array(offs.last()) { Buf(maxOf(64, n)) }
            val rStarts = rowStarts[k]

            var perm: IntArray? = null
            var groupKeys: IntArray? = null
            val restStarts = if (canGroupForm(schema) && n >= 8) {
                val keys = IntArray(n)
                val rest = IntArray(n)
                val f0 = schema.fields[0].toInt()
                val uniq = HashSet<Int>(minOf(n, 4096))
                for (r in 0 until n) {
                    c.pos = rStarts[r]
                    val s0 = c.pos
                    val kv = if (f0 == T_U8) c.u8() else c.varint()
                    keys[r] = kv
                    uniq.add(kv)
                    fCols[0].raw(admlog, s0, c.pos - s0)
                    rest[r] = c.pos
                }
                groupKeys = keys
                if (uniq.size < n) {
                    groupedFlags[k] = true
                    perm = stableGroupPerm(keys)
                }
                rest
            } else null

            val f0 = if (schema.fields.isNotEmpty()) schema.fields[0].toInt() else -1
            val keyComposite = isKeyPrefixedComposite(f0)
            val isPartBurst = fid == partBurstId
            if (perm != null && restStarts != null) {
                for (p in 0 until n) {
                    val rowIdx = perm[p]
                    c.pos = restStarts[rowIdx]
                    val sf = if (isPartBurst) {
                        val sid = groupKeys!![rowIdx]
                        if (sid in partStyleFlags.indices) partStyleFlags[sid].toInt() and 0xff else 0
                    } else 0
                    if (keyComposite) splitFieldAfterKey(f0, c, fCols, 0)
                    for (fi in 1 until schema.fields.size) {
                        splitField(schema.fields[fi].toInt(), c, tracker, fCols, offs[fi], sf)
                    }
                }
            } else {
                for (r in 0 until n) {
                    if (restStarts != null) {
                        c.pos = restStarts[r]
                        val sf = if (isPartBurst) {
                            val sid = groupKeys!![r]
                            if (sid in partStyleFlags.indices) partStyleFlags[sid].toInt() and 0xff else 0
                        } else 0
                        if (keyComposite) splitFieldAfterKey(f0, c, fCols, 0)
                        for (fi in 1 until schema.fields.size) {
                            splitField(schema.fields[fi].toInt(), c, tracker, fCols, offs[fi], sf)
                        }
                    } else {
                        c.pos = rStarts[r]
                        var sf = 0
                        for (fi in 0 until schema.fields.size) {
                            if (isPartBurst && fi == 0) {
                                val s0 = c.pos
                                val sid = c.varint()
                                fCols[offs[0]].raw(admlog, s0, c.pos - s0)
                                sf = if (sid in partStyleFlags.indices) partStyleFlags[sid].toInt() and 0xff else 0
                            } else {
                                splitField(schema.fields[fi].toInt(), c, tracker, fCols, offs[fi], sf)
                            }
                        }
                    }
                }
            }

            for (fi in schema.fields.indices) {
                val fcode = schema.fields[fi].toInt()
                val subCnt = offs[fi + 1] - offs[fi]
                for (sub in 0 until subCnt) {
                    val ci = offs[fi] + sub
                    val effCode = if (subCnt == 1) fcode else subColTypeTag(fcode, sub)
                    val (codec, encoded) = if (fid == entUuidId && fi == 1 && sub == 0 && n >= 8) {
                        val idCur = Cursor(fCols[0].b, 0, fCols[0].size)
                        val eids = IntArray(n) {
                            val raw = idCur.varint()
                            (raw ushr 1) xor -(raw and 1)
                        }
                        val enc = UuidCodec.encode(eids, fCols[ci].b, fCols[ci].size)
                        if (enc.size < fCols[ci].size) CODEC_UUID_LCG to enc else CODEC_RAW to fCols[ci].toByteArray()
                    } else if (fid == soundSeedId && fi == 0 && sub == 0 && n >= 8) {
                        val enc = SoundSeedCodec.encode(fCols[ci].b, fCols[ci].size, n)
                        if (enc.size < fCols[ci].size) CODEC_SOUND_SEED to enc else CODEC_RAW to fCols[ci].toByteArray()
                    } else {
                        encodeCol(fCols[ci], effCode, n, fi == 0 && sub == 0 && groupedFlags[k], hist)
                    }
                    var ttag = subColTypeTag(fcode, sub)
                    if (ttag == T_U8 && codec == CODEC_U8_DELTA) ttag = 200
                    entries += ColEntry(k, ci, ttag, codec, encoded)
                }
            }
        }

        val writeOrder = entries.indices.toMutableList()
        writeOrder.sortWith(compareBy({ entries[it].typeTag }, { entries[it].formLocal }, { entries[it].colIdx }))

        val out = Buf(admlog.size + 4096)
        out.u32(PACK_MAGIC)
        out.u8(PACK_VERSION)
        out.u8(0) // flags
        out.varint(s.headerEnd)
        out.raw(admlog, 0, s.headerEnd)
        val tailLen = admlog.size - s.tailStart
        out.varint(tailLen)
        out.raw(admlog, s.tailStart, tailLen)
        out.varint(s.lineCount)
        out.varint(activeCount)
        for (k in 0 until activeCount) {
            out.varint(activeIds[k])
            out.varint(counts[k])
            out.u8(if (groupedFlags[k]) 1 else 0)
        }
        for (e in entries) {
            out.varint(e.data.size)
            out.u8(e.codec)
        }
        out.raw(order.b, 0, order.size)
        for (idx in writeOrder) {
            val d = entries[idx].data
            out.raw(d, 0, d.size)
        }
        return out.toByteArray()
    }

    fun unpack(packed: ByteArray): ByteArray {
        require(packed.size >= 6 && readIntBE(packed, 0) == PACK_MAGIC) { "not an ADMP container" }
        val c = Cursor(packed, 4, packed.size)
        val ver = c.u8()
        require(ver == PACK_VERSION) { "unsupported ADMP version $ver" }
        val flags = c.u8()
        require(flags == 0) { "unsupported ADMP flags $flags" }

        val hdrLen = c.varint()
        val hdrOff = c.pos
        c.skip(hdrLen)
        val tailLen = c.varint()
        val tailOff = c.pos
        c.skip(tailLen)
        val lineCount = c.varint()
        val activeCount = c.varint()
        require(lineCount >= 0 && activeCount in 0..forms.size && activeCount <= c.end - c.pos) { "bad ADMP counts $lineCount/$activeCount" }
        val activeIds = IntArray(activeCount)
        val counts = IntArray(activeCount)
        val groupedFlags = BooleanArray(activeCount)
        for (k in 0 until activeCount) {
            activeIds[k] = c.varint().also { require(it in forms.indices) { "bad ADMP form $it" } }
            counts[k] = c.varint()
            groupedFlags[k] = c.u8() != 0
        }

        val fieldOffsets = Array(activeCount) { k ->
            val f = forms[activeIds[k]].fields
            val offs = IntArray(f.size + 1)
            for (i in f.indices) offs[i + 1] = offs[i] + subColCount(f[i].toInt())
            offs
        }
        class Meta(val formLocal: Int, val colIdx: Int, val effCode: Int, val typeTag: Int, val len: Int, val codec: Int)
        val metas = ArrayList<Meta>()
        for (k in 0 until activeCount) {
            val fid = activeIds[k]
            if (fid == logEndId) continue
            val schema = forms[fid]
            val offs = fieldOffsets[k]
            for (fi in schema.fields.indices) {
                val fcode = schema.fields[fi].toInt()
                val subCnt = offs[fi + 1] - offs[fi]
                for (sub in 0 until subCnt) {
                    val len = c.varint()
                    val codec = c.u8()
                    val effCode = if (subCnt == 1) fcode else subColTypeTag(fcode, sub)
                    var ttag = subColTypeTag(fcode, sub)
                    if (ttag == T_U8 && codec == CODEC_U8_DELTA) ttag = 200
                    metas += Meta(k, offs[fi] + sub, effCode, ttag, len, codec)
                }
            }
        }

        val writeOrder = metas.indices.toMutableList()
        writeOrder.sortWith(compareBy({ metas[it].typeTag }, { metas[it].formLocal }, { metas[it].colIdx }))

        val byteIdx = activeCount <= 256
        val orderPos = c.pos
        if (byteIdx) c.skip(lineCount) else repeat(lineCount) { c.skipVarint() }

        val cursors = Array(activeCount) { k -> arrayOfNulls<Cursor>(fieldOffsets[k].last()) }
        for (idx in writeOrder) {
            val m = metas[idx]
            val start = c.pos
            c.skip(m.len)
            cursors[m.formLocal][m.colIdx] = if (m.codec == CODEC_UUID_LCG) {
                val idCur0 = cursors[m.formLocal][0]!!
                val idCur = Cursor(idCur0.b, idCur0.pos, idCur0.end)
                val eids = IntArray(counts[m.formLocal]) {
                    val raw = idCur.varint()
                    (raw ushr 1) xor -(raw and 1)
                }
                val raw = UuidCodec.decode(eids, packed, start, m.len)
                Cursor(raw, 0, raw.size)
            } else if (m.codec == CODEC_SOUND_SEED) {
                val raw = SoundSeedCodec.decode(packed, start, m.len, counts[m.formLocal])
                Cursor(raw, 0, raw.size)
            } else {
                decodeCol(packed, start, m.len, m.effCode, counts[m.formLocal], m.codec)
            }
        }

        val tracker = ItemTracker()
        var partStyleFlags = ByteArray(0)
        for (k in 0 until activeCount) {
            val fid = activeIds[k]
            if (fid == itemDefId) {
                val r0 = cursors[k][0]!!
                val tmp = Cursor(r0.b, r0.pos, r0.end)
                repeat(counts[k]) { tracker.define(tmp.readStr()) }
            } else if (fid == partStyleId) {
                val sc = counts[k]
                val flCur = cursors[k][2]!!
                val flags = ByteArray(sc)
                val tmpF = Cursor(flCur.b, flCur.pos, flCur.end)
                if (groupedFlags[k]) {
                    val tCur = cursors[k][0]!!
                    val tmpT = Cursor(tCur.b, tCur.pos, tCur.end)
                    val keys = IntArray(sc) { tmpT.varint() }
                    val perm = stableGroupPerm(keys)
                    for (p in 0 until sc) flags[perm[p]] = tmpF.u8().toByte()
                } else {
                    for (r in 0 until sc) flags[r] = tmpF.u8().toByte()
                }
                partStyleFlags = flags
            }
        }

        class GroupedForm(val keyBytes: ByteArray, val keyOffs: IntArray, val restBytes: ByteArray, val restOffs: IntArray, val invPerm: IntArray)
        val grouped = arrayOfNulls<GroupedForm>(activeCount)
        for (k in 0 until activeCount) {
            if (!groupedFlags[k]) continue
            val schema = forms[activeIds[k]]
            val n = counts[k]
            val offs = fieldOffsets[k]
            @Suppress("UNCHECKED_CAST")
            val fCur = cursors[k] as Array<Cursor>
            val kCur = fCur[0]
            val f0 = schema.fields[0].toInt()
            val keys = IntArray(n)
            val keyOffs = IntArray(n + 1)
            val keyBase = kCur.pos
            for (r in 0 until n) {
                keyOffs[r] = kCur.pos - keyBase
                keys[r] = if (f0 == T_U8) kCur.u8() else kCur.varint()
            }
            keyOffs[n] = kCur.pos - keyBase
            val perm = stableGroupPerm(keys)
            val invPerm = IntArray(n)
            for (p in 0 until n) invPerm[perm[p]] = p
            val restBuf = Buf(maxOf(128, n * 4))
            val restOffs = IntArray(n + 1)
            val keyComposite = isKeyPrefixedComposite(f0)
            val isPartBurst = activeIds[k] == partBurstId
            for (p in 0 until n) {
                restOffs[p] = restBuf.size
                val sf = if (isPartBurst) {
                    val sid = keys[perm[p]]
                    if (sid in partStyleFlags.indices) partStyleFlags[sid].toInt() and 0xff else 0
                } else 0
                if (keyComposite) unsplitFieldAfterKey(f0, fCur, 0, restBuf)
                for (fi in 1 until schema.fields.size) {
                    unsplitField(schema.fields[fi].toInt(), fCur, offs[fi], tracker, restBuf, sf)
                }
            }
            restOffs[n] = restBuf.size
            grouped[k] = GroupedForm(kCur.b.copyOfRange(keyBase, kCur.pos), keyOffs, restBuf.b, restOffs, invPerm)
        }

        val groupRowIdx = IntArray(activeCount)
        val orderCur = Cursor(packed, orderPos, packed.size)
        val out = Buf(maxOf(64, packed.size))
        out.raw(packed, hdrOff, hdrLen)
        for (i in 0 until lineCount) {
            val local = if (byteIdx) orderCur.u8() else orderCur.varint()
            val fid = activeIds[local]
            out.varint(fid)
            if (fid == logEndId) continue
            val g = grouped[local]
            if (g != null) {
                val r = groupRowIdx[local]++
                out.raw(g.keyBytes, g.keyOffs[r], g.keyOffs[r + 1] - g.keyOffs[r])
                val p = g.invPerm[r]
                out.raw(g.restBytes, g.restOffs[p], g.restOffs[p + 1] - g.restOffs[p])
            } else {
                val schema = forms[fid]
                @Suppress("UNCHECKED_CAST")
                val fCur = cursors[local] as Array<Cursor>
                val offs = fieldOffsets[local]
                val isPartBurst = fid == partBurstId
                var sf = 0
                for (fi in schema.fields.indices) {
                    if (isPartBurst && fi == 0) {
                        val r0 = fCur[offs[0]]
                        val s0 = r0.pos
                        val sid = r0.varint()
                        out.raw(r0.b, s0, r0.pos - s0)
                        sf = if (sid in partStyleFlags.indices) partStyleFlags[sid].toInt() and 0xff else 0
                    } else {
                        unsplitField(schema.fields[fi].toInt(), fCur, offs[fi], tracker, out, sf)
                    }
                }
            }
        }
        out.raw(packed, tailOff, tailLen)
        return out.toByteArray()
    }
}
