package com.engineerclient.hud

import com.adm.clickgui.settings.impl.HudElement; import com.adm.events.*; import com.adm.events.core.*
import com.adm.features.ModuleManager; import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient; import com.engineerclient.p3sim.*; import com.engineerclient.practice.TermInfo; import com.engineerclient.splits.SplitTracker
import com.google.gson.*; import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.*; import net.minecraft.network.protocol.game.ClientboundSystemChatPacket

enum class HudPhase(val label: String) {
    Clear("Clear"), Blood("Blood"), Maxor("Maxor"), Storm("Storm"), S1("P3 S1"), S2("S2"), S3("S3"), S4("S4"), Goldor("Goldor"), Necron("Necron"), Dragons("Dragons"), Other("Other bosses");
    val bit = 1 shl ordinal
}

object HudPhaseRules {
    const val ALWAYS = 0; const val ALWAYS_PATH = 0; const val SHOWN = 1; const val HIDDEN = 2
    val CLEAR = HudPhase.Clear.bit or HudPhase.Blood.bit; val P3 = HudPhase.S1.bit or HudPhase.S2.bit or HudPhase.S3.bit or HudPhase.S4.bit
    private val F7_BOSS = HudPhase.Maxor.bit or HudPhase.Storm.bit or P3 or HudPhase.Goldor.bit or HudPhase.Necron.bit
    val BOSS = F7_BOSS or HudPhase.Dragons.bit or HudPhase.Other.bit
    val PRESETS = listOf("Always" to ALWAYS, "Clear" to CLEAR, "Boss" to BOSS, "P3" to P3)
    private val SECTIONS = intArrayOf(HudPhase.S1.bit, HudPhase.S2.bit, HudPhase.S3.bit, HudPhase.S4.bit)

    fun possible(split: String?, section: Int?, inDungeon: Boolean, inBoss: Boolean, f7: Boolean, m7: Boolean, sim: Boolean): Int = when {
        !inDungeon && !sim -> 0
        split == SplitTracker.GOLDOR -> HudPhase.Goldor.bit; split == SplitTracker.NECRON -> HudPhase.Necron.bit; split == SplitTracker.DRAGONS -> HudPhase.Dragons.bit
        section != null && section in 1..4 -> if (sim || split == SplitTracker.TERMS) SECTIONS[section - 1] else P3
        split == SplitTracker.TERMS -> P3; split == SplitTracker.MAXOR -> HudPhase.Maxor.bit; split == SplitTracker.STORM -> HudPhase.Storm.bit
        inBoss && f7 -> if (m7) F7_BOSS or HudPhase.Dragons.bit else F7_BOSS; inBoss -> HudPhase.Other.bit
        split == SplitTracker.BLOOD || split == SplitTracker.PORTAL -> HudPhase.Blood.bit; else -> HudPhase.Clear.bit
    }
    fun shows(rule: Int, possible: Int) = possible != 0 && rule and possible == possible
    fun within(rule: Int, limit: Int) = rule != ALWAYS && rule and limit.inv() == 0
    inline fun visible(rule: Int, possible: () -> Int) = rule == ALWAYS || shows(rule, possible())
    fun gate(rule: Int, possible: Int) = when { rule == ALWAYS -> ALWAYS_PATH; shows(rule, possible) -> SHOWN; else -> HIDDEN }
    fun write(rule: Int): JsonArray? = if (rule == ALWAYS) null else JsonArray().apply { for (p in HudPhase.entries) if (rule and p.bit != 0) add(p.name) }
    fun read(e: JsonElement?): Int { if (e !is JsonArray) return ALWAYS; var rule = ALWAYS; for (v in e) if (v.isJsonPrimitive && v.asJsonPrimitive.isString) HudPhase.entries.firstOrNull { it.name == v.asString }?.let { rule = rule or it.bit }; return rule }
}

