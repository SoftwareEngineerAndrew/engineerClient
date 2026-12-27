package com.engineerclient.dungeon

import adm.ec.utils.ServerUtils
import com.engineerclient.dungeon.F7Boss.MAXOR_START
import com.engineerclient.dungeon.F7Boss.STORM_START
import com.engineerclient.dungeon.F7Boss.STORM_ENRAGED
import com.engineerclient.dungeon.F7Boss.STORM_DEAD
import com.engineerclient.dungeon.F7Boss.STORM_LIGHTNING
import com.engineerclient.dungeon.F7Boss.STORM_CRUSHED
import com.engineerclient.dungeon.F7Boss.GOLDOR_START
import com.engineerclient.dungeon.F7Boss.CORE_OPEN
import com.engineerclient.dungeon.F7Boss.NECRON_START
import com.engineerclient.DeadPlayers
import com.engineerclient.EngineerClient
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.Witherborn
import com.engineerclient.practice.TermInfo
import com.engineerclient.storm.StormCrush
import com.engineerclient.storm.StormCrushView
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.HudElement
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.events.core.onSend
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.ec.utils.noControlCodes
import adm.ec.utils.createSoundSettings
import adm.ec.utils.playSoundAtPlayer
import adm.ec.utils.playSoundSettings
import adm.ec.utils.setTitle
import adm.ec.utils.render.text
import adm.ec.utils.render.textDim
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.FormatCache
import adm.ec.utils.toFixed
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.boss.wither.WitherBoss
import java.util.Locale

