package adm.line

import com.google.gson.JsonParser
import com.mojang.serialization.JsonOps
import io.netty.buffer.Unpooled
import net.minecraft.core.RegistryAccess
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponentPatch
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.resources.Identifier
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.DyedItemColor
import net.minecraft.world.item.component.ResolvableProfile
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

// Binary item template engine for lossless GUI & inventory logging.
// Works alongside Items.kt (sharing Items.heads + Items.runHeads / head.def seamlessly) while encoding
// DataComponentPatch directly via MC's binary STREAM_CODEC with DYED_COLOR, PROFILE, and DAMAGE stripped.
object BinItems {
    private class TplKey(val itemId: Int, val patch: ByteArray) {
        private val h = itemId * 31 + patch.contentHashCode()
        override fun hashCode() = h
        override fun equals(other: Any?) = other is TplKey && itemId == other.itemId && patch.contentEquals(other.patch)
    }

    private class PatchKey(val itemId: Int, val patch: DataComponentPatch) {
        private val h = itemId * 31 + patch.hashCode()
        override fun hashCode() = h
        override fun equals(other: Any?) = other is PatchKey && itemId == other.itemId && patch == other.patch
    }

    private const val NO_JSON = ""

    private var loaded = false
    private var staticItems = IntArray(0)
    private var staticPatches = emptyArray<ByteArray>()
    private val staticAt = HashMap<TplKey, Int>()
    private var decodedStaticPatches = emptyArray<DataComponentPatch?>()

    private val runItems = ArrayList<Int>()
    private val runPatches = ArrayList<ByteArray>()
    private val runAt = HashMap<TplKey, Int>()
    private val decodedRunPatches = ArrayList<DataComponentPatch?>()

    private val encodeCache = HashMap<PatchKey, Int>()
    private var cacheReg: RegistryAccess? = null
    private val patchBuf = Unpooled.buffer(2048)

    private val profToJson = HashMap<ResolvableProfile, String>()
    private var staticHeadProfs: Array<ResolvableProfile?> = arrayOfNulls(Items.heads.size)
    private val runHeadProfs = ArrayList<ResolvableProfile?>()

    fun warmUp() = load()

    private fun load() {
        if (loaded) return
        loaded = true
        val raw = Catalogue.res("gui_items.bin")
        DataInputStream(GZIPInputStream(ByteArrayInputStream(raw))).use { s ->
            val m0 = s.readUnsignedByte(); val m1 = s.readUnsignedByte()
            val m2 = s.readUnsignedByte(); val m3 = s.readUnsignedByte()
            require(m0 == 'A'.code && m1 == 'D'.code && m2 == 'M'.code && m3 == 'I'.code) { "bad gui_items.bin magic" }
            val ver = s.readUnsignedByte()
            require(ver == 1) { "unsupported gui_items.bin version $ver" }
            val n = s.readInt()
            val items = IntArray(n)
            val patches = Array(n) { ByteArray(0) }
            for (i in 0 until n) {
                val key = s.readUTF()
                val item = BuiltInRegistries.ITEM.getValue(Identifier.parse(key))
                val id = BuiltInRegistries.ITEM.getId(item)
                val len = s.readInt()
                val pb = ByteArray(len)
                if (len > 0) s.readFully(pb)
                items[i] = id
                patches[i] = pb
                staticAt.putIfAbsent(TplKey(id, pb), i)
            }
            staticItems = items
            staticPatches = patches
            decodedStaticPatches = arrayOfNulls(n)
        }
    }

    private fun checkRegistries() {
        val r = Values.registries
        if (r !== cacheReg) {
            cacheReg = r
            encodeCache.clear()
            decodedStaticPatches.fill(null)
            decodedRunPatches.clear()
        }
    }

    fun resetRun() {
        runItems.clear()
        runPatches.clear()
        runAt.clear()
        decodedRunPatches.clear()
        runHeadProfs.clear()
        encodeCache.clear()
    }

    fun defineTemplate(itemId: Int, patch: ByteArray): Int {
        load()
        val k = TplKey(itemId, patch)
        staticAt[k]?.let { return it }
        runAt[k]?.let { return it }
        val idx = staticItems.size + runItems.size
        runAt[k] = idx
        runItems += itemId
        runPatches += patch
        decodedRunPatches += null
        return idx
    }

    private fun itemIdByIndex(idx: Int): Int {
        load()
        return if (idx < staticItems.size) staticItems[idx] else runItems[idx - staticItems.size]
    }

    private fun patchBytesByIndex(idx: Int): ByteArray {
        load()
        return if (idx < staticItems.size) staticPatches[idx] else runPatches[idx - staticItems.size]
    }

    private fun decodedPatch(idx: Int): DataComponentPatch {
        load()
        checkRegistries()
        if (idx < staticItems.size) {
            decodedStaticPatches[idx]?.let { return it }
            val p = decodePatchBytes(staticPatches[idx])
            decodedStaticPatches[idx] = p
            return p
        }
        val ri = idx - staticItems.size
        while (decodedRunPatches.size <= ri) decodedRunPatches += null
        decodedRunPatches[ri]?.let { return it }
        val p = decodePatchBytes(runPatches[ri])
        decodedRunPatches[ri] = p
        return p
    }

