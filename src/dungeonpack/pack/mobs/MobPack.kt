package com.engineerclient.dungeonpack.pack.mobs

import com.engineerclient.dungeonpack.pack.*
import com.engineerclient.dungeonpack.pack.rooms.checkHeader
import com.google.gson.JsonObject
import java.nio.file.Files
import java.nio.file.Path

data class MobSkin(val id: String, val value: String?, val signature: String?, val slim: Boolean = false, val variants: List<MobSkin> = emptyList())
data class MobTag(val idOffset: Int, val dy: Double, val head: String, val nameColor: String, val bold: Boolean, val modSplit: Boolean = false)
data class MobWake(val radius: Double, val trigger: String)
data class MobEquipment(val mainhand: String?, val mainhandName: String?, val feet: String?)
class MobArchetype(
    val index: Int, val id: String, val name: String, val cls: String, val entity: String, val disguise: Boolean,
    val skin: MobSkin?, val bodyName: String?, val equipment: MobEquipment?, val hp: Map<String, Long>, val star: Boolean,
    val tag: MobTag?, val movement: String, val wake: MobWake?, val modifierWeights: Map<String, Double>?, val seen: Map<String, Int>,
)
data class MobModifier(
    val id: String, val weight: Map<String, Double?>, val hpFactor: Double, val nameColor: String?, val hpColor: String?,
    val headReset: Boolean = true, val hpColorHurt: String? = null, val hpThreshold: Double? = null,
)
class HpScaleTable(val n: Int, val values: DoubleArray, val counts: IntArray)
data class CountStats(val mean: Double, val p50: Double, val p90: Double, val max: Double, val hist: Map<Int, Int>)
data class MobCell(val x: Int, val y: Int, val z: Int, val arch: Int, val star: Boolean, val occ: Int)
data class MobSpawn(val x: Int, val y: Int, val z: Int, val arch: Int, val star: Boolean)
class MobLayout(val src: String, val fl: String, val mobs: List<MobSpawn>)
class RoomMobs(
    val name: String, val designs: List<String>, val clear: String, val visitsAdr: Int, val visitsCd: Int,
    val starred: CountStats?, val unstarred: CountStats?, val cells: List<MobCell>, val layouts: List<MobLayout>,
    val aliases: List<String> = emptyList(), val type: String? = null,
) { val visits: Int get() = visitsAdr + visitsCd }
data class Miniboss(val room: String, val arch: Int, val cell: Pos?, val src: String?, val hpFactor: Double?, val loop: List<Pos>?)
class MeleeTable(val n: Int, val perMinute: Double, val quantiles: java.util.SortedMap<Double, Double>, val atoms: List<Atom>, val provisional: Boolean) {
    data class Atom(val value: Double, val p: Double)
}
data class HitQuantiles(val n: Int, val p10: Double, val p50: Double, val p90: Double)
class PlayerDamageTable(
    val unit: String?, val immunityTicks: Int, val melee: Map<String, MeleeTable>,
    val meleeByArchetype: Map<String, Map<String, HitQuantiles>>, val projectile: Map<String, HitQuantiles>,
)

