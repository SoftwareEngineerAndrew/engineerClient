package io.github.aeterna

import com.mojang.brigadier.AmbiguityConsumer
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder.literal
import com.mojang.brigadier.builder.RequiredArgumentBuilder.argument
import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// N05: Fabric's ambiguity walk runs off the join frame with the same findings, each logged once per session, named from the walked
// dispatcher (not Fabric's static activeDispatcher, which a quick rejoin replaces)
class CommandAmbiguitiesTest {
    private fun tree(root: String): CommandDispatcher<Any> = CommandDispatcher<Any>().also { d ->
        // a literal sibling of a greedy argument: brigadier reports it as ambiguous
        d.register(literal<Any>(root).then(literal<Any>("list").executes { 1 }).then(argument<Any, String>("text", StringArgumentType.greedyString()).executes { 1 }))
    }

    @Test
    fun walkRunsOffThreadDedupesAndNamesTheWalkedTree() {
        val fabricConsumerCalls = intArrayOf(0)
        val fabric = AmbiguityConsumer<Any> { _, _, _, _ -> fabricConsumerCalls[0]++ }
        val threads = HashSet<String>()
        val suppressed0 = CommandAmbiguities.suppressedRepeats
        repeat(3) {
            val d = tree("n05fixture")
            val done = CountDownLatch(1)
            val op = Operation<Void> { args ->
                synchronized(threads) { threads += Thread.currentThread().name }
                @Suppress("UNCHECKED_CAST") (args[0] as CommandDispatcher<Any>).findAmbiguities(args[1] as AmbiguityConsumer<Any>)
                done.countDown(); null
            }
            assertTrue(CommandAmbiguities.offThread(d, fabric, op))
            assertTrue(done.await(5, TimeUnit.SECONDS))
        }
        Thread.sleep(50)
        val d = tree("n05fixture")
        val keys = ArrayList<String>()
        d.findAmbiguities { _, child, sibling, inputs -> keys += "${d.getPath(child)}|${d.getPath(sibling)}|$inputs" }
        assertTrue(keys.isNotEmpty(), "the fixture has an ambiguity")
        for (k in keys) assertTrue(CommandAmbiguities.seen(k), "logged with the walked tree's paths: $k")
        assertTrue(keys.all { "n05fixture" in it }, "paths name real nodes: $keys")
        assertEquals(2L * keys.size, CommandAmbiguities.suppressedRepeats - suppressed0, "joins 2 and 3 repeat every line")
        assertEquals(0, fabricConsumerCalls[0], "Fabric's activeDispatcher-based consumer is not used off-thread")
        assertEquals(setOf("Aeterna-CommandAmbiguity"), threads)
    }

    @Test
    fun wired() {
        assertTrue("\"FabricCommandAmbiguityMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
        assertEquals(CommandAmbiguities.COUNTERS.size, CommandAmbiguities.counters().size)
    }
}
