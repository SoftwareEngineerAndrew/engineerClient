package io.github.aeterna

import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.IntInsnNode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// LightProbeKey's derivation of vanilla's light inputs, step by step against the 26.3 jar, and that every cache key built on it
// reads vanilla's probe fields (xo/yo/zo), never the render position's (xOld/yOld/zOld: the verify mismatch vector).
// away-1210 563e4c45 LightProbeKeyTest (main keeps its own LightProbeKeyTest alongside).
class LightProbeKeyBytecodeAuditTest {
    private val ER = "net/minecraft/client/renderer/entity/EntityRenderer"
    private val LER = "net/minecraft/client/renderer/entity/LivingEntityRenderer"
    private val ENTITY = "net/minecraft/world/entity/Entity"
    private val STAND = "net/minecraft/world/entity/decoration/ArmorStand"

    private fun calls(owner: String, name: String, desc: String? = null): List<String> =
        LightBytecode.invokes(LightBytecode.method(LightBytecode.cls(owner), name, desc)).map { "${it.owner}.${it.name}" }

    @Test
    fun packedLightIsProbeBlockThenLevels() {
        assertEquals(
            listOf("$ENTITY.getLightProbePosition", "net/minecraft/core/BlockPos.containing", "$ER.getBlockLightLevel", "$ER.getSkyLightLevel",
                "net/minecraft/util/LightCoordsUtil.pack"),
            calls(ER, "getPackedLightCoords"),
        )
        val m = LightBytecode.method(LightBytecode.cls(ER), "getPackedLightCoords")
        assertTrue((m.access and Opcodes.ACC_FINAL) != 0, "getPackedLightCoords stays final (no renderer can change the inputs)")
        assertEquals(listOf("$ENTITY.isOnFire", "$ENTITY.level", "net/minecraft/world/level/Level.getBrightness"), calls(ER, "getBlockLightLevel"))
        assertEquals(listOf("$ENTITY.level", "net/minecraft/world/level/Level.getBrightness"), calls(ER, "getSkyLightLevel"))
    }

    @Test
    fun probeIsTheEyePositionFromXo() {
        assertEquals(listOf("$ENTITY.getEyePosition"), calls(ENTITY, "getLightProbePosition"))
        val eye = LightBytecode.method(LightBytecode.cls(ENTITY), "getEyePosition", "(F)Lnet/minecraft/world/phys/Vec3;")
        assertTrue((eye.access and Opcodes.ACC_FINAL) != 0)
        assertEquals(listOf("xo", "yo", "zo"), LightBytecode.fieldInsns(eye, Opcodes.GETFIELD).map { it.name })
        assertEquals(
            listOf("$ENTITY.getX", "net/minecraft/util/Mth.lerp", "$ENTITY.getY", "net/minecraft/util/Mth.lerp", "$ENTITY.getEyeHeight",
                "$ENTITY.getZ", "net/minecraft/util/Mth.lerp", "net/minecraft/world/phys/Vec3.<init>"),
            LightBytecode.invokes(eye).map { "${it.owner}.${it.name}" },
        )
    }

    @Test
    fun onlyEntityAndArmorStandDeclareTheProbe() {
        val declarers = LightBytecode.names.filter { "getLightProbePosition" in LightBytecode.methodNames(it) }.toSortedSet()
        assertEquals(sortedSetOf(ENTITY, STAND), declarers)
        // the marker branch: standing box from getDimensionsMarker(false) at position(), light from the level (the epoch), no partial tick
        val marker = calls(STAND, "getLightProbePosition")
        assertTrue("$STAND.isMarker" in marker && "$STAND.getDimensionsMarker" in marker && "$STAND.position" in marker, marker.toString())
        assertTrue(marker.none { it.endsWith(".getEyePosition") || it.endsWith("Mth.lerp") }, "the marker probe never reads the partial tick: $marker")
        assertEquals(listOf("$STAND.isBaby", "$STAND.getType", "net/minecraft/world/entity/EntityType.getDimensions"), calls(STAND, "getDimensionsMarker"))
    }

