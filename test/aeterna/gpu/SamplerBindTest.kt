package io.github.aeterna.gpu

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode

// N12: GpuPassState keeps sampler / render-type bindings across setPipeline. Exact while vanilla's FrontendRenderPass stores every
// uniform before checking the pipeline and re-applies the stored map on setPipeline, and every in-phase sampler bind uses it.
class SamplerBindTest {
    private val frp = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream("com/mojang/renderpearl/frontend/FrontendRenderPass.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
    }

    @Test
    fun frontendStoresEveryUniformThenReappliesItOnSetPipeline() {
        val store = frp.methods.single { it.name == "setUniform" && it.desc == "(Ljava/lang/String;Ljava/lang/Object;)V" }
        val seq = store.instructions.toArray().mapNotNull {
            when (it) {
                is MethodInsnNode -> it.name
                is FieldInsnNode -> if (it.opcode == Opcodes.GETFIELD) it.name else null
                else -> null
            }
        }
        assertTrue(seq.indexOf("put") in 0 until seq.indexOf("boundPipeline"), "stored before the pipeline check: $seq")
        val setPipeline = frp.methods.single { it.name == "setPipeline" }
        val calls = setPipeline.instructions.filterIsInstance<MethodInsnNode>().map { "${it.owner.substringAfterLast('/')}.${it.name}" }
        assertTrue("HashMap.forEach" in calls, "setPipeline re-applies the stored uniforms: $calls")
    }

    @Test
    fun pipelineChangeKeepsTextureMemoryAndEveryPhaseSamplerBindUsesIt() {
        val ps = Files.readString(Path.of("src/aeterna/gpu/GpuPassState.java"))
        val bind = ps.substringAfter("public void bindPipeline(").substringBefore("\n   }\n")
        assertTrue("resetSamplers" !in bind && "lastRenderType = null" !in bind, bind)
        for (f in Files.list(Path.of("src/aeterna/gpu")).filter { it.toString().endsWith(".java") }) {
            val s = Files.readString(f)
            if ("GpuPassState passState" !in s || f.fileName.toString() == "GpuPassState.java") continue
            assertEquals(0, Regex("""pass\.setUniform\("Sampler|textureView\(\), \w+\.sampler\(\)\)""").findAll(s).count(), "$f binds a texture around its GpuPassState")
        }
    }
}
