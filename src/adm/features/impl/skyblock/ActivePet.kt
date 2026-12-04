package com.adm.features.impl.skyblock

import com.adm.AdmMod.mc
import com.adm.events.MessageEvent
import com.adm.events.SetSlotEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.utils.lore
import com.adm.utils.loreString
import com.adm.utils.noControlCodes
import com.adm.utils.skyblock.LocationUtils
import com.engineerclient.p3sim.P3Sim
import com.engineerclient.terminals.ContainerContentsEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.world.item.ItemStack
import java.util.Optional

/** Equipping a loadout swaps the pet without naming it in chat: each loadout's pet, from its lore in the Loadouts menu. */
internal class LoadoutPets {
    private val pets = HashMap<String, String>()

    fun see(item: ItemStack) {
        val line = item.lore.firstOrNull { it.string.noControlCodes.startsWith("Pet: ") } ?: return
        val loadout = item.hoverName.string.noControlCodes.trim()
        val pet = ActivePet.petIn(line)
        if (pet == null) pets.remove(loadout) else pets[loadout] = pet
    }

    /** The pet a "You equipped Phoenix terms!" line put out; null for any other line, or a loadout with no pet. */
    fun equipped(message: String): String? =
        if (message.startsWith("You equipped ") && message.endsWith("!")) pets[message.substring(13, message.length - 1).trim()] else null

    companion object {
        /** The pet you have out, in the Loadouts menu. */
        const val WORN_SLOT = 21
    }
}

/** The pet you have out, whichever features are on. */
object ActivePet {
    /** With its colours and level when known, like "§7[Lvl 100] §6Golden Dragon"; null for none, or none seen yet. */
    @Volatile var name: String? = null
        private set(value) {
            field = value
            mc.execute { PetDisplay.remember(value ?: "") }
        }

    private val autopet = Regex("^Autopet equipped your \\[Lvl (\\d+)] (.+?)!(?: VIEW RULE)?$")
    private val summoned = Regex("^You summoned your (.+?)!$")
    private val despawned = Regex("^You despawned your (.+?)!$")

    private val loadouts = LoadoutPets()

    fun register() {
        on<MessageEvent.Chat> {
            if (message.startsWith("Autopet equipped your [Lvl ")) autopet.matchEntire(message)?.let { m ->
                val pet = colored(component, m.groupValues[2])
                val levelled = "§7[Lvl ${m.groupValues[1]}] $pet"
                name = levelled
                PetDisplay.autopet(pet, levelled)
                return@on
            }
            if (message.startsWith("You summoned your ")) summoned.matchEntire(message)?.let { m ->
                name = colored(component, m.groupValues[1])
                return@on
            }
            if (message.startsWith("You despawned your ") && despawned.matches(message)) {
                name = null
                return@on
            }
            if (!P3Sim.inSim) loadouts.equipped(message)?.let { name = it }
        }

        on<SetSlotEvent> {
            if (slotIndex >= menu.slots.size - 36) return@on
            val title = mc.gui.screen()?.title?.string ?: return@on
            if (title.endsWith("Loadouts")) return@on loadoutSlot(slotIndex, itemStack)
            if (title.startsWith("Pets") && itemStack.loreString.any { "Click to despawn" in it }) name = itemStack.hoverName.legacy()
        }

        on<ContainerContentsEvent> {
            if (mc.gui.screen()?.title?.string?.endsWith("Loadouts") != true) return@on
            for (i in 0 until menu.slots.size - 36) loadoutSlot(i, menu.slots[i].item)
        }

        // The tab list's Pet widget line, " [Lvl 100] Golden Dragon", gives the pet and its level without a summon.
        onReceive<ClientboundPlayerInfoUpdatePacket> {
            if (!LocationUtils.isInSkyblock || !actions().contains(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME)) return@onReceive
            for (entry in entries()) {
                val line = entry.displayName ?: continue
                if (!line.string.startsWith(" [Lvl ")) continue
                name = line.legacy().replaceFirst(" [Lvl ", "[Lvl ").let { if (it.startsWith("[")) "§7$it" else it }
                return@onReceive
            }
        }
        EventBus.subscribe(this)
    }

    private fun loadoutSlot(slot: Int, item: ItemStack) {
        if (item.isEmpty || P3Sim.inSim) return
        if (slot == LoadoutPets.WORN_SLOT) name = petIn(item.hoverName) else loadouts.see(item)
    }

    /** The "[Lvl 100] Phoenix" in [line], coloured; null if there's none. */
    internal fun petIn(line: Component): String? {
        val text = line.legacy()
        val at = text.indexOf("[Lvl ")
        return if (at < 0) null else "§7" + text.substring(at)
    }

    private val RGB = intArrayOf(
        0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
        0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
    )

    /** [name] with the colour it has in [component]. */
    private fun colored(component: Component, name: String): String {
        // The colour comes either as the style or as § codes inside the text
        val plain = StringBuilder()
        val codes = ArrayList<String>()
        component.visit(FormattedText.StyledContentConsumer<Unit> { style, piece ->
            val base = codeOf(style)
            var code = base
            var i = 0
            while (i < piece.length) {
                val c = piece[i]
                if (c == '§' && i + 1 < piece.length) {
                    val k = piece[i + 1].lowercaseChar()
                    if (k in "0123456789abcdef") code = "§$k" else if (k == 'r') code = base
                    i += 2
                    continue
                }
                plain.append(c)
                codes.add(code)
                i++
            }
            Optional.empty()
        }, Style.EMPTY)
        val at = plain.indexOf(name)
        return (if (at < 0) "§f" else codes[at]) + name
    }

    private fun codeOf(style: Style): String {
        val rgb = style.color?.value ?: return "§f"
        val i = RGB.indexOf(rgb)
        return if (i < 0) "§f" else "§" + "0123456789abcdef"[i]
    }

    private fun Component.legacy(): String {
        val out = StringBuilder()
        visit(FormattedText.StyledContentConsumer<Unit> { style, piece ->
            if (piece.isNotEmpty()) out.append(codeOf(style)).append(piece)
            Optional.empty()
        }, Style.EMPTY)
        return out.toString()
    }
}
