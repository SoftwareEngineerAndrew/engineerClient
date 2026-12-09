package com.engineerclient.render.terrain

import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.ShaderType
import com.mojang.renderpearl.frontend.shaders.SPIRVModule
import io.github.aeterna.terrain.TerrainMdiEncoding
import io.github.aeterna.terrain.TerrainMdiPipelines
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats
import net.minecraft.client.renderer.oit.OitPipelineSet
import net.minecraft.client.renderer.oit.OitStage
import net.minecraft.resources.Identifier
import org.lwjgl.system.MemoryUtil
import org.lwjgl.util.shaderc.Shaderc
import org.lwjgl.util.shaderc.ShadercIncludeResolve
import org.lwjgl.util.shaderc.ShadercIncludeResult
import org.lwjgl.util.shaderc.ShadercIncludeResultRelease
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Terrain MDI shaders (project K) compiled exactly as RenderPearl's GlslCompiler does on Vulkan (shaderc, Vulkan 1.2, pipeline defines,
 * RENDERPEARL_INSTANCE_INDEX_INCLUDES_BASE_INSTANCE as on every Vulkan device), for every Sodium terrain pipeline variant (3 passes x
 * spherical fog on/off x plain + every OIT stage), with PipelineBuilder's device-independent checks replayed on spvc reflection, and
 * the MDI twin's interface pinned against Sodium's: same vertex inputs, same outputs (types, locations, flat), same descriptors plus
 * u_RegionDrawInfo, and no push constants where Sodium has its 20-byte region block.
 */
class TerrainMdiShaderTest {
    private val sodiumVsh: String = res("assets/sodium/shaders/blocks/block_layer_opaque.vsh") ?: fail("Sodium vertex shader missing on the test classpath")

    private fun res(path: String): String? = javaClass.classLoader.getResource(path)?.readText()

    private val includeResolve = ShadercIncludeResolve.create { _, requested, _, _, _ ->
        val id = MemoryUtil.memASCII(requested)
        val ns = id.substringBefore(':')
        val path = id.substringAfter(':')
        val text = res("assets/$ns/shaders/include/$path") ?: res("assets/$ns/shaders/$path") ?: "#error missing include $id"
        val result = ShadercIncludeResult.calloc()
        result.source_name(MemoryUtil.memUTF8(id, false))
        result.content(MemoryUtil.memUTF8(text, false))
        result.address()
    }
    private val includeRelease = ShadercIncludeResultRelease.create { _, _ -> }

    // = TerrainMdiPipelines.PatchedSource over the classpath
    private fun source(id: Identifier, type: ShaderType): String {
        if (type == ShaderType.VERTEX && id == TerrainMdiPipelines.MDI_VERTEX_SHADER) return TerrainMdiPipelines.patchVertexSource(sodiumVsh) ?: fail("patch failed")
        if (type == ShaderType.VERTEX && id == TerrainMdiPipelines.MDI_DIRECT_VERTEX_SHADER) return TerrainMdiPipelines.patchVertexSourceDirect(sodiumVsh) ?: fail("direct patch failed")
        val ext = if (type == ShaderType.VERTEX) "vsh" else "fsh"
        return res("assets/${id.namespace}/shaders/${id.path}.$ext") ?: fail("$id $type missing")
    }

