package adm.kit

import adm.mixin.RenderTypeInvoker
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.pipeline.CompareOp
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.ShaderType
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderSetup
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.state.level.LevelRenderState
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory

object WorldRender {
    private class Entry(val feature: Feature, val fn: (Context) -> Unit)

    private val log = LoggerFactory.getLogger("adm-world")
    private val entries = ArrayList<Entry>()
    private val failed = HashSet<Feature>()

    private val FILLED_NO_DEPTH: RenderType by lazy {
        runCatching {
            val pipeline = cloneNoDepth("debug_quads_no_depth", RenderPipelines.DEBUG_QUADS)
            RenderTypeInvoker.`adm$create`("adm_debug_quads_no_depth", RenderSetup.builder(pipeline).createRenderSetup())
        }.getOrElse {
            log.warn("Failed to create no-depth filled pipeline, falling back to default", it)
            RenderTypes.debugQuads()
        }
    }

    private val LINES_NO_DEPTH: RenderType by lazy {
        runCatching {
            val pipeline = cloneNoDepth("lines_no_depth", RenderPipelines.LINES_TRANSLUCENT_NO_DEPTH_WRITE)
            RenderTypeInvoker.`adm$create`("adm_lines_no_depth", RenderSetup.builder(pipeline).createRenderSetup())
        }.getOrElse {
            log.warn("Failed to create no-depth lines pipeline, falling back to default", it)
            RenderTypes.lines()
        }
    }

    private fun cloneNoDepth(id: String, base: RenderPipeline): RenderPipeline {
        val b = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("adm", id))
            .withPolygonMode(base.polygonMode)
            .withCull(false)
            .withDepthStencilState(DepthStencilState(CompareOp.ALWAYS_PASS, false))
            .withPrimitiveTopology(base.primitiveTopology)
            .withPushConstantSize(base.pushConstantSize())

