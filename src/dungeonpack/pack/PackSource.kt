package com.engineerclient.dungeonpack.pack

import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

// A pack file in the config packs folder overrides the jar's. Loaders read real files (room blocks by offset),
// so bundled files are unpacked once into a cache folder named by their content hash.

enum class PackOrigin { OVERRIDE, JAR }

interface BundledPacks {
    fun open(name: String): InputStream?

    companion object {
        val JAR: BundledPacks = object : BundledPacks {
            override fun open(name: String): InputStream? = BundledPacks::class.java.classLoader.getResourceAsStream("${PackFiles.RESOURCE_ROOT}/$name")
        }

        val NONE: BundledPacks = object : BundledPacks {
            override fun open(name: String): InputStream? = null
        }
    }
}

class PackSource private constructor(
    val overrideDir: Path?,
    private val resolved: Map<String, Pair<Path, PackOrigin>>,
    // So "missing" means missing from the jar too.
    private val bundledLooked: Boolean = false,
    val unpackFailedIn: Path? = null,
) {
    // A file the bundle doesn't carry is looked up in the override folder alone.
    fun file(name: String): Path? =
        resolved[name]?.first ?: overrideDir?.resolve(name)?.takeIf { Files.isRegularFile(it) }

    fun origin(name: String): PackOrigin? = resolved[name]?.second ?: if (overrideDir?.resolve(name)?.let { Files.isRegularFile(it) } == true) PackOrigin.OVERRIDE else null

    val missingFrom: String get() = if (bundledLooked) "the jar and $overrideDir" else "$overrideDir"

    fun note(name: String): String = if (origin(name) == PackOrigin.JAR) " (the copy bundled in the jar)" else ""

    companion object {
        fun ofDir(dir: Path): PackSource = PackSource(dir, emptyMap())

        // Never throws: a bundled file that can't be read or unpacked is left out, with the reason in [report].
        fun resolve(
            overrideDir: Path, bundled: BundledPacks, cacheRoot: Path, report: PackReport,
            names: List<String> = PackFiles.BUNDLED,
        ): PackSource {
            val found = LinkedHashMap<String, Pair<Path, PackOrigin>>()
            for (n in names) {
                val p = overrideDir.resolve(n)
                if (Files.isRegularFile(p)) found[n] = p to PackOrigin.OVERRIDE
            }
            val need = names.filter { it !in found }
            var failedIn: Path? = null
            if (need.isNotEmpty()) {
                try {
                    unpack(bundled, names, need, cacheRoot, report)?.also { dir -> for (n in need) if (Files.isRegularFile(dir.resolve(n))) found[n] = dir.resolve(n) to PackOrigin.JAR }
                } catch (e: Exception) {
                    // The exception's own message is often only the path (a file-system exception), so the class name says what went wrong.
                    report.error("ADS could not unpack its bundled data packs into $cacheRoot: ${e.javaClass.simpleName}: ${e.message ?: "no details"}. Check that this folder is writable and the disk is not full.")
                    failedIn = cacheRoot
                }
            }
            return PackSource(overrideDir, found, bundledLooked = bundled !== BundledPacks.NONE, unpackFailedIn = failedIn)
        }

        private fun unpack(bundled: BundledPacks, all: List<String>, need: List<String>, cacheRoot: Path, report: PackReport): Path? {
            // The folder's name is the hash of every bundled file (name, size, SHA-256), so a rebuilt pack gets a fresh folder.
            val sizes = HashMap<String, Long>()
            val hashes = HashMap<String, String>()
            val outer = MessageDigest.getInstance("SHA-256")
            for (n in all) {
                val jar = bundled === BundledPacks.JAR
                val (size, hex) = (if (jar) synchronized(jarDigests) { jarDigests[n] } else null)
                    ?: (bundled.open(n) ?: continue).use { digest(it) }.also { if (jar) synchronized(jarDigests) { jarDigests[n] = it } }
                sizes[n] = size
                hashes[n] = hex
                outer.update("$n\n$size\n$hex\n".toByteArray())
            }
            if (need.none { it in sizes }) return null
            val id = outer.digest().joinToString("") { "%02x".format(it) }.take(HASH_CHARS)
            val dir = cacheRoot.resolve(id)
            Files.createDirectories(dir)
            for (n in need) {
                val size = sizes[n] ?: continue
                val hex = hashes.getValue(n)
                val target = dir.resolve(n)
                if (isIntact(target, size, hex)) continue
                val tmp = Files.createTempFile(dir, n, ".part")
                try {
                    (bundled.open(n) ?: throw IOException("$n vanished from the jar")).use { Files.copy(it, tmp, StandardCopyOption.REPLACE_EXISTING) }
                    if (Files.size(tmp) != size) throw IOException("$n was unpacked with the wrong size")
                    place(tmp, target, size, hex)
                } finally { Files.deleteIfExists(tmp) }
            }
            removeOlder(cacheRoot, id, report)
            return dir
        }

        // A rename, not a replace-existing move, so another game unpacking the same jar never finds the file missing.
        // If it's refused but the file there is intact, another game got there first.
        private fun place(tmp: Path, target: Path, size: Long, sha256: String) {
            try {
                try { Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE) }
                catch (_: AtomicMoveNotSupportedException) { Files.move(tmp, target) }
            } catch (e: IOException) {
                if (!isIntact(target, size, sha256)) throw e
            }
        }

        // The size alone would keep a damaged file of the same length; hashing ~3.5 MB per load is cheap.
        private fun isIntact(file: Path, size: Long, sha256: String): Boolean = try {
            if (!Files.isRegularFile(file) || Files.size(file) != size) false
            else {
                val key = "$file|$sha256|${Files.getLastModifiedTime(file).toMillis()}"
                synchronized(intact) { key in intact } ||
                    (Files.newInputStream(file).use { digest(it) }.second == sha256).also { if (it) synchronized(intact) { intact += key } }
            }
        } catch (_: IOException) { false }

        // The jar can't change while the game runs, and an unpacked file only by a new write: each is hashed once per launch.
        private val jarDigests = HashMap<String, Pair<Long, String>>()
        private val intact = HashSet<String>()

        // Best effort: a folder another game still uses stays until it's free.
        private fun removeOlder(cacheRoot: Path, keep: String, report: PackReport) {
            try {
                Files.list(cacheRoot).use { s ->
                    for (d in s.toList()) {
                        val name = d.fileName.toString()
                        if (name == keep || !Files.isDirectory(d) || name.length != HASH_CHARS || !name.all { it in "0123456789abcdef" }) continue
                        try { d.toFile().deleteRecursively() } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) { report.info("Old unpacked data packs in $cacheRoot were not cleaned up: ${e.message}") }
        }

        private fun digest(input: InputStream): Pair<Long, String> {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(1 shl 16)
            var total = 0L
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n); total += n }
            return total to md.digest().joinToString("") { "%02x".format(it) }
        }

        private const val HASH_CHARS = 16
    }
}
