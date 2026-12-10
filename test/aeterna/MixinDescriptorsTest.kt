package io.github.aeterna

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import java.nio.file.Files
import java.nio.file.Path

// §2b: every descriptor declared in optional mixin configs (sodium + core) resolves cleanly against the target bytecode,
// PersonalBestSimMixin's @ModifyVariable carries full trailing params, and MixinGate's ERROR tripwire catches real misses.
class MixinDescriptorsTest {
    private val injectorDescs = setOf(
        "Lorg/spongepowered/asm/mixin/injection/Inject;",
        "Lorg/spongepowered/asm/mixin/injection/Redirect;",
        "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;",
        "Lorg/spongepowered/asm/mixin/injection/ModifyArg;",
        "Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;",
        "Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;",
        "Lcom/llamalad7/mixinextras/injector/v2/WrapWithCondition;",
        "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;",
    )

    private fun readClass(internalName: String): ClassNode {
        val stream = javaClass.classLoader.getResourceAsStream("$internalName.class")
            ?: throw AssertionError("Missing class on test classpath: $internalName")
        return stream.use { s ->
            ClassNode().also { ClassReader(s.readBytes()).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun annValue(ann: AnnotationNode, key: String): Any? {
        val vals = ann.values ?: return null
        for (i in 0 until vals.size step 2) {
            if (vals[i] == key) return vals[i + 1]
        }
        return null
    }

    private fun targetClasses(mixin: ClassNode): List<String> {
        val ann = mixin.invisibleAnnotations?.firstOrNull { it.desc == "Lorg/spongepowered/asm/mixin/Mixin;" }
            ?: mixin.visibleAnnotations?.firstOrNull { it.desc == "Lorg/spongepowered/asm/mixin/Mixin;" }
            ?: throw AssertionError("No @Mixin annotation on ${mixin.name}")
        val out = ArrayList<String>()
        (annValue(ann, "value") as? List<*>)?.forEach { if (it is Type) out += it.internalName }
        (annValue(ann, "targets") as? List<*>)?.forEach { if (it is String) out += it.replace('.', '/') }
        assertTrue(out.isNotEmpty(), "Empty @Mixin targets on ${mixin.name}")
        return out
    }

    private fun parseInvokeTarget(target: String): Triple<String, String, String>? {
        val semi = target.indexOf(';')
        val paren = target.indexOf('(')
        if (!target.startsWith("L") || semi < 0 || paren < semi) return null
        val owner = target.substring(1, semi)
        val name = target.substring(semi + 1, paren)
        val desc = target.substring(paren)
        return Triple(owner, name, desc)
    }

    private fun matchMethod(targetClass: ClassNode, spec: String): List<MethodNode> {
        val paren = spec.indexOf('(')
        return if (paren >= 0) {
            val name = spec.substring(0, paren)
            val desc = spec.substring(paren)
            targetClass.methods.filter { it.name == name && it.desc == desc }
        } else {
            targetClass.methods.filter { it.name == spec }
        }
    }

    private fun verifyConfig(configPath: String) {
        val obj = JsonParser.parseString(Files.readString(Path.of(configPath))).asJsonObject
        val pkg = obj.get("package").asString.replace('.', '/')
        val arr = obj.getAsJsonArray("client")
        var checkedHandlers = 0
        for (el in arr) {
            val mixinName = "$pkg/${el.asString}"
            val mixin = readClass(mixinName)
            val targets = targetClasses(mixin).map { readClass(it) }
            for (m in mixin.methods) {
                val allAnns = (m.visibleAnnotations.orEmpty() + m.invisibleAnnotations.orEmpty())
                val inj = allAnns.firstOrNull { it.desc in injectorDescs } ?: continue
                checkedHandlers++
                val methods = (annValue(inj, "method") as? List<*>)?.map { it.toString() }
                    ?: error("Missing method on ${mixin.name}.${m.name}")
                for (targetClass in targets) {
                    val at = annValue(inj, "at") as? AnnotationNode
                    val atValue = at?.let { annValue(it, "value")?.toString() }
                    val invokeTarget = at?.let { annValue(it, "target")?.toString() }?.let(::parseInvokeTarget)
                    for (ms in methods) {
                        val resolved = matchMethod(targetClass, ms)
                        assertTrue(resolved.isNotEmpty(), "${mixin.name}.${m.name}: target method '$ms' missing in ${targetClass.name}")
                        if (atValue == "INVOKE" && invokeTarget != null) {
                            val (io, iname, idesc) = invokeTarget
                            val foundCall = resolved.any { tm ->
                                tm.instructions.any { insn ->
                                    insn is MethodInsnNode && insn.owner == io && insn.name == iname && insn.desc == idesc
                                }
                            }
                            assertTrue(
                                foundCall,
                                "${mixin.name}.${m.name}: INVOKE target L$io;$iname$idesc not found in ${targetClass.name}.$ms"
                            )
                        }
                    }
                    // SpongePowered Mixin rejects @ModifyVariable (without argsOnly=true) whose trailing params omit target args
                    if (inj.desc == "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;" && annValue(inj, "argsOnly") != true) {
                        val handlerArgs = Type.getArgumentTypes(m.desc)
                        if (handlerArgs.size > 1) {
                            for (tm in resolvedOrAll(targetClass, methods)) {
                                val targetArgs = Type.getArgumentTypes(tm.desc)
                                assertEquals(
                                    targetArgs.toList(),
                                    handlerArgs.drop(1),
                                    "${mixin.name}.${m.name}: @ModifyVariable trailing args must match ${targetClass.name}.${tm.name}${tm.desc}"
                                )
                            }
                        }
                    }
                }
            }
        }
        assertTrue(checkedHandlers > 0, "No handlers checked in $configPath")
    }

    private fun resolvedOrAll(targetClass: ClassNode, specs: List<String>) =
        specs.flatMap { matchMethod(targetClass, it) }

    @Test
    fun allSodiumAndCoreMixinDescriptorsMatchTargetBytecode() {
        verifyConfig("src/resources/engineerclient.sodium.mixins.json")
        verifyConfig("src/resources/engineerclient.core.mixins.json")
        // PersonalBest.time(String, float, ...) stores oldPB to the 1st FSTORE (float ordinal 1, after float parameter time).
        val pb = readClass("com/adm/utils/PersonalBest").methods.first { it.name == "time" && !it.name.endsWith("\$default") }
        val fstores = pb.instructions.toArray().filterIsInstance<org.objectweb.asm.tree.VarInsnNode>()
            .filter { it.opcode == org.objectweb.asm.Opcodes.FSTORE }
        assertEquals(listOf(6), fstores.map { it.`var` }, "PersonalBest.time must store oldPB at FSTORE slot 6")
        val ecNoNewPb = readClass("com/engineerclient/mixin/core/PersonalBestSimMixin").methods.first { it.name == "ec\$noNewPb" }
        val mvAnn = (ecNoNewPb.visibleAnnotations.orEmpty() + ecNoNewPb.invisibleAnnotations.orEmpty())
            .first { it.desc == "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;" }
        assertEquals(1, annValue(mvAnn, "ordinal"), "ec\$noNewPb targets float ordinal 1 (oldPB), not ordinal 0 (time arg)")
    }

    @Test
    fun mixinGateDetectsMatchedAndMissingHandlers() {
        MixinGate.PARTIALS.clear()
        MixinGate.partialCount = 0

        val mixinNode = ClassNode().apply {
            name = "test/FakeMixin"
            methods.add(MethodNode(0, "ec\$found", "()V", null, null).apply {
                visitAnnotation("Lcom/llamalad7/mixinextras/injector/v2/WrapWithCondition;", false)
            })
            methods.add(MethodNode(0, "ec\$missing", "()V", null, null).apply {
                visitAnnotation("Lorg/spongepowered/asm/mixin/injection/Inject;", false)
            })
        }
        val targetNode = ClassNode().apply {
            name = "test/FakeTarget"
            methods.add(MethodNode(0, "tick", "()V", null, null).apply {
                instructions.add(MethodInsnNode(184, "test/FakeTarget", "handler\$abc\$ec\$found", "()V", false))
                instructions.add(InsnNode(177))
            })
        }
        val unmatched = MixinGate.unmatchedHandlers(targetNode, mixinNode)
        assertEquals(listOf("ec\$missing"), unmatched)

        MixinGate.verifyClass("test.FakeTarget", "FakeMixin", mixinNode, targetNode)
        assertEquals(1, MixinGate.partialCount)
        assertFalse(MixinGate.PARTIALS.isEmpty())
        assertTrue(MixinGate.partialsJson().contains("ec\$missing"))

        // clean up global tripwire state after unit test so other tests/runs see zero
        MixinGate.PARTIALS.clear()
        MixinGate.partialCount = 0
    }
}
