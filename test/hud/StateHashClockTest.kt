package com.engineerclient.hud

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import java.io.File

// AGENTS.md rule 7: the epoch path reuses a widget's hash until a tick, packet, setting or input epoch moves, unless its last
// stateHash read went through EngineerHudCache (frameToken / countWhile / wallMillis mark it frame-dependent). A raw clock read
// anywhere a stateHash reaches (lambda bodies and the mod methods they call) goes stale between epochs.
class StateHashClockTest {
    private val clocks = setOf(
        "java/lang/System.currentTimeMillis", "java/lang/System.nanoTime",
        "net/minecraft/util/Util.getMillis", "net/minecraft/util/Util.getNanos", "net/minecraft/util/Util.getEpochMillis",
        "net/minecraft/client/Minecraft.getDeltaTracker", "java/time/Instant.now",
    )
    // recompute only when tickToken() moves to a new bucket (a tick epoch), so their clock reads are epoch-exact
    private val tickGated = setOf(
        "com/engineerclient/performance/AeternaModule.waveHudLines", "com/engineerclient/performance/AeternaModule.driverLines",
        "com/engineerclient/performance/AeternaModule.entityStatesLine", "com/engineerclient/visual/Performance.ensurePerfSampled",
    )
    private val classes = HashMap<String, ClassNode>()

    private fun load() {
        val roots = listOf(com.adm.clickgui.settings.impl.HUDSetting::class.java, io.github.aeterna.Aeterna::class.java)
            .map { File(it.protectionDomain.codeSource.location.toURI()) }.distinct()
        for (root in roots) root.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach { f ->
            val c = ClassNode()
            ClassReader(f.readBytes()).accept(c, ClassReader.SKIP_FRAMES)
            classes[c.name] = c
        }
    }

    private fun method(owner: String, name: String, desc: String): MethodNode? {
        var c = classes[owner]
        while (c != null) {
            c.methods.firstOrNull { it.name == name && it.desc == desc }?.let { return it }
            c = classes[c.superName]
        }
        return null
    }

    private fun sanctioned(owner: String) = owner.startsWith("com/engineerclient/hud/EngineerHudCache")

    // first raw clock call reachable from m (mod methods only, EngineerHudCache helpers excluded), as a path
    private fun clockPath(owner: String, m: MethodNode, depth: Int, seen: HashSet<String>): String? {
        if (!seen.add(owner + "." + m.name + m.desc)) return null
        for (insn in m.instructions) {
            if (insn !is MethodInsnNode) continue
            val key = insn.owner + "." + insn.name
            if (key in clocks) return "$owner.${m.name} -> $key"
            if (depth == 0 || sanctioned(insn.owner) || insn.owner !in classes || key in tickGated) continue
            val callee = method(insn.owner, insn.name, insn.desc) ?: continue
            clockPath(insn.owner, callee, depth - 1, seen)?.let { return "$owner.${m.name} -> $it" }
        }
        return null
    }

    private fun stateHashRoots(): List<Pair<String, MethodNode>> {
        val out = ArrayList<Pair<String, MethodNode>>()
        for (c in classes.values) {
            if (sanctioned(c.name)) continue
            if ("com/engineerclient/hud/StateHash" in c.interfaces) c.methods.firstOrNull { it.name == "hash" && it.desc == "()J" }?.let { out += c.name to it }
            for (m in c.methods) for (insn in m.instructions) {
                if (insn !is InvokeDynamicInsnNode || insn.bsmArgs.size < 2) continue
                val impl = insn.bsmArgs[1] as? Handle ?: continue
                val ret = org.objectweb.asm.Type.getReturnType(insn.desc).internalName
                val isRoot = when (ret) {
                    "com/engineerclient/hud/StateHash" -> true
                    "kotlin/jvm/functions/Function0" -> {
                        var n = insn.next
                        while (n != null && n !is MethodInsnNode) n = n.next
                        n is MethodInsnNode && (n.name == "withStateHash" || n.name == "HUD" || n.name.startsWith("HUD\$default"))
                    }
                    else -> false
                }
                if (!isRoot || impl.tag != Opcodes.H_INVOKESTATIC && impl.tag != Opcodes.H_INVOKEVIRTUAL && impl.tag != Opcodes.H_INVOKESPECIAL) continue
                method(impl.owner, impl.name, impl.desc)?.let { out += impl.owner to it }
            }
        }
        return out
    }

    @Test
    fun noRawClockInStateHash() {
        load()
        val roots = stateHashRoots()
        assertTrue(roots.size > 40, "found ${roots.size} stateHash bodies")
        val bad = roots.mapNotNull { (o, m) -> clockPath(o, m, 4, HashSet()) }.sorted()
        assertTrue(bad.isEmpty(), "stateHash reads a clock outside EngineerHudCache (use wallMillis / countWhile / tickWhile):\n" + bad.joinToString("\n"))
    }
}
