package com.engineerclient.render

import com.adm.clickgui.settings.impl.*; import com.adm.events.*; import com.adm.events.core.on; import com.adm.features.*
import com.adm.utils.*; import com.adm.utils.skyblock.*; import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.hud.EngineerHudCache; import com.engineerclient.mixin.HudSidebarInvoker
import net.minecraft.ChatFormatting; import net.minecraft.client.Minecraft; import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.*; import net.minecraft.world.BossEvent; import net.minecraft.world.entity.*
import net.minecraft.world.entity.decoration.ArmorStand; import net.minecraft.world.entity.player.Player; import net.minecraft.world.scores.*
import java.util.*; import kotlin.math.*

object BossBar : Module(name = "Boss Bar", category = Category.DUNGEON, description = "Boss health or percentage on its bar, a bar for the Watcher's mobs, and hiding the rest.", key = null) {
    enum class Shown(private val label: String) { PERCENT("Percentage"), HEALTH("Health"); override fun toString() = label }
    private val shown by SelectorSetting("Show", Shown.PERCENT, desc = "Percentage left, or the boss's health.")
    private val hideOthers by BooleanSetting("Hide Useless Bars", false, desc = "Only dungeon boss, Watcher and Kuudra bars are shown.")
    private val watcherBar by HUD("Watcher Bar", "A boss bar for the Watcher's mobs left in the blood camp.", true, 389, 20, 1f) { example ->
        val total = if (example) 15 else campTotal() ?: return@HUD 0 to 0; val left = if (example) 9 else (total - killed).coerceAtLeast(0)
        val title = "§cThe Watcher §7$left/$total"; text(mc.font, title, (BAR_WIDTH - mc.font.width(title)) / 2, 0, -1, true)
        fill(0, 10, BAR_WIDTH, 15, 0xFF3A0000.toInt()); fill(0, 10, BAR_WIDTH * left / total, 15, 0xFFE02020.toInt()); BAR_WIDTH to 15
    }.withStateHash { campTotal()?.let { EngineerHudCache.mix(it.toLong(), killed) } ?: 0L }

    private var camp = false; private var killed = 0; private val mobs = HashSet<Int>()
    private fun campTotal() = if (!camp || !DungeonUtils.inClear) null else DungeonUtils.floor?.floorNumber?.plus(8)
    init {
        on<MessageEvent.Chat> { when { message == "[BOSS] The Watcher: You have proven yourself. You may pass." -> camp = false; message.startsWith("[BOSS] The Watcher: ") && !camp && killed == 0 && mobs.isEmpty() -> camp = true } }
        on<EntityEvent.Add> { val e = entity as? Player ?: return@on; if (camp && e !== mc.player) e.name.string.let { n -> if (n.isNotBlank() && "Watcher" !in n && DungeonUtils.dungeonTeammates.none { it.name == n }) mobs += e.id } }
        on<EntityEvent.Remove> { val e = entity as? LivingEntity ?: return@on; if (mobs.remove(e.id) && e.isDeadOrDying) killed++ }
        on<LevelEvent.Load> { camp = false; killed = 0; mobs.clear(); cache.clear() }
    }

    @JvmStatic fun hidesAny() = enabled && hideOthers && !DungeonUtils.inBoss && !LocationUtils.isCurrentArea(Island.Kuudra)
    @JvmStatic fun hides(event: BossEvent) = !DungeonUtils.inClear || "The Watcher" !in event.name.string
    @JvmStatic fun draw(g: GuiGraphicsExtractor, x: Int, y: Int, event: BossEvent) {
        if (!enabled) return; val p = event.progress; val text = (if (shown == Shown.HEALTH) health(event, p) else null) ?: percent(p.toDouble())
        g.text(mc.font, text, x + (BAR_WIDTH - mc.font.width(text)) / 2, y - 1, -1, true)
    }