    @Test
    fun livingLightLevelOverridesAreTheReviewedOnes() {
        val declarers = LightBytecode.names
            .filter { LightBytecode.isSubclass(it, LER) && LightProbeKey.declaresLightLevelsIn(LightBytecode.methodNames(it).toList()) }
            .map { it.replace('/', '.') }.toSortedSet()
        assertEquals(LightProbeKey.REVIEWED_LIGHT_LEVELS.toSortedSet(), declarers)
        // each reviewed override reads only tick / synced-data inputs: a constant 15, or GlowSquid's dark ticks with super's level
        val allowed = setOf(
            "net/minecraft/world/entity/animal/squid/GlowSquid.getDarkTicksRemaining", "net/minecraft/util/Mth.clampedLerp",
            "net/minecraft/client/renderer/entity/SquidRenderer.getBlockLightLevel", "java/lang/Math.max",
        )
        for (name in declarers) {
            val c = LightBytecode.cls(name.replace('.', '/'))
            for (m in c.methods.filter { (it.name == "getBlockLightLevel" || it.name == "getSkyLightLevel") && !LightBytecode.isBridge(it) }) {
                val invoked = LightBytecode.invokes(m).map { "${it.owner}.${it.name}" }.toSet()
                assertTrue(allowed.containsAll(invoked), "${c.name}.${m.name} reads $invoked")
                assertTrue(LightBytecode.fieldInsns(m, Opcodes.GETFIELD).isEmpty() && LightBytecode.fieldInsns(m, Opcodes.GETSTATIC).isEmpty(), "${c.name}.${m.name} reads a field")
                if (invoked.isEmpty()) {
                    val real = m.instructions.toArray().filter { it.opcode >= 0 }
                    assertTrue(real.size == 2 && (real[0] as? IntInsnNode)?.operand == 15 && (real[1] as? InsnNode)?.opcode == Opcodes.IRETURN, "${c.name}.${m.name} = 15")
                }
            }
        }
    }

    @Test
    fun cacheKeysReadVanillasProbeFields() {
        // LightProbeKey.eyeBlock = getEyePosition's arithmetic on xo/yo/zo
        val key = LightBytecode.repoClass("io/github/aeterna/LightProbeKey")
        val eye = LightBytecode.method(key, "eyeBlock")
        assertEquals(listOf("xo", "yo", "zo"), LightBytecode.fieldInsns(eye, Opcodes.GETFIELD).map { it.name })
        // neither key builder reads the render position (xOld lerp / state.x) any more
        val stateX = setOf("xOld", "yOld", "zOld", "x", "y", "z")
        val due = LightBytecode.method(LightBytecode.repoClass("io/github/aeterna/RenderStateCache"), "lightDue")
        assertTrue(LightBytecode.fieldInsns(due, Opcodes.GETFIELD).none { it.name in stateX }, "lightDue reads the render position")
        val holo = LightBytecode.method(LightBytecode.repoClass("io/github/aeterna/hologram/HologramFastPath"), "lightProbeKey")
        assertTrue(LightBytecode.fieldInsns(holo, Opcodes.GETFIELD).none { it.name in stateX }, "hologram light key reads the render position")
        assertTrue(LightBytecode.invokes(holo).any { it.owner == "io/github/aeterna/LightProbeKey" && it.name == "probeKey" })
    }

    @Test
    fun lightVerifyCauses() {
        fun cause(computed: Boolean = false, poseOnly: Boolean = true, mutated: Boolean = false, probe: Boolean = true, tick: Boolean = true, data: Boolean = true, epoch: Boolean = true) =
            RenderStateCache.lightVerifyCause(computed, poseOnly, mutated, probe, tick, data, epoch)
        assertEquals(RenderStateCache.LV_COMPUTED_DIFFERS, cause(computed = true, probe = false))
        assertEquals(RenderStateCache.LV_MUTATED_BETWEEN_FRAMES, cause(mutated = true))
        assertEquals(RenderStateCache.LV_PROBE_MOVED, cause(probe = false))
        assertEquals(RenderStateCache.LV_OLD_KEYS, cause(poseOnly = false))
        assertEquals(RenderStateCache.LV_UNPUBLISHED_CHANGE, cause())
        assertEquals(RenderStateCache.LV_INPUTS_CHANGED_BUT_CACHED, cause(epoch = false))
        assertEquals(RenderStateCache.LV_NAMES.size, LiveStateStats.LIGHT_VERIFY.size)
    }
}
