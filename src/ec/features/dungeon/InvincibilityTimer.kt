package adm.ec.features.dungeon

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.StringSelectorSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.ec.utils.noControlCodes
import adm.ec.utils.sendCommand
import adm.ec.utils.setTitle
import adm.ec.utils.toFixed
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import java.util.concurrent.ConcurrentHashMap

object InvincibilityTimer : Module(
    name = "Invincibility Timer",
    category = Category.DUNGEON,
    description = "Tracks Spirit Mask, Bonzo's Mask, and Phoenix Pet invincibility procs and cooldowns.",
) {
    private val invincibilityAlert = +BooleanSetting("Invincibility Alert", true, desc = "Shows a title when an invincibility item activates.")
    private val announceInvincibility = +BooleanSetting("Announce Invincibility", true, desc = "Sends a party chat message when a mask or Phoenix procs.")
    private val readyAlert = +BooleanSetting("Ready Alert", true, desc = "Alerts you when an invincibility cooldown finishes.")
    private val onlyInDungeons = +BooleanSetting("Only In Dungeons", true, desc = "Restricts HUD and alerts to dungeon runs.")

    private val displayedItemsGroup = +DropdownSetting("Displayed Items", default = true, desc = "Choose which invincibility items appear on the HUD.")
    private val showSpiritMask = +BooleanSetting("Show Spirit Mask", true, desc = "Tracks Spirit Mask cooldown.").withDependency { displayedItemsGroup.value }
    private val showBonzoMask = +BooleanSetting("Show Bonzo Mask", true, desc = "Tracks Bonzo's Mask cooldown.").withDependency { displayedItemsGroup.value }
    private val showPhoenixPet = +BooleanSetting("Show Phoenix Pet", true, desc = "Tracks Phoenix Pet cooldown.").withDependency { displayedItemsGroup.value }
    private val showMode = +StringSelectorSetting(
        "Show",
        "Always",
        listOf("Always", "On Cooldown", "In Boss"),
        desc = "Controls when the invincibility HUD is displayed.",
    ).withDependency { displayedItemsGroup.value }
    private val equippedMask = +BooleanSetting("Equipped Mask", true, desc = "Highlights whichever mask is currently worn on your helmet slot.").withDependency { displayedItemsGroup.value }

    private val cooldownOnItemGroup = +DropdownSetting("Cooldown On Item", default = false, desc = "Settings for displaying cooldown overlays on item slots.")
    private val showOnItem = +BooleanSetting("Show on Item", false, desc = "Draws cooldown info over mask items in inventories.").withDependency { cooldownOnItemGroup.value }
    private val displayAsDurability = +BooleanSetting("Display As Durability", false, desc = "Uses a durability-style bar to show remaining cooldown.").withDependency { cooldownOnItemGroup.value && showOnItem.value }
    private val cooldownColor = +ColorSetting("Cooldown Color", Colors.MINECRAFT_RED, allowAlpha = true, desc = "Color used for active cooldown indicators.").withDependency { cooldownOnItemGroup.value && showOnItem.value }

    enum class ProcType(val label: String, val cooldownMs: Long, val defaultItemIds: Set<String>) {
        SPIRIT_MASK("Spirit Mask", 30_000L, setOf("SPIRIT_MASK")),
        BONZO_MASK("Bonzo's Mask", 180_000L, setOf("BONZO_MASK", "STARRED_BONZO_MASK")),
        PHOENIX("Phoenix Pet", 60_000L, emptySet()),
    }

    private val cooldownEndsAt = ConcurrentHashMap<ProcType, Long>()
    private val alertedReady: MutableSet<ProcType> = ConcurrentHashMap.newKeySet()
    private val hudFeature = object : Feature("ec_invincibility_timer_hud", enabled) {}

    init {
        onToggle { hudFeature.enabled = it }

        val hud = HudElement(
            feature = hudFeature,
            id = "invincibility_timer",
            label = "Invincibility Timer",
            phase = HudPhase.BOTH,
            defaultX = 10,
            defaultY = 230,
            defaultScale = 1f,
            bossPhase = BossPhase.ALL,
            enabledWhen = { enabled },
            stateHash = { hudHash() },
            bake = { canvas, example ->
                val entries = visibleEntries(example)
                if (entries.isEmpty()) return@HudElement 0 to 0
                val lineH = canvas.line + 2
                var maxW = 0
                var y = 0
                for ((label, col) in entries) {
                    val w = canvas.width(label)
                    if (w > maxW) maxW = w
                    canvas.text(label, 0, y, col.rgba)
                    y += lineH
                }
                maxW to y
            },
        )
        runCatching { HudEngine.register(hud) }

        on<LevelEvent.Load> {
            cooldownEndsAt.clear()
            alertedReady.clear()
        }
        on<LevelEvent.Unload> {
            cooldownEndsAt.clear()
            alertedReady.clear()
        }

        on<TickEvent.End> {
            if (!readyAlert.value || cooldownEndsAt.isEmpty()) return@on
            val now = System.currentTimeMillis()
            for ((proc, end) in cooldownEndsAt) {
                if (now >= end && alertedReady.add(proc)) {
                    setTitle("§a${proc.label}", "§fReady!", fadeIn = 2, stay = 20, fadeOut = 5)
                }
            }
        }

        on<MessageEvent> {
            if (onlyInDungeons.value && !DungeonUtils.inDungeons) return@on
            val clean = text.noControlCodes.trim()
            val proc = when {
                clean.contains("Second Wind Activated! Your Spirit Mask saved your life!", ignoreCase = true) -> ProcType.SPIRIT_MASK
                clean.contains("Bonzo's Mask saved your life!", ignoreCase = true) -> ProcType.BONZO_MASK
                clean.contains("Your Phoenix Pet saved you from certain death!", ignoreCase = true) -> ProcType.PHOENIX
                else -> return@on
            }
            triggerProc(proc)
        }
    }

    fun triggerProc(proc: ProcType) {
        val now = System.currentTimeMillis()
        cooldownEndsAt[proc] = now + proc.cooldownMs
        alertedReady.remove(proc)
        if (invincibilityAlert.value) {
            setTitle("§c${proc.label}", "§ePROCCED!", fadeIn = 2, stay = 30, fadeOut = 6)
        }
        if (announceInvincibility.value) {
            sendCommand("pc ${proc.label} Procced!")
        }
    }

    fun remainingSeconds(proc: ProcType): Double {
        val end = cooldownEndsAt[proc] ?: return 0.0
        val rem = end - System.currentTimeMillis()
        if (rem <= 0L) {
            if (readyAlert.value && alertedReady.add(proc)) {
                setTitle("§a${proc.label}", "§fReady!", fadeIn = 2, stay = 20, fadeOut = 5)
            }
            return 0.0
        }
        return rem / 1000.0
    }

    fun cooldownFraction(stack: ItemStack): Float {
        if (!showOnItem.value) return 0f
        val id = stack.itemId
        val proc = ProcType.entries.firstOrNull { id in it.defaultItemIds } ?: return 0f
        val rem = remainingSeconds(proc)
        if (rem <= 0.0) return 0f
        return (rem * 1000.0 / proc.cooldownMs.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun isWearingMask(): Boolean {
        val helmet = mc.player?.getItemBySlot(EquipmentSlot.HEAD) ?: return false
        val id = helmet.itemId
        return id in ProcType.SPIRIT_MASK.defaultItemIds || id in ProcType.BONZO_MASK.defaultItemIds
    }

    private fun shouldDisplayHud(): Boolean {
        if (onlyInDungeons.value && !DungeonUtils.inDungeons) return false
        if (showMode.value == "In Boss" && !DungeonUtils.inBoss) return false
        return true
    }

    private fun visibleEntries(example: Boolean): List<Pair<String, Color>> {
        val helmetId = if (equippedMask.value) mc.player?.getItemBySlot(EquipmentSlot.HEAD)?.itemId.orEmpty() else ""
        val out = ArrayList<Pair<String, Color>>(3)
        fun add(on: Boolean, proc: ProcType, sampleSec: Double) {
            if (!on) return
            val rem = if (example) sampleSec else remainingSeconds(proc)
            if (!example && showMode.value == "On Cooldown" && rem <= 0.0) return
            val worn = equippedMask.value && helmetId in proc.defaultItemIds
            val prefix = if (worn) "§e★ " else ""
            val text = if (rem > 0.0) "$prefix${proc.label}: ${rem.toFixed(1)}s" else "$prefix${proc.label}: READY"
            val col = if (rem > 0.0) cooldownColor.value else Colors.MINECRAFT_GREEN
            out.add(text to col)
        }
        add(showSpiritMask.value, ProcType.SPIRIT_MASK, 14.2)
        add(showBonzoMask.value, ProcType.BONZO_MASK, 0.0)
        add(showPhoenixPet.value, ProcType.PHOENIX, 41.5)
        return out
    }

    private fun hudHash(): Long {
        if (!enabled || !shouldDisplayHud()) return 0L
        val items = visibleEntries(false)
        if (items.isEmpty()) return 0L
        var h = 17L
        for ((text, col) in items) {
            h = h * 31L + text.hashCode()
            h = h * 31L + col.rgba
        }
        return h
    }

    fun wearingMask(): Boolean {
        val helmetId = mc.player?.getItemBySlot(EquipmentSlot.HEAD)?.itemId.orEmpty()
        return helmetId in ProcType.BONZO_MASK.defaultItemIds || helmetId in ProcType.SPIRIT_MASK.defaultItemIds
    }

    fun resetTimers() {
        cooldownEndsAt.clear()
        alertedReady.clear()
    }

    fun usesItemOverlay(): Boolean = showOnItem.value
    fun usesDurabilityStyle(): Boolean = displayAsDurability.value
    fun itemCooldownColor(): Color = cooldownColor.value
}
