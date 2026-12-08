package com.engineerclient.dungeonpack.pack.rooms

import com.engineerclient.dungeonpack.pack.*
import com.google.gson.*
import com.google.gson.stream.*
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.*
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

data class BlobRef(val kind: String, val off: Long, val len: Int, val crc32: String?, val nonAir: Int)
data class RoomSource(val blocks: String?, val file: String?, val ref: String?, val captureRotation: Int?)
data class DoorSlot(val tile: Tile, val side: Char, val open: Boolean, val seal: SlotSeal?)
data class SlotSeal(val src: String?, val incomplete: Boolean, val cells: List<SealCell>)
data class SealCell(val pos: Pos, val state: String)
data class RoomBlockEntity(val pos: Pos, val type: String, val tex: Int?, val text: List<String>?, val marker: Boolean, val src: String?)
data class SkullTexture(val id: String, val value: String?, val profileId: String?, val role: String)
data class RoomSecret(val id: String, val type: String, val bucket: String?, val pos: Pos, val facing: String?, val lever: Pos?, val alt: List<Pos>, val baked: Boolean, val src: String?)
data class RoomLever(val pos: Pos, val opens: List<Pos>)
data class RoomCrusher(val id: String, val slab: IntArray, val axis: String?, val sign: Int, val sweep: Int, val material: String?)
data class RoomTripwire(val pos: Pos, val facing: String?)
data class RoomPuzzle(val kind: String, val anchors: Map<String, List<Pos>>)
data class RoomVariant(val id: String, val kind: String, val core: Int?, val srcFile: String?, val changedCells: Int, val vol: BlobRef)
data class CoreEntry(val core: Int, val design: String, val variant: String?)

class RoomDesign(
    val id: String, val name: String, val family: String, val buildKey: String?, val type: String, val shape: String,
    val tiles: List<Tile>, val w: Int, val d: Int, val h: Int, val y0: Int, val roofY: Int, val rotations: List<Rot>,
    val doors: String?, val source: RoomSource?, val vol: BlobRef?, val slots: List<DoorSlot>,
    val blockEntities: List<RoomBlockEntity>, val secrets: List<RoomSecret>, val levers: List<RoomLever>,
    val crypts: List<List<Pos>>, val superboomWalls: List<List<Pos>>, val fallingBlocks: List<Pos>,
    val crushers: List<RoomCrusher>, val tripwires: List<RoomTripwire>, val puzzle: RoomPuzzle?,
    val core: JsonObject?, val variants: List<RoomVariant>, val gaps: List<String>,
    val baseCores: List<Int> = emptyList(), val clear: String? = null,
) {
    val isFairy get() = type == "fairy" || family == "Fairy"
    fun place(rot: Rot, worldTiles: List<Tile>): Placement {
        val used = if (isFairy) Rot.SOUTH else rot
        if (rotations.isNotEmpty() && used !in rotations) throw PlacementException("$id is never placed $used (it occurs as ${rotations.joinToString()})")
        return Placement.of(shape, w, d, used, worldTiles, fairy = isFairy)
    }
}

