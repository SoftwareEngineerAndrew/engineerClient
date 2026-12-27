package adm.ec.features.player

import adm.ec.events.MessageEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Colors
import adm.ec.utils.customData
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import adm.ec.utils.playSoundAtPlayer
import adm.ec.utils.render.textDim
import com.engineerclient.gui.SlotPlan
import com.google.gson.JsonParser
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.sounds.SoundEvents
import net.minecraft.util.Unit as McUnit
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import java.util.Optional

/**
 * Displays active pet HUD, Autopet rule popup HUD, and pet candy counts on items and tooltips.
 */
object PetDisplay : Module(
    name = "PetDisplay",
    category = Category.SKYBLOCK,
    description = "Shows current pet HUD, Autopet rule popup HUD, and pet candy usage on items and tooltips.",
) {
    val candyOnItem by BooleanSetting("Candy On Item", true, desc = "Show the number of pet candies used directly on pet item slots.")
    val candyInTooltip by BooleanSetting("Candy In Tooltip", true, desc = "Include a clean pet candy count line in pet tooltips.")
    val autopetLevel by BooleanSetting("Autopet Chat Message", false, desc = "Echo the equipped pet level and name in chat when Autopet triggers.")
    val autopetSound by BooleanSetting("Autopet Sound", true, desc = "Play a chime when an Autopet rule equips a pet.")
    val autopetDuration by NumberSetting("Autopet Popup Duration", 2500, 500..6000, 100, unit = "ms", desc = "How long the Autopet rule popup stays on screen.")
    val autopetOnlyInDungeons by BooleanSetting("Autopet Only In Dungeons", false, desc = "Limit Autopet popups and alerts to inside Catacombs dungeons.")
    val lastPetSetting = registerSetting(StringSetting("Last Pet", "", length = 96, desc = "Most recently equipped pet tracked from Autopet/summon messages."))
    var lastPet: String
        get() = lastPetSetting.value
        set(v) { lastPetSetting.value = v }

    internal val AUTOPET_RE = Regex("""Autopet equipped your (\[Lvl (\d+)]\s+([^!]+))!.*""", RegexOption.IGNORE_CASE)
    private val SUMMON_RE = Regex("""^You summoned your (.+)!$""", RegexOption.IGNORE_CASE)
    private val DESPAWN_RE = Regex("""^You despawned your (.+)!$""", RegexOption.IGNORE_CASE)

    var lastPetLevel: Int = 0
        private set

    @Volatile private var popupText: String = ""
    @Volatile private var popupUntilMs: Long = 0L

    internal val currentPetHud by HUD("Current Pet", desc = "Displays your currently equipped pet.", toggleable = true, x = 10, y = 110, scale = 1f) { example ->
        val display = if (example) "§7[Lvl 200] §6Golden Dragon" else lastPetSetting.value
        if (display.isEmpty()) 0 to 0 else textDim(display, 0, 0, Colors.WHITE)
    }.withStateHash {
        val s = lastPetSetting.value
        if (s.isEmpty()) 0L else s.hashCode().toLong() or 1L
    }

    internal val autopetHud by HUD("Autopet Popup", desc = "Shows a temporary on-screen popup whenever an Autopet rule equips a pet.", toggleable = true, x = 400, y = 150, scale = 2f) { example ->
        val text = if (example) {
            "§7[Lvl 200] §6Golden Dragon"
        } else {
            if (System.currentTimeMillis() < popupUntilMs) popupText else ""
        }
        if (text.isEmpty()) 0 to 0 else textDim(text, 0, 0, Colors.WHITE)
    }.withStateHash {
        if (popupUntilMs <= 0L || popupText.isEmpty()) 0L
        else {
            val now = com.engineerclient.hud.EngineerHudCache.wallMillis()
            if (now >= popupUntilMs) {
                popupText = ""
                popupUntilMs = 0L
                0L
            } else {
                com.engineerclient.hud.EngineerHudCache.mix(popupUntilMs, popupText.hashCode())
            }
        }
    }

    init {
        currentPetHud.enabled = true
        autopetHud.enabled = true
        on<MessageEvent.Chat> {
            val clean = text.noControlCodes.trim()
            if (clean.isEmpty()) return@on

            AUTOPET_RE.find(clean)?.let { match ->
                val level = match.groupValues[2].toIntOrNull() ?: 0
                val plainPetName = match.groupValues[3].trim()
                val formatted = extractFormattedPet(component, match.groupValues[1].trim())
                    ?: "§7[Lvl $level] §b$plainPetName"
                lastPetLevel = level
                lastPetSetting.value = formatted
                if (!autopetOnlyInDungeons || DungeonUtils.inDungeons) {
                    popupText = formatted
                    popupUntilMs = System.currentTimeMillis() + autopetDuration.toLong()
                    if (autopetSound) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 0.8f, 1.5f)
                    if (autopetLevel) modMessage("§7Pet: $formatted")
                }
                io.github.aeterna.gui.HudVersions.dataChanged()
                return@on
            }

            SUMMON_RE.matchEntire(clean)?.let { match ->
                val plainName = match.groupValues[1].trim()
                val formatted = extractFormattedPet(component, plainName) ?: "§b$plainName"
                lastPetSetting.value = formatted
                io.github.aeterna.gui.HudVersions.dataChanged()
                return@on
            }

            if (DESPAWN_RE.matches(clean)) {
                lastPetSetting.value = ""
                lastPetLevel = 0
                io.github.aeterna.gui.HudVersions.dataChanged()
            }
        }

        SlotPlan.register(object : SlotPlan.Provider {
            override val name = "PetDisplayCandy"
            override fun epoch(screen: AbstractContainerScreen<*>): Long =
                if (enabled && candyOnItem) 1L else 0L

            override fun decorate(
                screen: AbstractContainerScreen<*>,
                slot: Slot,
                stack: ItemStack,
                out: SlotPlan.Deco,
            ) {
                if (!enabled || !candyOnItem || stack.isEmpty) return
                val used = getCandyUsed(stack) ?: return
                if (used > 0) out.countText = "§d$used"
            }
        })

        ItemTooltipCallback.EVENT.register { stack, _, _, lines ->
            val line = tooltipCandyLine(stack) ?: return@register
            val plain = line.noControlCodes
            if (lines.none { it.string.noControlCodes == plain }) {
                lines.add(Component.literal(line))
            }
        }
    }

    internal fun toLegacyFormatted(component: Component): String {
        val sb = StringBuilder()
        var lastCode: Char? = null
        component.visit(FormattedText.StyledContentConsumer<McUnit> { style: Style, piece: String ->
            if (piece.isNotEmpty()) {
                val color = style.color
                val code = color?.let { colorToLegacyCode(it.value) }
                if (code != null && code != lastCode) {
                    sb.append('§').append(code)
                    lastCode = code
                }
                if (style.isBold) sb.append("§l")
                sb.append(piece)
            }
            Optional.empty()
        }, Style.EMPTY)
        return sb.toString()
    }

    private fun colorToLegacyCode(rgb: Int): Char? = when (rgb and 0xFFFFFF) {
        0x000000 -> '0'
        0x0000AA -> '1'
        0x00AA00 -> '2'
        0x00AAAA -> '3'
        0xAA0000 -> '4'
        0xAA00AA -> '5'
        0xFFAA00 -> '6'
        0xAAAAAA -> '7'
        0x555555 -> '8'
        0x5555FF -> '9'
        0x55FF55 -> 'a'
        0x55FFFF -> 'b'
        0xFF5555 -> 'c'
        0xFF55FF -> 'd'
        0xFFFF55 -> 'e'
        0xFFFFFF -> 'f'
        else -> null
    }

    private fun extractFormattedPet(component: Component, plainFragment: String): String? {
        val legacy = toLegacyFormatted(component)
        if (legacy.isEmpty() || '§' !in legacy) return null
        val plain = legacy.noControlCodes
        val idx = plain.indexOf(plainFragment, ignoreCase = true)
        if (idx < 0) return null
        val endIdx = idx + plainFragment.length
        val out = StringBuilder()
        var pPos = 0
        var activeColor: String? = null
        var i = 0
        while (i < legacy.length) {
            if (legacy[i] == '§' && i + 1 < legacy.length) {
                val code = legacy.substring(i, i + 2)
                if (pPos < idx) {
                    activeColor = code
                } else if (pPos < endIdx) {
                    out.append(code)
                }
                i += 2
                continue
            }
            if (pPos == idx && activeColor != null && out.isEmpty()) {
                out.append(activeColor)
            }
            if (pPos in idx until endIdx) {
                out.append(legacy[i])
            }
            pPos++
            if (pPos >= endIdx) break
            i++
        }
        return out.toString().trim().takeIf { it.noControlCodes.isNotEmpty() }
    }

    /** Extracts the `candyUsed` count from Skyblock `petInfo` NBT JSON on an ItemStack, if present. */
    fun getCandyUsed(stack: ItemStack): Int? {
        if (stack.isEmpty) return null
        val raw = stack.customData.getString("petInfo").orElse("")
        if (raw.isEmpty()) return null
        return runCatching {
            val obj = JsonParser.parseString(raw).asJsonObject
            obj.get("candyUsed")?.takeIf { it.isJsonPrimitive }?.asInt
        }.getOrNull()
    }

    /** Returns an overlaid stack count string displaying candy count when enabled. */
    fun countText(stack: ItemStack, fallback: String?): String? {
        if (!enabled || !candyOnItem) return fallback
        if (fallback != null) return fallback
        val used = getCandyUsed(stack) ?: return null
        return if (used > 0) "§d$used" else null
    }

    /** Returns a formatted tooltip line for pet candy count, or null if not applicable. */
    fun tooltipCandyLine(stack: ItemStack): String? {
        if (!enabled || !candyInTooltip) return null
        val used = getCandyUsed(stack) ?: return null
        return "§7Pet Candy Used: §d$used§7/10"
    }
}
