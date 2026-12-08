package adm.line

// Structured blanks used by generated log lines (LogLines.kt, generated from catalogue/lines.txt).

// Entity data values: each one's index, serializer id and value.
class Datas(val idx: IntArray, val types: IntArray, val vals: Array<Any?>) {
    fun same(o: Datas): Boolean {
        if (!idx.contentEquals(o.idx) || !types.contentEquals(o.types) || vals.size != o.vals.size) return false
        for (i in vals.indices) if (!sameVal(vals[i], o.vals[i])) return false
        return true
    }
    fun keyHash(): Int {
        var h = idx.contentHashCode() * 31 + types.contentHashCode()
        for (v in vals) h = h * 31 + valHash(v)
        return h
    }
    override fun toString() = idx.indices.joinToString(" ", "[", "]") { "${idx[it]}:${types[it]}=" + show(vals[it]) }
}

// Per-run dictionary of repeated multi-field entity Data snapshots (falling blocks, arrows, skulls, mob spawns).
object DataDefs {
    private class Key(val d: Datas) {
        private val h = d.keyHash()
        override fun hashCode() = h
        override fun equals(other: Any?) = other is Key && d.same(other.d)
    }

    private const val MAX = 4096
    private val list = ArrayList<Datas>()
    private val at = HashMap<Key, Int>()

    fun resetRun() {
        list.clear()
        at.clear()
    }

    fun define(d: Datas) {
        val k = Key(d)
        if (k !in at) {
            at[k] = list.size
            list += d
        }
    }

    fun byIndex(idx: Int): Datas = list[idx]

    fun indexOf(d: Datas): Int? = at[Key(d)]

    fun ensure(d: Datas, emit: (Line) -> Unit): Int? {
        val k = Key(d)
        at[k]?.let { return it }
        if (list.size >= MAX) return null
        val id = list.size
        at[k] = id
        list += d
        emit(DataDef(d))
        return id
    }
}

private fun valHash(v: Any?): Int = when (v) {
    null -> 0
    is Float -> v.toRawBits()
    is Double -> java.lang.Double.doubleToRawLongBits(v).hashCode()
    is ByteArray -> v.contentHashCode()
    is IntArray -> v.contentHashCode()
    is FloatArray -> {
        var h = 1
        for (x in v) h = h * 31 + x.toRawBits()
        h
    }
    else -> v.hashCode()
}

// Attributes: each one's name, base value and modifiers.
class Attrs(val names: Array<String>, val bases: DoubleArray, val mods: Array<List<String>>) {
    fun same(o: Attrs): Boolean {
        if (names.size != o.names.size) return false
        for (i in names.indices) {
            if (names[i] != o.names[i]) return false
            if (java.lang.Double.doubleToRawLongBits(bases[i]) != java.lang.Double.doubleToRawLongBits(o.bases[i])) return false
            if (mods[i] != o.mods[i]) return false
        }
        return true
    }
    fun keyHash(): Int {
        var h = names.contentHashCode()
        for (b in bases) h = h * 31 + java.lang.Double.doubleToRawLongBits(b).hashCode()
        for (m in mods) h = h * 31 + m.hashCode()
        return h
    }
    override fun toString() = names.indices.joinToString(" ", "[", "]") { "${names[it]}=${bases[it]} ${mods[it]}" }
}

// Per-run dictionary of repeated entity Attributes snapshots (mobs, mates, armor stands).
object AttrDefs {
    private class Key(val a: Attrs) {
        private val h = a.keyHash()
        override fun hashCode() = h
        override fun equals(other: Any?) = other is Key && a.same(other.a)
    }

    private const val MAX = 4096
    private val list = ArrayList<Attrs>()
    private val at = HashMap<Key, Int>()

    fun resetRun() {
        list.clear()
        at.clear()
    }

    fun define(a: Attrs) {
        val k = Key(a)
        if (k !in at) {
            at[k] = list.size
            list += a
        }
    }

    fun byIndex(idx: Int): Attrs = list[idx]

    fun ensure(a: Attrs, emit: (Line) -> Unit): Int? {
        val k = Key(a)
        at[k]?.let { return it }
        if (list.size >= MAX) return null
        val id = list.size
        at[k] = id
        list += a
        emit(AttrDef(a))
        return id
    }

