package io.github.aeterna

import com.engineerclient.render.ShaderHarness
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.ShaderType
import com.mojang.renderpearl.api.vertex.VertexFormat
import io.github.aeterna.gpu.RetainedModelEngine
import io.github.aeterna.gpu.TwinShaders
import io.github.aeterna.gpu.RetainedPipelines
import io.github.aeterna.gpu.TranslucentReorderGate
import io.github.aeterna.gpu.VertexRangeAllocator
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.model.geom.builders.CubeDeformation
import net.minecraft.client.model.geom.builders.LayerDefinition
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.BasicInterpreter
import org.objectweb.asm.tree.analysis.BasicValue
import org.objectweb.asm.tree.analysis.Interpreter
import org.objectweb.asm.tree.analysis.Value
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Project J (entity engine): every new mixin target against 26.3 bytecode; the instancing equivalence (part mesh x instance record =
 * vanilla ModelPart.render output for random poses, visibility, skipDraw, non-uniform scale); twins of every entity / outline
 * pipeline compile and link; the pose-only refresh decisions; the per-frame field set derived by a partialTick taint analysis of
 * vanilla's extract chain (pinned); Tunables defaults.
 */
class EntityEngineTest {
    private fun node(internal: String): ClassNode = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream("$internal.class")
        assertNotNull(bytes, "$internal not on the test classpath")
        ClassReader(bytes.readBytes()).accept(it, ClassReader.SKIP_FRAMES)
    }

    private fun nodeOrNull(internal: String): ClassNode? {
        val bytes = javaClass.classLoader.getResourceAsStream("$internal.class") ?: return null
        return ClassNode().also { ClassReader(bytes.readBytes()).accept(it, ClassReader.SKIP_FRAMES) }
    }

    private fun method(c: ClassNode, name: String, desc: String): MethodNode =
        c.methods.firstOrNull { it.name == name && it.desc == desc } ?: throw AssertionError("${c.name}.$name$desc missing in 26.3 bytecode")

    private fun calls(m: MethodNode, owner: String, name: String, desc: String): Int =
        m.instructions.toArray().count { it is MethodInsnNode && it.owner == owner && it.name == name && it.desc == desc }

    private fun field(c: ClassNode, name: String, desc: String) =
        assertTrue(c.fields.any { it.name == name && it.desc == desc }, "${c.name}.$name $desc missing in 26.3 bytecode")

    // ---------------------------------------------------------------- Tunables

    @Test fun tunableDefaultsArePinned() {
        assertEquals(4096, Tunables.DEF_ENTITY_PART_MESH_CAP)
        assertEquals(30, Tunables.DEF_POSE_SHADOW_EVERY_FRAMES)
        assertEquals(64, Tunables.DEF_LIVE_ALLOC_SAMPLE_EVERY)
        assertEquals(Tunables.DEF_ENTITY_PART_MESH_CAP, Tunables.entityPartMeshCap)
        assertEquals(Tunables.DEF_POSE_SHADOW_EVERY_FRAMES, Tunables.poseShadowEveryFrames)
        assertEquals(Tunables.DEF_LIVE_ALLOC_SAMPLE_EVERY, Tunables.liveAllocSampleEvery)
        assertTrue(Tunables.entityEngineJson().contains("\"entityPartMeshCap\": 4096"))
    }

    @Test fun switchDefaults() {
        // visually identical paths default on (shadow-verifiable), shadows (debug cost) default off
        assertTrue(RetainedModelEngine.enabled)
        assertTrue(RetainedModelEngine.orderedBlended)
        assertFalse(RetainedModelEngine.shadowVerify)
        assertTrue(RetainedModelEngine.exactOrder)
        assertTrue(RetainedModelEngine.multiDrawIndirect)
        assertTrue(RetainedModelEngine.bakeAtConstruction)
        assertFalse(TranslucentReorderGate.reorderTranslucent)
        assertTrue(RenderStateCache.poseOnlyRefresh)
        assertFalse(RenderStateCache.poseShadow)
    }

    // multi-draw indirect counts indirectCalls/indirectCommands, never drawCalls: the window and summary export them and the
    // API draw total, or "drawCalls" reads 0 whenever MDI is on
    @Test fun instancingExportsMdiDraws() {
        val d0 = RetainedModelEngine.drawCalls
        val i0 = RetainedModelEngine.indirectCalls
        try {
            RetainedModelEngine.drawCalls = 3
            RetainedModelEngine.indirectCalls = 2
            assertEquals(5L, RetainedModelEngine.apiDrawCalls())
        } finally {
            RetainedModelEngine.drawCalls = d0
            RetainedModelEngine.indirectCalls = i0
        }
        val src = java.io.File("src/performance/EntityEngine.kt").readText()
        for (k in listOf("indirectCalls", "indirectCommands", "apiDrawCalls", "vanillaRangeDraws")) {
            assertTrue("\"$k\"" in src, "window/summary key $k")
        }
        assertTrue("RetainedModelEngine.apiDrawCalls()" in src)
        assertTrue("RetainedModelEngine.indirectCommands" in src)
    }

    // ---------------------------------------------------------------- mixin targets (26.3 bytecode)

    // ---------------------------------------------------------------- bake at construction

    private fun news(m: MethodNode, type: String): Int =
        m.instructions.toArray().count { it is TypeInsnNode && it.opcode == Opcodes.NEW && it.desc == type }

    @Test fun modelsAreNotABakeTrigger() {
        // vanilla wraps the part in a new Model.Simple on every submitModelPart call: a Model.<init> hook queued a bake every frame
        val osc = node("net/minecraft/client/renderer/OrderedSubmitNodeCollector")
        val submit = method(osc, "submitModelPart",
            "(Lnet/minecraft/client/model/geom/ModelPart;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/rendertype/RenderType;IILnet/minecraft/client/renderer/texture/UvMapping;II)V")
        assertEquals(1, news(submit, "net/minecraft/client/model/Model\$Simple"))
        assertNull(nodeOrNull("io/github/aeterna/mixin/ModelMeshSetMixin"), "no Model.<init> hook")
        val json = javaClass.classLoader.getResourceAsStream("aeterna.mixins.json")!!.readBytes().decodeToString()
        assertFalse(json.contains("ModelMeshSetMixin"))
        val mixin = node("io/github/aeterna/mixin/ModelPartMeshMixin")
        val hook = mixin.methods.single { it.name == "aeterna\$queueBake" }
        val inject = (hook.visibleAnnotations.orEmpty() + hook.invisibleAnnotations.orEmpty()).single { it.desc == "Lorg/spongepowered/asm/mixin/injection/Inject;" }
        assertEquals(listOf("<init>"), inject.values[inject.values.indexOf("method") + 1])
        assertTrue(json.contains("\"ModelPartMeshMixin\""))
    }

    @Test fun partsAreOnlyConstructedWhenLayersAreBaked() {
        // ModelPart.<init> is the bake trigger: in 26.3 client code only PartDefinition.bake (resource reload) constructs one
        val loc = ModelPart::class.java.protectionDomain.codeSource.location
        val sites = ArrayList<String>()
        java.util.zip.ZipFile(java.io.File(loc.toURI())).use { zip ->
            for (e in zip.entries()) {
                if (!e.name.startsWith("net/minecraft/") || !e.name.endsWith(".class")) continue
                val c = ClassNode()
                ClassReader(zip.getInputStream(e).readBytes()).accept(c, ClassReader.SKIP_FRAMES or ClassReader.SKIP_DEBUG)
                for (m in c.methods) {
                    if (news(m, "net/minecraft/client/model/geom/ModelPart") > 0) sites += c.name + "." + m.name
                }
            }
        }
        assertEquals(listOf("net/minecraft/client/model/geom/builders/PartDefinition.bake"), sites)
    }

    @Test fun modelSubmitTargetsExist() {
        val mfr = node("net/minecraft/client/renderer/feature/ModelFeatureRenderer")
        val prepare = method(mfr, "prepareModel", "(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer\$Submit;)V")
        assertEquals(1, calls(prepare, "net/minecraft/client/model/Model", "renderToBuffer", "(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"),
            "ModelInstancingMixin: exactly one renderToBuffer in prepareModel")
        // vanilla poses the model and selects the draw slot BEFORE renderToBuffer (the instancing condition relies on both)
        val insns = prepare.instructions.toArray()
        val render = insns.indexOfFirst { it is MethodInsnNode && it.name == "renderToBuffer" }
        val setup = insns.indexOfFirst { it is MethodInsnNode && it.name == "setupAnim" }
        val builder = insns.indexOfFirst { it is MethodInsnNode && it.name == "getVertexBuilder" }
        assertTrue(setup in 0 until render && builder in 0 until render)

        val rtfr = node("net/minecraft/client/renderer/feature/RenderTypeFeatureRenderer")
        val exec = method(rtfr, "executeGroup", "(Lnet/minecraft/client/renderer/feature/FeatureFrameContext;Lnet/minecraft/client/renderer/oit/OitStage;Lcom/mojang/renderpearl/api/commands/RenderPass;ILjava/util/List;Z)V")
        assertEquals(1, calls(exec, "net/minecraft/client/renderer/StagedVertexBuffer", "getExecuteInfo",
            "(Lnet/minecraft/client/renderer/StagedVertexBuffer\$Draw;)Lnet/minecraft/client/renderer/StagedVertexBuffer\$ExecuteInfo;"))
        assertTrue(exec.localVariables == null || exec.localVariables.count { it.desc == "Lnet/minecraft/client/renderer/rendertype/PreparedRenderType;" } <= 1,
            "ModelSlotExecuteMixin's @Local PreparedRenderType must be unique")

        val svb = node("net/minecraft/client/renderer/StagedVertexBuffer")
        field(svb, "lastBuildingDraw", "Lnet/minecraft/client/renderer/StagedVertexBuffer\$Draw;")
        field(svb, "lastVertexBuilder", "Lcom/mojang/blaze3d/vertex/BufferBuilder;")
        field(node("net/minecraft/client/renderer/StagedVertexBuffer\$Draw"), "quadSorting", "Lcom/mojang/blaze3d/vertex/VertexSorting;")
        val mp = node("net/minecraft/client/model/geom/ModelPart")
        field(mp, "cubes", "Ljava/util/List;")
        field(mp, "children", "Ljava/util/Map;")
        method(mp, "translateAndRotate", "(Lcom/mojang/blaze3d/vertex/PoseStack;)V")
        method(node("net/minecraft/client/model/geom/ModelPart\$Cube"), "compile", "(Lcom/mojang/blaze3d/vertex/PoseStack\$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V")
        method(node("net/minecraft/client/model/Model"), "allParts", "()Ljava/util/List;")
        method(node("net/minecraft/client/renderer/feature/FeatureRenderDispatcher"), "prepareFrameWithContext",
            "(Lnet/minecraft/client/renderer/feature/FeatureFrameContext;Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher\$PreparedFrame;")
    }

    @Test fun instancingFixTargetsExist() {
        val sm = node("net/minecraft/client/renderer/ShaderManager")
        method(sm, "compilePipelines", "(Lcom/mojang/renderpearl/api/device/GpuDevice;Lcom/mojang/renderpearl/api/pipeline/ShaderSource;Ljava/util/List;Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;")
        val apply = method(sm, "apply", "(Lcom/mojang/renderpearl/api/device/GpuDevice;Lnet/minecraft/client/renderer/ShaderManager\$PendingResults;)V")
        assertEquals(1, calls(apply, "com/mojang/blaze3d/pipeline/PipelineCache", "<init>", "(Lcom/mojang/renderpearl/api/device/GpuDevice;Lcom/mojang/renderpearl/api/pipeline/ShaderSource;)V"))
        method(node("com/mojang/blaze3d/systems/RenderSystem"), "setCurrentPipelineCache", "(Lcom/mojang/blaze3d/pipeline/PipelineCache;)Lcom/mojang/blaze3d/pipeline/PipelineCache;")
        val prepare = method(node("net/minecraft/client/renderer/feature/FeatureRenderDispatcher"), "prepareFrameWithContext",
            "(Lnet/minecraft/client/renderer/feature/FeatureFrameContext;Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher\$PreparedFrame;")
        assertEquals(1, calls(prepare, "net/minecraft/client/renderer/StagedVertexBuffer", "upload", "()V"))
        val draw = node("net/minecraft/client/renderer/StagedVertexBuffer\$Draw")
        field(draw, "vertexCount", "I")
        method(draw, "<init>", "(Lcom/mojang/renderpearl/api/vertex/VertexFormat;Lcom/mojang/renderpearl/api/pipeline/PrimitiveTopology;Lcom/mojang/blaze3d/vertex/VertexSorting;)V")
        method(node("net/minecraft/client/model/Model"), "<init>", "(Lnet/minecraft/client/model/geom/ModelPart;Ljava/util/function/Function;)V")
        method(node("net/minecraft/client/renderer/feature/RenderTypeFeatureRenderer\$Group"), "<init>", "(Lnet/minecraft/client/renderer/StagedVertexBuffer;Z)V")
    }

    // ---------------------------------------------------------------- twin shaders generated from the live source

    private fun vanillaVsh(id: String): String =
        javaClass.classLoader.getResource("assets/minecraft/shaders/$id.vsh")!!.readText()

    private fun kind(id: String) = TwinShaders.Kind.ofVanilla(net.minecraft.resources.Identifier.withDefaultNamespace(id))!!

    private fun twinSource(src: com.mojang.renderpearl.api.pipeline.RenderPipeline): String {
        val vsh = src.shaders[ShaderType.VERTEX]!!
        val r = TwinShaders.transform(TwinShaders.Kind.ofVanilla(vsh)!!, vanillaVsh(vsh.path))
        assertTrue(r.ok(), "${src.location}: ${r.reason()}")
        return r.source()!!
    }

    @Test fun vanillaTwinShadersTransform() {
        for (id in listOf("core/entity", "core/rendertype_outline")) {
            val r = TwinShaders.transform(kind(id), vanillaVsh(id))
            assertTrue(r.ok(), "$id: ${r.reason()}")
            val out = r.source()!!
            assertTrue(out.contains("invariant gl_Position;"), "$id: EQUAL-depth decals need an invariant position")
            assertTrue(out.contains("void aeterna_twin_main()") && out.contains("aeterna_twin_main();"))
            assertEquals(1, Regex("""\bvoid\s+main\s*\(""").findAll(out).count())
        }
    }

    @Test fun packShaderEditsSurviveTheTransform() {
        val pack = vanillaVsh("core/entity").replace("texCoord0 = UV0;", "texCoord0 = UV0 * 0.5; // pack edit")
        val r = TwinShaders.transform(TwinShaders.Kind.ENTITY, pack)
        assertTrue(r.ok(), r.reason())
        assertTrue(r.source()!!.contains("texCoord0 = UV0 * 0.5;"), "the pack's own code must be what the twin runs")
    }

    @Test fun untransformablePackShadersAreRefused() {
        val v = vanillaVsh("core/entity")
        fun reason(src: String?) = TwinShaders.transform(TwinShaders.Kind.ENTITY, src).also { assertFalse(it.ok()) }.reason()
        assertEquals("missingSource", reason(null))
        assertTrue(reason(v.replace("in vec3 Normal;", "in vec4 Normal;")).startsWith("inputType:Normal"))
        assertTrue(reason(v.replace("layout(location = 5) in vec3 Normal;", "layout(location = 5) in vec3 Normal;\nlayout(location = 9) in vec4 Extra;")).startsWith("locationClash"))
        assertEquals("mainNotUnique", reason(v + "\nvoid main() {}\n"))
        assertTrue(reason(v.replace("layout(location = 0) in vec3 Position;", "#define Position Pos2\nlayout(location = 0) in vec3 Position;")).startsWith("inputRedefined"))
        assertTrue(reason(v.replace("void main() {", "vec4 InstColor;\nvoid main() {")).startsWith("nameClash"))
    }

    // ---------------------------------------------------------------- arena allocator, translucent reorder gate

    @Test fun rangeAllocatorReusesAndCoalescesFreedRanges() {
        val a = VertexRangeAllocator()
        assertEquals(-1, a.allocate(4))
        a.grow(100)
        val x = a.allocate(40)
        val y = a.allocate(40)
        assertEquals(0, x)
        assertEquals(40, y)
        assertEquals(-1, a.allocate(30))
        a.free(x, 40)
        assertEquals(0, a.allocate(30), "a freed range is reused (no bump-allocator dead space)")
        a.free(0, 30)
        a.free(y, 40)
        assertEquals(1, a.freeRanges(), "neighbouring frees coalesce")
        assertEquals(100, a.largestFree())
        assertEquals(0, a.used())
        kotlin.test.assertFailsWith<IllegalStateException> { a.allocate(10).also { a.free(it, 10); a.free(it, 10) } }
    }

    @Test fun translucentGroupsKeepVanillaOrderByDefault() {
        assertFalse(TranslucentReorderGate.decide(false, true, false), "strictly ordered translucent group stays strictly ordered")
        assertTrue(TranslucentReorderGate.decide(true, true, false))
        assertTrue(TranslucentReorderGate.decide(false, true, true), "only the opt-in switch reorders")
        assertFalse(TranslucentReorderGate.decide(false, false, true), "Aeterna off = vanilla")
    }

    @Test fun poseRefreshTargetsExist() {
        val lle = node("net/minecraft/world/level/lighting/LevelLightEngine")
        method(lle, "checkBlock", "(Lnet/minecraft/core/BlockPos;)V")
        method(lle, "updateSectionStatus", "(Lnet/minecraft/core/SectionPos;Z)V")
        method(lle, "setLightEnabled", "(Lnet/minecraft/world/level/ChunkPos;Z)V")
        method(lle, "propagateLightSources", "(Lnet/minecraft/world/level/ChunkPos;)V")
        method(lle, "queueSectionData", "(Lnet/minecraft/world/level/LightLayer;Lnet/minecraft/core/SectionPos;Lnet/minecraft/world/level/chunk/DataLayer;)V")
        method(lle, "retainData", "(Lnet/minecraft/world/level/ChunkPos;Z)V")
        method(lle, "runLightUpdates", "()I")
        val er = node("net/minecraft/client/renderer/entity/EntityRenderer")
        method(er, "shouldShowName", "(Lnet/minecraft/world/entity/Entity;D)Z")
        // the client applies queued light work in ClientLevel.update (before extract, every frame)
        val cl = node("net/minecraft/client/multiplayer/ClientLevel")
        assertEquals(1, calls(method(cl, "update", "()V"), "net/minecraft/world/level/lighting/LevelLightEngine", "runLightUpdates", "()I"))
        // only EntityRenderer / LivingEntityRenderer define extractNameTags (the gate assumes their semantics)
        val definers = listOf("net/minecraft/client/renderer/entity/EntityRenderer", "net/minecraft/client/renderer/entity/LivingEntityRenderer",
            "net/minecraft/client/renderer/entity/player/AvatarRenderer", "net/minecraft/client/renderer/entity/ArmorStandRenderer",
            "net/minecraft/client/renderer/entity/HumanoidMobRenderer")
            .filter { node(it).methods.any { m -> m.name == "extractNameTags" && (m.access and Opcodes.ACC_SYNTHETIC) == 0 } }
        assertEquals(listOf("net/minecraft/client/renderer/entity/EntityRenderer", "net/minecraft/client/renderer/entity/LivingEntityRenderer"), definers)
    }

    // ---------------------------------------------------------------- twins

    @Test fun everyEntityTwinCompilesAndLinks() {
        val sources = RetainedPipelines.modelSources()
        assertTrue(sources.size >= 20, "entity + outline pipelines found by reflection: ${sources.size}")
        val paths = HashSet<String>()
        for (src in sources) {
            val twin = RetainedPipelines.buildTwin(src) ?: throw AssertionError("${src.location}: no twin")
            assertTrue(paths.add(RetainedPipelines.twinPath(src)), "${src.location}: twin location collides")
            assertEquals(src.shaders[ShaderType.FRAGMENT], twin.shaders[ShaderType.FRAGMENT], "${src.location}: fragment shader must stay vanilla's")
            assertEquals(src.vertexFormatBindings[0], twin.vertexFormatBindings[0])
            assertEquals(src.depthStencilState, twin.depthStencilState)
            assertEquals(src.colorTargetStates, twin.colorTargetStates)
            assertEquals(src.shaderDefines, twin.shaderDefines)
            assertEquals(src.isCull, twin.isCull)
            ShaderHarness.validate(twin, twinSource(src))
        }
        assertTrue(sources.any { it.vertexFormatBindings[0] == DefaultVertexFormat.POSITION_TEX_COLOR }, "outline pipelines twinned")
        assertTrue(sources.contains(net.minecraft.client.renderer.RenderPipelines.ENTITY_TRANSLUCENT) || sources.any { it.location.path.contains("entity_translucent") })
    }

    // ---------------------------------------------------------------- equivalence: mesh x instance == ModelPart.render

    private val trustedField = PoseStack.Pose::class.java.getDeclaredField("trustedNormals").also { it.isAccessible = true }
    private val cubesField = ModelPart::class.java.getDeclaredField("cubes").also { it.isAccessible = true }
    private val childrenField = ModelPart::class.java.getDeclaredField("children").also { it.isAccessible = true }

    private val reflectTree = object : RetainedModelEngine.PartTree {
        @Suppress("UNCHECKED_CAST")
        override fun cubes(part: ModelPart): List<ModelPart.Cube> = cubesField.get(part) as List<ModelPart.Cube>

        @Suppress("UNCHECKED_CAST")
        override fun children(part: ModelPart): Array<ModelPart> = (childrenField.get(part) as Map<String, ModelPart>).values.toTypedArray()
    }

    private fun bytes(b: BufferBuilder): ByteArray {
        val md = b.build() ?: return ByteArray(0)
        md.use { val vb = md.vertexBuffer(); return ByteArray(vb.remaining()).also { vb.get(vb.position(), it) } }
    }

    private fun randomPose(root: ModelPart, r: Random) {
        for (p in root.allParts) {
            p.xRot = (r.nextFloat() - 0.5f) * 6f
            p.yRot = if (r.nextInt(4) == 0) 0f else (r.nextFloat() - 0.5f) * 6f
            p.zRot = (r.nextFloat() - 0.5f) * 2f
            p.x += (r.nextFloat() - 0.5f) * 3f
            p.y += (r.nextFloat() - 0.5f) * 3f
            p.z += (r.nextFloat() - 0.5f) * 3f
            if (r.nextInt(5) == 0) { p.xScale = 0.5f + r.nextFloat(); p.yScale = 0.5f + r.nextFloat(); p.zScale = 0.5f + r.nextFloat() }
            p.visible = r.nextInt(8) != 0
            p.skipDraw = r.nextInt(8) == 0
        }
    }

    private fun checkModel(label: String, layer: LayerDefinition, seeds: Int) {
        val format: VertexFormat = DefaultVertexFormat.ENTITY
        val scratchA = ByteBufferBuilder(1 shl 16)
        val scratchB = ByteBufferBuilder(1 shl 12)
        for (seed in 0 until seeds) {
            val root = layer.bakeRoot()
            val r = Random(seed * 7919L + label.hashCode())
            randomPose(root, r)
            val base = PoseStack()
            base.translate(r.nextFloat() * 10f - 5f, r.nextFloat() * 3f, r.nextFloat() * 10f - 5f)
            base.rotate(org.joml.Quaternionf().rotateXYZ(r.nextFloat() * 6f, r.nextFloat() * 6f, r.nextFloat() * 6f))
            when (seed % 3) {
                1 -> base.scale(-0.9375f, -0.9375f, 0.9375f)  // vanilla's living-entity flip + scale (trusted normals stay)
                2 -> base.scale(1.3f, 0.7f, 1.1f)  // non-uniform: untrusted normals, normalize path
            }
            val light = r.nextInt(0xF000F0 + 1)
            val overlay = r.nextInt(16) or (r.nextInt(16) shl 16)
            val color = r.nextInt()

            val vanilla = BufferBuilder(scratchA, PrimitiveTopology.QUADS, format)
            root.render(base, vanilla, light, overlay, color)
            val expect = bytes(vanilla)

            val out = java.io.ByteArrayOutputStream()
            RetainedModelEngine.walk(root, base, reflectTree) { _, cubes, pose ->
                val local = RetainedModelEngine.bakeLocal(cubes, format, scratchB) ?: return@walk true
                assertTrue(RetainedModelEngine.allWhite(local, format), "$label: bind-pose mesh must be white")
                val trusted = trustedField.getBoolean(pose)
                val count = local.size / format.vertexSize
                out.write(RetainedModelEngine.emulate(local, format, count, pose.pose(), pose.normal(), !trusted, light, overlay, color))
                true
            }
            val actual = out.toByteArray()
            assertEquals(expect.size, actual.size, "$label seed $seed: vertex bytes")
            assertTrue(VertexReplay.sameVertices(actual, expect, format, expect.size / format.vertexSize, 0f, 0f, 0f),
                "$label seed $seed: instanced output differs from ModelPart.render")
            // the byte after the 3 normal bytes is padding (BufferBuilder leaves whatever the arena held): not an output
            val pad = format.getElement("Normal")!!.offset() + 3
            for (v in 0 until expect.size / format.vertexSize) { expect[v * format.vertexSize + pad] = 0; actual[v * format.vertexSize + pad] = 0 }
            if (!expect.contentEquals(actual)) {
                val i = expect.indices.first { expect[it] != actual[it] }
                val v = i / format.vertexSize
                val o = i % format.vertexSize
                val eb = ByteBuffer.wrap(expect).order(ByteOrder.nativeOrder())
                val ab = ByteBuffer.wrap(actual).order(ByteOrder.nativeOrder())
                val base0 = v * format.vertexSize
                throw AssertionError("$label seed $seed: CPU emulation must be bit-exact; vertex $v byte $o: vanilla pos " +
                    "${eb.getFloat(base0)},${eb.getFloat(base0 + 4)},${eb.getFloat(base0 + 8)} emu ${ab.getFloat(base0)},${ab.getFloat(base0 + 4)},${ab.getFloat(base0 + 8)} " +
                    "bytes vanilla ${expect.copyOfRange(base0, base0 + format.vertexSize).joinToString()} emu ${actual.copyOfRange(base0, base0 + format.vertexSize).joinToString()}")
            }
        }
        scratchA.close()
        scratchB.close()
    }

    @Test fun instancedPartsEqualVanillaRender() {
        checkModel("player-wide", LayerDefinition.create(net.minecraft.client.model.player.PlayerModel.createMesh(CubeDeformation.NONE, false), 64, 64), 40)
        checkModel("player-slim", LayerDefinition.create(net.minecraft.client.model.player.PlayerModel.createMesh(CubeDeformation.NONE, true), 64, 64), 40)
        checkModel("armor-outer", LayerDefinition.create(net.minecraft.client.model.HumanoidModel.createMesh(CubeDeformation(1.0f), 0f), 64, 32), 30)
        checkModel("pig", net.minecraft.client.model.animal.pig.PigModel.createBodyLayer(CubeDeformation.NONE), 30)
    }

    @Test fun normalQuantizationMatchesBufferBuilder() {
        // emulate's normal path = BufferBuilder.setNormal (trunc(n * 127)) for every direction a cube face can get
        val fmt = DefaultVertexFormat.ENTITY
        val scratch = ByteBufferBuilder(256)
        val r = Random(3)
        repeat(500) {
            val n = org.joml.Vector3f(r.nextFloat() * 2 - 1, r.nextFloat() * 2 - 1, r.nextFloat() * 2 - 1).normalize()
            val b = BufferBuilder(scratch, PrimitiveTopology.QUADS, fmt)
            repeat(4) { b.addVertex(0f, 0f, 0f, -1, 0f, 0f, 0, 0, n.x, n.y, n.z) }
            val vanilla = bytes(b)
            val no = fmt.getElement("Normal")!!.offset()
            val q = byteArrayOf(io.github.aeterna.gpu.RetainedItemEngine.quantizeNormal(n.x), io.github.aeterna.gpu.RetainedItemEngine.quantizeNormal(n.y), io.github.aeterna.gpu.RetainedItemEngine.quantizeNormal(n.z))
            assertEquals(vanilla[no], q[0]); assertEquals(vanilla[no + 1], q[1]); assertEquals(vanilla[no + 2], q[2])
        }
        scratch.close()
    }

    @Test fun meshColorCheck() {
        val fmt = DefaultVertexFormat.ENTITY
        val white = ByteArray(fmt.vertexSize * 4) { 0 }
        val co = fmt.getElement("Color")!!.offset()
        for (v in 0 until 4) for (c in 0 until 4) white[v * fmt.vertexSize + co + c] = 0xFF.toByte()
        assertTrue(RetainedModelEngine.allWhite(white, fmt))
        white[co + 1] = 0x7F
        assertFalse(RetainedModelEngine.allWhite(white, fmt))
    }

    // ---------------------------------------------------------------- ordering decisions

    @Test fun orderSensitiveSlotsMirrorVanillaPhaseRouting() {
        // SubmitNodeCollection.submitModel: blended & not forced-solid -> translucent phase; with improved transparency that phase is OIT
        assertFalse(RetainedModelEngine.orderMatters(false, false, false), "opaque: depth test, order free")
        assertFalse(RetainedModelEngine.orderMatters(false, true, true))
        assertTrue(RetainedModelEngine.orderMatters(true, false, false), "blended without OIT: exact order kept")
        assertFalse(RetainedModelEngine.orderMatters(true, false, true), "blended with OIT: order independent")
        assertTrue(RetainedModelEngine.orderMatters(true, true, true), "forced solid phase while blended: drawn in order")
        assertEquals(RetainedModelEngine.REASON_COUNT, RetainedModelEngine.REASON_NAMES.size)
    }

    // ---------------------------------------------------------------- pose-only refresh decisions

    @Test fun poseNameAndLightDecisions() {
        assertFalse(RenderStateCache.poseNameRefreshDue(false, false, 4, 4, 7, 7, 3, 3, 3, 3, 9L, 9L))
        assertTrue(RenderStateCache.poseNameRefreshDue(true, false, 4, 4, 7, 7, 3, 3, 3, 3, 9L, 9L), "periodic recheck")
        assertTrue(RenderStateCache.poseNameRefreshDue(false, true, 4, 4, 7, 7, 3, 3, 3, 3, 9L, 9L), "custom name / team identity")
        assertTrue(RenderStateCache.poseNameRefreshDue(false, false, 5, 4, 7, 7, 3, 3, 3, 3, 9L, 9L), "flags")
        assertTrue(RenderStateCache.poseNameRefreshDue(false, false, 4, 4, 8, 7, 3, 3, 3, 3, 9L, 9L), "synced data changed")
        assertTrue(RenderStateCache.poseNameRefreshDue(false, false, 4, 4, 7, 7, 3, 3, 3, 3, 10L, 9L), "EC name inputs (claim / setting) changed: replay audit A1")
        assertTrue(RenderStateCache.nameEcKey(1, 5) != RenderStateCache.nameEcKey(0, 5) && RenderStateCache.nameEcKey(0, 6) != RenderStateCache.nameEcKey(0, 5))
        assertTrue(RenderStateCache.poseNameRefreshDue(false, false, 4, 4, 7, 7, 4, 3, 3, 3, 9L, 9L), "team / score packet")
        assertTrue(RenderStateCache.poseNameRefreshDue(false, false, 4, 4, 7, 7, 3, 3, 1, 3, 9L, 9L), "vanilla's show decision flipped")
        assertTrue(RenderStateCache.poseNameRefreshDue(false, false, 4, 4, 7, 7, 3, 3, 3, -1, 9L, 9L), "never built")

        assertFalse(RenderStateCache.poseLightRefreshDue(false, 42L, 42L, 1, 1, 100, 100, 9, 9))
        assertTrue(RenderStateCache.poseLightRefreshDue(true, 42L, 42L, 1, 1, 100, 100, 9, 9))
        assertTrue(RenderStateCache.poseLightRefreshDue(false, 43L, 42L, 1, 1, 100, 100, 9, 9), "probe block")
        assertTrue(RenderStateCache.poseLightRefreshDue(false, 42L, 42L, 2, 1, 100, 100, 9, 9), "data (fire)")
        assertTrue(RenderStateCache.poseLightRefreshDue(false, 42L, 42L, 1, 1, 101, 100, 9, 9), "new tick")
        assertTrue(RenderStateCache.poseLightRefreshDue(false, 42L, 42L, 1, 1, 100, 100, 10, 9), "light engine changed")
    }

    @Test fun shadowFieldOwnership() {
        assertEquals(RenderStateCache.STEP_NAME, RenderStateCache.stepOfField(".nameTag"))
        assertEquals(RenderStateCache.STEP_NAME, RenderStateCache.stepOfField(".nameTag.siblings[0]"))
        assertEquals(RenderStateCache.STEP_NAME, RenderStateCache.stepOfField(".nameTagAttachment.x"))
        assertEquals(RenderStateCache.STEP_NAME, RenderStateCache.stepOfField(".scoreText"))
        assertEquals(RenderStateCache.STEP_LIGHT, RenderStateCache.stepOfField(".lightCoords"))
        assertEquals(RenderStateCache.STEP_EQUIPMENT, RenderStateCache.stepOfField(".headEquipment.count"))
        assertEquals(RenderStateCache.STEP_EQUIPMENT, RenderStateCache.stepOfField(".rightHandItem.layers[0]"))
        assertEquals(0, RenderStateCache.stepOfField(".polydium\$cache"), "other mods' mixin fields never promote")
    }

    // ---------------------------------------------------------------- partialTick taint analysis (per-frame field set)

    private class TV(val b: BasicValue?, val t: Boolean) : Value {
        override fun getSize(): Int = b?.size ?: 1
        override fun equals(other: Any?): Boolean = other is TV && other.b == b && other.t == t
        override fun hashCode(): Int = (b?.hashCode() ?: 0) * 31 + if (t) 1 else 0
    }

    // Per-frame sources: the partialTick parameter(s) and the camera (distanceToSqr / camera position moves every frame).
    private inner class Taint(
        val taintedFields: Set<String>,
        val taintParams: Set<Int>,
        val onPut: (FieldInsnNode, Boolean) -> Unit,
        val onCall: (MethodInsnNode, List<TV>) -> Unit,
    ) : Interpreter<TV>(Opcodes.ASM9) {
        val basic = BasicInterpreter()
        override fun newValue(type: Type?): TV? = basic.newValue(type)?.let { TV(it, false) }
        override fun newParameterValue(isInstanceMethod: Boolean, local: Int, type: Type): TV = TV(basic.newValue(type), local in taintParams)
        override fun newOperation(insn: AbstractInsnNode): TV {
            val t = insn is FieldInsnNode && insn.opcode == Opcodes.GETSTATIC && "${insn.owner}.${insn.name}" in taintedFields
            return TV(basic.newOperation(insn), t)
        }
        override fun copyOperation(insn: AbstractInsnNode, value: TV): TV = TV(basic.copyOperation(insn, value.b), value.t)
        override fun unaryOperation(insn: AbstractInsnNode, value: TV): TV? {
            if (insn.opcode == Opcodes.PUTSTATIC) return null
            val r = basic.unaryOperation(insn, value.b) ?: return null
            if (insn is FieldInsnNode && insn.opcode == Opcodes.GETFIELD) return TV(r, value.t || "${insn.owner}.${insn.name}" in taintedFields)
            return TV(r, value.t)
        }
        override fun binaryOperation(insn: AbstractInsnNode, v1: TV, v2: TV): TV? {
            if (insn.opcode == Opcodes.PUTFIELD) { onPut(insn as FieldInsnNode, v2.t); return null }
            val r = basic.binaryOperation(insn, v1.b, v2.b) ?: return null
            return TV(r, v1.t || v2.t)
        }
        override fun ternaryOperation(insn: AbstractInsnNode, v1: TV, v2: TV, v3: TV): TV? = null
        override fun naryOperation(insn: AbstractInsnNode, values: List<TV>): TV? {
            var source = false
            if (insn is MethodInsnNode) {
                onCall(insn, values)
                source = insn.name == "distanceToSqr" && insn.owner.endsWith("EntityRenderDispatcher")
            }
            val r = basic.naryOperation(insn, values.map { it.b }) ?: return null
            return TV(r, source || values.any { it.t })
        }
        override fun returnOperation(insn: AbstractInsnNode, value: TV, expected: TV) {}
        override fun merge(value1: TV, value2: TV): TV {
            val b = basic.merge(value1.b, value2.b)
            val t = value1.t || value2.t
            return if (b == value1.b && t == value1.t) value1 else TV(b, t)
        }
    }

    private val classes = HashMap<String, ClassNode?>()
    private fun cls(name: String): ClassNode? = classes.getOrPut(name) { nodeOrNull(name) }

    private fun superChain(name: String): List<ClassNode> {
        val out = ArrayList<ClassNode>()
        var c = cls(name)
        while (c != null) { out += c; c = c.superName?.let { cls(it) } }
        return out
    }

    private fun resolve(from: String, name: String, desc: String): Pair<ClassNode, MethodNode>? {
        for (c in superChain(from)) c.methods.firstOrNull { it.name == name && it.desc == desc && (it.access and Opcodes.ACC_ABSTRACT) == 0 }?.let { return c to it }
        return null
    }

    private fun inScope(owner: String) = owner.startsWith("net/minecraft/client/renderer/entity/")

    /** State fields written with a per-frame value anywhere in [renderer]'s extractRenderState + finalizeRenderState chain. */
    private fun perFrameFields(renderer: String, entry: (ClassNode) -> List<Pair<MethodNode, Set<Int>>>): Set<String> {
        val chain = superChain(renderer).map { it.name }.toSet()
        val tainted = HashSet<String>()
        while (true) {
            val puts = HashSet<String>()
            val done = HashSet<String>()
            fun analyze(owner: ClassNode, m: MethodNode, params: Set<Int>, depth: Int) {
                if (depth > 12 || !done.add("${owner.name}.${m.name}${m.desc}$params")) return
                val pending = ArrayList<Triple<String, MethodInsnNode, Set<Int>>>()
                val interp = Taint(tainted, params,
                    onPut = { f, t -> if (t) puts += "${f.owner.substringAfterLast('/')}.${f.name}" },
                    onCall = { call, values ->
                        if (!values.any { it.t } || !inScope(call.owner)) return@Taint
                        val idx = HashSet<Int>()
                        var slot = 0
                        for (v in values) { if (v.t) idx += slot; slot += v.size }
                        val from = if (call.opcode != Opcodes.INVOKESTATIC && call.opcode != Opcodes.INVOKESPECIAL && call.owner in chain) renderer else call.owner
                        pending += Triple(from, call, idx)
                    })
                try { Analyzer(interp).analyze(owner.name, m) } catch (e: Exception) { return }
                for ((from, call, idx) in pending) resolve(from, call.name, call.desc)?.let { (c, cm) -> analyze(c, cm, idx, depth + 1) }
            }
            for ((m, p) in entry(cls(renderer)!!)) analyze(superChain(renderer).first { it.methods.contains(m) }, m, p, 0)
            val grown = puts.map { it } .toSet()
            val fieldKeys = HashSet<String>()
            // GETFIELD keys use the full owner name: map back by simple name against every class seen
            for (p in grown) for (c in classes.values.filterNotNull()) if (c.name.substringAfterLast('/') == p.substringBefore('.')) fieldKeys += "${c.name}.${p.substringAfter('.')}"
            if (tainted.containsAll(fieldKeys)) return grown
            tainted += fieldKeys
        }
    }

    private fun extractEntry(renderer: String): (ClassNode) -> List<Pair<MethodNode, Set<Int>>> = { _ ->
        // the bridge extractRenderState(Entity, EntityRenderState, float): partialTick = local 3
        val (_, m) = resolve(renderer, "extractRenderState", "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;F)V")!!
        listOf(m to setOf(3))
    }

    @Test fun nameTagStepWritesOnlyTheAttachmentAndDistancePerFrame() {
        // what poseNameTagsDue keeps from a previous frame must not depend on partialTick / camera: within extractNameTags only
        // distanceToCameraSq (camera) and nameTagAttachment (yRot(partialTick)) do, and both are refreshed every frame. The show
        // decisions (branches on the distance) are re-evaluated every frame by vanilla's own shouldShowName + ranges.
        val er = "net/minecraft/client/renderer/entity/EntityRenderer"
        val fields = perFrameFields(er) { c ->
            listOf(method(c, "extractNameTags", "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;FDD)V") to setOf(3))
        }
        assertEquals(setOf("EntityRenderState.distanceToCameraSq", "EntityRenderState.nameTagAttachment"), fields)
    }

    @Test fun perFrameFieldSetIsPinned() {
        // Derived offline from vanilla bytecode (partialTick + camera taint through the extract chain); every other state field only
        // changes on ticks / data / packets. Printed for the report; a 26.x update that changes it fails here.
        val renderers = listOf(
            "net/minecraft/client/renderer/entity/player/AvatarRenderer",
            "net/minecraft/client/renderer/entity/ZombieRenderer",
            "net/minecraft/client/renderer/entity/SkeletonRenderer",
            "net/minecraft/client/renderer/entity/ArmorStandRenderer",
            "net/minecraft/client/renderer/entity/EndermanRenderer",
            "net/minecraft/client/renderer/entity/PigRenderer",
            "net/minecraft/client/renderer/entity/BlazeRenderer",
        )
        val result = LinkedHashMap<String, Set<String>>()
        for (r in renderers) result[r.substringAfterLast('/')] = perFrameFields(r, extractEntry(r)).toSortedSet()
        for ((k, v) in result) println("[EntityState][PerFrameFields] $k=${v.joinToString(",")}")
        val pinned = PINNED_PER_FRAME
        if (pinned.isEmpty()) throw AssertionError("pin me: $result")
        assertEquals(pinned, result.mapValues { it.value.toSet() })
        // the gated steps' per-frame outputs are covered: attachment + distance refreshed, light keyed on the probe position
        for ((k, v) in result) {
            assertTrue("EntityRenderState.nameTagAttachment" in v, "$k: attachment is per-frame")
            assertTrue("EntityRenderState.lightCoords" in v, "$k: light depends on the per-frame probe position (keyed by probe block)")
        }
    }

    // ---------------------------------------------------------------- submit-static key (SubmitProfile)

    private val stateOwner = "net/minecraft/client/renderer/entity/state/"
    private val partCalls = setOf("translateToHand", "translateToHead", "getHead", "getArm", "root", "translateAndRotate", "copyFrom", "getRandomCube")
    // guarded calls a profile's conditions skip (guards pinned in submitGuardsArePinned)
    private val guardedCuts = setOf("ItemInHandLayer.submitArmWithItem", "PlayerItemInHandLayer.submitArmWithItem", "StuckInBodyLayer.submit",
        "ParrotOnShoulderLayer.submitOnShoulder")

    /** "State.field" -> methods reading it, plus "parts" -> methods reading model parts, transitively from [entry] (setupAnim excluded). */
    private fun submitReads(root: String, entry: Pair<String, String>): Map<String, Set<String>> {
        val chain = superChain(root).map { it.name }.toSet()
        val out = LinkedHashMap<String, MutableSet<String>>()
        val done = HashSet<String>()
        fun walk(c: ClassNode, m: MethodNode, depth: Int) {
            val where = "${c.name.substringAfterLast('/')}.${m.name}"
            if (depth > 16 || where in guardedCuts || !done.add("${c.name}.${m.name}${m.desc}")) return
            for (insn in m.instructions.toArray()) {
                if (insn is FieldInsnNode && insn.opcode == Opcodes.GETFIELD) {
                    if (insn.owner.startsWith(stateOwner)) out.getOrPut("${insn.owner.substringAfterLast('/')}.${insn.name}") { sortedSetOf() } += where
                    if (insn.owner == "net/minecraft/client/model/geom/ModelPart" || insn.desc == "Lnet/minecraft/client/model/geom/ModelPart;") out.getOrPut("parts") { sortedSetOf() } += where
                }
                if (insn !is MethodInsnNode || insn.name == "setupAnim") continue
                val inScope = insn.owner.startsWith("net/minecraft/client/renderer/entity/") || insn.owner.startsWith("net/minecraft/client/model/")
                if (!inScope) continue
                if (insn.name in partCalls) out.getOrPut("parts") { sortedSetOf() } += where
                val from = if (insn.opcode != Opcodes.INVOKESTATIC && insn.opcode != Opcodes.INVOKESPECIAL && insn.owner in chain) root else insn.owner
                resolve(from, insn.name, insn.desc)?.let { (rc, rm) -> walk(rc, rm, depth + 1) }
            }
        }
        val (c, m) = resolve(root, entry.first, entry.second) ?: throw AssertionError("$root.${entry.first}${entry.second} missing")
        walk(c, m, 0)
        return out
    }

    private val rendererSubmit = "submit" to "(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"
    private val layerSubmit = "submit" to "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/renderer/entity/state/EntityRenderState;FF)V"

    /** Layer classes the renderer's constructor chain instantiates. */
    private fun constructedLayers(renderer: String): Set<String> {
        val out = sortedSetOf<String>()
        for (c in superChain(renderer)) for (m in c.methods) if (m.name == "<init>") for (insn in m.instructions.toArray()) {
            if (insn is org.objectweb.asm.tree.TypeInsnNode && insn.opcode == Opcodes.NEW && insn.desc.startsWith("net/minecraft/client/renderer/entity/layers/")) out += insn.desc.substringAfterLast('/')
        }
        return out
    }

    @Test fun submitReadSetsArePinned() {
        val headParts = setOf("CustomHeadLayer.submit", "HeadedModel.translateToHead", "Model.root", "ModelPart.translateAndRotate")
        assertEquals(10, SubmitProfile.KINDS.size)
        for ((renderer, kind) in SubmitProfile.KINDS) {
            val internal = renderer.name.replace('.', '/')
            val layers = constructedLayers(internal)
            assertEquals(SubmitProfile.LAYERS[renderer]!!.map { it.simpleName }.toSortedSet(), layers, "${renderer.simpleName}: vanilla layer set")
            val reads = HashMap<String, MutableSet<String>>()
            for ((k, v) in submitReads(internal, rendererSubmit)) reads.getOrPut(k) { HashSet() } += v
            for (l in layers) for ((k, v) in submitReads("net/minecraft/client/renderer/entity/layers/$l", layerSubmit)) reads.getOrPut(k) { HashSet() } += v
            val excluded = reads.filterKeys { it.substringAfter('.') in setOf("ageInTicks", "walkAnimationPos", "walkAnimationSpeed", "wiggle") }
            println("[ReplayGate][SubmitReads] ${renderer.simpleName} layers=$layers excluded=$excluded parts=${reads["parts"]}")
            if (kind == SubmitProfile.ARMOR_STAND) {
                assertEquals(mapOf("ArmorStandRenderState.wiggle" to setOf("ArmorStandRenderer.setupRotations")), excluded.mapValues { it.value.toSet() })
            } else {
                assertEquals(setOf("LivingEntityRenderer.setupRotations"), excluded.values.flatten().toSet(), renderer.simpleName)
                assertTrue(excluded.keys.all { it.endsWith(".ageInTicks") }, "${renderer.simpleName}: $excluded")
            }
            if (kind == SubmitProfile.PLAIN || "CustomHeadLayer" !in layers) assertEquals(null, reads["parts"], "${renderer.simpleName}: no layer reads a posed part")
            else assertEquals<Set<String>?>(headParts, reads["parts"], "${renderer.simpleName}: with hands empty only the head layer reads parts")
        }
    }

    private fun real(m: MethodNode): List<AbstractInsnNode> = m.instructions.toArray().filter { it.opcode >= 0 }

    private fun guard(m: MethodNode, at: AbstractInsnNode, opcode: Int): org.objectweb.asm.tree.JumpInsnNode {
        var i: AbstractInsnNode? = at.previous
        while (i != null && i !is org.objectweb.asm.tree.JumpInsnNode) i = i.previous
        val j = i as org.objectweb.asm.tree.JumpInsnNode? ?: throw AssertionError("${m.name}: unguarded")
        assertEquals(opcode, j.opcode, "${m.name}: guard opcode")
        assertTrue(m.instructions.indexOf(j.label) > m.instructions.indexOf(at), "${m.name}: guard jumps past the read")
        return j
    }

    private fun nonBridge(c: ClassNode, name: String) = c.methods.single { it.name == name && (it.access and Opcodes.ACC_BRIDGE) == 0 }

    @Test fun submitGuardsArePinned() {
        // LivingEntityRenderer.setupRotations: ageInTicks only as floor(age) while isShaking, and while isAutoSpinAttack (SubmitProfile terms)
        val ler = node("net/minecraft/client/renderer/entity/LivingEntityRenderer")
        val rot = method(ler, "setupRotations", "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V")
        val ages = rot.instructions.toArray().filter { it is FieldInsnNode && it.name == "ageInTicks" }
        assertEquals(2, ages.size)
        val shake = guard(rot, ages[0], Opcodes.IFEQ)
        assertEquals("isShaking", (shake.previous as MethodInsnNode).name)
        assertEquals("floor", (ages[0].next as MethodInsnNode).name)
        val spin = guard(rot, ages[1], Opcodes.IFEQ)
        assertEquals("isAutoSpinAttack", (spin.previous as FieldInsnNode).name)
        method(ler, "isShaking", "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;)Z")
        field(ler, "layers", "Ljava/util/List;")

        // ArmorStandRenderer.setupRotations: wiggle read only behind wiggle < 5
        val asr = nonBridge(node("net/minecraft/client/renderer/entity/ArmorStandRenderer"), "setupRotations")
        val wiggles = asr.instructions.toArray().filter { it is FieldInsnNode && it.name == "wiggle" }
        assertEquals(2, wiggles.size)
        assertEquals(5.0f, (wiggles[0].next as org.objectweb.asm.tree.LdcInsnNode).cst)
        assertEquals(Opcodes.FCMPG, wiggles[0].next.next.opcode)
        guard(asr, wiggles[1], Opcodes.IFGE)
        assertTrue(asr.instructions.toArray().none { it is FieldInsnNode && it.name == "ageInTicks" })

        // hand layers: an empty item state returns before any part is read
        for (l in listOf("ItemInHandLayer", "PlayerItemInHandLayer")) {
            val m = nonBridge(node("net/minecraft/client/renderer/entity/layers/$l"), "submitArmWithItem")
            val r = real(m)
            assertEquals(listOf(Opcodes.ALOAD, Opcodes.INVOKEVIRTUAL, Opcodes.IFEQ, Opcodes.RETURN), r.take(4).map { it.opcode }, l)
            assertEquals("isEmpty", (r[1] as MethodInsnNode).name)
        }
        // arrows / stingers: nothing below a zero count
        val stuck = real(nonBridge(node("net/minecraft/client/renderer/entity/layers/StuckInBodyLayer"), "submit"))
        assertEquals("numStuck", (stuck[2] as MethodInsnNode).name)
        assertEquals(listOf(Opcodes.ISTORE, Opcodes.ILOAD, Opcodes.IFGT, Opcodes.RETURN), stuck.subList(3, 7).map { it.opcode })
        assertEquals("arrowCount", (real(nonBridge(node("net/minecraft/client/renderer/entity/layers/ArrowLayer"), "numStuck"))[1] as FieldInsnNode).name)
        assertEquals("stingerCount", (real(nonBridge(node("net/minecraft/client/renderer/entity/layers/BeeStingerLayer"), "numStuck"))[1] as FieldInsnNode).name)
        // parrots: each shoulder submit is behind its variant's null check
        val parrot = nonBridge(node("net/minecraft/client/renderer/entity/layers/ParrotOnShoulderLayer"), "submit")
        val shoulders = parrot.instructions.toArray().filter { it is MethodInsnNode && it.name == "submitOnShoulder" }
        assertEquals(2, shoulders.size)
        for (call in shoulders) guard(parrot, call, Opcodes.IFNULL)
    }

    @Test fun armorStandBobIsADeadStore() {
        // ArmorStandArmorModel.setupAnim: super (bobs the arms from ageInTicks), then every limb rotation overwritten unconditionally
        val m = method(node("net/minecraft/client/model/object/armorstand/ArmorStandArmorModel"), "setupAnim",
            "(Lnet/minecraft/client/renderer/entity/state/ArmorStandRenderState;)V")
        val r = real(m)
        assertEquals("setupAnim", (r[2] as MethodInsnNode).name)
        assertEquals(Opcodes.INVOKESPECIAL, r[2].opcode)
        assertTrue(r.none { it is org.objectweb.asm.tree.JumpInsnNode }, "no branch after super")
        for (part in listOf("head", "body", "leftArm", "rightArm", "leftLeg", "rightLeg")) {
            val puts = ArrayList<String>()
            for ((i, insn) in r.withIndex()) if (insn is FieldInsnNode && insn.opcode == Opcodes.GETFIELD && insn.name == part) {
                puts += (r.subList(i, r.size).first { it.opcode == Opcodes.PUTFIELD } as FieldInsnNode).name
            }
            assertEquals(listOf("xRot", "yRot", "zRot"), puts, part)
        }
        val bob = method(node("net/minecraft/client/model/AnimationUtils"), "bobModelPart", "(Lnet/minecraft/client/model/geom/ModelPart;FF)V")
        assertEquals(setOf("xRot", "zRot"), bob.instructions.toArray().filter { it.opcode == Opcodes.PUTFIELD }.map { (it as FieldInsnNode).name }.toSet())
    }

    private fun boot() {
        net.minecraft.SharedConstants.tryDetectVersion()
        net.minecraft.server.Bootstrap.bootStrap()
    }

    private fun pose(p: ModelPart) = listOf(p.x, p.y, p.z, p.xRot, p.yRot, p.zRot, p.xScale, p.yScale, p.zScale)

    @Suppress("UNCHECKED_CAST")
    private fun posed(model: net.minecraft.client.model.EntityModel<*>, state: Any, parts: (net.minecraft.client.model.EntityModel<*>) -> List<ModelPart>): List<List<Float>> {
        (model as net.minecraft.client.model.EntityModel<net.minecraft.client.renderer.entity.state.EntityRenderState>).setupAnim(state as net.minecraft.client.renderer.entity.state.EntityRenderState)
        return parts(model).map { pose(it) }
    }

    @Test fun headAndRootIgnoreAgeAndWalk() {
        boot()
        // the parts CustomHeadLayer reads at submit (root, head) never depend on ageInTicks, nor on the walk while not swimming;
        // armor stands: no part depends on ageInTicks (the bob is overwritten)
        val humanoid = LayerDefinition.create(net.minecraft.client.model.HumanoidModel.createMesh(CubeDeformation.NONE, 0f), 64, 64)
        val headed = { m: net.minecraft.client.model.EntityModel<*> -> listOf(m.root(), (m as net.minecraft.client.model.HeadedModel).head) }
        val cases = listOf<Triple<String, () -> net.minecraft.client.model.EntityModel<*>, () -> net.minecraft.client.renderer.entity.state.HumanoidRenderState>>(
            Triple("zombie", { net.minecraft.client.model.monster.zombie.ZombieModel<net.minecraft.client.renderer.entity.state.ZombieRenderState>(humanoid.bakeRoot()) }, { net.minecraft.client.renderer.entity.state.ZombieRenderState() }),
            Triple("baby zombie", { net.minecraft.client.model.monster.zombie.BabyZombieModel(net.minecraft.client.model.monster.zombie.BabyZombieModel.createBodyLayer(CubeDeformation.NONE).bakeRoot()) }, { net.minecraft.client.renderer.entity.state.ZombieRenderState() }),
            Triple("giant", { net.minecraft.client.model.monster.zombie.GiantZombieModel(humanoid.bakeRoot()) }, { net.minecraft.client.renderer.entity.state.ZombieRenderState() }),
            Triple("skeleton", { net.minecraft.client.model.monster.skeleton.SkeletonModel<net.minecraft.client.renderer.entity.state.SkeletonRenderState>(net.minecraft.client.model.monster.skeleton.SkeletonModel.createBodyLayer().bakeRoot()) }, { net.minecraft.client.renderer.entity.state.SkeletonRenderState() }),
            Triple("player", { net.minecraft.client.model.player.PlayerModel(LayerDefinition.create(net.minecraft.client.model.player.PlayerModel.createMesh(CubeDeformation.NONE, false), 64, 64).bakeRoot(), false) }, { net.minecraft.client.renderer.entity.state.AvatarRenderState() }),
        )
        val rnd = Random(7)
        for ((label, model, state) in cases) {
            val m = model()
            repeat(40) { seed ->
                val s = state()
                s.xRot = rnd.nextFloat() * 120f - 60f
                s.yRot = rnd.nextFloat() * 120f - 60f
                s.isCrouching = rnd.nextBoolean()
                s.speedValue = 1f
                if (s is net.minecraft.client.renderer.entity.state.ZombieRenderState) s.isAggressive = rnd.nextBoolean()
                val swimming = seed % 3 == 0
                s.swimAmount = if (swimming) rnd.nextFloat() else 0f
                s.ageInTicks = rnd.nextFloat() * 1000f
                s.walkAnimationPos = rnd.nextFloat() * 100f
                s.walkAnimationSpeed = rnd.nextFloat()
                val base = posed(m, s, headed)
                s.ageInTicks += 0.37f + rnd.nextFloat() * 50f
                assertEquals(base, posed(m, s, headed), "$label: head / root moved with ageInTicks (seed $seed)")
                if (!swimming) {
                    s.walkAnimationPos += 0.5f + rnd.nextFloat() * 10f
                    s.walkAnimationSpeed = rnd.nextFloat()
                    assertEquals(base, posed(m, s, headed), "$label: head / root moved with the walk (seed $seed)")
                }
            }
        }
        val stand = net.minecraft.client.model.`object`.armorstand.ArmorStandModel(net.minecraft.client.model.`object`.armorstand.ArmorStandModel.createBodyLayer().bakeRoot())
        repeat(40) { seed ->
            val s = net.minecraft.client.renderer.entity.state.ArmorStandRenderState()
            s.ageInTicks = rnd.nextFloat() * 1000f
            s.headPose = net.minecraft.core.Rotations(rnd.nextFloat() * 90f, rnd.nextFloat() * 90f, 0f)
            s.rightArmPose = net.minecraft.core.Rotations(rnd.nextFloat() * 90f, 0f, rnd.nextFloat() * 90f)
            s.walkAnimationPos = rnd.nextFloat() * 100f
            s.walkAnimationSpeed = rnd.nextFloat()
            val base = posed(stand, s) { it.allParts() }
            s.ageInTicks += 1.3f + rnd.nextFloat() * 50f
            assertEquals(base, posed(stand, s) { it.allParts() }, "armor stand: a part moved with ageInTicks (seed $seed)")
            // cp19 dumps: walkAnimationSpeed was the armor stands' most common replay-key miss; no part may follow the walk
            s.walkAnimationPos += 0.5f + rnd.nextFloat() * 10f
            s.walkAnimationSpeed = rnd.nextFloat()
            assertEquals(base, posed(stand, s) { it.allParts() }, "armor stand: a part moved with the walk (seed $seed)")
        }
        // the armor HumanoidArmorLayer draws on a stand: HumanoidModel.setupAnim swings the limbs, then every rotation is overwritten
        val armorSet = net.minecraft.client.model.`object`.armorstand.ArmorStandArmorModel.createArmorLayerSet(CubeDeformation(0.5f), CubeDeformation(1f))
        for (layer in listOf(armorSet.head(), armorSet.chest(), armorSet.legs(), armorSet.feet())) {
            val armor = net.minecraft.client.model.`object`.armorstand.ArmorStandArmorModel(layer.bakeRoot())
            repeat(20) { seed ->
                val s = net.minecraft.client.renderer.entity.state.ArmorStandRenderState()
                s.ageInTicks = rnd.nextFloat() * 1000f
                s.headPose = net.minecraft.core.Rotations(rnd.nextFloat() * 90f, rnd.nextFloat() * 90f, 0f)
                s.leftLegPose = net.minecraft.core.Rotations(rnd.nextFloat() * 40f, 0f, rnd.nextFloat() * 20f)
                s.walkAnimationPos = rnd.nextFloat() * 100f
                s.walkAnimationSpeed = rnd.nextFloat()
                val base = posed(armor, s) { it.allParts() }
                s.ageInTicks += 1.3f + rnd.nextFloat() * 50f
                s.walkAnimationPos += 0.5f + rnd.nextFloat() * 10f
                s.walkAnimationSpeed = rnd.nextFloat()
                assertEquals(base, posed(armor, s) { it.allParts() }, "armor stand armor: a part moved with age / walk (seed $seed)")
            }
        }
    }

    @Test fun submitProfileExclusions() {
        boot()
        val plain = SubmitProfile.of(null)
        assertNull(plain)
        val zombie = net.minecraft.client.renderer.entity.state.ZombieRenderState()
        val humanoid = profileOf(SubmitProfile.HUMANOID)
        assertEquals(StateKey.EX_AGE or StateKey.EX_WALK, humanoid.exclusions(zombie))
        zombie.swimAmount = 0.5f
        assertEquals(StateKey.EX_AGE, humanoid.exclusions(zombie), "swimming: the head follows the walk")
        zombie.swimAmount = 0f
        zombie.rightHandItemState.newLayer()
        assertEquals(0, humanoid.exclusions(zombie), "armed: the hand item follows the bobbing arm")
        val avatar = net.minecraft.client.renderer.entity.state.AvatarRenderState()
        val player = profileOf(SubmitProfile.AVATAR)
        assertEquals(StateKey.EX_AGE or StateKey.EX_WALK, player.exclusions(avatar))
        avatar.arrowCount = 1
        assertEquals(0, player.exclusions(avatar))
        avatar.arrowCount = 0
        avatar.stingerCount = 2
        assertEquals(0, player.exclusions(avatar))
        val stand = net.minecraft.client.renderer.entity.state.ArmorStandRenderState()
        assertEquals(StateKey.EX_AGE or StateKey.EX_WALK or StateKey.EX_WIGGLE, profileOf(SubmitProfile.ARMOR_STAND).exclusions(stand))
        stand.wiggle = 4.5f
        assertEquals(java.lang.Float.floatToRawIntBits(4.5f).toLong(), SubmitProfile.wiggleTerm(stand))
        stand.wiggle = 5f
        assertEquals(SubmitProfile.NO_WIGGLE, SubmitProfile.wiggleTerm(stand))
        stand.wiggle = 900f
        assertEquals(SubmitProfile.NO_WIGGLE, SubmitProfile.wiggleTerm(stand))
        assertEquals(0L, SubmitProfile.spinTerm(stand))
        stand.isAutoSpinAttack = true
        stand.ageInTicks = 3.5f
        assertTrue(SubmitProfile.spinTerm(stand) != 0L)
    }

    private fun profileOf(kind: Int): SubmitProfile {
        val c = SubmitProfile::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
        c.isAccessible = true
        return c.newInstance(kind)
    }

    @Test fun foreignMixinScan() {
        assertEquals("submit", SubmitProfile.targetName("submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)V"))
        assertEquals("setupRotations", SubmitProfile.targetName("Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;setupRotations(L;FF)V"))
        assertEquals("*", SubmitProfile.targetName("*"))
        fun mixin(method: String?, annotation: String, target: String?): ClassNode = ClassNode().also { c ->
            val m = MethodNode(Opcodes.ACC_PRIVATE, method ?: "handler", "()V", null, null)
            val a = org.objectweb.asm.tree.AnnotationNode(annotation)
            if (target != null) a.values = listOf("method", listOf(target))
            m.invisibleAnnotations = listOf(a)
            c.methods = mutableListOf(m)
        }
        val inject = "Lorg/spongepowered/asm/mixin/injection/Inject;"
        assertTrue(SubmitProfile.touches(mixin(null, inject, "submit(L;)V"), SubmitProfile.RENDERER_PATH))
        assertFalse(SubmitProfile.touches(mixin(null, inject, "extractRenderState(L;L;F)V"), SubmitProfile.RENDERER_PATH), "extract side is keyed")
        assertTrue(SubmitProfile.touches(mixin(null, inject, "extractRenderState"), null), "layers: any method")
        assertTrue(SubmitProfile.touches(mixin("setupAnim", "Lorg/spongepowered/asm/mixin/Overwrite;", null), SubmitProfile.MODEL_PATH))
        assertFalse(SubmitProfile.touches(mixin("aeterna\$x", "Lorg/spongepowered/asm/mixin/Unique;", null), SubmitProfile.RENDERER_PATH))
        val override = ClassNode().also { it.methods = mutableListOf(MethodNode(Opcodes.ACC_PUBLIC, "scale", "()V", null, null)) }
        assertTrue(SubmitProfile.touches(override, SubmitProfile.RENDERER_PATH), "un-annotated override")
    }

    @Test fun generatedReadersMatchReflection() {
        boot()
        val rnd = Random(3)
        val states = listOf(net.minecraft.client.renderer.entity.state.ZombieRenderState(), net.minecraft.client.renderer.entity.state.SkeletonRenderState(),
            net.minecraft.client.renderer.entity.state.ArmorStandRenderState(), net.minecraft.client.renderer.entity.state.AvatarRenderState())
        for (s in states) {
            assertTrue(StateKey.slots(s.javaClass) > 0, s.javaClass.simpleName)
            repeat(20) {
                s.ageInTicks = rnd.nextFloat() * 100f
                s.lightCoords = rnd.nextInt()
                s.x = rnd.nextDouble()
                s.isInvisible = rnd.nextBoolean()
                s.walkAnimationPos = if (rnd.nextBoolean()) -0.0f else rnd.nextFloat()
                s.isBaby = rnd.nextBoolean()
                if (rnd.nextBoolean()) s.headItem.newLayer()
                val n = StateKey.slots(s.javaClass)
                val a = LongArray(n)
                val b = LongArray(n)
                val live = StateKey.liveHashes
                try {
                    StateKey.generated = true
                    StateKey.compareAndStore(s, a, false, 3L, StateKey.EX_AGE, 1L, 2L, 3L)
                    StateKey.generated = false
                    StateKey.compareAndStore(s, b, false, 3L, StateKey.EX_AGE, 1L, 2L, 3L)
                } finally {
                    StateKey.generated = true
                }
                assertEquals(live, StateKey.liveHashes, "no live slot in the sample")
                assertTrue(a.contentEquals(b), "${s.javaClass.simpleName}: generated ${a.toList()} != reflective ${b.toList()}")
            }
        }
    }

    @Test fun submitKeyIgnoresOnlyExcludedFields() {
        val s = net.minecraft.client.renderer.entity.state.ZombieRenderState()
        val key = LongArray(StateKey.slots(s.javaClass))
        val names = StateKey.fieldNames(s.javaClass).toList()
        val ex = StateKey.EX_AGE or StateKey.EX_WALK
        assertEquals(0, StateKey.compareAndStore(s, key, false, 0L, ex, 0L, 0L, 0L))
        assertFalse(StateKey.submitSame, "invalid snapshot")
        s.ageInTicks += 0.25f
        s.walkAnimationPos += 0.1f
        assertEquals(names.indexOf("ageInTicks"), StateKey.compareAndStore(s, key, true, 0L, ex, 0L, 0L, 0L))
        assertTrue(StateKey.submitSame, "only excluded fields moved")
        s.ageInTicks += 0.25f
        assertEquals(names.indexOf("ageInTicks"), StateKey.compareAndStore(s, key, true, 0L, ex, 9L, 0L, 0L))
        assertFalse(StateKey.submitSame, "a submit term moved (shaking / spin / wiggle)")
        s.ageInTicks += 0.25f
        s.lightCoords = 77
        StateKey.compareAndStore(s, key, true, 0L, ex, 9L, 0L, 0L)
        assertFalse(StateKey.submitSame, "a read field moved")
        assertEquals(-1, StateKey.compareAndStore(s, key, true, 0L, ex, 9L, 0L, 0L))
        assertTrue(StateKey.submitSame)
        // full key: a moving age is one read, even on an invalid snapshot (no full walk every other frame)
        s.ageInTicks += 0.25f
        assertEquals(StateKey.AGE_CHANGED, StateKey.compareAndStore(s, key, false, 0L))
        assertFalse(StateKey.submitSame)
        assertEquals(0, StateKey.compareAndStore(s, key, false, 0L), "same age: the full walk stores the rest")
        assertEquals(-1, StateKey.compareAndStore(s, key, true, 0L))
        assertTrue(StateKey.submitSame)
    }

    companion object {
        // partialTick / camera dependent fields of every living entity (EntityRenderer + LivingEntityRenderer chain)
        private val LIVING = setOf(
            "EntityRenderState\$LeashState.end", "EntityRenderState\$LeashState.endBlockLight", "EntityRenderState\$LeashState.endSkyLight",
            "EntityRenderState\$LeashState.offset", "EntityRenderState\$LeashState.start", "EntityRenderState\$LeashState.startBlockLight",
            "EntityRenderState\$LeashState.startSkyLight", "EntityRenderState.ageInTicks", "EntityRenderState.distanceToCameraSq",
            "EntityRenderState.lightCoords", "EntityRenderState.nameTagAttachment", "EntityRenderState.passengerOffset",
            "EntityRenderState.x", "EntityRenderState.y", "EntityRenderState.z",
            "LivingEntityRenderState.bodyRot", "LivingEntityRenderState.deathTime", "LivingEntityRenderState.ticksSinceKineticHitFeedback",
            "LivingEntityRenderState.walkAnimationPos", "LivingEntityRenderState.walkAnimationSpeed", "LivingEntityRenderState.wornHeadAnimationPos",
            "LivingEntityRenderState.xRot", "LivingEntityRenderState.yRot",
        )
        // + HumanoidMobRenderer.extractHumanoidRenderState / ArmedEntityRenderState
        private val HUMANOID = LIVING + setOf(
            "ArmedEntityRenderState.swingAnimation", "HumanoidRenderState.elytraRotX", "HumanoidRenderState.elytraRotY",
            "HumanoidRenderState.elytraRotZ", "HumanoidRenderState.swimAmount", "HumanoidRenderState.ticksUsingItem",
        )
        val PINNED_PER_FRAME: Map<String, Set<String>> = mapOf(
            "AvatarRenderer" to HUMANOID + setOf("AvatarRenderState.capeFlap", "AvatarRenderState.capeLean", "AvatarRenderState.capeLean2",
                "AvatarRenderState.fallFlyingTimeInTicks", "AvatarRenderState.flyingYRot"),
            "ZombieRenderer" to HUMANOID,
            "SkeletonRenderer" to HUMANOID,
            "ArmorStandRenderer" to HUMANOID + setOf("ArmorStandRenderState.wiggle", "ArmorStandRenderState.yRot"),
            "EndermanRenderer" to HUMANOID,
            "PigRenderer" to LIVING,
            "BlazeRenderer" to LIVING,
        )
    }
}
