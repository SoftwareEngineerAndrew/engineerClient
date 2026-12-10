package io.github.aeterna

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Files
import java.nio.file.Path

// Every @Shadow in every mixin config names a member the target class itself declares (Mixin 0.8.7 looks in the target only, not
// its supertypes or interfaces), with a visibility the shadow does not reduce ("cannot reduce visibiliy of ... target method").
// adf877aa shadowed InterpolationHandler's hasActiveInterpolation()/cancel() on AbstractInterpolationHandler, which only inherits
// them: the mixin failed to apply, every entity packet threw, and the client crashed on login with a null player.
class MixinShadowTargetsTest {
    private val shadow = "Lorg/spongepowered/asm/mixin/Shadow;"

    private fun readClass(internalName: String): ClassNode? =
        javaClass.classLoader.getResourceAsStream("$internalName.class")?.use { s ->
            ClassNode().also { ClassReader(s.readBytes()).accept(it, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
        }

    private fun ann(list: List<AnnotationNode>?, desc: String) = list?.firstOrNull { it.desc == desc }

    private fun value(a: AnnotationNode, key: String): Any? {
        val v = a.values ?: return null
        for (i in 0 until v.size step 2) if (v[i] == key) return v[i + 1]
        return null
    }

    private fun mixinAnn(c: ClassNode) = ann(c.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;") ?: ann(c.visibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;")

    private fun targets(a: AnnotationNode): List<String> {
        val out = ArrayList<String>()
        (value(a, "value") as? List<*>)?.forEach { if (it is Type) out += it.internalName }
        (value(a, "targets") as? List<*>)?.forEach { if (it is String) out += it.replace('.', '/') }
        return out
    }

    private fun rank(access: Int) = when {
        access and Opcodes.ACC_PUBLIC != 0 -> 3
        access and Opcodes.ACC_PROTECTED != 0 -> 2
        access and Opcodes.ACC_PRIVATE != 0 -> 0
        else -> 1
    }

    @Suppress("UNCHECKED_CAST")
    private fun names(member: String, a: AnnotationNode, prefix: String?): List<String> {
        val base = if (prefix != null && member.startsWith(prefix)) member.substring(prefix.length) else member
        return listOf(base) + ((value(a, "aliases") as? List<String>) ?: emptyList())
    }

    @Test
    fun everyShadowResolvesInItsTargetClass() {
        val problems = ArrayList<String>()
        val skipped = ArrayList<String>()
        var checked = 0
        val configs = Files.list(Path.of("src/resources")).use { s -> s.filter { it.fileName.toString().endsWith(".mixins.json") }.toList() }
        assertTrue(configs.size >= 4, "mixin configs found: $configs")
        for (config in configs) {
            val json = JsonParser.parseString(Files.readString(config)).asJsonObject
            val pkg = json["package"].asString
            val entries = listOf("mixins", "client", "server").flatMap { k -> json[k]?.asJsonArray?.map { it.asString } ?: emptyList() }
            for (entry in entries) {
                val mixinName = "$pkg.$entry".replace('.', '/')
                val mixin = readClass(mixinName) ?: run { problems += "$config: $entry not on the test classpath"; null } ?: continue
                val m = mixinAnn(mixin) ?: run { problems += "$mixinName has no @Mixin"; null } ?: continue
                val pseudo = ann(mixin.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Pseudo;") != null
                for (t in targets(m)) {
                    val target = readClass(t)
                    if (target == null) {
                        if (pseudo) skipped += "$mixinName -> $t" else problems += "$mixinName -> $t: target not on the test classpath"
                        continue
                    }
                    for (f in mixin.fields) {
                        val a = ann(f.visibleAnnotations, shadow) ?: ann(f.invisibleAnnotations, shadow) ?: continue
                        checked++
                        val hit = names(f.name, a, null).firstNotNullOfOrNull { n -> target.fields.firstOrNull { it.name == n && it.desc == f.desc } }
                        if (hit == null) problems += "$mixinName field ${f.name}:${f.desc} not declared in $t"
                    }
                    for (mm in mixin.methods) {
                        val a = ann(mm.visibleAnnotations, shadow) ?: ann(mm.invisibleAnnotations, shadow) ?: continue
                        checked++
                        val prefix = (value(a, "prefix") as? String) ?: "shadow$"
                        val hit = names(mm.name, a, prefix).firstNotNullOfOrNull { n -> target.methods.firstOrNull { it.name == n && it.desc == mm.desc } }
                        when {
                            hit == null -> problems += "$mixinName method ${mm.name}${mm.desc} not declared in $t" +
                                (if (target.interfaces.isNotEmpty() || target.superName != null) " (inherited members can't be shadowed; call through the type that declares it)" else "")
                            rank(mm.access) < rank(hit.access) -> problems += "$mixinName method ${mm.name}${mm.desc} reduces the visibility of $t's declaration"
                        }
                    }
                }
            }
        }
        println("[MixinShadowTargetsTest] shadows checked=$checked problems=${problems.size} pseudo targets skipped=$skipped")
        assertTrue(checked > 50, "too few shadows checked ($checked): the scan is broken")
        assertTrue(problems.isEmpty(), "${problems.size} shadow problems:\n  " + problems.joinToString("\n  "))
    }
}