    // Deduplicates attribute sets that differ only in HashMap iteration order by storing the canonical
    // name-sorted Attrs in AttrDefs and returning (defId, lehmerPerm) where lehmerPerm == 0L means identity order.
    fun ensureCanonical(a: Attrs, emit: (Line) -> Unit): Pair<Int, Long>? {
        at[Key(a)]?.let { return it to 0L }
        val n = a.names.size
        if (n < 2 || n > 20) return ensure(a, emit)?.let { it to 0L }
        val order = IntArray(n) { it }
        // Insertion sort (n <= 20, zero boxed allocations)
        for (i in 1 until n) {
            val cur = order[i]
            val curName = a.names[cur]
            var j = i - 1
            while (j >= 0 && a.names[order[j]] > curName) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = cur
        }
        for (i in 1 until n) if (a.names[order[i]] == a.names[order[i - 1]]) {
            return ensure(a, emit)?.let { it to 0L }
        }
        val canon = Attrs(
            Array(n) { a.names[order[it]] },
            DoubleArray(n) { a.bases[order[it]] },
            Array(n) { a.mods[order[it]] },
        )
        val def = ensure(canon, emit) ?: return null
        val inv = IntArray(n)
        for (c in 0 until n) inv[order[c]] = c
        var avail = (1 shl n) - 1
        var code = 0L
        for (i in 0 until n) {
            val target = inv[i]
            val digit = Integer.bitCount(avail and ((1 shl target) - 1))
            code = code * (n - i) + digit
            avail = avail xor (1 shl target)
        }
        return def to code
    }

    fun unpermute(canon: Attrs, perm: Long): Attrs {
        if (perm == 0L) return canon
        val n = canon.names.size
        val digits = IntArray(n)
        var c = perm
        for (i in n - 1 downTo 0) {
            val rem = n - i
            digits[i] = (c % rem).toInt()
            c /= rem
        }
        val avail = IntArray(n) { it }
        var rem = n
        val names = Array(n) { "" }
        val bases = DoubleArray(n)
        val mods = Array(n) { emptyList<String>() }
        for (i in 0 until n) {
            val d = digits[i]
            val src = avail[d]
            names[i] = canon.names[src]
            bases[i] = canon.bases[src]
            mods[i] = canon.mods[src]
            rem--
            for (j in d until rem) avail[j] = avail[j + 1]
        }
        return Attrs(names, bases, mods)
    }
}

// Equipment: each slot (EquipmentSlot's order) and its item (null: empty).
class GearList(val slots: IntArray, val items: Array<Item?>) {
    fun same(o: GearList): Boolean = slots.contentEquals(o.slots) && items.contentEquals(o.items)
    fun keyHash(): Int = slots.contentHashCode() * 31 + items.contentHashCode()
    override fun toString() = slots.indices.joinToString(" ", "[", "]") { "${slots[it]}=" + show(items[it]) }
}

// Per-run dictionary of repeated mob/stand equipment sets (single-slot or batched 1..5-slot bursts).
object GearDefs {
    private class Key(val g: GearList) {
        private val h = g.keyHash()
        override fun hashCode() = h
        override fun equals(other: Any?) = other is Key && g.same(other.g)
    }

    private const val MAX = 4096
    private val list = ArrayList<GearList>()
    private val at = HashMap<Key, Int>()

    fun resetRun() {
        list.clear()
        at.clear()
    }

    fun define(g: GearList) {
        val k = Key(g)
        if (k !in at) {
            at[k] = list.size
            list += g
        }
    }

    fun byIndex(idx: Int): GearList = list[idx]

    fun ensure(g: GearList, emit: (Line) -> Unit): Int? {
        val k = Key(g)
        at[k]?.let { return it }
        if (list.size >= MAX) return null
        val id = list.size
        at[k] = id
        list += g
        emit(GearDef(g))
        return id
    }
}

