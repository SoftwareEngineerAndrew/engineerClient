package com.adm.features.impl.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.render.ItemStateRenderer.Companion.drawItemStack
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.MasksUsed
import com.engineerclient.party.PartyChat
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack

object InvincibilityTimer : Module("Invincibility Timer", description = "Provides visual information about your invincibility items.") {
    private val invincibilityAlert by BooleanSetting("Invincibility Alert", true, desc = "Plays a sound when you get invincibility.")
    private val invincibilityAnnounce by BooleanSetting("Announce Invincibility", true, desc = "Announces when you get invincibility.")
    private val readyAlert by BooleanSetting("Ready Alert", true, desc = "Shows a title when an item's cooldown ends.")
    private val onlyInDungeons by BooleanSetting("Only In Dungeons", true, "Only proc invincibility timers while in a dungeon")
    private val maskCat by DropdownSetting("Displayed Items", desc = "Which invincibility items are shown in the HUD.")
    private val showSpirit by BooleanSetting("Show Spirit Mask", true, desc = "Shows the Spirit Mask in the HUD.").withDependency { maskCat }
    private val showBonzo by BooleanSetting("Show Bonzo Mask", true, desc = "Shows the Bonzo Mask in the HUD.").withDependency { maskCat }
    private val showPhoenix by BooleanSetting("Show Phoenix Pet", true, desc = "Shows the Phoenix Pet in the HUD.").withDependency { maskCat }

    private val hud by HUD(name, "Shows the invincibility time in the HUD.") { ex ->
        if (!ex && onlyInDungeons && !DungeonUtils.inDungeons) return@HUD 0 to 0
        val worn = wornMask(); var row = 0; var width = 0
        for (i in items.indices) if (ex || listed(i)) {
            val item = items[i]; drawItemStack(item.icon, 0, row * 14 - 1); val y = row * 14 + 3
            if (worn != null && worn === item) fill(14, y, 15, y + 9, equippedMaskColor.rgba)
            width = maxOf(width, textDim(item.label(), 16, y, item.labelColor()).first); row++
        }
        if (row == 0) 0 to 0 else width + 20 to row * 14
    }.withStateHash {
        if (onlyInDungeons && !DungeonUtils.inDungeons) return@withStateHash 0L
        var h = EngineerHudCache.mix(System.identityHashCode(wornMask()).toLong(), equippedMaskColor.rgba)
        for (i in items.indices) { val show = listed(i); h = EngineerHudCache.mix(h, if (show) 1 else 0); if (show) h = EngineerHudCache.mix(EngineerHudCache.mix(h, items[i].savedLeft), items[i].cooldownLeft) }
        h
    }
    init { hud.leftAlign = true }

    private val showOnlyInBoss by com.engineerclient.hud.PhaseSetting("Only In Boss", hud, com.engineerclient.hud.HudPhaseRules.BOSS, false, desc = "Shows the timers only in the boss fight.")
    private val showWhen by SelectorSetting("Show", ShowWhen.ALWAYS, "Controls when invincibility items are shown.")
    private val equippedMaskColor by ColorSetting("Equipped Mask", Colors.MINECRAFT_DARK_PURPLE, desc = "Color of the equipped mask in the HUD. (Bonzo/Spirit)")
    private val itemCat by DropdownSetting("Cooldown On Item", desc = "Options to show cooldown on the item slot itself.")
    private val showOnItem by BooleanSetting("Show on Item", false, "Renders the cooldown on the spirit mask and bonzo mask items").withDependency { itemCat }
    private val durability by BooleanSetting("Display As Durability", false, "True: durability, False: colored vertical slide").withDependency { itemCat }
    private val cdColor by ColorSetting("Cooldown Color", Colors.gray38, false, "Color of the cooldown").withDependency { itemCat }

