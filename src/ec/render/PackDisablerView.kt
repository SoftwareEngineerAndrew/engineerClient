package com.engineerclient.render

import com.engineerclient.EngineerClient
import com.mojang.renderpearl.api.pipeline.ShaderType
import io.github.aeterna.gpu.PackDisablerShaders
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.metadata.MetadataSectionType
import net.minecraft.server.packs.repository.KnownPack
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.server.packs.resources.IoSupplier
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.EnumMap
import java.util.Optional
import java.util.concurrent.atomic.AtomicLong

/**
 * Pack Disabler's resource side. Every client resource reload (PackDisablerViewMixin, where ReloadableResourceManager builds
 * its MultiPackResourceManager) finds the Hypixel server pack and, while Pack Disabler is on, swaps it for a view that hides
 * the vanilla paths of the active [Rule]s. The next pack down (another resource pack, else vanilla) then provides them, through
 * every resource-manager API (getResource, getResourceStack, listResources, listResourceStacks) and for metadata too.
 *
 * Replaces TextShaderMixin, which post-filtered only listResources, for a hard-coded text shader prefix, and left Hypixel's
 * tooltip sprites (its default tooltip art) in place.
 */
// Credit: Resource-pack view for the Pack Disabler port, originally by Noamm9 (github.com/Noamm9/PackDisabler, CC0).
object PackDisablerView {
    private const val HYPIXEL_NS = "hypixel_skyblock"
    private const val MINECRAFT = "minecraft"

    /** A Hypixel override of a vanilla path that Pack Disabler hides. Data, not code: a new Hypixel override is one entry here. */
    enum class Rule(val label: String, vararg val prefixes: String) {
        // Hypixel's text.vsh recolors vanilla § colors. rendertype_text* is the pre-26.x name, still in older cached packs.
        TEXT_SHADER("text shader", "shaders/core/text.", "shaders/core/rendertype_text"),
        // Hypixel's default tooltip art (style null maps to these sprites, so nulling the tooltip_style id alone never reverts it)
        TOOLTIP_SPRITES("tooltip sprites", "textures/gui/sprites/tooltip/"),
        // Hypixel's emissive item shader: Pack Disabler > Vanilla Item Shader
        ITEM_SHADER("item shader", "shaders/core/item.", "shaders/core/rendertype_item");

        val bit = 1 shl ordinal

        fun matches(path: String): Boolean {
            for (p in prefixes) if (path.startsWith(p)) return true
            return false
        }
    }

    // vanilla-namespace directories listed once per reload for the override log (a zip pack can't list from the namespace root)
    private val LOG_DIRS = arrayOf("atlases", "blockstates", "equipment", "font", "items", "lang", "models", "particles", "post_effect", "shaders", "sounds", "texts", "textures")

    /** The Hypixel pack of the last client reload. [applied] = the rules its view hides (bits of [Rule]). */
    class Loaded(
        val packId: String,
        val overrides: List<String>,
        val present: Int,
        val applied: Int,
        val tooltipHotSwappable: Boolean = false,
        val altText: PackDisablerShaders.AltGroup? = null,
        val altItem: PackDisablerShaders.AltGroup? = null,
    )

    @JvmStatic
    fun altTextGroup(): PackDisablerShaders.AltGroup? = loaded?.altText

    @JvmStatic
    fun altItemGroup(): PackDisablerShaders.AltGroup? = loaded?.altItem

    /** True when vanilla/Hypixel tooltip sprites should use the alternate stitched sprite instead of primary minecraft:tooltip/. */
    @JvmStatic
    fun tooltipNeedsAlt(active: Boolean = PackDisabler.active): Boolean {
        val l = loaded ?: return false
        if ((l.present and Rule.TOOLTIP_SPRITES.bit) == 0 || !l.tooltipHotSwappable) return false
        val primaryIsVanilla = (l.applied and Rule.TOOLTIP_SPRITES.bit) != 0
        return active != primaryIsVanilla
    }

    @JvmStatic
    fun syncTooltipState(active: Boolean = PackDisabler.active) {
        val l = loaded
        val hasOverride = l != null && (l.present and Rule.TOOLTIP_SPRITES.bit) != 0
        PackDisablerShaders.updateTooltipState(hasOverride, tooltipNeedsAlt(active))
    }

