package com.engineerclient.render

import com.adm.features.Category
import com.adm.features.Module
import com.adm.AdmMod.logger
import com.adm.utils.customData
import com.adm.utils.modMessage
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import io.github.aeterna.Aeterna
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.metadata.version.VersionPredicate
import net.minecraft.SharedConstants
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.PackType
import net.minecraft.util.Util
import net.minecraft.world.item.ItemStack
import java.nio.file.Files

// Catharsis-style lookup: assets/skyblock/items/<id>.json (vanilla loads it as skyblock:<id>) replaces the item's model.
object CustomTextures : Module(
    name = "Custom Textures",
    category = Category.RENDER,
    description = "SkyBlock item textures from converted Catharsis packs.",
    key = null,
) {
    private const val NS = "skyblock"
    private val NONE = Identifier.withDefaultNamespace("none")

    // ids whose model comes from more than the id itself
    private val SUBS = hashSetOf(
        "PET", "ENCHANTED_BOOK", "RUNE", "UNIQUE_RUNE", "POTION", "ABICASE", "PARTY_HAT_CRAB", "PARTY_HAT_CRAB_ANIMATED",
        "PARTY_HAT_SLOTH", "BALLOON_HAT_2024", "BALLOON_HAT_2025", "CAKE_HAT_2026", "FACTION_RABBIT",
    )

    @Volatile private var ids: Set<Identifier> = emptySet()
    // id -> look, for ids whose look is the id alone (SkyBlock's id set is closed: no size bound needed). Cleared per reload.
    // Ids in SUBS are resolved from their tag every call: ItemRoots already memoizes per stack, so this is only reached on a new
    // or changed stack, whose tag a memo keyed by tag identity (the old 4096-entry map, which also pinned those tags) never hits.
    private val plain = HashMap<String, Identifier>()

    init {
        io.github.aeterna.ItemModelsApplied.listen("CustomTextures") { reload(it) }
    }

    @JvmStatic
    val active get() = enabled && ids.isNotEmpty()

    override fun onEnable() {
        super.onEnable()
        changed()
    }

    override fun onDisable() {
        super.onDisable()
        changed()
    }

    private fun changed() {
        mc.execute {
            plain.clear()
            Aeterna.clearAllCaches()
        }
    }

    // ItemModelsApplied, after every item model bake (registered in init; a late registration gets the last bake at once)
    @JvmStatic
    fun reload(models: Collection<Identifier>) {
        val set = HashSet<Identifier>()
        for (id in models) if (id.namespace == NS) set.add(id)
        ids = set
        plain.clear()
    }

    // ItemModelMixin: wins over Pack Disabler
    @JvmStatic
    fun model(stack: ItemStack): Identifier? {
        if (!active) return null
        val tag = stack.customData
        val id = tag.getStringOr("id", "")
        if (id.isEmpty()) return null
        val hit = if (id in SUBS) resolve(tag, id) else plain.getOrPut(id) { resolve(null, id) }
        return if (hit === NONE) null else hit
    }

    private fun resolve(tag: CompoundTag?, id: String): Identifier {
        val set = ids
        tag?.let { sub(it, id) }?.let { Identifier.tryBuild(NS, it) }?.takeIf { it in set }?.let { return it }
        return base(id)?.let { Identifier.tryBuild(NS, it) }?.takeIf { it in set } ?: NONE
    }

    fun base(id: String): String? = id.lowercase().replace(':', '.').takeIf { Identifier.isValidPath(it) }

    fun sub(tag: CompoundTag, id: String): String? {
        fun str(key: String) = tag.getStringOr(key, "").takeIf { it.isNotEmpty() }
        val path = when (id) {
            "PET" -> pet(tag)?.let { "pets/$it" }
            "ENCHANTED_BOOK" -> tag.getCompoundOrEmpty("enchantments").takeIf { it.size() == 1 }?.let { "enchantments/${it.keySet().first()}" }
            "RUNE", "UNIQUE_RUNE" -> tag.getCompoundOrEmpty("runes").keySet().firstOrNull()?.let { "runes/$it" } ?: pet(tag)?.let { "pets/$it" }
            "POTION" -> potion(str("potion_type"), str("potion"))?.let { "potions/$it" }
            "ABICASE" -> str("model")?.let { "abicase_$it" }
            "PARTY_HAT_CRAB" -> str("party_hat_color")?.let { "party_hat_crab_$it" }
            "PARTY_HAT_CRAB_ANIMATED" -> str("party_hat_color")?.let { "party_hat_crab_${it}_animated" }
            "PARTY_HAT_SLOTH" -> str("party_hat_emoji")?.let { "party_hat_sloth_$it" }
            "BALLOON_HAT_2024", "BALLOON_HAT_2025" -> str("party_hat_color")?.let { "cake_hat_2025_$it" }
            "CAKE_HAT_2026" -> str("party_hat_color")?.let { "cake_hat_2026_$it" }
            "FACTION_RABBIT" -> str("faction_rabbit_id")?.let { "faction_rabbit_$it" }
            else -> null
        } ?: return null
        return path.lowercase().substringBefore(':').takeIf { Identifier.isValidPath(it) }
    }

    private fun potion(type: String?, inner: String?): String? = when {
        type == null -> "water"
        type != "POTION" -> type
        else -> inner
    }

    fun packs(): List<String> {
        val dir = mc.resourcePackDirectory
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.list(dir).use { s ->
            s.filter { Files.isDirectory(it) || it.fileName.toString().let { n -> n.endsWith(".zip") || n.endsWith(".cats") } }
                .map { it.fileName.toString() }.filter { !it.endsWith(" (EC)") }.sorted().toList()
        }
    }

    fun convert(name: String) {
        val dir = mc.resourcePackDirectory
        val input = dir.resolve(name)
        if (name.isBlank() || '/' in name || '\\' in name || name.startsWith(".") || name.endsWith(" (EC)") || !Files.exists(input)) {
            modMessage("§cNo convertible pack named §f$name§c.")
            return
        }
        val outName = PackConverter.outName(name)
        val out = dir.resolve(outName)
        if (Files.exists(out) && !Files.isDirectory(out)) {
            modMessage("§f$outName §cexists and isn't a folder from an earlier conversion.")
            return
        }
        modMessage("§7Converting §f$name§7...")
        Util.backgroundExecutor().execute {
            try {
                val res = PackConverter.convert(PackConverter.load(input), env())
                if (Files.isDirectory(out)) Files.walk(out).use { s -> s.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
                PackConverter.write(out, res.files)
                val s = res.stats
                mc.execute {
                    modMessage("§aConverted §f${s.items} §aitem models, copied §f${s.copied} §afiles, applied §f${s.overlays} §aconfig overlays.")
                    modMessage("§7Dropped: §f${s.nodes} §7Catharsis nodes, §f${s.conditions} §7Catharsis conditions, §f${s.tints} §7tints, §f${s.dropped} §7item files, §f${s.skipped} §7Catharsis-only files.")
                    modMessage("§aEnable §f$outName §ain Resource Packs.")
                }
            } catch (t: Throwable) {
                logger.warn("[ec] pack conversion failed", t)
                mc.execute { modMessage("§cConversion failed: §f${t.message}") }
            }
        }
    }

    private fun env() = PackConverter.Env(
        version = { o ->
            if (o.get("type")?.asString == "PACK_FORMAT") {
                val major = SharedConstants.getCurrentVersion().packVersion(PackType.CLIENT_RESOURCES).major()
                val r = o.getAsJsonObject("packFormatRange")
                r == null || (major >= (r.get("min_inclusive")?.asInt ?: Int.MIN_VALUE) && major <= (r.get("max_inclusive")?.asInt ?: Int.MAX_VALUE))
            } else {
                val v = FabricLoader.getInstance().getModContainer("minecraft").get().metadata.version
                VersionPredicate.parse(o.get("minecraftPredicate").asString).test(v)
            }
        },
        mods = { FabricLoader.getInstance().isModLoaded(it) },
        base = { ns, path ->
            val id = if (ns == NS) (if ('/' in path) null else PackDisabler.vanilla(path.uppercase().replace('.', ':')))
            else Identifier.tryBuild(ns, path)
            id?.let { vanillaModel(it) }
        },
    )

    private fun vanillaModel(id: Identifier): JsonElement? {
        val res = mc.vanillaPackResources.fullResources().getResource(PackType.CLIENT_RESOURCES, id.withPath { p: String -> "items/$p.json" }) ?: return null
        return res.get().use { s -> PackConverter.parse(s.readAllBytes()) }?.asJsonObject?.get("model")
    }

    private fun pet(tag: CompoundTag): String? {
        val info = tag.getStringOr("petInfo", "").takeIf { it.isNotEmpty() } ?: return null
        return runCatching { JsonParser.parseString(info).asJsonObject.get("type")?.asString }.getOrNull()?.takeIf { it.isNotEmpty() }
    }
}
