package com.engineerclient.dungeonpack.pack

import java.io.*
import java.nio.file.*
import java.security.MessageDigest

enum class PackOrigin { OVERRIDE, JAR }
interface BundledPacks {
    fun open(name: String): InputStream?
    companion object {
        val JAR: BundledPacks = object : BundledPacks { override fun open(name: String) = BundledPacks::class.java.classLoader.getResourceAsStream("${PackFiles.RESOURCE_ROOT}/$name") }
        val NONE: BundledPacks = object : BundledPacks { override fun open(name: String): InputStream? = null }
    }
}

class PackSource private constructor(val overrideDir: Path?, private val resolved: Map<String, Pair<Path, PackOrigin>>, private val bundledLooked: Boolean = false, val unpackFailedIn: Path? = null) {
    fun file(name: String): Path? = resolved[name]?.first ?: overrideDir?.resolve(name)?.takeIf { Files.isRegularFile(it) }
    fun origin(name: String): PackOrigin? = resolved[name]?.second ?: if (overrideDir?.resolve(name)?.let { Files.isRegularFile(it) } == true) PackOrigin.OVERRIDE else null
    val missingFrom: String get() = if (bundledLooked) "the jar and $overrideDir" else "$overrideDir"
    fun note(name: String): String = if (origin(name) == PackOrigin.JAR) " (the copy bundled in the jar)" else ""

    companion object {
        private const val HASH_CHARS = 16; private val jarDigests = HashMap<String, Pair<Long, String>>(); private val intact = HashSet<String>()
        fun ofDir(dir: Path): PackSource = PackSource(dir, emptyMap())

        fun resolve(overrideDir: Path, bundled: BundledPacks, cacheRoot: Path, report: PackReport, names: List<String> = PackFiles.BUNDLED): PackSource {
            val found = LinkedHashMap<String, Pair<Path, PackOrigin>>()
            for (n in names) overrideDir.resolve(n).takeIf { Files.isRegularFile(it) }?.let { found[n] = it to PackOrigin.OVERRIDE }
            val need = names.filter { it !in found }; var failedIn: Path? = null
            if (need.isNotEmpty()) try {
                unpack(bundled, names, need, cacheRoot, report)?.let { dir -> for (n in need) dir.resolve(n).takeIf { Files.isRegularFile(it) }?.let { found[n] = it to PackOrigin.JAR } }
            } catch (e: Exception) {
                report.error("ADS could not unpack its bundled data packs into $cacheRoot: ${e.javaClass.simpleName}: ${e.message ?: "no details"}. Check that this folder is writable and the disk is not full."); failedIn = cacheRoot
            }
            return PackSource(overrideDir, found, bundled !== BundledPacks.NONE, failedIn)
        }

        private fun unpack(bundled: BundledPacks, all: List<String>, need: List<String>, cacheRoot: Path, report: PackReport): Path? {
            val sizes = HashMap<String, Long>(); val hashes = HashMap<String, String>(); val outer = MessageDigest.getInstance("SHA-256")
            for (n in all) {
                val jar = bundled === BundledPacks.JAR
                val (size, hex) = (if (jar) synchronized(jarDigests) { jarDigests[n] } else null) ?: (bundled.open(n) ?: continue).use(::digest).also { if (jar) synchronized(jarDigests) { jarDigests[n] = it } }
                sizes[n] = size; hashes[n] = hex; outer.update("$n\n$size\n$hex\n".toByteArray())
            }
            if (need.none { it in sizes }) return null
            val id = outer.digest().joinToString("") { "%02x".format(it) }.take(HASH_CHARS); val dir = cacheRoot.resolve(id); Files.createDirectories(dir)
            for (n in need) {
                val size = sizes[n] ?: continue; val hex = hashes.getValue(n); val target = dir.resolve(n); if (isIntact(target, size, hex)) continue
                val tmp = Files.createTempFile(dir, n, ".part")
                try {
                    (bundled.open(n) ?: throw IOException("$n vanished from the jar")).use { Files.copy(it, tmp, StandardCopyOption.REPLACE_EXISTING) }
                    if (Files.size(tmp) != size) throw IOException("$n was unpacked with the wrong size")
                    try { try { Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE) } catch (_: AtomicMoveNotSupportedException) { Files.move(tmp, target) } } catch (e: IOException) { if (!isIntact(target, size, hex)) throw e }
                } finally { Files.deleteIfExists(tmp) }
            }
            try { Files.list(cacheRoot).use { s -> for (d in s.toList()) { val name = d.fileName.toString(); if (name != id && Files.isDirectory(d) && name.length == HASH_CHARS && name.all { it in "0123456789abcdef" }) runCatching { d.toFile().deleteRecursively() } } } }
            catch (e: Exception) { report.info("Old unpacked data packs in $cacheRoot were not cleaned up: ${e.message}") }
            return dir
        }

        private fun isIntact(file: Path, size: Long, sha256: String): Boolean = try {
            Files.isRegularFile(file) && Files.size(file) == size && "${file}|$sha256|${Files.getLastModifiedTime(file).toMillis()}".let { key ->
                synchronized(intact) { key in intact } || (Files.newInputStream(file).use(::digest).second == sha256).also { if (it) synchronized(intact) { intact += key } }
            }
        } catch (_: IOException) { false }

        private fun digest(input: InputStream): Pair<Long, String> {
            val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 16); var total = 0L
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n); total += n }
            return total to md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
