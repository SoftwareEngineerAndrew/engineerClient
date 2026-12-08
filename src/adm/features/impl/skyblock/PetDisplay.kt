package com.adm.features.impl.skyblock

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.utils.*
import com.adm.utils.render.text
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.dungeon.SoundOption
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.terminals.ContainerContentsEvent
import com.google.gson.JsonParser
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import java.util.*

internal class LoadoutPets {
    private val pets = HashMap<String, String>()
    fun see(item: ItemStack) {
        val line = item.lore.firstOrNull { it.string.noControlCodes.startsWith("Pet: ") } ?: return
        val loadout = item.hoverName.string.noControlCodes.trim()
        ActivePet.petIn(line)?.let { pets[loadout] = it } ?: pets.remove(loadout)
    }
    fun equipped(message: String) = if (message.startsWith("You equipped ") && message.endsWith("!")) pets[message.substring(13, message.length - 1).trim()] else null
    companion object { const val WORN_SLOT = 21 }
}

object ActivePet {
    @Volatile var name: String? = null
        private set(value) { field = value; mc.execute { PetDisplay.remember(value ?: "") } }
    private val autopet = Regex("^Autopet equipped your \\[Lvl (\\d+)] (.+?)!(?: VIEW RULE)?$")
    private val summoned = Regex("^You summoned your (.+?)!$")
    private val despawned = Regex("^You despawned your (.+?)!$")
    private val loadouts = LoadoutPets()
    private val RGB = intArrayOf(0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF)

    fun register() {
        on<MessageEvent.Chat> {
            if (message.startsWith("Autopet equipped your [Lvl ")) autopet.matchEntire(message)?.let { m ->
                val pet = colored(component, m.groupValues[2]); val lvl = "§7[Lvl ${m.groupValues[1]}] $pet"
                name = lvl; PetDisplay.autopet(pet, lvl); return@on
            }
            if (message.startsWith("You summoned your ")) summoned.matchEntire(message)?.let { name = colored(component, it.groupValues[1]); return@on }
            if (message.startsWith("You despawned your ") && despawned.matches(message)) { name = null; return@on }
            if (!P3Sim.inSim) loadouts.equipped(message)?.let { name = it }
        }
        on<SetSlotEvent> {
            if (slotIndex >= menu.slots.size - 36) return@on; val title = mc.gui.screen()?.title?.string ?: return@on
            if (title.endsWith("Loadouts")) loadoutSlot(slotIndex, itemStack)
            else if (title.startsWith("Pets") && itemStack.loreString.any { "Click to despawn" in it }) name = itemStack.hoverName.legacy()
        }
        on<ContainerContentsEvent> { if (mc.gui.screen()?.title?.string?.endsWith("Loadouts") == true) for (i in 0 until menu.slots.size - 36) loadoutSlot(i, menu.slots[i].item) }
        onReceive<ClientboundPlayerInfoUpdatePacket> {
            if (!LocationUtils.isInSkyblock || !actions().contains(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME)) return@onReceive
            for (e in entries()) { val l = e.displayName ?: continue; if (l.string.startsWith(" [Lvl ")) { name = l.legacy().replaceFirst(" [Lvl ", "[Lvl ").let { if (it.startsWith("[")) "§7$it" else it }; return@onReceive } }
        }
        EventBus.subscribe(this)
    }

    private fun loadoutSlot(slot: Int, item: ItemStack) { if (!item.isEmpty && !P3Sim.inSim) if (slot == LoadoutPets.WORN_SLOT) name = petIn(item.hoverName) else loadouts.see(item) }
    internal fun petIn(line: Component) = line.legacy().let { t -> t.indexOf("[Lvl ").let { if (it < 0) null else "§7${t.substring(it)}" } }
    private fun codeChar(style: Style) = (style.color?.value?.let { RGB.indexOf(it) } ?: -1).let { if (it < 0) 'f' else "0123456789abcdef"[it] }
    private fun Component.legacy() = StringBuilder().also { out -> visit(FormattedText.StyledContentConsumer<Unit> { s, p -> if (p.isNotEmpty()) out.append('§').append(codeChar(s)).append(p); Optional.empty() }, Style.EMPTY) }.toString()

    private fun colored(component: Component, name: String): String {
        val plain = StringBuilder(); val codes = StringBuilder()
        component.visit(FormattedText.StyledContentConsumer<Unit> { style, piece ->
            val base = codeChar(style); var code = base; var i = 0
            while (i < piece.length) {
                val c = piece[i]; if (c == '§' && i + 1 < piece.length) { val k = piece[i + 1].lowercaseChar(); if (k in "0123456789abcdef") code = k else if (k == 'r') code = base; i += 2; continue }
                plain.append(c); codes.append(code); i++
            }; Optional.empty()
        }, Style.EMPTY)
        return "§${plain.indexOf(name).let { if (it < 0) 'f' else codes[it] }}$name"
    }
}