class MobPack internal constructor(
    val version: Int, val archetypes: List<MobArchetype>, val modifiers: List<MobModifier>,
    val hpScale: Map<String, HpScaleTable>, val rooms: List<RoomMobs>, val minibosses: List<Miniboss>,
    val playerDamage: PlayerDamageTable?, val gaps: List<String>,
) {
    private val byArchetypeName = archetypes.associateBy { it.name }
    private val byRoomName = rooms.associateBy { it.name }
    private val byNormRoomName = rooms.associateBy { norm(it.name) }
    private val byRoomAlias: Map<String, RoomMobs> = buildMap { for (r in rooms) for (a in r.aliases) putIfAbsent(a.replace("\u200B", ""), r) }

    fun archetype(index: Int): MobArchetype? = archetypes.getOrNull(index)
    fun byName(name: String): MobArchetype? = byArchetypeName[name]
    fun room(name: String, aliasOf: ((String) -> String?)? = null): RoomMobs? {
        val n = name.replace("​", "")
        byRoomName[n]?.let { return it }
        byRoomAlias[n]?.let { return it }
        aliasOf?.invoke(n)?.let { a -> byRoomName[a]?.let { return it }; byRoomAlias[a]?.let { return it }; byNormRoomName[norm(a)]?.let { return it } }
        return byNormRoomName[norm(n)]
    }

    companion object {
        const val FORMAT = "ads-mobs"
        const val SUPPORTED_VERSION = 1
        fun norm(n: String): String = n.replace("​", "").replace(" ", "_").replace("-", "_")
        fun load(dir: Path, report: PackReport = PackReport()): MobPack? = load(PackSource.ofDir(dir), report)
        fun load(source: PackSource, report: PackReport = PackReport()): MobPack? {
            val path = source.file(PackFiles.MOBS) ?: run { report.error("The mob tables ${PackFiles.MOBS} are missing from ${source.missingFrom}."); return null }
            val root = try { Files.newInputStream(path).use { readGzipJson(it) } } catch (e: Exception) {
                report.error("The mob tables ${PackFiles.MOBS} are unreadable${source.note(PackFiles.MOBS)}: ${e.message}"); return null
            }
            return fromJson(root, report)
        }

        fun fromJson(root: JsonObject, report: PackReport = PackReport()): MobPack? {
            if (!checkHeader(root, FORMAT, SUPPORTED_VERSION, PackFiles.MOBS, report)) return null
            val archetypes = root.arr("archetypes").objects().mapIndexed { i, a ->
                try { parseArchetype(i, a) } catch (e: Exception) {
                    report.warn("Mob archetype #$i was skipped (${a.str("id") ?: "no id"}): ${e.message}")
                    MobArchetype(i, a.str("id") ?: "broken_$i", a.str("name") ?: "?", "special", "minecraft:zombie", false, null, null, null, emptyMap(), false, null, "static", null, null, emptyMap())
                }
            }
            val modifiers = root.arr("modifiers").objects().map { m ->
                MobModifier(m.str("id") ?: "", m.obj("weight")?.entrySet()?.associate { (k, v) -> k to v.asDoubleOrNull() }.orEmpty(),
                    m.dbl("hpFactor") ?: 1.0, m.str("nameColor"), m.str("hpColor"), m.bool("headReset") ?: true, m.str("hpColorHurt"), m.dbl("hpThreshold"))
            }
            val hpScale = buildMap {
                root.obj("hpScale")?.entrySet()?.forEach { (k, v) ->
                    val o = v.asObj() ?: return@forEach
                    val values = o.arr("values").doubles(); val counts = o.arr("counts").ints()
                    if (values.isNotEmpty() && values.size == counts.size) put(k, HpScaleTable(o.int("n") ?: counts.sum(), values, counts))
                }
            }
            val rooms = root.arr("rooms").objects().mapNotNull { r ->
                try { parseRoom(r, archetypes.size) } catch (e: Exception) { report.warn("Mob data of room ${r.str("name") ?: "?"} was skipped: ${e.message}"); null }
            }
            val minibosses = root.arr("minibosses").objects().mapNotNull { m ->
                Miniboss(m.str("room") ?: return@mapNotNull null, m.int("arch") ?: return@mapNotNull null, m.get("cell").asPos(), m.str("src"), m.dbl("hpFactor"),
                    m.arr("loop")?.mapNotNull { it.asPos() })
            }
            if (archetypes.isEmpty()) report.warn("The mob tables have no archetypes.")
            return MobPack(root.int("version") ?: 1, archetypes, modifiers, hpScale, rooms, minibosses, root.obj("playerDamage")?.let(::parseDamage), root.arr("gaps").strings())
        }

        private inline fun <V> JsonObject?.mapVals(fn: (com.google.gson.JsonElement) -> V?): Map<String, V> =
            this?.entrySet()?.mapNotNull { (k, v) -> fn(v)?.let { k to it } }?.toMap().orEmpty()

        private fun parseArchetype(index: Int, a: JsonObject): MobArchetype {
            val id = a.str("id") ?: throw PackFormatException("no id")
            return MobArchetype(
                index = index, id = id, name = a.str("name") ?: id, cls = a.str("cls") ?: "clear",
                entity = a.str("entity") ?: "minecraft:zombie", disguise = a.bool("disguise") ?: false,
                skin = a.obj("skin")?.let { parseSkin(it, true) }, bodyName = a.str("bodyName"),
                equipment = a.obj("equipment")?.let { MobEquipment(it.str("mainhand"), it.str("mainhandName"), it.str("feet")) },
                hp = a.obj("hp").mapVals { it.asLongOrNull() }, star = a.bool("star") ?: true,
                tag = a.obj("tag")?.let { MobTag(it.int("idOffset") ?: 1, it.dbl("dy") ?: 2.09, it.str("head") ?: "", it.str("nameColor") ?: "§c", it.bool("bold") ?: false, it.bool("modSplit") ?: false) },
                movement = a.str("movement") ?: "static",
                wake = a.obj("wake")?.let { MobWake(it.dbl("radius") ?: 5.0, it.str("trigger") ?: "player-body") },
                modifierWeights = a.obj("modifierWeights")?.let { it.mapVals { v -> v.asDoubleOrNull() } },
                seen = a.obj("seen").mapVals { it.asIntOrNull() },
            )
        }

        private fun parseSkin(s: JsonObject, withVariants: Boolean): MobSkin {
            val value = s.str("value")
            val slim = value?.let { try { String(java.util.Base64.getDecoder().decode(it), Charsets.UTF_8).contains("\"slim\"") } catch (_: Exception) { false } } ?: false
            val variants = if (withVariants) s.arr("variants").objects().map { parseSkin(it, false) } else emptyList()
            return MobSkin(s.str("id") ?: "", value, s.str("signature"), slim, variants)
        }

        private fun stats(o: JsonObject?): CountStats? = o?.let {
            CountStats(it.dbl("mean") ?: 0.0, it.dbl("p50") ?: 0.0, it.dbl("p90") ?: 0.0, it.dbl("max") ?: 0.0,
                it.obj("hist")?.entrySet()?.mapNotNull { (k, v) -> k.toIntOrNull()?.let { kk -> v.asIntOrNull()?.let { kk to it } } }?.toMap().orEmpty())
        }

        private fun parseRoom(r: JsonObject, archetypeCount: Int): RoomMobs {
            val name = (r.str("name") ?: throw PackFormatException("no name")).replace("​", "")
            fun <T> mobArr(a: com.google.gson.JsonArray?, min: Int, mk: (Int, Int, Int, Int, Boolean, com.google.gson.JsonArray) -> T): List<T> = a?.mapNotNull { e ->
                val arr = e.asArr()?.takeIf { it.size() >= min } ?: return@mapNotNull null
                val arch = arr[3].asIntOrNull()?.takeIf { it in 0 until archetypeCount } ?: return@mapNotNull null
                mk(arr[0].asIntOrNull() ?: return@mapNotNull null, arr[1].asIntOrNull() ?: return@mapNotNull null, arr[2].asIntOrNull() ?: return@mapNotNull null, arch, (arr[4].asIntOrNull() ?: 0) != 0, arr)
            }.orEmpty()
            val cells = mobArr(r.arr("cells"), 6) { x, y, z, arch, star, a -> MobCell(x, y, z, arch, star, a[5].asIntOrNull() ?: 1) }
            val layouts = r.arr("layouts").objects().map { l ->
                MobLayout(l.str("src") ?: "adr", l.str("fl") ?: "?", mobArr(l.arr("m"), 5) { x, y, z, arch, star, _ -> MobSpawn(x, y, z, arch, star) })
            }
            val visits = r.obj("visits")
            return RoomMobs(name, r.arr("designs").strings(), r.str("clear") ?: "none", visits?.int("adr") ?: 0, visits?.int("cd") ?: 0,
                stats(r.obj("starred")), stats(r.obj("unstarred")), cells, layouts, r.arr("aliases").strings().map { it.replace("\u200B", "") }, r.str("type"))
        }

        private fun hit(o: JsonObject?): HitQuantiles? = o?.let { HitQuantiles(it.int("n") ?: 0, it.dbl("p10") ?: 0.0, it.dbl("p50") ?: 0.0, it.dbl("p90") ?: 0.0) }

        private fun parseDamage(o: JsonObject): PlayerDamageTable {
            val melee = o.obj("melee").mapVals { v ->
                v.asObj()?.let { m ->
                    val q = java.util.TreeMap<Double, Double>()
                    m.obj("quantiles")?.entrySet()?.forEach { (k, qv) -> val kk = k.toDoubleOrNull(); val vv = qv.asDoubleOrNull(); if (kk != null && vv != null) q[kk] = vv }
                    MeleeTable(m.int("n") ?: 0, m.dbl("perMinute") ?: 0.0, q,
                        m.arr("atoms").objects().mapNotNull { a -> MeleeTable.Atom(a.dbl("value") ?: return@mapNotNull null, a.dbl("p") ?: return@mapNotNull null) },
                        m.bool("provisional") ?: false)
                }
            }
            val byArch = o.obj("meleeByArchetype").mapVals { v -> v.asObj()?.mapVals { hit(it.asObj()) } }
            return PlayerDamageTable(o.str("unit"), o.int("immunityTicks") ?: 10, melee, byArch, o.obj("projectile").mapVals { hit(it.asObj()) })
        }
    }
}