// Compact 1/32 mob spawn (regular or player NPC) with same-entity spawn-tick burst bundling.
class MobSpawnData(
    val slot: Int,
    val kind: Int, // < 0 for mob.pspawn (minecraft:player)
    val deltaSameTick: Boolean,
    val x32: Int,
    val y32: Int,
    val z32: Int,
    val rotMode: Int, // 0=all 0, 1=yaw(pitch=0,head=yaw), 2=yaw+pitch(head=yaw), 3=yaw+pitch+head
    val yaw: Int,
    val pitch: Int,
    val head: Int,
    val hasSpawnVel: Boolean,
    val svx: Int,
    val svy: Int,
    val svz: Int,
    val spawnData: Int,
    val dataDef: Int, // < 0 = none
    val trailMotion: Int, // 0=none, 1=still, 2=grav, 3=v18
    val tvx: Int,
    val tvy: Int,
    val tvz: Int,
    val gearDef: Int, // < 0 = none (batched 1-slot Gear packets)
    val attrDef: Int, // < 0 = none
    val attrPerm: Long,
) {
    fun same(o: MobSpawnData): Boolean =
        slot == o.slot && kind == o.kind && deltaSameTick == o.deltaSameTick &&
        x32 == o.x32 && y32 == o.y32 && z32 == o.z32 &&
        rotMode == o.rotMode && yaw == o.yaw && pitch == o.pitch && head == o.head &&
        hasSpawnVel == o.hasSpawnVel && svx == o.svx && svy == o.svy && svz == o.svz &&
        spawnData == o.spawnData && dataDef == o.dataDef &&
        trailMotion == o.trailMotion && tvx == o.tvx && tvy == o.tvy && tvz == o.tvz &&
        gearDef == o.gearDef && attrDef == o.attrDef && attrPerm == o.attrPerm

    override fun toString() =
        "slot=$slot k=$kind d=$deltaSameTick ($x32,$y32,$z32) rm=$rotMode($yaw,$pitch,$head) vel=$hasSpawnVel($svx,$svy,$svz) sd=$spawnData dd=$dataDef tm=$trailMotion($tvx,$tvy,$tvz) gd=$gearDef ad=$attrDef($attrPerm)"
}

// Compact mob refresh burst: mob.datar + optional Attributes(def, perm) + optional 1-slot Gear*(def) + optional Head.
class MobRefreshData(
    val slot: Int,
    val attrDef: Int, // < 0 = none
    val attrPerm: Long,
    val gearDef: Int, // < 0 = none
    val headMode: Int, // 0=none, 1=bodyYaw, 2=prevHead, 3=0, 4=prevHead+dhead
    val dhead: Int,
) {
    fun same(o: MobRefreshData): Boolean =
        slot == o.slot && attrDef == o.attrDef && attrPerm == o.attrPerm &&
        gearDef == o.gearDef && headMode == o.headMode && dhead == o.dhead

    override fun toString() = "slot=$slot ad=$attrDef($attrPerm) gd=$gearDef h=$headMode($dhead)"
}

// Compact 1/32 mob step/move/turn/noop with delta angles and optional folded trailing Head packet.
class MobMoveData(
    val slot: Int,
    val kind: Int, // 0=step, 1=move, 2=turn, 3=noop
    val ground: Int,
    val dx: Int, // signed 1/32 byte (-128..127)
    val dy: Int,
    val dz: Int,
    val dyaw: Int, // unsigned 0..255 delta from prev yawB
    val dpitch: Int, // unsigned 0..255 delta from prev pitchB
    val headMode: Int, // 0=none, 1=bodyYaw, 2=prevHead, 3=0, 4=prevHead+dhead
    val dhead: Int,
) {
    fun same(o: MobMoveData): Boolean =
        slot == o.slot && kind == o.kind && ground == o.ground &&
        dx == o.dx && dy == o.dy && dz == o.dz &&
        dyaw == o.dyaw && dpitch == o.dpitch &&
        headMode == o.headMode && dhead == o.dhead

    override fun toString() =
        "slot=$slot k=$kind g=$ground d=($dx,$dy,$dz) r=($dyaw,$dpitch) h=$headMode($dhead)"
}

// Compact 1/32 armor stand spawn with same-entity spawn-tick burst bundling.
class StandSpawnData(
    val slot: Int,
    val deltaSameTick: Boolean,
    val x32: Int,
    val y32: Int,
    val z32: Int,
    val rotMode: Int, // 0=all 0, 1=yaw(pitch=0,head=0), 2=yaw+pitch(head=0), 3=yaw+pitch+head
    val yaw: Int,
    val pitch: Int,
    val head: Int,
    val hasVel: Boolean,
    val svx: Int,
    val svy: Int,
    val svz: Int,
    val spawnData: Int,
    val leadStill: Boolean,
    val dataDef: Int, // < 0 = none
    val attrDef: Int, // < 0 = none
    val attrPerm: Long,
    val trailStill: Boolean,
    val gearDef: Int, // < 0 = none
) {
    fun same(o: StandSpawnData): Boolean =
        slot == o.slot && deltaSameTick == o.deltaSameTick &&
        x32 == o.x32 && y32 == o.y32 && z32 == o.z32 &&
        rotMode == o.rotMode && yaw == o.yaw && pitch == o.pitch && head == o.head &&
        hasVel == o.hasVel && svx == o.svx && svy == o.svy && svz == o.svz &&
        spawnData == o.spawnData && leadStill == o.leadStill && dataDef == o.dataDef &&
        attrDef == o.attrDef && attrPerm == o.attrPerm && trailStill == o.trailStill && gearDef == o.gearDef

    override fun toString() =
        "slot=$slot d=$deltaSameTick ($x32,$y32,$z32) rm=$rotMode($yaw,$pitch,$head) vel=$hasVel($svx,$svy,$svz) sd=$spawnData ls=$leadStill dd=$dataDef ad=$attrDef($attrPerm) ts=$trailStill gd=$gearDef"
}

