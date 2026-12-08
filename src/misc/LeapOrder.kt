package com.engineerclient.misc

import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.ScreenEvent
import com.adm.events.core.*
import com.adm.features.ModuleManager
import com.adm.features.impl.dungeon.LeapMenu
import com.adm.utils.Color
import com.adm.utils.render.*
import com.adm.utils.skyblock.PartyUtils
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.adr.PartyTracker
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.event.Event
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.resources.DefaultPlayerSkin
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.commands.SharedSuggestionProvider
import net.minecraft.sounds.SoundEvents
import net.minecraft.util.Util
import net.minecraft.world.entity.player.PlayerSkin
import java.nio.file.*
import java.util.*
import java.util.concurrent.*

object LeapOrder {
    private val file by lazy { FabricLoader.getInstance().configDir.resolve("engineerclient").resolve("leaporder.txt") }
    private val autoFile by lazy { file.resolveSibling("leaporder-sorting.txt") }
    private var saved: List<String> = emptyList(); private var revertTo: LeapMenu.Sorting? = null
    private var orderParty: Set<String>? = null; private var aloneSince: Long? = null
    private val skins = ConcurrentHashMap<String, PlayerSkin>(); private val looking = ConcurrentHashMap<String, Long>()
    private val COMMAND by lazy { com.mojang.brigadier.tree.CommandNode::class.java.getDeclaredField("command").apply { isAccessible = true } }
    private val sorting get() = LeapMenu.settings["Sorting"] as? SelectorSetting<LeapMenu.Sorting>
    val custom get() = sorting?.value == LeapMenu.Sorting.CUSTOM
    private var lastPartyVersion = -1; private var lastAloneCheckMs = 0L
    private val spots = Array(4) { "" }; private val EMPTY = DungeonPlayer("Empty", DungeonClass.EMPTY, 0, null)
    private var lastKeptTeammates: List<DungeonPlayer>? = null; private var lastKeptOrder: List<String>? = null
    fun install() {
        runCatching { if (Files.exists(file)) Files.readAllLines(file).mapNotNull { it.trim().lowercase(Locale.ROOT).takeIf(String::isNotEmpty) }.take(4).also { if (it.isNotEmpty() && DungeonUtils.customLeapOrder.isEmpty()) DungeonUtils.customLeapOrder = it; saved = it } }.onFailure { EngineerClient.logger.warn("[ec] leap order: couldn't read $file", it) }
        runCatching { if (Files.exists(autoFile)) Files.readAllLines(autoFile).let { l -> revertTo = LeapMenu.Sorting.entries.firstOrNull { it.name == l.getOrNull(0)?.trim()?.let(com.engineerclient.ConfigMigration::enumValue) }; orderParty = l.getOrNull(1)?.takeIf { it.trim() != "?" }?.split(' ')?.filter(String::isNotBlank)?.toSet(); aloneSince = l.getOrNull(2)?.trim()?.toLongOrNull() } }.onFailure { EngineerClient.logger.warn("[ec] leap order: couldn't read $autoFile", it) }
        ClientTickEvents.END_CLIENT_TICK.register {
            val now = DungeonUtils.customLeapOrder
            if (now != saved) EngineerClient.safely("leap order save") { save(now); spots.fill(""); if (now.isNotEmpty()) useCustom() }
            EngineerClient.safely("leap order party") { checkParty() }
            val want = custom && DungeonUtils.inDungeons; if (want != (this in EventBus.activeSubscribers)) if (want) EventBus.subscribe(this) else EventBus.unsubscribe(this)
            EngineerClient.safely("leap order spots") { keepSpots() }
        }
        on<ScreenEvent.Render>(EventPriority.HIGHEST + 50) { EngineerClient.safely("leap order spots") { keepSpots() } }
        on<ScreenEvent.MouseClick>(EventPriority.HIGHEST + 50) { EngineerClient.safely("leap order spots") { keepSpots() } }
        on<ScreenEvent.KeyPress>(EventPriority.HIGHEST + 50) { EngineerClient.safely("leap order spots") { keepSpots() } }
        val afterCore = Identifier.fromNamespaceAndPath("engineerclient", "after_odin")
        ClientCommandRegistrationCallback.EVENT.addPhaseOrdering(Event.DEFAULT_PHASE, afterCore)
        ClientCommandRegistrationCallback.EVENT.register(afterCore) { dispatcher, _ ->
            EngineerClient.safely("leap order /adm") {
                val nodes = listOfNotNull(dispatcher.root.getChild("adm")?.getChild("leaporder"))
                for (node in nodes) COMMAND.set(node, com.mojang.brigadier.Command<FabricClientCommandSource> { open(); 1 })
                if (nodes.isEmpty()) EngineerClient.logger.info("[ec] leap order: no /adm leaporder here, /lo only")
            }
            fun member(i: Int) = argument("member$i", StringArgumentType.word()).suggests { ctx, b ->
                val used = (1 until i).map { StringArgumentType.getString(ctx, "member$it") }
                val names = members().ifEmpty { tabNames() }
                SharedSuggestionProvider.suggest(names.filter { n -> used.none { it.equals(n, ignoreCase = true) } }, b)
            }
            dispatcher.register(literal("lo").executes { open(); 1 }.then(member(1).then(member(2).then(member(3).then(member(4).executes { ctx ->
                val names = (1..4).map { StringArgumentType.getString(ctx, "member$it") }
                set(names.map { it.lowercase(Locale.ROOT) }); EngineerClient.msg("§aLeap order set: §f${names.joinToString(" §7> §f")}"); 1
            })))))
        }
    }
    fun skin(name: String): PlayerSkin {
        mc.connection?.getPlayerInfoIgnoreCase(name)?.let { return it.skin }
        if (name.equals(mc.player?.name?.string, true)) mc.player?.let { return it.skin }
        val key = name.lowercase(Locale.ROOT); skins[key]?.let { return it }
        if ((looking[key] ?: 0L) <= System.currentTimeMillis()) {
            looking[key] = Long.MAX_VALUE
            CompletableFuture.supplyAsync({ mc.services().profileResolver().fetchByName(name) }, Util.nonCriticalIoPool())
                .thenCompose { p -> p.map { mc.skinManager.get(it) }.orElse(CompletableFuture.completedFuture(Optional.empty())) }
                .whenComplete { s, e ->
                    if (e != null) EngineerClient.logger.warn("[ec] leap order: no skin for {} ({})", name, e.toString())
                    val skin = s?.orElse(null)
                    if (skin != null) { if (skins.size >= 256) { skins.clear(); looking.clear() }; skins[key] = skin } else looking[key] = System.currentTimeMillis() + 60_000L
                }
        }
        return DefaultPlayerSkin.getDefaultSkin()
    }
    fun members(): List<String> {
        val team = DungeonUtils.dungeonTeammates.map { it.name }
        if (DungeonUtils.inDungeons && team.isNotEmpty()) return team
        val tracked = synchronized(PartyTracker.state) { PartyTracker.state.members.values.map { it.name }.takeIf { PartyTracker.state.known } }
        return (tracked ?: PartyUtils.members).distinct()
    }
    private fun tabNames(): List<String> = mc.connection?.onlinePlayers.orEmpty().map { it.profile.name }.filter { IGN.matches(it) }.distinct()
    private val IGN = Regex("[A-Za-z0-9_]{3,16}")
    private fun open() = mc.schedule { mc.gui.setScreen(LeapOrderScreen()) }
    fun set(names: List<String>) { DungeonUtils.customLeapOrder = names.filter(String::isNotBlank).map { it.lowercase(Locale.ROOT) } }
    fun setCustom(on: Boolean) { val s = sorting ?: return; if (on == custom) return; if (on) useCustom() else { s.value = revertTo ?: LeapMenu.Sorting.DEFAULT; ModuleManager.saveConfigurations() } }
    private fun useCustom() {
        val s = sorting ?: return
        if (s.value != LeapMenu.Sorting.CUSTOM) { revertTo = s.value; s.value = LeapMenu.Sorting.CUSTOM; ModuleManager.saveConfigurations(); EngineerClient.msg("§7Leap Menu sorting: §fCustom§7 (back to ${revertTo!!} once you're with a different party)") }
        else if (revertTo == null) revertTo = LeapMenu.Sorting.DEFAULT
        orderParty = party(); aloneSince = null; saveAuto()
    }
    private fun checkParty() {
        val back = revertTo ?: return; val s = sorting ?: return
        if (s.value != LeapMenu.Sorting.CUSTOM) { revertTo = null; orderParty = null; aloneSince = null; saveAuto(); return }
        val version = PartyTracker.state.version; val now = System.currentTimeMillis()
        if (version == lastPartyVersion && (aloneSince == null || now - lastAloneCheckMs < 1000L)) return
        lastPartyVersion = version; if (aloneSince != null) lastAloneCheckMs = now
        val why = dropReason(now) ?: return
        s.value = back; revertTo = null; orderParty = null; aloneSince = null; ModuleManager.saveConfigurations(); saveAuto()
        EngineerClient.msg("§7Leap Menu sorting back to §f$back§7: $why")
    }
    private fun dropReason(now: Long): String? {
        val me = mc.user.name.lowercase(Locale.ROOT); val order = DungeonUtils.customLeapOrder.mapNotNull { it.lowercase(Locale.ROOT).takeIf { n -> n != me } }.toSet()
        val party = party() ?: return null
        if (party.isEmpty()) { val since = aloneSince ?: now.also { aloneSince = it; saveAuto() }; if (now - since > 600_000L) return "out of a party for 10 minutes" }
        else {
            if (aloneSince != null) { aloneSince = null; saveAuto() }
            val was = orderParty ?: party.also { orderParty = it; saveAuto() }; val gone = was.count { it !in party }
            if (gone > 3) return "$gone of the party it was set for are gone"
            if (order.isNotEmpty() && order.none { it in party }) return "none of the leap order's players are in the party"
        }
        return null
    }
    private fun party(): Set<String>? {
        val me = mc.user.name.lowercase(Locale.ROOT)
        val names = synchronized(PartyTracker.state) { PartyTracker.state.members.keys.toList().takeIf { PartyTracker.state.known && PartyTracker.state.doubt == null } } ?: return null
        return names.mapNotNull { it.lowercase(Locale.ROOT).takeIf { n -> n != me } }.toSet()
    }
    private fun keepSpots() {
        if (!custom || !DungeonUtils.inDungeons) return
        val current = DungeonListener.leapTeammates; val order = DungeonUtils.customLeapOrder
        if (current === lastKeptTeammates && order === lastKeptOrder) return
        val team = current.filter { it.clazz != DungeonClass.EMPTY }
        if (team.isEmpty()) { lastKeptTeammates = current; lastKeptOrder = order; return }
        val byName = team.associateBy { it.name.lowercase(Locale.ROOT) }; val out = arrayOfNulls<DungeonPlayer>(4)
        for (i in 0 until 4) spots[i].takeIf(String::isNotEmpty)?.let(byName::get)?.let { out[i] = it }
        for (p in team) { if (out.any { it === p }) continue; val r = order.indexOf(p.name.lowercase(Locale.ROOT)); val i = if (r in 0..3 && out[r] == null) r else out.indexOfFirst { it == null }; if (i >= 0) out[i] = p }
        for (i in 0 until 4) spots[i] = out[i]?.name?.lowercase(Locale.ROOT) ?: spots[i].takeIf { it.isNotEmpty() && it !in byName }.orEmpty()
        val list = out.map { it ?: EMPTY }; if (list != current) { DungeonListener.leapTeammates = list; lastKeptTeammates = list } else lastKeptTeammates = current; lastKeptOrder = order
    }
    private fun writeLines(p: Path, lines: List<String>?, label: String) = DiskWrites.write { runCatching { if (lines == null) Files.deleteIfExists(p) else { Files.createDirectories(p.parent); Files.write(p, lines) } }.onFailure { EngineerClient.logger.warn("[ec] leap order: couldn't write $label", it) } }
    private fun saveAuto() = writeLines(autoFile, revertTo?.let { listOf(it.name, orderParty?.sorted()?.joinToString(" ") ?: "?", aloneSince?.toString() ?: "-") }, "$autoFile")
    private fun save(names: List<String>) { val copy = names.toList(); saved = copy; writeLines(file, copy, "$file") }
}
class LeapOrderScreen : Screen(Component.literal("Leap Order")) {
    private val names = Array(4) { "" }; private var dragging = -1; private var sawHeld = false; private var grabX = 0.0; private var grabY = 0.0
    private var mouseX = 0.0; private var mouseY = 0.0; private val slideFrom = arrayOfNulls<IntArray>(4); private val slideAt = LongArray(4)
    private var partyVersion = -1; private val scale get() = LeapScale.get()
    init { fill(); EngineerClient.safely("leap order party") { PartyTracker.askIfUnknown() } }
    override fun isPauseScreen() = false
    private fun fill() {
        partyVersion = PartyTracker.state.version; val me = mc.player?.name?.string
        val party = LeapOrder.members().filter { !it.equals(me, ignoreCase = true) }; val order = DungeonUtils.customLeapOrder.take(4)
        val shown = if (party.isEmpty()) order else order.mapNotNull { n -> party.firstOrNull { it.equals(n, ignoreCase = true) } } + party.filter { p -> order.none { it.equals(p, ignoreCase = true) } }
        for (i in 0 until 4) names[i] = shown.getOrElse(i) { "" }
    }
    private fun box(i: Int): IntArray {
        val s = scale; val w = (LeapMenu.BOX_WIDTH * s).toInt(); val h = (LeapMenu.BOX_HEIGHT * s).toInt()
        val x0 = if (i % 2 == 0) width / 2 - 24 - w else width / 2 + 24; val y0 = if (i / 2 == 0) height / 2 - 24 - h else height / 2 + 24
        return intArrayOf(x0, y0, x0 + w, y0 + h)
    }
    private fun drawnAt(i: Int): IntArray {
        val b = box(i); val from = slideFrom[i] ?: return b; val t = (System.currentTimeMillis() - slideAt[i]) / 90f
        if (t >= 1f) { slideFrom[i] = null; return b }
        val e = 1f - (1f - t) * (1f - t) * (1f - t); val x = from[0] + ((b[0] - from[0]) * e).toInt(); val y = from[1] + ((b[1] - from[1]) * e).toInt()
        return intArrayOf(x, y, x + b[2] - b[0], y + b[3] - b[1])
    }
    private fun heldAt(x: Double, y: Double) = box(dragging).let { b -> intArrayOf((x - grabX).toInt().coerceIn(0, width - (b[2] - b[0])), (y - grabY).toInt().coerceIn(0, height - (b[3] - b[1]))) }
    private fun spotAt(x: Double, y: Double) = (if (x < width / 2.0) 0 else 1) + (if (y < height / 2.0) 0 else 2)
    private fun checkbox() = (14 + mc.font.width("Custom Sorting")).let { w -> val x0 = (width - w) / 2; val y0 = box(0)[1] - 20; intArrayOf(x0, y0, x0 + w, y0 + 10) }
    override fun extractRenderState(gfx: GuiGraphicsExtractor, mx: Int, my: Int, delta: Float) {
        super.extractRenderState(gfx, mx, my, delta); mouseX = mx.toDouble(); mouseY = my.toDouble()
        if (dragging < 0 && PartyTracker.state.version != partyVersion) fill()
        if (dragging >= 0) when (runCatching { (org.lwjgl.sdl.SDLMouse.SDL_GetMouseState(null as java.nio.FloatBuffer?, null as java.nio.FloatBuffer?) and 1) != 0 }.getOrNull()) {
            true -> sawHeld = true; false -> if (sawHeld) drop(mouseX, mouseY); null -> {}
        }
        val cb = checkbox(); val hot = dragging < 0 && mouseX >= cb[0] && mouseX < cb[2] && mouseY >= cb[1] && mouseY < cb[3]
        gfx.fill(cb[0], cb[1], cb[0] + 10, cb[1] + 10, (if (hot) CHECK_HOT else OUTLINE).rgba); gfx.fill(cb[0] + 1, cb[1] + 1, cb[0] + 9, cb[1] + 9, BOX.rgba)
        if (LeapOrder.custom) gfx.fill(cb[0] + 3, cb[1] + 3, cb[0] + 7, cb[1] + 7, CHECKED.rgba)
        gfx.text("Custom Sorting", cb[0] + 14, cb[1] + 1, WHITE, shadow = true)
        if (dragging >= 0) { val q = spotAt(mouseX, mouseY); val qx = if (q % 2 == 0) 0 else width / 2; val qy = if (q / 2 == 0) 0 else height / 2; gfx.fill(qx, qy, qx + (width + 1) / 2, qy + (height + 1) / 2, QUARTER.rgba) }
        for (i in 0 until 4) {
            val b = box(i)
            if (i == dragging) { gfx.roundedRectOutlined(b[0], b[1], b[2], b[3], EMPTY.rgba, OUTLINE.rgba, 1.5f, 9f * scale); continue }
            val at = drawnAt(i); drawBox(gfx, at[0], at[1], names[i], if (dragging >= 0 && spotAt(mouseX, mouseY) == i) HOVER else BOX)
        }
        if (dragging >= 0) { val at = heldAt(mouseX, mouseY); drawBox(gfx, at[0], at[1], names[dragging], DRAGGED) }
    }
    private fun drawBox(gfx: GuiGraphicsExtractor, x: Int, y: Int, name: String, fill: Color) {
        val w = LeapMenu.BOX_WIDTH; val h = LeapMenu.BOX_HEIGHT; val s = scale
        gfx.pose().pushMatrix(); gfx.pose().translate(x.toFloat(), y.toFloat()); gfx.pose().scale(s, s)
        val c = DungeonUtils.dungeonTeammates.firstOrNull { it.name.equals(name, true) }?.clazz
        gfx.roundedRectOutlined(0, 0, w, h, fill.rgba, (c?.color ?: OUTLINE).rgba, 2f, 9f)
        if (name.isEmpty()) gfx.text("§8Empty", 15, h / 2 - 4, WHITE, shadow = false)
        else {
            val face = (h * 0.76).toInt(); PlayerFaceExtractor.extractRenderState(gfx, LeapOrder.skin(name), 9, 9, face)
            gfx.text(name, 15 + face, (h / 2.5).toInt(), c?.color ?: WHITE, shadow = true)
            gfx.text(c?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "§7In party", 15 + face, (h / 1.7).toInt(), WHITE, shadow = true)
        }
        gfx.pose().popMatrix()
    }
    override fun mouseClicked(e: MouseButtonEvent, dbl: Boolean): Boolean {
        val left = e.button() == InputConstants.MOUSE_BUTTON_LEFT; val cb = checkbox()
        if (left && e.x() >= cb[0] && e.x() < cb[2] && e.y() >= cb[1] && e.y() < cb[3]) { LeapOrder.setCustom(!LeapOrder.custom); mc.player?.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.4f, 1.2f); return true }
        val i = spotAt(e.x(), e.y())
        if (left && i >= 0 && names[i].isNotEmpty()) {
            dragging = i; sawHeld = false; val b = box(i)
            if (e.x() >= b[0] && e.x() < b[2] && e.y() >= b[1] && e.y() < b[3]) { grabX = e.x() - b[0]; grabY = e.y() - b[1] } else { grabX = (b[2] - b[0]) / 2.0; grabY = (b[3] - b[1]) / 2.0 }
            return true
        }
        return super.mouseClicked(e, dbl)
    }
    override fun mouseReleased(e: MouseButtonEvent) = if (dragging < 0) super.mouseReleased(e) else { drop(e.x(), e.y()); true }
    private fun drop(x: Double, y: Double) {
        val to = spotAt(x, y); val held = heldAt(x, y); val other = drawnAt(to)
        slideFrom[to] = intArrayOf(held[0], held[1]); slideAt[to] = System.currentTimeMillis()
        if (to != dragging) {
            slideFrom[dragging] = intArrayOf(other[0], other[1]); slideAt[dragging] = slideAt[to]
            val t = names[to]; names[to] = names[dragging]; names[dragging] = t
            val order = names.filter { it.isNotEmpty() }; for (i in 0 until 4) names[i] = order.getOrElse(i) { "" }
            LeapOrder.set(order); LeapOrder.setCustom(true); mc.player?.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.4f, 1.2f)
        }
        dragging = -1
    }
    private companion object {
        val WHITE = Color(255, 255, 255, 1f); val BOX = Color(30, 30, 30, 0.85f); val HOVER = Color(60, 60, 60, 0.9f)
        val DRAGGED = Color(45, 45, 45, 0.7f); val EMPTY = Color(0, 0, 0, 0.25f); val OUTLINE = Color(120, 120, 120, 1f)
        val QUARTER = Color(255, 255, 255, 0.06f); val CHECKED = Color(85, 255, 85, 1f); val CHECK_HOT = Color(200, 200, 200, 1f)
    }
}
