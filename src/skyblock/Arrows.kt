package com.engineerclient.skyblock

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.mixin.ArrowInGroundInvoker
import net.minecraft.client.resources.sounds.*
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.resources.Identifier
import net.minecraft.sounds.*
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.item.*

object ArrowHitboxes {
    private val arrows = ArrayList<AbstractArrow>()
    init {
        on<EntityEvent.Add> { (entity as? AbstractArrow)?.let(arrows::add) }
        on<EntityEvent.Remove> { if (entity is AbstractArrow) arrows.remove(entity) }
        on<LevelEvent.Load> { arrows.clear() }
        on<RenderExtractEvent> {
            if (arrows.isEmpty()) return@on; val color = Arrows.hitboxColor; arrows.removeIf { it.isRemoved }
            for (i in arrows.indices) { val a = arrows[i]; if (!(a as ArrowInGroundInvoker).`ec$isInGround`()) drawWireFrameBox(a.renderBoundingBox, color, 2f, true) }
        }
    }
    fun start() { arrows.clear(); mc.level?.entitiesForRendering()?.forEach { if (it is AbstractArrow) arrows += it } }
    fun stop() = arrows.clear()
}

object Arrows : Module("Arrows", null, Category.SKYBLOCK, "Arrow tweaks: shortbows, quiver, poison, swap title, hit sound and hiding arrows.", toggled = true) {
    private val noPullback by BooleanSetting("No Shortbow Pullback", false, desc = "No bow pullback on shortbows.")
    private val quiverDropdown by DropdownSetting("Quiver", desc = "Quiver Display and Arrow Swap Title.")
    private val quiverDisplay by BooleanSetting("Quiver Display", false, desc = "Displays the number of arrows in your quiver.").withDependency { quiverDropdown }
    private val showName by BooleanSetting("Show Name", true, desc = "Shows the arrow type's name before the count.").withDependency { quiverDropdown && quiverDisplay }
    private val countColor by ColorSetting("Count Color", Colors.MINECRAFT_GREEN, true, desc = "The color of the arrow count.").withDependency { quiverDropdown && quiverDisplay }
    private val quiverHud by HUD("Quiver HUD", "Displays the number of arrows in your quiver.", false) { ex ->
        if (!quiverDisplay) return@HUD 0 to 0
        val name = if (ex) exampleName else quiverName ?: return@HUD 0 to 0
        text(quiverLine(name, if (ex) "100" else quiverCount), 0, 0); quiverSize
    }.withStateHash {
        if (!quiverDisplay || quiverName == null) 0L
        else EngineerHudCache.mix(EngineerHudCache.mix(quiverName.hashCode().toLong(), quiverCount.hashCode()), countColor.rgba xor (if (showName) 1 else 0))
    }.withDependency { quiverDropdown && quiverDisplay }
    private val lowArrows by NumberSetting("Low Arrow Alert", 0, 0..2880, 32, desc = "A title when the quiver drops below this; 0 is off.").withDependency { quiverDropdown }
    private val swapHud by HUD("Arrow Swap Title", "Shows your new arrow type when you swap arrows.", true, 400, 110, 2f) { ex ->
        if (ex) { text(mc.font, exampleSwap, 0, 0, -1); return@HUD mc.font.width(exampleSwap) to 9 }
        if (ticks <= 0) return@HUD 0 to 0
        text(mc.font, arrow, 0, 0, -1); arrowSize
    }.also { it.value.enabled = true }.withStateHash { if (ticks <= 0) 0L else System.identityHashCode(arrow).toLong() }.withDependency { quiverDropdown }

    private val poisonDropdown by DropdownSetting("Poison", desc = "Arrow poison left in your inventory.")
    private val poisonDisplay by BooleanSetting("Poison Display", false, desc = "Twilight and Toxic Arrow Poison counts.").withDependency { poisonDropdown }
    private val poisonDungeons by BooleanSetting("Poison Only In Dungeons", false, desc = "Only shows it in dungeons.").withDependency { poisonDropdown && poisonDisplay }
    private val poisonHud by HUD("Poison HUD", "Twilight and Toxic Arrow Poison in your inventory.", false) { ex ->
        if (!poisonDisplay || !ex && poisonDungeons && !DungeonUtils.inDungeons) return@HUD 0 to 0
        var w = 0; var h = 0
        for (p in Poison.entries) {
            val n = if (ex) 64 else p.count; if (n <= 0) continue
            val l = p.line(n); item(p.icon, 0, h); text(mc.font, l, 18, h + 4, -1, true); w = maxOf(w, 18 + mc.font.width(l)); h += 16
        }
        w to h
    }.withStateHash {
        if (!poisonDisplay || (poisonDungeons && !DungeonUtils.inDungeons)) 0L else (Poison.TWILIGHT.count.toLong() shl 32) xor (Poison.TOXIC.count.toLong() and 0xFFFFFFFFL)
    }.withDependency { poisonDropdown && poisonDisplay }
    private val lowPoison by NumberSetting("Low Poison Alert", 0, 0..256, 8, desc = "A title when a poison drops below this; 0 is off.").withDependency { poisonDropdown }

