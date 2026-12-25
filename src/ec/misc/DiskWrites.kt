package com.engineerclient.misc

import com.engineerclient.EngineerClient
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

// Serial off-thread small file writes, in order; queue drained before game exit. flush waits for all queued.
object DiskWrites {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "engineerclient-disk-writes").apply { isDaemon = true } }

    init {
        Runtime.getRuntime().addShutdownHook(Thread({
            executor.shutdown()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }, "engineerclient-disk-writes-flush"))
    }

    fun write(task: () -> Unit) {
        try {
            executor.execute { run(task) }
        } catch (_: RejectedExecutionException) {
            run(task)
        }
    }

    fun flush() {
        try {
            executor.submit {}.get(5, TimeUnit.SECONDS)
        } catch (_: RejectedExecutionException) {
        } catch (t: Throwable) {
            EngineerClient.logger.warn("[ec] disk write didn't finish", t)
        }
    }

    private fun run(task: () -> Unit) {
        try { task() } catch (t: Throwable) { EngineerClient.logger.warn("[ec] disk write failed", t) }
    }
}
