package adm.ec.features.player

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.core.on
import adm.ec.events.core.onSend
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.itemId
import adm.ec.utils.loreString
import adm.ec.utils.noControlCodes
import com.engineerclient.gui.SlotPlan
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

// Visual style credit: Hotbar/inventory item ability cooldown slot tint and countdown style inspired by SkyHanni by hannibal002 (github.com/hannibal002/SkyHanni). Clean-room implementation.
object ItemAbilityCooldown : Module(
    name = "Ability Cooldown",
    category = Category.SKYBLOCK,
    description = "Shows item ability cooldown countdowns and ready/cooldown colors on hotbar and inventory slots.",
    key = null,
    toggled = true,
) {
    enum class BgStyle(private val label: String) {
        TINT("Tint"),
        PROGRESS("Progress");
        override fun toString() = label
    }

    internal data class AbilitySpec(
        val itemId: String,
        val baseSeconds: Double,
        val abilityName: String = "",
        val mageCdr: Boolean = true,
        val triggerOnLeftClick: Boolean = false,
    )

    internal data class CooldownEntry(
        val startMs: Long,
        val endMs: Long,
        val durationMs: Long,
    )

    private val showInHotbar = +BooleanSetting("Show In Hotbar", true, desc = "Draws ability cooldown tints and timers on hotbar slots.")
    private val showInInventory = +BooleanSetting("Show In Inventory", true, desc = "Draws ability cooldown tints and timers inside inventory and container screens.")
    private val showBackground = +BooleanSetting("Show Background", true, desc = "Draws a cooldown tint or draining progress fill behind ability items.")
    private val backgroundStyle = +SelectorSetting("Background Style", BgStyle.TINT, desc = "Full slot tint or draining vertical progress fill.").withDependency { showBackground.value }
    private val showReadyBackground = +BooleanSetting("Ready Background", true, desc = "Tints tracked cooldown items green when ready to use.").withDependency { showBackground.value }
    private val readyColor = +ColorSetting("Ready Color", Color(85, 255, 85, 0.35f), allowAlpha = true, desc = "Slot tint when an ability is ready.").withDependency { showBackground.value && showReadyBackground.value }
    private val cooldownColor = +ColorSetting("Cooldown Color", Color(255, 68, 68, 0.55f), allowAlpha = true, desc = "Slot tint while an ability is on cooldown.").withDependency { showBackground.value }
    private val almostReadyColor = +ColorSetting("Almost Ready Color", Color(255, 170, 0, 0.50f), allowAlpha = true, desc = "Slot tint when less than 20% of the cooldown remains.").withDependency { showBackground.value }
    private val showText = +BooleanSetting("Show Countdown Text", true, desc = "Draws remaining cooldown seconds over ability items.")
    private val applyMageCdr = +BooleanSetting("Apply Mage CDR", true, desc = "Applies Dungeon Mage cooldown reduction inside Catacombs.")

    internal val KNOWN_ABILITIES: Map<String, AbilitySpec> = mapOf(
        "ICE_SPRAY_WAND" to AbilitySpec("ICE_SPRAY_WAND", 5.0, "Ice Spray"),
        "GYROKINETIC_WAND" to AbilitySpec("GYROKINETIC_WAND", 30.0, "Gravity Storm", mageCdr = true, triggerOnLeftClick = true),
        "FIRE_VEIL_WAND" to AbilitySpec("FIRE_VEIL_WAND", 5.0, "Fire Veil"),
        "RAGNAROCK_AXE" to AbilitySpec("RAGNAROCK_AXE", 20.0, "Ragnarock"),
        "WITHER_CLOAK" to AbilitySpec("WITHER_CLOAK", 10.0, "Creeper Veil"),
        "HYPERION" to AbilitySpec("HYPERION", 5.0, "Wither Shield"),
        "VALKYRIE" to AbilitySpec("VALKYRIE", 5.0, "Wither Shield"),
        "SCYLLA" to AbilitySpec("SCYLLA", 5.0, "Wither Shield"),
        "ASTRAEA" to AbilitySpec("ASTRAEA", 5.0, "Wither Shield"),
        "TACTICAL_INSERTION" to AbilitySpec("TACTICAL_INSERTION", 20.0, "Revert"),
        "WEIRD_TUBA" to AbilitySpec("WEIRD_TUBA", 20.0, "Howl"),
        "WEIRDER_TUBA" to AbilitySpec("WEIRDER_TUBA", 30.0, "Howl"),
        "VOODOO_DOLL" to AbilitySpec("VOODOO_DOLL", 5.0, "Acupuncture"),
        "VOODOO_DOLL_WILTED" to AbilitySpec("VOODOO_DOLL_WILTED", 3.0, "Acupuncture"),
        "GIANTS_SWORD" to AbilitySpec("GIANTS_SWORD", 30.0, "Giant's Slam"),
        "LIVID_DAGGER" to AbilitySpec("LIVID_DAGGER", 5.0, "Throw"),
        "SHADOW_FURY" to AbilitySpec("SHADOW_FURY", 15.0, "Shadow Fury"),
        "STARRED_SHADOW_FURY" to AbilitySpec("STARRED_SHADOW_FURY", 15.0, "Shadow Fury"),
        "FLORID_ZOMBIE_SWORD" to AbilitySpec("FLORID_ZOMBIE_SWORD", 15.0, "Instant Heal"),
        "ORNATE_ZOMBIE_SWORD" to AbilitySpec("ORNATE_ZOMBIE_SWORD", 15.0, "Instant Heal"),
        "ZOMBIE_SWORD" to AbilitySpec("ZOMBIE_SWORD", 15.0, "Instant Heal"),
        "HOLY_ICE" to AbilitySpec("HOLY_ICE", 4.0, "Holy Ice"),
        "GRAPPLING_HOOK" to AbilitySpec("GRAPPLING_HOOK", 2.0, "Grapple"),
        "ROGUE_SWORD" to AbilitySpec("ROGUE_SWORD", 5.0, "Speed Boost"),
        "END_STONE_SWORD" to AbilitySpec("END_STONE_SWORD", 5.0, "Extreme Focus"),
        "BONZO_MASK" to AbilitySpec("BONZO_MASK", 180.0, "Clownin' Around", mageCdr = false),
        "STARRED_BONZO_MASK" to AbilitySpec("STARRED_BONZO_MASK", 180.0, "Clownin' Around", mageCdr = false),
        "SPIRIT_MASK" to AbilitySpec("SPIRIT_MASK", 30.0, "Second Wind", mageCdr = false),
        "STARRED_SPIRIT_MASK" to AbilitySpec("STARRED_SPIRIT_MASK", 30.0, "Second Wind", mageCdr = false),
        "SOS_FLARE" to AbilitySpec("SOS_FLARE", 20.0, "Flare"),
        "ALERT_FLARE" to AbilitySpec("ALERT_FLARE", 20.0, "Flare"),
        "WARNING_FLARE" to AbilitySpec("WARNING_FLARE", 20.0, "Flare"),
        "PLASMAFLUX_POWER_ORB" to AbilitySpec("PLASMAFLUX_POWER_ORB", 30.0, "Deploy"),
        "OVERFLUX_POWER_ORB" to AbilitySpec("OVERFLUX_POWER_ORB", 30.0, "Deploy"),
        "MANA_FLUX_POWER_ORB" to AbilitySpec("MANA_FLUX_POWER_ORB", 30.0, "Deploy"),
        "RADIANT_POWER_ORB" to AbilitySpec("RADIANT_POWER_ORB", 30.0, "Deploy"),
        "WAND_OF_ATONEMENT" to AbilitySpec("WAND_OF_ATONEMENT", 7.0, "Big Heal"),
        "WAND_OF_RESTORATION" to AbilitySpec("WAND_OF_RESTORATION", 7.0, "Medium Heal"),
        "WAND_OF_MENDING" to AbilitySpec("WAND_OF_MENDING", 7.0, "Small Heal"),
        "WAND_OF_HEALING" to AbilitySpec("WAND_OF_HEALING", 7.0, "Small Heal"),
    )

    private val active = ConcurrentHashMap<String, CooldownEntry>()

    @JvmStatic
    fun hotbarCacheKey(): Long {
        if (!enabled || (!showBackground.value && !showText.value) || active.isEmpty()) return 0L
        val now = System.currentTimeMillis()
        var any = false
        for (e in active.values) {
            if (e.endMs > now) { any = true; break }
        }
        if (!any) return 0L
        return (now / 100L) * 31L + active.size
    }

    private val LORE_COOLDOWN_RE = Regex("""Cooldown:\s*(\d+(?:\.\d+)?)s""", RegexOption.IGNORE_CASE)
    private val CHAT_ON_COOLDOWN_RE = Regex("""^This ability is on cooldown for (\d+(?:\.\d+)?)s\.$""", RegexOption.IGNORE_CASE)
    private val CHAT_ITEM_COOLDOWN_RE = Regex("""^Your (.+?) is currently on cooldown for (\d+(?:\.\d+)?) more seconds?\.$""", RegexOption.IGNORE_CASE)
    private val CHAT_USED_RE = Regex("""^Used (.+?)!$""", RegexOption.IGNORE_CASE)
    private val CHAT_READY_RE = Regex("""^(.+?) is (?:now available|ready to use)!$""", RegexOption.IGNORE_CASE)

    internal fun parseLoreCooldownSeconds(loreLines: List<String>, abilityName: String = ""): Double? {
        if (abilityName.isNotEmpty()) {
            var inSection = false
            for (raw in loreLines) {
                val clean = raw.noControlCodes.trim()
                if (clean.contains(abilityName, ignoreCase = true) &&
                    (clean.contains("Ability", ignoreCase = true) || clean.contains("LEFT CLICK", ignoreCase = true) || clean.contains("RIGHT CLICK", ignoreCase = true))
                ) {
                    inSection = true
                    continue
                }
                if (inSection) {
                    LORE_COOLDOWN_RE.find(clean)?.groupValues?.get(1)?.toDoubleOrNull()?.let { sec ->
                        if (sec > 0.0) return sec
                    }
                    if (clean.startsWith("Ability:", ignoreCase = true)) break
                }
            }
        }
        for (raw in loreLines) {
            val clean = raw.noControlCodes
            LORE_COOLDOWN_RE.find(clean)?.groupValues?.get(1)?.toDoubleOrNull()?.let { sec ->
                if (sec > 0.0) return sec
            }
        }
        return null
    }

    internal fun resolveSpec(itemId: String, loreLines: List<String>): AbilitySpec? {
        val key = itemId.trim().uppercase()
        val known = if (key.isNotEmpty()) KNOWN_ABILITIES[key] else null
        val loreCd = parseLoreCooldownSeconds(loreLines, known?.abilityName.orEmpty())
        return when {
            known != null && loreCd != null -> known.copy(baseSeconds = loreCd)
            known != null -> known
            loreCd != null && key.isNotEmpty() -> AbilitySpec(key, loreCd)
            else -> null
        }
    }

    internal fun effectiveCooldownSeconds(
        baseSeconds: Double,
        mageCdrAllowed: Boolean,
        inDungeon: Boolean = DungeonUtils.inDungeons,
        clazz: DungeonClass = DungeonUtils.currentDungeonPlayer.clazz,
        classLvl: Int = DungeonUtils.currentDungeonPlayer.clazzLvl,
        dupeMage: Boolean = isDupeMage(),
        applyCdr: Boolean = applyMageCdr.value,
    ): Double {
        if (!applyCdr || !mageCdrAllowed || !inDungeon || clazz != DungeonClass.MAGE) return baseSeconds
        val rawPct = 25.0 + (classLvl.coerceAtLeast(0) / 2)
        val pct = (if (dupeMage) rawPct * 0.5 else rawPct).coerceIn(0.0, 50.0)
        return (baseSeconds * (1.0 - pct / 100.0)).coerceAtLeast(0.1)
    }

    private fun isDupeMage(): Boolean =
        DungeonUtils.dungeonTeammates.count { it.clazz == DungeonClass.MAGE } > 1

    internal fun startCooldown(itemId: String, durationSeconds: Double, nowMs: Long = System.currentTimeMillis()) {
        val key = itemId.trim().uppercase()
        if (key.isEmpty() || durationSeconds <= 0.0) return
        val durMs = (durationSeconds * 1000.0).toLong().coerceAtLeast(100L)
        active[key] = CooldownEntry(nowMs, nowMs + durMs, durMs)
    }

    internal fun syncRemaining(itemId: String, remainingSeconds: Double, nowMs: Long = System.currentTimeMillis()) {
        val key = itemId.trim().uppercase()
        if (key.isEmpty()) return
        if (remainingSeconds <= 0.0) {
            active.remove(key)
            return
        }
        val remMs = (remainingSeconds * 1000.0).toLong().coerceAtLeast(50L)
        val prev = active[key]
        val durMs = maxOf(remMs, prev?.durationMs ?: remMs)
        active[key] = CooldownEntry(nowMs + remMs - durMs, nowMs + remMs, durMs)
    }

    internal fun clearCooldown(itemId: String) {
        active.remove(itemId.trim().uppercase())
    }

    internal fun entryFor(itemId: String, nowMs: Long = System.currentTimeMillis()): CooldownEntry? {
        val key = itemId.trim().uppercase()
        val entry = active[key] ?: return null
        if (nowMs >= entry.endMs) {
            active.remove(key, entry)
            return null
        }
        return entry
    }

    internal fun remainingSeconds(itemId: String, nowMs: Long = System.currentTimeMillis()): Double {
        val e = entryFor(itemId, nowMs) ?: return 0.0
        return ((e.endMs - nowMs).coerceAtLeast(0L)) / 1000.0
    }

    internal fun formatCountdown(remainingSec: Double): String =
        if (remainingSec >= 10.0) ceil(remainingSec).toInt().toString()
        else String.format(Locale.ROOT, "%.1f", remainingSec.coerceAtLeast(0.0))

    internal fun clearAllForTest() = active.clear()

    internal fun handleChatLine(raw: String, heldItemId: String = "", nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = raw.noControlCodes.trim()
        if (clean.isEmpty()) return false
        when {
            clean.contains("Bonzo's Mask saved your life!", ignoreCase = true) -> {
                startCooldown("BONZO_MASK", 180.0, nowMs)
                startCooldown("STARRED_BONZO_MASK", 180.0, nowMs)
                return true
            }
            clean.contains("Second Wind Activated!", ignoreCase = true) -> {
                startCooldown("SPIRIT_MASK", 30.0, nowMs)
                startCooldown("STARRED_SPIRIT_MASK", 30.0, nowMs)
                return true
            }
        }
        if (clean.contains("Cells Alignment", ignoreCase = true) || clean.contains("You aligned", ignoreCase = true)) {
            return false
        }
        CHAT_ON_COOLDOWN_RE.matchEntire(clean)?.let { m ->
            val sec = m.groupValues[1].toDoubleOrNull() ?: return false
            if (heldItemId.isNotEmpty() && !(heldItemId.equals("GYROKINETIC_WAND", ignoreCase = true) && sec <= 10.0)) {
                syncRemaining(heldItemId, sec, nowMs)
                return true
            }
            return false
        }
        CHAT_ITEM_COOLDOWN_RE.matchEntire(clean)?.let { m ->
            val abilityOrName = m.groupValues[1].trim()
            val sec = m.groupValues[2].toDoubleOrNull() ?: return false
            val id = matchAbilityOrHeld(abilityOrName, heldItemId) ?: return false
            syncRemaining(id, sec, nowMs)
            return true
        }
        CHAT_USED_RE.matchEntire(clean)?.let { m ->
            val abilityOrName = m.groupValues[1].trim()
            val id = matchAbilityOrHeld(abilityOrName, heldItemId) ?: return false
            val spec = KNOWN_ABILITIES[id] ?: return false
            if (remainingSeconds(id, nowMs) <= 0.15) {
                startCooldown(id, effectiveCooldownSeconds(spec.baseSeconds, spec.mageCdr), nowMs)
            }
            return true
        }
        CHAT_READY_RE.matchEntire(clean)?.let { m ->
            val abilityOrName = m.groupValues[1].trim()
            val id = matchAbilityOrHeld(abilityOrName, heldItemId) ?: return false
            clearCooldown(id)
            return true
        }
        return false
    }

    private fun matchAbilityOrHeld(abilityOrName: String, heldItemId: String): String? {
        val norm = abilityOrName.trim().lowercase()
        for ((id, spec) in KNOWN_ABILITIES) {
            if (spec.abilityName.isNotEmpty() && norm.contains(spec.abilityName.lowercase())) return id
            if (norm == id.replace('_', ' ').lowercase()) return id
        }
        if (heldItemId.isNotEmpty()) {
            val upper = heldItemId.uppercase()
            if (upper in KNOWN_ABILITIES) return upper
        }
        return null
    }

    private fun onUseHeldItem() {
        if (!enabled) return
        val stack = mc.player?.mainHandItem ?: return
        if (stack.isEmpty) return
        val id = stack.itemId
        if (id.isEmpty()) return
        val spec = resolveSpec(id, runCatching { stack.loreString }.getOrDefault(emptyList())) ?: return
        if (spec.triggerOnLeftClick) return
        val now = System.currentTimeMillis()
        if (remainingSeconds(spec.itemId, now) <= 0.15) {
            startCooldown(spec.itemId, effectiveCooldownSeconds(spec.baseSeconds, spec.mageCdr), now)
        }
    }

    private fun resolveOverlayColor(entry: CooldownEntry, nowMs: Long): Int {
        val rem = (entry.endMs - nowMs).coerceAtLeast(0L).toDouble()
        val frac = if (entry.durationMs > 0L) rem / entry.durationMs.toDouble() else 0.0
        return if (frac < 0.2) almostReadyColor.value.rgba else cooldownColor.value.rgba
    }

    private fun anyActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (active.isEmpty()) return false
        var live = false
        val it = active.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (nowMs >= e.value.endMs) it.remove() else live = true
        }
        return live
    }

    init {
        on<LevelEvent.Load> { active.clear() }
        onSend<ServerboundUseItemPacket> { mc.execute(::onUseHeldItem) }
        onSend<ServerboundUseItemOnPacket> { mc.execute(::onUseHeldItem) }
        on<MessageEvent.Chat> {
            if (!enabled) return@on
            val heldId = runCatching { mc.player?.mainHandItem?.itemId.orEmpty() }.getOrDefault("")
            handleChatLine(text, heldId)
        }

        SlotPlan.register(object : SlotPlan.Provider {
            override val name = "ItemAbilityCooldown"

            override fun epoch(screen: AbstractContainerScreen<*>): Long {
                if (!enabled || !showInInventory.value) return 0L
                val now = System.currentTimeMillis()
                var h = 1L
                h = h * 31L + (if (showBackground.value) 1 else 0)
                h = h * 31L + (if (showReadyBackground.value) 2 else 0)
                h = h * 31L + (if (showText.value) 4 else 0)
                h = h * 31L + backgroundStyle.value.ordinal
                h = h * 31L + readyColor.value.rgba
                h = h * 31L + cooldownColor.value.rgba
                h = h * 31L + almostReadyColor.value.rgba
                if (anyActive(now)) h = h * 31L + (now / 100L)
                return h
            }

            override fun decorate(
                screen: AbstractContainerScreen<*>,
                slot: Slot,
                stack: ItemStack,
                out: SlotPlan.Deco,
            ) {
                if (!enabled || !showInInventory.value || stack.isEmpty) return
                val id = stack.itemId
                if (id.isEmpty()) return
                val spec = resolveSpec(id, runCatching { stack.loreString }.getOrDefault(emptyList())) ?: return
                val now = System.currentTimeMillis()
                val entry = entryFor(spec.itemId, now)
                if (entry == null) {
                    if (showBackground.value && showReadyBackground.value) {
                        out.fill(0, 0, 16, 16, readyColor.value.rgba)
                    }
                    return
                }
                if (showBackground.value) {
                    val col = resolveOverlayColor(entry, now)
                    if (backgroundStyle.value == BgStyle.PROGRESS && entry.durationMs > 0L) {
                        val frac = ((entry.endMs - now).coerceAtLeast(0L).toDouble() / entry.durationMs.toDouble()).coerceIn(0.0, 1.0)
                        val top = (16.0 * (1.0 - frac)).toInt().coerceIn(0, 15)
                        out.fill(0, top, 16, 16, col)
                    } else {
                        out.fill(0, 0, 16, 16, col)
                    }
                }
                if (showText.value) {
                    val rem = ((entry.endMs - now).coerceAtLeast(0L)) / 1000.0
                    val label = formatCountdown(rem)
                    val tx = (15.5f - label.length * 4.1f).coerceAtLeast(0.5f)
                    out.textOver(label, tx, 9.5f, 0.72f, 0xFFFFFFFF.toInt())
                }
            }
        })
    }

    @JvmStatic
    fun drawHotbarBackground(graphics: GuiGraphicsExtractor, stack: ItemStack, x: Int, y: Int) {
        if (!enabled || !showInHotbar.value || !showBackground.value || stack.isEmpty) return
        val id = stack.itemId
        if (id.isEmpty()) return
        val spec = resolveSpec(id, runCatching { stack.loreString }.getOrDefault(emptyList())) ?: return
        if (spec.triggerOnLeftClick) return
        val now = System.currentTimeMillis()
        val entry = entryFor(spec.itemId, now)
        if (entry == null) {
            if (showReadyBackground.value) {
                graphics.fill(x, y, x + 16, y + 16, readyColor.value.rgba)
            }
            return
        }
        val col = resolveOverlayColor(entry, now)
        if (backgroundStyle.value == BgStyle.PROGRESS && entry.durationMs > 0L) {
            val frac = ((entry.endMs - now).coerceAtLeast(0L).toDouble() / entry.durationMs.toDouble()).coerceIn(0.0, 1.0)
            val top = (16.0 * (1.0 - frac)).toInt().coerceIn(0, 15)
            graphics.fill(x, y + top, x + 16, y + 16, col)
        } else {
            graphics.fill(x, y, x + 16, y + 16, col)
        }
    }

    @JvmStatic
    fun drawHotbarText(graphics: GuiGraphicsExtractor, stack: ItemStack, x: Int, y: Int) {
        if (!enabled || !showInHotbar.value || !showText.value || stack.isEmpty) return
        val id = stack.itemId
        if (id.isEmpty()) return
        val spec = resolveSpec(id, runCatching { stack.loreString }.getOrDefault(emptyList())) ?: return
        if (spec.triggerOnLeftClick) return
        val now = System.currentTimeMillis()
        val entry = entryFor(spec.itemId, now) ?: return
        val rem = ((entry.endMs - now).coerceAtLeast(0L)) / 1000.0
        val label = formatCountdown(rem)
        val font = mc.font
        val scale = 0.72f
        val tw = font.width(label) * scale
        graphics.pose().pushMatrix()
        try {
            graphics.pose().translate(x + (15.5f - tw).coerceAtLeast(0.5f), y + 9.5f)
            graphics.pose().scale(scale, scale)
            graphics.text(font, label, 0, 0, 0xFFFFFFFF.toInt(), true)
        } finally {
            graphics.pose().popMatrix()
        }
    }
}
