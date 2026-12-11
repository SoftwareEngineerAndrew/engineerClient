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

// P09: slot 1 is deduped in GpuPassState. Exact only if (a) no backend drops vertex bindings on setPipeline and (b) every slot-1
// writer that shares a GpuPassState goes through it.
class InstanceBindTest {
    private fun node(name: String) = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
    }

    @Test
    fun setPipelineNeverClearsStoredVertexBindings() {
        for (c in listOf("com.mojang.renderpearl.backend.opengl.GlRenderPass", "com.mojang.renderpearl.backend.vulkan.VulkanRenderPass", "com.mojang.renderpearl.frontend.FrontendRenderPass")) {
            val m = node(c).methods.filter { it.name == "setPipeline" }
            assertTrue(m.isNotEmpty(), c)
            for (x in m) {
                val writes = x.instructions.filterIsInstance<FieldInsnNode>().filter { it.opcode == Opcodes.PUTFIELD || it.opcode == Opcodes.GETFIELD }.map { it.name }
                assertTrue("vertexBuffers" !in writes, "$c.setPipeline touches vertexBuffers: $writes")
                val calls = x.instructions.filterIsInstance<MethodInsnNode>().map { it.name }
                assertTrue("setVertexBuffer" !in calls && "vkCmdBindVertexBuffers" !in calls, "$c.setPipeline rebinds vertex buffers: $calls")
            }
        }
    }

    @Test
    fun everySlotOneWriterSharingAPassStateUsesIt() {
        for (f in Files.list(Path.of("src/aeterna/gpu")).filter { it.toString().endsWith(".java") }) {
            val s = Files.readString(f)
            if ("GpuPassState passState" !in s) continue
            assertEquals(0, Regex("""pass\.setVertexBuffer\(1,""").findAll(s).count(), "$f writes slot 1 around its GpuPassState")
        }
        val ps = Files.readString(Path.of("src/aeterna/gpu/GpuPassState.java"))
        assertTrue(Regex("""reset\(\) \{[^}]*lastInstanceSlice = null""").containsMatchIn(ps), "reset clears slot 1")
    }
}