    /** Null = the last client reload had no Hypixel pack (and before the first reload: config load at launch). */
    @Volatile var loaded: Loaded? = null
        private set

    @JvmField val reloads = AtomicLong()
    @JvmField val viewsBuilt = AtomicLong()
    // reads and listings the views answered "not here" (any thread: resource loading runs on worker threads)
    @JvmField val hiddenReads = AtomicLong()
    @JvmField val hiddenListed = AtomicLong()
    @JvmField var toggles = 0L
    @JvmField var togglesReloaded = 0L

    /** The rules Pack Disabler wants hidden right now. */
    @JvmStatic
    @JvmOverloads
    fun wanted(
        active: Boolean = PackDisabler.active,
        textShader: Boolean = PackDisabler.vanillaTextShader,
        itemShader: Boolean = PackDisabler.vanillaItemShader,
    ): Int {
        if (!active) return 0
        var m = Rule.TOOLTIP_SPRITES.bit
        if (textShader) m = m or Rule.TEXT_SHADER.bit
        if (itemShader) m = m or Rule.ITEM_SHADER.bit
        return m
    }

    /** Hidden by a view applying [mask]: a vanilla-namespace client resource under one of its rules. */
    @JvmStatic
    fun hides(mask: Int, type: PackType, id: Identifier): Boolean {
        if (mask == 0 || type != PackType.CLIENT_RESOURCES || id.namespace != MINECRAFT) return false
        val path = id.path
        for (r in Rule.entries) if (mask and r.bit != 0 && r.matches(path)) return true
        return false
    }

    /**
     * A toggle (or Vanilla Text/Item Shader change) needs a resource reload only when an override whose hidden state
     * would change is NOT backed by instant pipeline/sprite switching.
     */
    fun needsReload(want: Int = wanted()): Boolean {
        val l = loaded ?: return false
        val changed = (want and l.present) xor l.applied
        if (changed == 0) return false
        if ((changed and Rule.TEXT_SHADER.bit) != 0 && !PackDisablerShaders.isGroupReady(Rule.TEXT_SHADER.bit)) return true
        if ((changed and Rule.ITEM_SHADER.bit) != 0 && !PackDisablerShaders.isGroupReady(Rule.ITEM_SHADER.bit)) return true
        if ((changed and Rule.TOOLTIP_SPRITES.bit) != 0 && !l.tooltipHotSwappable) return true
        return false
    }

    /** PackDisablerViewMixin: the client pack list of a reload, with the Hypixel pack wrapped while rules are wanted. */
    @JvmStatic
    @JvmOverloads
    fun onClientReload(packs: List<PackResources>, want: Int = wanted()): List<PackResources> {
        reloads.incrementAndGet()
        var out: MutableList<PackResources>? = null
        var found: Loaded? = null
        for (i in packs.indices) {
            val pack = packs[i]
            if (!isHypixel(pack)) continue
            val overrides = overrides(pack)
            var present = 0
            for (r in Rule.entries) if (overrides.any(r::matches)) present = present or r.bit
            val applied = want and present
            val altText = if ((present and Rule.TEXT_SHADER.bit) != 0) {
                captureShaderAlt(pack, packs, i, overrides, Rule.TEXT_SHADER, (applied and Rule.TEXT_SHADER.bit) != 0)
            } else null
            val altItem = if ((present and Rule.ITEM_SHADER.bit) != 0) {
                captureShaderAlt(pack, packs, i, overrides, Rule.ITEM_SHADER, (applied and Rule.ITEM_SHADER.bit) != 0)
            } else null
            val tooltipFiles = if ((present and Rule.TOOLTIP_SPRITES.bit) != 0) {
                captureTooltipAlt(pack, packs, i, (applied and Rule.TOOLTIP_SPRITES.bit) != 0)
            } else emptyMap()
            val tooltipHot = tooltipFiles.isNotEmpty()
            found = Loaded(pack.packId(), overrides, present, applied, tooltipHot, altText, altItem)
            if (applied != 0) {
                out = packs.toMutableList()
                out[i] = HiddenPaths(pack, applied)
                viewsBuilt.incrementAndGet()
            }
            if (tooltipHot) {
                if (out == null) out = packs.toMutableList()
                out.add(AltTooltipPack(tooltipFiles))
            }
            EngineerClient.logger.info(
                "[PackDisabler][RELOAD] pack={} active={} overrides={} reverted={} kept={}",
                pack.packId(), want != 0, overrides, names(applied), overrides.filter { o -> Rule.entries.none { r -> applied and r.bit != 0 && r.matches(o) } },
            )
        }
        if (found == null && loaded != null) EngineerClient.logger.info("[PackDisabler][RELOAD] no Hypixel pack in the stack")
        loaded = found
        syncTooltipState((want and Rule.TOOLTIP_SPRITES.bit) != 0)
        return out ?: packs
    }