    private class Cached(var progress: Float, var at: Long, var text: String?)
    private val cache = IdentityHashMap<BossEvent, Cached>()
    private fun health(event: BossEvent, progress: Float): String? {
        val now = System.currentTimeMillis(); val c = cache[event]
        if (c != null && c.progress == progress && (c.text != null || now - c.at < 1000)) return c.text
        val named = known(ChatFormatting.stripFormatting(event.name.string) ?: "", progress); if (named == null && c != null && now - c.at < 200) return c.text
        val text = named ?: scan(progress)
        if (c == null) { if (cache.size > 8) cache.clear(); cache[event] = Cached(progress, now, text) } else { c.progress = progress; c.at = now; c.text = text }
        return text
    }
    private fun known(name: String, progress: Float): String? {
        val floor = DungeonUtils.floor ?: return null; val mm = floor.isMM
        val max = when (name) {
            "The Watcher" -> return "${(progress * (floor.floorNumber + 8)).roundToInt()}/${floor.floorNumber + 8}"
            "Thorn" -> return "${(progress * if (mm) 6 else 4).roundToInt()}/${if (mm) 6 else 4}"
            "Maxor" -> if (mm) 800e6 else 100e6; "Storm" -> if (mm) 1e9 else 400e6; "Goldor" -> if (mm) 1.2e9 else 750e6; "Necron" -> if (mm) 1.4e9 else 1e9; else -> return null
        }
        return "${amount(max * progress)}/${amount(max)}"
    }
    private fun scan(progress: Float): String? {
        val level = mc.level ?: return null; val me = mc.player ?: return null; var boss: LivingEntity? = null; var best = Double.MAX_VALUE
        for (e in level.entitiesForRendering()) {
            if (e !is LivingEntity || e is Player || !e.isAlive || e.maxHealth <= 40f || abs(e.health / e.maxHealth - progress) >= 0.01f) continue
            val d = e.distanceToSqr(me); if (d < best) { best = d; boss = e }
        }
        return boss?.let { "${amount(it.health.toDouble())}/${amount(it.maxHealth.toDouble())}" }
    }
    private val percent = FormatCache(1) { String.format(Locale.ROOT, "%.1f%%", it.toFloat() * 100f) }
    private val amount = FormatCache { v -> val f = v.toFloat(); when { f >= 1e9 -> "%.2fB".format(Locale.ROOT, f / 1e9); f >= 1e6 -> "%.1fM".format(Locale.ROOT, f / 1e6); f >= 1e3 -> "%.1fk".format(Locale.ROOT, f / 1e3); else -> f.toInt().toString() } }
    private const val BAR_WIDTH = 182
}

object Vignette {
    fun draw(gfx: GuiGraphicsExtractor, rgb: Int, maxAlpha: Int) {
        val w = gfx.guiWidth(); val h = gfx.guiHeight(); val band = minOf(w, h) / 5; val steps = 16
        for (i in 0 until steps) {
            val c = (((maxAlpha * (steps - i) / steps).coerceIn(0, 255)) shl 24) or (rgb and 0xFFFFFF); val a = band * i / steps; val b = band * (i + 1) / steps
            gfx.fill(a, b, b, h - b, c); gfx.fill(w - b, b, w - a, h - b, c); gfx.fill(a, a, w - a, b, c); gfx.fill(a, h - b, w - a, h - a, c)
        }
    }
}

