package com.adm.features.impl.render

import io.github.aeterna.Tunables
import java.util.function.LongSupplier

// Camera zoom's eased FOV factor (Tunables.zoomEaseTimeConstS, default 60 ms time constant, once per frame from Camera.calculateFov). Once the shown factor
// has converged on its target, frames return at once: no clock read, no exp (Hook Engine > Zoom Idle Skip; off = old,
// clock + exp every frame). While easing the formula is unchanged; the first frame after a converged stretch uses
// dt = 0 (no previous frame time was read), so an ease starts one frame later than before, then matches frame for frame.
class ZoomEase(private val clock: LongSupplier) {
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
        val now = clock.asLong
        val dt = if (lastFrame == IDLE) 0.0 else (now - lastFrame) / 1e9
        lastFrame = now
        // snap gap / time constant / converge eps: guessed feel values (Tunables, Render Engine > Tuning, Hook Engine HUD)
        shown = if (!smooth || dt > Tunables.zoomSnapGapS) target else target + (shown - target) * kotlin.math.exp(-dt / Tunables.zoomEaseTimeConstS)
        if (kotlin.math.abs(shown - target) < Tunables.zoomConvergeEps) shown = target
        return (fov / shown).toFloat()
    }
}
