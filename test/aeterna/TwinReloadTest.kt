package io.github.aeterna

import com.engineerclient.render.ShaderHarness
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.ShaderSource
import com.mojang.renderpearl.api.pipeline.ShaderType
import io.github.aeterna.gpu.RetainedPipelines
import io.github.aeterna.gpu.TwinShaders
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Retained twins under resource-pack shader overrides: every twin vertex shader is derived from the live vanilla / pack source, so a
 * pack fragment shader reading an extra varying links; a twin that can't be derived or compiled is marked failed once per pipeline
 * cache and its draws are refused at record time (CPU path), never compiled on the render thread.
 */
class TwinReloadTest {
    private fun vanilla(path: String): String = javaClass.classLoader.getResource("assets/minecraft/shaders/$path")!!.readText()

    // = the shape of a server pack's emissive item shaders: the vertex shader writes the raw vertex color to an extra varying at
    // location 11, the fragment shader (through a pack include) reads it
    private val packIncludes = mapOf("pack_emissive.glsl" to "vec4 packTint(vec4 c, vec4 tint) { return c * mix(vec4(1.0), tint, 0.0); }\n")

    private fun packItemVsh(): String = vanilla("core/item.vsh")
        .replace("void main() {", "layout(location = 11) out vec4 emissiveTint;\n\nvoid main() {\n    emissiveTint = Color;")

    private fun packItemFsh(): String = vanilla("core/item.fsh")
        .replace("#extension GL_ARB_separate_shader_objects : require\n", "#extension GL_ARB_separate_shader_objects : require\n\n#include <pack_emissive.glsl>\n")
        .replace("void main() {", "layout(location = 11) in vec4 emissiveTint;\n\nvoid main() {")
        .replace("vec4 color = texture(Sampler0, texCoord0);", "vec4 color = packTint(texture(Sampler0, texCoord0), emissiveTint);")

    private fun derive(kind: TwinShaders.Kind, src: String): String {
        val r = TwinShaders.transform(kind, src)
        assertTrue(r.ok(), "${kind.key}: ${r.reason()}")
        return r.source()!!
    }

    @Test fun packItemShaderWithExtraVaryingDerivesALinkingTwin() {
        val vsh = packItemVsh()
        val fsh = packItemFsh()
        assertTrue("emissiveTint = Color;" in vsh && "in vec4 emissiveTint" in fsh, "fixture edits applied")
        val derived = derive(TwinShaders.Kind.ITEM, vsh)
        assertTrue("emissiveTint = Color;" in derived, "the pack's own vertex code is what the twin runs")
        assertFalse("#define Color" in derived, "item Color is the mesh's vanilla-baked color: the pack sees exactly what the CPU path bakes")
        val fromVanilla = derive(TwinShaders.Kind.ITEM, vanilla("core/item.vsh"))
        for (src in RetainedPipelines.itemSources()) {
            val twin = RetainedPipelines.buildTwin(src)!!
            ShaderHarness.validate(twin, derived, fsh, packIncludes)
            // the failure the fixed twin shader had: a vertex shader without the pack's varying does not link with its fragment shader
            if ("OIT_ALPHA_ONLY" !in twin.shaderDefines.flags() && "OIT_ALPHA_ONLY" !in twin.shaderDefines.values().keys) {
                assertFailsWith<AssertionError>("${src.location}: vanilla-derived twin must not link with the pack fragment shader") {
                    ShaderHarness.validate(twin, fromVanilla, fsh, packIncludes)
                }
            }
        }
    }

    @Test fun packTextShaderDerivesAndKeepsItsConditionalLight() {
        val vsh = vanilla("core/text.vsh")
            .replace("#extension GL_ARB_separate_shader_objects : require\n", "#extension GL_ARB_separate_shader_objects : require\n\n#include <pack_colors.glsl>\n")
            .replace("vertexColor = Color * sample_lightmap(Sampler2, UV2);", "vertexColor = packColor(Color) * sample_lightmap(Sampler2, UV2);")
            .replace("vertexColor = Color;", "vertexColor = packColor(Color);")
        assertTrue("packColor(Color) * sample_lightmap" in vsh, "fixture edits applied")
        val derived = derive(TwinShaders.Kind.TEXT, vsh)
        assertTrue("#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)\nivec2 aeterna_UV2;" in derived, "UV2 rebuilt under its declaration's guard")
        val includes = mapOf("pack_colors.glsl" to "vec4 packColor(vec4 c) { return c.r > 0.66 ? vec4(0.82, 0.2, 0.16, c.a) : c; }\n")
        for (src in RetainedPipelines.textSources()) {
            ShaderHarness.validate(RetainedPipelines.buildTwin(src)!!, derived, null, includes)
        }
    }

