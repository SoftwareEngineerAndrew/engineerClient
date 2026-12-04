package com.engineerclient

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.Frame
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The event bus calls only subscribed objects, and says nothing about the rest: an object with on<> that is neither a module
 * nor ever given to EventBus.subscribe or SubscribeWhile.add has listeners that never run.
 */
class ListenersTest {
    private val classes = System.getProperty("java.class.path").split(File.pathSeparator)
        .map(::File).filter { it.isDirectory && it.name == "main" && it.parentFile.parentFile.name == "classes" }
        .flatMap { dir -> dir.walk().filter { it.extension == "class" } }
        .map { f -> ClassNode().also { ClassReader(f.readBytes()).accept(it, ClassReader.SKIP_DEBUG) } }
        .associateBy { it.name }

    private val listening = sortedMapOf<String, String>()
    private val subscribed = HashSet<String>()
    private val unknown = ArrayList<String>()

    @Test fun everyListenerIsSubscribed() {
        for (c in classes.values) if (!c.name.startsWith(CORE)) for (m in c.methods) read(c, m)
        assertTrue(listening.size > 100, "only ${listening.size} listening objects found: is the bus still read right?")
        assertEquals(emptyList(), unknown, "listeners whose object can't be told")
        val dead = listening.filterKeys { it !in subscribed && !isModule(it) }
        assertEquals(emptyMap(), dead, "never subscribed, so their listeners never run (add EventBus.subscribe or SubscribeWhile.add)")
    }

    private fun isModule(name: String): Boolean = generateSequence(classes[name]) { classes[it.superName] }.any { it.name == MODULE }

    private fun read(c: ClassNode, m: MethodNode) {
        val calls = m.instructions.filterIsInstance<MethodInsnNode>().filter { it.owner == BUS || it.owner == GATES }
        if (calls.isEmpty()) return
        val code = Code(c, m)
        for (call in calls) when {
            call.owner == BUS && call.name == "registerListener" -> {
                val types = code.arg(call, 0).flatMap { code.classOf(it) }
                if (types.isEmpty()) unknown += "${c.name}.${m.name}"
                for (t in types) listening[t] = "${c.name}.${m.name}"
            }
            call.owner == BUS && call.name == "subscribe" || call.owner == GATES && call.name.startsWith("add") -> {
                val types = code.arg(call, if (call.name == "add\$default") 1 else 0).flatMap { code.typeOf(it) }
                // One out of a list: whatever objects the method names.
                subscribed += if (types.any { it in classes }) types else code.objects()
            }
        }
    }

    /** Follows a value on the stack back to the object it came from. */
    private class Code(private val c: ClassNode, private val m: MethodNode) {
        private val frames: Array<Frame<SourceValue>?> = Analyzer(SourceInterpreter()).analyze(c.name, m)
        private fun frame(i: AbstractInsnNode) = frames[m.instructions.indexOf(i)]

        fun arg(call: MethodInsnNode, n: Int): Set<AbstractInsnNode> {
            val f = frame(call) ?: return emptySet()
            return f.getStack(f.stackSize - Type.getArgumentTypes(call.desc).size + n).insns
        }

        private fun top(i: AbstractInsnNode) = frame(i)?.let { it.getStack(it.stackSize - 1).insns }.orEmpty()

        fun classOf(i: AbstractInsnNode): Set<String> = when {
            i is MethodInsnNode && i.name == "getClass" -> top(i).flatMapTo(HashSet()) { typeOf(it) }
            i is VarInsnNode -> from(i).flatMapTo(HashSet()) { classOf(it) }
            else -> emptySet()
        }

        fun typeOf(i: AbstractInsnNode): Set<String> = when {
            i is FieldInsnNode -> setOf(Type.getType(i.desc).internalName)
            i.opcode == Opcodes.CHECKCAST -> top(i).flatMapTo(HashSet()) { typeOf(it) }
            i is VarInsnNode && i.opcode == Opcodes.ALOAD && i.`var` == 0 && m.access and Opcodes.ACC_STATIC == 0 -> setOf(c.name)
            i is VarInsnNode -> from(i).flatMapTo(HashSet()) { typeOf(it) }
            else -> emptySet()
        }

        private fun from(i: VarInsnNode) = if (i.opcode == Opcodes.ASTORE) top(i) else frame(i)?.getLocal(i.`var`)?.insns.orEmpty()

        fun objects() = m.instructions.filterIsInstance<FieldInsnNode>().filter { it.name == "INSTANCE" }.map { it.owner }
    }

    private companion object {
        const val CORE = "com/adm/events/core/"
        const val BUS = CORE + "EventBus"
        const val GATES = CORE + "SubscribeWhile"
        const val MODULE = "com/adm/features/Module"
    }
}
