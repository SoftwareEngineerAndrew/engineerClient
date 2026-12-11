package io.github.aeterna

import com.engineerclient.misc.HookWaveTest.Companion.calls
import com.engineerclient.misc.HookWaveTest.Companion.method
import com.engineerclient.misc.HookWaveTest.Companion.node
import net.minecraft.client.renderer.entity.state.ZombieRenderState
import net.minecraft.util.Mth
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EntityStateWaveTest {
    private val ent = "Lnet/minecraft/world/entity/Entity;"

    // ---------------------------------------------------------------- Mob Smoothness

    @Test fun defaultIsVanilla() {
        assertEquals(MobInterpolation.MODE_VANILLA, MobInterpolation.mode)
        for ((id, h) in MobPacketIntervals.POS + MobPacketIntervals.HEAD) {
            for (v in 1..10) assertEquals(v, MobInterpolation.stepsFor(MobInterpolation.MODE_VANILLA, h, v), id)
        }
    }

    @Test fun stepsRule() {
        val r = { h: IntArray?, v: Int -> MobInterpolation.stepsFromHistogram(h, v, 0.10, 200) }
        assertEquals(3, r(null, 3))
        assertEquals(3, r(intArrayOf(0, 150, 0), 3), "too few samples")
        assertEquals(2, r(intArrayOf(50, 1000, 20), 3))
        assertEquals(3, r(intArrayOf(50, 1000, 200), 3), "a common 3-tick gap keeps vanilla")
        assertEquals(1, r(intArrayOf(1000, 10, 10), 3))
        assertEquals(2, r(intArrayOf(10, 10, 1000), 2), "never longer than vanilla")
        assertEquals(1, r(intArrayOf(1000), 1))
    }

    // the measured table: which types Server Rate changes (the setting description names them)
    @Test fun serverRateOnMeasuredTypes() {
        val pos = { id: String, v: Int -> MobInterpolation.stepsFor(MobInterpolation.MODE_SERVER_RATE, MobPacketIntervals.POS["minecraft:$id"], v) }
        val head = { id: String -> MobInterpolation.stepsFor(MobInterpolation.MODE_SERVER_RATE, MobPacketIntervals.HEAD["minecraft:$id"], 3) }
        for (id in listOf("skeleton", "wither_skeleton", "spider", "enderman")) assertEquals(2, pos(id, 3), id)
        for (id in listOf("zombie", "wither", "bat", "giant", "armor_stand")) assertEquals(3, pos(id, 3), id)
        assertEquals(2, pos("player", 2))
        for (id in listOf("skeleton", "wither_skeleton", "spider", "enderman", "player", "zombie")) assertEquals(2, head(id), id)
        assertEquals(3, head("wither"))
        assertEquals(3, pos("cow", 3), "no data = vanilla")
    }

    @Test fun mobSmoothnessTargets() {
        val aih = node("net/minecraft/world/entity/AbstractInterpolationHandler")
        method(aih, "<init>", "(${ent}I)V")
        val steps = aih.fields.single { it.name == "interpolationSteps" && it.desc == "I" }
        assertEquals(0, steps.access and Opcodes.ACC_FINAL)
        assertTrue(aih.fields.any { it.name == "entity" && it.desc == ent })
        // living entities: Stepped, built with updateInterval, reads the field on every packet and tick
        val sih = node("net/minecraft/world/entity/SteppedInterpolationHandler")
        assertEquals("net/minecraft/world/entity/AbstractInterpolationHandler", sih.superName)
        assertEquals(1, calls(method(sih, "<init>", "(${ent})V"), "net/minecraft/world/entity/EntityType", "updateInterval", "()I"))
        val reads = sih.methods.sumOf { m -> m.instructions.count { it is FieldInsnNode && it.opcode == Opcodes.GETFIELD && it.name == "interpolationSteps" } }
        assertTrue(reads >= 3, "reads=$reads")
        assertTrue(node("net/minecraft/world/entity/LinearInterpolationHandler").superName == "net/minecraft/world/entity/AbstractInterpolationHandler")
        // head lerp: one lerpHeadTo(yaw, 3) in handleRotateMob
        val rot = method(node("net/minecraft/client/multiplayer/ClientPacketListener"), "handleRotateMob", "(Lnet/minecraft/network/protocol/game/ClientboundRotateHeadPacket;)V")
        val call = rot.instructions.single { it is MethodInsnNode && it.owner == "net/minecraft/world/entity/Entity" && it.name == "lerpHeadTo" && it.desc == "(FI)V" }
        assertEquals(Opcodes.ICONST_3, (call.previous as InsnNode).opcode)
        // AbstractInterpolationHandler hooks for Render Time mode
        method(aih, "interpolateTo", "(Lnet/minecraft/world/entity/PositionPath;FFZ)Z")
        method(aih, "interpolate", "()V")
        assertTrue(javaClass.classLoader.getResource("io/github/aeterna/mixin/LinearInterpolationHandlerMixin.class") == null)
    }

    @Test fun renderTimePriorsCadenceAndArrivalMetrics() {
        assertEquals(2, MobInterpolation.MODE_RENDER_TIME)
        assertEquals(2, MobInterpolation.priorPosTicks("minecraft:player", 2))
        assertEquals(3, MobInterpolation.priorPosTicks("minecraft:armor_stand", 3))
        assertEquals(2, MobInterpolation.priorPosTicks("minecraft:skeleton", 3))
        assertEquals(3, MobInterpolation.priorPosTicks("minecraft:zombie", 3))
        assertEquals(3, MobInterpolation.priorPosTicks("minecraft:cow", 3), "unknown falls back to vanilla steps")
        assertEquals(2, MobInterpolation.renderTimePriorTicksHead("minecraft:player", 3))
        assertEquals(2, MobInterpolation.renderTimePriorTicksHead("minecraft:skeleton", 3))

        // Uses Agent T prior for first packet, then adapts once 2 consecutive gaps match
        assertEquals(2, MobInterpolation.resolveCadenceTicks(0, 0, 0, 2, 3))
        assertEquals(2, MobInterpolation.resolveCadenceTicks(1, 1, 0, 2, 3))
        assertEquals(1, MobInterpolation.resolveCadenceTicks(2, 1, 1, 2, 3))
        assertEquals(3, MobInterpolation.resolveCadenceTicks(3, 1, 3, 2, 3), "never drops below recent gap")

        assertEquals(0.0, MobInterpolation.progress(100L, 100L, 50_000_000L), 1e-9)
        assertEquals(0.5, MobInterpolation.progress(125_000_000L, 100_000_000L, 50_000_000L), 1e-9)
        assertEquals(1.0, MobInterpolation.progress(200_000_000L, 100_000_000L, 50_000_000L), 1e-9)
        assertEquals(15.0, MobInterpolation.lerpCoord(10.0, 20.0, 0.5), 1e-9)
        assertEquals(0.0F, Mth.wrapDegrees(MobInterpolation.rotLerpDeg(350.0F, 10.0F, 0.5)), 1e-4F)
        assertTrue(MobInterpolation.withinEpsilon(1.0, 2.0, 3.0, 1.03, 2.02, 3.0, 0.05 * 0.05))
        assertFalse(MobInterpolation.withinEpsilon(1.0, 2.0, 3.0, 1.10, 2.0, 3.0, 0.05 * 0.05))

        MobInterpolation.arrivalSamples = 0L
        MobInterpolation.arrivalTotalNs = 0L
        MobInterpolation.arrivalMaxNs = 0L
        MobInterpolation.recordTargetArrival(12_000_000L)
        assertEquals(1L, MobInterpolation.arrivalSamples)
        assertEquals(12_000_000L, MobInterpolation.arrivalMaxNs)
        assertTrue(MobInterpolation.statusLine().startsWith("Mob Smoothness "))
        assertTrue(MobInterpolation.json().contains("\"arrivalSamples\": 1") || MobInterpolation.json().contains("\"samples\": 1"))
    }

    @Test fun renderTimeCancelsVanillaStepsAndNeverCorruptsInterpolationData() {
        val mixin = node("io/github/aeterna/mixin/AbstractInterpolationHandlerMixin")
        val tick = method(mixin, "aeterna\$rtTickInterpolate", "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V")
        // D56: the per-frame path only samples the glide. Writing the entity every frame (the old rtSyncForFrame) made x - xo
        // ~0 at the tick (no walk animation) and x == xOld on every frame (moving mobs looked at rest to every rest check).
        val peek = method(mixin, "aeterna\$rtPeek", "(J)Z")
        assertEquals(0, peek.instructions.toArray().count { it is org.objectweb.asm.tree.FieldInsnNode && it.opcode == org.objectweb.asm.Opcodes.PUTFIELD &&
            it.owner.startsWith("net/minecraft/") }, "no entity field written per frame")
        assertEquals(0, calls(peek, "net/minecraft/world/entity/Entity", "setPos", "(DDD)V") + calls(peek, "net/minecraft/world/entity/InterpolationHandler", "cancel", "()V"))
        // Writing mid-glide coordinates to interpolationData() without cancelling leaves SteppedInterpolationHandler.remainingSteps
        // queued so vanilla interpolate() pulls mobs backwards once u >= 1.0 clears rtActive.
        for (m in listOf(tick)) {
            assertEquals(0, calls(m, "net/minecraft/core/PositionAndRotation\$Mutable", "set", "(Lnet/minecraft/world/phys/Vec3;FF)V"), m.name)
            // through the interface that declares them: a @Shadow of an inherited member fails to apply (adf877aa login crash)
            assertTrue(calls(m, "net/minecraft/world/entity/InterpolationHandler", "hasActiveInterpolation", "()Z") > 0, m.name)
            assertTrue(calls(m, "net/minecraft/world/entity/InterpolationHandler", "cancel", "()V") >= 3, m.name)
            assertEquals(0, calls(m, mixin.name, "hasActiveInterpolation", "()Z") + calls(m, mixin.name, "cancel", "()V"), m.name)
            assertTrue(calls(m, mixin.name, "setLastPositionAndRotation", "()V") > 0, m.name)
        }
    }

    // ---------------------------------------------------------------- replay gate

    @Test fun replayGateKeysEveryField() {
        val s = ZombieRenderState()
        val n = StateKey.slots(s.javaClass)
        assertTrue(n > 10)
        val key = LongArray(n)
        val names = StateKey.fieldNames(s.javaClass).toList()
        assertTrue("ageInTicks" in names && "lightCoords" in names && "nameTag" in names)
        assertFalse("distanceToCameraSq" in names)
        assertEquals(0, StateKey.compareAndStore(s, key, false, 0L), "first frame stores, never equal")
        assertEquals(-1, StateKey.compareAndStore(s, key, true, 0L))
        s.distanceToCameraSq = 99.0
        assertEquals(-1, StateKey.compareAndStore(s, key, true, 0L), "distance is not drawn")
        s.lightCoords = 0x500050
        assertEquals(names.indexOf("lightCoords"), StateKey.compareAndStore(s, key, true, 0L))
        assertEquals(-1, StateKey.compareAndStore(s, key, true, 0L))
        assertEquals(n - 1, StateKey.compareAndStore(s, key, true, 1L), "name tag visibility bits")
        // still humanoids animate from ageInTicks (C1): a moving age is never equal, and the walk after it restarts invalid
        s.ageInTicks = 5.5F
        assertEquals(StateKey.AGE_CHANGED, StateKey.compareAndStore(s, key, true, 1L))
        s.lightCoords = 0
        assertEquals(0, StateKey.compareAndStore(s, key, false, 1L))
        assertEquals(-1, StateKey.compareAndStore(s, key, true, 1L))
        s.isAggressive = true
        assertEquals(names.indexOf("isAggressive"), StateKey.compareAndStore(s, key, true, 1L))
    }

    // distanceToCameraSq is the only field the key leaves out: no vanilla client code outside extract reads it
    @Test fun distanceIsReadOnlyByExtract() {
        val jar = JarFile(java.io.File(net.minecraft.client.renderer.entity.EntityRenderer::class.java.protectionDomain.codeSource.location.toURI()))
        val readers = mutableSetOf<String>()
        jar.use {
            for (e in it.entries()) {
                if (!e.name.startsWith("net/minecraft/client/") || !e.name.endsWith(".class")) continue
                val bytes = it.getInputStream(e).readBytes()
                if (String(bytes, Charsets.ISO_8859_1).indexOf("distanceToCameraSq") < 0) continue
                val c = ClassNode().also { n -> ClassReader(bytes).accept(n, ClassReader.SKIP_FRAMES) }
                for (m in c.methods) {
                    if (m.instructions.any { i -> i is FieldInsnNode && i.opcode == Opcodes.GETFIELD && i.name == "distanceToCameraSq" }) readers += c.name + "." + m.name
                }
            }
        }
        assertTrue(readers.isNotEmpty())
        assertTrue(readers.all { it.substringAfterLast('.').startsWith("extract") }, readers.toString())
    }

    @Test fun staticPathIsGone() {
        val rsc = node("io/github/aeterna/RenderStateCache")
        for (gone in listOf("isStaticPoseEntity", "fillAnimation", "matchesAnimation", "isSettled", "isSteady")) {
            assertFalse(rsc.methods.any { it.name == gone }, gone)
        }
        assertFalse(node("io/github/aeterna/StateVerifier").fields.any { it.name == "SLOW_FIELDS" })
    }

    // ---------------------------------------------------------------- player heads (C4)

    @Test fun playerHeadsWaitForTheSkin() {
        val sp = "net.minecraft.client.renderer.special."
        assertEquals(ItemAppearanceCache.KIND_PROFILE, ItemAppearanceCache.specialKind(Class.forName(sp + "PlayerHeadSpecialRenderer")))
        assertEquals(ItemAppearanceCache.KIND_DYNAMIC, ItemAppearanceCache.specialKind(Object::class.java), "unknown renderers resolve live")
        val stackOnly = listOf("Banner", "Bell", "Book", "Chest", "Conduit", "CopperGolemStatue", "DecoratedPot", "EndCube", "Shield", "ShulkerBox", "Skull", "Trident")
        val allowed = setOf("net/minecraft/world/item/ItemStack.get", "net/minecraft/world/item/ItemStack.immutableComponents")
        for (n in stackOnly) {
            assertEquals(ItemAppearanceCache.KIND_STACK_ONLY, ItemAppearanceCache.specialKind(Class.forName(sp + n + "SpecialRenderer")), n)
            val c = node("net/minecraft/client/renderer/special/${n}SpecialRenderer")
            for (m in c.methods.filter { it.name == "extractArgument" && it.desc.startsWith("(Lnet/minecraft/world/item/ItemStack;)") }) {
                for (i in m.instructions) {
                    if (i is MethodInsnNode && !(i.owner == c.name && i.name == "extractArgument")) assertTrue(i.owner + "." + i.name in allowed, "$n reads ${i.owner}.${i.name}")
                    if (i is FieldInsnNode) assertEquals(Opcodes.GETSTATIC, i.opcode, "$n reads ${i.name}")
                }
            }
        }
        val head = method(node("net/minecraft/client/renderer/special/PlayerHeadSpecialRenderer"), "extractArgument",
            "(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/client/renderer/PlayerSkinRenderCache\$RenderInfo;")
        assertEquals(1, calls(head, "net/minecraft/client/renderer/PlayerSkinRenderCache", "getOrDefault",
            "(Lnet/minecraft/world/item/component/ResolvableProfile;)Lnet/minecraft/client/renderer/PlayerSkinRenderCache\$RenderInfo;"))
    }

    // ---------------------------------------------------------------- engine-off cost

    @Test fun offPathsDoNoWork() {
        val mark = method(node("io/github/aeterna/FreshStateMark"), "mark", "(${ent}Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)V")
        val first = mark.instructions.first { it is FieldInsnNode } as FieldInsnNode
        assertEquals("enabled", first.name)
        // refresh timing (nanoTime / ThreadMXBean) only when someone reads it
        val refresh = node("io/github/aeterna/RenderStateCache").methods.single { it.name == "refreshLive" }
        val timedRead = refresh.instructions.indexOfFirst { it is FieldInsnNode && it.name == "timed" }
        val nano = refresh.instructions.indexOfFirst { it is MethodInsnNode && it.name == "nanoTime" }
        assertTrue(timedRead in 0 until nano)
    }

    @Test fun monitorHzRemnantGone() {
        val src = java.io.File("src/ConfigMigration.kt").takeIf { it.exists() }?.readText() ?: return
        assertFalse(src.contains("\"Monitor-Hz Mobs\""))
    }
}