// all in server ticks (lag-proof). ADM phase timers (Maxor, Storm, Term Start, Goldor): since phase first line.
// Clear Countdown: Watcher first line -> 50s camp + 4s portal; set 4s at "You may pass".
// Maxor Move: 85t after first line (80-87 seen). Crystal Spawn: 40t after laser hit.
// Purple Pad: pads read on eve of 20t crush checks; read 41|61t before check crushes on it; Storm in Purple zone for first
// check from lightning line +109 -> those 2 reads. Giga: title countdown steps 25t, strikes 20t and 30t after "1" -> each number resyncs.
// Storm Stuck: crushed pillar crumbles crush check +20. Crush line on its check unless held by Storm's line queue (line + d + 22;
// script/taunts d40, crush d20); held up to 62t, so past the crumble. Timer starts from the check itself: Storm fits a lowered
// pillar (StormCrush); line only when no check fit (Storm out of render range).
// Necron DPS: damageable 89t after first line; no line marks it
// Visual style credit: Fixed-width centered phase timer HUD look inspired by Blade Addons by BladeMasterGabe (github.com/BladeMasterGabe/blade-addons) and Odin by odtheking (github.com/odtheking/Odin). Clean-room implementation.
object TickTimers : Module(
    name = "Tick Timers",
    category = Category.BOSS,
    description = "Timers through a run: clear, each F7 phase, Storm's pads and lightning, terminals, Necron and more.",
    key = null,
    toggled = true,
) {
    private val combine by BooleanSetting("Combine Timers", true, desc = "Clear, Maxor, Storm, Term Start and Goldor share one HUD.")
    private val labels by BooleanSetting("Timer Labels", false, desc = "Names each countdown, like Giga or Purple Pad, in front of its time.")
    private val combinedHud by HUD("Combined Timer", "Clear, Maxor, Storm, Term Start and Goldor timers in one place.", false, 400, 230, 2f) { example ->
        if (!combine) return@HUD 0 to 0
        if (example) return@HUD draw(fmt(0), maxorColor)
        current()?.let { (t, c) -> draw(t, c) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(combine && (clearRuns() || maxorRuns() || stormRuns() || termStartRuns() || goldorRuns())) }.withActiveWhen { combine }.withPhase(adm.kit.HudPhase.BOTH).withDependency { combine }

    private val clearDropdown by DropdownSetting("Clear", desc = "Clear Countdown and Portal Text.")
    private val clearOn by BooleanSetting("Clear Timer", true, desc = "Timer from blood opening to boss entry.").withDependency { clearDropdown }
    private val clearCount by SelectorSetting("Clear Count", ClearCount.DOWN, desc = "Count down from 54 s to boss entry (4 s once the portal spawns), or count up from blood opening.").withDependency { clearDropdown && clearOn }
    private val clearHud by HUD("Clear Countdown", "Counts down 54 s from blood opening to the boss (4 s once the portal spawns), or counts up from blood opening.", true, 420, 200, 2f) { example ->
        if (combine) return@HUD 0 to 0
        if (example) {
            val sample = if (clearCount == ClearCount.UP) 12.7 else 41.3
            return@HUD if (labels) draw(tag("Clear") + "§a" + oneDecimal(sample)) else draw(oneDecimal(sample), GREEN)
        }
        val (t, c) = clearText() ?: return@HUD 0 to 0
        if (labels) draw(tag("Clear") + clearCode(c) + t) else draw(t, c)
    }.withStateHash { EngineerHudCache.serverTickWhile(!combine && clearRuns()) }.withActiveWhen { !combine && clearOn }.withPhase(adm.kit.HudPhase.CLEAR).withDependency { clearDropdown && !combine && clearOn }
    private val portalHud by HUD("Portal Text", "\"PORTAL\" in pink for 1.8 s when the portal spawns.", true, 400, 160, 4f) { example ->
        if (!example && (!enabled || DungeonUtils.inBoss || portalUntil - serverTicks <= 0)) return@HUD 0 to 0
        draw("§d§lPORTAL")
    }.withStateHash { if (!DungeonUtils.inBoss && portalUntil > serverTicks) 1L else 0L }.withPhase(adm.kit.HudPhase.CLEAR).withDependency { clearDropdown }

    private val maxorDropdown by DropdownSetting("Maxor", desc = "Maxor timer, Maxor Move and Crystal Spawn.")
    private val maxorOn by BooleanSetting("Maxor Tick Timer", true, desc = "Time since Maxor's first line.").withDependency { maxorDropdown }
    private val maxorColor by ColorSetting("Maxor Color", Color(0xFFAA00AA.toInt()), false, desc = "Colour of the Maxor timer.").withDependency { maxorDropdown && maxorOn }
    private val maxorHud by HUD("Maxor HUD", "The Maxor timer.", true, 400, 200, 2f) { example ->
        if (combine) return@HUD 0 to 0
        if (example) return@HUD draw(fmt(0), maxorColor)
        maxorText()?.let { (t, c) -> draw(t, c) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(!combine && maxorRuns()) }.withActiveWhen { !combine && maxorOn }.withPhase(adm.kit.HudPhase.BOSS).withDependency { maxorDropdown && !combine && maxorOn }
    private val maxorMoveHud by HUD("Maxor Move", "Counts down to Maxor starting to move, 4.25 s after his first line.", true, 10, 100, 1.5f) { example ->
        if (example) timer("Move", 100, MAXOR_MOVE) else act(maxorMoveAt, MAXOR_MOVE)?.let { timer("Move", it, MAXOR_MOVE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(act(maxorMoveAt, MAXOR_MOVE) != null) }.withDependency { maxorDropdown }
    private val crystalHud by HUD("Crystal Spawn", "Counts down 2 s to the top crystals coming back after a laser hit.", true, 10, 115, 1.5f) { example ->
        if (example) timer("Crystals", 25, CRYSTALS_BACK) else act(crystalsAt, CRYSTALS_BACK)?.let { timer("Crystals", it, CRYSTALS_BACK) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(act(crystalsAt, CRYSTALS_BACK) != null) }.withDependency { maxorDropdown }

    private val stormDropdown by DropdownSetting("Storm", desc = "Storm timer, Purple Pad, Pad Ticks, Giga Lightning, Storm Stuck and Storm Death Time.")
    private val stormOn by BooleanSetting("Storm Timer", true, desc = "Time since Storm's first line, until he dies.").withDependency { stormDropdown }
    private val stormDown by BooleanSetting("Storm Tick Down", false, desc = "Counts down the last 5 s to 29 s instead of up.").withDependency { stormDropdown && stormOn }
    private val stormColor by ColorSetting("Storm Color", Color(0xFF00F9DD.toInt()), false, desc = "Colour of the Storm timer.").withDependency { stormDropdown && stormOn }
    private val stormHud by HUD("Storm HUD", "The Storm timer.", false, 400, 230, 2f) { example ->
        if (combine) return@HUD 0 to 0
        if (example) return@HUD draw(fmt(0), stormColor)
        stormText()?.let { (t, c) -> draw(t, c) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(!combine && stormRuns()) }.withActiveWhen { !combine && stormOn }.withPhase(adm.kit.HudPhase.BOSS).withDependency { stormDropdown && !combine && stormOn }
    private val purplePadHud by HUD("Purple Pad", "Counts down to the pad read to be on Purple's pad for, so he's crushed on arrival.", true, 10, 160, 1.5f) { example ->
        if (example) timer("Purple Pad", 30, PAD_TOTAL) else padLeft(purpleReads().map { it - ServerUtils.pingTicks })?.let { timer("Purple Pad", it, PAD_TOTAL) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(lightningAt != null && crushes == 0 && !stormDead) }.withPhase(adm.kit.HudPhase.BOSS).withDependency { stormDropdown }
    private val padTickHud by HUD("Pad Ticks", "Counts down to Storm's next pad tick; pads are read every 1 s through his phase.", true, 10, 250, 1.5f) { example ->
        padTick(if (example) 13 else padTicks() ?: return@HUD 0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(padTicks() != null) }.withPhase(adm.kit.HudPhase.BOSS).withDependency { stormDropdown }
    private val gigaHud by HUD("Giga Lightning", "Counts down to Storm's Giga Lightning striking.", true, 10, 205, 1.5f) { example ->
        if (example) timer("Lightning", 54, gigaTotal(), forcePrefix = false) else act(gigaStrike(), gigaTotal())?.let { timer("Lightning", it, gigaTotal(), forcePrefix = false) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(act(gigaStrike(), gigaTotal()) != null) }.withPhase(adm.kit.HudPhase.BOSS).withDependency { stormDropdown }
    private val lightningWarningTitle by BooleanSetting("Lightning Warning Title", false, desc = "Shows a warning title and thunder sound when Storm casts Giga Lightning.").withDependency { stormDropdown }
    private val hideGigaTitle: Boolean by BooleanSetting("Hide Giga Title", false, desc = "Hides Storm's countdown title while Giga Lightning shows.").withDependency { stormDropdown && gigaHud.enabled }
    private val gigaSecond: Boolean by BooleanSetting("Giga Second Strike", false, desc = "Counts down to the second strike, 0.5 s after the first.").withDependency { stormDropdown && gigaHud.enabled }
    private val stuckHud by HUD("Storm Stuck", "Counts down to the pillar exploding, 1 s after Storm is crushed.", true, 10, 220, 1.5f) { example ->
        if (example) timer("Stuck", 12, PILLAR_BREAK) else act(breakAt, PILLAR_BREAK)?.let { timer("Stuck", it, PILLAR_BREAK) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(act(breakAt, PILLAR_BREAK) != null) }.withPhase(adm.kit.HudPhase.BOSS).withDependency { stormDropdown }
    private val crushTitle by BooleanSetting("Crush Title", false, desc = "\"Storm crushed!\" title when Storm is crushed.").withDependency { stormDropdown }
    private val crushSound by BooleanSetting("Sound On Crush", false, desc = "Plays a sound when Storm is crushed.").withDependency { stormDropdown }
    private val crushSoundSettings = createSoundSettings("Crush Sound", "entity.generic.explode") { stormDropdown && crushSound }
    private val stormDeathHud by HUD("Storm Death Time", "At \"Storm is enraged!\", how long Storm took to die, in chat and here for 2 s.", true, 10, 145, 1.5f) { example ->
        if (!example && (!enabled || stormShownUntil - serverTicks <= 0)) return@HUD 0 to 0
        draw("§5" + fmt(if (example) 31 * 20 + 7 else stormDiedTicks))
    }.withStateHash { if (stormShownUntil > serverTicks) stormDiedTicks + 1L else 0L }.withPhase(adm.kit.HudPhase.BOSS).withDependency { stormDropdown }

    private val termsDropdown by DropdownSetting("Terminals", desc = "Term Start and Section Time.")
    private val termStartOn by BooleanSetting("Term Start Timer", true, desc = "Counts down the 3 s from Storm's death until terminals can be done.").withDependency { termsDropdown }
    private val termStartHud by HUD("Term Start HUD", "The Term Start timer.", false, 400, 245, 2f) { example ->
        if (combine) return@HUD 0 to 0
        if (example) return@HUD draw(fmt(60), YELLOW)
        termStartText()?.let { (t, c) -> draw(t, c) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(!combine && termStartRuns()) }.withActiveWhen { !combine && termStartOn }.withPhase(adm.kit.HudPhase.BOSS).withDependency { termsDropdown && !combine && termStartOn }
    private val sectionHud: HudElement by HUD("Section Time", "How long each terminal section took, in purple, when it's done.", true, 420, 330, 5f) { example ->
        draw(if (example) "§514.35" else TermInfo.sectionTime(sectionSeconds) ?: return@HUD 0 to 0)
    }.withStateHash { if (TermInfo.sectionTime(sectionSeconds) != null) TermInfo.sectionDoneAt else 0L }.withDependency { termsDropdown }
    private val sectionSeconds: Double by NumberSetting("Section Time Seconds", 1.5, 0.5..10.0, 0.5, desc = "How long a section's time stays up.", unit = "s").withDependency { termsDropdown && sectionHud.enabled }
    private val sectionDing: Boolean by BooleanSetting("Section Time Ding", true, desc = "A ding when a terminal section ends, as its time goes up.").withDependency { termsDropdown && sectionHud.enabled }

    private val goldorDropdown by DropdownSetting("Goldor", desc = "Goldor timer and Exit Core Text.")
    private val goldorOn by BooleanSetting("Goldor Timer", true, desc = "Time since Goldor's first line, green / gold / red through each 3 s death tick.").withDependency { goldorDropdown }
    private val goldorCount by SelectorSetting("Goldor Count", GoldorCount.PHASE, desc = "The whole phase, or only each 3 s death tick counting down or up.").withDependency { goldorDropdown && goldorOn }
    private val goldorHud by HUD("Goldor HUD", "The Goldor timer.", false, 400, 260, 2f) { example ->
        if (combine) return@HUD 0 to 0
        if (example) return@HUD draw(fmt(0), GREEN)
        goldorText()?.let { (t, c) -> draw(t, c) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(!combine && goldorRuns()) }.withActiveWhen { !combine && goldorOn }.withPhase(adm.kit.HudPhase.BOSS).withDependency { goldorDropdown && !combine && goldorOn }
    private val exitCoreHud by HUD("Exit Core Text", "\"EXIT CORE\" in pink for 0.8 s once the core is open and everyone is in.", true, 400, 160, 4f) { example ->
        if (!example && (!enabled || exitCoreUntil - serverTicks <= 0)) return@HUD 0 to 0
        draw("§d§lEXIT CORE")
    }.withStateHash { if (exitCoreUntil > serverTicks) 1L else 0L }.withDependency { goldorDropdown }

    private val necronDropdown by DropdownSetting("Necron", desc = "Necron DPS.")
    private val necronHud by HUD("Necron DPS", "Counts down to Necron first taking damage, 4.45 s after his first line.", true, 10, 175, 1.5f) { example ->
        if (example) timer("Necron", 35, NECRON_DPS) else act(necronDpsAt, NECRON_DPS)?.let { timer("Necron", it, NECRON_DPS) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(act(necronDpsAt, NECRON_DPS) != null) }.withDependency { necronDropdown }

    private val otherDropdown by DropdownSetting("Other", desc = "Tac Insertion and M3's Fire Freeze.")
    private val tacHud by HUD("Tac Insertion", "Counts down 3 s to the Tactical Insertion taking you back.", true, 10, 190, 1.5f) { example ->
        if (example) timer("Tac", 30, TAC_RETURN) else left(tacReturnAt, TAC_RETURN)?.let { timer("Tac", it, TAC_RETURN) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.serverTickWhile(left(tacReturnAt, TAC_RETURN) != null) }.withDependency { otherDropdown }
    private val fireFreezeHud by HUD("Fire Freeze Hud", "Displays a timer for when to use fire freeze in M3.") {
        val timeTillFreeze = fireFreezeTime - 100 - ServerUtils.pingTicks
        if (it) textDim(formatTimer(50, 60, "Fire Freeze:"), 0, 0, Colors.MINECRAFT_DARK_RED)
        else if (timeTillFreeze > 0) textDim(formatTimer(timeTillFreeze, 60, "Fire Freeze:"), 0, 0, Colors.MINECRAFT_DARK_RED)
        else if (fireFreezeTime >= 0) textDim("Use Fire Freeze", 0, 0, Colors.MINECRAFT_DARK_RED)
        else 0 to 0
    }.withStateHash {
        when {
            fireFreezeTime < 0 -> 0L
            fireFreezeTime - 100 > ServerUtils.pingTicks -> EngineerHudCache.serverTickToken()
            else -> 1L
        }
    }.withDependency { otherDropdown }
    private val displayInTicks by BooleanSetting("Display in Ticks", false, desc = "Fire Freeze in ticks instead of seconds.").withDependency { otherDropdown && fireFreezeHud.enabled }
    private val symbolDisplay by BooleanSetting("Display Symbol", true, desc = "Displays s or t after Fire Freeze's time.").withDependency { otherDropdown && fireFreezeHud.enabled }
    private val showPrefix by BooleanSetting("Show Prefix", true, desc = "Shows Fire Freeze's prefix.").withDependency { otherDropdown && fireFreezeHud.enabled }

    enum class ClearCount(private val label: String) {
        DOWN("Count Down"), UP("Count Up");
        override fun toString() = label
    }

    enum class GoldorCount(private val label: String) {
        PHASE("Full Phase"), DOWN("3s Down"), UP("3s Up");
        override fun toString() = label
    }

    private val YELLOW = Color(0xFFFFFF55.toInt())
    private val GREEN = Color(0xFF55FF55.toInt())
    private val GOLD = Color(0xFFFFAA00.toInt())
    private val RED = Color(0xFFFF5555.toInt())

    private const val STORM_DOWN_TICKS = 580
    private const val CAMP_TICKS = 50 * 20
    private const val TAC_RETURN = 60
    private const val TAC_USE_MS = 2000L
    private const val PORTAL_TICKS = 4 * 20
    private const val PORTAL_TEXT = 36
    private const val EXIT_CORE_TEXT = 16
    private const val MAXOR_MOVE = 85
    private const val CRYSTALS_BACK = 40
    private const val NECRON_DPS = 89
    private const val PAD_LEAD = 41
    private const val PAD_EVE = 1
    private const val PURPLE_AFTER_LIGHTNING = 109
    private const val GIGA_STEP = 25
    private const val GIGA_AFTER_ONE = 20
    // longest countdown seen starts at 6
    private const val GIGA_TOTAL = 5 * GIGA_STEP + GIGA_AFTER_ONE
    private const val GIGA_GAP = 10
    private const val PILLAR_BREAK = 20
    private const val LINE_HOLD = 62
    private const val CRUSH_HOLD = 42
    // crush lines vs check, server tick count (ADR)
    private const val CRUSH_SLACK = 2
    private const val PAD_TOTAL = 60
    // Maxor HP past this = armour off = laser hit; flickers within one stun = one hit
    private const val DAMAGEABLE = 500f
    private const val HIT_DEBOUNCE = 30
    private const val STORM_SHOW = 40
    private const val FIRE_FREEZE = 160

    private const val WATCHER = "[BOSS] The Watcher: "
    private const val STORM = "[BOSS] Storm: "
    private const val FOOL = "[BOSS] Storm: Fool"
    private const val WATCHER_DONE = "[BOSS] The Watcher: You have proven yourself. You may pass."
    private const val FIRE_FREEZE_LINE = "[BOSS] The Professor: Oh? You found my Guardians' one weakness?"

    // 1 Maxor, 2 Storm, 3 terms, 4 after; 0 outside boss
    private var phase = 0
    private var maxorTicks = 0
    private var stormTicks = 0
    private var stormDead = false
    private var goldorTicks = 0
    // netty thread writes, client thread reads
    @Volatile private var termOpenAt: Int? = null

    private val serverTicks get() = F7Boss.ticks
    private var bossAt: Int? = null
    private var bloodStartAt: Int? = null
    private var bloodSeen = false
    private var portalOpen = false
    private var portalUntil = 0
    private var coreOpen = false
    private var exitCoreUntil = 0
    private var maxorMoveAt: Int? = null
    private var inMaxor = false
    private var crystalsAt: Int? = null
    private var lastHit = Int.MIN_VALUE / 2
    private var maxorHealth = 0f
    private val stormStart get() = F7Boss.stormStart
    private var stormDiedTicks = 0
    private var stormShownUntil = 0
    private var lightningAt: Int? = null
    private var crushes = 0
    private var necronDpsAt: Int? = null
    @Volatile private var gigaAt: Int? = null
    private var breakAt: Int? = null
    // check tick of the crush last known, from a check fit or its line
    private var crushAt: Int? = null
    private var stormLineAt: Int? = null
    private var stormLineHold = 0
    private var tacReturnAt: Int? = null
    @Volatile private var tacUsedAt = 0L
    private var dingedAt = 0L
    private var fireFreezeTime = -1

    private fun fmt(ticks: Int) = fmt(ticks / 20.0)
    private val twoDecimals = FormatCache { String.format(Locale.ROOT, "%.2f", it) }
    private val oneDecimal = FormatCache(2) { String.format(Locale.ROOT, "%.1f", it) }
    private val tickSeconds = FormatCache(8) { String.format(Locale.ROOT, "%.2fs", it / 20.0) }
    private val fixed = FormatCache(2) { (it.toInt() / 20f).toFixed() }
    private fun fmt(seconds: Double) = twoDecimals(seconds)

    private fun clearRuns() = clearTicks() != null
    private fun maxorRuns() = maxorOn && phase == 1
    private fun stormRuns() = stormOn && phase == 2 && !stormDead
    private fun termStartRuns() = termStartOn && termStartLeft() != null
    private fun termStartLeft() = TermStart.left(termOpenAt, serverTicks, ServerUtils.pingTicks)
    private fun goldorRuns() = goldorOn && phase == 3

    private fun maxorText(): Pair<String, Color>? =
        if (maxorRuns()) fmt(maxorTicks) to maxorColor else null

    private fun stormText(): Pair<String, Color>? {
        if (!stormRuns()) return null
        if (!stormDown) return fmt(stormTicks) to stormColor
        // ADM countdown: only last 5s before 29s
        return if (STORM_DOWN_TICKS - stormTicks in 0..100) fmt(29.0 - stormTicks / 20.0) to stormColor else null
    }

    private fun termStartText(): Pair<String, Color>? =
        if (termStartOn) termStartLeft()?.let { fmt(it) to YELLOW } else null

    private fun goldorText(): Pair<String, Color>? {
        if (!goldorRuns()) return null
        val seconds = goldorTicks / 20.0
        val mod = seconds % 3
        val shown = when (goldorCount) {
            GoldorCount.PHASE -> seconds
            GoldorCount.DOWN -> 3 - mod
            GoldorCount.UP -> mod
        }
        return fmt(shown) to if (mod < 1) GREEN else if (mod < 2) GOLD else RED
    }

    private fun clearText(): Pair<String, Color>? {
        val ticks = clearTicks() ?: return null
        val sec = ticks / 20.0
        val color = if (clearCount == ClearCount.UP) {
            when { sec < 24.0 -> GREEN; sec < 34.0 -> YELLOW; else -> RED }
        } else {
            when { sec > 30.0 -> GREEN; sec > 20.0 -> YELLOW; else -> RED }
        }
        return oneDecimal(sec) to color
    }

    private fun clearCode(color: Color) = when (color) {
        GREEN -> "§a"
        YELLOW -> "§e"
        else -> "§c"
    }

    private fun current() = clearText() ?: maxorText() ?: stormText() ?: termStartText() ?: goldorText()

    // fixed-width centre (as ADM) -> HUD stable as digits change
    private fun GuiGraphicsExtractor.draw(s: String, color: Color): Pair<Int, Int> {
        text(s, (WIDTH - mc.font.width(s)) / 2, 0, color, true)
        return WIDTH to 9
    }

    private const val WIDTH = 30

    private fun clearTicks(): Int? {
        if (!enabled || !clearOn || phase != 0 || DungeonUtils.inBoss) return null
        return if (clearCount == ClearCount.UP) {
            val start = bloodStartAt ?: return null
            if (portalOpen && (bossAt == null || bossAt!! - serverTicks <= 0)) return null
            (serverTicks - start).coerceAtLeast(0)
        } else {
            val at = bossAt ?: return null
            (at - serverTicks).takeIf { it > 0 }
        }
    }

    private fun left(at: Int?, total: Int): Int? {
        if (at == null) return null
        return (at - serverTicks).takeIf { it in 1..total }
    }

    // 1 ping early -> action lands on time
    private fun act(at: Int?, total: Int): Int? = left(at?.minus(ServerUtils.pingTicks), total)

    // crush checks every 20t from phase start
    private fun checkFrom(t: Int): Int? {
        val start = stormStart ?: return null
        return start + Math.ceilDiv(t - start, StormCrush.CHECK_PERIOD) * StormCrush.CHECK_PERIOD
    }

    private fun gigaStrike(): Int? = gigaAt?.plus(if (gigaSecond) GIGA_GAP else 0)
    private fun gigaTotal() = GIGA_TOTAL + if (gigaSecond) GIGA_GAP else 0

    private fun crushCheck(t: Int): Int? {
        val start = stormStart ?: return null
        val held = stormLineAt?.let { t - it - stormLineHold in -1..1 } == true
        if (held) return null
        val check = start + Math.floorDiv(t - start + StormCrush.CHECK_PERIOD / 2, StormCrush.CHECK_PERIOD) * StormCrush.CHECK_PERIOD
        return check.takeIf { kotlin.math.abs(t - it) <= CRUSH_SLACK }
    }

    private fun watchesCrush() = stuckHud.enabled || crushTitle || crushSound

    // each check from lightning: Storm in a lowered pillar's zone = crushed this tick
    private fun checkCrush(now: Int) {
        if (lightningAt == null || stormDead || !watchesCrush()) return
        if (crushAt?.let { now - it <= PILLAR_BREAK } == true) return
        val r = StormCrushView.read() ?: return
        if (r.verdict.inside && StormCrush.armed(F7Boss.lastStep(r.verdict.pillar), now)) crushed(now)
    }

    private fun crushLine(t: Int) {
        if (crushAt?.let { t - it in 0..LINE_HOLD + CRUSH_SLACK } == true) return
        val check = crushCheck(t)
        if (check != null) crushed(check) else { crushAt = t; alertCrush() }
    }

    private fun crushed(check: Int) {
        crushAt = check
        breakAt = check + PILLAR_BREAK
        alertCrush()
    }

    private fun alertCrush() {
        if (crushTitle) setTitle("§cStorm crushed!")
        if (crushSound) playSoundSettings(crushSoundSettings())
    }

    private fun purpleReads(): List<Int> {
        val light = lightningAt ?: return emptyList()
        if (crushes > 0 || stormDead) return emptyList()
        val check = checkFrom(light + PURPLE_AFTER_LIGHTNING) ?: return emptyList()
        val reads = listOf(check - PAD_LEAD - StormCrush.CHECK_PERIOD, check - PAD_LEAD)
        if ((F7Boss.lastStep(StormCrush.PILLARS[0]) ?: Int.MIN_VALUE) > reads[0]) return emptyList()
        return reads
    }

    // pad reads 1t before each crush check, 1 ping early -> standing there lands on the read
    private fun padTicks(): Int? {
        if (!enabled || phase != 2 || stormDead || termOpenAt != null) return null
        val start = stormStart ?: return null
        return Math.floorMod(start - PAD_EVE - ServerUtils.pingTicks - serverTicks, StormCrush.CHECK_PERIOD)
    }

    private fun GuiGraphicsExtractor.padTick(left: Int): Pair<Int, Int> =
        centred("Pad Tick", colour(left, StormCrush.CHECK_PERIOD) + left + "t", "${StormCrush.CHECK_PERIOD}t")

    private fun padLeft(reads: List<Int>): Int? {
        if (!enabled) return null
        return reads.firstOrNull { it >= serverTicks }?.let { it - serverTicks }
    }

    private fun colour(left: Int, total: Int): String = when {
        left >= total * 0.66f -> "§a"
        left >= total * 0.33f -> "§6"
        else -> "§c"
    }

    private fun time(ticks: Int): String = tickSeconds(ticks.toDouble())

    // centred in longest time width -> editor example + live share box
    private fun GuiGraphicsExtractor.timer(label: String, left: Int, total: Int, forcePrefix: Boolean = false): Pair<Int, Int> =
        centred(label, colour(left, total) + time(left), time(total), forcePrefix)

    private fun tag(label: String, forcePrefix: Boolean = false) = if (labels || forcePrefix) "§e$label " else ""

    private fun GuiGraphicsExtractor.centred(label: String, s: String, widest: String, forcePrefix: Boolean = false): Pair<Int, Int> {
        val t = tag(label, forcePrefix)
        val x = mc.font.width(t)
        val box = maxOf(mc.font.width(widest), mc.font.width(s))
        if (t.isNotEmpty()) text(t, 0, 0, Colors.WHITE, shadow = true)
        text(s, x + (box - mc.font.width(s)) / 2, 0, Colors.WHITE, shadow = true)
        return x + box to 9
    }

    private fun GuiGraphicsExtractor.draw(s: String): Pair<Int, Int> {
        text(s, 0, 0, Colors.WHITE, shadow = true)
        return mc.font.width(s) to 9
    }

    private fun formatTimer(time: Int, max: Int, prefix: String): String {
        val timeDisplay = if (displayInTicks) "$time${if (symbolDisplay) "t" else ""}" else "${fixed(time.toDouble())}${if (symbolDisplay) "s" else ""}"
        return "${if (showPrefix && adm.ec.features.impl.render.ClickGUIModule.timerPrefixes) "$prefix " else ""}${colour(time, max)}$timeDisplay"
    }

    private fun chat(rawMessage: String) {
        val message = rawMessage.trim()
        // "Fool" (M7, private) skips the queue
        if (message.startsWith(STORM) && !message.startsWith(FOOL) && stormStart != null) {
            if (message in STORM_CRUSHED) crushLine(serverTicks)
            stormLineAt = serverTicks
            stormLineHold = if (message in STORM_CRUSHED) CRUSH_HOLD else LINE_HOLD
        }
        when {
            message == WATCHER_DONE -> {
                if (bloodStartAt == null) bloodStartAt = serverTicks
                bloodSeen = true
                portalOpen = true
                bossAt = serverTicks + PORTAL_TICKS
                portalUntil = serverTicks + PORTAL_TEXT
            }
            message.startsWith(WATCHER) && !bloodSeen -> {
                bloodStartAt = serverTicks
                bloodSeen = true
                bossAt = serverTicks + CAMP_TICKS + PORTAL_TICKS
            }
            message == MAXOR_START -> {
                phase = 1; maxorTicks = 0
                inMaxor = true; maxorMoveAt = serverTicks + MAXOR_MOVE; maxorHealth = 0f
            }
            message == STORM_START -> {
                phase = 2; stormTicks = 0; stormDead = false
                inMaxor = false; crystalsAt = null
                lightningAt = null; crushes = 0
                breakAt = null; crushAt = null; stormLineAt = serverTicks; stormLineHold = LINE_HOLD
            }
            message == STORM_DEAD -> stormDead = true
            message == STORM_ENRAGED -> {
                val start = stormStart
                if (stormDeathHud.enabled && start != null && !stormDead) {
                    val enragedTick = F7Boss.stormEnragedAt ?: serverTicks
                    stormDiedTicks = (enragedTick - start - 1).coerceAtLeast(0)
                    stormShownUntil = enragedTick + STORM_SHOW
                    EngineerClient.chat("§aStorm died at: §e" + String.format(java.util.Locale.ROOT, "%.2f", stormDiedTicks / 20.0) + "s§a.")
                }
            }
            STORM_LIGHTNING.any { it.equals(message, ignoreCase = true) } -> {
                if (stormStart != null && lightningAt == null) lightningAt = serverTicks
                if (gigaAt == null) gigaAt = serverTicks + GIGA_TOTAL
                if (lightningWarningTitle) {
                    setTitle("§e§lLIGHTNING!", "§7Get under a pillar!", fadeIn = 2, stay = 45, fadeOut = 8)
                    playSoundAtPlayer(SoundEvents.LIGHTNING_BOLT_THUNDER, 0.8f, 1.0f)
                }
            }
            message in STORM_CRUSHED -> if (stormStart != null) crushes++
            message == GOLDOR_START -> { phase = 3; goldorTicks = 0 }
            message == CORE_OPEN -> { phase = 4; coreOpen = true }
            message in NECRON_START -> if (necronDpsAt == null) necronDpsAt = serverTicks + NECRON_DPS
            message == FIRE_FREEZE_LINE -> fireFreezeTime = FIRE_FREEZE
        }
    }

    private fun watchMaxor() {
        if (!inMaxor) return
        val level = mc.level ?: return
        val maxor = level.entitiesForRendering().firstOrNull { it is WitherBoss && Witherborn.isBoss(it) } as? WitherBoss ?: return
        val hp = maxor.health
        if (hp >= DAMAGEABLE && maxorHealth < DAMAGEABLE && serverTicks - lastHit >= HIT_DEBOUNCE) {
            lastHit = serverTicks
            crystalsAt = serverTicks + CRYSTALS_BACK
        }
        maxorHealth = hp
    }

    private fun sectionDing() {
        val at = TermInfo.sectionDoneAt
        if (at == dingedAt) return
        dingedAt = at
        if (at == 0L || !sectionDing || !sectionHud.enabled || TermInfo.sectionTime(sectionSeconds) == null) return
        playSoundAtPlayer(SoundEvents.NOTE_BLOCK_BELL.value(), 1f, 1.5f)
    }

    // alive in core (others at last server pos); dead count as in (ghost anywhere)
    private fun watchCore() {
        if (!coreOpen) return
        val level = mc.level ?: return
        val me = mc.player ?: return
        if (!DeadPlayers.isDead(me.name.string) && !inCore(me.x, me.y, me.z)) return
        for (mate in DungeonUtils.dungeonTeammates) {
            if (DeadPlayers.isDead(mate.name) || mate.name == me.name.string) continue
            val p = mate.entity?.takeIf { !it.isRemoved } ?: level.players().firstOrNull { it.name.string == mate.name } ?: return
            val at = p.positionCodec.base
            if (!inCore(at.x, at.y, at.z)) return
        }
        coreOpen = false
        exitCoreUntil = serverTicks + EXIT_CORE_TEXT
    }

    private fun inCore(x: Double, y: Double, z: Double) = F7Boss.inCore(x, y, z)

    // P3 Sim stop / practice start: reset phase timers + Fire Freeze
    fun stopAll() {
        phase = 0; maxorTicks = 0; stormTicks = 0; stormDead = false; goldorTicks = 0
        termOpenAt = null
        fireFreezeTime = -1
    }

    private fun holdingTac() = mc.player?.mainHandItem?.itemId == "TACTICAL_INSERTION"

    private fun reset() {
        stopAll()
        tacReturnAt = null; tacUsedAt = 0L
        bossAt = null; bloodStartAt = null; bloodSeen = false; portalOpen = false; portalUntil = 0; coreOpen = false; exitCoreUntil = 0
        maxorMoveAt = null; inMaxor = false; crystalsAt = null; lastHit = Int.MIN_VALUE / 2; maxorHealth = 0f
        necronDpsAt = null; gigaAt = null; breakAt = null; crushAt = null; stormLineAt = null
        stormDiedTicks = 0; stormShownUntil = 0
        lightningAt = null; crushes = 0
    }

    internal fun resetForTest() = reset()
    internal fun handleChatForTest(raw: String) = chat(raw.noControlCodes)
    internal fun handleGigaTitleForTest(rawTitle: String) {
        if (!inStormContext() || !gigaHud.enabled) return
        val n = rawTitle.noControlCodes.trim().toIntOrNull()?.takeIf { it in 1..6 } ?: return
        gigaAt = serverTicks + (n - 1) * GIGA_STEP + GIGA_AFTER_ONE
    }
    private fun inStormContext(): Boolean =
        stormStart != null || phase == 2 || DungeonUtils.getF7Phase() == adm.ec.skyblock.M7Phases.P2
    internal fun stormDiedTicksForTest(): Int = stormDiedTicks
    internal fun gigaTicksLeftForTest(): Int? = act(gigaStrike(), gigaTotal())
    internal fun clearTextForTest(): Pair<String, Color>? = clearText()
    internal fun combinedTextForTest(): Pair<String, Color>? = if (combine) current() else null
    internal fun combinedHudPhaseForTest(): adm.kit.HudPhase =
        (settings.first { it.name == "Combined Timer" } as adm.ec.settings.impl.HUDSetting).hudPhase

    init {
        clearHud.enabled = true; portalHud.enabled = true
        maxorMoveHud.enabled = true; crystalHud.enabled = true
        necronHud.enabled = true; purplePadHud.enabled = true; padTickHud.enabled = true; gigaHud.enabled = true; stuckHud.enabled = true; stormDeathHud.enabled = true; sectionHud.enabled = true

        on<MessageEvent.Chat> { F7Boss.drain(); chat(text) }

        on<TickEvent.ServerClient> {
            when (phase) {
                1 -> maxorTicks++
                2 -> if (!stormDead) stormTicks++
                3 -> goldorTicks++
            }
            val t = serverTicks
            if (phase == 2 && stormStart?.let { StormCrush.isCheck(t - it) } == true) mc.execute { EngineerClient.safely("storm crush") { checkCrush(t) } }
            if (fireFreezeTime >= 0 && DungeonUtils.inBoss) fireFreezeTime--
            val at = bossAt ?: return@on
            // Blood not done by 50s: hidden until portal
            if (!portalOpen && at - serverTicks <= PORTAL_TICKS) bossAt = null
            else if (at - serverTicks <= 0) bossAt = null
        }

        on<TickEvent.End> { watchMaxor(); watchCore(); sectionDing() }

        // Storm death = loud wither hurt sound
        onReceive<ClientboundSoundPacket> {
            if (termOpenAt == null && phase in 2..3 && sound.value() == SoundEvents.WITHER_HURT && volume == 15f && pitch == 1f) termOpenAt = TermStart.openAt(serverTicks)
            if (!tacHud.enabled || sound.value() != SoundEvents.FLINTANDSTEEL_USE || kotlin.math.abs(pitch - 0.746f) > 0.01f) return@onReceive
            mc.execute { if (holdingTac() || System.currentTimeMillis() - tacUsedAt < TAC_USE_MS) { tacUsedAt = 0L; tacReturnAt = serverTicks + TAC_RETURN } }
        }

        // sound arrives 1 ping later (hotbar may have changed) -> remember click
        onSend<ServerboundUseItemPacket> { if (tacHud.enabled && holdingTac()) tacUsedAt = System.currentTimeMillis() }
        onSend<ServerboundUseItemOnPacket> { if (tacHud.enabled && holdingTac()) tacUsedAt = System.currentTimeMillis() }

        onReceive<ClientboundSetTitleTextPacket> {
            if (!inStormContext() || !gigaHud.enabled) return@onReceive
            val n = text.string.noControlCodes.trim().toIntOrNull()?.takeIf { it in 1..6 } ?: return@onReceive
            gigaAt = serverTicks + (n - 1) * GIGA_STEP + GIGA_AFTER_ONE
            if (hideGigaTitle) it.cancel()
        }

        onReceive<ClientboundSetSubtitleTextPacket> {
            if (!inStormContext() || !gigaHud.enabled) return@onReceive
            val n = text.string.noControlCodes.trim().toIntOrNull()?.takeIf { it in 1..6 } ?: return@onReceive
            gigaAt = serverTicks + (n - 1) * GIGA_STEP + GIGA_AFTER_ONE
            if (hideGigaTitle) it.cancel()
        }

        on<LevelEvent.Load> { reset() }
    }
}