    private fun compile(pipeline: RenderPipeline, type: ShaderType): SPIRVModule {
        val id = pipeline.shaders[type] ?: fail("${pipeline.location} has no $type shader")
        val text = source(id, type)
        val opts = Shaderc.shaderc_compile_options_initialize()
        Shaderc.shaderc_compile_options_set_target_env(opts, 0, 4202496)
        Shaderc.shaderc_compile_options_set_auto_bind_uniforms(opts, true)
        Shaderc.shaderc_compile_options_set_preserve_bindings(opts, false)
        Shaderc.shaderc_compile_options_set_optimization_level(opts, 0)
        Shaderc.shaderc_compile_options_add_macro_definition(opts, "RENDERPEARL_DEPTH_IS_ZERO_TO_ONE", "")
        Shaderc.shaderc_compile_options_add_macro_definition(opts, "RENDERPEARL_INSTANCE_INDEX_INCLUDES_BASE_INSTANCE", "")
        for ((k, v) in pipeline.shaderDefines.values()) Shaderc.shaderc_compile_options_add_macro_definition(opts, k, v)
        for (flag in pipeline.shaderDefines.flags()) Shaderc.shaderc_compile_options_add_macro_definition(opts, flag, "")
        Shaderc.shaderc_compile_options_set_include_callbacks(opts, includeResolve, includeRelease, 0L)
        val compiler = Shaderc.shaderc_compiler_initialize()
        val src = MemoryUtil.memUTF8(text, false)
        val result = Shaderc.shaderc_compile_into_spv(compiler, src, if (type == ShaderType.FRAGMENT) 1 else 0, MemoryUtil.memUTF8(id.toString()), MemoryUtil.memUTF8("main"), opts)
        try {
            if (Shaderc.shaderc_result_get_compilation_status(result) != 0)
                fail("${pipeline.location} $type $id: ${Shaderc.shaderc_result_get_error_message(result)}")
            val spv = Shaderc.shaderc_result_get_bytes(result)!!
            val copy = MemoryUtil.memCalloc(spv.remaining())
            MemoryUtil.memCopy(spv, copy)
            return SPIRVModule(copy, type)
        } finally {
            Shaderc.shaderc_result_release(result)
            Shaderc.shaderc_compile_options_release(opts)
            Shaderc.shaderc_compiler_release(compiler)
        }
    }

    private fun floatLike(c: GpuFormat.ComponentType) = c.name.startsWith("UNORM") || c.name.startsWith("SNORM") || c.name.startsWith("FLOAT")

    private class Compiled(val vs: SPIRVModule, val fs: SPIRVModule)

    // = PipelineBuilder: attribute, interface, uniform and push-constant checks (device independent)
    private fun validate(pipeline: RenderPipeline): Compiled {
        val vs = compile(pipeline, ShaderType.VERTEX)
        val fs = compile(pipeline, ShaderType.FRAGMENT)
        val where = pipeline.location.toString()
        val elements = pipeline.vertexFormatBindings.filterNotNull().flatMap { it.elements }
        for (input in vs.reflect().inputs()) {
            val element = elements.firstOrNull { it.name() == input.name() } ?: fail("$where: vertex input ${input.name()} has no vertex buffer element")
            val format = element.format()
            assertTrue(input.type().baseType() == (if (floatLike(format.componentType())) 13 else input.type().baseType()), "$where: ${input.name()} base type")
            assertTrue(input.type().vectorSize() <= format.componentCount(), "$where: ${input.name()} components")
        }
        val outputs = vs.reflect().outputs().associateBy { it.location() }
        for (input in fs.reflect().inputs()) {
            val out = outputs[input.location()] ?: fail("$where: fragment input ${input.name()} @${input.location()} has no vertex output")
            assertTrue(out.type().baseType() == input.type().baseType() && out.type().vectorSize() == input.type().vectorSize(), "$where: interface mismatch @${input.location()}")
            assertTrue(out.hasDecoration(14) == input.hasDecoration(14), "$where: flat mismatch @${input.location()}")
        }
        val uniforms = BindGroupLayout.flattenUniforms(pipeline.bindGroupLayouts).map { it.name() }.toSet()
        for (m in listOf(vs, fs)) for (d in m.reflect().descriptors()) assertTrue(d.name() in uniforms, "$where: uniform ${d.name()} not in the pipeline's bind groups $uniforms")
        for (m in listOf(vs, fs)) for (pc in m.reflect().pushConstants()) assertTrue(pc.size() <= pipeline.pushConstantSize(), "$where: push constants ${pc.size()} > ${pipeline.pushConstantSize()}")
        return Compiled(vs, fs)
    }

