package com.adm.config

import com.adm.AdmMod; import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints.DungeonWaypoint; import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints.WaypointType
import com.adm.utils.Color; import com.adm.utils.modMessage; import com.adm.utils.network.WebUtils; import com.google.gson.*; import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers; import kotlinx.coroutines.launch; import kotlinx.coroutines.withContext
import net.minecraft.core.BlockPos; import net.minecraft.util.FileUtil; import net.minecraft.world.phys.AABB
import java.io.ByteArrayOutputStream; import java.io.File; import java.lang.reflect.Type; import java.nio.file.Files; import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream; import java.util.zip.GZIPOutputStream; import kotlin.io.encoding.Base64

private val packType = object : TypeToken<MutableMap<String, MutableList<DungeonWaypoint>>>() {}.type

object DungeonWaypointConfig {
    val gson: Gson = GsonBuilder().registerTypeAdapter(AABB::class.java, BoxAdapter).registerTypeAdapter(DungeonWaypoint::class.java, WaypointReader).registerTypeAdapter(BlockPos::class.java, PosAdapter).setPrettyPrinting().create()

    fun encodeWaypoints(waypoints: Map<String, List<DungeonWaypoint>>): String? = try {
        ByteArrayOutputStream().also { GZIPOutputStream(it).use { gz -> gz.write(gson.toJson(waypoints).toByteArray()) } }.let { Base64.encode(it.toByteArray()) }
    } catch (e: Exception) { e.printStackTrace(); null }

    suspend fun decodeWaypoints(source: String?, clipboard: String): MutableMap<String, MutableList<DungeonWaypoint>>? {
        val raw = (if (source == null) null else if (source.startsWith("https://")) WebUtils.fetchString(source).getOrNull() else source) ?: clipboard
        val input = raw.trim().trim { it == '\n' }
        return try { gson.fromJson(if (input.startsWith("{")) input else GZIPInputStream(Base64.decode(input).inputStream()).bufferedReader().use { it.readText() }, packType) } catch (_: Exception) { null }
    }

    private object WaypointReader : JsonDeserializer<DungeonWaypoint> {
        override fun deserialize(json: JsonElement, type: Type, context: JsonDeserializationContext): DungeonWaypoint {
            val o = json.asJsonObject; val pos = if (o.has("blockPos")) context.deserialize(o["blockPos"], BlockPos::class.java) else BlockPos(o["x"].asInt, o["y"].asInt, o["z"].asInt)
            val kind = o["type"]?.asString?.let { n -> WaypointType.entries.firstOrNull { it.name == n } } ?: WaypointType.SECRET.takeIf { o["secret"]?.asBoolean == true }
            return DungeonWaypoint(pos, context.deserialize(o["color"], Color::class.java), o["filled"].asBoolean, o["depth"].asBoolean, context.deserialize(o["aabb"], AABB::class.java), o["title"]?.asString?.ifBlank { null }, kind)
        }
    }

    private val boxKeys = arrayOf(arrayOf("minX", "minY", "minZ", "maxX", "maxY", "maxZ"), arrayOf("field_1323", "field_1322", "field_1321", "field_1320", "field_1325", "field_1324"), arrayOf("field_72340_a", "field_72338_b", "field_72339_c", "field_72336_d", "field_72337_e", "field_72334_f"))
    private object BoxAdapter : JsonSerializer<AABB>, JsonDeserializer<AABB> {
        override fun deserialize(json: JsonElement, type: Type, context: JsonDeserializationContext): AABB {
            val o = json.asJsonObject; val k = boxKeys.firstOrNull { o.has(it[0]) } ?: return AABB(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
            return AABB(o[k[0]].asDouble, o[k[1]].asDouble, o[k[2]].asDouble, o[k[3]].asDouble, o[k[4]].asDouble, o[k[5]].asDouble)
        }
        override fun serialize(src: AABB, type: Type?, context: JsonSerializationContext?) = JsonObject().apply { addProperty("minX", src.minX); addProperty("minY", src.minY); addProperty("minZ", src.minZ); addProperty("maxX", src.maxX); addProperty("maxY", src.maxY); addProperty("maxZ", src.maxZ) }
    }
    private object PosAdapter : JsonSerializer<BlockPos>, JsonDeserializer<BlockPos> {
        override fun serialize(src: BlockPos, type: Type, context: JsonSerializationContext) = JsonObject().apply { addProperty("x", src.x); addProperty("y", src.y); addProperty("z", src.z) }
        override fun deserialize(json: JsonElement, type: Type, context: JsonDeserializationContext): BlockPos {
            val o = json.asJsonObject; return when { o.has("field_11173") -> BlockPos(o["field_11175"].asInt, o["field_11174"].asInt, o["field_11173"].asInt); o.has("x") -> BlockPos(o["x"].asInt, o["y"].asInt, o["z"].asInt); else -> { AdmMod.logger.debug("Failed to deserialize BlockPos\n$json"); BlockPos(0, 0, 0) } }
        }
    }
}

object WaypointPackFileUtils {
    private val folder = File(AdmMod.configFile, "dungeon-waypoints").apply { mkdirs() }; internal val io = Dispatchers.IO.limitedParallelism(1)
    init { if (packNames().isEmpty()) runCatching { val legacy = File(AdmMod.configFile, "dungeon-waypoint-config.json"); file("default").writeText(if (legacy.exists()) legacy.readText() else DungeonWaypointConfig.gson.toJson(LinkedHashMap<String, Any>())) }.onFailure { it.printStackTrace() } }
    private fun file(name: String) = File(folder, "$name.json")
    fun packNames(): List<String> = folder.listFiles()?.mapNotNull { if (it.extension == "json") it.nameWithoutExtension else null }?.sorted().orEmpty()
    internal fun stamp(selected: List<String>): List<Long> = buildList(selected.size * 2 + 1) { add(packNames().hashCode().toLong()); for (id in selected) file(id).let { add(it.lastModified()); add(it.length()) } }

