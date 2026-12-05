package com.devgineerclient.misc

import com.devgineerclient.DevgineerClient.mc
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path

// f7 launcher control: unix socket $XDG_RUNTIME_DIR/f7-ctl/<pid>.sock; one line in, one out: "state"->"running", "quit"->normal Quit Game ->"ok".
object F7Control {
    fun install() {
        val runtime = System.getenv("XDG_RUNTIME_DIR") ?: return
        val dir = Path.of(runtime, "f7-ctl")
        Files.createDirectories(dir)
        val path = dir.resolve("${ProcessHandle.current().pid()}.sock")
        Files.deleteIfExists(path)
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(path))
        path.toFile().deleteOnExit()
        Thread.ofPlatform().daemon().name("dc-f7-control").start {
            while (true) runCatching { server.accept().use { ch ->
                val reply = when (Channels.newInputStream(ch).bufferedReader().readLine()?.trim()) {
                    "state" -> "running"
                    "quit" -> { mc.execute { mc.stop() }; "ok" }
                    else -> "?"
                }
                Channels.newOutputStream(ch).write("$reply\n".toByteArray())
            } }
        }
    }
}

// dtmap's non-daemon DTM-ImageLoader thread never ends -> after Quit Game process lingered until shutdown watchdog (~16 s + "Client shutdown from post-main" crash report). Interrupt ends its loop.
object FastExit {
    fun install() {
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            if (FastLaunch.fastExit) Thread.getAllStackTraces().keys.filter { it.name == "DTM-ImageLoader" }.forEach { it.interrupt() }
        }
    }
}
