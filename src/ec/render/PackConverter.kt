package com.engineerclient.render

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

// Catharsis pack -> plain vanilla pack. Item model definitions keep only vanilla nodes.
object PackConverter {
    class Env(
        val version: (JsonObject) -> Boolean = { true },
        val mods: (String) -> Boolean = { false },
        val base: (ns: String, path: String) -> JsonElement? = { _, _ -> null },
    )

    class Stats {
        var items = 0
        var nodes = 0
        var conditions = 0
        var tints = 0
        var dropped = 0
        var copied = 0
        var skipped = 0
        var overlays = 0
    }

    class Result(val files: Map<String, ByteArray>, val stats: Stats)

    private const val CATS = "catharsis:"
    private const val META = "catharsis:pack/v1"
    private const val OVERLAYS = "fabric:overlays"
    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private val pretty = GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()
    private val itemFile = Regex("(^|.*/)assets/([^/]+)/items/(.+)\\.json")

    fun outName(name: String): String = name.removeSuffix(".cats.zip").removeSuffix(".zip").removeSuffix(".cats") + " (EC)"

    fun parse(bytes: ByteArray): JsonElement? = runCatching { JsonParser.parseString(String(bytes, Charsets.UTF_8).removePrefix("﻿")) }.getOrNull()

    private val catharsisDir = Regex("(.*/)?assets/[^/]+/catharsis/.*")

    // files only Catharsis reads
    fun catharsisOnly(path: String): Boolean =
        path == "config.catharsis.json" || path == "pack.cats" ||
            path.startsWith("assets/catharsis/") && '/' !in path.substringAfter("assets/catharsis/") ||
            catharsisDir.matches(path)

    fun convert(input: Map<String, ByteArray>, env: Env = Env()): Result {
        val stats = Stats()
        val meta = input["pack.mcmeta"]?.let(::parse) as? JsonObject ?: JsonObject()
        val cat = meta.getAsJsonObject(META)
        val packId = cat?.get("id")?.asString
        val config = (input["config.catharsis.json"]?.let(::parse) ?: cat?.get("config"))?.let(::configList)
        val defaults = defaults(config ?: JsonArray())
        val colors = colors(config ?: JsonArray())

        val applied = ArrayList<String>()
        val dropDirs = HashSet<String>()
        (meta.getAsJsonObject(OVERLAYS))?.let { ov ->
            val kept = JsonArray()
            for (e in ov.getAsJsonArray("entries") ?: JsonArray()) {
                val entry = e as? JsonObject ?: continue
                val dir = entry.get("directory")?.asString ?: continue
                val cond = entry.get("condition")
                if (cond == null || !hasCatharsis(cond)) { kept.add(entry); continue }
                dropDirs.add(dir)
                if (test(cond, packId, defaults, env)) applied.add(dir)
            }
            if (kept.isEmpty) meta.remove(OVERLAYS) else ov.add("entries", kept)
        }
        meta.remove(META)
        stats.overlays = applied.size

        val merged = LinkedHashMap<String, ByteArray>()
        for ((path, bytes) in input) {
            val top = path.substringBefore('/')
            if (path.contains('/') && top in dropDirs) continue
            merged[path] = bytes
        }
        for (dir in applied) {
            val prefix = "$dir/"
            for ((path, bytes) in input) if (path.startsWith(prefix)) merged[path.substring(prefix.length)] = bytes
        }

        val out = LinkedHashMap<String, ByteArray>()
        for ((path, bytes) in merged) {
            if (path == "pack.mcmeta") continue
            if (catharsisOnly(path)) { stats.skipped++; continue }
            val m = itemFile.matchEntire(path)
            if (m != null) {
                val json = parse(bytes) as? JsonObject
                if (json == null || !gson.toJson(json).contains(CATS)) { out[path] = bytes; stats.copied++; continue }
                val res = item(json, stats, colors) { env.base(m.groupValues[2], m.groupValues[3]) }
                if (res == null) stats.dropped++ else { out[path] = gson.toJson(res).toByteArray(); stats.items++ }
                continue
            }
            out[path] = bytes
            stats.copied++
        }
        if (input.containsKey("pack.mcmeta") || cat != null) out["pack.mcmeta"] = pretty.toJson(meta).toByteArray()
        return Result(out, stats)
    }

