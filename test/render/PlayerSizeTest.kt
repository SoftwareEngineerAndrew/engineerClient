package com.engineerclient.render

import com.adm.features.impl.render.PlayerSizeRules
import com.adm.features.impl.render.PlayerSizeState
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.world.phys.Vec3
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

// Player Size: the 26.3 bytecode its hooks rely on, and the name tag never compounding (the reused-state bug: scale() used to
// rewrite nameTagAttachment every frame, so with Reuse Entity States a scaled player's tag climbed).
class PlayerSizeTest {
    private val stateOwner = "net/minecraft/client/renderer/entity/state/EntityRenderState"

    private fun node(internal: String): ClassNode = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream("$internal.class")
        assertNotNull(bytes, "$internal not on the test classpath")
        ClassReader(bytes.readBytes()).accept(it, ClassReader.SKIP_FRAMES)
    }

    private fun method(c: ClassNode, name: String, desc: String): MethodNode =
        c.methods.firstOrNull { it.name == name && it.desc == desc } ?: throw AssertionError("${c.name}.$name$desc missing in 26.3 bytecode")

    private fun tagReads(m: MethodNode) = m.instructions.toArray().count {
        it is FieldInsnNode && it.opcode == Opcodes.GETFIELD && it.owner == stateOwner && it.name == "nameTagAttachment"
    }

    @Test fun hookTargetsExist() {
        val avatar = node("net/minecraft/client/renderer/entity/player/AvatarRenderer")
        val scale = method(avatar, "scale", "(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V")
        // vanilla's own 0.9375 scale: ours runs before it, as the old HEAD inject did
        assertEquals(1, scale.instructions.toArray().count { it is MethodInsnNode && it.name == "scale" && it.owner == "com/mojang/blaze3d/vertex/PoseStack" })
        method(avatar, "extractRenderState", "(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V")
        val renderer = node("net/minecraft/client/renderer/entity/EntityRenderer")
        val name = method(renderer, "submitNameDisplay",
            "(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V")
        assertEquals(2, tagReads(name), "score line and name line")
    }

    // The raise is applied at submitNameDisplay's reads only: pinned that no other 26.3 client code reads the attachment, so no
    // drawing path misses it.
    @Test fun submitNameDisplayIsTheOnlyReader() {
        val loc = EntityRenderer::class.java.protectionDomain.codeSource.location
        val readers = ArrayList<String>()
        java.util.zip.ZipFile(java.io.File(loc.toURI())).use { zip ->
            for (e in zip.entries()) {
                if (!e.name.startsWith("net/minecraft/") || !e.name.endsWith(".class")) continue
                val c = ClassNode()
                ClassReader(zip.getInputStream(e).readBytes()).accept(c, ClassReader.SKIP_FRAMES or ClassReader.SKIP_DEBUG)
                for (m in c.methods) if (tagReads(m) > 0) readers += c.name + "." + m.name
            }
        }
        assertEquals(listOf("net/minecraft/client/renderer/entity/EntityRenderer.submitNameDisplay"), readers.distinct())
    }

    private class FakeState(private val sy: Float) : PlayerSizeState {
        var tag: Vec3? = null
        var sx = 0.0; var syCached = Float.NaN; var srcY = 0.0; var sz = 0.0
        override fun `ec$setSize`(x: Float, y: Float, z: Float) = throw UnsupportedOperationException()
        override fun `ec$sized`() = true
        override fun `ec$sizeX`() = 1f
        override fun `ec$sizeY`() = sy
        override fun `ec$sizeZ`() = 1f
        override fun `ec$tag`() = tag
        override fun `ec$tagMatches`(source: Vec3, sizeY: Float) = tag != null && source.x == sx && source.y == srcY && source.z == sz && sizeY == syCached
        override fun `ec$setTag`(source: Vec3, sizeY: Float, tag: Vec3) { sx = source.x; srcY = source.y; sz = source.z; syCached = sizeY; this.tag = tag }
    }

    @Test fun tagNeverCompoundsAndIsReused() {
        val s = FakeState(2f)
        // vanilla re-reads the attachment every frame (a new Vec3 each time, same value)
        val first = PlayerSizeRules.tag(s, Vec3(0.0, 2.3, 0.0))
        assertEquals((2.3 + PlayerSizeRules.TAG_LIFT) * 2, first.y, 1e-12)
        repeat(1000) {
            assertSame(first, PlayerSizeRules.tag(s, Vec3(0.0, 2.3, 0.0)), "frame $it: cached, not rebuilt and not raised again")
        }
        // -0.0 from vanilla's yRot of (0, h, 0) is the same position
        assertSame(first, PlayerSizeRules.tag(s, Vec3(-0.0, 2.3, -0.0)))
        val crouched = PlayerSizeRules.tag(s, Vec3(0.0, 2.0, 0.0))
        assertEquals((2.0 + PlayerSizeRules.TAG_LIFT) * 2, crouched.y, 1e-12)
        // a negative height flips the model; the tag uses its magnitude
        assertEquals((2.3 + PlayerSizeRules.TAG_LIFT) * 0.5, PlayerSizeRules.tag(FakeState(-0.5f), Vec3(0.0, 2.3, 0.0)).y, 1e-12)
    }

    @Test fun keyMovesWithEitherInput() {
        val k = PlayerSizeRules.key(7, 3)
        assertNotEquals(k, PlayerSizeRules.key(8, 3))
        assertNotEquals(k, PlayerSizeRules.key(7, 4))
        assertNotEquals(PlayerSizeRules.key(0, -1), PlayerSizeRules.key(-1, 0), "the cosmetics half can't spill into the settings half")
    }
}
