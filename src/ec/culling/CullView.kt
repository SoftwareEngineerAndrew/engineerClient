package com.engineerclient.culling

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.state.OptionsRenderState
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.state.level.PlayerRenderState
import net.minecraft.util.Mth
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f

// The view the player sees this frame, input of the sightline solver. Built from vanilla's extracted render state, filled by
// GameRenderer.extractCamera before LevelExtractor.extract (which runs Sodium's terrain setup, entities, particles):
//   clip = projectionMatrix (Camera.fov: option x FOV modifier incl. sprint/speed, FOV Effects, zoom mods; window aspect)
//        x bobHurt / bobView x nausea warp (GameRenderer.renderLevel) x viewRotationMatrix, applied to (point - camera).
// Not vanilla's cull frustum: bob, damage tilt and nausea show parts of the world that frustum misses.
class ViewMatrix {
    @JvmField var valid = false
    @JvmField var camX = 0.0
    @JvmField var camY = 0.0
    @JvmField var camZ = 0.0
    // rows of clip = M * (d, 1): x, y and w (z is never needed: depth sign comes from w)
    @JvmField var xx = 0.0; @JvmField var xy = 0.0; @JvmField var xz = 0.0; @JvmField var xw = 0.0
    @JvmField var yx = 0.0; @JvmField var yy = 0.0; @JvmField var yz = 0.0; @JvmField var yw = 0.0
    @JvmField var wx = 0.0; @JvmField var wy = 0.0; @JvmField var wz = 0.0; @JvmField var ww = 0.0
    // key of the last set(): the 16 floats of the matrix + camera position (exact compare = re-solve on any change)
    private val keyM = FloatArray(16)

    fun set(m: Matrix4fc, cx: Double, cy: Double, cz: Double) {
        camX = cx; camY = cy; camZ = cz
        // JOML: mCR = column C, row R
        xx = m.m00().toDouble(); xy = m.m10().toDouble(); xz = m.m20().toDouble(); xw = m.m30().toDouble()
        yx = m.m01().toDouble(); yy = m.m11().toDouble(); yz = m.m21().toDouble(); yw = m.m31().toDouble()
        wx = m.m03().toDouble(); wy = m.m13().toDouble(); wz = m.m23().toDouble(); ww = m.m33().toDouble()
        m.get(keyM)
        valid = true
    }

    fun copyFrom(o: ViewMatrix) {
        valid = o.valid; camX = o.camX; camY = o.camY; camZ = o.camZ
        xx = o.xx; xy = o.xy; xz = o.xz; xw = o.xw
        yx = o.yx; yy = o.yy; yz = o.yz; yw = o.yw
        wx = o.wx; wy = o.wy; wz = o.wz; ww = o.ww
        System.arraycopy(o.keyM, 0, keyM, 0, 16)
    }

    // Same camera position and matrix bits as `o` (the exact re-solve key).
    fun sameAs(o: ViewMatrix): Boolean {
        if (valid != o.valid || camX != o.camX || camY != o.camY || camZ != o.camZ) return false
        for (i in 0 until 16) if (java.lang.Float.floatToRawIntBits(keyM[i]) != java.lang.Float.floatToRawIntBits(o.keyM[i])) return false
        return true
    }

    fun keyHash(): Long {
        var h = java.lang.Double.doubleToLongBits(camX) * 31 + java.lang.Double.doubleToLongBits(camY)
        h = h * 31 + java.lang.Double.doubleToLongBits(camZ)
        for (f in keyM) h = h * 31 + java.lang.Float.floatToRawIntBits(f)
        return h
    }
}

object CullView {
    // This frame's view (render thread). valid=false: render state not initialised yet -> solver falls back to the old path.
    @JvmField val current = ViewMatrix()
    // What it was built from (Culling HUD, tripwire logs).
    @JvmField var fovDeg = 0f
    @JvmField var optionFov = 0
    @JvmField var aspect = 0f
    @JvmField var bobbing = false
    @JvmField var hurtTilt = false
    @JvmField var nausea = false
    @JvmField var captures = 0L
    @JvmField var captureFails = 0L

    private val proj = Matrix4f()
    private val bob = Matrix4f()
    private val clip = Matrix4f()

    // The full matrix behind `current` (CullTripwire inverts it to cast rays through the rendered view).
    @JvmStatic fun clipMatrix(): Matrix4f = clip
    private val axis = Vector3f(0f, Mth.SQRT_OF_TWO / 2f, Mth.SQRT_OF_TWO / 2f)

    private var frame = -1L

