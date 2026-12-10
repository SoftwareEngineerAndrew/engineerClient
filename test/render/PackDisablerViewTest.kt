package com.engineerclient.render

import com.engineerclient.render.PackDisabler.Outcome
import com.engineerclient.render.PackDisablerView.Rule
import io.github.aeterna.gpu.PackDisablerShaders
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.metadata.MetadataSectionType
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.server.packs.resources.IoSupplier
import net.minecraft.server.packs.resources.MultiPackResourceManager
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Optional
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

// PD1/PD2/PD3/PD6/PD7: the Hypixel pack view through the real resource manager, the reload predicate, the table, the decisions.
class PackDisablerViewTest {
    // "namespace/path" -> content
    private class MemPack(private val id: String, private val files: Map<String, String>) : PackResources {
        override fun getResource(type: PackType, location: Identifier): IoSupplier<InputStream>? =
            if (type != PackType.CLIENT_RESOURCES) null else files["${location.namespace}/${location.path}"]?.let { s -> IoSupplier { s.byteInputStream() } }

        override fun listResources(type: PackType, namespace: String, directory: String, output: PackResources.ResourceOutput) {
            if (type != PackType.CLIENT_RESOURCES) return
            for ((k, v) in files) {
                val ns = k.substringBefore('/')
                val p = k.substringAfter('/')
                if (ns == namespace && p.startsWith("$directory/")) output.accept(Identifier.fromNamespaceAndPath(ns, p), IoSupplier { v.byteInputStream() })
            }
        }

        override fun getNamespaces(type: PackType): Set<String> =
            if (type == PackType.CLIENT_RESOURCES) files.keys.map { it.substringBefore('/') }.toSet() else emptySet()

        override fun location() = PackLocationInfo(id, Component.literal(id), PackSource.SERVER, Optional.empty())
        override fun getRootResource(vararg path: String): IoSupplier<InputStream>? = null
        override fun <T : Any> getMetadataSection(metadataSerializer: MetadataSectionType<T>): T? = null
        override fun close() {}
    }

    private val vanilla = MemPack("vanilla", mapOf(
        "minecraft/shaders/core/text.vsh" to "vanilla text",
        "minecraft/shaders/core/item.vsh" to "vanilla item",
        "minecraft/textures/gui/sprites/tooltip/background.png" to "vanilla bg",
        "minecraft/textures/gui/sprites/tooltip/background.png.mcmeta" to "vanilla bg meta",
        "minecraft/font/default.json" to "vanilla font",
    ))
    private val hypixel = MemPack("server/hypixel", mapOf(
        "minecraft/shaders/core/text.vsh" to "hypixel text",
        "minecraft/shaders/core/item.vsh" to "hypixel item",
        "minecraft/shaders/include/emissives.glsl" to "hypixel include",
        "minecraft/textures/gui/sprites/tooltip/background.png" to "hypixel bg",
        "minecraft/textures/gui/sprites/tooltip/background.png.mcmeta" to "hypixel bg meta",
        "minecraft/font/default.json" to "hypixel font",
        "hypixel_skyblock/items/terminator.json" to "hypixel model",
    ))

    private val textAndTooltips = Rule.TEXT_SHADER.bit or Rule.TOOLTIP_SPRITES.bit
    private fun mc(path: String) = Identifier.withDefaultNamespace(path)
    private fun read(rm: MultiPackResourceManager, path: String) = rm.getResource(mc(path)).get().open().use { it.readBytes().decodeToString() }

    private fun managerFor(want: Int): MultiPackResourceManager =
        MultiPackResourceManager(PackType.CLIENT_RESOURCES, PackDisablerView.onClientReload(listOf(vanilla, hypixel), want))

    @Test fun textShaderAndTooltipArtComeFromTheNextPackThroughEveryApi() {
        val rm = managerFor(textAndTooltips)
        assertEquals("vanilla text", read(rm, "shaders/core/text.vsh"))
        assertEquals(listOf("vanilla"), rm.getResourceStack(mc("shaders/core/text.vsh")).map { it.sourcePackId() })
        val shaders = rm.listResources("shaders") { true }
        assertEquals("vanilla", shaders[mc("shaders/core/text.vsh")]!!.sourcePackId())
        assertEquals(listOf("vanilla"), rm.listResourceStacks("shaders") { true }[mc("shaders/core/text.vsh")]!!.map { it.sourcePackId() })
        // the sprite and its nine-slice metadata both come from vanilla
        val bg = rm.getResource(mc("textures/gui/sprites/tooltip/background.png")).get()
        assertEquals("vanilla", bg.sourcePackId())
        assertEquals("vanilla bg meta", read(rm, "textures/gui/sprites/tooltip/background.png.mcmeta"))
        assertEquals("vanilla", rm.listResources("textures/gui/sprites") { true }[mc("textures/gui/sprites/tooltip/background.png")]!!.sourcePackId())
    }

