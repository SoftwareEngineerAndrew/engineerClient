package adm.ec.features.m4

import adm.ec.events.LevelEvent
import adm.ec.events.PacketEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.utils.alert
import adm.ec.utils.noControlCodes
import com.engineerclient.thorn.Thorn
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket

object M4Titles : Module(
    name = "M4 Titles",
    category = Category.BOSS,
    description = "Custom kill, stop, and miss titles for F4/M4 Thorn boss.",
) {
    // Exact 7 settings
    private val hideDefaultTitles by BooleanSetting("Hide Default Titles", true, desc = "Hides vanilla Thorn boss title overlays.")
    private val killTitle by BooleanSetting("Kill Title", true, desc = "Shows a title when spirit mobs should be killed.")
    private val lastKillsTitle by BooleanSetting("Last Kills Title", true, desc = "Shows a title when only a few kills remain for the bear.")
    private val lastKillsAt by NumberSetting("Last Kills At", 3, 1..10, 1, desc = "Remaining kills threshold for the Last Kills title.").withDependency { lastKillsTitle }
    private val stopTitle by BooleanSetting("Stop Title", true, desc = "Shows a STOP title when kills are being held/voided.")
    private val missTitle by BooleanSetting("Miss Title", true, desc = "Shows a title when a Spirit Bow shot misses Thorn.")
    private val titleTime by NumberSetting("Title Time", 1.5f, 0.5..5.0, 0.1, unit = "s", desc = "Duration each custom M4 title stays on screen.")

    private var lastHolding = false
    private var lastMisses = 0
    private var lastRemainingAlert = -1
    private var wasAliveOrSpawning = false

    init {
        M4State.ensureInstalled()

        on<LevelEvent.Load> { resetFlags() }
        on<LevelEvent.Unload> { resetFlags() }

        onReceive<ClientboundSetTitleTextPacket> {
            if (hideDefaultTitles && M4State.inF4Boss && isThornDefaultTitle(text.string.noControlCodes)) {
                it.cancel()
            }
        }

        onReceive<ClientboundSetSubtitleTextPacket> {
            if (hideDefaultTitles && M4State.inF4Boss && isThornDefaultTitle(text.string.noControlCodes)) {
                it.cancel()
            }
        }

        on<TickEvent.End> {
            if (!M4State.inF4Boss) {
                resetFlags()
                return@on
            }
            val stayTicks = (titleTime * 20f).toInt().coerceAtLeast(10)

            val misses = Thorn.misses
            if (misses > lastMisses) {
                lastMisses = misses
                if (missTitle) {
                    alert("§cMISSED!", "§7Shoot again", fadeIn = 2, stay = stayTicks, fadeOut = 6)
                }
            }

            val holding = Thorn.voids
            if (holding && !lastHolding) {
                if (stopTitle) {
                    alert("§cSTOP!", "§7Hold kills for bear", fadeIn = 2, stay = stayTicks, fadeOut = 6)
                }
            } else if (!holding && lastHolding && wasAliveOrSpawning) {
                if (killTitle) {
                    alert("§aKILL!", "§7Spawn next bear", fadeIn = 2, stay = stayTicks, fadeOut = 6)
                }
                lastRemainingAlert = -1
            }
            lastHolding = holding
            wasAliveOrSpawning = Thorn.holding

            if (!holding && lastKillsTitle) {
                val remaining = (Thorn.lamps - Thorn.lit).coerceAtLeast(0)
                if (remaining in 1..lastKillsAt && remaining != lastRemainingAlert) {
                    lastRemainingAlert = remaining
                    alert("§e$remaining LEFT", "§7Last kills", fadeIn = 1, stay = (stayTicks / 2).coerceAtLeast(8), fadeOut = 4)
                } else if (remaining == 0 || remaining > lastKillsAt) {
                    lastRemainingAlert = -1
                }
            }
        }
    }

    private fun isThornDefaultTitle(clean: String): Boolean =
        clean.contains("Thorn", ignoreCase = true) ||
            clean.contains("Spirit", ignoreCase = true) ||
            clean.contains("stunned", ignoreCase = true) ||
            clean.contains("hit", ignoreCase = true)

    private fun resetFlags() {
        lastHolding = false
        lastMisses = 0
        lastRemainingAlert = -1
        wasAliveOrSpawning = false
    }
}
