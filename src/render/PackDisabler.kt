package com.engineerclient.render

import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.customData
import com.google.common.collect.ImmutableMultimap
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.authlib.properties.PropertyMap
import io.github.aeterna.Aeterna
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.Resource
import net.minecraft.util.Util
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ResolvableProfile
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

// Port of the PackDisabler mod (CC0). Hypixel's pack stays loaded (as a local pack, HypixelPack); only its looks are swapped back at render time.
// Old look per id: items.tsv.gz, built by tools/packdisabler/table.py from the mod's skyblock-items.json.
// Fragged = STARRED_ id, falls back to the unfragged id. Ids in neither (newer items) use the vanilla item Hypixel sends.
object PackDisabler : Module(
    name = "Pack Disabler",
    category = Category.RENDER,
    description = "Vanilla item textures, tooltips and text colors on Hypixel.",
    key = null,
) {
    private const val HYPIXEL = "hypixel_skyblock"
    private const val STARRED = "STARRED_"

    class Look(val model: Identifier, val skin: String)

    // the standalone mod does all of this already
    private val modLoaded = FabricLoader.getInstance().isModLoaded("packdisabler")

    @Volatile private var table: Map<String, Look> = emptyMap()
    private val profiles = ConcurrentHashMap<String, ResolvableProfile>()

    init {
        Util.backgroundExecutor().execute {
            PackDisabler::class.java.getResourceAsStream("/assets/engineerclient/packdisabler/items.tsv.gz")?.use { table = parse(GZIPInputStream(it).bufferedReader().readText()) }
        }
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

    // text shaders are picked at resource load; item/head looks are held by Aeterna's caches
    private fun changed() {
        if (modLoaded) return
        mc.execute {
            Aeterna.clearAllCaches()
            mc.reloadResourcePacks()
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

    fun look(table: Map<String, Look>, id: String): Look? =
        table[id] ?: if (id.startsWith(STARRED)) table[id.substring(STARRED.length)] else null

    fun vanilla(id: String): Identifier? = look(table, id.replace(':', '-'))?.model

    // Hypixel ids may hold ':' (BANNER:1); the table writes them with '-'
    private fun id(stack: ItemStack, key: String): String? = stack.customData.getString(key).orElse(null)?.replace(':', '-')

    // ItemModelMixin: ITEM_MODEL read in ItemModelResolver.appendItemLayers
    @JvmStatic
    fun model(stack: ItemStack, model: Any?): Any? {
        if (!active || model !is Identifier || model.namespace != HYPIXEL) return model
        val id = id(stack, "id")
        val quiver = id == null && stack.customData.contains("quiver_arrow")
        return when {
            quiver -> Items.ARROW.components().get(DataComponents.ITEM_MODEL)
            id == null -> null
            else -> look(table, id)?.model ?: stack.item.components().get(DataComponents.ITEM_MODEL)
        } ?: model
    }

    // PlayerHeadMixin + GuiItemCache.isProfileReady: non-head items swapped to player_head get the old skin
    @JvmStatic
    fun profile(stack: ItemStack, current: ResolvableProfile?): ResolvableProfile? {
        if (!active || stack.isEmpty || stack.`is`(Items.PLAYER_HEAD)) return current
        val t = table
        val skin = (id(stack, "skin")?.let { look(t, it) }?.skin?.takeIf { it.isNotEmpty() }
            ?: id(stack, "id")?.let { look(t, it) }?.skin?.takeIf { it.isNotEmpty() }) ?: return current
        return profiles.computeIfAbsent(skin, ::headProfile)
    }

    private fun headProfile(skin: String): ResolvableProfile {
        val value = if (skin.length > 64) skin
        else Base64.getEncoder().encodeToString("""{"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/$skin"}}}""".toByteArray())
        val props = PropertyMap(ImmutableMultimap.of("textures", Property("textures", value)))
        return ResolvableProfile.createResolved(GameProfile(UUID.nameUUIDFromBytes(skin.toByteArray()), "PackDisabler", props))
    }

    // TooltipStyleMixin
    @JvmStatic
    fun tooltipStyle(style: Identifier?): Identifier? = if (active && style?.namespace == HYPIXEL) null else style

    // TextShaderMixin: Hypixel's text.vsh recolors vanilla § colors
    @JvmStatic
    fun hidesShader(location: Identifier) = active && location.namespace == "minecraft" && location.path.startsWith("shaders/core/text")

    @JvmStatic
    fun fromHypixel(res: Resource): Boolean {
        val pack = res.source()
        val id = pack.packId()
        return (id.startsWith("server/") || id == HypixelPack.ID) && HYPIXEL in pack.getNamespaces(PackType.CLIENT_RESOURCES)
    }
}
