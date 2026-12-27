package com.engineerclient.render

import adm.ec.settings.impl.BooleanSetting
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.customData
import com.engineerclient.EngineerClient
import com.google.common.collect.ImmutableMultimap
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.authlib.properties.PropertyMap
import io.github.aeterna.Aeterna
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ResolvableProfile
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

// Port of the PackDisabler mod (CC0). Hypixel's pack stays loaded (as a local pack, HypixelPack); its item looks are swapped back at render time and its text
// shader and tooltip art are hidden at the resource layer (PackDisablerView).
// Old look per id: items.tsv.gz, built by tools/packdisabler/table.py from the mod's skyblock-items.json.
// Fragged = STARRED_ id, falls back to the unfragged id. An id in neither (newer items) keeps Hypixel's model when Hypixel
// draws it on paper (its base for converted items), else uses the vanilla item Hypixel sends.
// Credit: Port of PackDisabler by Noamm9 (github.com/Noamm9/PackDisabler, CC0).
object PackDisabler : Module(
    name = "Pack Disabler",
    category = Category.RENDER,
    description = "Vanilla item textures, tooltips and text colors on Hypixel. Does nothing while the standalone PackDisabler mod is installed (that mod does it already).",
    key = null,
) {
    private const val HYPIXEL = "hypixel_skyblock"
    private const val STARRED = "STARRED_"
    private const val TABLE = "/assets/engineerclient/packdisabler/items.tsv.gz"

    class Look(val model: Identifier, val skin: String)

    // the standalone mod does all of this already
    private val modLoaded = FabricLoader.getInstance().isModLoaded("packdisabler")

    private val textShaderSetting = object : BooleanSetting(
        "Vanilla Text Shader",
        true,
        "Uses the vanilla text shader instead of Hypixel's custom text color shader. Switches instantly without reloading resources.",
    ) {
        override var value: Boolean
            get() = super.value
            set(v) {
                val was = raw
                super.value = v
                if (was != raw) changed()
            }
    }
    val vanillaTextShader by textShaderSetting

    private val itemShaderSetting = object : BooleanSetting(
        "Vanilla Item Shader",
        false,
        "Also hides Hypixel's item shader, which lights up marked pixels of its own item textures. Off = it stays, so items Pack Disabler can't map back keep their glow; vanilla textures draw the same either way unless they use those exact alpha values. Switches instantly without reloading resources.",
    ) {
        override var value: Boolean
            get() = super.value
            set(v) {
                val was = raw
                super.value = v
                if (was != raw) changed()
            }
    }
    val vanillaItemShader by itemShaderSetting

    // Read when the module class initializes (mod init, off every frame path). It used to load on a background thread, and an
    // item resolved before it landed was cached with Hypixel's look and never resolved again.
    private val table: Map<String, Look>
    private val tableRows: Int

    // table looks whose vanilla model this game version doesn't have (set at every item model reload): they keep Hypixel's model
    @Volatile private var unmapped: Set<Identifier> = emptySet()
    private val profiles = ConcurrentHashMap<String, ResolvableProfile>()
    private val loggedMisses: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** What Pack Disabler draws for a stack Hypixel gave its own item model. */
    enum class Outcome {
        SWAP,             // the table's vanilla look
        QUIVER,           // the quiver's arrow: the one id-less stack Hypixel draws with its own model
        NO_ID,            // anything else without a SkyBlock id: Hypixel's model
        UNMAPPED,         // a table look whose model this game version lacks: Hypixel's model
        UNKNOWN_ON_PAPER, // newer than the table, and Hypixel draws those on paper: Hypixel's model beats a sheet of paper
        BASE,             // newer than the table: the vanilla item Hypixel sends
    }

    // render-time counts per Outcome (model(): every item model resolution that reaches Pack Disabler)
    @JvmField val outcomes = LongArray(Outcome.entries.size)
    private val outcomesAtStart = LongArray(Outcome.entries.size)
    // look(): STARRED_ ids read through their unfragged row (one substring each)
    @JvmField var starredFallbacks = 0L

    fun outcome(look: Look?, hasId: Boolean, quiver: Boolean, paper: Boolean, unmapped: Set<Identifier>): Outcome = when {
        !hasId -> if (quiver) Outcome.QUIVER else Outcome.NO_ID
        look != null -> if (look.model in unmapped) Outcome.UNMAPPED else Outcome.SWAP
        paper -> Outcome.UNKNOWN_ON_PAPER
        else -> Outcome.BASE
    }

    init {
        val t0 = System.nanoTime()
        var parsed: Map<String, Look> = emptyMap()
        try {
            val stream = PackDisabler::class.java.getResourceAsStream(TABLE)
            if (stream == null) EngineerClient.logger.error("[PackDisabler][TABLE][ERROR] {} missing from the jar: Pack Disabler swaps no item", TABLE)
            else stream.use { parsed = parse(GZIPInputStream(it).bufferedReader().readText()) }
        } catch (t: Throwable) {
            EngineerClient.logger.error("[PackDisabler][TABLE][ERROR] {} unreadable: Pack Disabler swaps no item", TABLE, t)
        }
        table = parsed
        tableRows = parsed.size
        EngineerClient.logger.info(
            "[PackDisabler][TABLE] rows={} starred={} heads={} standaloneMod={} ms={}",
            parsed.size, parsed.keys.count { it.startsWith(STARRED) }, parsed.values.count { it.skin.isNotEmpty() }, modLoaded,
            "%.1f".format((System.nanoTime() - t0) / 1e6),
        )
        if (modLoaded) EngineerClient.logger.info("[PackDisabler] the standalone packdisabler mod is installed: this module stays inactive")
        // outcomes count since launch: the start hook snapshots them so the dump shows this session's (and the total)
        io.github.aeterna.prof.ProfSections.register("packDisabler", { toJson() }, { outcomes.copyInto(outcomesAtStart) })
        io.github.aeterna.ItemModelsApplied.listen("PackDisabler") { onItemModels(it) }
    }

    @JvmStatic
    val active get() = enabled && !modLoaded

    override fun onEnable() {
        super.onEnable()
        changed()
    }

    override fun onDisable() {
        super.onDisable()
        changed()
    }

    // Item and head looks are read at render time: clearing the caches is enough (ItemRoots' generation drops every reuse
    // record). Only the text shader and tooltip art need a reload, and only while a Hypixel pack with those overrides is loaded:
    // never at launch (config load runs before the first reload) or in a profile switch away from Hypixel.
    private fun changed() {
        if (modLoaded) return
        mc.execute {
            PackDisablerView.toggles++
            val want = PackDisablerView.wanted()
            PackDisablerView.syncTooltipState(active)
            io.github.aeterna.gpu.PackDisablerShaders.applyWanted(want)
            Aeterna.clearAllCaches()
            val reload = PackDisablerView.needsReload(want)
            EngineerClient.logger.info(
                "[PackDisabler][TOGGLE] active={} textShader={} itemShader={} reload={} pack={}",
                active, vanillaTextShader, vanillaItemShader, reload, PackDisablerView.loaded?.packId,
            )
            if (reload) {
                PackDisablerView.togglesReloaded++
                mc.reloadResourcePacks()
            }
        }
    }

    fun parse(text: String): Map<String, Look> {
        val out = HashMap<String, Look>(9000)
        for (line in text.lineSequence()) {
            val cols = line.split('\t')
            if (cols.size == 3) out[cols[0]] = Look(Identifier.withDefaultNamespace(cols[1]), cols[2])
        }
        return out
    }

    // STARRED_ ids without their own row read the unfragged one: a substring per lookup, only on an item model resolution (roots
    // are cached per stack), counted in starredFallbacks before anything heavier (a doubled table) is worth it
    fun look(table: Map<String, Look>, id: String): Look? =
        table[id] ?: if (id.startsWith(STARRED)) { starredFallbacks++; table[id.substring(STARRED.length)] } else null

    fun vanilla(id: String): Identifier? = look(table, id.replace(':', '-'))?.model?.takeIf { it !in unmapped }

    /** ItemModelsApplied, after every item model bake: table looks whose model this version lacks keep Hypixel's model. */
    @JvmStatic
    fun onItemModels(models: Collection<Identifier>) {
        val missing = HashSet<Identifier>()
        for (look in table.values) if (look.model !in models) missing.add(look.model)
        unmapped = missing
        val rows = table.values.count { it.model in missing }
        if (missing.isNotEmpty()) EngineerClient.logger.warn("[PackDisabler][UNMAPPED] rows={} models={} (kept on Hypixel's model)", rows, missing.map { it.path }.sorted())
        else EngineerClient.logger.info("[PackDisabler][UNMAPPED] rows=0")
    }

    // Hypixel ids may hold ':' (BANNER:1); the table writes them with '-'. getStringOr: no Optional per read (PD9); ids are never empty.
    private fun id(stack: ItemStack, key: String): String? = stack.customData.getStringOr(key, "").takeIf { it.isNotEmpty() }?.replace(':', '-')

    // ItemModelMixin: ITEM_MODEL read in ItemModelResolver.appendItemLayers
    @JvmStatic
    fun model(stack: ItemStack, model: Any?): Any? {
        if (!active || model !is Identifier || model.namespace != HYPIXEL || tableRows == 0) return model
        val id = id(stack, "id")
        val look = if (id == null) null else look(table, id)
        val o = outcome(look, id != null, id == null && stack.customData.contains("quiver_arrow"), stack.`is`(Items.PAPER), unmapped)
        outcomes[o.ordinal]++
        return when (o) {
            Outcome.SWAP -> look!!.model
            Outcome.QUIVER -> Items.ARROW.components().get(DataComponents.ITEM_MODEL) ?: model
            Outcome.NO_ID -> model
            Outcome.UNMAPPED, Outcome.UNKNOWN_ON_PAPER -> { noteMiss(id!!, o, stack); model }
            Outcome.BASE -> { noteMiss(id!!, o, stack); stack.item.components().get(DataComponents.ITEM_MODEL) ?: model }
        }
    }

    private fun noteMiss(id: String, why: Outcome, stack: ItemStack) {
        if (loggedMisses.add(id)) EngineerClient.logger.info("[PackDisabler][MISS] id={} why={} base={}", id, why, stack.item)
    }

    // PlayerHeadMixin (the hook itself): non-head items swapped to player_head get the old skin. Aeterna's item caches never call
    // this: they read the profile the head renderer actually drew (HeadProfiles), so any other head hook counts too.
    @JvmStatic
    fun profile(stack: ItemStack, current: ResolvableProfile?): ResolvableProfile? {
        if (!active || stack.isEmpty || stack.`is`(Items.PLAYER_HEAD) || tableRows == 0) return current
        val skin = (id(stack, "skin")?.let { look(table, it) }?.skin?.takeIf { it.isNotEmpty() }
            ?: id(stack, "id")?.let { look(table, it) }?.skin?.takeIf { it.isNotEmpty() }) ?: return current
        return profiles[skin] ?: profiles.computeIfAbsent(skin) { headProfile(it) }
    }

    private fun headProfile(skin: String): ResolvableProfile {
        val value = if (skin.length > 64) skin
        else Base64.getEncoder().encodeToString("""{"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/$skin"}}}""".toByteArray())
        val props = PropertyMap(ImmutableMultimap.of("textures", Property("textures", value)))
        return ResolvableProfile.createResolved(GameProfile(UUID.nameUUIDFromBytes(skin.toByteArray()), "PackDisabler", props))
    }

    private val ALT_TOOLTIP_STYLE = Identifier.fromNamespaceAndPath("engineerclient", "pd_alt")

    // TooltipStyleMixin
    @JvmStatic
    fun tooltipStyle(style: Identifier?): Identifier? {
        val base = if (active && style?.namespace == HYPIXEL) null else style
        if (base == null && PackDisablerView.tooltipNeedsAlt(active)) return ALT_TOOLTIP_STYLE
        return base
    }

    /** /aeterna prof summary: "packDisabler". */
    fun toJson(): String =
        "{\"active\": $active, \"vanillaTextShader\": $vanillaTextShader, \"vanillaItemShader\": $vanillaItemShader, \"standaloneMod\": $modLoaded, \"tableRows\": $tableRows, \"unmappedModels\": ${unmapped.size}, " +
            "\"outcomes\": {${Outcome.entries.joinToString { "\"${it.name}\": ${outcomes[it.ordinal] - outcomesAtStart[it.ordinal]}" }}}, " +
            "\"outcomesTotal\": {${Outcome.entries.joinToString { "\"${it.name}\": ${outcomes[it.ordinal]}" }}}, " +
            "\"missIds\": ${loggedMisses.size}, \"headProfiles\": ${profiles.size}, \"starredFallbacks\": $starredFallbacks, \"shaders\": ${io.github.aeterna.gpu.PackDisablerShaders.toJson()}, \"view\": ${PackDisablerView.toJson()}}"
}
