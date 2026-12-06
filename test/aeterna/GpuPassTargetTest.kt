package io.github.aeterna

import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertTrue

// GpuPass*Mixin and GameRendererMixin marks are require = 0: a moved target would silently fold that pass into its neighbour
class GpuPassTargetTest {
    private fun node(name: String) = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()
        ClassReader(bytes).accept(it, 0)
    }

    private fun calls(c: ClassNode, method: String, owner: String, name: String) {
        val m = c.methods.filter { it.name == method }
        assertTrue(m.isNotEmpty(), "${c.name}.$method missing")
        assertTrue(m.any { mm -> mm.instructions.any { it is MethodInsnNode && it.owner == owner && it.name == name } }, "${c.name}.$method no longer calls $owner.$name")
    }

    @Test fun levelPasses() {
        val c = node("net.minecraft.client.renderer.LevelRenderer")
        val terrain = "net/minecraft/client/renderer/chunk/ChunkSectionsToRender"
        val frame = "net/minecraft/client/renderer/feature/FeatureRenderDispatcher\$PreparedFrame"
        calls(c, "executeSolid", terrain, "renderGroup")
        calls(c, "executeSolid", frame, "executeSolid")
        calls(c, "executeClassicTransparency", terrain, "renderGroup")
        calls(c, "executeClassicTransparency", frame, "executeTranslucent")
        calls(c, "executeClassicTransparency", frame, "executeTranslucentAfterTerrain")
        calls(c, "executeClassicTransparency", "net/minecraft/client/renderer/CloudRenderer", "render")
        calls(c, "executeClassicTransparency", "net/minecraft/client/renderer/WeatherEffectRenderer", "render")
        calls(c, "executeClassicTransparency", "net/minecraft/client/renderer/WorldBorderRenderer", "render")
        for (m in listOf("render", "executeOit", "executeOutline", "executeSeeThrough", "executeAlwaysOnTop")) {
            assertTrue(c.methods.any { it.name == m }, "LevelRenderer.$m missing")
        }
    }

    @Test fun gameRendererPasses() {
        val c = node("net.minecraft.client.renderer.GameRenderer")
        calls(c, "render", "net/minecraft/client/renderer/LevelRenderer", "blitEntityOutline")
        calls(c, "render", "net/minecraft/client/renderer/GameRenderer", "applyPostEffects")
        calls(c, "render", "net/minecraft/client/gui/render/GuiRenderer", "render")
        assertTrue(c.methods.any { it.name == "renderItemInHand" })
    }

    @Test fun postPassBody() {
        calls(node("net.minecraft.client.renderer.PostPass"), "lambda\$addToFrame\$1", "com/mojang/renderpearl/api/commands/CommandEncoder", "createRenderPass")
    }
}
