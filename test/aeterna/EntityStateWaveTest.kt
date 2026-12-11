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
        // AbstractInterpolationHandler hooks for Server Rate's shadow
        method(aih, "interpolateTo", "(Lnet/minecraft/world/entity/PositionPath;FFZ)Z")
        method(aih, "interpolate", "()V")
        assertTrue(javaClass.classLoader.getResource("io/github/aeterna/mixin/LinearInterpolationHandlerMixin.class") == null)
    }

    @Test fun mobSmoothnessArrivalMetrics() {
        assertEquals(1, MobInterpolation.MODE_SERVER_RATE)
        assertTrue(MobInterpolation::class.java.declaredFields.none { it.name == "MODE_RENDER_TIME" }, "Render Time removed (owner, 2026-12-10)")
        assertTrue(MobInterpolation.withinEpsilon(1.0, 2.0, 3.0, 1.03, 2.02, 3.0, 0.05 * 0.05))
        assertFalse(MobInterpolation.withinEpsilon(1.0, 2.0, 3.0, 1.10, 2.0, 3.0, 0.05 * 0.05))
        MobInterpolation.arrivalSamples = 0L
        MobInterpolation.arrivalTotalNs = 0L
        MobInterpolation.arrivalMaxNs = 0L
        MobInterpolation.recordTargetArrival(12_000_000L)
        assertEquals(1L, MobInterpolation.arrivalSamples)
        assertEquals(12_000_000L, MobInterpolation.arrivalMaxNs)
        assertTrue(MobInterpolation.statusLine().startsWith("Mob Smoothness "))
        assertTrue(MobInterpolation.json().contains("\"samples\": 1"))
        assertEquals(MobInterpolation.COUNTERS.size, MobInterpolation.counters().size)
    }

    // AGENTS.md "Server Invisibility": Server Rate is drawing only. The handler mixin writes no Minecraft state except on the shadow
    // Marker, sets interpolationSteps only on a shadow handler, and never cancels or replaces vanilla's interpolate().
    @Test fun serverRateNeverTouchesTheRealEntity() {
        val mixin = node("io/github/aeterna/mixin/AbstractInterpolationHandlerMixin")
        for (m in mixin.methods) {
            for (insn in m.instructions.toArray()) {
                if (insn is org.objectweb.asm.tree.FieldInsnNode && insn.opcode == Opcodes.PUTFIELD && insn.owner.startsWith("net/minecraft/")) {
                    assertEquals("net/minecraft/world/entity/Marker", insn.owner, "${m.name} writes ${insn.owner}.${insn.name}")
                }
                if (insn is org.objectweb.asm.tree.FieldInsnNode && insn.opcode == Opcodes.PUTFIELD && insn.name == "interpolationSteps") {
                    assertEquals("aeterna\$setShadowSteps", m.name, "real handler steps stay vanilla")
                }
                if (insn is MethodInsnNode && insn.owner.startsWith("net/minecraft/world/entity/") && insn.name.startsWith("set") &&
                    insn.owner != "net/minecraft/world/entity/Marker") {
                    throw AssertionError("${m.name} calls ${insn.owner}.${insn.name}")
                }
            }
            val cancellable = m.visibleAnnotations.orEmpty().any { a -> a.desc.contains("Inject") && (a.values ?: emptyList<Any>()).windowed(2, 2).any { it[0] == "cancellable" && it[1] == true } }
            assertFalse(cancellable, "${m.name} must not cancel vanilla")
        }
        val setSteps = method(mixin, "aeterna\$setShadowSteps", "(I)V")
        assertTrue(setSteps.instructions.toArray().any { it is org.objectweb.asm.tree.FieldInsnNode && it.name == "aeterna\$isShadow" }, "guarded by isShadow")
        // the shadow is fed the same vanilla calls the real handler gets
        val src = java.io.File("src/aeterna/mixin/AbstractInterpolationHandlerMixin.java").readText()
        for (hook in listOf("method = \"interpolateTo(Lnet/minecraft/world/entity/PositionPath;FF)V\", at = @At(\"RETURN\")",
                "method = \"applyPredictedMovement\", at = @At(\"RETURN\")", "method = \"interpolate()V\", at = @At(\"RETURN\")")) {
            assertTrue(src.contains(hook), hook)
        }
    }

    @Test fun shadowResyncComparesExactTargetsNeverPositions() {
        val t1 = net.minecraft.world.phys.Vec3(44.0, 68.0, -41.0)
        val t1copy = net.minecraft.world.phys.Vec3(44.0, 68.0, -41.0)
        val t2 = net.minecraft.world.phys.Vec3(45.0, 68.0, -41.0)
        fun r(selfA: net.minecraft.world.phys.Vec3?, shA: net.minecraft.world.phys.Vec3?, selfL: net.minecraft.world.phys.Vec3?, shL: net.minecraft.world.phys.Vec3?, moved: Boolean = false) =
            MobInterpolation.shouldResyncShadow(selfA, shA, selfL, shL, moved)
        // shadow finished its shorter step count while vanilla still heads to t1: parked at the same target, keep (no NPE)
        assertFalse(r(t1, null, t1, t1copy))
        // shadow parked at a different target than vanilla's: resync
        assertTrue(r(t2, null, t2, t1))
        // both active: equal targets keep, different targets resync
        assertFalse(r(t1, t1copy, t1, t1))
        assertTrue(r(t1, t2, t1, t1))
        // vanilla idle, shadow still active: resync
        assertTrue(r(null, t1, t1, t1))
        // both idle at the same final target (their positions may differ by each one's lerp rounding): keep
        assertFalse(r(null, null, t1, t1copy))
        // both idle but the real entity was cancelled/teleported/moved without its own step: resync
        assertTrue(r(null, null, t1, t1, moved = true))
        // both idle, different last targets: resync
        assertTrue(r(null, null, t1, t2))
        // the rule has no tolerance constant (owner D104: derived, not guessed)
        val src = java.nio.file.Files.readString(java.nio.file.Path.of("src/aeterna/MobInterpolation.java"))
        val body = src.substringAfter("public static boolean shouldResyncShadow(").substringBefore("public static boolean withinEpsilon(")
        assertFalse(body.contains("e-") || body.contains("withinEpsilon"), "shadow resync rule must not use a position tolerance")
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