    // Render thread; once per rendered frame (the render state does not change within extract). Zero-alloc.
    @JvmStatic
    fun capture(mc: Minecraft): Boolean {
        if (frame == CullHealth.frame && current.valid) return true
        frame = CullHealth.frame
        val gs = mc.gameRenderer.gameRenderState()
        val cs = gs.levelRenderState.cameraRenderState
        if (!cs.initialized || cs.pos == null) {
            current.valid = false
            captureFails++
            return false
        }
        build(cs, gs.optionsRenderState, gs.levelRenderState.playerRenderState, clip)
        current.set(clip, cs.pos.x, cs.pos.y, cs.pos.z)
        fovDeg = mc.gameRenderer.mainCamera().getFov()
        optionFov = gs.optionsRenderState.fov
        val w = gs.windowRenderState
        aspect = if (w.height > 0) w.width.toFloat() / w.height.toFloat() else 0f
        captures++
        return true
    }

    // GameRenderer.renderLevel's projection x bob x nausea, times the view rotation, into out.
    @JvmStatic
    fun build(cs: CameraRenderState, opts: OptionsRenderState, player: PlayerRenderState, out: Matrix4f): Matrix4f {
        proj.set(cs.projectionMatrix)
        bob.identity()
        val e = cs.entityRenderState
        hurtTilt = false; bobbing = false
        bobHurt(e.isLiving, e.isDeadOrDying, e.deathTime, e.hurtTime, e.hurtDuration, e.hurtDir, opts.damageTiltStrength, bob)
        if (opts.bobView) bobView(e.isPlayer, e.backwardsInterpolatedWalkDistance, e.bob, bob)
        proj.mul(bob)
        val spin = Math.max(player.portalEffectIntensity, player.nauseaEffectIntensity) * (opts.screenEffectScale * opts.screenEffectScale)
        nausea = spin > 0f
        if (nausea) nauseaWarp(spin, player.spinningEffectAngle, proj)
        return proj.mul(cs.viewRotationMatrix, out)
    }

    // = GameRenderer.bobHurt (26.3), zero-alloc: PoseStack.rotateDegrees(Axis.XP/YP/ZP, d) == Matrix4f.rotateX/Y/Z(d rad).
    @JvmStatic
    fun bobHurt(isLiving: Boolean, dead: Boolean, deathTime: Float, hurtTimeIn: Float, hurtDuration: Int, hurtDir: Float, tilt: Double, m: Matrix4f) {
        if (!isLiving) return
        var hurt = hurtTimeIn
        if (dead) {
            val duration = Math.min(deathTime, 20.0f)
            m.rotateZ((40.0f - 8000.0f / (duration + 200.0f)) * Mth.DEG_TO_RAD)
        }
        if (hurt < 0.0f) return
        hurt /= hurtDuration.toFloat()
        hurt = Mth.sin((hurt * hurt * hurt * hurt * Math.PI.toFloat()).toDouble())
        val rr = hurtDir
        m.rotateY(-rr * Mth.DEG_TO_RAD)
        val tiltAmount = (-hurt * 14.0 * tilt).toFloat()
        m.rotateZ(tiltAmount * Mth.DEG_TO_RAD)
        m.rotateY(rr * Mth.DEG_TO_RAD)
        if (tiltAmount != 0f) hurtTilt = true
    }

    // = GameRenderer.bobView (26.3).
    @JvmStatic
    fun bobView(isPlayer: Boolean, walk: Float, bobAmount: Float, m: Matrix4f) {
        if (!isPlayer) return
        val pi = Math.PI.toFloat()
        m.translate(Mth.sin((walk * pi).toDouble()) * bobAmount * 0.5f, -Math.abs(Mth.cos((walk * pi).toDouble()) * bobAmount), 0.0f)
        m.rotateZ((Mth.sin((walk * pi).toDouble()) * bobAmount * 3.0f) * Mth.DEG_TO_RAD)
        m.rotateX((Math.abs(Mth.cos((walk * pi - 0.2f).toDouble()) * bobAmount) * 5.0f) * Mth.DEG_TO_RAD)
        if (bobAmount != 0f) bobbing = true
    }

    // = the spinning-effect block of GameRenderer.renderLevel (26.3).
    @JvmStatic
    fun nauseaWarp(spin: Float, angleDeg: Float, m: Matrix4f) {
        var skew = 5.0f / (spin * spin + 5.0f) - spin * 0.04f
        skew *= skew
        val angle = angleDeg * (Math.PI / 180.0).toFloat()
        m.rotate(angle, axis)
        m.scale(1.0f / skew, 1.0f, 1.0f)
        m.rotate(-angle, axis)
    }
}