    @Test fun conditionalInputsTheTransformCantReplayAreRefused() {
        val text = vanilla("core/text.vsh")
        fun reason(src: String) = TwinShaders.transform(TwinShaders.Kind.TEXT, src).also { assertFalse(it.ok()) }.reason()
        assertEquals("guardMayChange", reason(text.replace("layout(location = 3) in ivec2 UV2;\n#endif", "layout(location = 3) in ivec2 UV2;\n#endif\n#define IS_GUI")))
        assertEquals("conditionalDeclaration:UV2",
            reason(text.replace("layout(location = 3) in ivec2 UV2;\n#endif", "#else\nlayout(location = 3) in ivec2 UV2;\n#endif")))
        val item = TwinShaders.transform(TwinShaders.Kind.ITEM, vanilla("core/item.vsh").replace("in vec3 Normal;", "in vec4 Normal;"))
        assertFalse(item.ok())
        assertTrue(item.reason().startsWith("inputType:Normal"), item.reason())
    }

    // ---------------------------------------------------------------- decision once per pipeline cache

    private class Source(private val overrides: Map<Identifier, String>) : ShaderSource {
        override fun getShader(id: Identifier, type: ShaderType): String? {
            if (type == ShaderType.VERTEX) overrides[id]?.let { return it }
            val ext = if (type == ShaderType.VERTEX) "vsh" else "fsh"
            return javaClass.classLoader.getResource("assets/${id.namespace}/shaders/${id.path}.$ext")?.readText()
        }
        override fun getInclude(id: Identifier): ShaderSource.CachedIncludeSource? = null
        override fun close() {}
    }

    private object Compiled : CompiledRenderPipeline {
        override fun isClosed() = false
        override fun close() {}
    }

    private fun kindOf(twin: RenderPipeline) = TwinShaders.Kind.ofTwin(twin.shaders[ShaderType.VERTEX])

