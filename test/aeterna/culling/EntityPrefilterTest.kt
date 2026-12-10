package io.github.aeterna.culling

import net.minecraft.client.renderer.entity.DisplayRenderer
import net.minecraft.client.renderer.entity.EnderDragonRenderer
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.FishingHookRenderer
import net.minecraft.client.renderer.entity.LightningBoltRenderer
import net.minecraft.client.renderer.entity.ZombieRenderer
import net.minecraft.world.entity.Entity
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The off-view prefilter's superset box contains the exact frustum box for every pad kind, so a frustum miss on it is an
// exact miss; kinds whose growth depends on entity state never take it.
class EntityPrefilterTest {
    private val padded = intArrayOf(
        EntityCullPredicate.BOX_BASE, EntityCullPredicate.BOX_LIVING, EntityCullPredicate.BOX_ILLUSIONER,
        EntityCullPredicate.BOX_SNIFFER, EntityCullPredicate.BOX_TRIDENT,
    )

    private class Case(val bb: DoubleArray, val old: DoubleArray, val cur: DoubleArray, val pt: Float, val head: Boolean)

    private fun cases(seed: Int, n: Int): Sequence<Case> {
        val r = Random(seed)
        return generateSequence {
            val scale = if (r.nextBoolean()) 64.0 else 3.0e7
            val cur = DoubleArray(3) { (r.nextDouble() * 2 - 1) * scale }
            val move = when (r.nextInt(4)) { 0 -> 0.0; 1 -> 0.001; 2 -> 1.0; else -> 40.0 }
            val old = DoubleArray(3) { if (move == 0.0) cur[it] else cur[it] + (r.nextDouble() * 2 - 1) * move }
            val w = r.nextDouble() * 3
            val h = r.nextDouble() * 4
            val bb = doubleArrayOf(cur[0] - w / 2, cur[1], cur[2] - w / 2, cur[0] + w / 2, cur[1] + h, cur[2] + w / 2)
            val pt = when (r.nextInt(5)) { 0 -> 0f; 1 -> 1f; else -> r.nextFloat() }
            Case(bb, old, cur, pt, r.nextBoolean())
        }.take(n)
    }

    private fun exact(kind: Int, c: Case) = EntityCullPredicate.exactBoxes(kind, c.head, 1.8f, 0.0, c.bb[0], c.bb[1], c.bb[2], c.bb[3], c.bb[4], c.bb[5],
        c.old[0], c.old[1], c.old[2], c.cur[0], c.cur[1], c.cur[2], c.pt)

    private fun superset(kind: Int, c: Case) = EntityCullPredicate.supersetBox(kind, c.bb[0], c.bb[1], c.bb[2], c.bb[3], c.bb[4], c.bb[5],
        c.old[0] - c.cur[0], c.old[1] - c.cur[1], c.old[2] - c.cur[2])

    @Test
    fun supersetContainsTheExactFrustumBoxForEveryPadKind() {
        for (kind in padded) {
            for (c in cases(kind, 20000)) {
                exact(kind, c)
                assertTrue(superset(kind, c))
                val ok = EntityCullPredicate.sMinX <= EntityCullPredicate.fMinX && EntityCullPredicate.sMinY <= EntityCullPredicate.fMinY &&
                    EntityCullPredicate.sMinZ <= EntityCullPredicate.fMinZ && EntityCullPredicate.sMaxX >= EntityCullPredicate.fMaxX &&
                    EntityCullPredicate.sMaxY >= EntityCullPredicate.fMaxY && EntityCullPredicate.sMaxZ >= EntityCullPredicate.fMaxZ
                assertTrue(ok, "kind=$kind bb=${c.bb.toList()} old=${c.old.toList()} pt=${c.pt}")
            }
        }
    }

    // FrustumMixin.aeterna$testAab: double - camera, cast to float, JOML testAab
    private fun test(f: FrustumIntersection, cam: DoubleArray, a: Double, b: Double, c: Double, d: Double, e: Double, g: Double) =
        f.testAab((a - cam[0]).toFloat(), (b - cam[1]).toFloat(), (c - cam[2]).toFloat(), (d - cam[0]).toFloat(), (e - cam[1]).toFloat(), (g - cam[2]).toFloat())

    @Test
    fun supersetMissIsAnExactMiss() {
        val r = Random(7)
        var misses = 0
        for (kind in padded) {
            for (c in cases(100 + kind, 20000)) {
                val cam = DoubleArray(3) { c.cur[it] + (r.nextDouble() * 2 - 1) * 48 }
                val m = Matrix4f().perspective(Math.toRadians(30.0 + r.nextDouble() * 80).toFloat(), 1.78f, 0.05f, 512f)
                    .rotateX(r.nextFloat() * 6.3f).rotateY(r.nextFloat() * 6.3f)
                val f = FrustumIntersection(m)
                exact(kind, c)
                assertTrue(superset(kind, c))
                val superVisible = test(f, cam, EntityCullPredicate.sMinX, EntityCullPredicate.sMinY, EntityCullPredicate.sMinZ,
                    EntityCullPredicate.sMaxX, EntityCullPredicate.sMaxY, EntityCullPredicate.sMaxZ)
                if (!superVisible) {
                    misses++
                    assertFalse(test(f, cam, EntityCullPredicate.fMinX, EntityCullPredicate.fMinY, EntityCullPredicate.fMinZ,
                        EntityCullPredicate.fMaxX, EntityCullPredicate.fMaxY, EntityCullPredicate.fMaxZ))
                }
            }
        }
        assertTrue(misses > 1000, "too few off-view cases: $misses")
    }

    @Test
    fun stateDependentKindsAndBadBoxesTakeTheExactPath() {
        for (kind in intArrayOf(EntityCullPredicate.BOX_HAPPY_GHAST, EntityCullPredicate.BOX_MINECART, EntityCullPredicate.BOX_UNKNOWN, -1, 99)) {
            assertFalse(EntityCullPredicate.supersetBox(kind, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 0.0))
        }
        assertFalse(EntityCullPredicate.supersetBox(EntityCullPredicate.BOX_BASE, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, Double.NaN, 0.0, 0.0))
        assertFalse(EntityCullPredicate.supersetBox(EntityCullPredicate.BOX_BASE, 1.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 0.0))
        assertFalse(EntityCullPredicate.supersetBox(EntityCullPredicate.BOX_BASE, Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 0.0))
        assertEquals(EntityCullPredicate.PAD_XZ.size, EntityCullPredicate.BOX_UNKNOWN + 1)
        assertEquals(EntityCullPredicate.PAD_Y.size, EntityCullPredicate.BOX_UNKNOWN + 1)
    }

    // vanilla renderers that show entities off view (affectedByCulling override) never take the prefilter
    @Test
    fun affectedByCullingOverridesDetected() {
        fun declares(c: Class<*>) = EntityCullPredicate.declaringClass(c, "affectedByCulling", Entity::class.java)
        for (c in listOf(DisplayRenderer::class.java, EnderDragonRenderer::class.java, FishingHookRenderer::class.java, LightningBoltRenderer::class.java)) {
            assertTrue(declares(c) != EntityRenderer::class.java, c.simpleName)
        }
        assertEquals(EntityRenderer::class.java, declares(ZombieRenderer::class.java))
    }
}
