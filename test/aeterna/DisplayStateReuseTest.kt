package io.github.aeterna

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
import org.objectweb.asm.tree.MethodNode

// P03: Display entities join RenderStateCache's live in-place refresh. That is exact only while every Display renderer rewrites
// every field of its state on every extract (a field left alone would keep last frame's value on the reused object).
class DisplayStateReuseTest {
    private fun node(name: String) = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream("$name.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
    }
    private val pkg = "net/minecraft/client/renderer/entity/"
    private val states = "net/minecraft/client/renderer/entity/state/"

    private fun extract(renderer: String, displayDesc: String): MethodNode =
        node(pkg + renderer).methods.single { it.name == "extractRenderState" && it.desc.startsWith("(L$displayDesc;") && (it.access and Opcodes.ACC_BRIDGE) == 0 }

    private fun puts(m: MethodNode) = m.instructions.toArray().filterIsInstance<FieldInsnNode>().filter { it.opcode == Opcodes.PUTFIELD }.map { it.name }.toSet()
    private fun calls(m: MethodNode) = m.instructions.toArray().filterIsInstance<MethodInsnNode>().map { it.owner.substringAfterLast('/') + "." + it.name }.toSet()
    private fun instanceFields(cls: String) = node(cls).fields.filter { it.access and Opcodes.ACC_STATIC == 0 }

    @Test
    fun baseExtractWritesEveryDisplayField() {
        val m = extract("DisplayRenderer", "net/minecraft/world/entity/Display")
        val fields = instanceFields(states + "DisplayEntityRenderState").map { it.name }.toSet()
        assertEquals(setOf("renderState", "interpolationProgress", "entityYRot", "entityXRot", "cameraYRot", "cameraXRot"), fields)
        assertTrue(puts(m).containsAll(fields), "missing: ${fields - puts(m)}")
        // straight-line: no branch can skip a write
        assertTrue(m.instructions.toArray().none { it is org.objectweb.asm.tree.JumpInsnNode }, "DisplayRenderer.extractRenderState branches")
    }

    @Test
    fun subclassExtractsRewriteTheirOwnFields() {
        val text = extract("DisplayRenderer\$TextDisplayRenderer", "net/minecraft/world/entity/Display\$TextDisplay")
        assertEquals(setOf("textRenderState", "cachedInfo"), instanceFields(states + "TextDisplayEntityRenderState").map { it.name }.toSet())
        assertTrue(puts(text).containsAll(setOf("textRenderState", "cachedInfo")))
        assertTrue(text.instructions.toArray().none { it is org.objectweb.asm.tree.JumpInsnNode })

        // final sub-states refilled in place: update on one branch, clear on the other
        val item = extract("DisplayRenderer\$ItemDisplayRenderer", "net/minecraft/world/entity/Display\$ItemDisplay")
        assertEquals(listOf("item"), instanceFields(states + "ItemDisplayEntityRenderState").map { it.name })
        assertTrue(calls(item).containsAll(setOf("ItemModelResolver.updateForNonLiving", "ItemStackRenderState.clear")), calls(item).toString())
        val block = extract("DisplayRenderer\$BlockDisplayRenderer", "net/minecraft/world/entity/Display\$BlockDisplay")
        assertEquals(listOf("blockModel"), instanceFields(states + "BlockDisplayEntityRenderState").map { it.name })
        assertTrue(calls(block).containsAll(setOf("BlockModelResolver.update", "BlockModelRenderState.clear")), calls(block).toString())
    }

    @Test
    fun theThreeDisplayStatesAreAllThereIs() {
        // a new Display state class would need its own proof before it is refreshed in place
        // the cache folder's hash differs per machine
        val jar = Path.of(javaClass.classLoader.getResource("${states}DisplayEntityRenderState.class")!!.toURI().schemeSpecificPart.substringAfter("file:").substringBefore("!"))
        val subs = java.util.zip.ZipFile(jar.toFile()).use { z ->
            z.entries().asSequence().filter { it.name.startsWith(states) && it.name.endsWith(".class") }.mapNotNull { e ->
                val n = ClassNode(); z.getInputStream(e).use { ClassReader(it.readBytes()).accept(n, ClassReader.SKIP_CODE) }
                n.name.substringAfterLast('/').takeIf { n.superName == states + "DisplayEntityRenderState" }
            }.toSet()
        }
        assertEquals(setOf("ItemDisplayEntityRenderState", "TextDisplayEntityRenderState", "BlockDisplayEntityRenderState"), subs)
    }

    @Test
    fun cacheUsesOneTypeCheckOnBothPaths() {
        val src = Files.readString(Path.of("src/aeterna/RenderStateCache.java"))
        assertEquals(3, Regex("liveStateType\\(").findAll(src).count(), "definition + refreshLive + remember")
        assertTrue("!(state instanceof LivingEntityRenderState)" !in src)
    }
}
