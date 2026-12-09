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
    // false from obtain until the feature renderer has built it (diagnostic: undrawn submits are counted at the next beginFrame)
    internal var consumed = true
    // NoDepthSubmits.frames at obtain: a build in any other frame means it was recycled while still queued (tripwire)
    internal var frame = -1L

    internal fun set(src: PoseStack.Pose, type: RenderType?, single: SubmitNodeCollector.CustomGeometryRenderer?, multi: MultiTypeRenderer?): NoDepthSubmit {
        pose.set(src)
        renderType = type
        renderer = single
        multiRenderer = multi
        consumed = false
        frame = NoDepthSubmits.frames
        return this
    }

    override fun distanceToCameraSq(): Float = Float.MAX_VALUE
    override fun featureType(): FeatureRendererType<NoDepthSubmit> = NoDepthFeatureRenderer.TYPE
}

/**
 * Reusable see-through submits (zero allocation per submit once warm), frame-stamped. Every entry is recycled at the start of each
 * frame's collection (COLLECT_SUBMITS, WorldOverlays.beginFrame): vanilla's prepareFrame drains the whole SubmitNodeStorage (every
 * submit is built in buildGroup or dropped with the storage), so no submit of the previous frame can still be queued. Was: entries
 * not built yet were skipped forever, so every dropped submit (frame collected but never prepared) leaked a pool slot and the pool
 * grew without bound. Invariant (tripwire): pool size == the most submits any single frame obtained. A build of a submit stamped
 * with another frame (= recycled while still queued, i.e. the drain assumption broke) is a tripwire too. A/B: [pooled] off = a
 * fresh submit (with its own pose copy) per call, the old behaviour. Counters on the Overlay Engine HUD and in worldOverlays.
 */
object NoDepthSubmits {
    @JvmField @Volatile var pooled = true
    @JvmField var frames = 0L
    @JvmField var obtained = 0L
    @JvmField var created = 0L
    // submits obtained in a frame but never built (the storage was dropped without prepareFrame); recycled, not leaked. Kept under
    // its old name for the HUD/prof schema.
    @JvmField var unconsumedSkips = 0L
    @JvmField var drawn = 0L
    @JvmField var growths = 0L
    @JvmField var tripStaleBuild = 0L
    @JvmField var tripPoolExceedsPeak = 0L
    @JvmField var peakFrameUse = 0

    private val pool = ArrayList<NoDepthSubmit>()
    private var cursor = 0
    private var lastLoggedTrip = 0L
    private val log = org.slf4j.LoggerFactory.getLogger("engineerclient")

    val poolSize: Int get() = pool.size

    fun beginFrame() {
        var undrawn = 0
        for (i in 0 until cursor) if (!pool[i].consumed) undrawn++
        if (undrawn > 0) {
            unconsumedSkips += undrawn
            if (frames - lastLoggedTrip >= 600) {
                lastLoggedTrip = frames
                log.info("[NoDepth][Undrawn] frame={} undrawn={} total={} (recycled, not leaked)", frames, undrawn, unconsumedSkips)
            }
        }
        if (cursor > peakFrameUse) peakFrameUse = cursor
        if (pool.size > peakFrameUse) {
            tripPoolExceedsPeak++
            log.warn("[NoDepth][Trip] poolExceedsPeak pool={} peakFrameUse={} frame={}", pool.size, peakFrameUse, frames)
        }
        frames++
        cursor = 0
    }

    /** Builder side (NoDepthFeatureRenderer.buildGroup). */
    internal fun built(s: NoDepthSubmit) {
        s.consumed = true
        drawn++
        if (pooled && s.frame != frames) {
            tripStaleBuild++
            if (tripStaleBuild <= 20 || tripStaleBuild % 1000 == 0L) {
                log.warn("[NoDepth][Trip] staleBuild stamped={} now={} count={}", s.frame, frames, tripStaleBuild)
            }
        }
    }

    fun obtain(src: PoseStack.Pose, type: RenderType, renderer: SubmitNodeCollector.CustomGeometryRenderer): NoDepthSubmit = next().set(src, type, renderer, null)

    fun obtain(src: PoseStack.Pose, renderer: MultiTypeRenderer): NoDepthSubmit = next().set(src, null, null, renderer)

    private fun next(): NoDepthSubmit {
        obtained++
        if (!pooled) {
            created++
            return NoDepthSubmit()
        }
        if (cursor < pool.size) return pool[cursor++]
        created++
        growths++
        val s = NoDepthSubmit()
        pool.add(s)
        cursor = pool.size
        if (pool.size > peakFrameUse && (pool.size and (pool.size - 1)) == 0) {
            log.info("[NoDepth][Grow] pool={} frame={} growths={}", pool.size, frames, growths)
        }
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
            NoDepthSubmits.built(submit)
        }
    }

    companion object {
        val TYPE: FeatureRendererType<NoDepthSubmit> = FeatureRendererType.create("core_no_depth")
    }
}
