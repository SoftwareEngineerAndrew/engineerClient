package adm.ec.features.player

import adm.ec.events.MessageEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.customData
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import com.google.gson.JsonParser
import net.minecraft.world.item.ItemStack

/**
 * Displays pet candy counts on items/tooltips and tracks the last autopet equipped.
 */
object PetDisplay : Module(
    name = "PetDisplay",
    category = Category.SKYBLOCK,
    description = "Shows pet candy usage on items and tooltips and displays autopet rule level/name updates.",
) {
    val candyOnItem by BooleanSetting("Candy On Item", true, desc = "Show the number of pet candies used directly on pet item slots.")
    val candyInTooltip by BooleanSetting("Candy In Tooltip", true, desc = "Include a clean pet candy count line in pet tooltips.")
    val autopetLevel by BooleanSetting("Autopet Level", true, desc = "Announce the pet level and name when Autopet equips a pet.")
    val autopetOnlyInDungeons by BooleanSetting("Autopet Only In Dungeons", false, desc = "Limit Autopet level alerts to inside Catacombs dungeons.")
    val lastPetSetting = registerSetting(StringSetting("Last Pet", "", length = 64, desc = "Most recently equipped pet name tracked from Autopet messages."))
    var lastPet: String
        get() = lastPetSetting.value
        set(v) { lastPetSetting.value = v }

    private val AUTOPET_RE = Regex("Autopet equipped your \\[Lvl (\\d+)]\\s+([^!]+)!.*", RegexOption.IGNORE_CASE)

    var lastPetLevel: Int = 0
        private set

    init {
        on<MessageEvent.Chat> {
            val clean = text.noControlCodes.trim()
            val match = AUTOPET_RE.matchEntire(clean) ?: return@on
            val level = match.groupValues[1].toIntOrNull() ?: 0
            val petName = match.groupValues[2].trim()
            lastPetLevel = level
            lastPetSetting.value = petName
            if (autopetLevel && (!autopetOnlyInDungeons || DungeonUtils.inDungeons)) {
                modMessage("§7Pet: §e[Lvl $level] §b$petName")
            }
        }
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
    fun countText(stack: ItemStack, fallback: String): String {
        if (!enabled || !candyOnItem) return fallback
        val used = getCandyUsed(stack) ?: return fallback
        return if (used > 0) "§d$used" else fallback
    }

    /** Returns a formatted tooltip line for pet candy count, or null if not applicable. */
    fun tooltipCandyLine(stack: ItemStack): String? {
        if (!enabled || !candyInTooltip) return null
        val used = getCandyUsed(stack) ?: return null
        return "§7Pet Candy Used: §d$used§7/10"
    }
}
