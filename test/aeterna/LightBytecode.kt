package io.github.aeterna

import net.minecraft.client.renderer.entity.state.EntityRenderState
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import java.io.File
import java.util.jar.JarFile

// Shared jar access for the light / step-field bytecode tests. Every net/minecraft class of the 26.3 client jar is indexed once by
// header (super + method names, code skipped); full trees are parsed per class on demand. Holding every class's instructions in
// this object for the rest of the test JVM exhausted its 2 GB heap (a later test hit OutOfMemoryError).
internal object LightBytecode {
    val jarFile: File = File(EntityRenderState::class.java.protectionDomain.codeSource.location.toURI())

    class Header(val superName: String?, val methodNames: Set<String>)

    val index: Map<String, Header> by lazy {
        val out = HashMap<String, Header>()
        JarFile(jarFile).use { jar ->
            for (e in jar.entries()) {
                if (!e.name.endsWith(".class") || !e.name.startsWith("net/minecraft/")) continue
                val v = object : ClassVisitor(Opcodes.ASM9) {
                    var name = ""
                    var sup: String? = null
                    val methods = HashSet<String>()
                    override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
                        this.name = name
                        sup = superName
                    }
                    override fun visitMethod(access: Int, name: String, descriptor: String?, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                        methods.add(name)
                        return null
                    }
                }
                jar.getInputStream(e).use { ClassReader(it).accept(v, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
                out[v.name] = Header(v.sup, v.methods)
            }
        }
        out
    }

    val names: Set<String> get() = index.keys

    fun methodNames(internal: String): Set<String> = index[internal]?.methodNames ?: emptySet()

    // only the classes a test walks into (renderers, a few entities): bounded by what is asked
    private val parsed = HashMap<String, ClassNode>()

    fun repoClass(internal: String): ClassNode {
        val node = ClassNode()
        val stream = LightBytecode::class.java.classLoader.getResourceAsStream("$internal.class") ?: error("$internal not on the test classpath")
        stream.use { ClassReader(it).accept(node, ClassReader.SKIP_FRAMES) }
        return node
    }

    fun cls(internal: String): ClassNode = parsed.getOrPut(internal) {
        JarFile(jarFile).use { jar ->
            val e = jar.getJarEntry("$internal.class") ?: error("$internal not in ${jarFile.name}")
            val node = ClassNode()
            jar.getInputStream(e).use { ClassReader(it).accept(node, ClassReader.SKIP_FRAMES) }
            node
        }
    }

    fun isSubclass(internal: String, of: String): Boolean {
        var c: String? = internal
        while (c != null) {
            if (c == of) return true
            c = index[c]?.superName
        }
        return false
    }

    fun methods(c: ClassNode, name: String): List<MethodNode> = c.methods.filter { it.name == name }

    fun method(c: ClassNode, name: String, desc: String? = null): MethodNode =
        c.methods.singleOrNull { it.name == name && (desc == null || it.desc == desc) } ?: error("${c.name}.$name${desc ?: ""} not found (or ambiguous)")

    fun invokes(m: MethodNode): List<MethodInsnNode> = m.instructions.toArray().filterIsInstance<MethodInsnNode>()

    fun fieldInsns(m: MethodNode, opcode: Int): List<FieldInsnNode> = m.instructions.toArray().filterIsInstance<FieldInsnNode>().filter { it.opcode == opcode }

    fun isBridge(m: MethodNode): Boolean = (m.access and (Opcodes.ACC_BRIDGE or Opcodes.ACC_SYNTHETIC)) != 0
}
