package com.engineerclient.skyblock

import adm.ec.settings.RenderableSetting.Companion.red
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSetting
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.sounds.SoundEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.ContainerContentsEvent
import adm.ec.events.SetSlotEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.utils.alert
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.ec.utils.lore
import adm.ec.utils.render.text
import adm.ec.skyblock.DungeonUtils
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvents
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.Item
import net.minecraft.world.entity.player.Inventory

object Arrows : Module(
    name = "Arrows",
    category = Category.SKYBLOCK,
    description = "Arrow tweaks: shortbows, quiver, poison, swap title, hit sound and hiding arrows.",
    key = null,
    toggled = true,
) {
    private val noPullback by BooleanSetting("No Shortbow Pullback", false, desc = "No bow pullback on shortbows on SkyBlock. Server-visible packet behavior.").red()

    private val quiverDropdown by DropdownSetting("Quiver", desc = "Quiver Display and Arrow Swap Title.")
    private val quiverDisplay by BooleanSetting("Quiver Display", false, desc = "Displays the number of arrows in your quiver.").withDependency { quiverDropdown }
    private val showName by BooleanSetting("Show Name", true, desc = "Shows the arrow type's name before the count.").withDependency { quiverDropdown && quiverDisplay }
    private val countColor by ColorSetting("Count Color", Colors.MINECRAFT_GREEN, true, desc = "The color of the arrow count.").withDependency { quiverDropdown && quiverDisplay }
    private val quiverHud by HUD("Quiver HUD", "Displays the number of arrows in your quiver.", false) { example ->
        if (!quiverDisplay) return@HUD 0 to 0
        val name = if (example) exampleName else quiverName ?: return@HUD 0 to 0
        val text = quiverLine(name, if (example) "100" else quiverCount)
        text(mc.font, text, 0, 0, -1)
        quiverSize
    }.withStateHash {
        if (!quiverDisplay || quiverName == null) 0L
        else com.engineerclient.hud.EngineerHudCache.mix(
            com.engineerclient.hud.EngineerHudCache.mix(quiverName.hashCode().toLong(), quiverCount.hashCode()),
            countColor.rgba xor (if (showName) 1 else 0)
        )
    }.withActiveWhen { quiverDisplay }.withDependency { quiverDropdown && quiverDisplay }
    private val lowArrows by NumberSetting("Low Arrow Alert", 0, 0..2880, 32, desc = "A title when the quiver drops below this; 0 is off.").withDependency { quiverDropdown }
    private val swapHud by HUD("Arrow Swap Title", "Shows your new arrow type when you swap arrows.", true, 400, 110, 2f) { example ->
        if (example) {
            text(mc.font, exampleSwap, 0, 0, -1)
            return@HUD mc.font.width(exampleSwap) to 9
        }
        if (ticks <= 0) return@HUD 0 to 0
        text(mc.font, arrow, 0, 0, -1)
        arrowSize
    }.also { it.value.enabled = true }.withStateHash {
        if (ticks <= 0) 0L else System.identityHashCode(arrow).toLong()
    }.withDependency { quiverDropdown }

    private val poisonDropdown by DropdownSetting("Poison", desc = "Arrow poison left in your inventory.")
    private val poisonDisplay by BooleanSetting("Poison Display", false, desc = "Twilight and Toxic Arrow Poison counts.").withDependency { poisonDropdown }
    private val poisonDungeons by BooleanSetting("Poison Only In Dungeons", false, desc = "Only shows it in dungeons.").withDependency { poisonDropdown && poisonDisplay }
    private val poisonHud by HUD("Poison HUD", "Twilight and Toxic Arrow Poison in your inventory.", false) { example ->
        if (!poisonDisplay || !example && poisonDungeons && !DungeonUtils.inDungeons) return@HUD 0 to 0
        var w = 0
        var h = 0
        for (p in Poison.entries) {
            val n = if (example) 64 else p.count
            if (n <= 0) continue
            val line = p.line(n)
            item(p.icon, 0, h)
            text(mc.font, line, 18, h + 4, -1, true)
            w = maxOf(w, 18 + mc.font.width(line))
            h += 16
        }
        w to h
    }.withStateHash {
        if (!poisonDisplay || (poisonDungeons && !DungeonUtils.inDungeons)) 0L
        else (Poison.TWILIGHT.count.toLong() shl 32) xor (Poison.TOXIC.count.toLong() and 0xFFFFFFFFL)
    }.withActiveWhen { poisonDisplay }.withDependency { poisonDropdown && poisonDisplay }
    private val lowPoison by NumberSetting("Low Poison Alert", 0, 0..256, 8, desc = "A title when a poison drops below this; 0 is off.").withDependency { poisonDropdown }

    private enum class Poison(val id: String, val item: Item, val label: String) {
        TWILIGHT("TWILIGHT_ARROW_POISON", Items.DYE.purple(), "§5Twilight§7: §f"),
        TOXIC("TOXIC_ARROW_POISON", Items.DYE.lime(), "§aToxic§7: §f");

        val icon: ItemStack by lazy(LazyThreadSafetyMode.NONE) { item.defaultInstance }
        var count = -1
        private var shown = -1
        private var text = ""

        fun line(n: Int): String {
            if (n != shown) { shown = n; text = label + n }
            return text
        }
    }

    // set while the count can't be kept (display and alert off, or no player yet); the tick recounts once either turns on
    private var poisonDirty = true

    // the inventory changed (applied, client thread): recount now, so the HUD and the alert see it the frame it lands (L08)
    private fun poisonChanged() {
        if (poisonDisplay || lowPoison > 0) countPoison() else poisonDirty = true
    }

    private fun countPoison() {
        val items = mc.player?.inventory?.nonEquipmentItems ?: run { poisonDirty = true; return }
        poisonDirty = false
        for (p in Poison.entries) {
            var n = 0
            for (i in items.indices) {
                val stack = items[i]
                if (stack.item === p.item && stack.itemId == p.id) n += stack.count
            }
            val was = p.count
            p.count = n
            if (n != was) com.engineerclient.EngineerClient.logger.debug("[ARROWS][POISON] {} {}->{}", p.name, was, n)
            val low = lowPoison
            if (low > 0 && was >= low && n < low) alert("§cLow ${p.label}$n")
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

    private val known = HashMap<String, Boolean>()
    private val swapped = Regex("^You set your selected arrow type to (.+)!$")
    private val arrowRegex = Regex("^Arrows Remaining: ([\\d,]+)$")
    private var arrow: Component = Component.empty()
    private var arrowSize = 0 to 9
    private var ticks = 0
    private var quiverName: Component? = null
    private var quiverCount = ""
    private var lowAlerted = false

    private val exampleName = Component.literal("Flint Arrow")
    private val exampleSwap = Component.literal("§aToxic Arrow Poison")

    private var lineName: Component? = null
    private var lineCount = ""
    private var lineShowName = false
    private var lineColor = 0
    private var line: FormattedCharSequence = FormattedCharSequence.EMPTY
    private var quiverSize = 0 to 9

    private fun quiverLine(name: Component, count: String): FormattedCharSequence {
        val named = showName
        val color = countColor.rgba and 0xFFFFFF
        if (name === lineName && count == lineCount && named == lineShowName && color == lineColor) return line
        lineName = name
        lineCount = count
        lineShowName = named
        lineColor = color
        line = (if (named) name.copy().append("§8x") else Component.literal(""))
            .append(Component.literal(count).withStyle(Style.EMPTY.withColor(TextColor.fromRgb(color))))
            .visualOrderText
        quiverSize = mc.font.width(line) to mc.font.lineHeight
        return line
    }

    init {
        on<MessageEvent.Chat> {
            if (!swapped.matches(text)) return@on
            arrow = component.siblings.getOrNull(1) ?: Component.literal(swapped.find(text)!!.groupValues[1])
            arrowSize = mc.font.width(arrow) to 9
            ticks = 20
        }

        on<TickEvent.End> {
            if (ticks > 0) ticks--
            if (poisonDirty && (poisonDisplay || lowPoison > 0)) countPoison()
        }

        on<SetSlotEvent> {
            if (slotIndex == quiverSlot()) readQuiver(itemStack)
            if (slots.getOrNull(slotIndex)?.container is Inventory) poisonChanged()
        }

        // warp/join sends full inventory at once, not per slot. Applied (client thread): the old network-thread hook marked the
        // count dirty BEFORE the items landed, so a tick between could count the old inventory and clear the flag (L08)
        on<ContainerContentsEvent> {
            poisonChanged()
            if (menu.containerId != 0 || (!quiverDisplay && lowArrows <= 0)) return@on
            readQuiver(menu.slots.getOrNull(quiverSlot())?.item ?: return@on)
        }

        SubscribeWhile.add(ArrowHitboxes, ArrowHitboxes::start, ArrowHitboxes::stop) { enabled && hitboxes }

        on<LevelEvent.Load> {
            for (p in Poison.entries) p.count = -1
            poisonDirty = true
            quiverName = null
            quiverCount = ""
        }
    }

    private fun quiverSlot() = if (DungeonUtils.inClear) 9 else 44

    private fun readQuiver(stack: ItemStack) {
        if (stack.item != Items.FEATHER && stack.item != Items.ARROW) return
        for (lore in stack.lore) {
            val count = arrowRegex.matchEntire(lore.string)?.groupValues?.get(1) ?: continue
            quiverName = stack.hoverName
            if (count != quiverCount) {
                quiverCount = count
                checkLow(count.replace(",", "").toIntOrNull() ?: return)
            }
            return
        }
    }

    private fun checkLow(count: Int) {
        val threshold = lowArrows
        if (threshold <= 0 || count >= threshold) { lowAlerted = false; return }
        if (lowAlerted) return
        lowAlerted = true
        alert("§cLow Arrows! §f$count left")
    }

    fun clears(item: ItemStack?): Boolean {
        if (!enabled || !noPullback || !adm.ec.skyblock.LocationUtils.isInSkyblock || item == null || item.isEmpty || !item.`is`(Items.BOW)) return false
        val id = item.itemId
        if (id.isEmpty()) return item.lore.any { "Shortbow: Instantly shoots!" in it.string }
        known[id]?.let { return it }
        return item.lore.any { "Shortbow: Instantly shoots!" in it.string }.also { known[id] = it }
    }

    private var hitEventId = ""
    private var hitEvent: SoundEvent? = null

    private fun hitEvent(): SoundEvent? {
        val id = if (hitPreset == HitSound.CUSTOM) hitId else hitPreset.id
        if (id != hitEventId) {
            hitEventId = id
            hitEvent = Identifier.tryParse(id.trim().lowercase())?.let(SoundEvent::createVariableRangeEvent)
        }
        return hitEvent
    }

    private fun playHit() {
        val event = hitEvent() ?: return
        val pitch = hitPitch + if (hitPitchSpread > 0f) (Math.random().toFloat() * 2f - 1f) * hitPitchSpread else 0f
        mc.soundManager.play(SimpleSoundInstance.forUI(event, pitch.coerceIn(0.1f, 2f), hitVolume))
    }

    @JvmStatic
    fun onSoundPlay(instance: SoundInstance): Boolean {
        if (!enabled || !hitSound || instance.identifier != SoundEvents.ARROW_HIT_PLAYER.location) return false
        if (hitPreset == HitSound.NONE) return true
        val event = hitEvent() ?: return false
        if (event.location == instance.identifier) return false
        playHit()
        return true
    }

    fun hidesGroundedArrows() = enabled && hideGroundedArrows

    fun hidesStuckArrows() = enabled && hideStuckArrows

    fun hidesOwnArrowsEnabled() = enabled && hideOwnArrows

    // own arrow, in flight, within 5 blocks
    fun hidesOwnArrow(arrow: AbstractArrow, inGround: Boolean): Boolean {
        if (!enabled || !hideOwnArrows || inGround) return false
        val me = mc.player ?: return false
        return arrow.owner === me && arrow.distanceToSqr(me) < 25.0
    }
}