    private fun captureShaderAlt(
        hypixel: PackResources,
        packs: List<PackResources>,
        hypIdx: Int,
        overrides: List<String>,
        rule: Rule,
        altIsHypixel: Boolean,
    ): PackDisablerShaders.AltGroup? {
        val byType = EnumMap<ShaderType, MutableMap<Identifier, String>>(ShaderType::class.java)
        for (path in overrides) {
            if (!rule.matches(path)) continue
            val mcId = Identifier.withDefaultNamespace(path)
            val type = ShaderType.byLocation(mcId) ?: continue
            val shaderId = type.idConverter().fileToId(mcId)
            val text = if (altIsHypixel) {
                readString(hypixel, mcId)
            } else {
                readBelow(packs, hypIdx, mcId)?.decodeToString()
            }
            if (text != null) {
                byType.computeIfAbsent(type) { HashMap() }[shaderId] = text
            }
        }
        if (byType.isEmpty()) return null
        @Suppress("UNCHECKED_CAST")
        return PackDisablerShaders.AltGroup(altIsHypixel, byType as Map<ShaderType, Map<Identifier, String>>)
    }

    private val TOOLTIP_PAIRS = listOf(
        "textures/gui/sprites/tooltip/background.png" to "textures/gui/sprites/tooltip/pd_alt_background.png",
        "textures/gui/sprites/tooltip/background.png.mcmeta" to "textures/gui/sprites/tooltip/pd_alt_background.png.mcmeta",
        "textures/gui/sprites/tooltip/frame.png" to "textures/gui/sprites/tooltip/pd_alt_frame.png",
        "textures/gui/sprites/tooltip/frame.png.mcmeta" to "textures/gui/sprites/tooltip/pd_alt_frame.png.mcmeta",
    )

