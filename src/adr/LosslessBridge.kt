package com.engineerclient.adr

import com.engineerclient.EngineerClient
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents

object LosslessBridge {
    private val losslessDir get() = EngineerClient.mc.gameDirectory.toPath()
        .resolve("config").resolve("engineerclient").resolve("adr").resolve("lossless")

    fun init() {
        adm.line.Log.dir = losslessDir
        adm.line.Log.keepRaw = true
        adm.line.Log.packAndCompress = true
        adm.line.Log.onSaved = { path, rawBytes, packedBytes ->
            EngineerClient.logger.info(
                "[ec] lossless: saved ${path.fileName} (${packedBytes / 1024} KB packed, ${rawBytes / 1024} KB raw)"
            )
        }
        adm.line.Hypixel.handlers()

        ClientTickEvents.END_CLIENT_TICK.register {
            syncEnabled()
            if (adm.line.Encoder.enabled) adm.line.Log.flush()
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ ->
            if (adm.line.Encoder.enabled) {
                adm.line.Log.end()
                adm.line.Rooms.on = false
            }
        }
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            adm.line.Log.end()
            adm.line.Log.awaitIdle(10_000L)
        }

        syncEnabled()
    }

    fun syncEnabled() {
        val want = ADR.enabled && ADR.sendLosslessLogs
        if (want != adm.line.Encoder.enabled) {
            if (!want) {
                adm.line.Encoder.enabled = false
                adm.line.Log.end()
                adm.line.Rooms.on = false
            } else {
                adm.line.Log.dir = losslessDir
                adm.line.Log.keepRaw = true
                adm.line.Encoder.enabled = true
            }
        }
    }
}
