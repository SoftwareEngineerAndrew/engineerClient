package io.github.aeterna

import com.engineerclient.render.ShaderHarness
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.QuadInstance
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.ShaderType
import io.github.aeterna.gpu.RetainedInstanceStream
import io.github.aeterna.gpu.RetainedItemEngine
import io.github.aeterna.gpu.RetainedPipelines
import io.github.aeterna.gpu.TwinShaders
import io.github.aeterna.gpu.RetainedTextEngine
import io.github.aeterna.hologram.HologramFastPath
import net.minecraft.client.gui.Font
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.item.ConditionalItemModel
import net.minecraft.client.renderer.item.ItemModel
import net.minecraft.client.renderer.item.ItemModelResolver
import net.minecraft.client.renderer.item.ItemStackRenderState
import net.minecraft.client.renderer.item.RangeSelectItemModel
import net.minecraft.client.renderer.item.properties.numeric.RangeSelectItemModelProperty
import net.minecraft.client.resources.model.geometry.BakedQuad
import net.minecraft.core.Direction
import net.minecraft.util.LightCoordsUtil
import net.minecraft.world.entity.ItemOwner
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Project F (item & name tag engine): every new mixin target against 26.3 bytecode, every equivalence the retained paths rely on
 * (instance record = shader input, emission / normal emulation = vanilla putBakedQuad, retained item mesh x instance = vanilla
 * bake incl. glint, name tag pose = vanilla, memo choices = vanilla node choices), mesh keys free of light, Tunables defaults.
 */
