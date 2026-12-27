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
import adm.ec.utils.lore
import adm.ec.utils.noControlCodes
import adm.ec.utils.playSoundAtPlayer
import adm.ec.utils.sendCommand
import adm.ec.utils.setTitle
import adm.ec.utils.toFixed
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import com.engineerclient.gui.SlotPlan
import com.engineerclient.misc.MasksUsed
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import java.util.concurrent.ConcurrentHashMap

object InvincibilityTimer : Module(
    name = "Invincibility Timer",
    category = Category.DUNGEON,
    description = "Tracks Spirit Mask, Bonzo's Mask, and Phoenix Pet invincibility procs and cooldowns.",
) {
    private val invincibilityAlert = +BooleanSetting("Invincibility Alert", true, desc = "Shows a title and plays a sound when an invincibility item activates.")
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
        SPIRIT_MASK("Spirit Mask", 30_000L, setOf("SPIRIT_MASK", "STARRED_SPIRIT_MASK")),
        BONZO_MASK("Bonzo's Mask", 180_000L, setOf("BONZO_MASK", "STARRED_BONZO_MASK")),
        PHOENIX("Phoenix Pet", 60_000L, emptySet()),
    }

    private const val ACTIVE_DURATION_MS = 3_000L
    private const val COOLDOWN_PREFIX = "Cooldown: "

    private val SPIRIT_RE = Regex("""^Second Wind Activated!\s*Your\s+(?:[^\n:]{1,24}\s+)?Spirit Mask\s+saved your life!$""", RegexOption.IGNORE_CASE)
    private val BONZO_RE = Regex("""^Your\s+(?:[^\n:]{1,24}\s+)?Bonzo's Mask\s+saved your life!$""", RegexOption.IGNORE_CASE)
    private val PHOENIX_RE = Regex("""^Your\s+(?:[^\n:]{1,24}\s+)?Phoenix Pet\s+saved you from certain death!$""", RegexOption.IGNORE_CASE)

    private val savedEndsAt = ConcurrentHashMap<ProcType, Long>()
    private val cooldownEndsAt = ConcurrentHashMap<ProcType, Long>()
    private val alertedReady: MutableSet<ProcType> = ConcurrentHashMap.newKeySet()
    private val hudFeature = object : Feature("ec_invincibility_timer_hud", enabled) {}

    // Test seam to observe alerts without a live Minecraft HUD instance.
    internal var alertHookForTest: ((ProcType, String, String) -> Unit)? = null

    internal fun matchProcMessage(raw: String): ProcType? {
        val clean = raw.noControlCodes.trim()
        if (clean.isEmpty()) return null
        return when {
            SPIRIT_RE.matches(clean) -> ProcType.SPIRIT_MASK
            BONZO_RE.matches(clean) -> ProcType.BONZO_MASK
            PHOENIX_RE.matches(clean) -> ProcType.PHOENIX
            else -> null
        }
    }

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

        SlotPlan.register(object : SlotPlan.Provider {
            override val name = "Invincibility Timer"
            override fun epoch(screen: AbstractContainerScreen<*>): Long {
                if (!enabled || !showOnItem.value) return 0L
                val s = (remainingSeconds(ProcType.SPIRIT_MASK) * 10.0).toLong()
                val b = (remainingSeconds(ProcType.BONZO_MASK) * 10.0).toLong()
                if (s <= 0L && b <= 0L) return 0L
                var e = (s shl 32) or (b and 0xFFFFFFFFL)
                e = e * 31L + (if (displayAsDurability.value) 1L else 0L)
                return e * 31L + cooldownColor.value.rgba
            }

            override fun decorate(
                screen: AbstractContainerScreen<*>,
                slot: Slot,
                stack: ItemStack,
                out: SlotPlan.Deco,
            ) {
                if (!enabled || !showOnItem.value || stack.isEmpty) return
                val frac = cooldownFraction(stack)
                if (frac <= 0f) return
                val done = 1f - frac
                out.hide = true
                out.itemNoDecorations()
                if (displayAsDurability.value) {
                    out.fill(2, 13, 14, 15, Colors.BLACK.rgba)
                    out.fill(2, 13, 14 - (done * 12f).toInt(), 14, cooldownColor.value.rgba)
                } else {
                    out.fill(0, (done * 16f).toInt(), 16, 16, cooldownColor.value.rgba)
                }
            }
        })

        on<LevelEvent.Load> {
            resetTimers()
            MasksUsed.clearUsed()
        }
        on<LevelEvent.Unload> {
            resetTimers()
            MasksUsed.clearUsed()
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
            if (overlay) return@on
            if (onlyInDungeons.value && !DungeonUtils.inDungeons && !inSimSafe()) return@on
            val proc = matchProcMessage(text) ?: return@on
            triggerProc(proc)
        }
    }

    private fun helmetCooldownMs(proc: ProcType): Long? {
        if (proc != ProcType.BONZO_MASK) return null
        val lines = runCatching { mc.player?.getItemBySlot(EquipmentSlot.HEAD)?.lore }.getOrNull() ?: return null
        for (i in lines.indices.reversed()) {
            val line = lines[i].string.noControlCodes.trim()
            if (line.length <= COOLDOWN_PREFIX.length + 1 || !line.startsWith(COOLDOWN_PREFIX) || !line.endsWith('s')) continue
            val digits = line.substring(COOLDOWN_PREFIX.length, line.length - 1)
            if (digits.all { it in '0'..'9' }) {
                digits.toLongOrNull()?.let { return it * 1_000L }
            }
        }
        return null
    }

    fun triggerProc(proc: ProcType) {
        val now = System.currentTimeMillis()
        val cdMs = helmetCooldownMs(proc) ?: proc.cooldownMs
        savedEndsAt[proc] = now + ACTIVE_DURATION_MS
        cooldownEndsAt[proc] = now + cdMs
        alertedReady.remove(proc)
        MasksUsed.markUsed(proc.ordinal)
        if (invincibilityAlert.value) {
            val title = "§c${proc.label}"
            val sub = "§ePROCCED!"
            alertHookForTest?.invoke(proc, title, sub)
            setTitle(title, sub, fadeIn = 2, stay = 35, fadeOut = 6)
            if (adm.line.Encoder.live) {
                playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.5f)
            }
        }
        if (announceInvincibility.value) {
            val usedCount = ProcType.entries.count { (cooldownEndsAt[it] ?: 0L) > now }
            sendCommand("pc ${proc.label} Procced! ($usedCount/${ProcType.entries.size})")
        }
    }

    fun activeRemainingSeconds(proc: ProcType): Double {
        val end = savedEndsAt[proc] ?: return 0.0
        val rem = end - System.currentTimeMillis()
        return if (rem > 0L) rem / 1000.0 else 0.0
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

    fun isWearingMask(): Boolean = wearingMask()

    private fun inSimSafe(): Boolean =
        runCatching { com.engineerclient.p3sim.P3Sim.inSim }.getOrDefault(false)

    private fun shouldDisplayHud(): Boolean {
        if (onlyInDungeons.value && !DungeonUtils.inDungeons && !inSimSafe()) return false
        if (showMode.value == "In Boss" && !DungeonUtils.inBoss) return false
        return true
    }

    private fun visibleEntries(example: Boolean): List<Pair<String, Color>> {
        val helmetId = if (equippedMask.value) {
            runCatching { mc.player?.getItemBySlot(EquipmentSlot.HEAD)?.itemId.orEmpty() }.getOrDefault("")
        } else ""
        val out = ArrayList<Pair<String, Color>>(3)
        fun add(on: Boolean, proc: ProcType, sampleSec: Double) {
            if (!example && !MasksUsed.shows(proc.ordinal, on)) return
            if (example && !on) return
            val activeRem = if (example) 0.0 else activeRemainingSeconds(proc)
            val rem = if (example) sampleSec else remainingSeconds(proc)
            if (!example && showMode.value == "On Cooldown" && rem <= 0.0 && activeRem <= 0.0) return
            val worn = equippedMask.value && helmetId in proc.defaultItemIds
            val prefix = if (worn) "§e★ " else ""
            val (text, col) = when {
                activeRem > 0.0 -> "$prefix${proc.label}: ${activeRem.toFixed(1)}s" to Colors.MINECRAFT_GOLD
                rem > 0.0 -> "$prefix${proc.label}: ${rem.toFixed(1)}s" to cooldownColor.value
                else -> "$prefix${proc.label}: READY" to Colors.MINECRAFT_GREEN
            }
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
        val helmetId = runCatching { mc.player?.getItemBySlot(EquipmentSlot.HEAD)?.itemId.orEmpty() }.getOrDefault("")
        return helmetId in ProcType.BONZO_MASK.defaultItemIds || helmetId in ProcType.SPIRIT_MASK.defaultItemIds
    }

    fun resetTimers() {
        savedEndsAt.clear()
        cooldownEndsAt.clear()
        alertedReady.clear()
    }

    fun usesItemOverlay(): Boolean = showOnItem.value
    fun usesDurabilityStyle(): Boolean = displayAsDurability.value
    fun itemCooldownColor(): Color = cooldownColor.value
}
