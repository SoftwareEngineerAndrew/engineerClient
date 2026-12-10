package com.adm.features.impl.skyblock

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.LevelEvent
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.features.ModuleManager
import com.adm.utils.customData
import com.adm.utils.loreString
import com.adm.utils.render.text
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.google.gson.JsonParser
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import java.util.IdentityHashMap

object PetDisplay : Module(
    name = "Pet Display",
    description = "Current pet HUD and candy used on pets.",
    key = null,
) {
    private val candyOverlay by BooleanSetting("Candy On Item", true, desc = "Shows candy used on pets in slots.")
    private val candyTooltip by BooleanSetting("Candy In Tooltip", true, desc = "Adds the candy used line to pet tooltips.")
    private val autopetLevel by BooleanSetting("Autopet Level", true, desc = "Shows the pet's level in the Autopet popup.")
    private val autopetDungeons by BooleanSetting("Autopet Only In Dungeons", false, desc = "Only shows the Autopet popup in dungeons.")
    private val autopetSound = com.engineerclient.dungeon.SoundOption(this, "block.note_block.pling", prefix = "Autopet ", start = false)
    private var savedPet by StringSetting("Last Pet", "", 128, "", "").hide()

    private val hud by HUD("Current Pet", "Shows your current pet.") { example ->
        val name = if (example) "§7[Lvl 100] §6Golden Dragon" else current ?: return@HUD 0 to 0
        text(name, 1, 1)
        mc.font.width(name) + 2 to 1 + mc.font.lineHeight
    }.withStateHash {
        current?.let { com.engineerclient.hud.EngineerHudCache.mix(1L, it.hashCode()) } ?: 0L
    }

    private val autopetHud by HUD("Autopet Popup", "The pet an Autopet rule just equipped, for a few seconds.", true, 400, 150, 2f) { example ->
        val name = if (example) (if (autopetLevel) "§7[Lvl 100] " else "") + "§6Golden Dragon"
            else autopetShown?.takeIf { System.currentTimeMillis() < autopetUntil } ?: return@HUD 0 to 0
        text(name, 1, 1)
        mc.font.width(name) + 2 to 1 + mc.font.lineHeight
    }.withStateHash {
        val shown = autopetShown
        if (shown != null && com.engineerclient.hud.EngineerHudCache.wallMillis() < autopetUntil) com.engineerclient.hud.EngineerHudCache.mix(1L, shown.hashCode()) else 0L
    }

    @Volatile private var autopetShown: String? = null
    @Volatile private var autopetUntil = 0L
    private const val AUTOPET_MS = 2500L

    private val candyLore = Regex("\\((\\d+)/10\\) Pet Candy Used")

    private val candyCache = HashMap<String, Int>()

    private class CandyMemo(val name: Component, val candy: Int)
    private val candyMemo = IdentityHashMap<CustomData, CandyMemo>()

    init {
        on<LevelEvent.Load> { candyCache.clear(); candyMemo.clear() }

        ItemTooltipCallback.EVENT.register { stack, _, _, lines ->
            if (!enabled || !candyTooltip || !LocationUtils.isInSkyblock) return@register
            val candy = candyUsed(stack) ?: return@register
            if (lines.any { "Pet Candy Used" in it.string }) return@register
            // Hypixel's own line/position; absent on max-level and no-candy pets.
            val at = lines.indexOfFirst { "MAX LEVEL" in it.string || "Progress to Level" in it.string }
            val line = Component.literal("§a($candy/10) Pet Candy Used")
            if (at < 0) lines.add(1.coerceAtMost(lines.size), line)
            else if (at > 0 && lines[at - 1].string.isBlank()) lines.addAll(at, listOf(line, Component.empty()))
            else lines.add(at, line)
        }
    }

    val current: String? get() = ActivePet.name ?: savedPet.takeIf { it.isNotEmpty() }

    fun remember(pet: String) {
        if (savedPet == pet) return
        savedPet = pet
        ModuleManager.saveModule(this)
    }

    fun autopet(name: String, levelled: String) {
        if (!enabled || autopetDungeons && !DungeonUtils.inDungeons) return
        autopetShown = if (autopetLevel) levelled else name
        autopetUntil = System.currentTimeMillis() + AUTOPET_MS
        if (autopetHud.enabled) autopetSound.play()
    }

    // candy count text planned per slot when its stack changes (SlotPlan), not looked up per slot per frame
    private val slotPlanProvider = object : com.engineerclient.gui.SlotPlan.Provider {
        override val name = "Pet Display candy"
        override fun epoch(screen: net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<*>): Long =
            (if (enabled) 1L else 0L) or (if (candyOverlay) 2L else 0L) or (if (LocationUtils.isInSkyblock) 4L else 0L)
        override fun decorate(
            screen: net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<*>,
            slot: net.minecraft.world.inventory.Slot, stack: ItemStack, out: com.engineerclient.gui.SlotPlan.Deco,
        ) {
            if (!stack.isEmpty) countText(stack, null)?.let { out.countText = it }
        }
    }.also { com.engineerclient.gui.SlotPlan.register(it) }

    @JvmStatic
    fun countText(stack: ItemStack, vanilla: String?): String? {
        if (vanilla != null || !enabled || !candyOverlay || !LocationUtils.isInSkyblock) return vanilla
        val candy = candyUsed(stack) ?: 0
        return if (candy > 0) "§c$candy" else vanilla
    }

    private fun candyUsed(stack: ItemStack): Int? {
        val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null
        val name = stack.hoverName
        candyMemo[data]?.let { if (it.name === name) return it.candy }
        val candy = candyUsed(stack, name) ?: return null
        if (candyMemo.size >= 512) candyMemo.clear()
        candyMemo[data] = CandyMemo(name, candy)
        return candy
    }

    private fun candyUsed(stack: ItemStack, name: Component): Int? {
        val info = stack.customData.getString("petInfo").orElse(null) ?: return null
        val key = name.string + info
        candyCache[key]?.let { return it }
        val json = runCatching { JsonParser.parseString(info).asJsonObject }.getOrNull()
        val candy = json?.get("candyUsed")?.asInt
            ?: stack.loreString.firstNotNullOfOrNull { candyLore.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 0
        if (candyCache.size >= 512) candyCache.clear()
        return candy.also { candyCache[key] = it }
    }
}
