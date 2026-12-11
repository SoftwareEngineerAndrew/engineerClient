package io.github.aeterna

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.TypeInsnNode

// P13: identity answers are exact while both vanilla lookups are Util.memoize of pure functions and the redirect ordinals hold
class EquipmentLayerMemoTest {
    private fun node(c: String) = ClassNode().also { n -> javaClass.classLoader.getResourceAsStream("$c.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) } }

    @Test
    fun layerLookupIsTheFirstApplyAndBothLookupsAreMemoized() {
        val elr = node("net/minecraft/client/renderer/entity/layers/EquipmentLayerRenderer")
        val m = elr.methods.single { it.name == "renderLayers" && it.desc.endsWith("Lnet/minecraft/resources/Identifier;II)V") }
        val insns = m.instructions.toArray()
        val applies = insns.indices.filter { (insns[it] as? MethodInsnNode)?.name == "apply" }
        assertEquals(2, applies.size)
        val newKey = insns.indexOfFirst { (it as? TypeInsnNode)?.desc?.endsWith("EquipmentLayerRenderer\$LayerTextureKey") == true }
        val newTrim = insns.indexOfFirst { (it as? TypeInsnNode)?.desc?.endsWith("EquipmentLayerRenderer\$TrimTextureKey") == true }
        assertTrue(newKey in 0 until applies[0] && applies[0] < newTrim, "ordinal 0 is the layer texture lookup")
        assertEquals(1, insns.count { (it as? MethodInsnNode)?.name == "armorCutoutNoCull" })
        assertEquals(1, insns.count { (it as? MethodInsnNode)?.name == "armorCutoutNoCullGlint" })
        val ctor = elr.methods.single { it.name == "<init>" }.instructions.toArray()
        val put = ctor.indexOfFirst { (it as? FieldInsnNode)?.name == "layerTextureLookup" }
        assertEquals("memoize", (ctor[put - 1] as MethodInsnNode).name)
        val lam = elr.methods.single { it.name == "lambda\$new\$0" }.instructions.filterIsInstance<MethodInsnNode>().map { it.name }
        assertEquals(listOf("getTextureLocation"), lam, "the lookup is a pure field read of the key's layer")
        val rt = node("net/minecraft/client/renderer/rendertype/RenderTypes").methods.single { it.name == "<clinit>" }.instructions.toArray()
        for (f in listOf("ARMOR_CUTOUT_NO_CULL", "ARMOR_CUTOUT_NO_CULL_GLINT")) {
            val i = rt.indexOfFirst { (it as? FieldInsnNode)?.name == f && it.opcode == org.objectweb.asm.Opcodes.PUTSTATIC }
            assertEquals("memoize", (rt[i - 1] as MethodInsnNode).name, f)
        }
    }
}
