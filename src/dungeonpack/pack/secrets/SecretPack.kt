package com.engineerclient.dungeonpack.pack.secrets

import com.engineerclient.dungeonpack.pack.*
import com.google.gson.JsonObject
import java.io.InputStream

// ads-handoffs results/secrets.md §1: at Mort line, room discovery, approach, Redstone Key socket use
enum class SecretSpawn { START, DISCOVERY, APPROACH, USE }

// names per research: chest lockedChest essence item bat key (key = Redstone Key, counted on socket use)
enum class SecretType(val word: String) {
    CHEST("chest"), LOCKED_CHEST("lockedChest"), ESSENCE("essence"), ITEM("item"), BAT("bat"), KEY("key");

    companion object { fun of(w: String?): SecretType? = entries.firstOrNull { it.word == w } }
}

// one secret site, canonical frame (abs y). was = rooms pack spot if elsewhere (block baked there must go too).
// radius = approach sphere from block min corner; lever unlocks locked chest; facings (chest) / turns (skull) = world value per room rotation
class SecretSite(
    val id: String, val type: SecretType, val pos: Pos, val spawn: SecretSpawn, val radius: Double?, val was: Pos?, val lever: Pos?,
    val facings: List<String>?, val turns: List<Int>?,
)

// worldStates per room rotation; Hypixel levers mostly keep one world facing
class SecretLever(val pos: Pos, val worldStates: List<String>)

// site = key secret id; skull at one of skulls (random per run) w/ world rotations; socket = redstone block used on;
// head "top" (floor head on socket) | "face" (wall head on clicked face); cells = canonical states the use changes
class KeyRoom(val site: String, val skulls: List<Pair<Pos, List<Int>>>, val socket: Pos, val head: String, val cells: List<Pair<Pos, String>>)

// max = printed max (actionbar N/M)
class DesignSecrets(val max: Int, val sites: List<SecretSite>, val levers: List<SecretLever>, val key: KeyRoom?)

// secrets.json.gz, built by ads-handoffs scripts/secrets/pack.cjs from results/secrets-sites.json, secrets-facing.json,
// secret-item-stacks.json. items = (name, share) pool drawn per spawn (results §3); stacks = Hypixel floor stack as MC item JSON
class SecretPack(
    val designs: Map<String, DesignSecrets>,
    val items: List<Pair<String, Double>>,
    val stacks: Map<String, JsonObject>,
    val checkEvery: Int,
) {
    fun design(id: String): DesignSecrets? = designs[id]

    companion object {
        const val FORMAT = "ads-secrets"
        const val VERSION = 2
        private const val PATH = "/assets/engineerclient/dungeonpack/packs/secrets.json.gz"

        @Volatile private var loaded: SecretPack? = null

        // read on first use, kept until release()
        val bundled: SecretPack get() = loaded ?: synchronized(this) { loaded ?: SecretPack::class.java.getResourceAsStream(PATH)!!.use { parse(it) }.also { loaded = it } }

        fun release() { loaded = null }

        fun parse(stream: InputStream): SecretPack = parse(readGzipJson(stream))

        private fun ints(o: JsonObject, k: String): List<Int>? = o.arr(k)?.mapNotNull { it.asIntOrNull() }?.takeIf { it.size == 4 }

        fun parse(root: JsonObject): SecretPack {
            if (root.str("format") != FORMAT || root.int("version") != VERSION) throw PackFormatException("not an $FORMAT $VERSION pack")
            val designs = root.obj("designs")?.entrySet()?.associate { (id, v) ->
                val o = v.asObj() ?: throw PackFormatException("$id is not an object")
                id to DesignSecrets(
                    o.int("max") ?: 0,
                    o.arr("sites").objects().mapNotNull { s ->
                        val type = SecretType.of(s.str("t")) ?: return@mapNotNull null
                        val spawn = when (s.str("s")) { "s" -> SecretSpawn.START; "d" -> SecretSpawn.DISCOVERY; "u" -> SecretSpawn.USE; else -> SecretSpawn.APPROACH }
                        SecretSite(s.str("id") ?: "?", type, s.get("p").asPos() ?: return@mapNotNull null, spawn, s.dbl("r"), s.get("was").asPos(), s.get("lever").asPos(),
                            s.arr("fw")?.strings()?.takeIf { it.size == 4 }, ints(s, "rw"))
                    },
                    o.arr("levers").objects().mapNotNull { l ->
                        SecretLever(l.get("p").asPos() ?: return@mapNotNull null, l.arr("states").strings().takeIf { it.size == 4 }?.map { it.intern() } ?: return@mapNotNull null)
                    },
                    o.obj("key")?.let { k ->
                        KeyRoom(
                            k.str("site") ?: "key",
                            k.arr("skulls").objects().mapNotNull { s -> (s.get("p").asPos() ?: return@mapNotNull null) to (ints(s, "rw") ?: listOf(0, 4, 8, 12)) },
                            k.get("socket").asPos() ?: throw PackFormatException("$id: a key room without a socket"),
                            k.str("head") ?: "top",
                            k.arr("cells")?.mapNotNull { c ->
                                val a = c.asArr() ?: return@mapNotNull null
                                if (a.size() < 4) return@mapNotNull null
                                Pos(a[0].asIntOrNull() ?: return@mapNotNull null, a[1].asIntOrNull() ?: return@mapNotNull null, a[2].asIntOrNull() ?: return@mapNotNull null) to (a[3].asStr()?.intern() ?: return@mapNotNull null)
                            }.orEmpty(),
                        )
                    },
                )
            }.orEmpty()
            val items = root.arr("items")?.mapNotNull { e -> e.asArr()?.takeIf { it.size() == 2 }?.let { (it[0].asStr() ?: return@mapNotNull null) to (it[1].asDoubleOrNull() ?: 0.0) } }.orEmpty()
            val stacks = root.obj("stacks")?.entrySet()?.mapNotNull { (k, v) -> v.asObj()?.let { k to it } }?.toMap().orEmpty()
            return SecretPack(designs, items, stacks, root.obj("rules")?.int("checkEvery") ?: 5)
        }
    }
}
