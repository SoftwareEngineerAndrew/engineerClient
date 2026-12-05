package com.devgineerclient.practice

import com.devgineerclient.DevgineerClient.mc
import com.devgineerclient.practice.I4Geometry.Aim
import com.devgineerclient.practice.I4Geometry.Lattice
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPassDescriptor
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.Optional
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

// i4 Aim paint: NOW (#00FF00) over NEXT (cyan), opaque, in world pass w/ frame camera: HUD can be frozen by Exordium; no depth test -> over all blocks, under all screens (pause blur blurs it w/ world).
// spot (i,j) = looks whose nearest mouse count is (i,j): yaw0+(i±½)step, pitch0+(j±½)step; quads at D blocks, GPU-projected w/ real matrix (zoom, bobbing). Lattice-row run = strip,
// cut every CHORD counts so equal-pitch edges stay within 0.007 counts; rows overlap EPS (no hairlines). Mesh built 1x/pick (build), uploaded 1x (upload);
// own pass on main target colour (no depth) right after main pass, like vanilla see-through name tags: 26.3 has no immediate buffer source at end of main pass.
object I4Paint {
    private val PIPELINE: RenderPipeline = RenderPipelines.register(
        RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath("devgineerclient", "pipeline/i4_paint"))
            .withCull(false)
            .withDepthStencilState(Optional.empty())
            .build()
    )

    const val GREEN = 0xFF00FF00.toInt()
    const val CYAN = 0xFF00FFFF.toInt()
    // quad distance; any past near plane draws same
    private const val D = 2.0
    private const val CHORD = 16
    private const val EPS = 0.01

    // forces object load -> registers pipeline
    fun init() {}

    class Mesh(val xyz: FloatArray, val argb: IntArray, val vertices: Int)

    // NOW last -> drawn over NEXT where they meet
    fun build(l: Lattice, now: Aim?, next: Aim?): Mesh? {
        if (now == null && next == null) return null
        val xyz = FloatList(); val argb = IntList()
        next?.let { emit(l, it, CYAN, xyz, argb) }
        now?.let { emit(l, it, GREEN, xyz, argb) }
        return Mesh(xyz.toArray(), argb.toArray(), argb.size)
    }

    private fun emit(l: Lattice, aim: Aim, color: Int, xyz: FloatList, argb: IntList) {
        for (k in 0 until aim.rowStart.size - 1) {
            val j = aim.jMin + k
            val top = Math.toRadians(l.pitch0 + (j - 0.5 - EPS) * l.step); val bottom = Math.toRadians(l.pitch0 + (j + 0.5 + EPS) * l.step)
            val cT = cos(top); val sT = sin(top); val cB = cos(bottom); val sB = sin(bottom)
            for (r in aim.rowStart[k] until aim.rowStart[k + 1]) {
                val a = aim.runs[2 * r]; val b = aim.runs[2 * r + 1]
                var lo = a
                while (lo <= b) {
                    val hi = minOf((Math.floorDiv(lo, CHORD) + 1) * CHORD, b + 1)
                    val y0 = Math.toRadians(l.yaw0 + (lo - 0.5) * l.step); val y1 = Math.toRadians(l.yaw0 + (hi - 0.5) * l.step)
                    val s0 = sin(y0); val c0 = cos(y0); val s1 = sin(y1); val c1 = cos(y1)
                    vertex(xyz, -s0 * cT, -sT, c0 * cT); vertex(xyz, -s1 * cT, -sT, c1 * cT)
                    vertex(xyz, -s1 * cB, -sB, c1 * cB); vertex(xyz, -s0 * cB, -sB, c0 * cB)
                    repeat(4) { argb.add(color) }
                    lo = hi
                }
            }
        }
    }

    private fun vertex(xyz: FloatList, x: Double, y: Double, z: Double) { xyz.add((x * D).toFloat()); xyz.add((y * D).toFloat()); xyz.add((z * D).toFloat()) }

    private val pose = Matrix4f()
    private val turn = Quaternionf()
    private val to = Vector3f()

    // crosshair sprite middle is 2px up-left of centre at 3840x2160 GUI 4 (((guiWidth-15)/2+7.5)*scale) -> paint turned by that much so crosshair-on-green = look on spot
    @Suppress("UNUSED_PARAMETER") fun draw(ctx: LevelRenderContext, m: Mesh) {
        val cam = mc.gameRenderer.mainCamera()
        val window = mc.window
        val gs = window.guiScale
        val dx = ((window.guiScaledWidth - 15) / 2 + 7.5) * gs - window.width / 2.0
        val dy = ((window.guiScaledHeight - 15) / 2 + 7.5) * gs - window.height / 2.0
        pose.identity()
        if (dx != 0.0 || dy != 0.0) {
            val focal = window.height / 2.0 / tan(Math.toRadians(cam.fov / 2.0))
            val f = cam.forwardVector(); val left = cam.leftVector(); val up = cam.upVector()
            to.set(f).sub(left.x() * (dx / focal).toFloat(), left.y() * (dx / focal).toFloat(), left.z() * (dx / focal).toFloat())
                .sub(up.x() * (dy / focal).toFloat(), up.y() * (dy / focal).toFloat(), up.z() * (dy / focal).toFloat()).normalize()
            pose.rotation(turn.rotationTo(f, to))
        }
        if (!upload(m)) return
        val vertices = gpuVertices ?: return
        val quadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS)
        val indices = quadIndices.getBuffer(gpuIndexCount)
        // crosshair-offset turn on model-view matrix = turning each vertex
        val transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy().mul(pose))
        val color = mc.gameRenderer.mainRenderTarget().colorTextureView ?: return
        val pass = RenderSystem.getDevice().createCommandEncoder()
            .createRenderPass(RenderPassDescriptor.builder { "devgineerclient i4 paint" }.withColorAttachment(color).build())
        pass.use {
            RenderSystem.bindDefaultUniforms(it)
            it.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE))
            it.setUniform("DynamicTransforms", transforms)
            it.setVertexBuffer(0, vertices.slice())
            it.setIndexBuffer(indices, quadIndices.type())
            it.drawIndexed(gpuIndexCount, 1, 0, 0, 0)
        }
    }

    private var gpuMesh: Mesh? = null
    private var gpuVertices: GpuBuffer? = null
    private var gpuIndexCount = 0

    fun release() {
        if (gpuMesh == null) return
        gpuVertices?.close(); gpuVertices = null; gpuIndexCount = 0; gpuMesh = null
    }

    private fun upload(m: Mesh): Boolean {
        if (gpuMesh !== m) {
            gpuVertices?.close(); gpuVertices = null; gpuIndexCount = 0; gpuMesh = m
            if (m.vertices > 0) {
                val format = DefaultVertexFormat.POSITION_COLOR
                ByteBufferBuilder.exactlySized(format.vertexSize * m.vertices).use { bytes ->
                    val bb = BufferBuilder(bytes, PrimitiveTopology.QUADS, format)
                    val xyz = m.xyz; val argb = m.argb
                    for (k in 0 until m.vertices) bb.addVertex(xyz[3 * k], xyz[3 * k + 1], xyz[3 * k + 2]).setColor(argb[k])
                    bb.buildOrThrow().use { data ->
                        gpuVertices = RenderSystem.getDevice().createBuffer({ "devgineerclient i4 paint" }, GpuBuffer.USAGE_VERTEX, data.vertexBuffer())
                        gpuIndexCount = data.drawState().indexCount()
                    }
                }
            }
        }
        return gpuVertices != null && gpuIndexCount > 0
    }

    private class FloatList {
        private var a = FloatArray(1024); private var n = 0
        fun add(x: Float) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = x }
        fun toArray(): FloatArray = a.copyOf(n)
    }

    private class IntList {
        private var a = IntArray(256); var size = 0; private set
        fun add(x: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = x }
        fun toArray(): IntArray = a.copyOf(size)
    }
}
