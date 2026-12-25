package com.engineerclient.render

import com.google.gson.JsonParser
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.server.packs.FilePackResources
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackSelectionConfig
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.repository.Pack
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.util.Util
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.Locale
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

// Port of PackDisabler's HypixelPackLoader (CC0, github.com/Noamm9/PackDisabler): Hypixel's SkyBlock pack is a local pack
// (just above vanilla, below user packs) and the server's push is answered as loaded, skipping the download + resource reload.
// HypixelPackSourceMixin adds the source, ServerPackMixin intercepts the push.
object HypixelPack {
    const val ID = "hypixel_skyblock"
    private const val API = "https://api.hypixel.net/v2/resources/packs"
    // 26.3 client resource pack format, as Hypixel's API lists it
    const val FORMAT = "97"
    private val logger = LoggerFactory.getLogger("engineerclient")

    private val dir: Path by lazy { Files.createDirectories(FabricLoader.getInstance().configDir.resolve("engineerclient").resolve("hypixel_pack")) }
    private val http by lazy { HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build() }

    @Volatile var path: Path? = null
        private set
    // answered a push this connection: keep the pack while connected even if Pack Disabler is turned off
    @Volatile private var served = false
    private val started = AtomicBoolean()

    enum class Push { VANILLA, LOADED, RELOAD }

    fun skyblockUrl(url: String): Boolean {
        val host = runCatching { URI(url).host }.getOrNull() ?: return false
        return (host == "hypixel.net" || host.endsWith(".hypixel.net")) && "SkyBlock" in url
    }

    // also guards the cache file name, which comes from the server
    fun validHash(hash: String) = hash.length == 40 && hash.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    fun file(hash: String) = "${hash.lowercase(Locale.ROOT)}.zip"

    // no local pack yet (first start, offline) -> vanilla downloads it this time
    fun decide(url: String, hash: String, active: Boolean, current: Path?): Push = when {
        !active || current == null || !skyblockUrl(url) || !validHash(hash) -> Push.VANILLA
        current.name == file(hash) -> Push.LOADED
        else -> Push.RELOAD
    }

    fun info(json: String, format: String = FORMAT): Pair<String, String> {
        val pack = JsonParser.parseString(json).asJsonObject.getAsJsonArray("packs").map { it.asJsonObject }
            .first { it.get("id")?.asString == "SkyBlock" }
        val versions = pack.getAsJsonArray("versions").map { it.asJsonObject }
        val v = versions.firstOrNull { it.get("packFormat")?.asString == format }
            ?: error("No SkyBlock pack with format $format, available: ${versions.map { it.get("packFormat") }}")
        return v.get("url").asString to v.get("hash").asString.lowercase(Locale.ROOT)
    }

    // newest cached zip; older zips and partial downloads deleted
    fun cleanup(dir: Path): Path? {
        val zips = dir.listDirectoryEntries("*.zip")
        val keep = zips.maxByOrNull { it.getLastModifiedTime() }
        for (p in dir.listDirectoryEntries("*.{zip,tmp}")) if (p != keep) runCatching { Files.deleteIfExists(p) }
            .onFailure { logger.warn("[ec] Hypixel pack: failed to delete ${p.name}", it) }
        return keep
    }

    // RepositorySource (HypixelPackSourceMixin), runs on every PackRepository reload
    @JvmStatic
    fun loadPacks(add: Consumer<Pack>) {
        if (!PackDisabler.active && !served) return
        start()
        val p = path ?: return
        val pack = Pack.readMetaAndCreate(
            PackLocationInfo(ID, Component.literal("Hypixel SkyBlock (Pack Disabler)"), PackSource.BUILT_IN, Optional.empty()),
            FilePackResources.FileResourcesSupplier(p), PackType.CLIENT_RESOURCES, PackSelectionConfig(true, Pack.Position.BOTTOM, true),
        )
        if (pack != null) add.accept(pack) else logger.warn("[ec] Hypixel pack: failed to read pack metadata for ${p.name}")
    }

    // ServerPackMixin, render thread; true = answered here, vanilla skipped
    @JvmStatic
    fun push(url: String, hash: String): Boolean {
        val d = decide(url, hash, PackDisabler.active, path)
        if (d == Push.VANILLA) return false
        served = true
        logger.info("[ec] Hypixel pack: server pack $url ${if (d == Push.LOADED) "is the loaded one, no reload" else "is new, updating"}")
        if (d == Push.RELOAD) update("download") { download(url, hash.lowercase(Locale.ROOT)) }
        return true
    }

    // vanilla drops server packs on disconnect; do the same if the pack only stayed for this connection
    fun left() {
        if (!served) return
        served = false
        if (!PackDisabler.active) Minecraft.getInstance().let { mc -> mc.execute { mc.reloadResourcePacks() } }
    }

    private fun start() {
        if (!started.compareAndSet(false, true)) return
        path = runCatching { cleanup(dir) }.onFailure { logger.warn("[ec] Hypixel pack: cache unreadable", it) }.getOrNull()
        logger.info("[ec] Hypixel pack: cached ${path?.name ?: "none"}")
        update("fetch") { info(fetch(API).decodeToString()).let { (url, hash) -> download(url, hash) } }
    }

    // network off the render thread, one at a time; failure keeps the current pack
    private fun update(what: String, get: () -> Path) = Util.ioPool().execute {
        synchronized(this) {
            val next = try { get() } catch (e: Exception) {
                logger.warn("[ec] Hypixel pack: $what failed, keeping ${path?.name ?: "none"}", e)
                return@execute
            }
            if (next == path) return@execute
            path = next
            logger.info("[ec] Hypixel pack: now using ${next.name}")
            if (PackDisabler.active || served) Minecraft.getInstance().let { mc -> mc.execute { mc.reloadResourcePacks() } }
        }
    }

    private fun download(url: String, hash: String): Path {
        require(validHash(hash)) { "Bad hash $hash" }
        val target = dir.resolve(file(hash))
        if (Files.exists(target)) return target
        val t = System.currentTimeMillis()
        val body = fetch(url)
        check(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(body)) == hash) { "Does not match hash $hash" }
        val tmp = target.resolveSibling("${target.name}.tmp")
        Files.write(tmp, body)
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        logger.info("[ec] Hypixel pack: downloaded ${target.name} in ${System.currentTimeMillis() - t}ms (${body.size / 1024 / 1024} MB)")
        return target
    }

    private fun fetch(url: String): ByteArray {
        val req = HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "Minecraft Java")
            .version(HttpClient.Version.HTTP_1_1).timeout(Duration.ofSeconds(10)).GET().build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        check(res.statusCode() in 200..299) { "$url returned status ${res.statusCode()}" }
        return res.body()
    }
}
