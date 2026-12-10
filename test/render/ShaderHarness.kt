package com.engineerclient.render

import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.ShaderType
import com.mojang.renderpearl.backend.api.SpvModule
import com.mojang.renderpearl.frontend.shaders.SPIRVModule
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.oit.OitStage
import org.lwjgl.system.MemoryUtil
import org.lwjgl.util.shaderc.Shaderc
import org.lwjgl.util.shaderc.ShadercIncludeResolve
import org.lwjgl.util.shaderc.ShadercIncludeResult
import org.lwjgl.util.shaderc.ShadercIncludeResultRelease
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Shared shader harness: compiles a pipeline's shaders exactly as RenderPearl's GlslCompiler does (shaderc, Vulkan 1.2, pipeline
 * defines, minecraft:/engineerclient: includes) and replays PipelineBuilder's device-independent checks on the SPIR-V reflection:
 * every vertex input has a vertex-buffer element of a compatible type, every fragment input has a matching vertex output, every
 * uniform is declared by the pipeline's bind groups. Used by OverlayShaderTest and RetainedPipelinesTest.
 */
object ShaderHarness {
    // pack-style includes for the current validate call, by the name the shader includes them with
    private var extraIncludes: Map<String, String> = emptyMap()

    private val includeResolve = ShadercIncludeResolve.create { _, requested, _, _, _ ->
        val id = MemoryUtil.memASCII(requested)
        val ns = id.substringBefore(':')
        val path = id.substringAfter(':')
        val text = extraIncludes[id]
            ?: javaClass.classLoader.getResource("assets/$ns/shaders/include/$path")?.readText()
            ?: javaClass.classLoader.getResource("assets/$ns/shaders/$path")?.readText()
            ?: "#error missing include $id"
        val result = ShadercIncludeResult.calloc()
        result.source_name(MemoryUtil.memUTF8(id, false))
        result.content(MemoryUtil.memUTF8(text, false))
        result.address()
    }
    private val includeRelease = ShadercIncludeResultRelease.create { _, _ -> }

    private fun source(pipeline: RenderPipeline, type: ShaderType, override: String?): Pair<String, String> {
        val id = pipeline.shaders[type] ?: fail("${pipeline.location} has no $type shader")
        if (override != null) return id.toString() to override
        val ext = if (type == ShaderType.VERTEX) "vsh" else "fsh"
        val res = "assets/${id.namespace}/shaders/${id.path}.$ext"
        val text = javaClass.classLoader.getResource(res)?.readText() ?: fail("${pipeline.location}: $res missing")
        return id.toString() to text
    }

    private fun compile(pipeline: RenderPipeline, type: ShaderType, override: String? = null): SPIRVModule {
        val (name, text) = source(pipeline, type, override)
        val opts = Shaderc.shaderc_compile_options_initialize()
        Shaderc.shaderc_compile_options_set_target_env(opts, 0, 4202496)
        Shaderc.shaderc_compile_options_set_auto_bind_uniforms(opts, true)
        Shaderc.shaderc_compile_options_set_preserve_bindings(opts, false)
        Shaderc.shaderc_compile_options_set_optimization_level(opts, 0)
        Shaderc.shaderc_compile_options_add_macro_definition(opts, "RENDERPEARL_DEPTH_IS_ZERO_TO_ONE", "")
        for ((k, v) in pipeline.shaderDefines.values()) Shaderc.shaderc_compile_options_add_macro_definition(opts, k, v)
        for (flag in pipeline.shaderDefines.flags()) Shaderc.shaderc_compile_options_add_macro_definition(opts, flag, "")
        Shaderc.shaderc_compile_options_set_include_callbacks(opts, includeResolve, includeRelease, 0L)
        val compiler = Shaderc.shaderc_compiler_initialize()
        val src = MemoryUtil.memUTF8(text, false)
        val result = Shaderc.shaderc_compile_into_spv(compiler, src, if (type == ShaderType.FRAGMENT) 1 else 0, MemoryUtil.memUTF8(name), MemoryUtil.memUTF8("main"), opts)
        try {
            if (Shaderc.shaderc_result_get_compilation_status(result) != 0)
                fail("${pipeline.location} $type $name: ${Shaderc.shaderc_result_get_error_message(result)}")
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

    // = PipelineBuilder: attribute, interface and uniform checks (device independent)
    fun validate(pipeline: RenderPipeline, vertexSource: String? = null, fragmentSource: String? = null, includes: Map<String, String> = emptyMap()) {
        extraIncludes = includes
        val vs: SPIRVModule
        val fs: SPIRVModule
        try {
            vs = compile(pipeline, ShaderType.VERTEX, vertexSource)
            fs = compile(pipeline, ShaderType.FRAGMENT, fragmentSource)
        } finally {
            extraIncludes = emptyMap()
        }
        val where = pipeline.location.toString()
        val elements = pipeline.vertexFormatBindings.filterNotNull().flatMap { it.elements }
        for (input in vs.reflect().inputs()) {
            val element = elements.firstOrNull { it.name() == input.name() } ?: fail("$where: vertex input ${input.name()} has no vertex buffer element")
            val format = element.format()
            assertTrue(input.type().baseType() == (if (floatLike(format.componentType())) 13 else input.type().baseType()), "$where: ${input.name()} base type")
            assertTrue(input.type().vectorSize() <= format.componentCount(), "$where: ${input.name()} needs ${input.type().vectorSize()} components, format has ${format.componentCount()}")
            assertTrue(input.decoration(31) == 0, "$where: component decoration")
        }
        val outputs = vs.reflect().outputs().associateBy { it.location() }
        for (input in fs.reflect().inputs()) {
            val out = outputs[input.location()] ?: fail("$where: fragment input ${input.name()} @${input.location()} has no vertex output")
            assertTrue(out.type().baseType() == input.type().baseType() && out.type().vectorSize() == input.type().vectorSize(), "$where: interface mismatch @${input.location()}")
            assertTrue(out.hasDecoration(14) == input.hasDecoration(14), "$where: flat mismatch @${input.location()}")
        }
        val uniforms = BindGroupLayout.flattenUniforms(pipeline.bindGroupLayouts).map { it.name() }.toSet()
        for (m in listOf(vs, fs)) for (d in m.reflect().descriptors()) assertTrue(d.name() in uniforms, "$where: uniform ${d.name()} not in the pipeline's bind groups $uniforms")
    }
}
