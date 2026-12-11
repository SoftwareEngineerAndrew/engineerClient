package io.github.aeterna

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.builder.LiteralArgumentBuilder.literal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CommandTreeTimingTest {
    @Test
    fun splitsTheJoinTimeAndCountsDistinctNodes() {
        val d = CommandDispatcher<Any>()
        val target = d.register(literal<Any>("a").then(literal<Any>("b")).then(literal<Any>("c")))
        d.register(literal<Any>("alias").redirect(target))
        assertEquals(5, CommandTreeTiming.countNodes(d.root), "root, a, b, c, alias; the redirect is not followed")
        val before = CommandTreeTiming.trees
        CommandTreeTiming.beginTree()
        CommandTreeTiming.root(300_000L)
        CommandTreeTiming.recorder(100_000L)
        CommandTreeTiming.endTree(1_000_000L, d.root)
        assertEquals(before + 1, CommandTreeTiming.trees)
        assertEquals(300_000L, CommandTreeTiming.lastRootNs)
        assertEquals(100_000L, CommandTreeTiming.lastRecorderNs)
        assertEquals(2, CommandTreeTiming.lastTopLevel)
        assertEquals(CommandTreeTiming.COUNTERS.size, CommandTreeTiming.counters().size)
    }
}
