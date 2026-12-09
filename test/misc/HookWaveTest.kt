package com.engineerclient.misc

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// Hook wave: every changed mixin target exists in the real 26.3 bytecode (a missing target crashes at launch) and hot hooks
// stay on zero-alloc injector types (no @WrapOperation/@WrapMethod Object[] boxing, no CallbackInfo per call).
class HookWaveTest {
    companion object {
        fun node(internal: String, skipCode: Boolean = false): ClassNode = ClassNode().also {
            val bytes = HookWaveTest::class.java.classLoader.getResourceAsStream("$internal.class")
            assertNotNull(bytes, "$internal not on the test classpath")
            ClassReader(bytes.readBytes()).accept(it, if (skipCode) ClassReader.SKIP_CODE else ClassReader.SKIP_FRAMES)
        }

        fun method(c: ClassNode, name: String, desc: String): MethodNode =
            c.methods.firstOrNull { it.name == name && it.desc == desc } ?: throw AssertionError("${c.name}.$name$desc missing in 26.3 bytecode")

        fun calls(m: MethodNode, owner: String, name: String, desc: String): Int =
            m.instructions.count { it is MethodInsnNode && it.owner == owner && it.name == name && it.desc == desc }

        // all injector annotation descriptors used by a mixin class (CLASS retention -> invisibleAnnotations)
        fun injectors(mixin: String): List<String> {
            val c = node(mixin)
            return c.methods.flatMap { m -> (m.invisibleAnnotations.orEmpty() + m.visibleAnnotations.orEmpty()).map(AnnotationNode::desc) }
        }

        const val WRAP_OPERATION = "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;"
        const val WRAP_METHOD = "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;"
        const val INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;"
        const val MODIFY_EXPRESSION = "Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;"
        const val MODIFY_RETURN = "Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;"

        fun mixinsJson(name: String): String =
            HookWaveTest::class.java.classLoader.getResourceAsStream(name)?.readBytes()?.decodeToString()
                ?: java.io.File("src/resources/$name").readText()
    }

    // -- item 5: particle render cull
    @Test fun particleCullTargetAndLocalExistIn26_3() {
        val m = method(node("net/minecraft/client/particle/QuadParticleGroup"), "extractRenderState",
            "(Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)Lnet/minecraft/client/renderer/state/level/ParticleGroupRenderState;")
        assertEquals(1, calls(m, "net/minecraft/client/renderer/culling/Frustum", "pointInFrustum", "(DDD)Z"))
        // @Local SingleQuadParticle: exactly one local of that type stored before the frustum call (type-inferred capture)
        val stores = m.instructions.filter { it is VarInsnNode && it.opcode == Opcodes.ASTORE }.map { (it as VarInsnNode).`var` }.toSet()
        val castToSingle = m.instructions.count { it.opcode == Opcodes.CHECKCAST && (it as org.objectweb.asm.tree.TypeInsnNode).desc == "net/minecraft/client/particle/SingleQuadParticle" }
        assertEquals(1, castToSingle)
        assertTrue(stores.isNotEmpty())
        val reads = m.instructions.filter { it is FieldInsnNode && it.owner == "net/minecraft/client/particle/SingleQuadParticle" }.map { (it as FieldInsnNode).name }
        assertEquals(listOf("x", "y", "z"), reads)
        val particle = node("net/minecraft/client/particle/Particle", skipCode = true)
        for (f in listOf("x", "y", "z")) assertTrue(particle.fields.any { it.name == f && it.desc == "D" }, "Particle.$f")
    }

    @Test fun particleCullHookIsZeroAlloc() {
        val used = injectors("com/engineerclient/mixin/QuadParticleGroupMixin")
        assertTrue(MODIFY_EXPRESSION in used, "expected @ModifyExpressionValue, got $used")
        assertTrue(WRAP_OPERATION !in used && INJECT !in used, "per-particle hook must not box: $used")
        assertTrue("\"ParticlePosAccessor\"" in mixinsJson("engineerclient.mixins.json"))
    }