class RoomPack internal constructor(
    val version: Int, val mc: String?, val generated: String?, val designs: List<RoomDesign>,
    val textures: List<SkullTexture>, val cores: List<CoreEntry>, val aliases: Map<String, String>,
    private val blobs: BlobSource?, private val report: PackReport,
) : java.io.Closeable {
    private val byId = designs.associateBy { it.id }; private val byName = designs.groupBy { it.name }; private val coreIndex = cores.associateBy { it.core }
    private val volumes = ConcurrentHashMap<String, RoomVolume>(); private val failed = ConcurrentHashMap.newKeySet<String>()

    fun design(id: String) = byId[id]
    fun designsByName(name: String) = byName[normalise(name)].orEmpty()
    fun designByCore(core: Int) = coreIndex[core]
    fun texture(index: Int) = textures.getOrNull(index)

    fun volume(design: RoomDesign): RoomVolume? {
        volumes[design.id]?.let { return it }; if (design.id in failed) return null
        val ref = design.vol; val source = blobs
        if (ref == null || source == null) { failed += design.id; report.warn("Room ${design.id} has no block data."); return null }
        return try {
            val bytes = source.read(ref.off, ref.len)
            ref.crc32?.let { if (RoomBlobs.crc32Hex(bytes) != it.lowercase()) throw PackFormatException("checksum mismatch") }
            if (ref.kind != "volume") throw PackFormatException("the blob is a ${ref.kind}, not a volume")
            val v = RoomBlobs.decodeVolume(bytes)
            if (v.w != design.w || v.d != design.d || v.h != design.h || v.y0 != design.y0) throw PackFormatException("the volume is ${v.w}x${v.d}x${v.h} at y${v.y0}, the index says ${design.w}x${design.d}x${design.h} at y${design.y0}")
            volumes.putIfAbsent(design.id, v) ?: v
        } catch (e: Exception) { failed += design.id; report.warn("Room ${design.id} is unavailable: ${e.message}"); null }
    }

    fun volumeOnce(design: RoomDesign) = volumes[design.id] ?: design.vol?.let { ref -> blobs?.let { runCatching { RoomBlobs.decodeVolume(it.read(ref.off, ref.len)) }.getOrNull() } }
    fun volumeFor(design: RoomDesign, variantId: String?) = if (variantId == null) volume(design) else design.variants.firstOrNull { it.id == variantId }?.let { variantVolume(design, it) ?: volume(design) } ?: run { report.warn("Room ${design.id} has no variant $variantId; the base build is used."); volume(design) }
    fun variantVolume(design: RoomDesign, variant: RoomVariant): RoomVolume? {
        val base = volume(design) ?: return null; val source = blobs ?: return null
        return try {
            val bytes = source.read(variant.vol.off, variant.vol.len)
            variant.vol.crc32?.let { if (RoomBlobs.crc32Hex(bytes) != it.lowercase()) throw PackFormatException("checksum mismatch") }
            base.withPatch(RoomBlobs.decodePatch(bytes))
        } catch (e: Exception) { report.warn("Variant ${variant.id} of ${design.id} is unavailable: ${e.message}"); null }
    }
    override fun close() { blobs?.close() }

    companion object {
        const val FORMAT = "ads-rooms"; const val SUPPORTED_VERSION = 1
        internal fun normalise(name: String) = name.replace("​", "")
        fun load(dir: Path, report: PackReport = PackReport()) = load(PackSource.ofDir(dir), report)

        fun load(source: PackSource, report: PackReport = PackReport()): RoomPack? {
            val indexPath = source.file(PackFiles.ROOMS_INDEX) ?: run { report.error("The room library ${PackFiles.ROOMS_INDEX} is missing from ${source.missingFrom}."); return null }
            val index = try { Files.newInputStream(indexPath).use(::readIndex) } catch (e: Exception) { report.error("The room library ${PackFiles.ROOMS_INDEX} is unreadable${source.note(PackFiles.ROOMS_INDEX)}: ${e.message}"); return null }
            val root = index.head; if (!checkHeader(root, FORMAT, SUPPORTED_VERSION, PackFiles.ROOMS_INDEX, report)) return null
            val blocksName = root.str("blocksFile") ?: PackFiles.ROOMS_BLOCKS
            val blocksPath = source.file(blocksName) ?: run { report.error("The room library's block file $blocksName is missing from ${source.missingFrom}."); return null }
            val size = Files.size(blocksPath)
            root.long("blocksFileBytes")?.let { if (it != size) { report.error("$blocksName is $size bytes but the index expects $it. The room library is incomplete or its two files do not belong together; an override folder must hold both room files, from the same build."); return null } }
            root.str("blocksFileCrc32")?.let { want ->
                val got = try { fileCrc32(blocksPath) } catch (e: Exception) { report.error("$blocksName is unreadable${source.note(blocksName)}: ${e.message}"); return null }
                if (got != want.lowercase()) { report.error("$blocksName does not match its index (checksum $got, expected $want). An override folder must hold both room files, from the same build."); return null }
            }
            val blobSource = try { FileBlobSource(blocksPath) } catch (e: Exception) { report.error("$blocksName cannot be opened${source.note(blocksName)}: ${e.message}"); return null }
            index.skipped.forEach(report::warn); return build(root, index.designs, blobSource, report)
        }

        private class Index(val head: JsonObject, val designs: List<RoomDesign>, val skipped: List<String>)
        private fun readIndex(stream: InputStream): Index = GZIPInputStream(stream.buffered(), 1 shl 16).use { gz ->
            val r = JsonReader(gz.reader(StandardCharsets.UTF_8)); val head = JsonObject(); val designs = ArrayList<RoomDesign>(); val skipped = ArrayList<String>()
            if (r.peek() != JsonToken.BEGIN_OBJECT) error("the top level is not a JSON object"); r.beginObject()
            while (r.hasNext()) {
                val name = r.nextName()
                if (name != "designs" || r.peek() != JsonToken.BEGIN_ARRAY) { head.add(name, JsonParser.parseReader(r)); continue }
                r.beginArray()
                while (r.hasNext()) { val o = JsonParser.parseReader(r).asObj() ?: continue; try { designs += parseDesign(o) } catch (e: Exception) { skipped += "A room design was skipped (${o.str("id") ?: "no id"}): ${e.message}" } }
                r.endArray()
            }
            r.endObject(); Index(head, designs, skipped)
        }

        private fun build(root: JsonObject, designs: List<RoomDesign>, blobs: BlobSource?, report: PackReport): RoomPack {
            val textures = root.arr("textures").objects().mapNotNull { SkullTexture(it.str("id") ?: return@mapNotNull null, it.str("value"), it.str("profileId"), it.str("role") ?: "unknown") }
            val cores = root.arr("cores").objects().mapNotNull { CoreEntry(it.int("core") ?: return@mapNotNull null, it.str("design") ?: return@mapNotNull null, it.str("variant")) }
            val aliases = root.obj("aliases")?.entrySet()?.mapNotNull { (k, v) -> v.asStr()?.let { normalise(k) to it } }?.toMap().orEmpty()
            if (designs.isEmpty()) report.warn("The room library has no designs.")
            return RoomPack(root.int("version") ?: 1, root.str("mc"), root.str("generated"), designs, textures, cores, aliases, blobs, report)
        }

        private fun parseDesign(o: JsonObject): RoomDesign {
            val id = o.str("id") ?: throw PackFormatException("no id"); val shape = o.str("shape") ?: throw PackFormatException("no shape")
            return RoomDesign(
                id, normalise(o.str("name") ?: id.replace('_', ' ')), o.str("family") ?: id, o.str("buildKey"), o.str("type") ?: "normal", shape,
                o.get("tiles").asTiles(), o.int("W") ?: throw PackFormatException("no W"), o.int("D") ?: throw PackFormatException("no D"),
                o.int("H") ?: 0, o.int("y0") ?: 0, o.int("roofY") ?: 0, o.arr("rotations").strings().mapNotNull(Rot::fromWord), o.str("doors"),
                o.obj("source")?.let { RoomSource(it.str("blocks"), it.str("file"), it.str("ref"), it.int("captureRotation")) }, o.obj("vol")?.let(::parseBlob),
                o.arr("slots").objects().mapNotNull { DoorSlot(it.get("tile").asTile() ?: return@mapNotNull null, it.str("side")?.firstOrNull() ?: return@mapNotNull null, it.bool("open") ?: false, it.obj("seal")?.let(::parseSeal)) },
                o.arr("blockEntities").objects().mapNotNull { RoomBlockEntity(Pos(it.int("x") ?: return@mapNotNull null, it.int("y") ?: return@mapNotNull null, it.int("z") ?: return@mapNotNull null), it.str("type") ?: "other", it.int("tex"), it.arr("text")?.strings(), it.bool("marker") ?: false, it.str("src")) },
                o.arr("secrets").objects().mapNotNull { RoomSecret(it.str("id") ?: "s?", it.str("type") ?: "chest", it.str("bucket"), Pos(it.int("x") ?: return@mapNotNull null, it.int("y") ?: return@mapNotNull null, it.int("z") ?: return@mapNotNull null), it.str("facing"), it.get("lever").asPos(), it.get("alt").asPosList(), it.bool("baked") ?: false, it.str("src")) },
                o.arr("levers").objects().mapNotNull { RoomLever(it.get("pos").asPos() ?: return@mapNotNull null, it.get("opens").asPosList()) },
                o.arr("crypts")?.map { it.asPosList() }.orEmpty(), o.arr("superboomWalls")?.map { it.asPosList() }.orEmpty(), o.get("fallingBlocks").asPosList(),
                o.arr("crushers").objects().map { RoomCrusher(it.str("id") ?: "crusher", it.arr("slab").ints(), it.str("axis"), it.int("sign") ?: 1, it.int("sweep") ?: 0, it.str("material")) },
                o.arr("tripwires")?.mapNotNull { val a = it.asArr()?.takeIf { arr -> arr.size() >= 3 } ?: return@mapNotNull null; RoomTripwire(a.asPos() ?: return@mapNotNull null, if (3 < a.size()) a[3].asStr() else null) }.orEmpty(),
                o.obj("puzzle")?.let { p -> RoomPuzzle(p.str("kind") ?: "unknown", p.obj("anchors")?.entrySet()?.associate { (k, v) -> k to (v.asPos()?.let(::listOf) ?: v.asPosList()) }.orEmpty()) },
                o.obj("odin"), o.arr("variants").objects().mapNotNull { RoomVariant(it.str("id") ?: return@mapNotNull null, it.str("kind") ?: "state", it.int("core"), it.str("srcFile"), it.int("changedCells") ?: 0, parseBlob(it.obj("vol") ?: return@mapNotNull null)) },
                o.arr("gaps").strings(), o.arr("baseCores")?.mapNotNull { it.asIntOrNull() }.orEmpty(), o.str("clear"),
            )
        }
        private fun parseBlob(o: JsonObject) = BlobRef(o.str("kind") ?: "volume", o.long("off") ?: 0, o.int("len") ?: 0, o.str("crc32"), o.int("nonAir") ?: 0)
        private fun parseSeal(o: JsonObject) = SlotSeal(o.str("src"), o.bool("incomplete") ?: false, o.arr("cells")?.mapNotNull { val a = it.asArr()?.takeIf { arr -> arr.size() >= 4 } ?: return@mapNotNull null; SealCell(a.asPos() ?: return@mapNotNull null, a[3].asStr()?.intern() ?: return@mapNotNull null) }.orEmpty())
        private val crcs = HashMap<String, String>()
        private fun fileCrc32(path: Path): String {
            val key = "$path|${Files.size(path)}|${Files.getLastModifiedTime(path).toMillis()}"
            synchronized(crcs) { crcs[key] }?.let { return it }
            val c = java.util.zip.CRC32(); Files.newInputStream(path).use { s -> val buf = ByteArray(1 shl 16); while (true) { val n = s.read(buf); if (n < 0) break; c.update(buf, 0, n) } }
            return "%08x".format(c.value).also { synchronized(crcs) { crcs[key] = it } }
        }
    }
}

internal fun checkHeader(root: JsonObject, format: String, supported: Int, file: String, report: PackReport): Boolean {
    val f = root.str("format"); if (f != format) { report.error("$file is not a '$format' pack (its format says '${f ?: "nothing"}')."); return false }
    val v = root.int("version") ?: run { report.error("$file has no version."); return false }
    if (v > supported) { report.error("$file is version $v but this ADS reads version $supported. Update the mod or use an older pack."); return false }
    if (v < supported) { report.error("$file is version $v, older than the version $supported this ADS reads."); return false }
    return true
}
