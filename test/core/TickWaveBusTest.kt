package com.adm.events.core

import com.adm.events.MessageEvent
import net.minecraft.SharedConstants
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Pins the gated event bus (GateState) + chat keyword dispatch (ChatKeys): idle handlers are off the invoker, mid-dispatch
// gate flips are exact, A/B switches restore the old path, keyword candidates match a brute-force reference.
class TickWaveBusTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    class EvA : Event
    class EvB : Event
    class EvC : Event
    class EvD : CancellableEvent()
    class EvE : Event
    class Sub1
    class Sub2
    class Sub3
    class Sub4
    class Sub5
    class Sub6
    class ChatSub1
    class ChatSub2
    class ChatSub3

    private var dungeon = false
    private var clear = false

    private fun installGates() = GateState.install({ (if (dungeon) GateState.DUNGEON else 0L) or (if (clear) GateState.CLEAR else 0L) }, { 0L })

    @AfterTest fun restore() {
        GateState.setEnabled(true)
        GateState.install({ GateState.ALL }, { GateState.POSITIONAL })
        ChatKeys.dispatch = true
        ChatKeys.shadow = false
    }

    @Test fun gatedListenerIsOffTheBusWhileItsGateIsOff() {
        dungeon = true; clear = false
        installGates()
        val calls = ArrayList<String>()
        val s = Sub1()
        s.on<EvA>(gate = GateState.CLEAR) { calls += "clear" }
        s.on<EvA> { calls += "always" }
        EventBus.subscribe(s)
        EventBus.post(EvA())
        assertEquals(listOf("always"), calls)
        calls.clear()
        clear = true
        GateState.refresh()
        EventBus.post(EvA())
        assertEquals(listOf("clear", "always"), calls, "registration order kept at equal priority")
        EventBus.unsubscribe(s)
    }

    @Test fun allGatedOffMeansNoListenersSoNoEventIsBuilt() {
        dungeon = false; clear = false
        installGates()
        val s = Sub2()
        s.on<EvB>(gate = GateState.DUNGEON) { }
        EventBus.subscribe(s)
        assertFalse(EventBus.hasListeners(EvB::class.java))
        dungeon = true
        GateState.refresh()
        assertTrue(EventBus.hasListeners(EvB::class.java))
        EventBus.unsubscribe(s)
    }

    // A handler flipping a gate input mid-dispatch: later listeners see the new gate, as their own guard would have.
    @Test fun gateFlipMidDispatchIsExact() {
        dungeon = true; clear = false
        installGates()
        val calls = ArrayList<String>()
        val s = Sub3()
        s.on<EvC>(priority = 20, gate = GateState.CLEAR) { calls += "beforeFlip" }
        s.on<EvC>(priority = 10) { calls += "flip"; clear = true; GateState.refresh() }
        s.on<EvC>(priority = 0, gate = GateState.CLEAR) { calls += "afterFlip" }
        s.on<EvC>(priority = -10) { calls += "last" }
        EventBus.subscribe(s)
        val slow = BusStats.slowPaths
        EventBus.post(EvC())
        assertEquals(listOf("flip", "afterFlip", "last"), calls)
        assertTrue(BusStats.slowPaths > slow, "finished on the live-check path")
        calls.clear()
        EventBus.post(EvC())
        assertEquals(listOf("beforeFlip", "flip", "afterFlip", "last"), calls)
        EventBus.unsubscribe(s)
    }

    @Test fun gatesOffRunsEveryHandler() {
        dungeon = false; clear = false
        installGates()
        val calls = ArrayList<String>()
        val s = Sub4()
        s.on<EvE>(gate = GateState.BOSS) { calls += "boss" }
        EventBus.subscribe(s)
        EventBus.post(EvE())
        assertEquals(emptyList(), calls)
        GateState.setEnabled(false)
        EventBus.post(EvE())
        assertEquals(listOf("boss"), calls)
        EventBus.unsubscribe(s)
    }

    @Test fun cancelledSkipsIgnoreCancelledListeners() {
        val calls = ArrayList<String>()
        val s = Sub5()
        s.on<EvD>(priority = 10) { calls += "cancel"; cancel() }
        s.on<EvD>(ignoreCancelled = true) { calls += "skipped" }
        s.on<EvD>(priority = -10) { calls += "sees" }
        EventBus.subscribe(s)
        val e = EvD()
        EventBus.post(e)
        assertTrue(e.isCancelled)
        assertEquals(listOf("cancel", "sees"), calls)
        EventBus.unsubscribe(s)
    }

    @Test fun positionalGatesOnlyOnTickAndRender() {
        assertFailsWith<IllegalArgumentException> { Sub6().on<EvA>(gate = GateState.F7_P5) { } }
        assertFailsWith<IllegalArgumentException> { Sub6().on<EvA>(chat = ChatKeys.exact("x")) { } }
    }

    private fun chat(s: String) = MessageEvent.Chat(s, Component.literal(s))

    @Test fun chatKeysPickListenersByLine() {
        val calls = ArrayList<String>()
        val s = ChatSub1()
        s.on<MessageEvent.Chat>(chat = ChatKeys.exact("hello")) { calls += "exact" }
        s.on<MessageEvent.Chat>(chat = ChatKeys.prefix("Party > ")) { calls += "prefix" }
        s.on<MessageEvent.Chat>(chat = ChatKeys.contains("abc")) { calls += "contains" }
        s.on<MessageEvent.Chat>(chat = ChatKeys.suffix("!!")) { calls += "suffix" }
        s.on<MessageEvent.Chat> { calls += "always" }
        EventBus.subscribe(s)
        fun run(line: String): List<String> { calls.clear(); EventBus.post(chat(line)); return calls.toList() }
        assertEquals(listOf("exact", "always"), run("hello"))
        assertEquals(listOf("always"), run("hello world"))
        assertEquals(listOf("prefix", "always"), run("Party > hi"))
        assertEquals(listOf("always"), run("x Party > hi"))
        assertEquals(listOf("contains", "always"), run("xxabcxx"))
        assertEquals(listOf("suffix", "always"), run("hey!!"))
        assertEquals(listOf("prefix", "contains", "suffix", "always"), run("Party > abc!!"))
        ChatKeys.dispatch = false
        assertEquals(listOf("exact", "prefix", "contains", "suffix", "always"), run("nothing"))
        EventBus.unsubscribe(s)
    }

    @Test fun chatShadowRunsAllAndCountsMissedLines() {
        val calls = ArrayList<String>()
        val s = ChatSub2()
        s.on<MessageEvent.Chat>(chat = ChatKeys.prefix("Z").verifiedBy { it.contains("needle") }) { calls += "keyed" }
        EventBus.subscribe(s)
        ChatKeys.shadow = true
        val before = ChatKeys.shadowMismatches
        EventBus.post(chat("a needle here"))
        assertEquals(listOf("keyed"), calls, "shadow = old path: every listener runs")
        assertEquals(before + 1, ChatKeys.shadowMismatches)
        EventBus.post(chat("nothing"))
        assertEquals(before + 1, ChatKeys.shadowMismatches)
        EventBus.unsubscribe(s)
    }

    @Test fun chatGateAndKeysTogether() {
        dungeon = false; clear = false
        installGates()
        val calls = ArrayList<String>()
        val s = ChatSub3()
        s.on<MessageEvent.Chat>(gate = GateState.DUNGEON, chat = ChatKeys.exact("go")) { calls += "x" }
        EventBus.subscribe(s)
        EventBus.post(chat("go"))
        assertEquals(emptyList(), calls)
        dungeon = true
        GateState.refresh()
        EventBus.post(chat("go"))
        EventBus.post(chat("stop"))
        assertEquals(listOf("x"), calls)
        EventBus.unsubscribe(s)
    }

    // Aho-Corasick candidates == brute force (ChatKeys.matches) on random keys/lines over a tiny alphabet (many overlaps).
    @Test fun matcherEqualsBruteForce() {
        val r = java.util.Random(4242)
        fun word(max: Int) = buildString { repeat(1 + r.nextInt(max)) { append("ab§ c"[r.nextInt(5)]) } }
        repeat(200) {
            val keys = List(1 + r.nextInt(40)) {
                when (r.nextInt(4)) {
                    0 -> ChatKeys.exact(word(4))
                    1 -> ChatKeys.prefix(word(3))
                    2 -> ChatKeys.contains(word(3))
                    else -> ChatKeys.suffix(word(3)) + ChatKeys.contains(word(5))
                }
            }
            val m = ChatMatcher(keys)
            repeat(50) {
                val line = word(12)
                val got = LongArray(m.words)
                m.match(line, got)
                for (i in keys.indices) {
                    val hit = got[i ushr 6] and (1L shl (i and 63)) != 0L
                    assertEquals(keys[i].matches(line), hit, "key $i line '$line'")
                }
            }
        }
    }

    @Test fun gateStateRefreshKeepsPositionalAndCountsDrift() {
        val f7 = GateState.DUNGEON or GateState.F7
        var area = f7
        var phase = GateState.F7_P5
        GateState.install({ area }, { phase })
        assertEquals(f7 or GateState.F7_P5, GateState.mask)
        phase = 0L
        GateState.refresh()
        assertEquals(GateState.F7_P5, GateState.mask and GateState.POSITIONAL, "refresh() off the client thread leaves positional bits to tick/frame starts")
        GateState.refreshAll()
        assertEquals(0L, GateState.mask and GateState.POSITIONAL)
        val epoch = GateState.epoch
        GateState.refresh()
        assertEquals(epoch, GateState.epoch, "no change, no epoch bump")
        val drifts = GateState.drifts
        area = f7 or GateState.CLEAR
        assertTrue(GateState.checkDrift(), "input changed without its setter refreshing")
        assertEquals(drifts + 1, GateState.drifts)
        assertEquals(f7 or GateState.CLEAR, GateState.mask)
        assertFalse(GateState.checkDrift())
        // F7 off: no positional bit, the source isn't read
        phase = GateState.F7_P3
        area = GateState.DUNGEON
        GateState.refresh()
        GateState.refreshAll()
        assertEquals(0L, GateState.mask and GateState.POSITIONAL)
    }
}