    @Test fun everyOtherOverrideStays() {
        val rm = managerFor(textAndTooltips)
        assertEquals("hypixel item", read(rm, "shaders/core/item.vsh"), "item shader is opt-in")
        assertEquals("hypixel font", read(rm, "font/default.json"), "Hypixel's glyphs need its font")
        assertEquals("hypixel include", read(rm, "shaders/include/emissives.glsl"))
        assertEquals("hypixel model", rm.getResource(Identifier.fromNamespaceAndPath("hypixel_skyblock", "items/terminator.json")).get().open().use { it.readBytes().decodeToString() })
    }

    @Test fun itemShaderRuleHidesItOnlyWhenWanted() {
        assertEquals("vanilla item", read(managerFor(textAndTooltips or Rule.ITEM_SHADER.bit), "shaders/core/item.vsh"))
    }

    @Test fun nothingWantedLeavesMinecraftResourcesAloneAndStagesAlternates() {
        val packs = listOf(vanilla, hypixel)
        val out = PackDisablerView.onClientReload(packs, 0)
        val rm = MultiPackResourceManager(PackType.CLIENT_RESOURCES, out)
        assertEquals("hypixel text", read(rm, "shaders/core/text.vsh"))
        assertEquals("hypixel bg", read(rm, "textures/gui/sprites/tooltip/background.png"))
        val altBg = rm.getResource(Identifier.fromNamespaceAndPath("engineerclient", "textures/gui/sprites/tooltip/pd_alt_background.png")).get()
        assertEquals("vanilla bg", altBg.open().use { it.readBytes().decodeToString() })
        val altMeta = rm.getResource(Identifier.fromNamespaceAndPath("engineerclient", "textures/gui/sprites/tooltip/pd_alt_background.png.mcmeta")).get()
        assertEquals("vanilla bg meta", altMeta.open().use { it.readBytes().decodeToString() })
        val l = PackDisablerView.loaded!!
        assertEquals(0, l.applied)
        assertEquals(Rule.TEXT_SHADER.bit or Rule.TOOLTIP_SPRITES.bit or Rule.ITEM_SHADER.bit, l.present)
        assertTrue(l.tooltipHotSwappable)
        assertFalse(l.altText!!.altIsHypixel)
        assertFalse(l.altItem!!.altIsHypixel)
        // Without tooltip sprites or any active rules, exact list instance is returned untouched.
        val shadersOnly = listOf(vanilla, MemPack("server/hypixel", mapOf("hypixel_skyblock/items/a.json" to "a")))
        assertSame(shadersOnly, PackDisablerView.onClientReload(shadersOnly, 0))
    }

    @Test fun reloadFallsBackOnlyWhenInstantShadersNotReady() {
        PackDisablerView.onClientReload(listOf(vanilla, hypixel), textAndTooltips)
        assertFalse(PackDisablerView.needsReload(textAndTooltips), "already applied")
        // Before a GPU reload compiles both pipeline variants, shader toggles still report needsReload;
        // tooltip-only switches use AltTooltipPack without reload.
        assertTrue(PackDisablerView.needsReload(0), "text shader not compiled for instant swap yet")
        assertTrue(PackDisablerView.needsReload(textAndTooltips or Rule.ITEM_SHADER.bit), "item shader not compiled for instant swap yet")
        // no Hypixel pack (launch, other servers, a profile switch elsewhere): a toggle never reloads
        PackDisablerView.onClientReload(listOf(vanilla), textAndTooltips)
        assertFalse(PackDisablerView.needsReload(textAndTooltips))
        assertFalse(PackDisablerView.needsReload(0))
        // a Hypixel pack with nothing PD hides: no reload either
        PackDisablerView.onClientReload(listOf(vanilla, MemPack("server/hypixel", mapOf("hypixel_skyblock/items/a.json" to "a"))), 0)
        assertFalse(PackDisablerView.needsReload(textAndTooltips))
    }