    private enum class Poison(val id: String, val item: Item, val label: String) {
        TWILIGHT("TWILIGHT_ARROW_POISON", Items.DYE.purple(), "§5Twilight§7: §f"), TOXIC("TOXIC_ARROW_POISON", Items.DYE.lime(), "§aToxic§7: §f");
        val icon: ItemStack by lazy(LazyThreadSafetyMode.NONE) { item.defaultInstance }
        var count = -1; private var shown = -1; private var text = ""
        fun line(n: Int): String { if (n != shown) { shown = n; text = label + n }; return text }
    }

    private var poisonDirty = true
    private fun countPoison() {
        poisonDirty = false; val items = mc.player?.inventory?.nonEquipmentItems ?: return
        for (p in Poison.entries) {
            var n = 0; for (i in items.indices) if (items[i].item === p.item && items[i].itemId == p.id) n += items[i].count
            val was = p.count; p.count = n; if (lowPoison > 0 && was >= lowPoison && n < lowPoison) alert("§cLow ${p.label}$n")
        }
    }

    private val hitSoundDropdown by DropdownSetting("Hit Sound", desc = "Arrow Hit Sound.")
    enum class HitSound(private val label: String, val id: String) {
        CUSTOM("Custom", ""), NONE("None", ""), HARP("Harp", "block.note_block.harp"), PLING("Pling", "block.note_block.pling"),
        BELL("Bell", "block.note_block.bell"), CHIME("Chime", "block.note_block.chime"), BIT("Bit", "block.note_block.bit"),
        BASS("Bass", "block.note_block.bass"), HAT("Hat", "block.note_block.hat"), ORB("Orb", "entity.experience_orb.pickup"),
        LEVEL("Level Up", "entity.player.levelup"), ANVIL("Anvil", "block.anvil.land"), BLAZE("Blaze", "entity.blaze.hurt"),
        BREAK("Glass", "block.glass.break"), HOWL("Wolf Howl", "engineerclient:wolf-howl");
        override fun toString() = label
    }
    private val hitSound by BooleanSetting("Arrow Hit Sound", false, desc = "Replaces the arrow hit sound with a sound of your choice.").withDependency { hitSoundDropdown }
    private val hitPreset by SelectorSetting("Hit Sound Type", HitSound.CUSTOM, desc = "A sound from the list, none, or Custom for any sound id.").withDependency { hitSoundDropdown && hitSound }
    private val hitId by StringSetting("Hit Sound", "block.note_block.harp", 64, desc = "Sound id, as /playsound takes it.", placeholder = "block.note_block.harp").withDependency { hitSoundDropdown && hitSound && hitPreset == HitSound.CUSTOM }
    private val hitPitch by NumberSetting("Hit Sound Pitch", 1f, 0.1..2.0, 0.01f, desc = "Pitch of the sound.").withDependency { hitSoundDropdown && hitSound && hitPreset != HitSound.NONE }
    private val hitPitchSpread by NumberSetting("Hit Sound Pitch Spread", 0f, 0.0..0.5, 0.01f, desc = "Random pitch change each hit, so hits sound apart.").withDependency { hitSoundDropdown && hitSound && hitPreset != HitSound.NONE }
    private val hitVolume by NumberSetting("Hit Sound Volume", 1f, 0.1..1.0, 0.01f, desc = "Volume of the sound.").withDependency { hitSoundDropdown && hitSound && hitPreset != HitSound.NONE }
    private val playHit by ActionSetting("Play Hit Sound", desc = "Plays the sound.") { playHit() }.withDependency { hitSoundDropdown && hitSound && hitPreset != HitSound.NONE }

    private val hitboxDropdown by DropdownSetting("Hitboxes", desc = "Arrow hitboxes.")
    private val hitboxes by BooleanSetting("Arrow Hitboxes", false, desc = "Outlines the hitbox of every arrow in flight.").withDependency { hitboxDropdown }
    val hitboxColor by ColorSetting("Hitbox Color", Colors.MINECRAFT_AQUA.copy(), true, desc = "The arrow hitbox color.").withDependency { hitboxDropdown && hitboxes }
    private val hideDropdown by DropdownSetting("Hide Arrows", desc = "Arrows that are not drawn.")
    private val hideGroundedArrows by BooleanSetting("Hide Grounded Arrows", true, desc = "Arrows stuck in blocks are not drawn.").withDependency { hideDropdown }
    private val hideStuckArrows by BooleanSetting("Hide Stuck Arrows", true, desc = "No arrows stuck in players.").withDependency { hideDropdown }
    private val hideOwnArrows by BooleanSetting("Hide Own Arrows Nearby", true, desc = "Arrows you shoot are not drawn while they fly within 5 blocks of you.").withDependency { hideDropdown }