    private fun configList(e: JsonElement): JsonArray? = when (e) {
        is JsonArray -> e
        is JsonObject -> e.getAsJsonArray("config")
        else -> null
    }

    private fun options(list: JsonArray): List<JsonObject> = buildList {
        for (e in list) {
            val o = e as? JsonObject ?: continue
            if (o.get("type")?.asString == "tab") addAll(options(o.getAsJsonArray("options") ?: JsonArray())) else add(o)
        }
    }

    fun defaults(list: JsonArray): Map<String, JsonElement> {
        val out = HashMap<String, JsonElement>()
        for (o in options(list)) {
            val id = o.get("id")?.asString ?: continue
            when (o.get("type")?.asString) {
                "boolean" -> out[id] = JsonPrimitive(o.get("default")?.asBoolean ?: false)
                "dropdown" -> o.getAsJsonArray("options")?.map { it.asJsonObject }?.let { opts ->
                    (opts.firstOrNull { it.get("default")?.asBoolean == true } ?: opts.firstOrNull())?.get("value")?.let { out[id] = it }
                }
                "select" -> {
                    val sel = o.getAsJsonArray("options")?.map { it.asJsonObject }?.filter { it.get("selected")?.asBoolean == true }.orEmpty()
                    out[id] = if (o.get("single")?.asBoolean == true) JsonPrimitive(sel.firstOrNull()?.get("value")?.asString ?: "")
                    else JsonArray().also { a -> sel.forEach { a.add(it.get("value")) } }
                }
                "color" -> out[id] = JsonPrimitive(o.get("default")?.asInt ?: 0)
            }
        }
        return out
    }

    private fun colors(list: JsonArray): Map<String, Int> =
        options(list).filter { it.get("type")?.asString == "color" && it.has("id") }.associate { it.get("id").asString to (it.get("default")?.asInt ?: 0) }

    private fun hasCatharsis(e: JsonElement): Boolean = when (e) {
        is JsonObject -> e.get("condition")?.asString?.startsWith(CATS) == true || e.entrySet().any { hasCatharsis(it.value) }
        is JsonArray -> e.any(::hasCatharsis)
        else -> false
    }

    fun test(e: JsonElement, pack: String?, defaults: Map<String, JsonElement>, env: Env): Boolean {
        if (e is JsonArray) return e.all { test(it, pack, defaults, env) }
        val o = e as? JsonObject ?: return true
        fun values() = (o.get("values") as? JsonArray)?.toList().orEmpty()
        return when (o.get("condition")?.asString) {
            "catharsis:config" -> {
                if (pack != null && o.get("pack")?.asString != pack) return false
                when (val v = defaults[o.get("id")?.asString]) {
                    is JsonPrimitive if v.isBoolean -> v.asBoolean
                    is JsonPrimitive -> v.asString == o.get("value")?.asString
                    is JsonArray -> v.any { it.asString == o.get("value")?.asString }
                    else -> false
                }
            }
            "catharsis:version" -> runCatching { env.version(o) }.getOrDefault(true)
            "catharsis:skyblock" -> true
            "fabric:true" -> true
            "fabric:false" -> false
            "fabric:not" -> !test(o.get("value") ?: return true, pack, defaults, env)
            "fabric:and" -> values().all { test(it, pack, defaults, env) }
            "fabric:or" -> values().any { test(it, pack, defaults, env) }
            "fabric:all_mods_loaded" -> values().all { env.mods(it.asString) }
            "fabric:any_mods_loaded" -> values().any { env.mods(it.asString) }
            else -> true
        }
    }

    // null: drop the file so the Hypixel look shows
    fun item(json: JsonObject, stats: Stats, colors: Map<String, Int> = emptyMap(), base: () -> JsonElement? = { null }): JsonObject? {
        val model = json.get("model") ?: return null
        val out = Rewriter(stats, colors, base).node(model) ?: return null
        return json.deepCopy().also { it.add("model", out) }
    }

