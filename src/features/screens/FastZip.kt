package adm.features.screens

import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.IoSupplier
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.StandardOpenOption
import java.util.Arrays
import java.util.zip.DataFormatException
import java.util.zip.Inflater

class FastZip private constructor(
    val file: File,
    val lastModified: Long,
    val fileSize: Long,
    private val channel: FileChannel,
    val sortedNames: Array<String>,
    val sortedEntries: Array<Entry>,
    private val byName: HashMap<String, Entry>,
) : Closeable {

    class Entry(
        val name: String,
        val nameByteLen: Int,
        val localHeaderOffset: Long,
        val compSize: Int,
        val uncompSize: Int,
        val crc32: Int,
        val method: Int,
    )

    @Volatile private var closed = false
    private val namespacesCache = HashMap<String, Set<String>>()

    fun get(path: String): Entry? = byName[path]

    fun supplier(entry: Entry): IoSupplier<InputStream> = IoSupplier { readEntry(entry) }

    inline fun forEachPrefix(prefix: String, action: (Entry) -> Unit) {
        val names = sortedNames
        val entries = sortedEntries
        var idx = Arrays.binarySearch(names, prefix)
        if (idx < 0) idx = -(idx + 1)
        while (idx < names.size && names[idx].startsWith(prefix)) {
            action(entries[idx])
            idx++
        }
    }

    fun namespaces(type: PackType, prefix: String): Set<String> {
        val key = "$prefix${type.directory}/"
        synchronized(namespacesCache) {
            namespacesCache[key]?.let { return it }
            val out = HashSet<String>()
            forEachPrefix(key) { e ->
                val rest = e.name.substring(key.length)
                val slash = rest.indexOf('/')
                if (slash > 0) {
                    val ns = rest.substring(0, slash)
                    if (net.minecraft.resources.Identifier.isValidNamespace(ns)) out.add(ns)
                }
            }
            val result = if (out.isEmpty()) emptySet() else java.util.Collections.unmodifiableSet(out)
            namespacesCache[key] = result
            return result
        }
    }

    private fun readEntry(e: Entry): InputStream {
        if (closed) throw IOException("Zip closed: ${file.name}")
        if (e.uncompSize == 0) return ByteArrayInputStream(EMPTY)

        // Single pread covering local header (30 + name + up to 64B extra) + compressed payload.
        val guess = (30L + e.nameByteLen + 64L + e.compSize).coerceAtMost(fileSize - e.localHeaderOffset).toInt()
        if (guess < 30) throw IOException("Truncated local header in ${file.name}")

        val raw = ByteArray(guess)
        readFully(channel, ByteBuffer.wrap(raw), e.localHeaderOffset)

        val sig = u32(raw, 0)
        if (sig != LOCAL_SIG) throw IOException("Bad local header sig in ${file.name}")
        val lNameLen = u16(raw, 26)
        val lExtraLen = u16(raw, 28)
        val dataOff = 30 + lNameLen + lExtraLen

        val compBuf: ByteArray
        val compOff: Int
        if (dataOff + e.compSize <= raw.size) {
            compBuf = raw
            compOff = dataOff
        } else {
            compBuf = ByteArray(e.compSize)
            compOff = 0
            readFully(channel, ByteBuffer.wrap(compBuf), e.localHeaderOffset + dataOff)
        }

        if (e.method == METHOD_STORED) {
            return ByteArrayInputStream(compBuf, compOff, e.uncompSize)
        }

        val out = ByteArray(e.uncompSize)
        val inf = TL_INFLATER.get()
        inf.reset()
        inf.setInput(compBuf, compOff, e.compSize)
        try {
            var pos = 0
            while (pos < out.size && !inf.finished()) {
                val n = inf.inflate(out, pos, out.size - pos)
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break
                }
                pos += n
            }
            if (pos != out.size) throw IOException("Short inflate for ${e.name} in ${file.name}: $pos != ${out.size}")
        } catch (ex: DataFormatException) {
            throw IOException("Corrupt deflate for ${e.name} in ${file.name}", ex)
        }
        return ByteArrayInputStream(out)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { channel.close() }
    }

    companion object {
        private const val EOCD_SIG = 0x06054b50
        private const val CD_SIG = 0x02014b50
        private const val LOCAL_SIG = 0x04034b50
        private const val METHOD_STORED = 0
        private const val METHOD_DEFLATED = 8
        private val EMPTY = ByteArray(0)
        private val TL_INFLATER = ThreadLocal.withInitial { Inflater(true) }

        @JvmStatic
        fun open(file: File): FastZip? {
            if (!file.isFile) return null
            var ch: FileChannel? = null
            return try {
                ch = FileChannel.open(file.toPath(), StandardOpenOption.READ)
                val size = ch.size()
                if (size < 22L || size > Int.MAX_VALUE.toLong()) {
                    ch.close()
                    return null
                }
                val tailLen = size.coerceAtMost(65557L).toInt()
                val tailOff = size - tailLen
                val tail = ByteArray(tailLen)
                readFully(ch, ByteBuffer.wrap(tail), tailOff)

                var eocd = -1
                var i = tailLen - 22
                while (i >= 0) {
                    if (u32(tail, i) == EOCD_SIG) {
                        val commentLen = u16(tail, i + 20)
                        if (i + 22 + commentLen == tailLen) {
                            eocd = i
                            break
                        }
                    }
                    i--
                }
                if (eocd < 0) {
                    ch.close()
                    return null
                }

                val diskNum = u16(tail, eocd + 4)
                val cdDisk = u16(tail, eocd + 6)
                val entryCount = u16(tail, eocd + 10)
                val cdSize = u32Long(tail, eocd + 12)
                val cdOffset = u32Long(tail, eocd + 16)
                if (diskNum != 0 || cdDisk != 0 || entryCount == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
                    ch.close()
                    return null
                }
                if (cdOffset + cdSize > tailOff + eocd || cdSize > 64L * 1024 * 1024) {
                    ch.close()
                    return null
                }

                val cd = ByteArray(cdSize.toInt())
                readFully(ch, ByteBuffer.wrap(cd), cdOffset)

                val list = ArrayList<Entry>(entryCount)
                val byName = HashMap<String, Entry>((entryCount * 4) / 3 + 4)
                var pos = 0
                for (n in 0 until entryCount) {
                    if (pos + 46 > cd.size || u32(cd, pos) != CD_SIG) {
                        ch.close()
                        return null
                    }
                    val flags = u16(cd, pos + 8)
                    val method = u16(cd, pos + 10)
                    val crc = u32(cd, pos + 16)
                    val compSize = u32Long(cd, pos + 20)
                    val uncompSize = u32Long(cd, pos + 24)
                    val nameLen = u16(cd, pos + 28)
                    val extraLen = u16(cd, pos + 30)
                    val commentLen = u16(cd, pos + 32)
                    val localOff = u32Long(cd, pos + 42)
                    if ((flags and 1) != 0
                        || (method != METHOD_STORED && method != METHOD_DEFLATED)
                        || compSize == 0xFFFFFFFFL || uncompSize == 0xFFFFFFFFL || localOff == 0xFFFFFFFFL
                        || compSize > Int.MAX_VALUE || uncompSize > Int.MAX_VALUE
                        || pos + 46 + nameLen + extraLen + commentLen > cd.size
                    ) {
                        ch.close()
                        return null
                    }
                    val name = String(cd, pos + 46, nameLen, StandardCharsets.UTF_8)
                    pos += 46 + nameLen + extraLen + commentLen
                    if (name.endsWith("/")) continue
                    val entry = Entry(name, nameLen, localOff, compSize.toInt(), uncompSize.toInt(), crc, method)
                    list.add(entry)
                    byName[name] = entry
                }

                // Sort entries by name for O(log N + K) prefix scans.
                // Deduplicate preserving last entry if duplicate names exist in zip.
                val unique = if (byName.size == list.size) list else ArrayList(byName.values)
                unique.sortWith(Comparator.comparing { it.name })
                val sortedNames = Array(unique.size) { unique[it].name }
                val sortedEntries = Array(unique.size) { unique[it] }

                FastZip(file, file.lastModified(), size, ch, sortedNames, sortedEntries, byName)
            } catch (_: Throwable) {
                runCatching { ch?.close() }
                null
            }
        }

        private fun readFully(ch: FileChannel, buf: ByteBuffer, offset: Long) {
            var pos = offset
            while (buf.hasRemaining()) {
                val n = ch.read(buf, pos)
                if (n < 0) throw IOException("Unexpected EOF at $pos")
                pos += n
            }
        }

        private fun u16(b: ByteArray, o: Int): Int =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

        private fun u32(b: ByteArray, o: Int): Int =
            (b[o].toInt() and 0xFF) or
                ((b[o + 1].toInt() and 0xFF) shl 8) or
                ((b[o + 2].toInt() and 0xFF) shl 16) or
                ((b[o + 3].toInt() and 0xFF) shl 24)

        private fun u32Long(b: ByteArray, o: Int): Long = u32(b, o).toLong() and 0xFFFFFFFFL
    }
}
