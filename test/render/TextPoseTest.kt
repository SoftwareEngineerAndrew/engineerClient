package com.engineerclient.render

import com.adm.utils.render.textPose
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.test.Test
import kotlin.test.assertTrue

class TextPoseTest {
    @Test
    fun glyphsSitClearlyInFrontOfTheirShadow() {
        val rotation = Quaternionf().rotateY(0.7f).rotateX(-0.3f)
        // Straight ahead of a camera at the origin, as Camera.FORWARDS is local -z.
        val ahead = rotation.transform(Vector3f(0f, 0f, -30f))
        for (scale in floatArrayOf(1f, 1.5f, 4f)) {
            val pose = textPose(Matrix4f(), Vec3(ahead.x.toDouble(), ahead.y.toDouble(), ahead.z.toDouble()), rotation, scale)
            val shadow = pose.transformPosition(Vector3f(0f, 0f, 0f))
            val glyph = pose.transformPosition(Vector3f(0f, 0f, 0.03f))
            val gap = shadow.length() - glyph.length()
            assertTrue(gap > 0.02f, "scale $scale: glyphs only $gap in front of the shadow")
        }
    }
}