    private class Rewriter(val stats: Stats, val colors: Map<String, Int>, val base: () -> JsonElement?) {
        private var baseLoaded = false
        private var baseModel: JsonElement? = null

        private fun fallback(): JsonElement? {
            if (!baseLoaded) { baseLoaded = true; baseModel = base()?.let { node(it) } }
            return baseModel?.deepCopy()
        }

        private fun type(o: JsonObject) = o.get("type")?.asString?.let { if (':' in it) it else "minecraft:$it" }.orEmpty()
        private fun catharsis(o: JsonObject, key: String) = o.get(key)?.asString?.startsWith(CATS) == true

        fun node(e: JsonElement): JsonElement? {
            val o = e as? JsonObject ?: return e
            return when (val t = type(o)) {
                "catharsis:redirect", "catharsis:glint" -> { stats.nodes++; o.get("model")?.let(::node) }
                "minecraft:select" -> select(o)
                "minecraft:condition" -> condition(o)
                "minecraft:range_dispatch" -> range(o)
                "minecraft:composite" -> composite(o)
                "minecraft:model" -> model(o)
                "minecraft:special" -> if (o.getAsJsonObject("model")?.let { catharsis(it, "type") } == true) { stats.nodes++; null } else o.deepCopy()
                else -> if (t.startsWith(CATS)) { stats.nodes++; null } else o.deepCopy()
            }
        }

        private fun select(o: JsonObject): JsonElement? {
            val cases = o.getAsJsonArray("cases") ?: JsonArray()
            if (catharsis(o, "property")) {
                stats.conditions++
                return o.get("fallback")?.let(::node) ?: cases.firstOrNull()?.asJsonObject?.get("model")?.let(::node)
            }
            val kept = JsonArray()
            for (c in cases) {
                val co = c as? JsonObject ?: continue
                val m = co.get("model")?.let(::node) ?: continue
                kept.add(co.deepCopy().also { it.add("model", m) })
            }
            return withFallback(o, "cases", kept)
        }

        private fun range(o: JsonObject): JsonElement? {
            val entries = o.getAsJsonArray("entries") ?: JsonArray()
            if (catharsis(o, "property")) {
                stats.conditions++
                return o.get("fallback")?.let(::node) ?: entries.firstOrNull()?.asJsonObject?.get("model")?.let(::node)
            }
            val kept = JsonArray()
            for (c in entries) {
                val co = c as? JsonObject ?: continue
                val m = co.get("model")?.let(::node) ?: continue
                kept.add(co.deepCopy().also { it.add("model", m) })
            }
            return withFallback(o, "entries", kept)
        }

        private fun withFallback(o: JsonObject, key: String, kept: JsonArray): JsonElement? {
            val out = o.deepCopy()
            out.add(key, kept)
            if (o.has("fallback")) {
                val f = node(o.get("fallback")) ?: fallback() ?: return null
                if (kept.isEmpty) return f
                out.add("fallback", f)
            } else if (kept.isEmpty) return null
            return out
        }

        private fun condition(o: JsonObject): JsonElement? {
            if (catharsis(o, "property")) {
                stats.conditions++
                return o.get("on_false")?.let(::node)
            }
            val t = o.get("on_true")?.let(::node)
            val f = o.get("on_false")?.let(::node)
            if (t == null || f == null) return t ?: f
            return o.deepCopy().also { it.add("on_true", t); it.add("on_false", f) }
        }

        private fun composite(o: JsonObject): JsonElement? {
            val models = JsonArray()
            for (m in o.getAsJsonArray("models") ?: JsonArray()) node(m)?.let(models::add)
            if (models.isEmpty) return null
            return o.deepCopy().also { it.add("models", models) }
        }

        private fun model(o: JsonObject): JsonElement {
            val tints = o.getAsJsonArray("tints") ?: return o.deepCopy()
            val out = JsonArray()
            for (t in tints) out.add(tint(t))
            return o.deepCopy().also { it.add("tints", out) }
        }