    @Test fun pd2TooltipStyleAndPipelineClassification() {
        val rm = managerFor(textAndTooltips)
        val altBg = rm.getResource(Identifier.fromNamespaceAndPath("engineerclient", "textures/gui/sprites/tooltip/pd_alt_background.png")).get()
        assertEquals("hypixel bg", altBg.open().use { it.readBytes().decodeToString() })
        assertTrue(PackDisablerView.loaded!!.altText!!.altIsHypixel)
        assertFalse(PackDisablerView.tooltipNeedsAlt(active = true))
        assertTrue(PackDisablerView.tooltipNeedsAlt(active = false))

        assertTrue(PackDisablerShaders.matchesGroup(RenderPipelines.TEXT, true))
        assertTrue(PackDisablerShaders.matchesGroup(RenderPipelines.GUI_TEXT, true))
        assertFalse(PackDisablerShaders.matchesGroup(RenderPipelines.GUI_TEXT, false))
        assertTrue(PackDisablerShaders.matchesGroup(RenderPipelines.ITEM_CUTOUT, false))
        assertTrue(PackDisablerShaders.matchesGroup(RenderPipelines.ITEM_TRANSLUCENT_GLINT_SPECIAL, false))
        assertFalse(PackDisablerShaders.matchesGroup(RenderPipelines.ITEM_CUTOUT, true))
    }

    @Test fun onlyTheHypixelServerPackIsWrapped() {
        val notServer = MemPack("file/hypixel-copy", mapOf("hypixel_skyblock/a.json" to "a", "minecraft/shaders/core/text.vsh" to "user text"))
        val otherServer = MemPack("server/other", mapOf("minecraft/shaders/core/text.vsh" to "other text"))
        val packs = listOf(vanilla, notServer, otherServer)
        assertSame(packs, PackDisablerView.onClientReload(packs, textAndTooltips))
        assertEquals(null, PackDisablerView.loaded)
    }

    @Test fun reloadPathIsGatedAndTheOldListFilterIsGone() {
        assertFalse(Files.exists(Path.of("src/mixin/TextShaderMixin.java")))
        val json = Files.readString(Path.of("src/resources/engineerclient.mixins.json"))
        assertTrue("\"PackDisablerViewMixin\"" in json && "TextShaderMixin" !in json)
        val src = Files.readString(Path.of("src/render/PackDisabler.kt"))
        assertEquals(1, Regex("""reloadResourcePacks\(\)""").findAll(src).count())
        assertTrue(Regex("""if \(reload\) \{\s+PackDisablerView\.togglesReloaded\+\+\s+mc\.reloadResourcePacks\(\)""").containsMatchIn(src), "reload only behind needsReload")
        // PD10: each hook wraps every ItemStack.get of its method; only the component it means is substituted
        assertTrue("type != DataComponents.ITEM_MODEL" in Files.readString(Path.of("src/mixin/ItemModelMixin.java")))
        assertTrue("type == DataComponents.PROFILE" in Files.readString(Path.of("src/mixin/PlayerHeadMixin.java")))
    }

    // PD6: every table model is an item definition of this game version, except the 3 NPC spawn eggs (entity unknown), which
    // keep Hypixel's model at runtime. A regenerated table with a new legacy name fails here.
    @Test fun tableModelsExistInThisVersion() {
        val rows = GZIPInputStream(javaClass.getResourceAsStream("/assets/engineerclient/packdisabler/items.tsv.gz")!!).bufferedReader().readLines().filter { it.isNotEmpty() }.map { it.split('\t') }
        val missing = rows.filter { javaClass.getResource("/assets/minecraft/items/${it[1]}.json") == null }
        assertEquals(setOf("AGNES_NPC", "ALCINA_NPC", "MONSTER_EGGS"), missing.map { it[0] }.toSet(), "unmapped rows: ${missing.map { it[0] to it[1] }}")
        assertEquals(emptyList(), rows.filter { it[2].isNotEmpty() && it[1] != "player_head" }.map { it[0] }, "a skin only draws on a player head")
        assertEquals("red_banner", rows.first { it[0] == "BANNER-1" }[1])
        assertEquals("orange_banner", rows.first { it[0] == "BANNER-14" }[1])
    }

    @Test fun outcomes() {
        val look = PackDisabler.Look(mc("bow"), "")
        val gone = PackDisabler.Look(mc("spawn_egg"), "")
        val unmapped = setOf(mc("spawn_egg"))
        assertEquals(Outcome.SWAP, PackDisabler.outcome(look, hasId = true, quiver = false, paper = false, unmapped))
        assertEquals(Outcome.UNMAPPED, PackDisabler.outcome(gone, hasId = true, quiver = false, paper = false, unmapped))
        assertEquals(Outcome.UNKNOWN_ON_PAPER, PackDisabler.outcome(null, hasId = true, quiver = false, paper = true, unmapped))
        assertEquals(Outcome.BASE, PackDisabler.outcome(null, hasId = true, quiver = false, paper = false, unmapped))
        assertEquals(Outcome.QUIVER, PackDisabler.outcome(null, hasId = false, quiver = true, paper = false, unmapped))
        assertEquals(Outcome.NO_ID, PackDisabler.outcome(null, hasId = false, quiver = false, paper = true, unmapped))
    }
}
