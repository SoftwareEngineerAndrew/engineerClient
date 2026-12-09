package com.adm.events.core

import com.adm.events.MessageEvent
import com.adm.events.ParticleEvent
import com.adm.events.RenderBossBarEvent
import com.engineerclient.misc.HookWaveTest.Companion.INJECT
import com.engineerclient.misc.HookWaveTest.Companion.MODIFY_EXPRESSION
import com.engineerclient.misc.HookWaveTest.Companion.WRAP_METHOD
import com.engineerclient.misc.HookWaveTest.Companion.WRAP_OPERATION
import com.engineerclient.misc.HookWaveTest.Companion.calls
import com.engineerclient.misc.HookWaveTest.Companion.injectors
import com.engineerclient.misc.HookWaveTest.Companion.method
import com.engineerclient.misc.HookWaveTest.Companion.node
import net.minecraft.SharedConstants
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import net.minecraft.world.BossEvent
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.TypeInsnNode
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

// Cleanup wave item 3: the per-particle spawn gate, the per-boss-bar hooks and the chat keyed dispatch allocate nothing per
// call. Pins: hook targets/shapes in the real 26.3 bytecode (the wrap-the-caller rewrites are only equivalent because each
// caller returns right after the wrapped call), zero-alloc injector types, event reuse semantics (fresh when nested,
// off-thread or switched off; cancel state reset), and keyed chat dispatch giving the same listeners with the scratch reused.
class AllocHooksTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    class ReuseChatSub
    class ReuseChatSub2

    @AfterTest fun restore() {
        BusStats.mainThread = null
        EventReuse.enabled = true
        ChatKeys.reuseScratch = true
        ChatKeys.dispatch = true
    }

    private val wrapWithCondition = "Lcom/llamalad7/mixinextras/injector/v2/WrapWithCondition;"

    @Test fun particleGateWrapsEveryDoAddParticleCallerAndEachReturnsRightAfter() {
        val c = node("net/minecraft/client/multiplayer/ClientLevel")
        val target = "(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V"
        method(c, "doAddParticle", target)
        val callers = listOf(
            "addParticle" to "(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V",
            "addParticle" to "(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V",
            "addAlwaysVisibleParticle" to "(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V",
            "addAlwaysVisibleParticle" to "(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V",
        )
        for ((name, desc) in callers) {
            val m = method(c, name, desc)
            assertEquals(1, calls(m, "net/minecraft/client/multiplayer/ClientLevel", "doAddParticle", target), "$name$desc")
            // skipping the call == old cancel at doAddParticle HEAD only if nothing runs after it
            val call = m.instructions.first { it is MethodInsnNode && it.name == "doAddParticle" }
            var next = call.next
            while (next != null && next.opcode < 0) next = next.next
            assertEquals(Opcodes.RETURN, next?.opcode, "$name$desc must return right after doAddParticle")
        }
        // no other caller in the class (private method: a new one would bypass the gate)
        val all = c.methods.sumOf { calls(it, "net/minecraft/client/multiplayer/ClientLevel", "doAddParticle", target) }
        assertEquals(4, all)
        val used = injectors("com/adm/mixin/mixins/ClientLevelMixin")
        assertEquals(listOf(wrapWithCondition), used, "particle gate must be one @WrapWithCondition (no CallbackInfo / Object[] per particle)")
    }

    @Test fun bossBarHooksTargetTheOnlyCallsAndAreZeroAlloc() {
        val m = method(node("net/minecraft/client/gui/components/BossHealthOverlay"), "extractRenderState", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V")
        assertEquals(1, calls(m, "net/minecraft/client/gui/components/BossHealthOverlay", "extractBar",
            "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IILnet/minecraft/world/BossEvent;)V"))
        assertEquals(1, calls(m, "net/minecraft/client/gui/components/LerpingBossEvent", "getName", "()Lnet/minecraft/network/chat/Component;"))
        // @Local LerpingBossEvent is captured by type: exactly one such local
        assertEquals(1, m.instructions.count { it.opcode == Opcodes.CHECKCAST && (it as TypeInsnNode).desc == "net/minecraft/client/gui/components/LerpingBossEvent" })
        // the 4-arg extractBar is private and called only from extractRenderState (wrapping the call == old HEAD cancel)
        val c = node("net/minecraft/client/gui/components/BossHealthOverlay")
        assertEquals(1, c.methods.sumOf { calls(it, "net/minecraft/client/gui/components/BossHealthOverlay", "extractBar",
            "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IILnet/minecraft/world/BossEvent;)V") })
        val used = injectors("com/adm/mixin/mixins/BossBarHealthOverlayMixin")
        assertTrue(wrapWithCondition in used && MODIFY_EXPRESSION in used, "got $used")
        assertTrue(WRAP_OPERATION !in used && INJECT !in used && WRAP_METHOD !in used, "per-bar hooks must not box: $used")
    }

    @Test fun particleEventIsReusedOnTheClientThreadOnly() {
        BusStats.mainThread = Thread.currentThread()
        val a = ParticleEvent.acquire(ParticleTypes.WITCH, false, true, 1.0, 2.0, 3.0, 0.0, 0.5, 0.0)
        a.cancel()
        // nested post while the shared one is in use -> fresh
        val busy = EventReuse.freshBusy
        val nested = ParticleEvent.acquire(ParticleTypes.FLAME, true, false, 4.0, 5.0, 6.0, 0.0, 0.0, 0.0)
        assertNotSame(a, nested)
        assertEquals(busy + 1, EventReuse.freshBusy)
        ParticleEvent.release(nested)
        ParticleEvent.release(a)
        val b = ParticleEvent.acquire(ParticleTypes.FLAME, true, false, 7.0, 8.0, 9.0, 1.0, 1.0, 1.0)
        assertSame(a, b)
        assertFalse(b.isCancelled, "reused event starts uncancelled")
        assertEquals(ParticleTypes.FLAME, b.particle)
        assertTrue(b.overrideLimiter && !b.alwaysShowParticles)
        assertEquals(listOf(7.0, 8.0, 9.0, 1.0, 1.0, 1.0), listOf(b.x, b.y, b.z, b.xd, b.yd, b.zd))
        ParticleEvent.release(b)
        // other thread -> fresh
        var off: ParticleEvent? = null
        Thread { off = ParticleEvent.acquire(ParticleTypes.FLAME, false, false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0) }.apply { start(); join() }
        assertNotSame(a, off)
        // switch off -> fresh (old path)
        EventReuse.enabled = false
        val offBefore = EventReuse.freshOff
        val c = ParticleEvent.acquire(ParticleTypes.FLAME, false, false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        assertNotSame(a, c)
        assertEquals(offBefore + 1, EventReuse.freshOff)
    }

    @Test fun bossBarEventIsReusedAndReset() {
        BusStats.mainThread = Thread.currentThread()
        val bar1 = object : BossEvent(UUID.randomUUID(), Component.literal("a"), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS) {}
        val bar2 = object : BossEvent(UUID.randomUUID(), Component.literal("b"), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS) {}
        val a = RenderBossBarEvent.acquire(bar1)
        a.cancel()
        RenderBossBarEvent.release(a)
        val b = RenderBossBarEvent.acquire(bar2)
        assertSame(a, b)
        assertSame(bar2, b.bossBar)
        assertFalse(b.isCancelled)
        RenderBossBarEvent.release(b)
    }

    private fun chat(s: String) = MessageEvent.Chat(s, Component.literal(s))

    @Test fun keyedChatWithReusedScratchCallsTheSameListeners() {
        BusStats.mainThread = Thread.currentThread()
        val calls = ArrayList<String>()
        val s = ReuseChatSub()
        s.on<MessageEvent.Chat>(chat = ChatKeys.exact("hello")) { calls += "exact" }
        s.on<MessageEvent.Chat>(chat = ChatKeys.prefix("Party > ")) {
            calls += "prefix"
            // nested keyed post on the same invoker while its scratch is in use: must use its own bits
            if (message == "Party > nest") EventBus.post(chat("hello"))
        }
        s.on<MessageEvent.Chat>(chat = ChatKeys.contains("abc")) { calls += "contains" }
        s.on<MessageEvent.Chat> { calls += "always" }
        EventBus.subscribe(s)
        fun run(line: String): List<String> { calls.clear(); EventBus.post(chat(line)); return calls.toList() }
        val lines = listOf("hello", "hello world", "Party > hi", "xxabcxx", "Party > abc", "Party > nest")
        ChatKeys.reuseScratch = false
        val old = lines.map(::run)
        ChatKeys.reuseScratch = true
        val reused0 = ChatKeys.scratchReused
        val busy0 = ChatKeys.scratchBusy
        val now = lines.map(::run)
        assertEquals(old, now)
        assertEquals(listOf("prefix", "exact", "always", "always"), now.last())
        assertEquals(reused0 + lines.size, ChatKeys.scratchReused)
        assertEquals(busy0 + 1, ChatKeys.scratchBusy, "the nested line took fresh bits")
        EventBus.unsubscribe(s)
    }
}
