package com.adm.features.impl.skyblock

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Module
import com.adm.features.impl.boss.WitherDragons
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.SplitsManager.currentRows
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.engineerclient.splits.SplitsLook
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.network.protocol.game.*
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.phys.AABB
import kotlin.math.*

object CommandKeybinds : Module(name = "Command Keybinds", description = "Various keybinds for common skyblock commands.", key = null) {
    private fun bind(name: String, desc: String, command: String) = KeybindSetting(name, InputConstants.UNKNOWN, desc = desc).onPress { if (enabled && LocationUtils.isInSkyblock) sendCommand(command) }
    private val pets by bind("Pets", "Opens the pets menu.", "pets"); private val storage by bind("Storage", "Opens the storage menu.", "storage")
    private val armorSets by bind("Armor Wardrobe", "Opens the armor wardrobe menu.", "armor"); private val equipmentSets by bind("Equip Wardrobe", "Opens the equipment wardrobe menu.", "equipment")
    private val loadouts by bind("Loadouts", "Opens the loadouts menu.", "loadout"); private val stats by bind("Stats", "Opens the stats menu.", "stats")
    private val dhub by bind("Dungeon Hub", "Warps to the dungeon hub.", "warp dungeon_hub"); private val potion by bind("Potion Bag", "Open the potion bag.", "potionbag")
}

object Splits : Module(name = "Splits", description = "Provides visual timers for Kuudra and Dungeons.") {
    private val hud by HUD("Splits Display HUD", "Shows timers for each split.") { ex ->
        val tw = 75 + if (showTickTime) 20 else -20
        if (ex) {
            val lw = floor7SplitGroup.maxOf { getStringWidth("${it.name}:") }; val te = "59m 59s" + if (showTickTime) " §8(§759.9§8)" else ""; val tot = lw + 4 + tw + 2
            floor7SplitGroup.forEachIndexed { i, s -> if (fixedWidth) { text("${s.name}:", 0, i * 9, Colors.WHITE); text(te, tot - getStringWidth(te) - 2, i * 9, Colors.WHITE) } else text("${s.name}: $te", 0, i * 9, Colors.WHITE) }
            return@HUD tot to 9 * floor7SplitGroup.size
        }
        val rows = currentRows(); if (rows.isEmpty()) return@HUD 0 to 0
        val segs = rows.dropLast(1); val lw = segs.maxOfOrNull { getStringWidth(it.name) } ?: 0; val tot = lw + 4 + tw + 2; val disp = ArrayList<SplitRow>(segs.size + 1)
        segs.forEachIndexed { i, r -> disp.add(r); if (bossEntrySplit && i == 2 && rows.size > 3) disp.add(SplitRow("§9Boss Entry", segs.take(3).sumOf { it.time }, segs.take(3).sumOf { it.tickTime }, false)) }
        var y = 0; for (r in disp) if (r.time != 0L || show0Time) {
            val t = formatTime(r.time); val dt = if (showTickTime) "$t §8(§7${(r.tickTime / 20f).toFixed()}§8)" else t
            text(r.name, 0, y, Colors.WHITE); text(dt, if (fixedWidth) lw + 4 + tw - getStringWidth(dt) else lw + 4, y, Colors.WHITE); y += 9
        }
        tot to y
    }.withStateHash { SplitsLook.hash() }

    private val fixedWidth by BooleanSetting("Fixed Width", true, desc = "Always use a fixed HUD width, right-aligning the times.")
    private val bossEntrySplit by BooleanSetting("Boss Entry Split", true, desc = "Split for boss entry.")
    private val show0Time by BooleanSetting("Show 0 splits", false, desc = "Shows splits which have their time at 0.")
    val showTickTime by BooleanSetting("Show Tick Time", true, desc = "Show tick-based time alongside real time.")
    val splitLocation by SelectorSetting("Location", SplitLocation.BOTH, desc = "Which areas to show splits in.")
    enum class SplitLocation { BOTH, DUNGEONS_ONLY, KUUDRA_ONLY }
    val kuudraT5PBs = PersonalBest(this, "KuudraT5"); val kuudraT4PBs = PersonalBest(this, "KuudraT4"); val kuudraT3PBs = PersonalBest(this, "KuudraT3")
    val kuudraT2PBs = PersonalBest(this, "KuudraT2"); val kuudraT1PBs = PersonalBest(this, "KuudraT1")
    val dungeonPBsList = (listOf("E") + (1..7).map { "F$it" } + (1..7).map { "M$it" }).map { PersonalBest(this, "Dungeon$it") }
}