    // -- item 6: entity hide hooks folded into one @ModifyReturnValue
    @Test fun shouldRenderTargetExistsIn26_3() {
        method(node("net/minecraft/client/renderer/entity/EntityRenderDispatcher"), "shouldRender",
            "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z")
        assertNotNull(HookWaveTest::class.java.classLoader.getResource("net/minecraft/world/entity/decoration/Mannequin.class"))
    }

    @Test fun entityHideIsOneZeroAllocHookAndOldMixinsAreGone() {
        val used = injectors("com/engineerclient/mixin/OwnArrowsHideMixin")
        assertEquals(listOf(MODIFY_RETURN), used.filter { it != "Lorg/spongepowered/asm/mixin/Overwrite;" })
        val json = mixinsJson("engineerclient.mixins.json")
        for (gone in listOf("EarlyPickupMixin", "HideBotsSimMixin")) {
            assertTrue("\"$gone\"" !in json, "$gone still listed in engineerclient.mixins.json")
            assertEquals(null, HookWaveTest::class.java.classLoader.getResource("com/engineerclient/mixin/$gone.class"), "$gone.class still built")
        }
        assertTrue("\"EarlyPickupTakeMixin\"" in json && "\"OwnArrowsHideMixin\"" in json)
    }


    // -- item 7: event allocation policy. Every method that builds an event object and posts it must first ask the bus
    // (PostGuard.wants / EventBus.hasListeners), else it allocates per call even with no listener.
    @Test fun everyEventPosterAsksTheBusFirst() {
        val event = Class.forName("com.adm.events.core.Event")
        val loader = HookWaveTest::class.java.classLoader
        val dirs = System.getProperty("java.class.path").split(java.io.File.pathSeparator)
            .map { java.io.File(it) }.filter { it.isDirectory && it.name == "main" && it.parentFile.parentFile.name == "classes" }
        assertTrue(dirs.isNotEmpty())
        val isEvent = HashMap<String, Boolean>()
        fun eventType(internal: String): Boolean = isEvent.getOrPut(internal) {
            runCatching { event.isAssignableFrom(Class.forName(internal.replace('/', '.'), false, loader)) }.getOrDefault(false)
        }
        val unguarded = ArrayList<String>()
        var posters = 0
        for (dir in dirs) for (f in dir.walk().filter { it.extension == "class" }) {
            val c = ClassNode().also { ClassReader(f.readBytes()).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
            if (c.name.startsWith("com/adm/events/core/")) continue
            for (m in c.methods) {
                val insns = m.instructions.toArray()
                val posts = insns.any { it is MethodInsnNode && it.name == "postAndCatch" && it.desc == "()Z" }
                if (!posts) continue
                val builds = insns.any { it.opcode == Opcodes.NEW && eventType((it as org.objectweb.asm.tree.TypeInsnNode).desc) }
                if (!builds) continue
                posters++
                val guarded = insns.any {
                    it is MethodInsnNode && ((it.owner == "com/adm/events/core/PostGuard" && it.name == "wants") ||
                        (it.owner == "com/adm/events/core/EventBus" && it.name == "hasListeners"))
                }
                if (!guarded) unguarded += "${c.name}.${m.name}"
            }
        }
        assertTrue(posters > 30, "only $posters posting methods found: is the scan still right?")
        assertEquals(emptyList(), unguarded, "event posters that build the event without asking the bus first")
    }

    // -- item 9: render-state nametag LOS computed only when read
    @Test fun nametagLosTargetsExistIn26_3() {
        method(node("net/minecraft/client/renderer/entity/EntityRenderer"), "finalizeRenderState",
            "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)V")
        method(node("net/minecraft/client/renderer/extract/LevelExtractor"), "extractEntity",
            "(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;")
    }

    // the ray (nametagState / isEntityNametagVisible) sits behind the read check in both producers
    @Test fun nametagLosIsGatedAtTheSource() {
        val nv = "io/github/aeterna/culling/NameTagVisibility"
        for ((mixin, name, ray) in listOf(
            Triple("io/github/aeterna/mixin/EntityRendererNameDisplayMixin", "aeterna\$markFreshState", "nametagState"),
            Triple("io/github/aeterna/mixin/LevelExtractorMixin", "aeterna\$remember", "isEntityNametagVisible"),
        )) {
            val m = node(mixin).methods.first { it.name == name }
            val insns = m.instructions.toArray()
            val gate = insns.indexOfFirst { it is MethodInsnNode && it.owner == nv && it.name == "renderStateLosRead" }
            val rays = insns.withIndex().filter { (_, it) -> it is MethodInsnNode && it.owner == nv && it.name == ray }.map { it.index }
            assertTrue(gate >= 0, "$mixin.$name lost its read gate")
            assertEquals(1, rays.size, "$mixin.$name: one $ray call expected")
            assertTrue(rays[0] > gate, "$mixin.$name: $ray runs before the read gate")
        }
    }

    // -- item 10: PoseShare party memo == old per-tick partyNow(), and unchanged party returns the same instances
    @Test fun partyMemoMatchesOldPartyNow() {
        fun old(team: List<String>, me: String, eids: Map<String, Int>): List<Pair<String, String>> =
            team.mapNotNull { n -> if (n == me) null else eids[n]?.let { n to "$n:$it" } }.take(6)
        val rnd = java.util.Random(7)
        val pool = (0 until 10).map { "p$it" }
        val memo = com.engineerclient.pov.PartyMemo()
        repeat(5000) {
            val team = pool.shuffled(rnd).take(rnd.nextInt(9))
            val me = pool[rnd.nextInt(pool.size)]
            val eids = pool.filter { rnd.nextInt(4) != 0 }.associateWith { rnd.nextInt(3) }
            val want = old(team, me, eids)
            val got = memo.update(team, { it }, me, eids)
            assertEquals(want.map { it.second }, got)
            assertEquals(want.map { it.first }, memo.names)
            val again = memo.update(team, { it }, me, eids)
            assertTrue(again === got, "unchanged party must return the same list")
        }
        assertTrue(memo.reuses >= 5000)
    }

    @Test fun runEndFreesRoomPieces() {
        val m = method(node("com/engineerclient/pov/BlockMesh"), "newRun", "()V")
        assertEquals(1, calls(m, "com/engineerclient/pov/PiecePool", "newRun", "()V"), "BlockMesh.newRun must end the PiecePool run")
    }

    // -- item 11: small fixed costs
    @Test fun smallHookTargetsExistIn26_3() {
        val cam = node("net/minecraft/client/Camera")
        method(cam, "calculateFov", "(F)F")
        val channel = method(node("com/mojang/blaze3d/audio/Channel"), "setVolume", "(F)V")
        assertEquals(1, calls(channel, "org/lwjgl/openal/AL10", "alSourcef", "(IIF)V"), "@ModifyArg relies on setVolume's single alSourcef")

        // ZoomTurnMixin scales turnPlayer's reads instead of the fields: only equal if turnPlayer never writes them and its
        // one caller zeroes both right after it
        val mouse = node("net/minecraft/client/MouseHandler")
        val turn = method(mouse, "turnPlayer", "(D)V")
        val fieldOps = turn.instructions.filterIsInstance<FieldInsnNode>().filter { it.name == "accumulatedDX" || it.name == "accumulatedDY" }
        assertEquals(3, fieldOps.count { it.opcode == Opcodes.GETFIELD && it.name == "accumulatedDX" })
        assertEquals(3, fieldOps.count { it.opcode == Opcodes.GETFIELD && it.name == "accumulatedDY" })
        assertTrue(fieldOps.none { it.opcode == Opcodes.PUTFIELD }, "turnPlayer writes the accumulators now")
        val callers = mouse.methods.filter { m -> m.instructions.any { it is MethodInsnNode && it.owner == "net/minecraft/client/MouseHandler" && it.name == "turnPlayer" } }
        assertEquals(1, callers.size)
        val insns = callers[0].instructions.toArray()
        val at = insns.indexOfFirst { it is MethodInsnNode && it.name == "turnPlayer" }
        val after = insns.drop(at + 1).filterIsInstance<FieldInsnNode>().take(2)
        assertEquals(listOf("accumulatedDX", "accumulatedDY"), after.map { it.name })
        assertTrue(after.all { it.opcode == Opcodes.PUTFIELD })
    }

    @Test fun smallHooksAreZeroAllocAndHudOnScreenMixinIsGone() {
        assertEquals(listOf(MODIFY_RETURN), injectors("com/engineerclient/mixin/ZoomFovMixin"))
        assertEquals(listOf(MODIFY_EXPRESSION, MODIFY_EXPRESSION), injectors("com/engineerclient/mixin/ZoomTurnMixin"))
        val mono = injectors("com/engineerclient/mixin/MonoSourceMixin")
        assertTrue(INJECT !in mono && "Lorg/spongepowered/asm/mixin/injection/ModifyArg;" in mono, "$mono")
        assertTrue("\"HudOnScreenMixin\"" !in mixinsJson("engineerclient.core.mixins.json"))
        assertEquals(null, HookWaveTest::class.java.classLoader.getResource("com/engineerclient/mixin/core/HudOnScreenMixin.class"))
    }

    // old Camera.zoomFov, verbatim
    private class OldZoom {
        var shown = 1.0
        var lastFrame = 0L
        fun fov(fov: Float, target: Double, smooth: Boolean, now: Long): Float {
            val dt = (now - lastFrame) / 1e9
            lastFrame = now
            shown = if (!smooth || dt > 0.5) target else target + (shown - target) * kotlin.math.exp(-dt / 0.06)
            if (kotlin.math.abs(shown - target) < 1e-3) shown = target
            return (fov / shown).toFloat()
        }
    }

    @Test fun zoomEaseSkipsConvergedFramesAndOtherwiseEasesLikeBefore() {
        var clock = 0L
        val frame = 6_944_444L // 144 fps
        val old = OldZoom()
        val ease = com.adm.features.impl.render.ZoomEase { clock }
        val targets = listOf(1.0, 4.0, 4.0 * 1.25, 1.0, 2.5)
        val outOld = ArrayList<Float>()
        val outNew = ArrayList<Float>()
        var lastTarget = 1.0
        // warm up converged at 1x
        repeat(10) { clock += frame; outOld += old.fov(70f, 1.0, true, clock); outNew += ease.fov(70f, 1.0, true) }
        assertEquals(outOld, outNew)
        assertTrue(ease.easeCalls == 0L, "converged frames must not ease")
        for (t in targets) {
            outOld.clear(); outNew.clear()
            repeat(200) { clock += frame; outOld += old.fov(70f, t, true, clock); outNew += ease.fov(70f, t, true) }
            if (t == lastTarget) assertEquals(outOld, outNew)
            else {
                // same ease, starting one frame later (first frame after a converged stretch has no previous frame time)
                assertEquals(70f / lastTarget.toFloat(), outNew[0], 1e-4f)
                assertEquals(outOld.subList(0, 150), outNew.subList(1, 151))
            }
            assertEquals(outOld.last(), outNew.last())
            lastTarget = t
        }
        assertTrue(ease.idleCalls > 0)
    }

    @Test fun zoomEaseOffIsTheOldPath() {
        var clock = 0L
        val old = OldZoom()
        val ease = com.adm.features.impl.render.ZoomEase { clock }.also { it.idleSkip = false }
        val rnd = java.util.Random(3)
        repeat(2000) {
            clock += 1_000_000L + rnd.nextInt(30_000_000)
            val t = if (rnd.nextInt(50) == 0) 1.0 + rnd.nextInt(8) else if (it % 300 < 150) 1.0 else 4.0
            val smooth = rnd.nextInt(20) != 0
            assertEquals(old.fov(90f, t, smooth, clock), ease.fov(90f, t, smooth))
        }
    }

    @Test fun onScreenClampIsCoerceIn() {
        for (v in -50..300 step 7) for (max in -40..260 step 11)
            assertEquals(v.coerceIn(0, max.coerceAtLeast(0)), com.engineerclient.misc.OnScreen.clamp(v, max), "v=$v max=$max")
    }

}
