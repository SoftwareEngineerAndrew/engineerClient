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
        adm.line.Log.readBackToCore = false
        adm.line.Encoder.async = true
        adm.line.Log.onSaved = { path, rawBytes, packedBytes ->
            EngineerClient.logger.info(
                "[ec] lossless: saved ${path.fileName} (${packedBytes / 1024} KB packed, ${rawBytes / 1024} KB raw)"
            )
            if (ADR.enabled && ADR.sendLosslessLogs) {
                LosslessUploader.uploadAsync(path)
            }
        }
        adm.line.Hypixel.handlers()

        ClientTickEvents.END_CLIENT_TICK.register {
            syncEnabled()
            if (adm.line.Encoder.inDungeon) adm.line.You.pollSensitivity()
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ ->
            if (adm.line.Encoder.enabled) {
                adm.line.Encoder.inDungeon = false
                adm.line.AsyncEncoder.enqueueEndRun()
            }
        }
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            adm.line.Encoder.inDungeon = false
            adm.line.AsyncEncoder.enqueueEndRun()
            adm.line.AsyncEncoder.awaitIdle(10_000L)
            adm.line.Log.awaitIdle(10_000L)
        }

        syncEnabled()
    }

    fun syncEnabled() {
        val want = ADR.enabled && ADR.sendLosslessLogs
        if (want != adm.line.Encoder.enabled) {
            if (!want) {
                adm.line.Encoder.enabled = false
                adm.line.Encoder.inDungeon = false
                adm.line.AsyncEncoder.enqueueEndRun()
            } else {
                adm.line.Log.dir = losslessDir
                adm.line.Log.keepRaw = true
                adm.line.Log.readBackToCore = false
                adm.line.Encoder.async = true
                adm.line.AsyncEncoder.requestWarmUp()
                adm.line.Encoder.captureEnvSnapshot()?.let(adm.line.AsyncEncoder::enqueueEnv)
                adm.line.Encoder.enabled = true
                LosslessUploader.scheduleCatchUp(losslessDir)
            }
        }
    }
}