object Ragnarock : Module(name = "Ragnarock", description = "Ragnarock cast alerts and a channel and strength timer.") {
    private val castAlert by BooleanSetting("Cast alert", true, "Alerts when you cast Ragnarock.")
    private val cancelAlert by BooleanSetting("Cancel alert", true, "Alerts when Ragnarock is cancelled.")
    private val strengthGainedMessage by BooleanSetting("Strength gained", true, "Shows Ragnarock strength gained.")
    private val announceStrengthGained by BooleanSetting("Announce strength", false, "Announce gained strength in party chat").withDependency { strengthGainedMessage }
    private val ragDragonTimer by BooleanSetting("Rag in dragon spawn", true, "Shows when to rag for the next M7 dragon.")
    private val timerPrefix by BooleanSetting("Timer Prefix", true, "\"Rag:\" in front of the timer.")
    private val hud by HUD("Rag Timer HUD", "Shows the Ragnarock channel and strength time.") { ex ->
        textDim(if (ex) rag("§e") + "§fcasting 2.15s" else hudText() ?: return@HUD 0 to 0, 0, 0, Colors.WHITE)
    }.withStateHash { EngineerHudCache.tickWhile(castStart >= 0 || buffStart >= 0 || ragDragonTimer && WitherDragons.nextSpawnTicks() >= 0) }

    private var tick = 0L; private var clicked = -1L; private var castStart = -1L; private var buffStart = -1L
    private val castSounds: Set<Identifier> by lazy { SoundEvents.WOLF_SOUNDS.values.mapTo(HashSet()) { it.adultSounds().deathSound().value().location() } }
    private fun rag(color: String) = if (ClickGUIModule.timerPrefixes && timerPrefix) "${color}Rag: " else ""
    private fun near(x: Double, y: Double, z: Double, r: Double): Boolean = (mc.player?.distanceToSqr(x, y, z) ?: return false) <= r * r
    private fun cancelled() { clicked = -1; if (castStart >= 0) { castStart = -1; if (cancelAlert) alert("§cRagnarock Cancelled!") } }
    private fun hudText() = when {
        castStart >= 0 -> rag("§e") + "§fcasting ${((60 - (tick - castStart)).coerceAtLeast(0) / 20f).toFixed(2)}s"
        buffStart >= 0 -> rag("§c") + "§a${((200 - (tick - buffStart)) / 20f).toFixed(2)}s"
        ragDragonTimer -> WitherDragons.nextSpawnTicks().takeIf { it >= 0 }?.let { (it - 60).let { l -> if (l > 0) "§6Rag in §f${(l / 20f).toFixed(2)}s" else "§aRag now!" } }
        else -> null
    }
    init {
        on<MessageEvent.Chat> { if (message == "Ragnarock was cancelled due to being hit!" || message == "Ragnarock was cancelled due to taking damage!") cancelled() }
        on<MessageEvent.Overlay> { if ("CANCELLED" in message) cancelled() }
        onSend<ServerboundUseItemPacket> { if (mc.player?.mainHandItem?.itemId == "RAGNAROCK_AXE") clicked = tick }
        on<TickEvent.Server> { tick++; if (castStart >= 0 && tick - castStart > 100) castStart = -1; if (buffStart >= 0 && tick - buffStart >= 200) buffStart = -1 }
        on<LevelEvent.Load> { clicked = -1; castStart = -1; buffStart = -1 }
        onReceive<ClientboundSoundPacket> {
            val loc = sound.value().location()
            if (abs(pitch - 2f) < 0.01f && abs(volume - 0.55f) < 0.01f && loc.path == "block.lever.click" && near(x, y, z, 2.0)) {
                if (castStart < 0 && clicked >= 0 && tick - clicked <= ServerUtils.averagePing / 50 + 4) castStart = tick; return@onReceive
            }
            if (pitch != 1.4920635f || loc !in castSounds || !near(x, y, z, 3.0) || (castStart < 0 && (clicked < 0 || tick - clicked > 100))) return@onReceive
            castStart = -1; clicked = -1; buffStart = tick; if (castAlert) alert("§aCasted Rag"); if (!strengthGainedMessage) return@onReceive
            val gained = ((mc.player?.mainHandItem?.takeIf { it.itemId == "RAGNAROCK_AXE" } ?: return@onReceive).strength * 1.5).toInt()
            modMessage("§7Gained strength: §4$gained"); if (announceStrengthGained) PartyChat.say("Gained strength from Ragnarock: $gained")
        }
    }
}

