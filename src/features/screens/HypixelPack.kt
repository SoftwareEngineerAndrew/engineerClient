package adm.features.screens

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.server.packs.FilePackResources
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.PackSelectionConfig
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.repository.Pack
import net.minecraft.server.packs.repository.PackSource
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object HypixelPack {
    private val log = LoggerFactory.getLogger("ADM-HypixelPack")

    const val ICONS_PACK_ID = "adm_skyblock_icons"
    const val USER_PACK_FILENAME = "Hypixel SkyBlock.zip"

    private val http: HttpClient by lazy {
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(15))
            .build()
    }

    private val downloading = AtomicBoolean(false)

    @Volatile private var gameDir: Path? = null
    @Volatile private var userPackPath: Path? = null
    @Volatile private var iconsPackPath: Path? = null
    @Volatile private var hashPath: Path? = null

    // True whenever no active pack (other than our icons micro-pack) provides hypixel_skyblock models.
    @Volatile private var fallbackToVanilla = true

    fun init(dir: Path) {
        gameDir = dir
        val admDir = dir.resolve("adm")
        runCatching { Files.createDirectories(admDir) }
        val rpDir = dir.resolve("resourcepacks")
        runCatching { Files.createDirectories(rpDir) }

        val uPack = rpDir.resolve(USER_PACK_FILENAME)
        val iPack = admDir.resolve("hypixel-skyblock-icons.zip")
        val hFile = admDir.resolve("hypixel-skyblock.sha1")
        userPackPath = uPack
        iconsPackPath = iPack
        hashPath = hFile

        // Seed from existing resourcepacks/Hypixel SkyBlock.zip or MC's downloads cache if present.
        val needsIcons = !Files.isRegularFile(iPack) || iconsPackHasBrokenMap(iPack)
        if (needsIcons) {
            if (Files.isRegularFile(uPack)) {
                runCatching { extractIconsPack(uPack, iPack) }
            } else {
                val cached = findDownloadedHypixelPack(dir)
                if (cached != null) {
                    runCatching {
                        Files.copy(cached.first, uPack, StandardCopyOption.REPLACE_EXISTING)
                        extractIconsPack(uPack, iPack)
                        if (cached.second.isNotEmpty()) Files.writeString(hFile, cached.second, StandardCharsets.UTF_8)
                        log.info("Seeded {} and icons micro-pack from existing download cache", USER_PACK_FILENAME)
                    }
                }
            }
        }
    }

    private fun findDownloadedHypixelPack(dir: Path): Pair<Path, String>? {
        val dl = dir.resolve("downloads")
        if (!Files.isDirectory(dl)) return null
        return runCatching {
            Files.walk(dl, 3).use { stream ->
                val hit = stream.filter { candidate ->
                    Files.isRegularFile(candidate) &&
                        candidate.fileName.toString() != "log.json" &&
                        Files.size(candidate) > 100_000L &&
                        runCatching {
                            ZipFile(candidate.toFile()).use { zf ->
                                zf.getEntry("assets/minecraft/font/default.json") != null &&
                                    zf.getEntry("assets/hypixel_skyblock/textures/gui/stats.png") != null
                            }
                        }.getOrDefault(false)
                }.findFirst().orElse(null)
                hit?.let { Pair(it, it.fileName.toString()) }
            }
        }.getOrNull()
    }

    @JvmStatic
    fun fallsBackToVanilla(): Boolean = fallbackToVanilla

    @JvmStatic
    fun updateActiveState(packs: List<PackResources>) {
        var hasCustomModels = false
        for (pack in packs) {
            val id = pack.packId()
            if (id == ICONS_PACK_ID || id == "vanilla") continue
            if (id == "file/$USER_PACK_FILENAME") {
                hasCustomModels = true
                break
            }
            if ("hypixel_skyblock" in pack.getNamespaces(PackType.CLIENT_RESOURCES)) {
                hasCustomModels = true
                break
            }
        }
        fallbackToVanilla = !hasCustomModels
    }

    @JvmStatic
    fun buildIconsPack(): Pack? {
        val iPack = iconsPackPath ?: return null
        if (!Files.isRegularFile(iPack)) return null
        return runCatching {
            val loc = PackLocationInfo(
                ICONS_PACK_ID,
                Component.literal("Hypixel SkyBlock Icons"),
                PackSource.BUILT_IN,
                Optional.empty(),
            )
            val supplier = FilePackResources.FileResourcesSupplier(iPack)
            val sel = PackSelectionConfig(true, Pack.Position.BOTTOM, true)
            Pack.readMetaAndCreate(loc, supplier, PackType.CLIENT_RESOURCES, sel)
        }.onFailure {
            log.warn("Failed to build SkyBlock icons micro-pack", it)
        }.getOrNull()
    }

    @JvmStatic
    fun isHypixelPackUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase() ?: return false
        return host == "hypixel.net" || host.endsWith(".hypixel.net")
    }

    @JvmStatic
    fun onServerPush(url: String, hash: String) {
        val uPack = userPackPath ?: return
        val iPack = iconsPackPath ?: return
        val hFile = hashPath ?: return
        val normHash = hash.trim().lowercase()

        val savedHash = runCatching {
            if (Files.isRegularFile(hFile)) Files.readString(hFile, StandardCharsets.UTF_8).trim().lowercase() else ""
        }.getOrDefault("")

        if (normHash.isNotEmpty() && savedHash == normHash && Files.isRegularFile(uPack) && Files.isRegularFile(iPack)) {
            return
        }
        if (!downloading.compareAndSet(false, true)) return

        Thread({
            try {
                log.info("Downloading Hypixel pack in background -> resourcepacks/{}", USER_PACK_FILENAME)
                val req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("User-Agent", "Minecraft Java")
                    .GET()
                    .build()
                val tmp = uPack.resolveSibling("$USER_PACK_FILENAME.tmp")
                val resp = http.send(req, HttpResponse.BodyHandlers.ofFile(tmp))
                if (resp.statusCode() !in 200..299) {
                    runCatching { Files.deleteIfExists(tmp) }
                    log.warn("Hypixel pack download returned HTTP {}", resp.statusCode())
                    return@Thread
                }
                Files.move(tmp, uPack, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)

                val hadIcons = Files.isRegularFile(iPack)
                val oldIconsBytes = if (hadIcons) runCatching { Files.readAllBytes(iPack) }.getOrNull() else null
                extractIconsPack(uPack, iPack)
                val newIconsBytes = runCatching { Files.readAllBytes(iPack) }.getOrNull()
                if (normHash.isNotEmpty()) {
                    Files.writeString(hFile, normHash, StandardCharsets.UTF_8)
                }

                val iconsChanged = !hadIcons || oldIconsBytes == null || newIconsBytes == null || !oldIconsBytes.contentEquals(newIconsBytes)
                log.info("Updated {} (iconsChanged={})", USER_PACK_FILENAME, iconsChanged)

                if (iconsChanged || !fallbackToVanilla) {
                    val mc = Minecraft.getInstance()
                    mc.execute {
                        mc.reloadResourcePacks()
                    }
                }
            } catch (t: Throwable) {
                log.warn("Failed to update Hypixel SkyBlock pack", t)
            } finally {
                downloading.set(false)
            }
        }, "adm-hypixel-pack").apply { isDaemon = true; start() }
    }

    private fun extractIconsPack(sourceZip: Path, targetZip: Path) {
        val tmp = targetZip.resolveSibling(targetZip.fileName.toString() + ".tmp")
        val baos = ByteArrayOutputStream(64 * 1024)
        ZipFile(sourceZip.toFile()).use { src ->
            ZipOutputStream(baos).use { out ->
                val entries = src.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (e.isDirectory) continue
                    val name = e.name
                    if (!keepInIconsPack(name)) continue
                    val copy = ZipEntry(name)
                    copy.time = 0L // deterministic bytes for equality check
                    out.putNextEntry(copy)
                    src.getInputStream(e).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
        Files.write(tmp, baos.toByteArray())
        Files.move(tmp, targetZip, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun iconsPackHasBrokenMap(iPack: Path): Boolean = runCatching {
        ZipFile(iPack.toFile()).use { zf ->
            zf.getEntry("assets/hypixel_skyblock/font/map.json") != null
        }
    }.getOrDefault(false)

    private fun keepInIconsPack(name: String): Boolean =
        name == "pack.mcmeta" ||
            name == "assets/minecraft/font/default.json" ||
            (name.startsWith("assets/hypixel_skyblock/font/") && name != "assets/hypixel_skyblock/font/map.json") ||
            name.startsWith("assets/hypixel_skyblock/textures/gui/") ||
            name == "assets/hypixel_skyblock/sounds.json" ||
            name.startsWith("assets/hypixel_skyblock/sounds/")
}
