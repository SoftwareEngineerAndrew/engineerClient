package com.engineerclient.render

import com.engineerclient.EngineerClient
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.metadata.MetadataSectionType
import net.minecraft.server.packs.repository.KnownPack
import net.minecraft.server.packs.resources.IoSupplier
import java.io.InputStream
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
    class Loaded(val packId: String, val overrides: List<String>, val present: Int, val applied: Int)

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
    fun wanted(active: Boolean = PackDisabler.active, itemShader: Boolean = PackDisabler.vanillaItemShader): Int {
        if (!active) return 0
        var m = Rule.TEXT_SHADER.bit or Rule.TOOLTIP_SPRITES.bit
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
     * A toggle (or Vanilla Item Shader change) needs a resource reload only when the loaded Hypixel pack has an override whose
     * hidden state would change. No Hypixel pack in the stack (also at launch, before the first reload) = nothing to revert.
     */
    fun needsReload(want: Int = wanted()): Boolean {
        val l = loaded ?: return false
        return (want and l.present) != l.applied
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
            found = Loaded(pack.packId(), overrides, present, applied)
            if (applied != 0) {
                if (out == null) out = packs.toMutableList()
                out[i] = HiddenPaths(pack, applied)
                viewsBuilt.incrementAndGet()
            }
            EngineerClient.logger.info(
                "[PackDisabler][RELOAD] pack={} active={} overrides={} reverted={} kept={}",
                pack.packId(), want != 0, overrides, names(applied), overrides.filter { o -> Rule.entries.none { r -> applied and r.bit != 0 && r.matches(o) } },
            )
        }
        if (found == null && loaded != null) EngineerClient.logger.info("[PackDisabler][RELOAD] no Hypixel pack in the stack")
        loaded = found
        return out ?: packs
    }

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
}