    private class Saver(val label: String, val savedTicks: Int, val cooldownSeconds: Int, texture: String, vararg val maskIds: String) {
        val icon: ItemStack by lazy { createSkullStack(texture) }; @Volatile var savedLeft = 0; @Volatile var cooldownLeft = 0
        private var shownKey = Long.MIN_VALUE; private var shown = ""
        fun label(): String { val key = (savedLeft.toLong() shl 32) or (cooldownLeft.toLong() and 0xFFFFFFFFL); if (key != shownKey) { shownKey = key; shown = if (savedLeft > 0) seconds(savedLeft) else if (cooldownLeft > 0) seconds(cooldownLeft) else "✔" }; return shown }
        fun labelColor() = if (savedLeft > 0) Colors.MINECRAFT_GOLD else if (cooldownLeft > 0) Colors.MINECRAFT_RED else Colors.MINECRAFT_GREEN
    }
    private val spirit = Saver("Spirit", 60, 30, "9bbe721d7ad8ab965f08cbec0b834f779b5197f79da4aea3d13d253ece9dec2", "SPIRIT_MASK", "STARRED_SPIRIT_MASK")
    private val bonzo = Saver("Bonzo", 60, 180, "12716ecbf5b8da00b05f316ec6af61e8bd02805b21eb8e440151468dc656549c", "BONZO_MASK", "STARRED_BONZO_MASK")
    private val phoenix = Saver("Phoenix", 60, 60, "66b1b59bc890c9c97527787dde20600c8b86f6b9912d51a6bfcdb0e4c2aa3c97")
    private val items = arrayOf(spirit, bonzo, phoenix)
    private fun seconds(t: Int) = "${t / 20}.${((t % 20) * 5).toString().padStart(2, '0')}s"
    private fun listed(i: Int) = MasksUsed.shows(i, when (i) { 0 -> showSpirit; 1 -> showBonzo; else -> showPhoenix }) && when (showWhen) { ShowWhen.ALWAYS -> true; ShowWhen.ANY -> items[i].savedLeft > 0 || items[i].cooldownLeft > 0; ShowWhen.WHEN_ACTIVE -> items[i].savedLeft > 0; ShowWhen.ON_COOLDOWN -> items[i].cooldownLeft > 0 }
    private fun wornMask() = mc.player?.getItemBySlot(EquipmentSlot.HEAD)?.itemId?.let { id -> if (id in spirit.maskIds) spirit else if (id in bonzo.maskIds) bonzo else null }
    fun wearingMask() = wornMask() != null
    private fun savedBy(msg: String) = when { msg == "Second Wind Activated! Your Spirit Mask saved your life!" -> spirit; msg == "Your Phoenix Pet saved you from certain death!" -> phoenix; msg.startsWith("Your ") && msg.endsWith("Bonzo's Mask saved your life!") && (msg.length == 34 || (msg.length == 36 && msg[6] == ' ' && msg[5] != '\n' && msg[5] != '\r')) -> bonzo; else -> null }
    private fun helmetCooldownSeconds(): Int? {
        val lines = mc.player?.getItemBySlot(EquipmentSlot.HEAD)?.lore ?: return null
        for (i in lines.indices.reversed()) { val l = lines[i].string; if (l.length > 11 && l.startsWith("Cooldown: ") && l.endsWith('s')) l.substring(10, l.length - 1).takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.let { return it } }
        return null
    }
    init {
        on<TickEvent.Server> { for (it in items) { if (it.cooldownLeft > 0 && --it.cooldownLeft == 0 && readyAlert) mc.execute { alert("§a${it.label} Ready!") }; if (it.savedLeft > 0) it.savedLeft-- } }
        on<MessageEvent.Chat> {
            if (onlyInDungeons && !DungeonUtils.inDungeons) return@on; val item = savedBy(message) ?: return@on; MasksUsed.markUsed(items.indexOf(item))
            item.savedLeft = item.savedTicks; item.cooldownLeft = ((if (item === bonzo) helmetCooldownSeconds() else null) ?: item.cooldownSeconds) * 20
            if (invincibilityAnnounce) PartyChat.say("${item.label} Procced! (${items.count { it.cooldownLeft > 0 }}/${items.size})"); if (invincibilityAlert) alert(item.label)
        }
        on<LevelEvent.Load> { resetTimers(); MasksUsed.clearUsed() }
        on<GuiEvent.RenderSlot> {
            if (!showOnItem || (spirit.cooldownLeft <= 0 && bonzo.cooldownLeft <= 0)) return@on
            val st = slot.item; val id = st.itemId; val mask = if (id in spirit.maskIds) spirit else if (id in bonzo.maskIds) bonzo else return@on
            val left = 1 - mask.cooldownLeft.toDouble() / (mask.cooldownSeconds * 20); if (left >= 1) return@on; guiGraphics.fakeItem(st, slot.x, slot.y)
            if (durability) { guiGraphics.fill(slot.x + 2, slot.y + 13, slot.x + 14, slot.y + 15, Colors.BLACK.rgba); guiGraphics.fill(slot.x + 2, slot.y + 13, slot.x + 14 - (left * 12).toInt(), slot.y + 14, cdColor.rgba) } else guiGraphics.fill(slot.x, slot.y + (left * 16).toInt(), slot.x + 16, slot.y + 16, cdColor.rgba)
            cancel()
        }
    }
    fun resetTimers() { for (it in items) { it.savedLeft = 0; it.cooldownLeft = 0 } }
    private enum class ShowWhen { ALWAYS, ANY, WHEN_ACTIVE, ON_COOLDOWN }
}