object SpringBoots : Module(name = "Spring Boots", description = "Shows the current jump height of your spring boots.") {
    private val hud by HUD("Spring Boots", "Shows how high you will jump.") { ex ->
        val blocks = height; if (blocks == 0f && !ex) return@HUD NONE; val pct = showPercent
        if (blocks != labelFor || pct != labelPercent || label.isEmpty()) {
            labelFor = blocks; labelPercent = pct
            label = (when { blocks <= 13.5 -> "§c"; blocks <= 22.5 -> "§e"; blocks <= 33.0 -> "§6"; blocks <= 43.5 -> "§a"; else -> "§b" }) + if (pct) "${(blocks * 100 / 61f).roundToInt()}%" else blocks
            labelX = 1 + mc.font.width("Height: "); labelSize = (labelX + mc.font.width(label)) to mc.font.lineHeight
        }
        text("Height: ", 1, 1, Colors.MINECRAFT_LIGHT_PURPLE, true); text(label, labelX, 1, Colors.WHITE, true); labelSize
    }.withStateHash { if (height == 0f) 0L else height.toRawBits().toLong() }

    private val boxColor by ColorSetting("Box Color", Colors.MINECRAFT_RED, true, desc = "Color of the landing box.")
    private val boxStyle by SelectorSetting("Box Style", BoxStyle.OUTLINE, desc = "Style of the landing box.")
    private val throughWalls by BooleanSetting("Through Walls", true, desc = "Draws the box through blocks.")
    private val showPercent by BooleanSetting("Show Percent", false, desc = "Shows the charge as a percent of the highest jump.")

    private var label = ""; private var labelFor = 0f; private var labelPercent = false; private var labelX = 0; private var labelSize = 0 to 0; private val NONE = 0 to 0
    private val HEIGHTS = floatArrayOf(0f, 3f, 6.5f, 9f, 11.5f, 13.5f, 16f, 18f, 19f, 20.5f, 22.5f, 25f, 26.5f, 28f, 29f, 30f, 31f, 33f, 34f, 35.5f, 37f, 38f, 39.5f, 40f, 41f, 42.5f, 43.5f, 44f, 45f, 46f, 47f, 48f, 49f, 50f, 51f, 52f, 53f, 54f, 55f, 56f, 57f, 58f, 59f, 60f, 61f)
    private val HIGH_PITCHES = floatArrayOf(0.82539684f, 0.8888889f, 0.93650794f, 1.0476191f, 1.1746032f, 1.3174603f, 1.7777778f)
    private var lowSteps = 0; private var highSteps = 0; private var serverSneak = false; @Volatile private var height = 0f
    private fun reset() { lowSteps = 0; highSteps = 0; height = 0f }; private val onLaunch = Runnable { reset() }
    init {
        onReceive<ClientboundSoundPacket> {
            if (!LocationUtils.isInSkyblock) return@onReceive; val id = sound.value().location()
            if (SoundEvents.NOTE_BLOCK_PLING.`is`(id)) {
                val p = pitch; if (p != 0.6984127f && HIGH_PITCHES.none { it == p }) return@onReceive
                mc.execute { val pl = mc.player ?: return@execute; if (!serverSneak || !pl.onGround() || !EquipmentSlot.FEET.isItem("SPRING_BOOTS")) return@execute; if (p == 0.6984127f) { if (lowSteps < 2) lowSteps++ } else highSteps++; height = HEIGHTS[(lowSteps + highSteps).coerceIn(0, HEIGHTS.size - 1)] }
            } else if (id == SoundEvents.FIREWORK_ROCKET_LAUNCH.location() && (pitch == 0.0952381f || pitch == 1.6984127f)) mc.execute(onLaunch)
        }
        onSend<ServerboundPlayerInputPacket> { serverSneak = input().shift(); if (!serverSneak && (lowSteps != 0 || highSteps != 0)) reset() }
        on<TickEvent.End> { if ((lowSteps != 0 || highSteps != 0 || height != 0f) && LocationUtils.isInSkyblock && !EquipmentSlot.FEET.isItem("SPRING_BOOTS")) reset() }
        on<RenderExtractEvent> { val b = height; if (b != 0f && LocationUtils.isInSkyblock) mc.player?.let { p -> val y = p.y + b; drawStyledBox(AABB(p.x - 0.5, y, p.z - 0.5, p.x + 0.5, y + 1.0, p.z + 0.5), boxColor, boxStyle, !throughWalls) } }
    }
}