        private fun tint(e: JsonElement): JsonElement {
            val o = e as? JsonObject ?: return e
            val t = o.get("type")?.asString ?: return o
            if (!t.startsWith(CATS)) return o
            stats.tints++
            if (t == "catharsis:redirect") o.get("source")?.let { return tint(it) }
            val color = if (t == "catharsis:config") colors[o.get("id")?.asString] ?: -1 else -1
            return JsonObject().also { it.addProperty("type", "minecraft:constant"); it.addProperty("value", color) }
        }
    }

    fun cats(data: ByteArray): Map<String, ByteArray> {
        var pos = 0
        fun u8() = data[pos++].toInt() and 0xFF
        fun u16() = (u8() shl 8) or u8()
        fun i32() = (u8() shl 24) or (u8() shl 16) or (u8() shl 8) or u8()
        class F(val path: String, val offset: Int, val size: Int, val gzip: Boolean)

        require(i32() == 0x43415453) { "not a .cats file" }
        require(u8() == 1) { "unsupported .cats version" }
        val files = ArrayList<F>()
        fun dir(prefix: String) {
            repeat(u16()) {
                val type = u8()
                val len = u8()
                val name = String(data, pos, len, Charsets.US_ASCII)
                pos += len
                require('/' !in name && '\\' !in name && name != ".." && name != ".") { "bad .cats entry $name" }
                when (type) {
                    0 -> {
                        val offset = i32()
                        val size = i32()
                        val comp = u8()
                        require(comp == 0xFF || comp == 0xFE) { "unknown .cats compression $comp" }
                        files.add(F(prefix + name, offset, size, comp == 0xFE))
                    }
                    1 -> dir("$prefix$name/")
                    else -> error("unknown .cats entry type $type")
                }
            }
        }
        dir("")
        val start = pos
        val out = LinkedHashMap<String, ByteArray>()
        for (f in files) {
            require(f.offset >= 0 && f.size >= 0 && start + f.offset + f.size <= data.size) { "bad .cats entry ${f.path}" }
            val raw = data.copyOfRange(start + f.offset, start + f.offset + f.size)
            out[f.path] = if (f.gzip) GZIPInputStream(ByteArrayInputStream(raw)).readAllBytes() else raw
        }
        return out
    }

    private fun safe(path: String) = path.split('/').none { it == ".." || it == "." } && !path.startsWith("/") && '\\' !in path

    fun zip(data: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(data)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory && safe(e.name)) out[e.name] = z.readAllBytes()
            }
        }
        // packs zipped with their folder inside
        if ("pack.mcmeta" !in out && "pack.cats" !in out) {
            val tops = out.keys.map { it.substringBefore('/') + "/" }.toSet()
            val top = tops.singleOrNull()
            if (top != null && (top + "pack.mcmeta" in out || top + "pack.cats" in out)) {
                return out.entries.associateTo(LinkedHashMap()) { it.key.removePrefix(top) to it.value }
            }
        }
        return out
    }

    fun load(path: Path): Map<String, ByteArray> {
        val files: Map<String, ByteArray> = when {
            Files.isDirectory(path) -> {
                val out = LinkedHashMap<String, ByteArray>()
                Files.walk(path).use { s ->
                    s.filter { Files.isRegularFile(it) }.sorted().forEach { out[path.relativize(it).toString().replace('\\', '/')] = Files.readAllBytes(it) }
                }
                out
            }
            path.fileName.toString().endsWith(".cats") -> return cats(Files.readAllBytes(path))
            else -> zip(Files.readAllBytes(path))
        }
        val inner = files["pack.cats"] ?: return files
        // the .cats copy wins over the zip's own pack.mcmeta / pack.png
        return LinkedHashMap(files).apply { remove("pack.cats"); putAll(cats(inner)) }
    }

    fun write(dir: Path, files: Map<String, ByteArray>) {
        for ((path, bytes) in files) {
            if (!safe(path)) continue
            val f = dir.resolve(path)
            Files.createDirectories(f.parent)
            Files.write(f, bytes)
        }
    }
}