    // = ShaderChunkRenderer.createShader / createOITShader (Sodium 0.9.4; pinned by sodiumPipelineRecipeIsPinned)
    private fun sodiumBuilder(pass: TerrainRenderPass, sphericalFog: Boolean, withLight: Boolean): RenderPipeline.Builder {
        val b = RenderPipeline.builder()
            .withBindGroupLayout(ShaderChunkRenderer.BIND_GROUP)
            .withPushConstantSize(20)
            .withLocation(Identifier.fromNamespaceAndPath("sodium", pass.pipeline.location.path))
            .withCull(true)
            .withVertexShader(Identifier.fromNamespaceAndPath("sodium", "blocks/block_layer_opaque"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("sodium", "blocks/block_layer_opaque"))
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withVertexBinding(0, ChunkMeshFormats.COMPACT.vertexFormat)
        if (withLight) b.withBindGroupLayout(ShaderChunkRenderer.LIGHT_GROUP)
        if (sphericalFog) b.withShaderDefine("USE_SPHERICAL_FOG")
        if (pass.isTranslucent) b.withShaderDefine("ALPHA_CUTOUT", 0.01f) else if (pass.supportsFragmentDiscard()) b.withShaderDefine("ALPHA_CUTOUT", 0.5f)
        return b
    }

    private fun sodiumPipelines(): List<RenderPipeline> {
        val out = ArrayList<RenderPipeline>()
        for (pass in DefaultTerrainRenderPasses.ALL) for (fog in listOf(false, true)) {
            val plain = sodiumBuilder(pass, fog, true)
            if (pass.isTranslucent) plain.withColorTargetState(ColorTargetState(Optional.of(BlendFunction.TRANSLUCENT), GpuFormat.RGBA8_UNORM, -1))
            else plain.withColorTargetState(ColorTargetState.DEFAULT)
            out += plain.build()
            val set = OitPipelineSet.builder("sodium_terrain", sodiumBuilder(pass, fog, false)).withAccumulateModifier { it.withBindGroupLayout(ShaderChunkRenderer.LIGHT_GROUP) }.build()
            for (stage in OitStage.entries) out += set.getPipeline(stage)
        }
        return out
    }

    @Test
    fun patchFindsSodiumsRegionBlockExactlyOnce() {
        val patched = TerrainMdiPipelines.patchVertexSource(sodiumVsh)
        assertNotNull(patched, "Sodium's per-region push-constant block changed: re-derive TerrainMdiPipelines.SODIUM_REGION_BLOCK")
        assertTrue("push_constant" !in patched)
        assertTrue("uniform u_RegionDrawInfo" in patched)
        assertTrue("ivec4 u_RegionDrawData[${TerrainMdiEncoding.PAGE_IVEC4S}]" in patched)
        assertEquals(TerrainMdiEncoding.PAGE_BYTES, TerrainMdiEncoding.PAGE_IVEC4S * 16)
        // only the declarations changed: everything outside the block is Sodium's text
        val at = sodiumVsh.replace("\r\n", "\n").indexOf(TerrainMdiPipelines.SODIUM_REGION_BLOCK)
        val sodium = sodiumVsh.replace("\r\n", "\n")
        assertEquals(sodium.substring(0, at), patched.substring(0, at))
        assertEquals(sodium.substring(at + TerrainMdiPipelines.SODIUM_REGION_BLOCK.length), patched.substring(patched.length - (sodium.length - at - TerrainMdiPipelines.SODIUM_REGION_BLOCK.length)))
        // CRLF sources patch the same way; a missing or doubled block refuses
        assertEquals(patched, TerrainMdiPipelines.patchVertexSource(sodiumVsh.replace("\n", "\r\n")))
        assertNull(TerrainMdiPipelines.patchVertexSource(sodiumVsh.replace("u_CurrentTime;", "u_Time;")))
        assertNull(TerrainMdiPipelines.patchVertexSource(sodium + "\n" + TerrainMdiPipelines.SODIUM_REGION_BLOCK))
        assertNull(TerrainMdiPipelines.patchVertexSource(null))
    }

    @Test
    fun everySodiumVariantAndItsMdiTwinCompileWithMatchingInterfaces() {
        val pipelines = sodiumPipelines()
        assertEquals(DefaultTerrainRenderPasses.ALL.size * 2 * (1 + OitStage.entries.size), pipelines.size)
        for (src in pipelines) {
            val sodium = validate(src)
            val twin = TerrainMdiPipelines.derive(src)
            val mdi = validate(twin)
            val where = src.location.toString() + " " + src.shaderDefines
            // vertex inputs identical
            assertEquals(sodium.vs.reflect().inputs().map { it.name() to it.location() }.toSet(), mdi.vs.reflect().inputs().map { it.name() to it.location() }.toSet(), "$where inputs")
            // vertex outputs identical (location, base type, width, flat)
            fun outs(m: SPIRVModule) = m.reflect().outputs().map { listOf(it.location(), it.type().baseType(), it.type().vectorSize(), if (it.hasDecoration(14)) 1 else 0) }.toSet()
            assertEquals(outs(sodium.vs), outs(mdi.vs), "$where outputs")
            // descriptors: Sodium's plus the region page; push constants: Sodium's 20-byte region block gone
            val sd = sodium.vs.reflect().descriptors().map { it.name() }.toSet()
            val md = mdi.vs.reflect().descriptors().map { it.name() }.toSet()
            assertEquals(sd + TerrainMdiPipelines.REGION_UNIFORM, md, "$where descriptors")
            assertEquals(listOf(20), sodium.vs.reflect().pushConstants().map { it.size() }, "$where sodium push constants")
            assertTrue(mdi.vs.reflect().pushConstants().isEmpty(), "$where mdi push constants")
            assertEquals(0, twin.pushConstantSize())
            // fragment stage is Sodium's own module
            assertEquals(src.shaders[ShaderType.FRAGMENT], twin.shaders[ShaderType.FRAGMENT])
            sodium.vs.close(); sodium.fs.close(); mdi.vs.close(); mdi.fs.close()
        }
    }

    @Test
    fun derivedPipelineKeepsEveryStateOfSodiums() {
        for (src in sodiumPipelines()) {
            val twin = TerrainMdiPipelines.derive(src)
            val where = src.location.toString()
            assertEquals(TerrainMdiPipelines.MDI_VERTEX_SHADER, twin.shaders[ShaderType.VERTEX], where)
            assertEquals(src.shaderDefines, twin.shaderDefines, where)
            assertEquals(src.bindGroupLayouts.toSet() + TerrainMdiPipelines.REGION_GROUP, twin.bindGroupLayouts.toSet(), where)
            assertEquals(src.colorTargetStates, twin.colorTargetStates, where)
            assertEquals(src.depthStencilState, twin.depthStencilState, where)
            assertEquals(src.polygonMode, twin.polygonMode, where)
            assertEquals(src.isCull, twin.isCull, where)
            assertEquals(src.vertexFormatBindings, twin.vertexFormatBindings, where)
            assertEquals(src.primitiveTopology, twin.primitiveTopology, where)
            assertEquals(src.wantsDepthTexture(), twin.wantsDepthTexture(), where)
        }
    }

    // ---------------------------------------------------------------------------------------------------------------- audit P1

    @Test
    fun directPatchSwapsOnlySodiumsRegionBlock() {
        val patched = TerrainMdiPipelines.patchVertexSourceDirect(sodiumVsh) ?: fail("direct patch failed")
        assertTrue("uniform isamplerBuffer ${TerrainMdiPipelines.TABLE_UNIFORM};" in patched)
        assertTrue("ivec3 u_CameraInt;" in patched && "int u_NowRel;" in patched)
        assertTrue("#define u_RegionID uint(gl_InstanceIndex)" in patched)
        val sodium = sodiumVsh.replace("\r\n", "\n")
        val at = sodium.indexOf(TerrainMdiPipelines.SODIUM_REGION_BLOCK)
        assertEquals(sodium.substring(0, at), patched.substring(0, at))
        assertTrue(patched.endsWith(sodium.substring(at + TerrainMdiPipelines.SODIUM_REGION_BLOCK.length)))
        assertNull(TerrainMdiPipelines.patchVertexSourceDirect(sodiumVsh.replace("u_CurrentTime;", "u_Time;")))
    }

    // The direct twin of every Sodium variant compiles with Sodium's interface; descriptors = Sodium's + the region table; push
    // constants = 16 bytes (camera int + now) instead of Sodium's 20-byte region block
    @Test
    fun everySodiumVariantAndItsDirectTwinCompileWithMatchingInterfaces() {
        for (src in sodiumPipelines()) {
            val sodium = validate(src)
            val twin = TerrainMdiPipelines.deriveDirect(src)
            val mdi = validate(twin)
            val where = src.location.toString() + " " + src.shaderDefines
            assertEquals(sodium.vs.reflect().inputs().map { it.name() to it.location() }.toSet(), mdi.vs.reflect().inputs().map { it.name() to it.location() }.toSet(), "$where inputs")
            fun outs(m: SPIRVModule) = m.reflect().outputs().map { listOf(it.location(), it.type().baseType(), it.type().vectorSize(), if (it.hasDecoration(14)) 1 else 0) }.toSet()
            assertEquals(outs(sodium.vs), outs(mdi.vs), "$where outputs")
            val sd = sodium.vs.reflect().descriptors().map { it.name() }.toSet()
            val md = mdi.vs.reflect().descriptors().map { it.name() }.toSet()
            assertEquals(sd + TerrainMdiPipelines.TABLE_UNIFORM, md, "$where descriptors")
            assertEquals(listOf(TerrainMdiEncoding.PUSH_BYTES), mdi.vs.reflect().pushConstants().map { it.size() }, "$where direct push constants")
            assertEquals(TerrainMdiEncoding.PUSH_BYTES, twin.pushConstantSize())
            assertEquals(src.shaders[ShaderType.FRAGMENT], twin.shaders[ShaderType.FRAGMENT])
            // every state of Sodium's kept
            assertEquals(TerrainMdiPipelines.MDI_DIRECT_VERTEX_SHADER, twin.shaders[ShaderType.VERTEX], where)
            assertEquals(src.shaderDefines, twin.shaderDefines, where)
            assertEquals(src.bindGroupLayouts.toSet() + TerrainMdiPipelines.TABLE_GROUP, twin.bindGroupLayouts.toSet(), where)
            assertEquals(src.colorTargetStates, twin.colorTargetStates, where)
            assertEquals(src.depthStencilState, twin.depthStencilState, where)
            assertEquals(src.isCull, twin.isCull, where)
            assertEquals(src.vertexFormatBindings, twin.vertexFormatBindings, where)
            assertEquals(src.primitiveTopology, twin.primitiveTopology, where)
            sodium.vs.close(); sodium.fs.close(); mdi.vs.close(); mdi.fs.close()
        }
        val table = TerrainMdiPipelines.TABLE_GROUP.uniforms().single()
        assertEquals(com.mojang.renderpearl.api.pipeline.UniformType.TEXEL_BUFFER, table.type())
        assertEquals(GpuFormat.RGBA32_SINT, table.gpuFormat())
    }

    // ---------------------------------------------------------------------------------------------------------------- audit B5

    // Sodium rebuilds its pipeline objects on every compilation-parameter change (spherical fog toggle): twins are found by content,
    // so toggling fog back and forth reuses the same twins instead of growing one compiled pipeline per toggle
    @Test
    fun twinsAreKeyedByContentNotIdentity() {
        val first = sodiumPipelines()
        val again = sodiumPipelines()
        for (i in first.indices) {
            assertTrue(first[i] !== again[i])
            for (v in 0 until TerrainMdiPipelines.VARIANTS)
                assertEquals(TerrainMdiPipelines.ContentKey.of(first[i], v), TerrainMdiPipelines.ContentKey.of(again[i], v), "${first[i].location} variant $v")
            assertTrue(TerrainMdiPipelines.ContentKey.of(first[i], TerrainMdiPipelines.V_COPY) != TerrainMdiPipelines.ContentKey.of(first[i], TerrainMdiPipelines.V_DIRECT))
        }
        // all variants distinct (fog on/off, passes, OIT stages)
        assertEquals(first.size, first.map { TerrainMdiPipelines.ContentKey.of(it, 0) }.toSet().size)
        val entries = ArrayList<TerrainMdiPipelines.Entry>()
        for (p in first) for (v in 0 until TerrainMdiPipelines.VARIANTS) assertNotNull(TerrainMdiPipelines.lookup(entries, p, v))
        val created = entries.size
        assertEquals(first.size * TerrainMdiPipelines.VARIANTS, created)
        val rebinds0 = io.github.aeterna.terrain.TerrainDrawStats.pipelineIdentityRebinds
        repeat(3) { round ->
            val fresh = if (round % 2 == 0) again else sodiumPipelines()
            for (p in fresh) for (v in 0 until TerrainMdiPipelines.VARIANTS) {
                val e = TerrainMdiPipelines.lookup(entries, p, v)!!
                assertTrue(e === TerrainMdiPipelines.lookup(entries, p, v), "identity fast path after the rebind")
            }
        }
        assertEquals(created, entries.size, "no new twins for rebuilt identical pipelines")
        assertTrue(io.github.aeterna.terrain.TerrainDrawStats.pipelineIdentityRebinds > rebinds0)
        // a foreign pipeline (not Sodium's terrain shader) gets no entry
        val foreign = RenderPipeline.builder().withLocation(Identifier.fromNamespaceAndPath("minecraft", "x"))
            .withVertexShader(Identifier.fromNamespaceAndPath("minecraft", "core/position")).withFragmentShader(Identifier.fromNamespaceAndPath("minecraft", "core/position"))
            .withVertexBinding(0, ChunkMeshFormats.COMPACT.vertexFormat).withColorTargetState(ColorTargetState.DEFAULT).withPrimitiveTopology(PrimitiveTopology.QUADS).build()
        assertNull(TerrainMdiPipelines.lookup(entries, foreign, 0))
        assertEquals(created, entries.size)
    }

    private fun sodiumClass(name: String) = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()
        ClassReader(bytes).accept(it, 0)
    }