    internal fun read(name: String): MutableMap<String, MutableList<DungeonWaypoint>> = try {
        val f = file(name); (if (f.exists()) DungeonWaypointConfig.gson.fromJson<MutableMap<String, MutableList<DungeonWaypoint>>>(f.readText(), packType) else null) ?: LinkedHashMap()
    } catch (e: Exception) {
        e.printStackTrace(); if (runCatching { Files.move(file(name).toPath(), File(folder, "$name.json.corrupt").toPath(), StandardCopyOption.REPLACE_EXISTING) }.isSuccess) modMessage("§cPack '$name' could not be read, saved it as $name.json.corrupt"); LinkedHashMap()
    }
    internal fun write(name: String, waypoints: Map<String, List<DungeonWaypoint>>) = try { atomicWriteText(file(name), DungeonWaypointConfig.gson.toJson(waypoints)) } catch (e: Exception) { e.printStackTrace() }
    internal fun saveLater(name: String, waypoints: Map<String, List<DungeonWaypoint>>) { AdmMod.scope.launch(io) { write(name, waypoints) } }

    suspend fun create(name: String): Boolean = withContext(io) { val f = file(name); when { !isValidName(name) -> refuse("Invalid pack name!"); f.exists() -> refuse("Pack '$name' already exists!"); else -> act("Created new pack: $name", "Failed to create pack!") { f.writeText(DungeonWaypointConfig.gson.toJson(LinkedHashMap<String, Any>())) } } }
    suspend fun delete(name: String): Boolean = withContext(io) { val f = file(name); if (!f.exists()) refuse("Pack '$name' does not exist!") else act("Deleted pack: $name", "Failed to delete pack!") { check(f.delete()) } }
    suspend fun rename(from: String, to: String): Boolean = withContext(io) { val s = file(from); val t = file(to); when { !isValidName(to) -> refuse("Invalid pack name!"); !s.exists() -> refuse("Pack '$from' does not exist!"); t.exists() -> refuse("Pack '$to' already exists!"); else -> act("Renamed pack from '$from' to '$to'", "Failed to rename pack!") { check(s.renameTo(t)) } } }
    private fun refuse(message: String): Boolean { modMessage("§c$message"); return false }
    private inline fun act(done: String, failed: String, block: () -> Unit): Boolean = try { block(); modMessage("§a$done"); true } catch (e: Exception) { e.printStackTrace(); refuse(failed) }
    private fun isValidName(name: String) = name.isNotBlank() && FileUtil.sanitizeName(name) == name && FileUtil.isPathPartPortable(name)
}

internal class PackSelection(val selected: List<String>, val edit: String)
internal fun settlePackSelection(selected: List<String>, edit: String, available: List<String>): PackSelection {
    if (available.isEmpty()) return PackSelection(emptyList(), ""); val kept = ArrayList<String>(selected.size + 1)
    for (raw in selected) raw.trim().takeIf { it.isNotEmpty() && it in available && it !in kept }?.let(kept::add)
    val editId = when { edit in available -> edit; kept.isNotEmpty() -> kept[0]; else -> available[0] }
    if (editId !in kept) kept.add(editId); return PackSelection(kept, editId)
}