    @Test fun failedTwinsAreDecidedPerReloadAndRefusedAtRecordTime() {
        RetainedPipelines.install()
        // reload 1: the pack's item shader can't be transformed -> every item twin fails to compile (no source)
        val broken = Source(mapOf(TwinShaders.Kind.ITEM.vanilla to vanilla("core/item.vsh").replace("in vec3 Normal;", "in vec4 Normal;")))
        val wrapped = TwinShaders.wrap(broken)
        val cache = IdentityHashMap<RenderPipeline, CompiledRenderPipeline>()
        for ((_, twin) in RetainedPipelines.twinsView()) if (kindOf(twin) != TwinShaders.Kind.ITEM) cache[twin] = Compiled
        val size = cache.size
        RetainedPipelines.onPipelineCacheChanged(cache, wrapped)
        assertEquals(RetainedPipelines.STATE_SHADER_PATCH, RetainedPipelines.state(RenderPipelines.ITEM_CUTOUT_GLINT))
        assertNull(RetainedPipelines.compiledTwin(RenderPipelines.ITEM_CUTOUT_GLINT))
        assertFalse(RetainedPipelines.usable(RenderPipelines.ITEM_CUTOUT_GLINT, null))
        assertFalse(RetainedPipelines.usable(RenderPipelines.ITEM_TRANSLUCENT, RenderPipelines.OIT_ITEM))
        assertTrue(RetainedPipelines.usable(RenderPipelines.TEXT, RenderPipelines.OIT_TEXT), "other kinds are unaffected")
        val item = RetainedPipelines.kindState(TwinShaders.Kind.ITEM)
        assertEquals(0, item.ok)
        assertEquals(RetainedPipelines.itemSources().size, item.failed)
        assertTrue(item.reason.startsWith("transform:inputType:Normal"), item.reason)
        assertEquals("pack-override", item.origin)
        assertEquals(size, cache.size, "deciding never compiles into the cache")
        assertTrue("\"item\": {\"origin\": \"pack-override\", \"derived\": false, \"ok\": 0" in RetainedPipelines.json(), RetainedPipelines.json())

        // reload 2: vanilla sources, one OIT stage twin failed to compile -> only render types reaching that stage are refused
        val vanillaSource = TwinShaders.wrap(Source(emptyMap()))
        val cache2 = IdentityHashMap<RenderPipeline, CompiledRenderPipeline>()
        val failedStage = RenderPipelines.OIT_ITEM_GLINT.getPipeline(net.minecraft.client.renderer.oit.OitStage.entries.last())
        for ((src, twin) in RetainedPipelines.twinsView()) if (src !== failedStage) cache2[twin] = Compiled
        RetainedPipelines.onPipelineCacheChanged(cache2, vanillaSource)
        assertEquals(RetainedPipelines.STATE_NOT_COMPILED, RetainedPipelines.state(failedStage))
        assertFalse(RetainedPipelines.usable(RenderPipelines.ITEM_TRANSLUCENT_GLINT, RenderPipelines.OIT_ITEM_GLINT))
        assertTrue(RetainedPipelines.usable(RenderPipelines.ITEM_TRANSLUCENT, RenderPipelines.OIT_ITEM))
        assertTrue(RetainedPipelines.usable(RenderPipelines.ITEM_CUTOUT_GLINT, null))
        assertEquals("compileFailed", RetainedPipelines.kindState(TwinShaders.Kind.ITEM).reason)
        assertEquals(1, RetainedPipelines.kindState(TwinShaders.Kind.ITEM).failed)
        assertEquals("vanilla", RetainedPipelines.kindState(TwinShaders.Kind.ITEM).origin)

        // no cache (shutdown) -> nothing usable
        RetainedPipelines.onPipelineCacheChanged(null, null)
        assertFalse(RetainedPipelines.usable(RenderPipelines.TEXT, null))
    }

    // ---------------------------------------------------------------- no render-thread compile of a twin, ever

    private fun node(cls: Class<*>): ClassNode = ClassNode().also {
        ClassReader(javaClass.classLoader.getResourceAsStream(cls.name.replace('.', '/') + ".class")!!.readBytes()).accept(it, ClassReader.SKIP_FRAMES)
    }

    private fun calls(c: ClassNode, owner: String, name: String, inMethod: String? = null): Int =
        c.methods.filter { inMethod == null || it.name == inMethod }.sumOf { m ->
            m.instructions.toArray().count { it is MethodInsnNode && it.owner == owner && it.name == name }
        }

    @Test fun retainedEnginesNeverCompileATwin() {
        val rs = "com/mojang/blaze3d/systems/RenderSystem"
        for (cls in listOf(io.github.aeterna.gpu.RetainedItemEngine::class.java, io.github.aeterna.gpu.RetainedTextEngine::class.java)) {
            val c = node(cls)
            assertEquals(0, calls(c, rs, "getCompiledPipelineNullable") + calls(c, rs, "getCompiledPipeline"), "${cls.simpleName} must use RetainedPipelines.compiledTwin")
        }
        val model = node(io.github.aeterna.gpu.RetainedModelEngine::class.java)
        assertEquals(0, calls(model, rs, "getCompiledPipeline"))
        assertEquals(1, calls(model, rs, "getCompiledPipelineNullable"), "only the vanilla pipeline of a split / fallback slot is looked up the vanilla way")
        val rp = "io/github/aeterna/gpu/RetainedPipelines"
        assertTrue(calls(node(io.github.aeterna.gpu.RetainedItemEngine::class.java), rp, "usable", "tryItem") > 0, "item record-time check")
        assertTrue(calls(node(io.github.aeterna.NameTagReplay::class.java), "io/github/aeterna/gpu/RetainedTextEngine", "drawable", "retainedMesh") > 0, "name tag record-time check")
    }
}