object ScoreboardNametags {
    private val mc: Minecraft get() = Minecraft.getInstance(); private val v = Visibility; private val enabled get() = v.enabled
    val fakeName get() = v.fakeName; val serverReplacement get() = v.serverReplacement; val ipReplacement get() = v.ipReplacement; val hideIp get() = v.hideIp
    fun namesOn() = enabled && v.nameChanger; fun serverOn() = enabled && v.serverIdHider
    @JvmStatic fun ownTag(entity: Entity) = enabled && v.showOwn && entity === mc.player
    @JvmStatic fun dinnerbone(entity: Entity) = enabled && v.hideDinnerbone && entity.customName?.let { dinnerbones[entity, it] } == true
    @JvmStatic fun hidesMobDialogue(entity: Entity) = enabled && v.hideMobDialogue && entity is ArmorStand && DungeonUtils.inDungeons && entity.customName?.let { dialogue[entity, it] } == true
    private val dinnerbones = NameMemo { it.string.equals("Dinnerbone", ignoreCase = true) }; private val DIALOGUE_END = Regex("[?!.]$"); private val dialogue = NameMemo(::isDialogue, 1024); fun clearMemos() { dinnerbones.clear(); dialogue.clear() }
    private fun isDialogue(name: Component): Boolean { val text = name.string; if (text == "JERRY! RUN!" || text == "???") return true; var style: Style? = null; name.visit({ s, part -> if (part.isNotBlank()) Optional.of(s) else Optional.empty() }, Style.EMPTY).ifPresent { style = it }; val color = style?.color?.serialize() ?: return false; return color == "gold" && style?.isBold != true && (DIALOGUE_END.containsMatchIn(text) || text == "Oh") || color == "dark_red" && style?.isBold == true && text.any { it.isLetter() } }
    @JvmStatic fun tagBackdrop() = enabled && v.noBackground; @JvmStatic fun tagShadow() = enabled && v.shadow; @JvmStatic fun sidebarFill(color: Int) = if (enabled && v.customOpacity) (color and 0xFFFFFF) or ((v.opacity * 255 / 100) shl 24) else color
    @JvmField @Volatile var moving = false; @JvmField var drawing = false; @JvmField var objective: Objective? = null; private var seenAny = false; private var seenMinX = 0; private var seenMinY = 0; private var seenMaxX = 0; private var seenMaxY = 0; private var hasDrawn = false; private var drawnMinX = 0; private var drawnMinY = 0; private var drawnMaxX = 0; private var drawnMaxY = 0
    @JvmStatic fun frameStart() { objective = null }
    @JvmStatic fun fillSeen(x1: Int, y1: Int, x2: Int, y2: Int) { if (!seenAny) { seenAny = true; seenMinX = x1; seenMinY = y1; seenMaxX = x2; seenMaxY = y2 } else { seenMinX = minOf(seenMinX, x1); seenMinY = minOf(seenMinY, y1); seenMaxX = maxOf(seenMaxX, x2); seenMaxY = maxOf(seenMaxY, y2) } }
    fun hud(gfx: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> = drawSidebar(gfx).let { if (example && it.first == 0) { gfx.fill(0, 0, 80, 60, 0x66000000); gfx.text(mc.font, "Scoreboard", 18, 2, -1, false); 80 to 60 } else it }
    @JvmStatic fun resolveObjective(): Objective? = (mc.level?.scoreboard)?.let { sb -> mc.player?.let { sb.getPlayersTeam(it.scoreboardName)?.color?.orElse(null)?.displaySlot()?.let(sb::getDisplayObjective) } ?: sb.getDisplayObjective(DisplaySlot.SIDEBAR) }
    private fun drawSidebar(gfx: GuiGraphicsExtractor): Pair<Int, Int> {
        val objective = objective ?: resolveObjective() ?: return 0 to 0; val bx0 = if (hasDrawn) drawnMinX else gfx.guiWidth() - 100; val by0 = if (hasDrawn) drawnMinY else gfx.guiHeight() / 2 - 60; val bx1 = if (hasDrawn) drawnMaxX else gfx.guiWidth(); val by1 = if (hasDrawn) drawnMaxY else gfx.guiHeight() / 2 + 60
        gfx.pose().pushMatrix(); gfx.pose().translate(-bx0.toFloat(), -by0.toFloat()); drawing = true; seenAny = false
        try { (mc.gui.hud as HudSidebarInvoker).`ec$displayScoreboardSidebar`(gfx, objective) } finally { drawing = false; gfx.pose().popMatrix(); hasDrawn = seenAny; if (seenAny) { drawnMinX = seenMinX; drawnMinY = seenMinY; drawnMaxX = seenMaxX; drawnMaxY = seenMaxY } }
        return (bx1 - bx0) to (by1 - by0)
    }
}