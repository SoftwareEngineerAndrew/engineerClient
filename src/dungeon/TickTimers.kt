package com.engineerclient.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.*
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.F7Boss.CORE_OPEN
import com.engineerclient.dungeon.F7Boss.GOLDOR_DEAD
import com.engineerclient.dungeon.F7Boss.GOLDOR_START
import com.engineerclient.dungeon.F7Boss.MAXOR_START
import com.engineerclient.dungeon.F7Boss.NECRON_START
import com.engineerclient.dungeon.F7Boss.STORM_CRUSHED
import com.engineerclient.dungeon.F7Boss.STORM_DEAD
import com.engineerclient.dungeon.F7Boss.STORM_ENRAGED
import com.engineerclient.dungeon.F7Boss.STORM_LIGHTNING
import com.engineerclient.dungeon.F7Boss.STORM_START
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.Witherborn
import com.engineerclient.practice.TermInfo
import com.engineerclient.storm.StormCrush
import com.engineerclient.terminals.P3Progress
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.*
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.BossEvent
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.level.block.Blocks
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

object F7Boss {
    const val MAXOR_START = "[BOSS] Maxor: WELL! WELL! WELL! LOOK WHO'S HERE!"
    const val STORM_START = "[BOSS] Storm: Pathetic Maxor, just like expected."
    const val STORM_ENRAGED = "⚠ Storm is enraged! ⚠"
    const val STORM_DEAD = "[BOSS] Storm: I should have known that I stood no chance."
    val STORM_LIGHTNING = setOf("[BOSS] Storm: ENERGY HEED MY CALL!", "[BOSS] Storm: THUNDER LET ME BE YOUR CATALYST!")
    val STORM_CRUSHED = setOf("[BOSS] Storm: Oof", "[BOSS] Storm: Ouch, that hurt!")
    const val GOLDOR_START = "[BOSS] Goldor: Who dares trespass into my domain?"
    const val GOLDOR_DEAD = "[BOSS] Goldor: ...."
    const val GATE = "The gate has been destroyed!"
    const val CORE_OPEN = "The Core entrance is opening!"
    val NECRON_START = setOf("[BOSS] Necron: You went further than any human before, congratulations.", "[BOSS] Necron: Finally, I heard so much about you. The Eye likes you very much.")
    const val RUN_END = "> EXTRA STATS <"
    class PillarStep(val pillar: StormCrush.Pillar, val tick: Int) : Event
    val ticks: Int get() = ServerUtils.serverTicks
    @Volatile var stormAt: Int? = null; private set; @Volatile var goldorAt: Int? = null; private set
    @Volatile var coreOpen = false; private set; @Volatile var ended = false; private set
    val stormStart: Int? get() = stormAt?.takeIf { goldorAt == null }?.minus(1)?.plus(stormFix)
    private var stormFix = 0; private val steps = HashMap<StormCrush.Pillar, Int>()
    private val taken = arrayOfNulls<ClientboundSystemChatPacket>(32); private var takenAt = 0
    private val pending = ConcurrentLinkedQueue<Pair<String, P3Progress.Task?>>()
    fun lastStep(pillar: StormCrush.Pillar) = steps[pillar]
    fun inCore(x: Double, y: Double, z: Double) = x >= 39 && x < 71 && y >= 110 && y < 155.5 && z >= 54 && z < 118
    private fun reset() { stormFix = 0; stormAt = null; goldorAt = null; coreOpen = false; ended = false; steps.clear() }
    private fun line(s: String, task: P3Progress.Task?) {
        when (s) {
            MAXOR_START -> reset(); STORM_START -> { stormAt = ticks; stormFix = 0; goldorAt = null; coreOpen = false; steps.clear() }
            GOLDOR_START -> { coreOpen = false; if (goldorAt == null) goldorAt = ticks }; CORE_OPEN -> coreOpen = true
            else -> if (s.endsWith(RUN_END)) ended = true
        }
        P3Progress.line(s, task)
    }
    private fun wanted(s: String) = s.isNotEmpty() && when (s.last()) { '?' -> s == GOLDOR_START; '!' -> s == CORE_OPEN || s == GATE || s == MAXOR_START; '.' -> s == STORM_START; '<' -> s.endsWith(RUN_END); else -> false }
    private fun firstTake(p: ClientboundSystemChatPacket): Boolean = synchronized(taken) { for (q in taken) if (q === p) return false; taken[takenAt] = p; takenAt = (takenAt + 1) and 31; true }
    private fun take(p: ClientboundSystemChatPacket) {
        if (p.overlay()) return; val text = EventDispatcher.chatText(p); val task = P3Progress.parse(text)
        if ((task == null && !wanted(text)) || !firstTake(p)) return; pending.add(text to task); mc.execute { drain() }
    }
    fun drain() { while (true) { val (t, task) = pending.poll() ?: return; EngineerClient.safely("f7 boss chat") { line(t, task) } } }
    @JvmStatic fun tap(packet: Packet<*>) { EngineerClient.safely("f7 boss tap") { when (packet) { is ClientboundSystemChatPacket -> take(packet); is ClientboundBundlePacket -> for (sub in packet.subPackets()) if (sub is ClientboundSystemChatPacket) take(sub); else -> {} } } }
    fun init() {
        on<LevelEvent.Load> { reset(); P3Progress.reset() }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) { take(this) }
        on<BlockUpdateEvent> {
            if (stormStart == null || updated.block != Blocks.MOVING_PISTON || pos.y !in StormCrush.FLOOR..StormCrush.TOP) return@on
            val pillar = StormCrush.PILLARS.firstOrNull { pos.x == it.columnX && pos.z == it.columnZ } ?: return@on; val t = ticks
            stormStart?.let { stormFix += StormCrush.stepFix(t, it) }; steps[pillar] = t; PillarStep(pillar, t).postAndCatch()
        }
        EventBus.subscribe(this)
    }
}
internal class WitherDeaths {
    enum class Boss(val text: String) { MAXOR("§aMaxor Dead!"), STORM("§aStorm Dead!"), GOLDOR("§aGoldor Dead!"), NECRON("§aNecron Dead!") }
    private var alive: Boss? = null
    fun line(s: String): Boss? {
        when (s) {
            MAXOR_START -> alive = Boss.MAXOR
            STORM_START -> alive = Boss.STORM
            CORE_OPEN -> alive = Boss.GOLDOR
            GOLDOR_DEAD -> return dead(Boss.GOLDOR)
            in NECRON_START -> alive = Boss.NECRON
        }
        return null
    }
    fun health(boss: Boolean, hp: Float) = if (boss && hp <= 0f) dead(Boss.MAXOR) else null
    fun goldorBar(progress: Float) = if (progress < EMPTY_BAR) dead(Boss.GOLDOR) else null
    fun deathSound() = alive?.takeIf { it == Boss.STORM || it == Boss.NECRON }?.let(::dead)
    fun reset() { alive = null }
    private fun dead(b: Boss) = if (alive == b) { alive = null; b } else null
    private companion object { const val EMPTY_BAR = 0.015f }
}
object BossDead : Module("Boss Dead", null, Category.BOSS, "An alert the tick Maxor, Storm, Goldor or Necron takes the killing hit, before his death animation.") {
    private val maxor by BooleanSetting("Maxor", true, desc = "\"Maxor Dead!\"")
    private val storm by BooleanSetting("Storm", true, desc = "\"Storm Dead!\"")
    private val goldor by BooleanSetting("Goldor", true, desc = "\"Goldor Dead!\"")
    private val necron by BooleanSetting("Necron", true, desc = "\"Necron Dead!\"")
    private val seconds by NumberSetting("Alert Time", 1.5, 0.5..5.0, 0.1, desc = "How long the alert stays up.", unit = "s")
    private val ding = SoundOption(this, "block.note_block.pling", 2f)
    private val deaths = WitherDeaths()
    private var shown: WitherDeaths.Boss? = null; private var ticksLeft = 0; @Volatile private var goldorBar: UUID? = null
    private val hud by HUD("Boss Dead Alert", "The alert.", false, 300, 110, 3f) { ex ->
        val b = if (ex) WitherDeaths.Boss.NECRON else shown?.takeIf { ticksLeft > 0 } ?: return@HUD 0 to 0
        text(b.text, 0, 0, Colors.WHITE, true); mc.font.width(b.text) to mc.font.lineHeight
    }.withStateHash { shown?.takeIf { ticksLeft > 0 }?.let { EngineerHudCache.mix(1L, it.ordinal) } ?: 0L }
    private fun show(b: WitherDeaths.Boss?) {
        val on = when (b ?: return) { WitherDeaths.Boss.MAXOR -> maxor; WitherDeaths.Boss.STORM -> storm; WitherDeaths.Boss.GOLDOR -> goldor; WitherDeaths.Boss.NECRON -> necron }
        if (!on) return
        shown = b; ticksLeft = (seconds * 20).toInt().coerceAtLeast(1); ding.play()
    }
    init {
        on<MessageEvent.Chat> { show(deaths.line(message)) }
        onReceive<ClientboundSetEntityDataPacket> { val hp = packedItems().firstOrNull { it.id() == 9 }?.value() as? Float ?: return@onReceive; if (hp <= 0f) { val id = id(); mc.execute { EngineerClient.safely("boss dead health") { show(deaths.health(Witherborn.isBoss(mc.level?.getEntity(id)), hp)) } } } }
        onReceive<ClientboundSoundPacket> { if (sound.value() == SoundEvents.WITHER_HURT && volume == 15f && pitch == 1f) mc.execute { EngineerClient.safely("boss dead sound") { show(deaths.deathSound()) } } }
        onReceive<ClientboundBossEventPacket> {
            dispatch(object : ClientboundBossEventPacket.Handler {
                override fun add(id: UUID, name: Component, progress: Float, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay, darken: Boolean, music: Boolean, fog: Boolean) = updateName(id, name)
                override fun updateName(id: UUID, name: Component) { if ("Goldor" in name.string) goldorBar = id else if (goldorBar == id) goldorBar = null }
                override fun updateProgress(id: UUID, progress: Float) { if (id == goldorBar) mc.execute { EngineerClient.safely("boss dead goldor") { show(deaths.goldorBar(progress)) } } }
            })
        }
        on<TickEvent.End> { if (ticksLeft > 0) ticksLeft-- }
        on<LevelEvent.Load> { deaths.reset(); ticksLeft = 0; goldorBar = null }
    }
}
object TickTimers : Module("Tick Timers", null, Category.BOSS, "Timers through a run: clear, each F7 phase, Storm's pads and lightning, terminals, Necron and more.") {
    enum class GoldorCount(private val label: String) { PHASE("Full Phase"), DOWN("3s Down"), UP("3s Up"); override fun toString() = label }
    private val YELLOW = Color(0xFFFFFF55.toInt()); private val GREEN = Color(0xFF55FF55.toInt()); private val GOLD = Color(0xFFFFAA00.toInt()); private val RED = Color(0xFFFF5555.toInt())
    private val combine by BooleanSetting("Combine Timers", true, desc = "Maxor, Storm, Term Start and Goldor share one HUD.")
    private val combinedHud by HUD("Combined Timer", "Maxor, Storm, Term Start and Goldor timers in one place.", false, 400, 230, 2f) { ex ->
        if (!combine) 0 to 0 else if (ex) draw(fmt(0), maxorColor) else (maxorText() ?: stormText() ?: termStartText() ?: goldorText())?.let { (t, c) -> draw(t, c) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.tickWhile(combine && (maxorRuns() || stormRuns() || termStartRuns() || goldorRuns())) }.withDependency { combine }
    private val clearDropdown by DropdownSetting("Clear", desc = "Clear Countdown and Portal Text.")
    private val clearHud by HUD("Clear Countdown", "Counts down 54 s from blood opening to the boss; 4 s once the portal spawns.", true, 420, 200, 2f) { ex ->
        val left = if (ex) 41.3 else bossTicksLeft()?.let { it / 20.0 } ?: return@HUD 0 to 0; draw((if (left > 30) "§a" else if (left > 20) "§e" else "§c") + oneDecimal(left))
    }.withStateHash { EngineerHudCache.tickWhile(bossTicksLeft() != null) }.withDependency { clearDropdown }
    private val portalHud by HUD("Portal Text", "\"PORTAL\" in pink for 1.8 s when the portal spawns.", true, 400, 160, 4f) { ex ->
        if (!ex && (!enabled || DungeonUtils.inBoss || portalUntil - serverTicks <= 0)) 0 to 0 else draw("§d§lPORTAL")
    }.withStateHash { if (!DungeonUtils.inBoss && portalUntil > serverTicks) 1L else 0L }.withDependency { clearDropdown }
    private val maxorDropdown by DropdownSetting("Maxor", desc = "Maxor timer, Maxor Move and Crystal Spawn.")
    private val maxorOn by BooleanSetting("Maxor Tick Timer", true, desc = "Time since Maxor's first line.").withDependency { maxorDropdown }
    private val maxorColor by ColorSetting("Maxor Color", Color(0xFFAA00AA.toInt()), false, desc = "Colour of the Maxor timer.").withDependency { maxorDropdown && maxorOn }
    private val maxorHud by HUD("Maxor HUD", "The Maxor timer.", true, 400, 200, 2f) { ex -> if (combine) 0 to 0 else if (ex) draw(fmt(0), maxorColor) else maxorText()?.let { (t, c) -> draw(t, c) } ?: (0 to 0) }.withStateHash { EngineerHudCache.tickWhile(!combine && maxorRuns()) }.withDependency { maxorDropdown && !combine && maxorOn }
    private val maxorMoveHud by HUD("Maxor Move", "Counts down to Maxor starting to move, 4.25 s after his first line.", true, 10, 100, 1.5f) { ex -> drawTimer(ex, 100, act(maxorMoveAt, 85), 85) }.withStateHash { EngineerHudCache.tickWhile(act(maxorMoveAt, 85) != null) }.withDependency { maxorDropdown }
    private val crystalHud by HUD("Crystal Spawn", "Counts down 2 s to the top crystals coming back after a laser hit.", true, 10, 115, 1.5f) { ex -> drawTimer(ex, 25, act(crystalsAt, 40), 40) }.withStateHash { EngineerHudCache.tickWhile(act(crystalsAt, 40) != null) }.withDependency { maxorDropdown }
    private val stormDropdown by DropdownSetting("Storm", desc = "Storm timer, Purple Pad, Pad Ticks, Giga Lightning, Storm Stuck and Storm Death Time.")
    private val stormOn by BooleanSetting("Storm Timer", true, desc = "Time since Storm's first line, until he dies.").withDependency { stormDropdown }
    private val stormDown by BooleanSetting("Storm Tick Down", false, desc = "Counts down the last 5 s to 29 s instead of up.").withDependency { stormDropdown && stormOn }
    private val stormColor by ColorSetting("Storm Color", Color(0xFF00F9DD.toInt()), false, desc = "Colour of the Storm timer.").withDependency { stormDropdown && stormOn }
    private val stormHud by HUD("Storm HUD", "The Storm timer.", false, 400, 230, 2f) { ex -> if (combine) 0 to 0 else if (ex) draw(fmt(0), stormColor) else stormText()?.let { (t, c) -> draw(t, c) } ?: (0 to 0) }.withStateHash { EngineerHudCache.tickWhile(!combine && stormRuns()) }.withDependency { stormDropdown && !combine && stormOn }
    private val purplePadHud by HUD("Purple Pad", "Counts down to the pad read to be on Purple's pad for, so he's crushed on arrival.", true, 10, 160, 1.5f) { ex -> drawTimer(ex, 30, purpleReadLeft(), 60) }.withStateHash { EngineerHudCache.tickWhile(lightningAt != null && crushes == 0 && !stormDead) }.withDependency { stormDropdown }
    private val padTickHud by HUD("Pad Ticks", "Counts down to Storm's next pad tick; pads are read every 1 s through his phase.", true, 10, 250, 1.5f) { ex ->
        val left = if (ex) 13 else padTicks() ?: return@HUD 0 to 0; val s = colour(left, StormCrush.CHECK_PERIOD) + left + "t"
        val box = maxOf(mc.font.width("${StormCrush.CHECK_PERIOD}t"), mc.font.width(s)); text(s, (box - mc.font.width(s)) / 2, 0, Colors.WHITE, shadow = true); box to 9
    }.withStateHash { EngineerHudCache.tickWhile(padTicks() != null) }.withDependency { stormDropdown }
    private val gigaHud by HUD("Giga Lightning", "Counts down to Storm's Giga Lightning striking.", true, 10, 205, 1.5f) { ex -> drawTimer(ex, 54, act(gigaStrike(), gigaTotal()), gigaTotal()) }.withStateHash { EngineerHudCache.tickWhile(act(gigaStrike(), gigaTotal()) != null) }.withDependency { stormDropdown }
    private val hideGigaTitle: Boolean by BooleanSetting("Hide Giga Title", true, desc = "Hides Storm's countdown title while Giga Lightning shows.").withDependency { stormDropdown && gigaHud.enabled }
    private val gigaSecond: Boolean by BooleanSetting("Giga Second Strike", false, desc = "Counts down to the second strike, 0.5 s after the first.").withDependency { stormDropdown && gigaHud.enabled }
    private val stuckHud by HUD("Storm Stuck", "Counts down to the pillar exploding, 1 s after Storm is crushed.", true, 10, 220, 1.5f) { ex -> drawTimer(ex, 12, act(breakAt, 20), 20) }.withStateHash { EngineerHudCache.tickWhile(act(breakAt, 20) != null) }.withDependency { stormDropdown }
    private val stormDeathHud by HUD("Storm Death Time", "At \"Storm is enraged!\", how long Storm took to die, in chat and here for 2 s.", true, 10, 145, 1.5f) { ex ->
        if (!ex && (!enabled || stormShownUntil - serverTicks <= 0)) 0 to 0 else draw("§5" + fmt(if (ex) 627 else stormDiedTicks))
    }.withStateHash { if (stormShownUntil > serverTicks) stormDiedTicks + 1L else 0L }.withDependency { stormDropdown }
    private val termsDropdown by DropdownSetting("Terminals", desc = "Term Start and Section Time.")
    private val termStartOn by BooleanSetting("Term Start Timer", true, desc = "Counts down the 3 s from Storm's death until terminals can be done.").withDependency { termsDropdown }
    private val termStartHud by HUD("Term Start HUD", "The Term Start timer.", false, 400, 245, 2f) { ex -> if (combine) 0 to 0 else if (ex) draw(fmt(60), YELLOW) else termStartText()?.let { (t, c) -> draw(t, c) } ?: (0 to 0) }.withStateHash { EngineerHudCache.tickWhile(!combine && termStartRuns()) }.withDependency { termsDropdown && !combine && termStartOn }
    private val sectionHud: HudElement by HUD("Section Time", "How long each terminal section took, in purple, when it's done.", true, 420, 330, 5f) { ex -> draw(if (ex) "§514.35" else TermInfo.sectionTime(sectionSeconds) ?: return@HUD 0 to 0) }.withStateHash { if (TermInfo.sectionTime(sectionSeconds) != null) TermInfo.sectionDoneAt else 0L }.withDependency { termsDropdown }
    private val sectionSeconds: Double by NumberSetting("Section Time Seconds", 1.5, 0.5..10.0, 0.5, desc = "How long a section's time stays up.", unit = "s").withDependency { termsDropdown && sectionHud.enabled }
    private val sectionDing: Boolean by BooleanSetting("Section Time Ding", true, desc = "A ding when a terminal section ends, as its time goes up.").withDependency { termsDropdown && sectionHud.enabled }
    private val goldorDropdown by DropdownSetting("Goldor", desc = "Goldor timer and Exit Core Text.")
    private val goldorOn by BooleanSetting("Goldor Timer", true, desc = "Time since Goldor's first line, green / gold / red through each 3 s death tick.").withDependency { goldorDropdown }
    private val goldorCount by SelectorSetting("Goldor Count", GoldorCount.PHASE, desc = "The whole phase, or only each 3 s death tick counting down or up.").withDependency { goldorDropdown && goldorOn }
    private val goldorHud by HUD("Goldor HUD", "The Goldor timer.", false, 400, 260, 2f) { ex -> if (combine) 0 to 0 else if (ex) draw(fmt(0), GREEN) else goldorText()?.let { (t, c) -> draw(t, c) } ?: (0 to 0) }.withStateHash { EngineerHudCache.tickWhile(!combine && goldorRuns()) }.withDependency { goldorDropdown && !combine && goldorOn }
    private val exitCoreHud by HUD("Exit Core Text", "\"EXIT CORE\" in pink for 0.8 s once the core is open and everyone is in.", true, 400, 160, 4f) { ex -> if (!ex && (!enabled || exitCoreUntil - serverTicks <= 0)) 0 to 0 else draw("§d§lEXIT CORE") }.withStateHash { if (exitCoreUntil > serverTicks) 1L else 0L }.withDependency { goldorDropdown }
    private val necronDropdown by DropdownSetting("Necron", desc = "Necron DPS.")
    private val necronHud by HUD("Necron DPS", "Counts down to Necron first taking damage, 4.45 s after his first line.", true, 10, 175, 1.5f) { ex -> drawTimer(ex, 35, act(necronDpsAt, 89), 89) }.withStateHash { EngineerHudCache.tickWhile(act(necronDpsAt, 89) != null) }.withDependency { necronDropdown }
    private val otherDropdown by DropdownSetting("Other", desc = "Tac Insertion and M3's Fire Freeze.")
    private val tacHud by HUD("Tac Insertion", "Counts down 3 s to the Tactical Insertion taking you back.", true, 10, 190, 1.5f) { ex -> drawTimer(ex, 30, left(tacReturnAt, 60), 60) }.withStateHash { EngineerHudCache.tickWhile(left(tacReturnAt, 60) != null) }.withDependency { otherDropdown }
    private val fireFreezeHud: HudElement by HUD("Fire Freeze Hud", "Displays a timer for when to use fire freeze in M3.") { ex ->
        val left = fireFreezeTime - 100 - ServerUtils.pingTicks
        when { ex -> textDim(formatTimer(50, 60, "Fire Freeze:"), 0, 0, Colors.MINECRAFT_DARK_RED); left > 0 -> textDim(formatTimer(left, 60, "Fire Freeze:"), 0, 0, Colors.MINECRAFT_DARK_RED); fireFreezeTime >= 0 -> textDim("Use Fire Freeze", 0, 0, Colors.MINECRAFT_DARK_RED); else -> 0 to 0 }
    }.withStateHash { when { fireFreezeTime < 0 -> 0L; fireFreezeTime - 100 > ServerUtils.pingTicks -> EngineerHudCache.tickToken(); else -> 1L } }.withDependency { otherDropdown }
    private val displayInTicks by BooleanSetting("Display in Ticks", false, desc = "Fire Freeze in ticks instead of seconds.").withDependency { otherDropdown && fireFreezeHud.enabled }
    private val symbolDisplay by BooleanSetting("Display Symbol", true, desc = "Displays s or t after Fire Freeze's time.").withDependency { otherDropdown && fireFreezeHud.enabled }
    private val showPrefix by BooleanSetting("Show Prefix", true, desc = "Shows Fire Freeze's prefix.").withDependency { otherDropdown && fireFreezeHud.enabled }
    private var phase = 0; private var maxorTicks = 0; private var stormTicks = 0; private var stormDead = false; private var goldorTicks = 0; private var termStartLeft = 60; private var stormHurt = false
    private val serverTicks get() = F7Boss.ticks; private val stormStart get() = F7Boss.stormStart; private var bossAt: Int? = null; private var bloodSeen = false; private var portalOpen = false; private var portalUntil = 0
    private var coreOpen = false; private var exitCoreUntil = 0; private var maxorMoveAt: Int? = null; private var inMaxor = false; private var crystalsAt: Int? = null; private var lastHit = Int.MIN_VALUE / 2; private var maxorHealth = 0f
    private var stormDiedTicks = 0; private var stormShownUntil = 0; private var lightningAt: Int? = null; private var crushes = 0; private var necronDpsAt: Int? = null; private var gigaAt: Int? = null
    private var breakAt: Int? = null; private var stormLineAt: Int? = null; private var stormLineHold = 0; private var tacReturnAt: Int? = null; @Volatile private var tacUsedAt = 0L; private var dingedAt = 0L; private var fireFreezeTime = -1
    private val twoDecimals = FormatCache { String.format(Locale.ROOT, "%.2f", it) }; private val oneDecimal = FormatCache(2) { String.format(Locale.ROOT, "%.1f", it) }
    private val tickSeconds = FormatCache(8) { String.format(Locale.ROOT, "%.2fs", it / 20.0) }; private val fixed = FormatCache(2) { (it.toInt() / 20f).toFixed() }
    private fun fmt(ticks: Int) = twoDecimals(ticks / 20.0); private fun fmt(s: Double) = twoDecimals(s)
    private fun maxorRuns() = maxorOn && phase == 1; private fun stormRuns() = stormOn && phase == 2 && !stormDead; private fun termStartRuns() = termStartOn && phase == 2 && stormHurt && termStartLeft > ServerUtils.pingTicks; private fun goldorRuns() = goldorOn && phase == 3
    private fun maxorText() = if (maxorRuns()) fmt(maxorTicks) to maxorColor else null
    private fun stormText() = if (!stormRuns()) null else if (!stormDown) fmt(stormTicks) to stormColor else if (580 - stormTicks in 0..100) fmt(29.0 - stormTicks / 20.0) to stormColor else null
    private fun termStartText() = if (termStartRuns()) fmt(termStartLeft - ServerUtils.pingTicks) to YELLOW else null
    private fun goldorText(): Pair<String, Color>? { if (!goldorRuns()) return null; val s = goldorTicks / 20.0; val mod = s % 3; return fmt(when (goldorCount) { GoldorCount.PHASE -> s; GoldorCount.DOWN -> 3 - mod; GoldorCount.UP -> mod }) to if (mod < 1) GREEN else if (mod < 2) GOLD else RED }
    private fun GuiGraphicsExtractor.draw(s: String, color: Color): Pair<Int, Int> { text(s, (30 - mc.font.width(s)) / 2, 0, color, true); return 30 to 9 }
    private fun GuiGraphicsExtractor.draw(s: String): Pair<Int, Int> { text(s, 0, 0, Colors.WHITE, shadow = true); return mc.font.width(s) to 9 }
    private fun GuiGraphicsExtractor.drawTimer(ex: Boolean, exVal: Int, live: Int?, total: Int): Pair<Int, Int> {
        val v = if (ex) exVal else live ?: return 0 to 0; val s = colour(v, total) + tickSeconds(v.toDouble())
        val box = maxOf(mc.font.width(tickSeconds(total.toDouble())), mc.font.width(s)); text(s, (box - mc.font.width(s)) / 2, 0, Colors.WHITE, shadow = true); return box to 9
    }
    private fun bossTicksLeft() = if (!enabled || DungeonUtils.inBoss) null else bossAt?.let { (it - serverTicks).takeIf { d -> d > 0 } }
    private fun left(at: Int?, total: Int) = at?.let { (it - serverTicks).takeIf { d -> d in 1..total } }
    private fun act(at: Int?, total: Int) = left(at?.minus(ServerUtils.pingTicks), total)
    private fun gigaStrike() = gigaAt?.plus(if (gigaSecond) 10 else 0); private fun gigaTotal() = 145 + if (gigaSecond) 10 else 0
    private fun colour(left: Int, total: Int) = if (left >= total * 0.66f) "§a" else if (left >= total * 0.33f) "§6" else "§c"
    private fun padTicks() = if (!enabled || phase != 2 || stormDead || stormHurt) null else stormStart?.let { Math.floorMod(it - 1 - ServerUtils.pingTicks - serverTicks, StormCrush.CHECK_PERIOD) }
    private fun formatTimer(t: Int, max: Int, prefix: String) = "${if (showPrefix && com.adm.features.impl.render.ClickGUIModule.timerPrefixes) "$prefix " else ""}${colour(t, max)}${if (displayInTicks) "$t${if (symbolDisplay) "t" else ""}" else "${fixed(t.toDouble())}${if (symbolDisplay) "s" else ""}"}"
    private fun crushCheck(t: Int): Int? {
        val start = stormStart ?: return null; if (stormLineAt?.let { t - it - stormLineHold in -1..1 } == true) return null
        return (start + Math.floorDiv(t - start + StormCrush.CHECK_PERIOD / 2, StormCrush.CHECK_PERIOD) * StormCrush.CHECK_PERIOD).takeIf { kotlin.math.abs(t - it) <= 2 }
    }
    private fun purpleReadLeft(): Int? {
        if (!enabled || crushes > 0 || stormDead) return null; val light = lightningAt ?: return null; val start = stormStart ?: return null
        val check = start + Math.ceilDiv(light + 109 - start, StormCrush.CHECK_PERIOD) * StormCrush.CHECK_PERIOD; val r0 = check - 41 - StormCrush.CHECK_PERIOD; val r1 = check - 41
        if ((F7Boss.lastStep(StormCrush.PILLARS[0]) ?: Int.MIN_VALUE) > r0) return null; val ping = ServerUtils.pingTicks
        return ((r0 - ping).takeIf { it >= serverTicks } ?: (r1 - ping).takeIf { it >= serverTicks })?.minus(serverTicks)
    }
    private fun chat(msg: String) {
        if (msg.startsWith("[BOSS] Storm: ") && !msg.startsWith("[BOSS] Storm: Fool") && stormStart != null) { if (msg in STORM_CRUSHED) breakAt = crushCheck(serverTicks)?.plus(20); stormLineAt = serverTicks; stormLineHold = if (msg in STORM_CRUSHED) 42 else 62 }
        when {
            msg == "[BOSS] The Watcher: You have proven yourself. You may pass." -> { bloodSeen = true; portalOpen = true; bossAt = serverTicks + 80; portalUntil = serverTicks + 36 }
            msg.startsWith("[BOSS] The Watcher: ") && !bloodSeen -> { bloodSeen = true; bossAt = serverTicks + 1080 }
            msg == MAXOR_START -> { phase = 1; maxorTicks = 0; inMaxor = true; maxorMoveAt = serverTicks + 85; maxorHealth = 0f }
            msg == STORM_START -> { phase = 2; stormTicks = 0; stormDead = false; inMaxor = false; crystalsAt = null; lightningAt = null; crushes = 0; breakAt = null; stormLineAt = serverTicks; stormLineHold = 62 }
            msg == STORM_DEAD -> stormDead = true
            msg == STORM_ENRAGED -> stormStart?.let { start -> if (stormDeathHud.enabled && !stormDead) { stormDiedTicks = serverTicks - start - 1; stormShownUntil = serverTicks + 40; EngineerClient.chat("§aStorm died at: §e" + String.format(Locale.ROOT, "%.2f", stormDiedTicks / 20.0) + "s§a.") } }
            msg in STORM_LIGHTNING -> if (stormStart != null && lightningAt == null) lightningAt = serverTicks; msg in STORM_CRUSHED -> if (stormStart != null) crushes++
            msg == GOLDOR_START -> { phase = 3; goldorTicks = 0 }; msg == CORE_OPEN -> { phase = 4; coreOpen = true }; msg in NECRON_START -> if (necronDpsAt == null) necronDpsAt = serverTicks + 89
            msg == "[BOSS] The Professor: Oh? You found my Guardians' one weakness?" -> fireFreezeTime = 160
        }
    }
    private fun watchMaxor() { if (!inMaxor) return; val maxor = mc.level?.entitiesForRendering()?.firstOrNull { it is WitherBoss && Witherborn.isBoss(it) } as? WitherBoss ?: return; val hp = maxor.health; if (hp >= 500f && maxorHealth < 500f && serverTicks - lastHit >= 30) { lastHit = serverTicks; crystalsAt = serverTicks + 40 }; maxorHealth = hp }
    private fun sectionDing() { val at = TermInfo.sectionDoneAt; if (at == dingedAt) return; dingedAt = at; if (at != 0L && sectionDing && sectionHud.enabled && TermInfo.sectionTime(sectionSeconds) != null) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_BELL.value(), 1f, 1.5f) }
    private fun watchCore() {
        if (!coreOpen) return; val level = mc.level ?: return; val me = mc.player ?: return; if (!DeadPlayers.isDead(me.name.string) && !F7Boss.inCore(me.x, me.y, me.z)) return
        for (mate in DungeonUtils.dungeonTeammates) { if (DeadPlayers.isDead(mate) || mate.name == me.name.string) continue; val p = mate.entity?.takeIf { !it.isRemoved } ?: level.players().firstOrNull { it.name.string == mate.name } ?: return; val at = p.positionCodec.base; if (!F7Boss.inCore(at.x, at.y, at.z)) return }
        coreOpen = false; exitCoreUntil = serverTicks + 16
    }
    fun stopAll() { phase = 0; maxorTicks = 0; stormTicks = 0; stormDead = false; goldorTicks = 0; termStartLeft = 60; stormHurt = false; fireFreezeTime = -1 }
    private fun holdingTac() = mc.player?.mainHandItem?.itemId == "TACTICAL_INSERTION"
    private fun reset() { stopAll(); tacReturnAt = null; tacUsedAt = 0L; bossAt = null; bloodSeen = false; portalOpen = false; portalUntil = 0; coreOpen = false; exitCoreUntil = 0; maxorMoveAt = null; inMaxor = false; crystalsAt = null; lastHit = Int.MIN_VALUE / 2; maxorHealth = 0f; necronDpsAt = null; gigaAt = null; breakAt = null; stormLineAt = null; stormDiedTicks = 0; stormShownUntil = 0; lightningAt = null; crushes = 0 }
    init {
        for (h in arrayOf(clearHud, portalHud, maxorMoveHud, crystalHud, necronHud, purplePadHud, padTickHud, gigaHud, stuckHud, stormDeathHud, sectionHud)) h.enabled = true
        on<MessageEvent.Chat> { chat(message) }
        on<TickEvent.Server> {
            when (phase) { 1 -> maxorTicks++; 2 -> if (!stormDead) stormTicks++; 3 -> goldorTicks++ }
            if (stormHurt && termStartLeft > 0) termStartLeft--; if (fireFreezeTime >= 0 && DungeonUtils.inBoss) fireFreezeTime--
            val at = bossAt ?: return@on; if ((!portalOpen && at - serverTicks <= 80) || at - serverTicks <= 0) bossAt = null
        }
        on<TickEvent.End> { watchMaxor(); watchCore(); sectionDing() }
        onReceive<ClientboundSoundPacket> {
            if (!stormHurt && phase in 2..3 && sound.value() == SoundEvents.WITHER_HURT && volume == 15f && pitch == 1f) stormHurt = true
            if (sound.value() == SoundEvents.FLINTANDSTEEL_USE && kotlin.math.abs(pitch - 0.746f) <= 0.01f) mc.execute { if (holdingTac() || System.currentTimeMillis() - tacUsedAt < 2000L) { tacUsedAt = 0L; tacReturnAt = serverTicks + 60 } }
        }
        onSend<ServerboundUseItemPacket> { if (holdingTac()) tacUsedAt = System.currentTimeMillis() }
        onSend<ServerboundUseItemOnPacket> { if (holdingTac()) tacUsedAt = System.currentTimeMillis() }
        onReceive<ClientboundSetTitleTextPacket> { if (stormStart != null && gigaHud.enabled) text.string.noControlCodes.trim().toIntOrNull()?.takeIf { it in 1..6 }?.let { n -> gigaAt = serverTicks + (n - 1) * 25 + 20; if (hideGigaTitle) it.cancel() } }
        on<LevelEvent.Load> { reset() }
    }
}
