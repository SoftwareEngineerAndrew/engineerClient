package com.adm.features.impl.render

import io.github.aeterna.Tunables
import java.util.function.LongSupplier

// Camera zoom's eased FOV factor, once per frame from Camera.calculateFov. Zoom Idle Skip: converged frames return at once,
// and easing frames take dt from the frame start times renderFrame already reads (FrameClock), so the first frame after a
// converged stretch still knows the previous frame's time. 0 from frameNow = the FrameClock hook is missing: own clock.
class ZoomEase(
    private val clock: LongSupplier,
    private val frameNow: LongSupplier,
    private val framePrev: LongSupplier,
) {
    companion object {
        private const val IDLE = Long.MIN_VALUE
    }

    var shown = 1.0; private set
    private var lastFrame = 0L
    @JvmField var idleSkip = true
    // frames returned converged / frames that eased (or ran the old path)
    @JvmField var idleCalls = 0L
    @JvmField var easeCalls = 0L

    fun fov(fov: Float, target: Double, smooth: Boolean): Float {
        if (idleSkip && shown == target) {
            lastFrame = IDLE
            idleCalls++
            return (fov / target).toFloat()
        }
        easeCalls++
        val dt: Double
        val frame = if (idleSkip) frameNow.asLong else 0L
        if (frame != 0L) {
            val last = if (lastFrame == IDLE) framePrev.asLong else lastFrame
            dt = (frame - last) / 1e9
            lastFrame = frame
        } else {
            val now = clock.asLong
            dt = if (lastFrame == IDLE) 0.0 else (now - lastFrame) / 1e9
            lastFrame = now
        }
        shown = if (!smooth || dt > Tunables.zoomSnapGapS) target else target + (shown - target) * kotlin.math.exp(-dt / Tunables.zoomEaseTimeConstS)
        if (kotlin.math.abs(shown - target) < Tunables.zoomConvergeEps) shown = target
        return (fov / shown).toFloat()
    }
}