object HudPhases {
    @Volatile private var seen = -1; private var dirty = true; private var any = false; var possible = 0; private set
    fun shows(hud: HudElement) = HudPhaseRules.visible(hud.phases) { possible }; fun gate(hud: HudElement) = if (hud.phases == HudPhaseRules.ALWAYS) HudPhaseRules.ALWAYS_PATH else HudPhaseRules.gate(hud.phases, possible); fun changed() { dirty = true }
    fun install() {
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) { if (!overlay && DungeonUtils.inDungeons) SplitTracker.phaseOf(it.chatText).let { p -> if (p >= 0) EngineerClient.mc.execute { if (p > seen && !(P3Sim.inSim && Practice.active)) seen = p } } }
        on<LevelEvent.Load> { seen = -1 }
        on<TickEvent.End> {
            if (dirty) { dirty = false; any = ModuleManager.hudSettingsCache.any { it.hud.phases != HudPhaseRules.ALWAYS } }; if (!any) { possible = 0; return@on }
            val floor = DungeonUtils.floor; val sim = P3Sim.inSim; possible = HudPhaseRules.possible(SplitTracker.label(seen), TermInfo.sectionNumber(), DungeonUtils.inDungeons, DungeonUtils.inBoss || sim, floor?.floorNumber == 7 || sim, floor?.name == "M7", sim)
        }
        EventBus.subscribe(this)
    }
}

class PhasePanel(textWidth: (String) -> Int, private val get: () -> Int, private val set: (Int) -> Unit) {
    var x = 0; var y = 0
    private val col = maxOf(HudPhaseRules.PRESETS.maxOf { textWidth(it.first) } + 6, HudPhase.entries.maxOf { textWidth(it.label) } + BOX + 4)
    val width = PAD * 2 + COLS * col; val height = PAD * 2 + ROW + ROWS * ROW

    fun place(hudX: Int, hudY: Int, hudW: Int, screenW: Int, screenH: Int) {
        val right = hudX + hudW + GAP
        x = (if (right + width <= screenW) right else hudX - GAP - width).coerceIn(0, maxOf(0, screenW - width))
        y = hudY.coerceIn(0, maxOf(0, screenH - height))
    }
    fun cell(i: Int) = x + PAD + i % COLS * col to y + PAD + ROW + i / COLS * ROW
    fun contains(mx: Int, my: Int) = mx in x until x + width && my in y until y + height
    fun click(mx: Int, my: Int): Boolean {
        if (!contains(mx, my)) return false
        val cx = mx - x - PAD; val cy = my - y - PAD - ROW
        val i = if (cx in 0 until COLS * col && cy in 0 until ROWS * ROW) cy / ROW * COLS + cx / col else -1
        if (i in 0 until PRESET_CELLS) set(HudPhaseRules.PRESETS[i].second) else if (i >= PRESET_CELLS) set(get() xor HudPhase.entries[i - PRESET_CELLS].bit)
        return true
    }
    fun draw(g: GuiGraphicsExtractor, font: Font) {
        val rule = get(); g.fill(x, y, x + width, y + height, BACK); g.text(font, "Show during:", x + PAD, y + PAD, WHITE, true)
        for ((i, preset) in HudPhaseRules.PRESETS.withIndex()) {
            val (cx, cy) = cell(i); if (rule == preset.second) g.fill(cx - 1, cy - 1, cx + col - 3, cy + ROW - 2, PICKED); g.text(font, preset.first, cx + 2, cy + 1, WHITE, true)
        }
        for (p in HudPhase.entries) {
            val (cx, cy) = cell(PRESET_CELLS + p.ordinal); g.fill(cx, cy + 1, cx + BOX, cy + 1 + BOX, OUTLINE)
            g.fill(cx + 1, cy + 2, cx + BOX - 1, cy + BOX, if (rule and p.bit != 0) ON else BACK); g.text(font, p.label, cx + BOX + 3, cy + 1, WHITE, true)
        }
    }
    enum class Action { Panel, Close, Open, Pass }
    companion object {
        fun action(open: Any?, onPanel: Boolean, hit: Any?, right: Boolean): Action = when {
            right && open != null && (onPanel || hit === open || hit == null) -> Action.Close; right -> if (hit != null) Action.Open else Action.Pass
            onPanel -> Action.Panel; open != null -> Action.Close; else -> Action.Pass
        }
        fun closesOn(key: Int, ctrl: Boolean) = key == InputConstants.KEY_TAB || key == InputConstants.KEY_T && ctrl
        const val PRESET_CELLS = 4; private const val COLS = 4; private const val ROWS = 4; private const val ROW = 12; private const val PAD = 4; private const val BOX = 8; private const val GAP = 2
        private const val WHITE = -1; private const val BACK = 0xE0101010.toInt(); private const val PICKED = 0xFF3A6EA5.toInt(); private const val OUTLINE = 0xFFAAAAAA.toInt(); private const val ON = 0xFF55FF55.toInt()
    }
}