class ItemNameTagEngineTest {
    private fun node(internal: String): ClassNode = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream("$internal.class")
        assertNotNull(bytes, "$internal not on the test classpath")
        ClassReader(bytes.readBytes()).accept(it, ClassReader.SKIP_FRAMES)
    }

    private fun method(c: ClassNode, name: String, desc: String): MethodNode =
        c.methods.firstOrNull { it.name == name && it.desc == desc } ?: throw AssertionError("${c.name}.$name$desc missing in 26.3 bytecode")

    private fun calls(m: MethodNode, owner: String, name: String, desc: String? = null): List<Int> =
        m.instructions.toArray().withIndex().filter { (_, it) -> it is MethodInsnNode && it.owner == owner && it.name == name && (desc == null || it.desc == desc) }.map { it.index }

    private fun field(c: ClassNode, name: String, desc: String) =
        assertTrue(c.fields.any { it.name == name && it.desc == desc }, "${c.name}.$name $desc missing in 26.3 bytecode")

    // ---------------------------------------------------------------- Tunables

    @Test fun tunableDefaultsAreTheOldLiterals() {
        assertEquals(3.0, Tunables.DEF_NAMETAG_MIN_CULL_DIST) // MIN_CULL_DIST_SQ = 9
        assertEquals(0.6, Tunables.DEF_NAMETAG_HALF_WIDTH)
        assertEquals(0.3, Tunables.DEF_NAMETAG_LIFT)
        assertEquals(128, Tunables.DEF_NAMETAG_MAX_STEPS)
        assertEquals(0.9, Tunables.DEF_BODY_HEAD_FRAC)
        assertEquals(0.45, Tunables.DEF_BODY_HALF_WIDTH_FRAC)
        assertEquals(0.65, Tunables.DEF_BODY_CHEST_FRAC)
        assertEquals(250L, Tunables.DEF_NAMETAG_GPU_SETTLE_MS)
        assertEquals(5, Tunables.DEF_HOLOGRAM_RECHECK_TICKS)
        assertEquals(96, Tunables.DEF_ITEM_LEGACY_MIN_VERTICES)
        assertEquals(512, Tunables.DEF_ITEM_MESH_CAP)
        assertEquals(1024, Tunables.DEF_ITEM_QUAD_LIST_CAP)
        assertEquals(9.0, Tunables.DEF_NAMETAG_MIN_CULL_DIST * Tunables.DEF_NAMETAG_MIN_CULL_DIST)
        assertEquals(io.github.aeterna.gpu.ItemGpuBatchManager.MIN_DYNAMIC_GPU_VERTICES, Tunables.DEF_ITEM_LEGACY_MIN_VERTICES)
    }

    @Test fun settleAndDenyRecheckDecisions() {
        val t0 = 1_000_000_000L
        assertFalse(NameTagReplay.isSettledForGpu(0L, t0, 0L), "never READY = never settled")
        assertTrue(NameTagReplay.isSettledForGpu(t0, t0, 0L), "settle 0 = immediate")
        assertFalse(NameTagReplay.isSettledForGpu(t0, t0 + 249_999_999L, 250_000_000L))
        assertTrue(NameTagReplay.isSettledForGpu(t0, t0 + 250_000_000L, 250_000_000L))
        assertFalse(HologramFastPath.mayRecheckDenied(false, 100, 0, 5), "switch off = old permanent latch")
        assertFalse(HologramFastPath.mayRecheckDenied(true, 104, 100, 5))
        assertTrue(HologramFastPath.mayRecheckDenied(true, 105, 100, 5))
        assertTrue(HologramFastPath.mayRecheckDenied(true, 101, 100, 0), "interval clamps to >= 1 tick")
    }

    // ---------------------------------------------------------------- pipelines + instance records

    private fun derivedTwinSource(src: com.mojang.renderpearl.api.pipeline.RenderPipeline): String {
        val vsh = src.shaders[ShaderType.VERTEX]!!
        val text = javaClass.classLoader.getResource("assets/minecraft/shaders/${vsh.path}.vsh")!!.readText()
        val r = TwinShaders.transform(TwinShaders.Kind.ofVanilla(vsh)!!, text)
        assertTrue(r.ok(), "${src.location}: ${r.reason()}")
        return r.source()!!
    }

    @Test fun everyTwinCompilesAndLinksLikeInGame() {
        val sources = RetainedPipelines.textSources() + RetainedPipelines.itemSources()
        val paths = HashSet<String>()
        for (src in sources) {
            val twin = RetainedPipelines.buildTwin(src) ?: throw AssertionError("${src.location}: no twin")
            assertTrue(paths.add(RetainedPipelines.twinPath(src)), "${src.location}: twin location collides (optional pipelines are keyed by location)")
            assertEquals(src.shaders[ShaderType.FRAGMENT], twin.shaders[ShaderType.FRAGMENT], "${src.location}: fragment shader must stay vanilla's")
            assertEquals(src.vertexFormatBindings[0], twin.vertexFormatBindings[0])
            assertSame(RetainedPipelines.INSTANCE_FORMAT, twin.vertexFormatBindings[1])
            assertEquals(src.depthStencilState, twin.depthStencilState)
            assertEquals(src.colorTargetStates, twin.colorTargetStates)
            assertEquals(src.shaderDefines, twin.shaderDefines)
            assertEquals(src.bindGroupLayouts.toSet(), twin.bindGroupLayouts.toSet(), "${src.location}: bind groups (matched by uniform name, order free)")
            assertEquals(src.isCull, twin.isCull)
            ShaderHarness.validate(twin, derivedTwinSource(src))
        }
        assertEquals(sources.size, paths.size)
        // SPECIAL foil (pose-dependent glint UV) is deliberately not twinned
        assertNull(RetainedPipelines.buildTwin(net.minecraft.client.renderer.RenderPipelines.ITEM_CUTOUT_GLINT_SPECIAL))
    }

    @Test fun instanceRecordLayoutIsTheShaderInputLayout() {
        val f = RetainedPipelines.INSTANCE_FORMAT
        assertEquals(RetainedPipelines.INSTANCE_STRIDE, f.vertexSize)
        val offsets = mapOf("InstPose0" to 0, "InstPose1" to 16, "InstPose2" to 32, "InstNormal0" to 48, "InstNormal1" to 64,
            "InstNormal2" to 80, "InstLightOverlay" to 96, "InstColor" to 104, "InstPad" to 108)
        for ((n, o) in offsets) assertEquals(o, f.getElement(n)!!.offset(), n)
        val pose = Matrix4f().translation(1f, 2f, 3f).rotateXYZ(0.3f, -0.7f, 1.1f).scale(1.5f, 0.5f, 2f)
        val normal = Matrix3f(pose).invert().transpose()
        val b = ByteBuffer.allocate(RetainedPipelines.INSTANCE_STRIDE * 2).order(ByteOrder.nativeOrder())
        val light = LightCoordsUtil.pack(13, 7)
        RetainedInstanceStream.writeRecord(b, RetainedPipelines.INSTANCE_STRIDE, pose, normal, true, light, 0x000A0003, 0x80FF4020.toInt())
        val o = RetainedPipelines.INSTANCE_STRIDE
        val local = Vector3f(0.25f, -1.5f, 3f)
        val want = pose.transformPosition(Vector3f(local))
        fun row(base: Int, x: Float, y: Float, z: Float, w: Float) = b.getFloat(base) * x + b.getFloat(base + 4) * y + b.getFloat(base + 8) * z + b.getFloat(base + 12) * w
        assertEquals(want.x, row(o, local.x, local.y, local.z, 1f), 1e-5f)
        assertEquals(want.y, row(o + 16, local.x, local.y, local.z, 1f), 1e-5f)
        assertEquals(want.z, row(o + 32, local.x, local.y, local.z, 1f), 1e-5f)
        val n = normal.transform(Vector3f(0f, 1f, 0f))
        assertEquals(n.x, row(o + 48, 0f, 1f, 0f, 0f), 1e-5f)
        assertEquals(n.y, row(o + 64, 0f, 1f, 0f, 0f), 1e-5f)
        assertEquals(n.z, row(o + 80, 0f, 1f, 0f, 0f), 1e-5f)
        assertEquals(1f, b.getFloat(o + 60), "normalize flag")
        assertEquals(13 shl 4, b.getShort(o + 96).toInt())
        assertEquals(7 shl 4, b.getShort(o + 98).toInt())
        assertEquals(3, b.getShort(o + 100).toInt())
        assertEquals(10, b.getShort(o + 102).toInt())
        assertEquals(0xFF.toByte(), b.get(o + 104)); assertEquals(0x40.toByte(), b.get(o + 105)); assertEquals(0x20.toByte(), b.get(o + 106)); assertEquals(0x80.toByte(), b.get(o + 107))
    }

    @Test fun shaderEmulationMatchesVanilla() {
        val qi = QuadInstance()
        for (e in 0..15) {
            qi.setLightCoords(0)
            val meshUv2 = qi.getLightCoordsWithEmission(0, e)
            for (block in 0..255) for (sky in 0..255 step 3) {
                val light = LightCoordsUtil.smoothPack(block, sky)
                assertEquals(LightCoordsUtil.lightCoordsWithEmission(light, e), RetainedItemEngine.emulateLight(light, meshUv2), "light=$light e=$e")
            }
        }
        val m = BufferBuilder::class.java.getDeclaredMethod("normalIntValue", Float::class.javaPrimitiveType).apply { isAccessible = true }
        var c = -1.25f
        while (c <= 1.25f) {
            assertEquals(m.invoke(null, c) as Byte, RetainedItemEngine.quantizeNormal(c), "c=$c")
            c += 0.000731f
        }
        val src = derivedTwinSource(net.minecraft.client.renderer.RenderPipelines.ITEM_CUTOUT)
        assertTrue("max((light >> 4) & 15, emission >> 4) << 4" in src, "item twin emission rule changed: update emulateLight + this test")
        assertTrue("aeterna_UV2 = aeterna_light(InstLightOverlay.xy, UV2);" in src, "item twin light rebuild changed")
        assertTrue("ivec3(trunc(clamp(aeterna_n, -1.0, 1.0) * 127.0)) + 127" in src, "item twin normal quantization changed")
        assertFalse("aeterna_Color" in src, "item mesh color is vanilla's baked color (instance color white): not rebuilt")
    }

    // ---------------------------------------------------------------- items

    private fun quad(dir: Direction, emission: Int, tint: Int, z: Float): BakedQuad {
        // putBakedQuad reads only tintIndex / lightEmission: the sprite / layer / render types stay null (reflection: @NullMarked)
        val info = BakedQuad.MaterialInfo::class.java.declaredConstructors.single { it.parameterCount == 8 }
            .newInstance(null, null, null, null, null, tint, null, emission) as BakedQuad.MaterialInfo
        fun uv(u: Float, v: Float) = (java.lang.Float.floatToRawIntBits(u).toLong() shl 32) or (java.lang.Float.floatToRawIntBits(v).toLong() and 0xFFFFFFFFL)
        return BakedQuad(Vector3f(-0.5f, -0.25f, z), Vector3f(0.5f, -0.25f, z), Vector3f(0.5f, 0.75f, z), Vector3f(-0.5f, 0.75f, -z),
            uv(0.1f, 0.2f), uv(0.3f, 0.2f), uv(0.3f, 0.4f), uv(0.1f, 0.4f), dir, info)
    }

    private fun bake(pose: PoseStack.Pose, quads: List<BakedQuad>, tints: IntArray, light: Int, overlay: Int, identity: Boolean): ByteArray {
        ByteBufferBuilder(4096).use { mem ->
            val b = BufferBuilder(mem, PrimitiveTopology.QUADS, DefaultVertexFormat.ENTITY)
            if (identity) RetainedItemEngine.writeLocal(DefaultVertexFormat.ENTITY, quads, tints, b)
            else {
                val qi = QuadInstance()
                qi.setLightCoords(light); qi.setOverlayCoords(overlay)
                for (q in quads) { qi.setColor(RetainedItemEngine.layerColor(tints, q.materialInfo())); b.putBakedQuad(pose, q, qi) }
            }
            b.build()!!.use { md ->
                val vb = md.vertexBuffer()
                return ByteArray(vb.remaining()).also { vb.get(vb.position(), it) }
            }
        }
    }

    private fun trusted(p: PoseStack.Pose): Boolean =
        PoseStack.Pose::class.java.getDeclaredField("trustedNormals").apply { isAccessible = true }.getBoolean(p)

    // retained mesh (vanilla putBakedQuad, identity pose, light 0) x instance == vanilla putBakedQuad with the real pose / light /
    // overlay; the glint type draws the same vertices (STANDARD foil = same putBakedQuad, other render type), so this covers glint
    @Test fun retainedItemMeshTimesInstanceEqualsVanillaBake() {
        val quads = listOf(quad(Direction.NORTH, 0, -1, 0.1f), quad(Direction.UP, 9, 0, -0.2f), quad(Direction.EAST, 0, 1, 0.3f), quad(Direction.WEST, 15, 5, 0f))
        val tints = intArrayOf(0xFF336699.toInt(), 0x80FFFFFF.toInt())
        val format = DefaultVertexFormat.ENTITY
        val local = bake(PoseStack().last(), quads, tints, 0, 0, true)
        val count = quads.size * 4
        val rnd = java.util.Random(11)
        repeat(200) { i ->
            val stack = PoseStack()
            stack.translate(rnd.nextDouble() * 8 - 4, rnd.nextDouble() * 4 - 2, rnd.nextDouble() * 8 - 4)
            stack.rotate(Quaternionf().rotateXYZ(rnd.nextFloat() * 6f, rnd.nextFloat() * 6f, rnd.nextFloat() * 6f))
            if (i % 2 == 0) stack.scale(0.5f, 0.5f, 0.5f) else stack.scale(1.5f, 0.4f, 0.8f) // uniform keeps trusted normals
            val pose = stack.last()
            val light = LightCoordsUtil.pack(rnd.nextInt(16), rnd.nextInt(16))
            val overlay = rnd.nextInt(16) or (rnd.nextInt(16) shl 16)
            val vanilla = bake(pose, quads, tints, light, overlay, false)
            val emulated = RetainedItemEngine.emulate(local, format, count, pose.pose(), pose.normal(), !trusted(pose), light, overlay)
            assertTrue(VertexReplay.sameVertices(emulated, vanilla, format, count, 0f, 0f, 0f), "iteration $i: retained != vanilla (light=$light overlay=$overlay)")
        }
    }

    @Test fun itemMeshKeyHasNoPerDrawState() {
        val key = Class.forName("io.github.aeterna.gpu.RetainedItemEngine\$MeshKey")
        val fields = key.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("quads", "tints", "hash"), fields, "mesh key = quad list + tint colors only (light / overlay / pose / foil are per instance or per draw)")
        val build = RetainedTextEngine::class.java.declaredMethods.first { it.name == "build" }
        assertEquals(listOf(Font.PreparedText::class.java, Font.DisplayMode::class.java), build.parameterTypes.toList(), "name tag mesh = layout x mode, never light")
        assertEquals(Font.DisplayMode.entries.size, Font.DisplayMode.entries.map { RetainedTextEngine.meshSlot(it) }.toSet().size)
    }

    @Test fun prepareMainSubmitNeverSeesOutlines() {
        val c = node("net/minecraft/client/renderer/feature/ItemFeatureRenderer")
        val m = c.methods.first { it.name == "prepareSubmit" }
        assertEquals(1, calls(m, c.name, "prepareOutlineSubmit").size)
        assertEquals(1, calls(m, c.name, "prepareMainSubmit").size)
        val main = c.methods.first { it.name == "prepareMainSubmit" }
        assertEquals(1, calls(main, "com/mojang/blaze3d/vertex/VertexConsumer", "putBakedQuad").size)
        assertEquals(1, calls(main, "com/mojang/blaze3d/vertex/VertexConsumer", "putBakedQuadWithGlint").size)
    }

    // ---------------------------------------------------------------- name tags

    @Test fun nameTagPoseIsVanillas() {
        val vanilla = node("net/minecraft/client/renderer/SubmitNodeCollection").methods.single { it.name == "submitNameTag" }
        val ours = node("io/github/aeterna/HologramNameTags").methods.first { it.name == "applyNameTagPose" }
        fun poseOps(m: MethodNode) = m.instructions.toArray().filter { it is MethodInsnNode && it.owner == "com/mojang/blaze3d/vertex/PoseStack" && it.name != "pushPose" && it.name != "popPose" && it.name != "last" }
            .map { (it as MethodInsnNode).name + it.desc }
        fun consts(m: MethodNode) = m.instructions.toArray().filterIsInstance<LdcInsnNode>().map { it.cst }.filter { it is Float || it is Double }
        assertEquals(poseOps(vanilla), poseOps(ours))
        assertTrue(consts(ours).all { it in consts(vanilla) }, "constants ${consts(ours)} vs vanilla ${consts(vanilla)}")
        val rnd = java.util.Random(3)
        repeat(50) {
            val att = Vec3(rnd.nextDouble() * 100 - 50, rnd.nextDouble() * 100, rnd.nextDouble() * 100 - 50)
            val q = Quaternionf().rotateXYZ(rnd.nextFloat() * 6f, rnd.nextFloat() * 6f, rnd.nextFloat() * 6f)
            val a = PoseStack(); a.translate(att.x, att.y + 0.5, att.z); a.rotate(q); a.scale(0.025f, -0.025f, 0.025f)
            val b = PoseStack(); HologramNameTags.applyNameTagPose(b, att, q)
            assertEquals(a.last().pose(), b.last().pose())
        }
        assertEquals(0.625f, HologramNameTags.textAlpha(0.5f))
        assertEquals(0.5f, HologramNameTags.textAlpha(0f))
    }

    // Hide Nametag Background / Shadowed Nametag (NametagStyleMixin) rewrite SubmitNodeCollection.nameTag's Text: the direct hologram
    // path must take every part from that factory, or the settings silently stop applying while the Render Engine is on.
    @Test fun directTagPartsComeFromVanillasNameTagFactory() {
        val snc = node("net/minecraft/client/renderer/SubmitNodeCollection")
        val factory = snc.methods.single { it.name == "nameTag" }
        assertEquals(3, calls(snc.methods.single { it.name == "submitNameTag" }, snc.name, "nameTag", factory.desc).size)

        val style = node("com/engineerclient/mixin/NametagStyleMixin")
        val styleTargets = style.methods.flatMap { m -> (m.visibleAnnotations.orEmpty() + m.invisibleAnnotations.orEmpty())
            .filter { it.desc == "Lorg/spongepowered/asm/mixin/injection/ModifyArg;" }
            .map { a -> (a.values.chunked(2).first { it[0] == "method" }[1] as List<*>).single() } }
        assertEquals(listOf("nameTag", "nameTag"), styleTargets)

        val invoker = node("io/github/aeterna/mixin/SubmitNodeCollectionInvoker").methods.single { it.name == "aeterna\$nameTag" }
        assertEquals(factory.desc, invoker.desc)

        val direct = node("io/github/aeterna/HologramNameTags").methods.single { it.name == "submitDirect" }
        assertEquals(3, calls(direct, "io/github/aeterna/mixin/SubmitNodeCollectionInvoker", "aeterna\$nameTag", factory.desc).size)
        val own = direct.instructions.toArray().filterIsInstance<MethodInsnNode>().filter {
            it.owner == "net/minecraft/client/renderer/feature/TextFeatureRenderer\$Content\$Text" && it.name == "<init>"
                || it.owner == "io/github/aeterna/TextLayoutCache" && it.name == "layoutFor"
        }
        assertTrue(own.isEmpty(), "submitDirect builds tag text itself: ${own.map { it.owner + "." + it.name + it.desc }}")
    }

    @Test fun nameTagHookTargetsExist() {
        val glyph = node("net/minecraft/client/renderer/feature/TextFeatureRenderer\$GlyphRenderer")
        val accept = glyph.methods.first { it.name == "acceptRenderable" }
        assertEquals(1, calls(accept, "net/minecraft/client/gui/font/TextRenderable", "render", "(Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/vertex/VertexConsumer;IZ)V").size)
        val extractor = method(node("net/minecraft/client/renderer/extract/LevelExtractor"), "extractEntity",
            "(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;")
        assertEquals(1, calls(extractor, "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "extractEntity",
            "(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;").size)
        val er = node("net/minecraft/client/renderer/entity/EntityRenderer")
        val create = method(er, "createRenderState", "(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;")
        assertEquals(1, calls(create, er.name, "finalizeRenderState").size)
        // FreshStateMark moved from finalizeRenderState RETURN to createRenderState's return: only valid while that is its only caller
        val callers = er.methods.filter { calls(it, er.name, "finalizeRenderState").isNotEmpty() }.map { it.name + it.desc }
        assertEquals(listOf(create.name + create.desc), callers)
        field(node("com/mojang/blaze3d/vertex/PoseStack\$Pose"), "trustedNormals", "Z")
    }

    // ---------------------------------------------------------------- item model memo

    @Test fun memoTargetsExist() {
        val resolver = "net/minecraft/client/renderer/item/ItemModelResolver"
        val desc = "(Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;Lnet/minecraft/world/entity/LivingEntity;)V"
        assertTrue(calls(node("net/minecraft/client/renderer/entity/state/ArmedEntityRenderState").methods.first { it.name == "extractArmedEntityRenderState" }, resolver, "updateForLiving", desc).isNotEmpty())
        val living = node("net/minecraft/client/renderer/entity/LivingEntityRenderer")
        assertTrue(calls(method(living, "extractRenderState", "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V"), resolver, "updateForLiving", desc).isNotEmpty())
        val r = node(resolver)
        val top = r.methods.first { it.name == "updateForTopItem" }
        val clear = calls(top, "net/minecraft/client/renderer/item/ItemStackRenderState", "clear")
        val append = calls(top, resolver, "appendItemLayers")
        assertTrue(clear.size == 1 && append.size == 1 && clear[0] < append[0], "updateForTopItem = clear, displayContext, appendItemLayers")
        assertTrue(top.instructions.any { it is FieldInsnNode && it.name == "displayContext" })
        val layers = r.methods.first { it.name == "appendItemLayers" }
        val oversized = calls(layers, "net/minecraft/client/renderer/item/ItemStackRenderState", "setOversizedInGui")
        val update = calls(layers, "net/minecraft/client/renderer/item/ItemModel", "update")
        assertTrue(oversized.size == 1 && update.size == 1 && oversized[0] < update[0])
        for ((cls, prop, fields) in listOf(
            Triple("SelectItemModel", "net/minecraft/client/renderer/item/properties/select/SelectItemModelProperty", listOf("property" to "Lnet/minecraft/client/renderer/item/properties/select/SelectItemModelProperty;", "models" to "Lnet/minecraft/client/renderer/item/SelectItemModel\$ModelSelector;")),
            Triple("ConditionalItemModel", "net/minecraft/client/renderer/item/properties/conditional/ItemModelPropertyTest", listOf("property" to "Lnet/minecraft/client/renderer/item/properties/conditional/ItemModelPropertyTest;", "onTrue" to "Lnet/minecraft/client/renderer/item/ItemModel;", "onFalse" to "Lnet/minecraft/client/renderer/item/ItemModel;")),
            Triple("RangeSelectItemModel", "net/minecraft/client/renderer/item/properties/numeric/RangeSelectItemModelProperty", listOf("property" to "Lnet/minecraft/client/renderer/item/properties/numeric/RangeSelectItemModelProperty;", "scale" to "F", "thresholds" to "[F", "models" to "[Lnet/minecraft/client/renderer/item/ItemModel;", "fallback" to "Lnet/minecraft/client/renderer/item/ItemModel;")),
        )) {
            val c = node("net/minecraft/client/renderer/item/$cls")
            for ((n, d) in fields) field(c, n, d)
            // vanilla: identity element first, then exactly one property evaluation (the memo evaluates each node's property once)
            val upd = c.methods.first { it.name == "update" }
            val id = calls(upd, "net/minecraft/client/renderer/item/ItemStackRenderState", "appendModelIdentityElement")
            val get = calls(upd, prop, "get")
            assertTrue(id.size == 1 && get.size == 1 && id[0] < get[0], "$cls.update shape changed")
        }
        val state = node("net/minecraft/client/renderer/item/ItemStackRenderState")
        field(state, "activeLayerCount", "I")
        field(state, "layers", "[Lnet/minecraft/client/renderer/item/ItemStackRenderState\$LayerRenderState;")
        field(state, "oversizedInGui", "Z")
        field(state, "displayContext", "Lnet/minecraft/world/item/ItemDisplayContext;")
        val layer = node("net/minecraft/client/renderer/item/ItemStackRenderState\$LayerRenderState")
        for ((n, d) in listOf("quads" to "Lnet/minecraft/client/resources/model/geometry/ItemQuads;", "usesBlockLight" to "Z",
            "itemTransform" to "Lnet/minecraft/client/resources/model/cuboid/ItemTransform;", "foilType" to "Lnet/minecraft/client/renderer/item/ItemStackRenderState\$FoilType;",
            "tintLayers" to "Lit/unimi/dsi/fastutil/ints/IntList;", "specialRenderer" to "Lnet/minecraft/client/renderer/special/SpecialModelRenderer;",
            "argumentForSpecialRendering" to "Ljava/lang/Object;")) field(layer, n, d)
    }

    @Test fun rangeIndexIsVanillas() {
        val m = RangeSelectItemModel::class.java.getDeclaredMethod("lastIndexLessOrEqual", FloatArray::class.java, Float::class.javaPrimitiveType).apply { isAccessible = true }
        val rnd = java.util.Random(5)
        for (len in listOf(0, 1, 2, 5, 15, 16, 17, 40)) repeat(300) {
            val t = FloatArray(len) { rnd.nextFloat() * 10f }.also { it.sort() }
            if (len > 3 && rnd.nextBoolean()) t[2] = t[1] // duplicates
            val v = when (rnd.nextInt(5)) { 0 -> if (len > 0) t[rnd.nextInt(len)] else 0f; 1 -> -1f; 2 -> 20f; else -> rnd.nextFloat() * 10f }
            assertEquals(m.invoke(null, t, v) as Int, ItemModelMemo.rangeIndex(t, v), "len=$len v=$v t=${t.contentToString()}")
        }
    }

    // the memo's per-kind choice (range: rangeChild, condition: onTrue/onFalse) lands on the same leaf as vanilla's update
    @Test fun memoChoicesAreVanillas() {
        val thresholds = floatArrayOf(0f, 0.65f, 0.9f)
        val leaves = Array(3) { MemoStubs.Leaf() }
        val models: Array<ItemModel> = arrayOf(*leaves)
        val fallback = MemoStubs.Leaf()
        val prop = MemoStubs.RangeValue()
        val ctor = RangeSelectItemModel::class.java.declaredConstructors.first { it.parameterCount == 5 }.apply { isAccessible = true }
        val scale = 0.05f
        val range = ctor.newInstance(prop, scale, thresholds, models, fallback) as RangeSelectItemModel
        val out = ItemStackRenderState()
        for (raw in listOf(-5f, 0f, 1f, 12.9f, 13f, 17.9f, 18f, 100f, Float.NaN)) {
            prop.value = raw
            (leaves.toList() + fallback).forEach { it.hits = 0 }
            MemoStubs.update(range, out)
            val vanilla = (leaves.toList() + fallback).single { it.hits == 1 }
            assertSame(vanilla, ItemModelMemo.rangeChild(thresholds, models, fallback, raw * scale), "raw=$raw")
        }
        val t = MemoStubs.Leaf(); val f = MemoStubs.Leaf()
        val cond = MemoStubs.Cond()
        val c = ConditionalItemModel(cond, t, f)
        for (v in listOf(true, false)) {
            cond.value = v; t.hits = 0; f.hits = 0
            MemoStubs.update(c, out)
            assertEquals(if (v) 1 else 0, t.hits); assertEquals(if (v) 0 else 1, f.hits)
        }
    }
}