    private fun decodePatchBytes(bytes: ByteArray): DataComponentPatch {
        if (bytes.isEmpty()) return DataComponentPatch.EMPTY
        val reg = Values.registries ?: error("BinItems.decodePatchBytes without registries")
        return DataComponentPatch.STREAM_CODEC.decode(RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), reg))
    }

    private fun jsonOps() = Values.registries?.createSerializationContext(JsonOps.INSTANCE) ?: JsonOps.INSTANCE

    fun profileJson(p: ResolvableProfile): String? {
        profToJson[p]?.let { return if (it === NO_JSON) null else it }
        if (profToJson.size > 4096) profToJson.clear()
        val ops = jsonOps()
        val s = ResolvableProfile.CODEC.encodeStart(ops, p).result().map { it.toString() }.orElse(null)
        val ok = if (s != null) {
            val back = ResolvableProfile.CODEC.parse(ops, JsonParser.parseString(s)).result().orElse(null)
            back == p
        } else false
        val cached = if (ok) s!! else NO_JSON
        profToJson[p] = cached
        return if (ok) cached else null
    }

    fun ensureHead(p: ResolvableProfile, emit: (Line) -> Unit): Int? {
        val json = profileJson(p) ?: return null
        return ensureHeadJson(json, emit)
    }

    private fun ensureHeadJson(json: String, emit: (Line) -> Unit): Int {
        Items.headIndex(json)?.let { return it }
        Items.defineHead(json)
        emit(HeadDef(json))
        return Items.headIndex(json)!!
    }

    fun headProfile(headIdx: Int): ResolvableProfile {
        val staticN = Items.heads.size
        if (headIdx < staticN) {
            staticHeadProfs[headIdx]?.let { return it }
            val p = parseProfile(Items.heads[headIdx])
            staticHeadProfs[headIdx] = p
            return p
        }
        val ri = headIdx - staticN
        while (runHeadProfs.size <= ri) runHeadProfs += null
        runHeadProfs[ri]?.let { return it }
        val p = parseProfile(Items.runHeads[ri])
        runHeadProfs[ri] = p
        return p
    }

    private fun parseProfile(json: String): ResolvableProfile =
        ResolvableProfile.CODEC.parse(jsonOps(), JsonParser.parseString(json)).getOrThrow { IllegalStateException("bad head profile: $it") }

    fun encode(stack: ItemStack, emit: (Line) -> Unit, precomputedPatch: DataComponentPatch? = null): BinItem {
        if (stack.isEmpty) return BinItem.EMPTY
        load()
        checkRegistries()
        val itemId = BuiltInRegistries.ITEM.getId(stack.item)
        val patch = precomputedPatch ?: stack.componentsPatch
        val dye = patch.get(DataComponentMap.EMPTY, DataComponents.DYED_COLOR)
        val hasDye = dye != null && (dye.rgb and 0xFFFFFF.inv()) == 0
        val prof = patch.get(DataComponentMap.EMPTY, DataComponents.PROFILE)
        val profJson = if (prof != null) profileJson(prof) else null
        val hasProf = profJson != null
        val dmg = patch.get(DataComponentMap.EMPTY, DataComponents.DAMAGE)
        val hasDmg = dmg != null && dmg >= 0

        val stripped = if (!hasDye && !hasProf && !hasDmg) patch else patch.forget {
            (hasDye && it === DataComponents.DYED_COLOR) ||
                (hasProf && it === DataComponents.PROFILE) ||
                (hasDmg && it === DataComponents.DAMAGE)
        }

        val pk = PatchKey(itemId, stripped)
        var tplIdx = encodeCache[pk]
        if (tplIdx == null) {
            val bytes = if (stripped.isEmpty) ByteArray(0) else {
                val reg = Values.registries ?: error("BinItems.encode without registries")
                patchBuf.clear()
                DataComponentPatch.STREAM_CODEC.encode(RegistryFriendlyByteBuf(patchBuf, reg), stripped)
                ByteArray(patchBuf.readableBytes()).also { patchBuf.readBytes(it) }
            }
            val tk = TplKey(itemId, bytes)
            tplIdx = staticAt[tk] ?: runAt[tk]
            if (tplIdx == null) {
                tplIdx = defineTemplate(itemId, bytes)
                emit(ItemBdef(itemId, bytes))
            }
            if (encodeCache.size > 8192) encodeCache.clear()
            encodeCache[pk] = tplIdx
        }

        val headIdx = if (hasProf) ensureHeadJson(profJson!!, emit) else -1
        return BinItem(tplIdx, stack.count, if (hasDye) dye!!.rgb else -1, headIdx, if (hasDmg) dmg!! else -1)
    }

    fun decode(b: BinItem): ItemStack {
        if (b.isEmpty) return ItemStack.EMPTY
        val itemId = itemIdByIndex(b.tplIdx)
        val item = BuiltInRegistries.ITEM.byId(itemId)
        val holder = BuiltInRegistries.ITEM.wrapAsHolder(item)
        val base = decodedPatch(b.tplIdx)
        if (b.rgb < 0 && b.headIdx < 0 && b.damage < 0) {
            return ItemStack(holder, b.count, base)
        }
        val builder = DataComponentPatch.builder()
        if (!base.isEmpty) {
            val sp = base.split()
            builder.set<Any>(sp.added())
            for (r in sp.removed()) builder.remove(r)
        }
        if (b.rgb >= 0) builder.set(DataComponents.DYED_COLOR, DyedItemColor(b.rgb))
        if (b.headIdx >= 0) builder.set(DataComponents.PROFILE, headProfile(b.headIdx))
        if (b.damage >= 0) builder.set(DataComponents.DAMAGE, b.damage)
        return ItemStack(holder, b.count, builder.build())
    }
}