        base.shaders[ShaderType.VERTEX]?.let { b.withVertexShader(it) }
        base.shaders[ShaderType.FRAGMENT]?.let { b.withFragmentShader(it) }
        for (layout in base.bindGroupLayouts) b.withBindGroupLayout(layout)
        base.colorTargetStates.forEachIndexed { idx, state -> state?.let { b.withColorTargetState(idx, it) } }
        base.vertexFormatBindings.forEachIndexed { idx, vf -> vf?.let { b.withVertexBinding(idx, it) } }
        for (flag in base.shaderDefines.flags()) b.withShaderDefine(flag)
        for ((k, v) in base.shaderDefines.values()) {
            v.toIntOrNull()?.let { b.withShaderDefine(k, it) }
                ?: v.toFloatOrNull()?.let { b.withShaderDefine(k, it) }
        }
        return b.build()
    }

    fun register(feature: Feature, fn: (Context) -> Unit) {
        entries += Entry(feature, fn)
    }

    class Context(
        val pose: PoseStack,
        val state: LevelRenderState,
        val collector: SubmitNodeCollector,
    ) {
        val cam: Vec3 = state.cameraRenderState.pos

        fun outlineBox(
            minX: Double,
            minY: Double,
            minZ: Double,
            maxX: Double,
            maxY: Double,
            maxZ: Double,
            argb: Int,
            lineWidth: Float = 2f,
            depth: Boolean = true,
        ) {
            val x0 = (minX - cam.x).toFloat()
            val y0 = (minY - cam.y).toFloat()
            val z0 = (minZ - cam.z).toFloat()
            val x1 = (maxX - cam.x).toFloat()
            val y1 = (maxY - cam.y).toFloat()
            val z1 = (maxZ - cam.z).toFloat()
            val a = (argb ushr 24) and 0xFF
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val rt = if (depth) RenderTypes.lines() else LINES_NO_DEPTH
            collector.submitCustomGeometry(pose, rt) { p, vc ->
                seg(p, vc, x0, y0, z0, x1, y0, z0, r, g, b, a, lineWidth)
                seg(p, vc, x1, y0, z0, x1, y0, z1, r, g, b, a, lineWidth)
                seg(p, vc, x1, y0, z1, x0, y0, z1, r, g, b, a, lineWidth)
                seg(p, vc, x0, y0, z1, x0, y0, z0, r, g, b, a, lineWidth)
                seg(p, vc, x0, y1, z0, x1, y1, z0, r, g, b, a, lineWidth)
                seg(p, vc, x1, y1, z0, x1, y1, z1, r, g, b, a, lineWidth)
                seg(p, vc, x1, y1, z1, x0, y1, z1, r, g, b, a, lineWidth)
                seg(p, vc, x0, y1, z1, x0, y1, z0, r, g, b, a, lineWidth)
                seg(p, vc, x0, y0, z0, x0, y1, z0, r, g, b, a, lineWidth)
                seg(p, vc, x1, y0, z0, x1, y1, z0, r, g, b, a, lineWidth)
                seg(p, vc, x1, y0, z1, x1, y1, z1, r, g, b, a, lineWidth)
                seg(p, vc, x0, y0, z1, x0, y1, z1, r, g, b, a, lineWidth)
            }
        }

        fun filledBox(
            minX: Double,
            minY: Double,
            minZ: Double,
            maxX: Double,
            maxY: Double,
            maxZ: Double,
            argb: Int,
            depth: Boolean = true,
        ) {
            val x0 = (minX - cam.x).toFloat()
            val y0 = (minY - cam.y).toFloat()
            val z0 = (minZ - cam.z).toFloat()
            val x1 = (maxX - cam.x).toFloat()
            val y1 = (maxY - cam.y).toFloat()
            val z1 = (maxZ - cam.z).toFloat()
            val a = (argb ushr 24) and 0xFF
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val rt = if (depth) RenderTypes.debugQuads() else FILLED_NO_DEPTH
            collector.submitCustomGeometry(pose, rt) { p, vc ->
                // Bottom & top
                quad(p, vc, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, r, g, b, a)
                quad(p, vc, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, r, g, b, a)
                // Sides
                quad(p, vc, x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0, r, g, b, a)
                quad(p, vc, x1, y0, z1, x1, y1, z1, x0, y1, z1, x0, y0, z1, r, g, b, a)
                quad(p, vc, x0, y0, z1, x0, y1, z1, x0, y1, z0, x0, y0, z0, r, g, b, a)
                quad(p, vc, x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1, r, g, b, a)
            }
        }

        fun line(
            x1: Double,
            y1: Double,
            z1: Double,
            x2: Double,
            y2: Double,
            z2: Double,
            argb: Int,
            lineWidth: Float = 2f,
            depth: Boolean = true,
        ) {
            val a = (argb ushr 24) and 0xFF
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val ax = (x1 - cam.x).toFloat()
            val ay = (y1 - cam.y).toFloat()
            val az = (z1 - cam.z).toFloat()
            val bx = (x2 - cam.x).toFloat()
            val by = (y2 - cam.y).toFloat()
            val bz = (z2 - cam.z).toFloat()
            val rt = if (depth) RenderTypes.lines() else LINES_NO_DEPTH
            collector.submitCustomGeometry(pose, rt) { p, vc ->
                seg(p, vc, ax, ay, az, bx, by, bz, r, g, b, a, lineWidth)
            }
        }

        fun label(x: Double, y: Double, z: Double, text: String) {
            collector.submitNameTag(
                pose,
                Vec3(x - cam.x, y - cam.y, z - cam.z),
                0,
                Component.literal(text),
                true,
                0x00F000F0,
                state.cameraRenderState,
            )
        }

        private fun seg(
            p: PoseStack.Pose,
            vc: VertexConsumer,
            x0: Float,
            y0: Float,
            z0: Float,
            x1: Float,
            y1: Float,
            z1: Float,
            r: Int,
            g: Int,
            b: Int,
            a: Int,
            lineWidth: Float,
        ) {
            val dx = x1 - x0
            val dy = y1 - y0
            val dz = z1 - z0
            val len = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-5f)
            val nx = dx / len
            val ny = dy / len
            val nz = dz / len
            vc.addVertex(p, x0, y0, z0).setColor(r, g, b, a).setNormal(p, nx, ny, nz).setLineWidth(lineWidth)
            vc.addVertex(p, x1, y1, z1).setColor(r, g, b, a).setNormal(p, nx, ny, nz).setLineWidth(lineWidth)
        }

        private fun quad(
            p: PoseStack.Pose,
            vc: VertexConsumer,
            x0: Float,
            y0: Float,
            z0: Float,
            x1: Float,
            y1: Float,
            z1: Float,
            x2: Float,
            y2: Float,
            z2: Float,
            x3: Float,
            y3: Float,
            z3: Float,
            r: Int,
            g: Int,
            b: Int,
            a: Int,
        ) {
            vc.addVertex(p, x0, y0, z0).setColor(r, g, b, a)
            vc.addVertex(p, x1, y1, z1).setColor(r, g, b, a)
            vc.addVertex(p, x2, y2, z2).setColor(r, g, b, a)
            vc.addVertex(p, x3, y3, z3).setColor(r, g, b, a)
        }
    }

    @JvmStatic
    fun render(pose: PoseStack, state: LevelRenderState, collector: SubmitNodeCollector) {
        if (entries.isEmpty()) return
        var ctx: Context? = null
        for (e in entries) {
            if (!e.feature.enabled) continue
            try {
                val c = ctx ?: Context(pose, state, collector).also { ctx = it }
                e.fn(c)
            } catch (t: Throwable) {
                if (failed.add(e.feature)) log.error("world render failed for {}", e.feature.id, t)
            }
        }
    }
}
