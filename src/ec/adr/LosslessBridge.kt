package com.engineerclient.adr

import adm.ec.settings.RenderableSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.features.ModuleManager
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
        adm.line.Encoder.hideChat = UploadPacker::losslessHides
        adm.line.RunManifest.settingsSupplier = ::collectEnabledSettings
        adm.line.Log.onSaved = { path, payload ->
            EngineerClient.logger.info(
                "[ec] lossless: saved ${path.fileName} (${(payload.packed_bytes ?: 0L) / 1024} KB packed, ${payload.raw_bytes / 1024} KB raw)"
            )
            if (ADR.enabled && ADR.sendLosslessLogs) {
                LosslessUploader.uploadAsync(path)
            }
        }
        adm.line.Hypixel.handlers()

        ClientTickEvents.END_CLIENT_TICK.register {
            EngineerClient.safely("lossless tick") {
                syncEnabled()
                if (adm.line.Encoder.inDungeon) adm.line.You.pollSensitivity()
            }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ ->
            if (adm.line.Encoder.enabled) {
                adm.line.Encoder.inDungeon = false
                adm.line.AsyncEncoder.enqueueEndRun()
            }
        }
        // the run is saved raw; the next launch packs and uploads it, so closing waits for a file write, not a pack
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            adm.line.Encoder.inDungeon = false
            adm.line.AsyncEncoder.enqueueEndRun(pack = false)
            val until = System.currentTimeMillis() + 5_000L
            adm.line.AsyncEncoder.awaitIdle(5_000L)
            adm.line.Log.awaitIdle((until - System.currentTimeMillis()).coerceAtLeast(0L))
        }

        syncEnabled()
        LosslessUploader.scheduleUpkeep(losslessDir)
    }

    // Collects only enabled EngineerClient modules and their non-hidden safe settings (enabled booleans, numbers, selectors).
    // No strings, tokens, keybinds, HUD layouts, MC video settings, or external mod lists are included.
    private fun collectEnabledSettings(): Map<String, Map<String, Any>> {
        val out = LinkedHashMap<String, Map<String, Any>>()
        for (m in ModuleManager.modules.sortedBy { it.name }) {
            if (!m.enabled) continue
            val map = LinkedHashMap<String, Any>()
            for (s in m.settings) {
                if ((s as? RenderableSetting<*>)?.hidden == true) continue
                when (s) {
                    is BooleanSetting -> if (s.value) map[s.name] = true
                    is NumberSetting<*> -> {
                        val d = s.value.toDouble()
                        if (d.isFinite()) map[s.name] = s.value
                    }
                    is SelectorSetting<*> -> map[s.name] = s.value.name
                    else -> {}
                }
            }
            out[m.name] = map
        }
        return out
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
