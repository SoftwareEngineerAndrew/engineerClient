package com.engineerclient.adr

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.TypeInsnNode
import kotlin.test.Test
import kotlin.test.assertTrue

// ServerUtils queues a client-only tick marker into vanilla's packet queue: the lossless "told" hook must skip it.
class LosslessTickMarkerTest {
    private fun node(name: String) = ClassNode().also {
        ClassReader(javaClass.classLoader.getResourceAsStream("$name.class")!!.readBytes()).accept(it, 0)
    }

    @Test
    fun toldHookSkipsTickMarker() {
        val hook = node("com/engineerclient/mixin/LosslessPacketProcessorMixin").methods.single { it.name == "ec\$losslessTold" }
        val calls = hook.instructions.filterIsInstance<MethodInsnNode>()
        val check = calls.indexOfFirst { it.owner == "com/adm/utils/ServerUtils" && it.name == "isTickMarker" }
        val told = calls.indexOfFirst { it.owner == "adm/line/Encoder" && it.name == "told" }
        assertTrue(check >= 0 && told > check)
    }

    @Test
    fun isTickMarkerTestsMarkerClass() {
        val m = node("com/adm/utils/ServerUtils").methods.single { it.name == "isTickMarker" && (it.access and Opcodes.ACC_STATIC) != 0 }
        assertTrue(m.instructions.filterIsInstance<TypeInsnNode>().any { it.opcode == Opcodes.INSTANCEOF && it.desc == "com/adm/utils/ServerUtils\$ServerTickMarker" })
    }
}
