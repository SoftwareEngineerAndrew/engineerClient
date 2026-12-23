package adm.kit

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.fabricmc.loader.api.FabricLoader
import org.slf4j.LoggerFactory
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Settings {
    private val log = LoggerFactory.getLogger("adm-config")
    val configDir: Path by lazy {
        runCatching { FabricLoader.getInstance().configDir }.getOrElse { Path.of("config") }
    }
    private val file: Path by lazy { configDir.resolve("adm.json") }
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "adm-config-io").apply { isDaemon = true }
    }
    private val lock = Any()
    private var features = emptyList<Feature>()
    private var loaded = false

    @Volatile var version = 0
        private set

    fun touch() { version++ }

    val ui = JsonObject()

    fun load(list: List<Feature>) {
        val root = readRoot()
        ui.entrySet().clear()
        root?.getAsJsonObject("_ui")?.entrySet()?.forEach { (k, v) -> ui.add(k, v.deepCopy()) }
        for (f in list) {
            val o = root?.getAsJsonObject(f.id) ?: continue
            o.get("on")?.takeIf { it.isJsonPrimitive }?.let { f.enabled = it.asBoolean }
            for ((k, s) in f.settings) {
                o.get(k)?.let { elem ->
                    runCatching { read(s, elem) }.onFailure { log.warn("bad setting {}.{}", f.id, k) }
                }
            }
        }
        features = list
        HudEngine.loadFrom(root)
        loaded = true
        touch()
        Bus.rebuild()
    }

    fun save() {
        if (!loaded) return
        val snap = JsonObject()
        snap.add("_ui", ui.deepCopy())
        HudEngine.saveTo(snap)
        for (f in features) {
            snap.add(f.id, JsonObject().apply {
                addProperty("on", f.enabled)
                for ((k, s) in f.settings) add(k, gson.toJsonTree(s.value))
            })
        }
        io.execute {
            synchronized(lock) {
                try {
                    val merged = readRoot() ?: JsonObject()
                    for ((k, v) in snap.entrySet()) {
                        if (k == "_ui" || k == "_huds") {
                            merged.add(k, v)
                        } else {
                            val dst = merged.getAsJsonObject(k) ?: JsonObject().also { merged.add(k, it) }
                            for ((sk, sv) in v.asJsonObject.entrySet()) dst.add(sk, sv)
                        }
                    }
                    writeAtomic(gson.toJson(merged))
                } catch (e: Exception) {
                    log.error("config save failed", e)
                }
            }
        }
    }

    fun flush(timeoutMs: Long = 2_000L) {
        if (!loaded) return
        runCatching { io.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    private fun readRoot(): JsonObject? {
        if (!Files.isRegularFile(file)) return null
        val text = runCatching { Files.readString(file) }.getOrNull() ?: return null
        if (text.isBlank()) return null
        return try {
            JsonParser.parseString(text).asJsonObject
        } catch (e: Exception) {
            log.error("broken config, backing up", e)
            runCatching {
                Files.copy(file, file.resolveSibling(file.fileName.toString() + ".broken"), StandardCopyOption.REPLACE_EXISTING)
            }
            null
        }
    }

    private fun writeAtomic(text: String) {
        Files.createDirectories(file.parent)
        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
        Files.writeString(tmp, text)
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> read(s: Setting<T>, e: JsonElement) {
        when (s) {
            is Num -> {
                val v = e.asDouble
                s.value = s.snap(v)
            }
            is Pick -> {
                val v = e.asDouble
                s.read(v.toString())?.let { s.value = it }
            }
            is Colour -> {
                val v = if (e.isJsonPrimitive && e.asJsonPrimitive.isString) s.read(e.asString) else e.asInt
                if (v != null) s.value = v
            }
            else -> {
                val v = gson.fromJson(e, s.default.javaClass) ?: return
                if (s.options.isNotEmpty() && v.toString() !in s.options) return
                s.value = v
            }
        }
    }
}