    private val known = HashMap<String, Boolean>(); private val swapped = Regex("^You set your selected arrow type to (.+)!$")
    private val arrowRegex = Regex("^Arrows Remaining: ([\\d,]+)$"); private var arrow: Component = Component.empty()
    private var arrowSize = 0 to 9; private var ticks = 0; private var quiverName: Component? = null; private var quiverCount = ""
    private var lowAlerted = false; private val exampleName = Component.literal("Flint Arrow"); private val exampleSwap = Component.literal("§aToxic Arrow Poison")
    private var lineName: Component? = null; private var lineCount = ""; private var lineShowName = false; private var lineColor = 0
    private var line: FormattedCharSequence = FormattedCharSequence.EMPTY; private var quiverSize = 0 to 9

    private fun quiverLine(name: Component, count: String): FormattedCharSequence {
        val named = showName; val color = countColor.rgba and 0xFFFFFF
        if (name === lineName && count == lineCount && named == lineShowName && color == lineColor) return line
        lineName = name; lineCount = count; lineShowName = named; lineColor = color
        line = (if (named) name.copy().append("§8x") else Component.literal("")).append(Component.literal(count).withStyle(Style.EMPTY.withColor(TextColor.fromRgb(color)))).visualOrderText
        quiverSize = mc.font.width(line) to mc.font.lineHeight; return line
    }

    init {
        on<MessageEvent.Chat> {
            val m = swapped.matchEntire(message) ?: return@on
            arrow = component.siblings.getOrNull(1) ?: Component.literal(m.groupValues[1]); arrowSize = mc.font.width(arrow) to 9; ticks = 20
        }
        on<TickEvent.End> { if (ticks > 0) ticks--; if (poisonDirty && (poisonDisplay || lowPoison > 0)) countPoison() }
        on<SetSlotEvent> { if (slotIndex == quiverSlot()) readQuiver(itemStack); if (!poisonDirty && slots.getOrNull(slotIndex)?.container is Inventory) poisonDirty = true }
        onReceive<ClientboundContainerSetContentPacket> {
            poisonDirty = true; if (containerId() != 0 || (!quiverDisplay && lowArrows <= 0)) return@onReceive
            items().getOrNull(quiverSlot())?.let { s -> mc.execute { readQuiver(s) } }
        }
        SubscribeWhile.add(ArrowHitboxes, ArrowHitboxes::start, ArrowHitboxes::stop) { enabled && hitboxes }
        on<LevelEvent.Load> { for (p in Poison.entries) p.count = -1; poisonDirty = true; quiverName = null; quiverCount = "" }
    }

    private fun quiverSlot() = if (DungeonUtils.inClear) 9 else 44
    private fun readQuiver(stack: ItemStack) {
        if (stack.item != Items.FEATHER && stack.item != Items.ARROW) return
        for (lore in stack.lore) {
            val count = arrowRegex.matchEntire(lore.string)?.groupValues?.get(1) ?: continue; quiverName = stack.hoverName
            if (count != quiverCount) {
                quiverCount = count; val n = count.replace(",", "").toIntOrNull() ?: return
                if (lowArrows <= 0 || n >= lowArrows) lowAlerted = false else if (!lowAlerted) { lowAlerted = true; alert("§cLow Arrows! §f$n left") }
            }
            return
        }
    }

    fun clears(item: ItemStack?): Boolean {
        if (!enabled || !noPullback || item == null || item.isEmpty || !item.`is`(Items.BOW)) return false
        val id = item.itemId; return known[id] ?: item.lore.any { "Shortbow: Instantly shoots!" in it.string }.also { known[id] = it }
    }

    private var hitEventId = ""; private var hitEvent: SoundEvent? = null
    private fun hitEvent(): SoundEvent? {
        val id = if (hitPreset == HitSound.CUSTOM) hitId else hitPreset.id
        if (id != hitEventId) { hitEventId = id; hitEvent = Identifier.tryParse(id.trim().lowercase())?.let(SoundEvent::createVariableRangeEvent) }
        return hitEvent
    }
    private fun playHit() {
        val event = hitEvent() ?: return
        val pitch = hitPitch + if (hitPitchSpread > 0f) (Math.random().toFloat() * 2f - 1f) * hitPitchSpread else 0f
        mc.soundManager.play(SimpleSoundInstance.forUI(event, pitch.coerceIn(0.1f, 2f), hitVolume))
    }

    @JvmStatic fun onSoundPlay(instance: SoundInstance): Boolean {
        if (!enabled || !hitSound || instance.identifier != SoundEvents.ARROW_HIT_PLAYER.location) return false
        if (hitPreset == HitSound.NONE) return true
        val event = hitEvent() ?: return false; if (event.location == instance.identifier) return false
        playHit(); return true
    }

    fun hidesGroundedArrows() = enabled && hideGroundedArrows
    fun hidesStuckArrows() = enabled && hideStuckArrows
    fun hidesOwnArrowsEnabled() = enabled && hideOwnArrows
    fun hidesOwnArrow(arrow: AbstractArrow, inGround: Boolean) = enabled && hideOwnArrows && !inGround && mc.player?.let { arrow.owner === it && arrow.distanceToSqr(it) < 25.0 } == true
}