// Compact 1/32 projectile/falling-block spawn with strictly consecutive same-entity burst follow-ups.
class ProjSpawnData(
    val slot: Int,
    val kindIdx: Int,
    val deltaSameTick: Boolean,
    val x32: Int,
    val y32: Int,
    val z32: Int,
    val hasRot: Boolean,
    val yaw: Int,
    val pitch: Int,
    val hasVel: Boolean,
    val svx: Int,
    val svy: Int,
    val svz: Int,
    val diffSpawnData: Boolean,
    val spawnData: Int,
    val leadMotion: Int,
    val dataDef: Int,
    val trailMotion: Int,
    val tvx: Int,
    val tvy: Int,
    val tvz: Int,
    val head0Count: Int,
) {
    fun same(o: ProjSpawnData): Boolean =
        slot == o.slot && kindIdx == o.kindIdx && deltaSameTick == o.deltaSameTick &&
        x32 == o.x32 && y32 == o.y32 && z32 == o.z32 &&
        hasRot == o.hasRot && yaw == o.yaw && pitch == o.pitch &&
        hasVel == o.hasVel && svx == o.svx && svy == o.svy && svz == o.svz &&
        diffSpawnData == o.diffSpawnData && spawnData == o.spawnData &&
        leadMotion == o.leadMotion && dataDef == o.dataDef &&
        trailMotion == o.trailMotion && tvx == o.tvx && tvy == o.tvy && tvz == o.tvz &&
        head0Count == o.head0Count

    override fun toString() =
        "slot=$slot k=$kindIdx d=$deltaSameTick ($x32,$y32,$z32) rot=$hasRot($yaw,$pitch) vel=$hasVel($svx,$svy,$svz) sd=$diffSpawnData($spawnData) lm=$leadMotion dd=$dataDef tm=$trailMotion($tvx,$tvy,$tvz) h0=$head0Count"
}

// Physics-predicted bit-exact ordered-int/long Sync residuals with 3-byte nibble-aligned length header.
class SyncRes(
    val dx: Long,
    val dy: Long,
    val dz: Long,
    val dyaw: Int,
    val dpitch: Int,
    val ground: Int,
    val flags: Int,
) {
    fun same(o: SyncRes): Boolean =
        dx == o.dx && dy == o.dy && dz == o.dz &&
        dyaw == o.dyaw && dpitch == o.dpitch &&
        ground == o.ground && flags == o.flags

    override fun toString() = "($dx,$dy,$dz,$dyaw,$dpitch,g=$ground,f=$flags)"
}

// Physics-predicted bit-exact ordered-long You position residuals with 2-byte nibble-aligned length header.
class YouRes(
    val dx: Long,
    val dy: Long,
    val dz: Long,
    val wall: Int,
    val mode: Int,
) {
    fun same(o: YouRes): Boolean =
        dx == o.dx && dy == o.dy && dz == o.dz && wall == o.wall && mode == o.mode

    override fun toString() = "($dx,$dy,$dz,w=$wall,m=$mode)"
}

internal fun doubleToOrdered(d: Double): Long {
    val b = java.lang.Double.doubleToRawLongBits(d)
    return if (b < 0) b.inv() else b xor Long.MIN_VALUE
}

internal fun orderedToDouble(o: Long): Double {
    val b = if (o >= 0) o.inv() else o xor Long.MIN_VALUE
    return java.lang.Double.longBitsToDouble(b)
}

internal fun floatToOrdered(f: Float): Int {
    val b = f.toRawBits()
    return if (b < 0) b.inv() else b xor Int.MIN_VALUE
}

internal fun orderedToFloat(o: Int): Float {
    val b = if (o >= 0) o.inv() else o xor Int.MIN_VALUE
    return Float.fromBits(b)
}

internal fun leLongLen(v: Long): Int {
    if (v == 0L) return 0
    for (k in 1..7) {
        val shift = (8 - k) * 8
        if ((v shl shift) shr shift == v) return k
    }
    return 8
}

