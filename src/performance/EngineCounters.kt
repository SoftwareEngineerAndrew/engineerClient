package com.engineerclient.performance

import java.util.function.LongSupplier

// Named session totals: 1 s rates for the engine overlays, session deltas for /aeterna prof. A reader that throws reads 0.
class EngineCounters(vararg entries: Pair<String, LongSupplier>) {
    val names: Array<String> = Array(entries.size) { entries[it].first }
    private val readers: Array<LongSupplier> = Array(entries.size) { entries[it].second }
    val size: Int get() = names.size
    private var start = LongArray(names.size)
    private val prev = LongArray(names.size)
    private val rate = LongArray(names.size)
    @Volatile var readErrors = 0L; private set

    fun read(i: Int): Long = try { readers[i].asLong } catch (t: Throwable) { readErrors++; 0L }

    fun index(name: String): Int = names.indexOf(name)

    // 1 s window
    fun window() { for (i in names.indices) { val v = read(i); rate[i] = v - prev[i]; prev[i] = v } }

    fun rate(i: Int): Long = if (i < 0) 0L else rate[i]

    fun snapshotStart() { start = LongArray(names.size) { read(it) } }

    fun delta(i: Int): Long = read(i) - start.getOrElse(i) { 0L }
}
