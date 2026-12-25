package adm.ec.features.player

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.PacketEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.events.core.onSend
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.M7Phases
import adm.ec.utils.alert
import adm.ec.utils.itemId
import adm.ec.utils.loreString
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import adm.ec.utils.sendCommand
import adm.ec.utils.toFixed
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.animal.wolf.WolfSoundVariants
import kotlin.math.roundToInt

/**
 * Tracks Ragnarock Axe cast/cancel events, computes strength gained, and optional M7 dragon spawn timing.
 */
object Ragnarock : Module(
    name = "Ragnarock",
    category = Category.SKYBLOCK,
    description = "Alerts on Ragnarock Axe cast/cancel, calculates strength gained, and times M7 dragon spawns.",
) {
    val castAlert by BooleanSetting("Cast alert", true, desc = "Display a title alert when Ragnarock Axe begins casting.")
    val cancelAlert by BooleanSetting("Cancel alert", true, desc = "Display a warning alert if Ragnarock Axe casting is cancelled.")
    val strengthGained by BooleanSetting("Strength gained", true, desc = "Show the estimated bonus strength granted by the cast.")
    val announceStrength by BooleanSetting("Announce strength", false, desc = "Send the gained strength amount in party chat.")
        .withDependency { strengthGained }
    val ragInDragonSpawn by BooleanSetting("Rag in dragon spawn", false, desc = "Show a reminder when entering M7 Phase 5 dragon spawn.")
    val timerPrefix by StringSetting("Timer Prefix", "Rag:", length = 24, desc = "Prefix displayed before Ragnarock timer/alert messages.")

    private val STRENGTH_RE = Regex("Strength:\\s*\\+([\\d,.]+)", RegexOption.IGNORE_CASE)

    @Volatile private var castEndMs = 0L
    @Volatile private var activeBuffEndMs = 0L
    @Volatile private var lastStrengthGain = 0
    @Volatile private var dragReminded = false

    init {
        onSend<ServerboundUseItemPacket> { _: PacketEvent.Send ->
            if (hand != InteractionHand.MAIN_HAND) return@onSend
            val player = mc.player ?: return@onSend
            val stack = player.mainHandItem
            if (!isRagnarock(stack)) return@onSend
            val now = System.currentTimeMillis()
            castEndMs = now + 3_000L
            lastStrengthGain = estimateStrengthGain(stack)
            if (castAlert) {
                alert("§6$timerPrefix CASTING", "§e3.0s", fadeIn = 2, stay = 25, fadeOut = 5)
            }
        }

        onReceive<ClientboundSoundPacket> { _: PacketEvent.Receive ->
            val s = sound.value()
            val wolfDeath = SoundEvents.WOLF_SOUNDS[WolfSoundVariants.SoundSet.CLASSIC]?.adultSounds()?.deathSound()?.value()
            if (s == wolfDeath && System.currentTimeMillis() <= castEndMs) {
                castEndMs = 0L
                lastStrengthGain = 0
                if (cancelAlert) {
                    alert("§c$timerPrefix CANCELLED", "", fadeIn = 2, stay = 30, fadeOut = 5)
                    modMessage("§c$timerPrefix Cast was cancelled!")
                }
            }
        }

        on<MessageEvent.Chat> {
            val clean = text.noControlCodes
            if (isPlayerChatLine(clean)) return@on
            if (clean.contains("Ragnarock was cancelled", ignoreCase = true)) {
                castEndMs = 0L
                lastStrengthGain = 0
                if (cancelAlert) {
                    alert("§c$timerPrefix CANCELLED", "", fadeIn = 2, stay = 30, fadeOut = 5)
                    modMessage("§c$timerPrefix Cast was cancelled!")
                }
            } else if (castEndMs > 0L && clean.contains("Ragnarock", ignoreCase = true) && clean.contains("Strength", ignoreCase = true)) {
                finishCast()
            }
        }

        on<TickEvent.End> {
            val now = System.currentTimeMillis()
            if (castEndMs > 0L && now >= castEndMs) {
                finishCast()
            }
            if (ragInDragonSpawn && DungeonUtils.inBoss && DungeonUtils.getF7Phase() == M7Phases.P5) {
                if (!dragReminded) {
                    dragReminded = true
                    alert("§d$timerPrefix P5 RAG!", "§7Dragon spawn phase", fadeIn = 2, stay = 40, fadeOut = 8)
                }
            } else {
                dragReminded = false
            }
        }

        on<LevelEvent.Load> {
            castEndMs = 0L
            activeBuffEndMs = 0L
            lastStrengthGain = 0
            dragReminded = false
        }
        on<LevelEvent.Unload> {
            castEndMs = 0L
            activeBuffEndMs = 0L
            lastStrengthGain = 0
            dragReminded = false
        }
    }

    private fun isPlayerChatLine(line: String): Boolean {
        val trimmed = line.trimStart()
        return trimmed.startsWith("Party >", ignoreCase = true) ||
            trimmed.startsWith("Guild >", ignoreCase = true) ||
            trimmed.startsWith("Co-op >", ignoreCase = true) ||
            trimmed.startsWith("Officer >", ignoreCase = true) ||
            trimmed.startsWith("From ", ignoreCase = true) ||
            trimmed.startsWith("To ", ignoreCase = true)
    }

    private fun finishCast() {
        castEndMs = 0L
        activeBuffEndMs = System.currentTimeMillis() + 10_000L
        val gain = lastStrengthGain
        lastStrengthGain = 0
        if (gain > 0 && strengthGained) {
            modMessage("§a$timerPrefix +$gain Strength (10.0s)")
            if (announceStrength) {
                sendCommand("pc $timerPrefix +$gain Strength!")
            }
        }
    }

    private fun isRagnarock(stack: net.minecraft.world.item.ItemStack): Boolean {
        if (stack.isEmpty) return false
        if (stack.itemId == "RAGNAROCK_AXE") return true
        return stack.hoverName.string.noControlCodes.contains("Ragnarock", ignoreCase = true)
    }

    private fun estimateStrengthGain(stack: net.minecraft.world.item.ItemStack): Int {
        for (line in stack.loreString) {
            val clean = line.noControlCodes
            STRENGTH_RE.find(clean)?.let {
                val base = it.groupValues[1].replace(",", "").toDoubleOrNull() ?: return@let
                return (base * 1.5).roundToInt()
            }
        }
        return 0
    }

    /** Remaining active buff duration in seconds, formatted for display. */
    fun remainingBuffText(): String {
        val rem = (activeBuffEndMs - System.currentTimeMillis()).coerceAtLeast(0L)
        return if (rem > 0L) "$timerPrefix ${(rem / 1000.0).toFixed(1)}s" else ""
    }
}