object PetDisplay : Module(name = "Pet Display", description = "Current pet HUD and candy used on pets.", key = null) {
    private val candyOverlay by BooleanSetting("Candy On Item", true, desc = "Shows candy used on pets in slots.")
    private val candyTooltip by BooleanSetting("Candy In Tooltip", true, desc = "Adds the candy used line to pet tooltips.")
    private val autopetLevel by BooleanSetting("Autopet Level", true, desc = "Shows the pet's level in the Autopet popup.")
    private val autopetDungeons by BooleanSetting("Autopet Only In Dungeons", false, desc = "Only shows the Autopet popup in dungeons.")
    private val autopetSound = SoundOption(this, "block.note_block.pling", prefix = "Autopet ", start = false)
    private var savedPet by StringSetting("Last Pet", "", 128, "", "").hide()

    private val hud by HUD("Current Pet", "Shows your current pet.") { ex ->
        val name = if (ex) "§7[Lvl 100] §6Golden Dragon" else current ?: return@HUD 0 to 0; text(name, 1, 1); mc.font.width(name) + 2 to 1 + mc.font.lineHeight
    }.withStateHash { current?.let { com.engineerclient.hud.EngineerHudCache.mix(1L, it.hashCode()) } ?: 0L }

    private val autopetHud by HUD("Autopet Popup", "The pet an Autopet rule just equipped, for a few seconds.", true, 400, 150, 2f) { ex ->
        val name = if (ex) (if (autopetLevel) "§7[Lvl 100] " else "") + "§6Golden Dragon" else autopetShown?.takeIf { System.currentTimeMillis() < autopetUntil } ?: return@HUD 0 to 0
        text(name, 1, 1); mc.font.width(name) + 2 to 1 + mc.font.lineHeight
    }.withStateHash { val s = autopetShown; if (s != null && System.currentTimeMillis() < autopetUntil) com.engineerclient.hud.EngineerHudCache.mix(1L, s.hashCode()) else 0L }

    @Volatile private var autopetShown: String? = null; @Volatile private var autopetUntil = 0L
    private val candyLore = Regex("\\((\\d+)/10\\) Pet Candy Used"); private val candyCache = HashMap<String, Int>()
    private class CandyMemo(val name: Component, val candy: Int); private val candyMemo = IdentityHashMap<CustomData, CandyMemo>()

    init {
        on<LevelEvent.Load> { candyCache.clear(); candyMemo.clear() }
        ItemTooltipCallback.EVENT.register { stack, _, _, lines ->
            if (!enabled || !candyTooltip || !LocationUtils.isInSkyblock) return@register
            val candy = candyUsed(stack) ?: return@register; if (lines.any { "Pet Candy Used" in it.string }) return@register
            val at = lines.indexOfFirst { "MAX LEVEL" in it.string || "Progress to Level" in it.string }; val line = Component.literal("§a($candy/10) Pet Candy Used")
            if (at < 0) lines.add(1.coerceAtMost(lines.size), line) else if (at > 0 && lines[at - 1].string.isBlank()) lines.addAll(at, listOf(line, Component.empty())) else lines.add(at, line)
        }
    }

    val current: String? get() = ActivePet.name ?: savedPet.takeIf { it.isNotEmpty() }
    fun remember(pet: String) { if (savedPet != pet) { savedPet = pet; ModuleManager.saveModule(this) } }
    fun autopet(name: String, levelled: String) { if (enabled && (!autopetDungeons || DungeonUtils.inDungeons)) { autopetShown = if (autopetLevel) levelled else name; autopetUntil = System.currentTimeMillis() + 2500L; if (autopetHud.enabled) autopetSound.play() } }
    @JvmStatic fun countText(stack: ItemStack, vanilla: String?) = if (vanilla != null || !enabled || !candyOverlay || !LocationUtils.isInSkyblock) vanilla else (candyUsed(stack) ?: 0).let { if (it > 0) "§c$it" else vanilla }

    private fun candyUsed(stack: ItemStack): Int? {
        val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null; val name = stack.hoverName; candyMemo[data]?.let { if (it.name === name) return it.candy }
        val info = stack.customData.getString("petInfo").orElse(null) ?: return null; val key = name.string + info
        val candy = candyCache[key] ?: (runCatching { JsonParser.parseString(info).asJsonObject }.getOrNull()?.get("candyUsed")?.asInt ?: stack.loreString.firstNotNullOfOrNull { candyLore.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 0).also { if (candyCache.size >= 512) candyCache.clear(); candyCache[key] = it }
        if (candyMemo.size >= 512) candyMemo.clear(); candyMemo[data] = CandyMemo(name, candy); return candy
    }
}
