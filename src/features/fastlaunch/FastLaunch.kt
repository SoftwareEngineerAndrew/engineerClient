package adm.features.fastlaunch

import adm.kit.Alert
import adm.kit.Feature
import adm.line.Login

object FastLaunch : Feature("fastlaunch") {
    val logTimings by toggle("Track launch timings", true)

    var initMs = 0L; private set
    var firstTickMs = 0L; private set
    var firstWorldMs = 0L; private set

    fun markInit() {
        if (initMs == 0L) initMs = System.currentTimeMillis()
    }

    fun report() {
        val tickDt = if (firstTickMs > initMs && initMs > 0) "${firstTickMs - initMs}ms" else "pending"
        val worldDt = if (firstWorldMs > initMs && initMs > 0) "${firstWorldMs - initMs}ms" else "pending"
        Alert.chat("Launch timings: first tick=§e$tickDt §7| first world=§e$worldDt")
    }

    init {
        tick {
            if (firstTickMs == 0L) firstTickMs = System.currentTimeMillis()
        }
        on<Login> {
            if (firstWorldMs == 0L) firstWorldMs = System.currentTimeMillis()
        }
    }
}
