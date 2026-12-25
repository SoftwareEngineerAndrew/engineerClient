package adm.ec.features.boss

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.ScreenCloseEvent
import adm.ec.events.ScreenEvent
import adm.ec.events.SetSlotEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import adm.ec.utils.sendCommand
import net.minecraft.world.item.Items
import java.util.concurrent.ConcurrentHashMap

object MelodyMessage : Module(
    name = "Melody Message",
    category = Category.FLOOR7,
    description = "Announces Melody terminal opening and progress in party chat.",
) {
    // Exact 5 settings
    private val melodyProgress by BooleanSetting("Melody Progress", true, desc = "Sends party chat updates as Melody progresses (25/50/75/100%).")
    private val melodySendCoords by BooleanSetting("Melody Send Coords", false, desc = "Appends your coordinates to the Melody open message.")
    private val melodyOpen by BooleanSetting("Melody Open", true, desc = "Sends a party chat message when you open a Melody terminal.")
    private val melodyOpenText by StringSetting(
        "Melody Open Text",
        "Melody on me!",
        length = 64,
        desc = "Text sent when opening a Melody terminal.",
    ).withDependency { melodyOpen }
    private val showPlayer by BooleanSetting("Show Player", true, desc = "Shows teammate name when displaying heard Melody progress.")

    private var inMelody = false
    private var lastAnnouncedPercent = 0
    private val playerProgress = ConcurrentHashMap<String, Int>()

    private val PARTY_PROGRESS_RE = Regex("""^Party > (?:\[[^]]*] )?(\w{1,16}): .*?melody.*?(\d{1,3})%""", RegexOption.IGNORE_CASE)

    init {
        on<LevelEvent.Load> { resetAll() }
        on<LevelEvent.Unload> { resetAll() }

        on<ScreenEvent.Open> {
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            val title = screen.title.string.noControlCodes
            if (title.equals("Click the button on time!", ignoreCase = true)) {
                inMelody = true
                lastAnnouncedPercent = 0
                if (melodyOpen) {
                    val base = melodyOpenText.ifBlank { "Melody!" }
                    val msg = if (melodySendCoords) {
                        val p = mc.player
                        if (p != null) "$base (${p.blockX}, ${p.blockY}, ${p.blockZ})" else base
                    } else base
                    sendCommand("pc $msg")
                }
            }
        }

        on<ScreenCloseEvent> {
            if (inMelody) {
                inMelody = false
                lastAnnouncedPercent = 0
            }
        }

        on<SetSlotEvent> {
            if (!inMelody || !melodyProgress) return@on
            if (slot !in 0..44) return@on
            val pct = when (stack.item) {
                Items.DYED_TERRACOTTA.lime() -> when {
                    slot in 16..16 -> 25
                    slot in 25..25 -> 50
                    slot in 34..34 -> 75
                    slot in 43..43 -> 100
                    else -> {
                        val row = slot / 9
                        when (row) {
                            1 -> 25
                            2 -> 50
                            3 -> 75
                            4 -> 100
                            else -> 0
                        }
                    }
                }
                else -> 0
            }
            if (pct > lastAnnouncedPercent) {
                lastAnnouncedPercent = pct
                sendCommand("pc Melody $pct%")
            }
        }

        on<MessageEvent.Chat> {
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            val clean = text.noControlCodes
            PARTY_PROGRESS_RE.find(clean)?.let { m ->
                val sender = m.groupValues[1]
                val pct = m.groupValues[2].toIntOrNull()?.coerceIn(0, 100) ?: return@let
                playerProgress[sender] = maxOf(pct, playerProgress[sender] ?: 0)
                if (showPlayer && !sender.equals(mc.user.name, ignoreCase = true)) {
                    modMessage("§d$sender §7Melody: §e$pct%")
                }
            }
        }

        on<TickEvent.End> {
            if (!DungeonUtils.inBoss || DungeonUtils.getF7Phase() != M7Phases.P3) {
                if (playerProgress.isNotEmpty() || inMelody) resetAll()
            }
        }
    }

    fun getPlayerProgress(): Map<String, Int> = playerProgress

    private fun resetAll() {
        inMelody = false
        lastAnnouncedPercent = 0
        playerProgress.clear()
    }
}
