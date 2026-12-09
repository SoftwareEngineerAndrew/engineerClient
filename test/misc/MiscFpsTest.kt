package com.engineerclient.misc

import com.adm.events.core.Event
import com.adm.events.core.GateState
import com.adm.events.core.PostGuard
import com.adm.utils.render.BoxBatch
import com.engineerclient.render.overlay.RetainedBatch
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.File
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Misc FPS pass: per-packet SetData listeners carry their area gate, unread counters stay off, the content-keyed layer
// hashes once, and the vanilla outline shapes Block Overlay treats as context-dependent are exactly the ones that are.
class MiscFpsTest {
    class Unheard : Event

    private val mainDirs: List<File> = System.getProperty("java.class.path").split(File.pathSeparator)
        .map { File(it) }.filter { it.isDirectory && it.name == "main" && it.parentFile.parentFile.name == "classes" }

    private fun classes(owner: String): List<ClassNode> = mainDirs.flatMap { dir ->
        val base = File(dir, owner.substringBeforeLast('/'))
        val simple = owner.substringAfterLast('/')
        base.listFiles { f -> f.extension == "class" && (f.nameWithoutExtension == simple || f.nameWithoutExtension.startsWith("$simple$")) }.orEmpty().map { f ->
            ClassNode().also { ClassReader(f.readBytes()).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
        }
    }

    private fun longConst(i: AbstractInsnNode): Long? = when {
        i is LdcInsnNode && i.cst is Long -> i.cst as Long
        i is InsnNode && i.opcode == Opcodes.LCONST_0 -> 0L
        i is InsnNode && i.opcode == Opcodes.LCONST_1 -> 1L
        else -> null
    }

    // gate of every on<EntityEvent.SetData> registered by the owner (and its nested/lambda classes)
    private fun setDataGates(owner: String): List<Long> {
        val gates = ArrayList<Long>()
        for (c in classes(owner)) for (m in c.methods) {
            val insns = m.instructions.toArray()
            var from = 0
            for ((i, insn) in insns.withIndex()) {
                if (insn !is MethodInsnNode || insn.owner != "com/adm/events/core/EventBus" || insn.name != "registerListener") continue
                val window = insns.copyOfRange(from, i)
                from = i + 1
                val setData = window.any { it is LdcInsnNode && (it.cst as? Type)?.internalName == "com/adm/events/EntityEvent\$SetData" }
                if (!setData) continue
                val longs = window.mapNotNull(::longConst)
                assertEquals(1, longs.size, "$owner: one gate constant per registration, found $longs")
                gates += longs[0]
            }
        }
        return gates
    }

    @Test fun setDataListenersCarryTheirAreaGate() {
        val expect = mapOf(
            "com/adm/features/impl/dungeon/puzzlesolvers/PuzzleSolvers" to GateState.CLEAR,
            "com/engineerclient/dungeon/MiniWarning" to GateState.DUNGEON,
            "com/engineerclient/devices/DevArrows" to GateState.F7,
            "com/engineerclient/devices/DevArrowAlign" to GateState.F7,
            "com/engineerclient/terminals/TermStatus" to GateState.F7,
            "com/adm/features/impl/boss/LividSolver" to GateState.BOSS,
        )
        assertTrue(mainDirs.isNotEmpty())
        for ((owner, gate) in expect) {
            val gates = setDataGates(owner)
            assertTrue(gates.isNotEmpty(), "$owner registers no SetData listener: is the scan still right?")
            assertTrue(gates.all { it == gate }, "$owner: SetData gates $gates, expected all on $gate")
        }
    }

    @Test fun skipCountersRunOnlyWhileCounted() {
        val enabled = PostGuard.enabled
        val counting = PostGuard.counting
        try {
            PostGuard.enabled = true
            PostGuard.counting = false
            val before = PostGuard.skipped()
            assertFalse(PostGuard.wants(Unheard::class.java))
            assertEquals(before, PostGuard.skipped(), "nobody reads the counters: no counting")
            PostGuard.counting = true
            assertFalse(PostGuard.wants(Unheard::class.java))
            assertEquals(before + 1, PostGuard.skipped())
        } finally {
            PostGuard.enabled = enabled
            PostGuard.counting = counting
        }
    }

    @Test fun contentKeyedLayerKeepsTheScratchHash() {
        val rb = RetainedBatch()
        val scratch = BoxBatch()
        var x = 0.0
        fun draw() = rb.updateContent(scratch) { it.filled(x, 0.0, 0.0, x + 1, 1.0, 1.0, -1, depth = true) }
        assertEquals(RetainedBatch.RB_FIRST, draw())
        assertEquals(rb.batch.contentHash(), rb.hash)
        assertEquals(RetainedBatch.NONE, draw())
        x = 2.0
        assertEquals(RetainedBatch.RB_KEY, draw())
        assertEquals(rb.batch.contentHash(), rb.hash)
        assertEquals(scratch.contentHash(), rb.hash)
    }

    // BlockOverlay re-reads the shape for exactly these: held item (CollisionContext) and the block entity (shulker lid)
    @Test fun outlineShapesThatReadMoreThanStateAndPos() {
        val shapeDesc = "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;" +
            "Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;"
        val loc = File(net.minecraft.world.level.block.Block::class.java.protectionDomain.codeSource.location.toURI())
        val context = sortedSetOf<String>()
        val level = sortedSetOf<String>()
        var scanned = 0
        fun scan(bytes: ByteArray) {
            val c = ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
            val m = c.methods.firstOrNull { it.name == "getShape" && it.desc == shapeDesc } ?: return
            scanned++
            for (i in m.instructions) {
                if (i !is MethodInsnNode) continue
                if (i.owner == "net/minecraft/world/phys/shapes/CollisionContext") context += c.name.substringAfterLast('/')
                if (i.owner == "net/minecraft/world/level/BlockGetter" || i.owner == "net/minecraft/world/level/Level") level += c.name.substringAfterLast('/')
            }
        }
        if (loc.isDirectory) loc.walk().filter { it.extension == "class" && it.path.contains("net/minecraft/world/level/block/") }.forEach { scan(it.readBytes()) }
        else JarFile(loc).use { jar ->
            for (e in jar.entries()) if (e.name.startsWith("net/minecraft/world/level/block/") && e.name.endsWith(".class")) scan(jar.getInputStream(e).readBytes())
        }
        assertTrue(scanned > 100, "only $scanned getShape overrides found: is the scan still right?")
        assertEquals(sortedSetOf("LightBlock", "ScaffoldingBlock"), context)
        assertEquals(sortedSetOf("ShulkerBoxBlock"), level)
    }
}