    // the test's copy of Sodium's pipeline recipe and the MDI path's copy of its uniform setup are pinned to Sodium's bytecode
    @Test
    fun sodiumPipelineRecipeIsPinned() {
        val scr = sodiumClass("net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer")
        for (name in listOf("createShader", "createOITShader")) {
            val code = scr.methods.first { it.name == name }.instructions.toArray()
            val ldc = code.filterIsInstance<LdcInsnNode>().map { it.cst }
            assertTrue("blocks/block_layer_opaque" in ldc, "$name shader id")
            assertTrue(code.any { it is IntInsnNode && it.opcode == Opcodes.BIPUSH && it.operand == 20 }, "$name push constant size 20")
            val calls = code.filterIsInstance<MethodInsnNode>().map { it.name }.toSet()
            for (c in listOf("withBindGroupLayout", "withPushConstantSize", "withCull", "withVertexShader", "withFragmentShader", "withDepthStencilState", "withPrimitiveTopology", "withVertexBinding"))
                assertTrue(c in calls, "$name calls $c")
        }
        val dcr = sodiumClass("net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer")
        val render = dcr.methods.first { it.name == "render" }.instructions.toArray()
        val uniforms = render.filterIsInstance<LdcInsnNode>().map { it.cst }.filterIsInstance<String>().filter { it.startsWith("u_") }.toSet()
        assertEquals(setOf("u_Globals", "u_SectionTimeInfo", "u_LightTex", "u_BlockTex"), uniforms, "DefaultChunkRenderer.render's uniforms (TerrainMdiRenderer sets the same four)")
        assertEquals(20, net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer.PUSH_CONSTANT_RANGE)
        // the 20 pushed bytes (3 floats, int, uint) = the first 20 bytes of a region slot
        assertTrue(TerrainMdiEncoding.SLOT_BYTES >= 20 && TerrainMdiEncoding.SLOT_BYTES % 16 == 0)
    }
}
