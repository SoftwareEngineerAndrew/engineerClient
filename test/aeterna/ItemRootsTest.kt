package io.github.aeterna

import io.github.aeterna.gui.GuiItemCache
import net.minecraft.SharedConstants
import net.minecraft.client.renderer.item.EmptyModel
import net.minecraft.client.renderer.item.ItemModel
import net.minecraft.client.renderer.item.ItemRootTestKit.CountingModel
import net.minecraft.client.renderer.item.ItemRootTestKit.HolderState
import net.minecraft.client.renderer.item.ItemRootTestKit.ModResolver
import net.minecraft.client.renderer.item.TrackingItemStackRenderState
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemLore
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Hypixel item_model ids swapped by a mod's hook in appendItemLayers (standalone packdisabler, built-in Pack Disabler): every
 * Aeterna item cache must draw the root vanilla reaches after the hook, never the stack's own item_model.
 */
class ItemRootsTest {
    private val hypixel = Identifier.parse("hypixel_skyblock:item/terminator")
    private val oldA = Identifier.parse("minecraft:bow")
    private val oldB = Identifier.parse("minecraft:stick")
    private val raw = CountingModel()
    private val resolver = ModResolver()

    @BeforeTest fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
        resolver.models[hypixel] = raw
        reset()
    }

    @AfterTest fun reset() {
        GuiItemCache.clear()
        ItemRoots.clear()
        ItemModelInputs.clear()
        ItemModelMemo.clear()
    }

    private fun skyblock(id: String, lore: String = "") = ItemStack(Items.BOW).also {
        it.set(DataComponents.ITEM_MODEL, hypixel)
        it.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().also { t -> t.putString("id", id) }))
        if (lore.isNotEmpty()) it.set(DataComponents.LORE, ItemLore(listOf(Component.literal(lore))))
    }

    // packdisabler: the old look picked from custom_data id
    private fun byCustomDataId(stack: ItemStack): Identifier? =
        when (stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getString("id")?.orElse(null)) {
            "TERMINATOR" -> oldA
            "OTHER" -> oldB
            else -> null
        }

    private fun vanilla(stack: ItemStack, seed: Int): Any {
        val s = TrackingItemStackRenderState()
        resolver.updateForTopItem(s, stack, ItemDisplayContext.GUI, null, null, seed)
        return s.modelIdentity
    }

    private fun gui(stack: ItemStack, seed: Int = 1) = assertNotNull(GuiItemCache.lookup(null, resolver, null, null, stack, seed), "cached")

    @Test fun probeTakesTheHookedRootWithoutEvaluatingIt() {
        val swapped = CountingModel()
        resolver.models[oldA] = swapped
        resolver.hook = java.util.function.Function { byCustomDataId(it) }
        val stack = skyblock("TERMINATOR")
        val root = ItemRoots.of(resolver, stack, ItemDisplayContext.GUI, null, null, 1)
        assertTrue(root.model === swapped, "root = the model the hook's id resolves to")
        assertEquals(oldA, root.id)
        assertEquals(0, swapped.updates + raw.updates, "a probe evaluates nothing")
        val calls = resolver.hookCalls
        assertTrue(ItemRoots.of(resolver, stack, ItemDisplayContext.GUI, null, null, 1) === root, "same instance, same version: reused")
        assertEquals(calls, resolver.hookCalls, "steady state runs no hook")
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().also { it.putString("id", "OTHER") }))
        resolver.models[oldB] = EmptyModel()
        assertTrue(ItemRoots.of(resolver, stack, ItemDisplayContext.GUI, null, null, 1).model === resolver.models[oldB], "in-place edit re-probes")
    }

    @Test fun hotbarStackOnlyRootIsTheHookedOne() {
        val a = EmptyModel()
        resolver.models[oldA] = a
        resolver.hook = java.util.function.Function { byCustomDataId(it) }
        val stack = skyblock("TERMINATOR")
        assertEquals(vanilla(stack, 1), gui(stack).modelIdentity, "GUI cache draws what vanilla + hook draws")
        assertEquals(0, raw.updates, "the stack's own item_model is never drawn")
        val calls = resolver.hookCalls
        gui(stack)
        assertEquals(calls, resolver.hookCalls, "hit: no hook, no resolution")
    }

    @Test fun hotbarPathRootIsWalkedFromTheHookedOne() {
        // the swapped root is a decision tree (vanilla bow: using_item / pull); the stack's own (Hypixel) root is another tree
        val swapped = EmptyModel()
        resolver.models[oldA] = swapped
        ItemModelInputs.BY_ROOT[swapped] = ItemModelInputs.PATH
        ItemModelInputs.BY_ROOT[raw] = ItemModelInputs.PATH
        resolver.hook = java.util.function.Function { byCustomDataId(it) }
        val stack = skyblock("TERMINATOR")
        assertEquals(vanilla(stack, 1), gui(stack).modelIdentity)
        assertEquals(0, raw.updates, "walked and resolved from the hooked root, not the Hypixel tree")
    }

    @Test fun pathLeafNeverCachedIsEvaluatedOncePerFrame() {
        val swapped = CountingModel()
        resolver.models[oldA] = swapped
        ItemModelInputs.BY_ROOT[swapped] = ItemModelInputs.PATH
        resolver.hook = java.util.function.Function { byCustomDataId(it) }
        val stack = skyblock("TERMINATOR")
        val probes = ItemRoots.probes
        for (frame in 1..3) {
            gui(stack)
            assertEquals(frame, swapped.updates, "one evaluation per frame")
        }
        assertEquals(probes + 1, ItemRoots.probes, "probed once per stack instance")
        assertEquals(0, raw.updates)
    }

    @Test fun equalVisualStacksWithDifferentHookedRootsDoNotShare() {
        // a hook that picks the root from a component the visual key ignores (lore): only the root tells them apart
        val a = EmptyModel()
        val b = EmptyModel()
        resolver.models[oldA] = a
        resolver.models[oldB] = b
        resolver.hook = { s -> if (s.get(DataComponents.LORE)?.lines()?.firstOrNull()?.string == "A") oldA else oldB }
        val first = skyblock("TERMINATOR", lore = "A")
        val second = skyblock("TERMINATOR", lore = "B")
        val sa = gui(first).modelIdentity
        val sb = gui(second).modelIdentity
        assertEquals(vanilla(first, 1), sa)
        assertEquals(vanilla(second, 1), sb)
        assertNotEquals(sa, sb, "the shared entry of the first must not serve the second")
    }

    @Test fun hookChangingItsAnswerFallsBackToVanillaAndReprobes() {
        val a = CountingModel()
        val b = CountingModel()
        resolver.models[oldA] = a
        resolver.models[oldB] = b
        ItemModelInputs.BY_ROOT[a] = ItemModelInputs.PATH
        ItemModelInputs.BY_ROOT[b] = ItemModelInputs.PATH
        resolver.hook = java.util.function.Function { byCustomDataId(it) }
        val stack = skyblock("TERMINATOR")
        gui(stack)
        resolver.hook = { oldB } // e.g. a pack disabler config change: same stack, other root
        val moved = ItemRoots.rootMoved
        gui(stack)
        assertEquals(moved + 1, ItemRoots.rootMoved)
        assertEquals(1, b.updates, "vanilla resolved the new root")
        gui(stack)
        assertEquals(2, b.updates)
        assertEquals(1, a.updates, "the stale root is never drawn again")
    }

    @Test fun heldMemoResolvesFromTheHookedRoot() {
        val swapped = CountingModel()
        resolver.models[oldA] = swapped
        ItemModelMemo.VERDICT[swapped] = -1
        ItemModelMemo.VERDICT[raw] = -1
        resolver.hook = java.util.function.Function { byCustomDataId(it) }
        val stack = skyblock("TERMINATOR")
        val out = HolderState()
        for (frame in 1..2) {
            assertTrue(ItemModelMemo.update(resolver, out, stack, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, null, null, 7))
            assertEquals(frame, swapped.updates, "one evaluation per frame")
        }
        assertEquals(0, raw.updates)
        assertEquals(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, out.`aeterna$displayContext`(), "resolved inside vanilla's updateForTopItem")
    }

    @Test fun heldMemoHitKeepsTheHookedLeaf() {
        val swapped = EmptyModel()
        resolver.models[oldA] = swapped
        ItemModelMemo.VERDICT[swapped] = -1
        resolver.hook = java.util.function.Function { byCustomDataId(it) }
        val stack = skyblock("TERMINATOR")
        val out = HolderState()
        val ctx = ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
        assertTrue(ItemModelMemo.update(resolver, out, stack, ctx, null, null, 7))
        val expected = TrackingItemStackRenderState().also { resolver.updateForTopItem(it, stack, ctx, null, null, 7) }.modelIdentity
        assertEquals(expected, out.modelIdentity)
        val hits = ItemModelMemo.hits
        val calls = resolver.hookCalls
        assertTrue(ItemModelMemo.update(resolver, out, stack, ctx, null, null, 7))
        assertEquals(hits + 1, ItemModelMemo.hits)
        assertEquals(calls, resolver.hookCalls, "memo hit: no hook, no resolution")
    }

    // PD4: a held/worn item's reuse record (stack + context only) must not outlive a clear of item roots, or a Pack Disabler /
    // Custom Textures toggle leaves the old look on an unchanged stack until the stack changes.
    @Test fun appearanceReuseRecordDiesWithTheRootGeneration() {
        val out = HolderState()
        val stack = skyblock("TERMINATOR")
        out.`aeterna$setResolvedFrom`(stack.copy(), ItemDisplayContext.THIRD_PERSON_RIGHT_HAND)
        assertNotNull(ItemAppearanceCache.currentRecord(out), "fresh record reused")
        val stale = ItemAppearanceCache.staleGeneration
        ItemRoots.clear() // what Aeterna.clearAllCaches runs for every pack / PD / Custom Textures change
        assertEquals(null, ItemAppearanceCache.currentRecord(out), "record from before the clear")
        assertEquals(stale + 1, ItemAppearanceCache.staleGeneration)
        assertEquals(null, out.`aeterna$resolvedFrom`(), "dropped, not kept for later")
    }

    // B3: the appearance cache's identity hit is ItemModelMemo's (object + count + component version): a stack edited in place
    // (same object) falls through to the full comparison and no longer matches its old copy
    @Test fun appearanceIdentityHitNeedsTheSameComponentVersion() {
        val out = HolderState()
        val stack = skyblock("TERMINATOR")
        val copy = stack.copy()
        out.`aeterna$setResolvedFrom`(copy, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND)
        out.`aeterna$setResolvedSource`(stack)
        assertTrue(ItemAppearanceCache.sameStack(out, copy, stack), "untouched source: identity hit")
        stack.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("edited in place"))
        assertFalse(ItemAppearanceCache.sameStack(out, copy, stack), "same object, new components: not the recorded look")
    }

    @Test fun appearanceClassificationUsesTheHookedRoot() {
        resolver.models[oldA] = EmptyModel()
        resolver.hook = java.util.function.Function { byCustomDataId(it) }
        val stack = skyblock("TERMINATOR")
        assertTrue(ItemAppearanceCache.isStackOnly(resolver, stack, ItemDisplayContext.GUI, null, null, 1), "hooked root is stack-only")
        resolver.hook = { null }
        ItemRoots.clear()
        assertTrue(!ItemAppearanceCache.isStackOnly(resolver, stack, ItemDisplayContext.GUI, null, null, 1), "the raw root (unknown model) is not")
    }

    private fun node(cls: Class<*>): ClassNode = ClassNode().also {
        val bytes = cls.classLoader.getResourceAsStream(cls.name.replace('.', '/') + ".class")
        assertNotNull(bytes, cls.name)
        ClassReader(bytes.readBytes()).accept(it, ClassReader.SKIP_FRAMES)
    }

    @Test fun cachesNeverReadTheRootThemselves() {
        for (cls in listOf(GuiItemCache::class.java, ItemModelMemo::class.java, ItemAppearanceCache::class.java, ItemModelInputs::class.java)) {
            for (m in node(cls).methods) {
                for (insn in m.instructions) {
                    if (insn is FieldInsnNode) {
                        assertTrue(!(insn.owner == "net/minecraft/core/component/DataComponents" && insn.name == "ITEM_MODEL"), "${cls.simpleName}.${m.name} reads ITEM_MODEL")
                    }
                    if (insn is MethodInsnNode) {
                        assertTrue(!(insn.owner.endsWith("ModelManager") && insn.name == "getItemModel"), "${cls.simpleName}.${m.name} looks up a root")
                    }
                }
            }
        }
    }

    @Test fun captureHookSitsAtTheRootUpdate() {
        val mixin = node(Class.forName("io.github.aeterna.mixin.ItemRootCaptureMixin", false, javaClass.classLoader))
        val handler = mixin.methods.single { it.name == "aeterna\$root" }
        val ann = handler.visibleAnnotations.single { it.desc.endsWith("WrapWithCondition;") }
        val at = (ann.values[ann.values.indexOf("at") + 1] as List<*>).map { (it as org.objectweb.asm.tree.AnnotationNode).values }
        val text = ann.values.toString() + at.toString()
        assertTrue("appendItemLayers" in text, text)
        assertTrue("Lnet/minecraft/client/renderer/item/ItemModel;update(" in text, text)
        assertTrue(handler.instructions.any { it is MethodInsnNode && it.owner == "io/github/aeterna/ItemRoots" && it.name == "intercept" })
    }
}
