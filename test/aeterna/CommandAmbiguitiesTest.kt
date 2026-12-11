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

// N05: Fabric's ambiguity walk runs off the join frame with the same findings, each logged once per session.
class CommandAmbiguitiesTest {
    private fun tree(): CommandDispatcher<Any> = CommandDispatcher<Any>().also { d ->
        // a literal sibling of a greedy argument: brigadier reports it as ambiguous
        d.register(literal<Any>("adm").then(literal<Any>("list").executes { 1 }).then(argument<Any, String>("text", StringArgumentType.greedyString()).executes { 1 }))
    }

    @Test
    fun walkRunsOffThreadAndRepeatsAreSuppressed() {
        val seen = ArrayList<String>()
        val threads = HashSet<String>()
        val consumer = AmbiguityConsumer<Any> { _, child, sibling, inputs -> synchronized(seen) { seen += "${child.name}/${sibling.name}/$inputs"; threads += Thread.currentThread().name } }
        repeat(3) {
            val d = tree()
            val done = CountDownLatch(1)
            val op = Operation<Void> { args -> @Suppress("UNCHECKED_CAST") (args[0] as CommandDispatcher<Any>).findAmbiguities(args[1] as AmbiguityConsumer<Any>); done.countDown(); null }
            assertTrue(CommandAmbiguities.offThread(d, consumer, op))
            assertTrue(done.await(5, TimeUnit.SECONDS))
        }
        Thread.sleep(50)
        val direct = ArrayList<String>()
        tree().findAmbiguities { _, child, sibling, inputs -> direct += "${child.name}/${sibling.name}/$inputs" }
        assertTrue(direct.isNotEmpty(), "the fixture has an ambiguity")
        assertEquals(direct, seen, "three joins, each distinct ambiguity once")
        assertEquals(setOf("Aeterna-CommandAmbiguity"), threads)
    }

    @Test
    fun wired() {
        assertTrue("\"FabricCommandAmbiguityMixin\"" in Files.readString(Path.of("src/resources/aeterna.mixins.json")))
        assertEquals(CommandAmbiguities.COUNTERS.size, CommandAmbiguities.counters().size)
    }
}
