package com.engineerclient.bench

import com.engineerclient.skyblock.pv.LegacyItems
import com.engineerclient.skyblock.pv.PvReader
import com.google.gson.stream.JsonReader
import me.owdding.dfu.item.LegacyDataFixer
import me.owdding.dfu.item.MeowddingItemDfu
import net.minecraft.SharedConstants
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.ItemStack
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.core.config.Configurator
import java.io.File
import java.io.StringReader
import java.lang.management.ManagementFactory
import java.util.Base64
import java.util.zip.GZIPInputStream

private const val UUID = "00000000000000000000000000000001"
private const val WARMUP = 20
private const val ROUNDS = 50

private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

private class Run(val ns: Long, val bytes: Long)

private fun clearCaches(owner: Class<*>, target: Any?, vararg names: String) = names.forEach {
    val f = owner.getDeclaredField(it).apply { isAccessible = true }
    (f.get(target) as MutableMap<*, *>).clear()
}

private fun round(tags: List<CompoundTag>, out: Array<ItemStack?>, cold: () -> Unit, fn: (CompoundTag) -> ItemStack): Run {
    val copies = tags.map { it.copy() }
    cold()
    val b0 = threads.currentThreadAllocatedBytes
    val t0 = System.nanoTime()
    for (i in copies.indices) out[i] = fn(copies[i])
    val t1 = System.nanoTime()
    val b1 = threads.currentThreadAllocatedBytes
    return Run(t1 - t0, b1 - b0)
}

private fun median(xs: List<Long>) = xs.sorted()[xs.size / 2]

private class Case(val name: String, val cold: () -> Unit, val fn: (CompoundTag) -> ItemStack) {
    val runs = ArrayList<Run>()
}

// Rounds interleaved so JIT and GC drift hit every case alike.
private fun measure(tags: List<CompoundTag>, cases: List<Case>) {
    val out = arrayOfNulls<ItemStack>(tags.size)
    repeat(WARMUP) { cases.forEach { c -> round(tags, out, c.cold, c.fn) } }
    repeat(ROUNDS) { cases.forEach { c -> c.runs += round(tags, out, c.cold, c.fn) } }
    println("%-28s %14s %14s".format("", "ns/item", "bytes/item"))
    for (c in cases) println("%-28s %14.0f %14.0f".format(c.name,
        median(c.runs.map { it.ns }).toDouble() / tags.size, median(c.runs.map { it.bytes }).toDouble() / tags.size))
}

private fun usedHeap(): Long {
    repeat(4) { System.gc(); Thread.sleep(50) }
    val rt = Runtime.getRuntime()
    return rt.totalMemory() - rt.freeMemory()
}

fun main(args: Array<String>) {
    SharedConstants.tryDetectVersion()
    Bootstrap.bootStrap()
    BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    MeowddingItemDfu.load()

    val json = GZIPInputStream(File(args[0]).inputStream()).bufferedReader().readText()
    val player = PvReader.read(JsonReader(StringReader(json)), UUID, "x").getOrThrow()
    val blobs = player.profiles.flatMap { p -> p.member.blobs.values + p.member.backpacks.values + p.member.wardrobe.values.flatMap { it.values } }
    val tags = blobs.flatMap { b ->
        val list = NbtIo.readCompressed(Base64.getDecoder().decode(b).inputStream(), NbtAccounter.unlimitedHeap()).getListOrEmpty("i")
        List(list.size) { list.getCompoundOrEmpty(it) }
    }.filterNot { it.isEmpty }
    println("blobs ${blobs.size}, items ${tags.size}")

    var empty = 0
    val diffs = ArrayList<String>()
    for (t in tags) {
        val a = LegacyItems.stack(t.copy())
        val b = LegacyDataFixer.fromTag(t.copy())
        if (a.isEmpty || b.isEmpty) empty++
        if (a.item != b.item) diffs += "${t.getIntOr("id", 0)}:${t.getIntOr("Damage", 0)} ours=${BuiltInRegistries.ITEM.getKey(a.item)} theirs=${BuiltInRegistries.ITEM.getKey(b.item)}"
    }
    println("cross-check: $empty with an empty stack, ${diffs.size} with a different item")
    diffs.distinct().take(10).forEach { println("  $it") }

    val skulls = me.owdding.dfu.item.fixes.SkullTextureFixer
    val cases = listOf(
        Case("ours (warm caches)", {}, LegacyItems::stack),
        Case("item-data-fixer (warm)", {}, LegacyDataFixer::fromTag),
        Case("ours (caches cleared)", { clearCaches(LegacyItems::class.java, null, "texts", "profiles") }, LegacyItems::stack),
        Case("item-data-fixer (cleared)", { clearCaches(skulls::class.java, skulls, "cache") }, LegacyDataFixer::fromTag),
    )
    println()
    measure(tags, cases)
    // Its error log prints the whole item to the console; drop the I/O, keep the string building it does anyway.
    Configurator.setLevel("MeowddingItemDfu", Level.OFF)
    println()
    println("item-data-fixer logger off:")
    measure(tags, cases.map { Case(it.name, it.cold, it.fn) })

    val reads = List(WARMUP + ROUNDS) {
        val t0 = System.nanoTime()
        PvReader.read(JsonReader(StringReader(json)), UUID, "x").getOrThrow()
        System.nanoTime() - t0
    }.drop(WARMUP)
    val before = usedHeap()
    val kept = PvReader.read(JsonReader(StringReader(json)), UUID, "x").getOrThrow()
    val after = usedHeap()
    java.lang.ref.Reference.reachabilityFence(kept)

    println()
    println("PvReader.read median %.2f ms over %d rounds, json %d chars".format(median(reads) / 1e6, ROUNDS, json.length))
    println("PvPlayer retained heap ~%d KiB".format((after - before) / 1024))
}