// Binary item reference: tplIdx < 0 is empty; otherwise references static gui_items.bin or per-run item.bdef
// with optional stripped count, dyed_color rgb (0..0xFFFFFF), head profile index (shared with Items), and damage.
class BinItem(
    val tplIdx: Int,
    val count: Int,
    val rgb: Int,
    val headIdx: Int,
    val damage: Int,
) {
    val isEmpty: Boolean get() = tplIdx < 0
    fun same(o: BinItem): Boolean =
        tplIdx == o.tplIdx && count == o.count && rgb == o.rgb && headIdx == o.headIdx && damage == o.damage
    override fun equals(other: Any?) = other is BinItem && same(other)
    override fun hashCode(): Int {
        var h = tplIdx
        h = h * 31 + count
        h = h * 31 + rgb
        h = h * 31 + headIdx
        h = h * 31 + damage
        return h
    }
    override fun toString(): String = if (isEmpty) "-" else buildString {
        append('#').append(tplIdx)
        if (count != 1) append('x').append(count)
        if (rgb >= 0) append(" dye=").append(rgb)
        if (headIdx >= 0) append(" head=").append(headIdx)
        if (damage >= 0) append(" dmg=").append(damage)
    }
    companion object {
        val EMPTY = BinItem(-1, 0, -1, -1, -1)
    }
}

// Sparse ContainerSetContent diff against prior window/inventory + cursor state.
class MenuContDiff(
    val carriedChanged: Boolean,
    val carried: BinItem,
    val slots: IntArray,
    val items: Array<BinItem>,
) {
    fun same(o: MenuContDiff): Boolean =
        carriedChanged == o.carriedChanged &&
        (!carriedChanged || carried.same(o.carried)) &&
        slots.contentEquals(o.slots) &&
        items.size == o.items.size &&
        items.indices.all { items[it].same(o.items[it]) }
    override fun toString() = "cur=${if (carriedChanged) carried else "="} [${slots.size} diffs]"
}

// Contiguous same-tick ContainerSetSlot burst (dstate=1 per slot) encoded as mode item + sparse relative overrides.
class MenuSlotBurst(
    val mode: BinItem,
    val relSlots: IntArray,
    val overrides: Array<BinItem>,
) {
    fun same(o: MenuSlotBurst): Boolean =
        mode.same(o.mode) &&
        relSlots.contentEquals(o.relSlots) &&
        overrides.size == o.overrides.size &&
        overrides.indices.all { overrides[it].same(o.overrides[it]) }
    override fun toString() = "mode=$mode [${relSlots.size} ov]"
}

// Reference to a HashedStack in ServerboundContainerClickPacket:
// tag 0 = EMPTY, 1 = winSlot, 2 = invSlot, 3 = raw HashedStack.STREAM_CODEC blob, 4 = cursor.
class ClickRef(
    val tag: Int,
    val slot: Int,
    val raw: ByteArray?,
) {
    fun same(o: ClickRef): Boolean =
        tag == o.tag && slot == o.slot &&
        (raw == null && o.raw == null || raw != null && o.raw != null && raw.contentEquals(o.raw))
    override fun toString() = when (tag) {
        0 -> "EMPTY"
        1 -> "win[$slot]"
        2 -> "inv[$slot]"
        4 -> "cur"
        else -> "raw[${raw?.size ?: 0}]"
    }
    companion object {
        val EMPTY = ClickRef(0, -1, null)
        val CURSOR = ClickRef(4, -1, null)
    }
}

class MenuClickData(
    val carried: ClickRef,
    val slots: IntArray,
    val refs: Array<ClickRef>,
) {
    fun same(o: MenuClickData): Boolean =
        carried.same(o.carried) &&
        slots.contentEquals(o.slots) &&
        refs.size == o.refs.size &&
        refs.indices.all { refs[it].same(o.refs[it]) }
    override fun toString() = "cur=$carried [${slots.size} chg]"
}

fun sameVal(a: Any?, b: Any?): Boolean = when {
    a === b -> true
    a == null || b == null -> false
    a is Float && b is Float -> a.toRawBits() == b.toRawBits()
    a is Double && b is Double -> java.lang.Double.doubleToRawLongBits(a) == java.lang.Double.doubleToRawLongBits(b)
    a is ByteArray && b is ByteArray -> a.contentEquals(b)
    a is IntArray && b is IntArray -> a.contentEquals(b)
    a is FloatArray && b is FloatArray -> a.size == b.size && a.indices.all { a[it].toRawBits() == b[it].toRawBits() }
    else -> a == b
}

private fun show(x: Any?): String = when (x) {
    null -> "-"
    is Text -> x.plain
    is ByteArray -> x.contentToString()
    is IntArray -> x.contentToString()
    is FloatArray -> x.contentToString()
    else -> x.toString()
}
