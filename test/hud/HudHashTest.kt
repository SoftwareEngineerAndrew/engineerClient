package com.engineerclient.hud

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A HUD without a state hash, or one attached to Fabric's HUD on its own, is redrawn every tick even with nothing to show. */
class HudHashTest {
    private val classes = System.getProperty("java.class.path").split(File.pathSeparator)
        .map(::File).filter { it.isDirectory && it.name == "main" && it.parentFile.parentFile.name == "classes" }
        .flatMap { dir -> dir.walk().filter { it.extension == "class" } }
        .map { f -> ClassNode().also { ClassReader(f.readBytes()).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) } }

    private fun calls(c: ClassNode) = c.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }

    @Test fun everyHudHasAHash() {
        var found = 0
        val without = sortedMapOf<String, Int>()
        for (c in classes) {
            if (c.name == MODULE) continue
            val calls = calls(c)
            val huds = calls.filter { (it.name == "HUD" || it.name == "HUD\$default") && it.desc.endsWith(")L$SETTING;") }
            found += huds.size
            val missing = huds.count { !passesHash(it) } - calls.count { it.owner == SETTING && it.name == "withStateHash" }
            if (missing > 0) without[c.name] = missing
        }
        assertTrue(found > 60, "only $found HUDs found: are they still made the same way?")
        assertEquals(emptyMap(), without, "HUDs without a stateHash (see AGENTS.md)")
    }

    @Test fun nothingElseIsAttached() {
        val attached = classes.filter { c -> calls(c).any { it.owner.endsWith("/HudElementRegistry") && (it.name.startsWith("attach") || it.name.startsWith("add")) } }
        assertEquals(listOf("com/adm/features/ModuleManager"), attached.map { it.name }, "use EngineerHudCache.overlay")
    }

    /** Whether the call gives stateHash itself: its bit in the mask of defaulted parameters is clear. */
    private fun passesHash(call: MethodInsnNode): Boolean {
        if (call.name == "HUD") return true
        val mask = when (val i = call.previous.previous) {
            is IntInsnNode -> i.operand
            is InsnNode -> i.opcode - Opcodes.ICONST_0
            else -> error("no mask before ${call.name}")
        }
        return mask and STATE_HASH == 0
    }

    private companion object {
        const val MODULE = "com/adm/features/Module"
        const val SETTING = "com/adm/clickgui/settings/impl/HUDSetting"
        const val STATE_HASH = 1 shl 6
    }
}
