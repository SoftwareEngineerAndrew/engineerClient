package com.engineerclient.pov

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import net.minecraft.world.level.block.Blocks
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Pose POV disk cache across restarts: room/arena bundles (MeshBundles, atlas-independent -> same for every pack/player on
// this game version) + arena visibility. 1 append-only file, entry = key (UTF), count (int), byte len (int), bytes.
// index read once in bg; entries on demand; writes on 1 bg thread, indexed once written
object MeshDisk {
    // bump on entry content change -> old files never read
    private const val FORMAT = 4

    class Entry(val offset: Long, val count: Int, val length: Int)

    val dir: Path = FabricLoader.getInstance().configDir.resolve("engineerclient").resolve("pov-cache")
    private val index = ConcurrentHashMap<String, Entry>()
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "pose pov mesh cache").apply { isDaemon = true } }
    @Volatile private var file: Path? = null
    @Volatile private var reader: RandomAccessFile? = null
    @Volatile var ready = false; private set
    private var atlasSeen: String? = null
    private var checkedAt = 0L

    // atlas positions of a few common textures; any atlas change moves them
    private fun atlasPrint(): String {
        val models = Minecraft.getInstance().modelManager.blockStateModelSet
        val sb = StringBuilder()
        for (b in listOf(Blocks.STONE, Blocks.STONE_BRICKS, Blocks.COBBLESTONE, Blocks.OAK_PLANKS, Blocks.GLASS, Blocks.BEDROCK, Blocks.WATER)) {
            val s = models.getParticleMaterial(b.defaultBlockState()).sprite()
            sb.append('|').append(s.u0).append(',').append(s.v0).append(',').append(s.u1).append(',').append(s.v1)
        }
        return sb.toString()
    }

    // opens file first call; true = atlas changed (pack reload) -> in-memory refs wrong textures
    fun check(): Boolean {
        // packs change only on reload: check 1/s
        val now = System.currentTimeMillis()
        if (atlasSeen != null && now - checkedAt < 1000) return false
        checkedAt = now
        val ap = atlasPrint()
        if (ap == atlasSeen) return false
        val first = atlasSeen == null
        atlasSeen = ap
        MeshCodec.atlasChanged()
        if (first) open()
        return !first
    }

    private fun open() {
        val name = Integer.toHexString("$FORMAT|${SharedConstants.getCurrentVersion().name()}".hashCode())
        val path = dir.resolve("$name.bin")
        file = path
        writer.execute {
            runCatching {
                Files.createDirectories(dir)
                if (Files.exists(path)) {
                    val size = Files.size(path)
                    var at = 0L
                    runCatching {
                        DataInputStream(Files.newInputStream(path).buffered()).use { inp ->
                            while (at < size) {
                                val key = inp.readUTF()
                                val count = inp.readInt(); val len = inp.readInt()
                                val head = 2 + key.toByteArray(Charsets.UTF_8).size + 8
                                val data = at + head
                                if (len < 0 || data + len > size) break
                                inp.skipNBytes(len.toLong())
                                index[key] = Entry(data, count, len)
                                at = data + len
                            }
                        }
                    }
                    // partial last entry (quit mid-write): truncate, else later writes land behind it
                    if (at < size) FileChannel.open(path, StandardOpenOption.WRITE).use { it.truncate(at) }
                }
            }
            reader = runCatching { if (Files.exists(path)) RandomAccessFile(path.toFile(), "r") else null }.getOrNull()
            // only this version's file; others = older formats/game versions
            runCatching { Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".bin") && it != path }.forEach { Files.deleteIfExists(it) } } }
            ready = true
        }
    }

    fun has(key: String) = index.containsKey(key)

    // null = absent; else (count, bytes). any thread. retried once if compact() swapped file (old reader closed)
    fun read(key: String): Pair<Int, ByteArray>? {
        repeat(2) {
            val e = index[key] ?: return null
            if (e.length == 0) return e.count to ByteArray(0)
            val r = reader ?: return null
            val bytes = ByteArray(e.length)
            if (runCatching { synchronized(r) { r.seek(e.offset); r.readFully(bytes) } }.isSuccess) return e.count to bytes
        }
        return null
    }

    // drop other versions' bundles ("b/" keys not starting w/ live) once >1/4 of file; append-only -> each new room pack
    // or bundle format otherwise left prior 120MB. runs on writer thread -> no interleaved write
    fun compact(live: String) {
        writer.execute {
            val path = file ?: return@execute
            val r = reader ?: return@execute
            val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
            runCatching {
                fun head(k: String) = 2L + k.toByteArray(Charsets.UTF_8).size + 8
                val total = Files.size(path)
                val keep = index.entries.filter { !it.key.startsWith("b/") || it.key.startsWith(live) }.map { it.key to it.value }
                if (keep.sumOf { (k, e) -> head(k) + e.length } > total * 3 / 4) return@execute
                val fresh = HashMap<String, Entry>()
                DataOutputStream(Files.newOutputStream(tmp).buffered()).use { out ->
                    var at = 0L
                    for ((k, e) in keep) {
                        val bytes = ByteArray(e.length)
                        synchronized(r) { r.seek(e.offset); r.readFully(bytes) }
                        out.writeUTF(k); out.writeInt(e.count); out.writeInt(e.length); out.write(bytes)
                        fresh[k] = Entry(at + head(k), e.count, e.length)
                        at += head(k) + e.length
                    }
                }
                synchronized(r) {
                    r.close()
                    Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    index.keys.retainAll(fresh.keys); index.putAll(fresh)
                    reader = RandomAccessFile(path.toFile(), "r")
                }
            }.onFailure {
                // old file stays (move is last step): reread from it
                com.engineerclient.EngineerClient.logger.warn("[pose pov] mesh cache compaction failed", it)
                runCatching { synchronized(r) { r.close() } }
                runCatching { Files.deleteIfExists(tmp) }
                reader = runCatching { RandomAccessFile(path.toFile(), "r") }.getOrNull()
            }
        }
    }

    // once per key (existing kept); bytes must not change after
    fun write(key: String, count: Int, bytes: ByteArray) {
        val path = file ?: return
        writer.execute {
            if (file != path || index.containsKey(key)) return@execute
            runCatching {
                val start = if (Files.exists(path)) Files.size(path) else 0L
                DataOutputStream(Files.newOutputStream(path, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND).buffered()).use { out ->
                    out.writeUTF(key); out.writeInt(count); out.writeInt(bytes.size); out.write(bytes)
                }
                val head = 2 + key.toByteArray(Charsets.UTF_8).size + 8
                if (reader == null) reader = RandomAccessFile(path.toFile(), "r")
                index[key] = Entry(start + head, count, bytes.size)
            }
        }
    }
}
