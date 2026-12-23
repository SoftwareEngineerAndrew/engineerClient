package adm.features.splits

import adm.kit.Settings
import java.nio.file.Files
import java.nio.file.Path

object Imports {
    class Found(val floor: String, val row: String, val seconds: Double, val flagged: Boolean)
    class Result(val found: List<Found>, val sources: List<String>) {
        fun best(floor: String, row: String) = found.firstOrNull { it.floor == floor && it.row == row }
    }

    private val odinKeys = mapOf(
        "Blood Open" to "open", "Blood Clear" to "blood", "Portal" to "portal",
        "Boss Entry" to "enter", "Maxor" to "maxor", "Storm" to "storm",
        "Terminals" to "terms", "Goldor" to "goldor", "Necron" to "necron",
        "Dragons" to "dragons", "Boss" to "boss",
    )

    private fun mcDir(): Path = Settings.configDir.parent ?: Path.of(".")

    fun scan(): Result {
        val found = LinkedHashMap<Pair<String, String>, Found>()
        val sources = mutableListOf<String>()
        val cfg = Settings.configDir

        fun put(floor: String, row: String, sec: Double) {
            if (sec <= 0.0 || sec > 3600.0) return
            val defBest = Defaults.best(floor, row)
            val flagged = defBest != null && sec < defBest * 0.75
            val key = floor to row
            val prev = found[key]
            if (prev == null || sec < prev.seconds) found[key] = Found(floor, row, sec, flagged)
        }

        // Odin / OdinClient personal bests JSON (best effort regex scan, zero schema brittleness)
        val odinPaths = listOf(
            cfg.resolve("odin/personal-bests.json"),
            cfg.resolve("OdinClient/personal-bests.json"),
            cfg.resolve("odin/odin-config.json"),
        )
        for (p in odinPaths) {
            if (!Files.isRegularFile(p)) continue
            val text = runCatching { Files.readString(p) }.getOrNull() ?: continue
            var any = false
            for (f in Grades.floors) {
                val idx = text.indexOf("\"$f\"")
                if (idx < 0) continue
                val slice = text.substring(idx, minOf(text.length, idx + 1200))
                for ((k, row) in odinKeys) {
                    val m = Regex("\"${Regex.escape(k)}\"\\s*:\\s*(\\d+(?:\\.\\d+)?)").find(slice) ?: continue
                    val v = m.groupValues[1].toDoubleOrNull() ?: continue
                    put(f, row, if (v > 1000.0) v / 1000.0 else v)
                    any = true
                }
            }
            if (any) sources += p.fileName.toString()
        }

        // Devonian / Skytils / ChatTriggers personal bests if present
        val extra = listOf(
            cfg.resolve("devonian/splits.json"),
            mcDir().resolve("config/ChatTriggers/modules/Bloom/data/personalBests.json"),
        )
        for (p in extra) {
            if (!Files.isRegularFile(p)) continue
            val text = runCatching { Files.readString(p) }.getOrNull() ?: continue
            var any = false
            for (f in Grades.floors) {
                val idx = text.indexOf("\"$f\"")
                if (idx < 0) continue
                val slice = text.substring(idx, minOf(text.length, idx + 1200))
                for ((k, row) in odinKeys) {
                    val m = Regex("\"${Regex.escape(k)}\"\\s*:\\s*(\\d+(?:\\.\\d+)?)").find(slice) ?: continue
                    val v = m.groupValues[1].toDoubleOrNull() ?: continue
                    put(f, row, if (v > 1000.0) v / 1000.0 else v)
                    any = true
                }
            }
            if (any) sources += p.fileName.toString()
        }

        return Result(found.values.toList(), sources)
    }

    fun apply(result: Result, includeFlagged: Boolean) {
        for (f in result.found) {
            if (f.flagged && !includeFlagged) continue
            History.importBest(f.floor, f.row, f.seconds)
        }
        History.save()
    }
}
