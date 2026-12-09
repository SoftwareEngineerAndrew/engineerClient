package com.adm.utils.render

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.feature.FeatureFrameContext
import net.minecraft.client.renderer.feature.FeatureRendererType
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer
import net.minecraft.client.renderer.feature.submit.TranslucentSubmit
import net.minecraft.client.renderer.rendertype.RenderType
import java.util.function.Function

fun interface MultiTypeRenderer {
    fun render(pose: PoseStack.Pose, buffers: Function<RenderType, VertexConsumer>)
}

/**
 * A depth-ignoring draw in the see-through pass. Owns its pose (a copy of the submitting pose, taken at submit time) and is reused
 * across frames through [NoDepthSubmits] instead of allocating a Pose copy + a submit per call (old path when pooling is off).
 */
class NoDepthSubmit internal constructor() : TranslucentSubmit {
    val pose = PoseStack.Pose()
    var renderType: RenderType? = null
        private set
    var renderer: SubmitNodeCollector.CustomGeometryRenderer? = null
        private set
    var multiRenderer: MultiTypeRenderer? = null
        private set
    // false from obtain until the feature renderer has drawn it: a pooled submit is never handed out again before that
    internal var consumed = true

    internal fun set(src: PoseStack.Pose, type: RenderType?, single: SubmitNodeCollector.CustomGeometryRenderer?, multi: MultiTypeRenderer?): NoDepthSubmit {
        pose.set(src)
        renderType = type
        renderer = single
        multiRenderer = multi
        consumed = false
        return this
    }

    override fun distanceToCameraSq(): Float = Float.MAX_VALUE
    override fun featureType(): FeatureRendererType<NoDepthSubmit> = NoDepthFeatureRenderer.TYPE
}

/**
 * Reusable see-through submits (zero allocation per submit once warm). The pool is walked from the start every frame
 * (COLLECT_SUBMITS, WorldOverlays.beginFrame); a submit whose previous use has not been drawn yet (a late or dropped frame) is
 * skipped and counted, never overwritten, so a frame can never draw another frame's geometry. A/B: [pooled] off = a fresh submit
 * (with its own pose copy) per call, the old behaviour. Counters on the Overlay Engine HUD and in worldOverlays.
 */
object NoDepthSubmits {
    @JvmField @Volatile var pooled = true
    @JvmField var frames = 0L
    @JvmField var obtained = 0L
    @JvmField var created = 0L
    @JvmField var unconsumedSkips = 0L
    @JvmField var drawn = 0L

    private val pool = ArrayList<NoDepthSubmit>()
    private var cursor = 0

    val poolSize: Int get() = pool.size

    fun beginFrame() {
        frames++
        cursor = 0
    }

    fun obtain(src: PoseStack.Pose, type: RenderType, renderer: SubmitNodeCollector.CustomGeometryRenderer): NoDepthSubmit = next().set(src, type, renderer, null)

    fun obtain(src: PoseStack.Pose, renderer: MultiTypeRenderer): NoDepthSubmit = next().set(src, null, null, renderer)

    private fun next(): NoDepthSubmit {
        obtained++
        if (!pooled) {
            created++
            return NoDepthSubmit()
        }
        while (cursor < pool.size) {
            val s = pool[cursor++]
            if (s.consumed) return s
            unconsumedSkips++
        }
        created++
        val s = NoDepthSubmit()
        pool.add(s)
        cursor = pool.size
        return s
    }
}

class NoDepthFeatureRenderer : RenderTypeFeatureRenderer<NoDepthSubmit>() {
    private val buffers = Function<RenderType, VertexConsumer> { getVertexBuilder(it) }

    override fun buildGroup(context: FeatureFrameContext, submits: List<NoDepthSubmit>) {
        for (i in submits.indices) {
            val submit = submits[i]
            val multi = submit.multiRenderer
            if (multi != null) multi.render(submit.pose, buffers)
            else submit.renderer!!.render(submit.pose, getVertexBuilder(submit.renderType!!))
            submit.consumed = true
            NoDepthSubmits.drawn++
        }
    }

    companion object {
        val TYPE: FeatureRendererType<NoDepthSubmit> = FeatureRendererType.create("core_no_depth")
    }
}
