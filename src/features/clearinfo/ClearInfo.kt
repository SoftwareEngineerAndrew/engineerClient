package adm.features.clearinfo

import adm.kit.Alert
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.Blessings
import adm.line.Core
import adm.line.DungeonState
import adm.line.Encoder
import adm.line.Run
import adm.line.DungeonScore
import adm.line.TextPlain
import net.minecraft.client.Minecraft
import net.minecraft.sounds.SoundEvents

object ClearInfo : Feature("clearinfo") {
    val scoreHud by toggle("Score HUD", true, moveable = true)
    val blessingsHud by toggle("Blessings HUD", false, moveable = true)
    val romanNumerals by toggle("Roman numerals", true)
    val paulBonus by toggle("Paul +10 bonus", false)
    val scoreTitles by toggle("270/300 titles", true)
    val announce270 by toggle("Announce 270", false)
    val announce300 by toggle("Announce 300", false)

    private var lastTabPollTick = -1

    init {
        DungeonScore.on270 {
            if (!enabled || ecOn("clear info")) return@on270
            if (scoreTitles && Encoder.live) {
                Alert.title("§e270 Score!", "§7S rank reached")
                Alert.sound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.9f, 1.2f)
            }
            if (announce270 && Encoder.live) Alert.sendCommand("pc 270 Score!")
        }
        DungeonScore.on300 {
            if (!enabled || ecOn("clear info")) return@on300
            if (scoreTitles && Encoder.live) {
                Alert.title("§a300 Score!", "§7S+ rank reached")
                Alert.sound(SoundEvents.PLAYER_LEVELUP, 0.9f, 1.2f)
            }
            if (announce300 && Encoder.live) Alert.sendCommand("pc 300 Score!")
        }

        tick {
            DungeonScore.paulBonus = paulBonus
            if (!Encoder.live || !Core.inDungeon) return@tick
            if (Core.tick == lastTabPollTick || Core.tick % 10 != 0) return@tick
            lastTabPollTick = Core.tick
            val conn = Minecraft.getInstance().connection ?: return@tick
            for (info in conn.onlinePlayers) {
                val raw = info.tabListDisplayName?.string ?: continue
                if (raw.isNotEmpty()) DungeonState.readTabLine(TextPlain.strip(raw))
            }
        }

        hudElement(
            id = "score",
            label = "Score",
            phase = HudPhase.CLEAR,
            x = 12,
            y = 140,
            enabledWhen = { scoreHud && !ecOn("clear info") },
            stateHash = {
                if (!Core.inDungeon || Run.over) 0L
                else {
                    var h = 0x9E3779B97F4A7C15UL.toLong()
                    h = HudEngine.mix(h, DungeonScore.version)
                    h = HudEngine.mix(h, DungeonScore.total)
                    h = HudEngine.mix(h, if (paulBonus) 1 else 0)
                    h
                }
            },
        ) { c, example ->
            val tot = if (example) 301 else DungeonScore.total
            val col = when {
                tot >= 300 -> 0xFF55FF55.toInt()
                tot >= 270 -> 0xFFFFFF55.toInt()
                else -> 0xFFFF5555.toInt()
            }
            val line1 = if (example) "Score: 301 (S+)" else {
                val grade = when {
                    tot >= 300 -> "S+"
                    tot >= 270 -> "S"
                    tot >= 230 -> "A"
                    else -> "B"
                }
                "Score: $tot ($grade)"
            }
            val line2 = if (example) "S:100 E:100 Sp:100 B:1" else "S:${DungeonScore.skill} E:${DungeonScore.explore} Sp:${DungeonScore.speed} B:${DungeonScore.bonus}"
            val line3 = if (example) "Crypts:5 Deaths:0 Sec:100%" else "Crypts:${DungeonScore.crypts} Deaths:${DungeonScore.deaths} Sec:${DungeonScore.secretPercent.toInt()}%"
            c.text(line1, 0, 0, col, shadow = true)
            c.text(line2, 0, c.line, 0xFFCCCCCC.toInt(), shadow = true)
            c.text(line3, 0, c.line * 2, 0xFFAAAAAA.toInt(), shadow = true)
            maxOf(c.width(line1), c.width(line2), c.width(line3)) to (c.line * 3)
        }

        hudElement(
            id = "blessings",
            label = "Blessings",
            phase = HudPhase.BOTH,
            x = 12,
            y = 180,
            enabledWhen = { blessingsHud },
            stateHash = {
                if (!Core.inDungeon || (!Blessings.anyActive())) 0L
                else {
                    var h = 0x517CC1B727220A95UL.toLong()
                    h = HudEngine.mix(h, Blessings.version)
                    h = HudEngine.mix(h, if (romanNumerals) 1 else 0)
                    h
                }
            },
        ) { c, example ->
            fun fmt(name: String, lvl: Int): String =
                if (romanNumerals) "$name ${Blessings.roman(lvl)}" else "$name $lvl"

            val lines = if (example) {
                listOf("Power V", "Time IV", "Stone III", "Life II", "Wisdom I")
            } else {
                buildList {
                    if (Blessings.power > 0) add(fmt("Power", Blessings.power))
                    if (Blessings.time > 0) add(fmt("Time", Blessings.time))
                    if (Blessings.stone > 0) add(fmt("Stone", Blessings.stone))
                    if (Blessings.life > 0) add(fmt("Life", Blessings.life))
                    if (Blessings.wisdom > 0) add(fmt("Wisdom", Blessings.wisdom))
                }
            }
            var w = 0
            for ((i, s) in lines.withIndex()) {
                c.text(s, 0, i * c.line, 0xFF88DDFF.toInt(), shadow = true)
                val sw = c.width(s)
                if (sw > w) w = sw
            }
            w to (maxOf(1, lines.size) * c.line)
        }
    }
}