    private fun captureTooltipAlt(hypixel: PackResources, packs: List<PackResources>, hypIdx: Int, altIsHypixel: Boolean): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        for ((srcPath, altPath) in TOOLTIP_PAIRS) {
            val id = Identifier.withDefaultNamespace(srcPath)
            val bytes = if (altIsHypixel) readBytes(hypixel, id) else readBelow(packs, hypIdx, id)
            if (bytes != null) out[altPath] = bytes
        }
        return out
    }

    private fun readBelow(packs: List<PackResources>, hypIdx: Int, id: Identifier): ByteArray? {
        for (j in (hypIdx - 1) downTo 0) {
            val p = packs[j]
            if (isHypixel(p)) continue
            val b = readBytes(p, id)
            if (b != null) return b
        }
        return null
    }

    private fun readBytes(pack: PackResources, id: Identifier): ByteArray? =
        pack.getResource(PackType.CLIENT_RESOURCES, id)?.get()?.use { it.readBytes() }

    private fun readString(pack: PackResources, id: Identifier): String? =
        readBytes(pack, id)?.toString(StandardCharsets.UTF_8)

    private fun names(mask: Int) = Rule.entries.filter { mask and it.bit != 0 }.map { it.label }

    private fun isHypixel(pack: PackResources): Boolean {
        val id = pack.packId()
        return (id.startsWith("server/") || id == HypixelPack.ID) && HYPIXEL_NS in pack.getNamespaces(PackType.CLIENT_RESOURCES)
    }

    // every vanilla path the pack overrides, sorted (once per reload: each listing walks the zip index)
    private fun overrides(pack: PackResources): List<String> {
        val out = ArrayList<String>()
        for (dir in LOG_DIRS) pack.listResources(PackType.CLIENT_RESOURCES, MINECRAFT, dir) { id, _ -> out.add(id.path) }
        out.sort()
        return out
    }

    fun toJson(): String {
        val l = loaded
        val sb = StringBuilder(256)
        sb.append("{\"reloads\": ").append(reloads.get()).append(", \"viewsBuilt\": ").append(viewsBuilt.get())
            .append(", \"hiddenReads\": ").append(hiddenReads.get()).append(", \"hiddenListed\": ").append(hiddenListed.get())
            .append(", \"toggles\": ").append(toggles).append(", \"togglesReloaded\": ").append(togglesReloaded)
            .append(", \"wanted\": \"").append(names(wanted()).joinToString(",")).append('"')
        if (l == null) sb.append(", \"pack\": null}")
        else {
            sb.append(", \"pack\": \"").append(l.packId.replace("\"", "'")).append("\", \"present\": \"").append(names(l.present).joinToString(","))
                .append("\", \"applied\": \"").append(names(l.applied).joinToString(",")).append("\", \"overrides\": ").append(l.overrides.size).append('}')
        }
        return sb.toString()
    }

    /** The Hypixel pack minus the paths of [mask]'s rules. Everything else is the pack itself. */
    class HiddenPaths(private val inner: PackResources, private val mask: Int) : PackResources {
        override fun getResource(type: PackType, location: Identifier): IoSupplier<InputStream>? {
            if (hides(mask, type, location)) {
                hiddenReads.incrementAndGet()
                return null
            }
            return inner.getResource(type, location)
        }

        override fun listResources(type: PackType, namespace: String, directory: String, output: PackResources.ResourceOutput) {
            if (type != PackType.CLIENT_RESOURCES || namespace != MINECRAFT) {
                inner.listResources(type, namespace, directory, output)
                return
            }
            inner.listResources(type, namespace, directory) { id, supplier ->
                if (hides(mask, type, id)) hiddenListed.incrementAndGet() else output.accept(id, supplier)
            }
        }

        override fun getNamespaces(type: PackType): Set<String> = inner.getNamespaces(type)
        override fun location(): PackLocationInfo = inner.location()
        override fun getRootResource(vararg path: String): IoSupplier<InputStream>? = inner.getRootResource(*path)
        override fun <T : Any> getMetadataSection(metadataSerializer: MetadataSectionType<T>): T? = inner.getMetadataSection(metadataSerializer)
        override fun packId(): String = inner.packId()
        override fun knownPackInfo(): Optional<KnownPack> = inner.knownPackInfo()
        override fun close() = inner.close()
    }

    /** Alternate tooltip sprites stitched under engineerclient:tooltip/pd_alt_* for zero-reload tooltip toggling. */
    private class AltTooltipPack(private val files: Map<String, ByteArray>) : PackResources {
        private val info = PackLocationInfo("engineerclient:pd_alt_tooltips", Component.literal("Pack Disabler Alt Tooltips"), PackSource.BUILT_IN, Optional.empty())

        override fun getResource(type: PackType, location: Identifier): IoSupplier<InputStream>? {
            if (type != PackType.CLIENT_RESOURCES || location.namespace != "engineerclient") return null
            val bytes = files[location.path] ?: return null
            return IoSupplier { ByteArrayInputStream(bytes) }
        }

        override fun listResources(type: PackType, namespace: String, directory: String, output: PackResources.ResourceOutput) {
            if (type != PackType.CLIENT_RESOURCES || namespace != "engineerclient") return
            val prefix = if (directory.endsWith('/')) directory else "$directory/"
            for ((path, bytes) in files) {
                if (path.startsWith(prefix)) output.accept(Identifier.fromNamespaceAndPath("engineerclient", path), IoSupplier { ByteArrayInputStream(bytes) })
            }
        }

        override fun getNamespaces(type: PackType): Set<String> =
            if (type == PackType.CLIENT_RESOURCES) setOf("engineerclient") else emptySet()

        override fun location(): PackLocationInfo = info
        override fun getRootResource(vararg path: String): IoSupplier<InputStream>? = null
        override fun <T : Any> getMetadataSection(metadataSerializer: MetadataSectionType<T>): T? = null
        override fun close() {}
    }
}
