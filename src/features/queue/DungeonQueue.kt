package adm.features.queue

import adm.kit.Alert
import adm.kit.Feature
import adm.line.Core
import adm.line.Run

object DungeonQueue : Feature("queue") {
    val downtimeReminder by toggle("Downtime reminder", true)
    val autoRequeue by toggle("Auto requeue", false)
    val requeueDelay = numVal("requeueDelay", "Requeue delay (s)", 2.0, 0.5, 10.0, 0.5, visible = true)

    private var downtimeReason: String? = null
    private var endSeenMs = 0L
    private var handledEnd = false

    fun setDowntime(reason: String) {
        downtimeReason = reason.trim().ifEmpty { "downtime" }
        Alert.chat("Downtime set: §e$downtimeReason")
    }

    fun clearDowntime() {
        downtimeReason = null
        Alert.chat("Downtime cleared.")
    }

    init {
        tick {
            if (!Core.inDungeon || !Run.over) {
                endSeenMs = 0L
                handledEnd = false
                return@tick
            }
            if (handledEnd) return@tick
            val now = Core.ms
            if (endSeenMs == 0L) {
                endSeenMs = now
                if (downtimeReminder && downtimeReason != null) {
                    Alert.title("§eDowntime!", "§7$downtimeReason")
                    Alert.chat("Downtime reminder: §e$downtimeReason")
                }
                return@tick
            }
            if (downtimeReason != null) {
                handledEnd = true
                return@tick
            }
            if (autoRequeue && now - endSeenMs >= (requeueDelay.value * 1000.0).toLong()) {
                handledEnd = true
                if (!ecAutoRequeueOn()) {
                    Alert.sendCommand("instancerequeue")
                }
            }
        }
    }

    private fun ecAutoRequeueOn(): Boolean {
        val mod = adm.ec.features.ModuleManager.getModuleByName("dungeon queue") ?: return false
        if (!mod.enabled) return false
        return mod.settings.firstOrNull { it.name == "Auto Requeue" }?.let {
            (it as? adm.ec.settings.impl.BooleanSetting)?.value == true
        } ?: false
    }
}
