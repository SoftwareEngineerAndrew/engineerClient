package io.github.aeterna.residency

import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.SharedConstants
import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.SkullBlockEntity
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * C4-1: skull light is event-driven. Kept (cached / GPU-retained) skulls are indexed by section; the client light swap reports the
 * sections it publishes and residents there whose light coords moved are invalidated + the block entity filter bumped
 * synchronously (before this frame's extraction). Pins the index / dedupe / invalidation rules and every vanilla premise the
 * design rests on (visible light data only changes in swapSectionMap, which runs in ClientLevel.update before extraction, and
 * vanilla's skull light read depends on nothing but the block state + the light engine at that position).
 */
class SkullLightEventTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    @AfterTest
    fun restore() {
        BlockEntityFilter.onUnload()
        BlockEntityFilter.renderThread = java.util.function.BooleanSupplier { net.minecraft.client.Minecraft.getInstance().isSameThread() }
        BlockEntityFilter.inputSource = java.util.function.Supplier { BlockEntityFilter.liveInputs() }
    }

    private fun cachedSkull(x: Int, y: Int, z: Int, light: Int): SkullBlockResident {
        val skull = SkullBlockEntity(BlockPos(x, y, z), Blocks.SKELETON_SKULL.defaultBlockState())
        val r = SkullBlockResident(skull)
        r.cachedExtractState = SkullBlockRenderState()
        r.lastLightCoords = light
        BlockEntityFilter.track(r)
        return r
    }

    private fun section(r: SkullBlockResident) = r.sectionKey

    @Test
    fun lightChangeInvalidatesOnlyResidentsOfReportedSectionsWhoseLightMoved() {
        BlockEntityFilter.onUnload()
        BlockEntityFilter.renderThread = java.util.function.BooleanSupplier { true }
        val fixed = BlockEntityFilter.Inputs()
        BlockEntityFilter.inputSource = java.util.function.Supplier { fixed }
        val a = cachedSkull(1, 64, 1, 0x00F000F0)        // section (0,4,0), light will move
        val b = cachedSkull(2, 65, 3, 0x00A000A0)        // same section, light unchanged
        val c = cachedSkull(40, 64, 40, 0x00F000F0)      // other section, not reported
        assertEquals(2, BlockEntityFilter.indexedSectionCount())
        assertTrue(BlockEntityFilter.wantsLightSections())

        val now = mapOf(a to 0x00500050, b to 0x00A000A0, c to 0)
        val inv0 = BlockEntityFilter.lightInvalidations
        val bump0 = BlockEntityFilter.BUMPS[BlockEntityFilter.BUMP_LIGHT]
        val k0 = BlockEntityFilter.key(true)
        // both of the swap's sets report the same section (dedupe) + a section without residents
        BlockEntityFilter.noteLightSections(sets(section(a), SectionPos.asLong(-5, 2, -5)), sets(section(a)))
        BlockEntityFilter.flushPending { r -> now[r] ?: BlockEntityFilter.LightProbe.SKIP }

        assertNull(a.cachedExtractState, "moved light -> cached state dropped, vanilla re-extracts this frame")
        assertNotNull(b.cachedExtractState, "unchanged light keeps its cache (neighbour sections are reported too)")
        assertNotNull(c.cachedExtractState, "unreported section untouched")
        assertEquals(1, BlockEntityFilter.lightInvalidations - inv0)
        assertEquals(1, BlockEntityFilter.BUMPS[BlockEntityFilter.BUMP_LIGHT] - bump0)
        assertTrue(BlockEntityFilter.key(true) != k0, "filter key moved: the section's list is rebuilt in the same frame")

        // pending is consumed: a later swap without reports re-reads nothing
        val checks = BlockEntityFilter.lightChecks
        BlockEntityFilter.flushPending { throw AssertionError("nothing pending, nothing read") }
        assertEquals(checks, BlockEntityFilter.lightChecks)
    }

    @Test
    fun offThreadSwapIsRefusedLoudlyAndDropsPending() {
        BlockEntityFilter.onUnload()
        val a = cachedSkull(1, 64, 1, 1)
        BlockEntityFilter.renderThread = java.util.function.BooleanSupplier { false }
        val off0 = BlockEntityFilter.lightOffThread
        BlockEntityFilter.noteLightSections(sets(section(a)), sets())
        BlockEntityFilter.flushPending { 2 }
        assertEquals(1, BlockEntityFilter.lightOffThread - off0)
        assertNotNull(a.cachedExtractState)
        BlockEntityFilter.renderThread = java.util.function.BooleanSupplier { true }
        BlockEntityFilter.flushPending { throw AssertionError("pending was dropped") }
    }

    private fun sets(vararg keys: Long) = LongOpenHashSet().also { s -> keys.forEach { s.add(it) } }

    @Test
    fun noSkullsKeptMeansNothingIsNoted() {
        BlockEntityFilter.onUnload()
        assertFalse(BlockEntityFilter.wantsLightSections())
        val seen = BlockEntityFilter.lightSectionsSeen
        val probes = BlockEntityFilter.lightProbes
        BlockEntityFilter.noteLightSections(sets(0L), sets(0L))
        BlockEntityFilter.renderThread = java.util.function.BooleanSupplier { true }
        BlockEntityFilter.flushPending { throw AssertionError("no residents") }
        assertEquals(0, BlockEntityFilter.lightSectionsSeen - seen)
        assertEquals(0, BlockEntityFilter.lightProbes - probes)
    }

    // vanilla clear()s both sets each swap and fastutil's clear keeps the table: the old forEach walk cost the session's
    // high-water capacity every frame (JFR: the scan loop, not the consumer). Work is per indexed section, whatever the capacity.
    @Test
    fun swapCostIsPerIndexedSectionNotPerSetCapacity() {
        BlockEntityFilter.onUnload()
        BlockEntityFilter.renderThread = java.util.function.BooleanSupplier { true }
        val a = cachedSkull(1, 64, 1, 1)
        val b = cachedSkull(40, 64, 40, 1)
        val changed = LongOpenHashSet()
        val affected = LongOpenHashSet()
        for (i in 1..200_000L) changed.add(SectionPos.asLong(1000 + i.toInt(), 0, 0))
        changed.clear()
        assertTrue(changed.isEmpty())

        val probes0 = BlockEntityFilter.lightProbes
        BlockEntityFilter.noteLightSections(changed, affected)
        assertEquals(0, BlockEntityFilter.lightProbes - probes0, "empty swap: nothing probed")

        changed.add(section(b))
        changed.add(SectionPos.asLong(-9, 1, -9))
        val seen0 = BlockEntityFilter.lightSectionsSeen
        BlockEntityFilter.noteLightSections(changed, affected)
        assertEquals(2, BlockEntityFilter.lightProbes - probes0, "one probe per indexed section")
        assertEquals(1, BlockEntityFilter.lightSectionsSeen - seen0)
        val read = ArrayList<SkullBlockResident>()
        BlockEntityFilter.flushPending { r -> read += r; 1 }
        assertEquals(listOf(b), read, "only the published section's resident is re-read")
        assertNotNull(a.cachedExtractState)
    }

    @Test
    fun sectionIndexFollowsTrackAndUnload() {
        BlockEntityFilter.onUnload()
        BlockEntityFilter.renderThread = java.util.function.BooleanSupplier { true }
        val a = cachedSkull(1, 64, 1, 1)
        cachedSkull(2, 64, 2, 1)                         // same section: indexed once
        cachedSkull(40, 64, 40, 1)
        assertEquals(2, BlockEntityFilter.indexedSectionCount())
        val probes0 = BlockEntityFilter.lightProbes
        BlockEntityFilter.noteLightSections(sets(section(a)), sets())
        assertEquals(2, BlockEntityFilter.lightProbes - probes0)
        BlockEntityFilter.flushPending { 1 }
        BlockEntityFilter.onUnload()
        val probes1 = BlockEntityFilter.lightProbes
        BlockEntityFilter.noteLightSections(sets(section(a)), sets(section(a)))
        assertEquals(0, BlockEntityFilter.lightProbes - probes1, "unload drops the section keys with the index")
    }

    // R7: the swap probes each kept section with contains instead of walking both change sets; the noted sections must be
    // exactly (changed U affected) intersected with the kept sections, as the old walk produced, for random sets.
    @Test
    fun swapProbeNotesExactlyWhatTheOldSetWalkNoted() {
        val rnd = java.util.Random(7)
        repeat(200) {
            BlockEntityFilter.onUnload()
            BlockEntityFilter.renderThread = java.util.function.BooleanSupplier { true }
            val kept = (0 until 1 + rnd.nextInt(12)).map { cachedSkull(rnd.nextInt(20) * 16, 64 + rnd.nextInt(3) * 16, rnd.nextInt(20) * 16, 1) }
            assertTrue(BlockEntityFilter.sectionKeysMatchIndex())
            val keptKeys = kept.map { it.sectionKey }.toSet()
            val changed = LongOpenHashSet()
            val affected = LongOpenHashSet()
            for (k in keptKeys) if (rnd.nextInt(3) == 0) changed.add(k) else if (rnd.nextInt(3) == 0) affected.add(k)
            repeat(rnd.nextInt(400)) { changed.add(SectionPos.asLong(rnd.nextInt(200) - 100, rnd.nextInt(24), rnd.nextInt(200) - 100)) }
            repeat(rnd.nextInt(400)) { affected.add(SectionPos.asLong(rnd.nextInt(200) - 100, rnd.nextInt(24), rnd.nextInt(200) - 100)) }
            val expected = HashSet<Long>()
            changed.forEach(java.util.function.LongConsumer { k -> if (k in keptKeys) expected += k })
            affected.forEach(java.util.function.LongConsumer { k -> if (k in keptKeys) expected += k })
            BlockEntityFilter.noteLightSwap(changed, affected)
            val read = HashSet<Long>()
            BlockEntityFilter.flushPending { r -> read += r.sectionKey; BlockEntityFilter.LightProbe.SKIP }
            assertEquals(expected, read)
        }
    }

    @Test
    fun emptySwapsProbeNothingAndTheKeyListTracksTheIndex() {
        BlockEntityFilter.onUnload()
        val a = cachedSkull(1, 64, 1, 1)
        val b = cachedSkull(40, 64, 40, 1)
        val empty = LongOpenHashSet()
        val probes = BlockEntityFilter.lightProbes
        val skipped = BlockEntityFilter.lightSwapsEmpty
        BlockEntityFilter.noteLightSwap(empty, empty)
        assertEquals(probes, BlockEntityFilter.lightProbes)
        assertEquals(1, BlockEntityFilter.lightSwapsEmpty - skipped)
        assertTrue(BlockEntityFilter.sectionKeysMatchIndex())
        // the lifecycle pass untracks a resident (TRACKED index 0 = a, alone in its section): its section key goes with it
        val untrack = BlockEntityFilter::class.java.getDeclaredMethod("untrack", Int::class.javaPrimitiveType).apply { isAccessible = true }
        untrack.invoke(null, 0)
        assertTrue(BlockEntityFilter.sectionKeysMatchIndex())
        assertEquals(1, BlockEntityFilter.indexedSectionCount())
        val changed = LongOpenHashSet(longArrayOf(a.sectionKey, b.sectionKey))
        BlockEntityFilter.renderThread = java.util.function.BooleanSupplier { true }
        BlockEntityFilter.noteLightSwap(changed, empty)
        val read = HashSet<Long>()
        BlockEntityFilter.flushPending { r -> read += r.sectionKey; BlockEntityFilter.LightProbe.SKIP }
        assertEquals(setOf(b.sectionKey), read, "an untracked section is never probed")
        BlockEntityFilter.onUnload()
        assertTrue(BlockEntityFilter.sectionKeysMatchIndex())
        assertFalse(BlockEntityFilter.wantsLightSections())
    }

    @Test
    fun swapHookNeverWalksTheLightStorageSets() {
        val mixin = node("io/github/aeterna/mixin/LightSectionSwapMixin")
        val hook = mixin.methods.first { it.name == "aeterna\$noteLightSections" }
        val walks = hook.instructions.toArray().filterIsInstance<MethodInsnNode>().filter { it.name == "forEach" || it.name == "iterator" }
        assertTrue(walks.isEmpty(), "the swap hook walks a light set again: $walks")
        assertTrue(hook.instructions.toArray().filterIsInstance<MethodInsnNode>().any { it.name == "noteLightSwap" })
    }

    // B2: the entity / hologram light epoch is bumped only where the client light storages publish new data, so a refresh after a
    // bump always reads the new light (the old entry-point bumps ran before publication)
    @Test
    fun lightEpochIsBumpedOnlyWhereLightIsPublished() {
        val callers = java.nio.file.Files.walk(java.nio.file.Path.of("src")).use { paths ->
            paths.filter { val n = it.toString(); n.endsWith(".java") || n.endsWith(".kt") }
                .filter { "bumpLightEpoch()" in java.nio.file.Files.readString(it) }
                .map { it.fileName.toString() }.toList()
        }
        assertEquals(setOf("LightSectionSwapMixin.java", "RenderStateCache.java"), callers.toSet())
        val mixin = node("io/github/aeterna/mixin/LightSectionSwapMixin")
        val flush = mixin.methods.first { it.name == "aeterna\$flushLightSections" }
        assertTrue(flush.instructions.toArray().filterIsInstance<MethodInsnNode>().any { it.name == "bumpLightEpoch" })
    }

    @Test
    fun tickSweepConstantIsGone() {
        assertTrue(io.github.aeterna.Tunables::class.java.declaredFields.none { it.name.contains("skullLight", ignoreCase = true) || it.name.contains("SKULL_LIGHT") },
            "the 10-tick skull light sweep and its guessed constant are replaced by light events")
        assertTrue("\"LightSectionSwapMixin\"" in (javaClass.classLoader.getResourceAsStream("aeterna.mixins.json")?.readBytes()?.decodeToString()
            ?: java.io.File("src/resources/aeterna.mixins.json").readText()))
    }

    // ---------------------------------------------------------------- vanilla premises (26.3 bytecode)

    private fun node(internal: String): ClassNode = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream("$internal.class")
        assertNotNull(bytes, "$internal not on the test classpath")
        ClassReader(bytes.readBytes()).accept(it, ClassReader.SKIP_FRAMES)
    }

    private fun method(c: ClassNode, name: String, desc: String): MethodNode =
        c.methods.firstOrNull { it.name == name && it.desc == desc } ?: throw AssertionError("${c.name}.$name$desc missing in 26.3 bytecode")

    private fun calls(m: MethodNode, owner: String, name: String): List<Int> =
        m.instructions.toArray().withIndex().filter { (_, it) -> it is MethodInsnNode && it.owner == owner && it.name == name }.map { it.index }

    @Test
    fun swapSectionMapIsTheMixinTargetAndPublishesBothSets() {
        val storage = node("net/minecraft/world/level/lighting/LayerLightSectionStorage")
        for ((n, d) in listOf("chunkSource" to "Lnet/minecraft/world/level/chunk/LightChunkGetter;",
            "changedSections" to "Lit/unimi/dsi/fastutil/longs/LongSet;", "sectionsAffectedByLightUpdates" to "Lit/unimi/dsi/fastutil/longs/LongSet;")) {
            assertTrue(storage.fields.any { it.name == n && it.desc == d }, "LayerLightSectionStorage.$n $d")
        }
        val swap = method(storage, "swapSectionMap", "()V")
        assertTrue(calls(swap, "net/minecraft/world/level/chunk/LightChunkGetter", "onLightUpdate").isNotEmpty(), "onLightUpdate fires from swapSectionMap")
        assertTrue(calls(swap, "net/minecraft/world/level/lighting/DataLayerStorageMap", "copy").isNotEmpty(), "visible data is published in swapSectionMap")
        // the client's onLightUpdate is exactly vanilla's terrain re-mesh request for the section
        val cache = node("net/minecraft/client/multiplayer/ClientChunkCache")
        val onLight = method(cache, "onLightUpdate", "(Lnet/minecraft/world/level/LightLayer;Lnet/minecraft/core/SectionPos;)V")
        assertTrue(calls(onLight, "net/minecraft/client/renderer/extract/LevelExtractor", "setSectionDirty").isNotEmpty())
    }

    @Test
    fun clientLightRunsBeforeExtractionEveryFrame() {
        val level = node("net/minecraft/client/multiplayer/ClientLevel")
        val update = method(level, "update", "()V")
        assertTrue(calls(update, "net/minecraft/world/level/lighting/LevelLightEngine", "runLightUpdates").isNotEmpty())
        val mc = node("net/minecraft/client/Minecraft")
        // the frame method (runTick) is the one calling both
        val frame = mc.methods.filter { calls(it, "net/minecraft/client/multiplayer/ClientLevel", "update").isNotEmpty() }
        assertEquals(1, frame.size, "exactly one Minecraft method runs ClientLevel.update: ${frame.map { it.name }}")
        val upd = calls(frame[0], "net/minecraft/client/multiplayer/ClientLevel", "update")
        val extract = calls(frame[0], "net/minecraft/client/renderer/GameRenderer", "extract")
        assertTrue(extract.isNotEmpty() && upd.min() < extract.min(), "light swap (ClientLevel.update) precedes GameRenderer.extract in ${frame[0].name}: update@$upd extract@$extract")
    }

    @Test
    fun vanillaSkullLightReadIsBlockStatePlusLightEngineOnly() {
        val util = node("net/minecraft/util/LightCoordsUtil")
        val get = method(util, "getLightCoords", "(Lnet/minecraft/util/LightCoordsUtil\$BrightnessGetter;Lnet/minecraft/world/level/BlockAndLightGetter;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)I")
        val owners = get.instructions.toArray().filterIsInstance<MethodInsnNode>().map { it.owner + "." + it.name }.toSet()
        assertEquals(setOf("net/minecraft/world/level/block/state/BlockState.emissiveRendering", "net/minecraft/util/LightCoordsUtil\$BrightnessGetter.packedBrightness",
            "net/minecraft/util/LightCoordsUtil.block", "net/minecraft/world/level/block/state/BlockState.getLightEmission", "net/minecraft/util/LightCoordsUtil.withBlock"), owners)
        val getter = node("net/minecraft/util/LightCoordsUtil\$BrightnessGetter")
        val lambda = getter.methods.first { it.name.startsWith("lambda\$") }
        assertEquals(setOf("getBrightness", "pack"), lambda.instructions.toArray().filterIsInstance<MethodInsnNode>().map { it.name }.toSet())
    }
}
