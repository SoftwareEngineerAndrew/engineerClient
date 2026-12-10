package io.github.aeterna

import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.vertex.VertexFormat
import io.github.aeterna.gpu.RetainedModelEngine
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter
import net.caffeinemc.mods.sodium.client.render.immediate.model.EntityRenderer
import net.caffeinemc.mods.sodium.client.render.immediate.model.ModelCuboid
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.core.Direction
import org.joml.Matrix3f
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil
import java.util.EnumSet
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

// Instanced entity parts are lit by their bind-pose mesh normals. Sodium's cube writer (its CubeMixin replaces Cube.compile in game)
// caches face normals per normal matrix in statics that start as (identity, all zero), so a bake at identity before any other cube
// draw (the first level frame) wrote zero normals: every instanced part was ambient-lit (dark armor), and armor stands flickered
// between instanced frames and vertex-replayed frames (captured from the CPU path with real normals).
class BindPoseMeshTest {
    private val format: VertexFormat = DefaultVertexFormat.ENTITY
    private val stride = format.vertexSize
    private val normalOffset = format.getElement("Normal")!!.offset()

    private class Capture : VertexBufferWriter {
        var bytes = ByteArray(0)
        override fun `sodium$push`(stack: MemoryStack, ptr: Long, count: Int, format: VertexFormat) {
            bytes += ByteArray(count * format.vertexSize).also { MemoryUtil.memByteBuffer(ptr, it.size).get(it) }
        }
    }

    private fun resetSodiumWriter() {
        val r = EntityRenderer::class.java
        (r.getDeclaredField("prevNormalMatrix").also { it.isAccessible = true }.get(null) as Matrix3f).identity()
        (r.getDeclaredField("CUBE_FACE_NORMAL").also { it.isAccessible = true }.get(null) as IntArray).fill(0)
    }


    private fun cuboid() = ModelCuboid(0, 0, -4f, -6f, -2f, 8f, 12f, 4f, 0.5f, 0.5f, 0.5f, false, 64f, 32f, EnumSet.allOf(Direction::class.java))

    // what Sodium's CubeMixin makes Cube.compile do in game
    private class SodiumCube(private val cuboid: ModelCuboid) :
        ModelPart.Cube(0, 0, -4f, -6f, -2f, 8f, 12f, 4f, 0.5f, 0.5f, 0.5f, false, 64f, 32f, EnumSet.allOf(Direction::class.java)) {
        override fun compile(pose: PoseStack.Pose, out: VertexConsumer, light: Int, overlay: Int, color: Int) {
            val cap = Capture()
            EntityRenderer.renderCuboid(pose, cap, cuboid, light, overlay, color)
            val b = java.nio.ByteBuffer.wrap(cap.bytes).order(java.nio.ByteOrder.nativeOrder())
            val s = DefaultVertexFormat.ENTITY.vertexSize
            val n = DefaultVertexFormat.ENTITY.getElement("Normal")!!.offset()
            for (v in 0 until cap.bytes.size / s) {
                val o = v * s
                out.addVertex(b.getFloat(o), b.getFloat(o + 4), b.getFloat(o + 8), color, b.getFloat(o + 16), b.getFloat(o + 20), overlay, light,
                    b.get(o + n) / 127f, b.get(o + n + 1) / 127f, b.get(o + n + 2) / 127f)
            }
        }
    }

    private fun normals(bytes: ByteArray) = (0 until bytes.size / stride).map { v -> List(3) { bytes[v * stride + normalOffset + it].toInt() } }

    private fun vanillaIdentity(cube: ModelPart.Cube): ByteArray {
        ByteBufferBuilder(1 shl 14).use { scratch ->
            val b = BufferBuilder(scratch, PrimitiveTopology.QUADS, format)
            cube.compile(PoseStack().last(), b, 0, 0, -1)
            b.build()!!.use { md -> val vb = md.vertexBuffer(); return ByteArray(vb.remaining()).also { vb.get(vb.position(), it) } }
        }
    }

    @Test fun sodiumWriterEmitsZeroNormalsAtIdentityBeforeAnyOtherDraw() {
        resetSodiumWriter()
        val first = Capture()
        EntityRenderer.renderCuboid(PoseStack().last(), first, cuboid(), 0, 0, -1)
        assertTrue(normals(first.bytes).all { it == listOf(0, 0, 0) }, "fresh Sodium writer at identity: ${normals(first.bytes)}")
    }

    @Test fun bindPoseMeshIsVanillaCompileWhateverTheCubeWriter() {
        resetSodiumWriter()
        val plain = ModelPart.Cube(0, 0, -4f, -6f, -2f, 8f, 12f, 4f, 0.5f, 0.5f, 0.5f, false, 64f, 32f, EnumSet.allOf(Direction::class.java))
        val expect = vanillaIdentity(plain)
        ByteBufferBuilder(1 shl 14).use { scratch ->
            val baked = RetainedModelEngine.bakeLocal(listOf(SodiumCube(cuboid())), format, scratch)!!
            assertTrue(normals(baked).none { it == listOf(0, 0, 0) }, "bind-pose normals must be the faces' normals: ${normals(baked)}")
            assertContentEquals(expect, baked, "bind-pose mesh = vanilla Cube.compile at identity")
        }
    }
}
