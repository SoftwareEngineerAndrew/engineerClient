package com.adm.events

import com.adm.utils.noControlCodes
import net.minecraft.SharedConstants
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

// One flatten per chat line shared across threads: both derived texts keep their old definitions exactly.
class ChatLinesTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    @Test fun plainIsNoControlCodesStrippedIsOldChatText() {
        for (s in listOf("plain", "§aGreen §lbold", "end§", "line§\nbreak", "§§x", "a§😀b", "")) {
            val l = ChatLines.of(Component.literal(s))
            assertEquals(s.noControlCodes, l.plain, "plain of '$s'")
            assertEquals(s.replace(Regex("§(?![\\n\\r\\u0085\\u2028\\u2029])(?:[\\uD800-\\uDBFF][\\uDC00-\\uDFFF]|[\\s\\S])"), ""), l.stripped, "stripped of '$s'")
        }
    }

    @Test fun sameComponentSameLine() {
        val c = Component.literal("§bhello")
        val a = ChatLines.of(c)
        assertSame(a, ChatLines.of(c))
        var calls = 0
        a.legacy { calls++; "x" }
        a.legacy { calls++; "y" }
        assertEquals(1, calls)
    }

    // L4: a component another mod mutated in place after it was flattened is read again
    @Test fun mutatedComponentIsReflattened() {
        val c = Component.literal("§bhi")
        val a = ChatLines.of(c)
        c.append(" there")
        val b = ChatLines.of(c)
        assertEquals("hi there", b.plain)
        assertSame(b, ChatLines.of(c))
        kotlin.test.assertNotSame(a, b)
    }
}
