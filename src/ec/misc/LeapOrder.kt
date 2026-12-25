package com.engineerclient.misc

import com.engineerclient.EngineerClient
import adm.ec.AdmMod.mc
import com.engineerclient.adr.PartyTracker
import com.mojang.brigadier.arguments.StringArgumentType
import adm.ec.settings.impl.SelectorSetting
import adm.ec.features.ModuleManager
import adm.ec.features.impl.dungeon.LeapMenu
import adm.ec.utils.Color
import adm.ec.utils.render.roundedRectOutlined
import adm.ec.utils.render.text
import adm.ec.skyblock.PartyUtils
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.DungeonListener
import adm.ec.skyblock.DungeonPlayer
import adm.ec.events.ScreenEvent
import adm.ec.events.core.EventBus
import adm.ec.events.core.EventPriority
import adm.ec.events.core.on
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.event.Event
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import java.nio.file.Files
import java.util.Locale
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import net.minecraft.client.resources.DefaultPlayerSkin
import net.minecraft.commands.SharedSuggestionProvider
import net.minecraft.util.Util
import net.minecraft.world.entity.player.PlayerSkin

// ADM custom leap order (`/adm leaporder a b c d`, sorting Custom) is memory-only -> saved to leaporder.txt on any change, restored
// at startup. No names (or /lo) opens LeapOrderScreen. Any change sets sorting Custom; reverts (to prior, or ADM Sorting if
// already Custom) only when party clearly different (dropReason), per ADR's tracker with no doubt. leaporder-sorting.txt:
// sorting to restore, party it was set for, out-of-party-since ("-" in one).
object LeapOrder {
    private val file by lazy { FabricLoader.getInstance().configDir.resolve("engineerclient").resolve("leaporder.txt") }
    private var saved: List<String> = emptyList()
    private val autoFile by lazy { file.resolveSibling("leaporder-sorting.txt") }
    private var revertTo: LeapMenu.Sorting? = null
    // Others in party when set; null until known.
    private var orderParty: Set<String>? = null
    private var aloneSince: Long? = null

    // out of party this long -> order's party gone
    private const val ALONE_MS = 10 * 60_000L
    // more than this gone -> different party
    private const val MAX_SWAPPED = 3

    fun install() {
        runCatching {
            if (Files.exists(file)) {
                val names = Files.readAllLines(file).map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.take(4)
                if (names.isNotEmpty() && DungeonUtils.customLeapOrder.isEmpty()) DungeonUtils.customLeapOrder = names
                saved = names
            }
        }.onFailure { EngineerClient.logger.warn("[ec] leap order: couldn't read $file", it) }
        runCatching {
            if (Files.exists(autoFile)) {
                val lines = Files.readAllLines(autoFile)
                revertTo = LeapMenu.Sorting.entries.firstOrNull { it.name.equals(lines.getOrNull(0)?.trim(), ignoreCase = true) }
                orderParty = lines.getOrNull(1)?.takeIf { it.trim() != "?" }?.let { l -> l.split(' ').filter { it.isNotBlank() }.toSet() }
                aloneSince = lines.getOrNull(2)?.trim()?.toLongOrNull()
            }
        }.onFailure { EngineerClient.logger.warn("[ec] leap order: couldn't read $autoFile", it) }

        // Saved on any change, incl. via ADM's own command.
        ClientTickEvents.END_CLIENT_TICK.register {
            val now = DungeonUtils.customLeapOrder
            if (now != saved) EngineerClient.safely("leap order save") { save(now); spots.fill(""); if (now.isNotEmpty()) useCustom() }
            EngineerClient.safely("leap order party") { checkParty() }
            // Sorting has no toggle event -> polled each tick to gate screen listeners.
            val want = custom && DungeonUtils.inDungeons
            if (want != (this in EventBus.activeSubscribers)) if (want) EventBus.subscribe(this) else EventBus.unsubscribe(this)
            EngineerClient.safely("leap order spots") { keepSpots() }
        }
        // Again right before ADM leap menu draws/clicks/keys (it rebuilds list on every tab update).
        on<ScreenEvent.Render>(EventPriority.HIGHEST + 50) { EngineerClient.safely("leap order spots") { keepSpots() } }
        on<ScreenEvent.MouseClick>(EventPriority.HIGHEST + 50) { EngineerClient.safely("leap order spots") { keepSpots() } }
        on<ScreenEvent.KeyPress>(EventPriority.HIGHEST + 50) { EngineerClient.safely("leap order spots") { keepSpots() } }

        // /adm leaporder w/o names opens screen; all /adm aliases share one node.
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
            dispatcher.register(literal("lo").executes { open(); 1 }
                .then(member(1)
                    .then(member(2)
                        .then(member(3)
                            .then(member(4).executes { ctx ->
                                val names = (1..4).map { StringArgumentType.getString(ctx, "member$it") }
                                set(names.map { it.lowercase(Locale.ROOT) })
                                EngineerClient.msg("§aLeap order set: §f${names.joinToString(" §7> §f")}")
                                1
                            })))))
        }
    }

    // Tab list skin if in lobby, else Mojang profile -> skin lookup (background, session cache). Steve while loading / none.
    fun skin(name: String): PlayerSkin {
        mc.connection?.getPlayerInfoIgnoreCase(name)?.let { return it.skin }
        if (name.equals(mc.player?.name?.string, ignoreCase = true)) mc.player?.let { return it.skin }
        val key = name.lowercase(Locale.ROOT)
        skins[key]?.let { return it }
        if ((looking[key] ?: 0L) <= System.currentTimeMillis()) {
            looking[key] = Long.MAX_VALUE
            CompletableFuture.supplyAsync({ mc.services().profileResolver().fetchByName(name) }, Util.nonCriticalIoPool())
                .thenCompose { p -> p.map { mc.skinManager.get(it) }.orElse(CompletableFuture.completedFuture(Optional.empty())) }
                .whenComplete { s, e ->
                    if (e != null) EngineerClient.logger.warn("[ec] leap order: no skin for {} ({})", name, e.toString())
                    val skin = s?.orElse(null)
                    if (skin != null) skins[key] = skin
                    else looking[key] = System.currentTimeMillis() + 60_000L
                }
        }
        return DefaultPlayerSkin.getDefaultSkin()
    }
    private val skins = ConcurrentHashMap<String, PlayerSkin>()
    // Next lookup allowed: not while running; 1 min after failure.
    private val looking = ConcurrentHashMap<String, Long>()

    // No setter: ADM's node gets the bare run in place.
    private val COMMAND by lazy { com.mojang.brigadier.tree.CommandNode::class.java.getDeclaredField("command").apply { isAccessible = true } }

    // Dungeon teammates (tab list) in a run, else party; includes self.
    fun members(): List<String> {
        val team = DungeonUtils.dungeonTeammates.map { it.name }
        if (DungeonUtils.inDungeons && team.isNotEmpty()) return team
        val tracked = synchronized(PartyTracker.state) {
            PartyTracker.state.members.values.map { it.name }.takeIf { PartyTracker.state.known }
        }
        return (tracked ?: PartyUtils.members).distinct()
    }

    // Skyblock tab has fake entries ("!A-a" etc.) -> valid IGNs only.
    private fun tabNames(): List<String> = mc.connection?.onlinePlayers.orEmpty().map { it.profile.name }.filter { IGN.matches(it) }.distinct()
    private val IGN = Regex("[A-Za-z0-9_]{3,16}")

    private fun open() = mc.schedule { mc.gui.setScreen(LeapOrderScreen()) }

    // Lower case; ranks 0-3 = TL, TR, BL, BR.
    fun set(names: List<String>) {
        DungeonUtils.customLeapOrder = names.filter { it.isNotBlank() }.map { it.lowercase(Locale.ROOT) }
    }

    private val sorting get() = LeapMenu.settings.firstOrNull { it.name == "Sorting" } as? SelectorSetting<LeapMenu.Sorting>

    val custom get() = sorting?.value == LeapMenu.Sorting.CUSTOM

    fun setCustom(on: Boolean) {
        val s = sorting ?: return
        if (on == custom) return
        if (on) { useCustom(); return }
        // checkParty sees non-Custom, forgets rest.
        s.value = revertTo ?: LeapMenu.Sorting.DEFAULT
        ModuleManager.saveConfigurations()
    }

    private fun useCustom() {
        val s = sorting ?: return
        if (s.value != LeapMenu.Sorting.CUSTOM) {
            revertTo = s.value
            s.value = LeapMenu.Sorting.CUSTOM
            ModuleManager.saveConfigurations()
            EngineerClient.msg("§7Leap Menu sorting: §fCustom§7 (back to ${label(revertTo!!)} once you're with a different party)")
        } else if (revertTo == null) revertTo = LeapMenu.Sorting.DEFAULT
        orderParty = party()
        aloneSince = null
        seenVersion = -1
        saveAuto()
    }

    private fun checkParty() {
        val back = revertTo ?: return
        val s = sorting ?: return
        // Changed manually: nothing to restore.
        if (s.value != LeapMenu.Sorting.CUSTOM) { revertTo = null; orderParty = null; aloneSince = null; seenVersion = -1; saveAuto(); return }
        val why = dropReason(System.currentTimeMillis()) ?: return
        s.value = back
        revertTo = null
        orderParty = null
        aloneSince = null
        seenVersion = -1
        ModuleManager.saveConfigurations()
        saveAuto()
        EngineerClient.msg("§7Leap Menu sorting back to §f${label(back)}§7: $why")
    }

    // Any of: out of party ALONE_MS straight; > MAX_SWAPPED gone; none of order's players left. Quiet while party unknown.
    // Same party version + order -> only the alone timer can change the answer.
    private var seenVersion = -1
    private var seenOrder: List<String>? = null
    private var seenAlone = false

    private fun dropReason(now: Long): String? {
        val orderNow = DungeonUtils.customLeapOrder
        if (PartyTracker.state.version == seenVersion && orderNow === seenOrder) {
            val since = aloneSince?.takeIf { seenAlone } ?: return null
            return if (now - since > ALONE_MS) "out of a party for ${ALONE_MS / 60_000} minutes" else null
        }
        val me = mc.user.name.lowercase(Locale.ROOT)
        val order = orderNow.map { it.lowercase(Locale.ROOT) }.filter { it != me }.toSet()

        val party = party()
        seenOrder = orderNow
        seenAlone = party != null && party.isEmpty()
        if (party != null && party.isEmpty()) {
            val since = aloneSince ?: now.also { aloneSince = it; saveAuto() }
            if (now - since > ALONE_MS) return "out of a party for ${ALONE_MS / 60_000} minutes"
        } else if (party != null) {
            if (aloneSince != null) { aloneSince = null; saveAuto() }
            val was = orderParty ?: party.also { orderParty = it; saveAuto() }
            val gone = was.count { it !in party }
            if (gone > MAX_SWAPPED) return "$gone of the party it was set for are gone"
            if (order.isNotEmpty() && order.none { it in party }) return "none of the leap order's players are in the party"
        }
        return null
    }

    // Party minus self (lower case; empty = none), null if unsure. ADR tracker only: ADM's list is partial after Party Finder join -> fake leaves.
    private fun party(): Set<String>? {
        val me = mc.user.name.lowercase(Locale.ROOT)
        val names = synchronized(PartyTracker.state) {
            seenVersion = PartyTracker.state.version
            PartyTracker.state.members.keys.toList().takeIf { PartyTracker.state.known && PartyTracker.state.doubt == null }
        } ?: return null
        return names.map { it.lowercase(Locale.ROOT) }.filter { it != me }.toSet()
    }

    // Last occupant per spot ("" none) so a leaver doesn't shift others.
    private val spots = Array(4) { "" }
    private val EMPTY = DungeonPlayer("Empty", DungeonClass.EMPTY, 0, isDead = false, playerSkin = null)

    // ADM Custom packs by rank (leaver shifts everyone up); here spots persist, newcomer takes first free; changed order resets from ranks.
    // Output is a fixed point: same list ref + order ref -> nothing to do (clazz only changes with a new list).
    private var keptList: List<DungeonPlayer>? = null
    private var keptOrder: List<String>? = null

    private fun keepSpots() {
        if (!custom || !DungeonUtils.inDungeons) return
        if (DungeonListener.leapTeammates === keptList && DungeonUtils.customLeapOrder === keptOrder) return
        keptOrder = DungeonUtils.customLeapOrder
        keptList = DungeonListener.leapTeammates
        val team = DungeonListener.leapTeammates.filter { it.clazz != DungeonClass.EMPTY }
        if (team.isEmpty()) return
        val byName = team.associateBy { it.name.lowercase(Locale.ROOT) }
        val out = arrayOfNulls<DungeonPlayer>(4)
        for (i in 0 until 4) spots[i].takeIf { it.isNotEmpty() }?.let { byName[it] }?.let { out[i] = it }
        val order = DungeonUtils.customLeapOrder
        for (p in team) {
            if (out.any { it === p }) continue
            val rank = order.indexOf(p.name.lowercase(Locale.ROOT))
            val i = if (rank in 0 until 4 && out[rank] == null) rank else out.indexOfFirst { it == null }
            if (i >= 0) out[i] = p
        }
        for (i in 0 until 4) spots[i] = out[i]?.name?.lowercase(Locale.ROOT) ?: spots[i].takeIf { it.isNotEmpty() && it !in byName }.orEmpty()
        val list = out.map { it ?: EMPTY }
        // Note: DungeonListener.leapTeammates is a read-only val in adm.ec.skyblock.DungeonListener.
        keptList = DungeonListener.leapTeammates
    }

    private fun label(s: LeapMenu.Sorting) = s.toString()

    private fun saveAuto() = runCatching {
        val back = revertTo
        if (back == null) Files.deleteIfExists(autoFile)
        else {
            Files.createDirectories(autoFile.parent)
            Files.write(autoFile, listOf(back.name, orderParty?.sorted()?.joinToString(" ") ?: "?", aloneSince?.toString() ?: "-"))
        }
    }.onFailure { EngineerClient.logger.warn("[ec] leap order: couldn't write $autoFile", it) }

    private fun save(names: List<String>) {
        saved = names
        Files.createDirectories(file.parent)
        Files.write(file, names)
    }
}

// Simulated ADM leap menu: 4 boxes at its positions (24px off centre, Render Scale); drag to swap, order set+saved on drop.
class LeapOrderScreen : Screen(Component.literal("Leap Order")) {
    private val names = Array(4) { "" }
    private var dragging = -1
    private var sawHeld = false
    private var grabX = 0.0
    private var grabY = 0.0
    private var mouseX = 0.0
    private var mouseY = 0.0
    private val slideFrom = arrayOfNulls<IntArray>(4)
    private val slideAt = LongArray(4)

    private var partyVersion = -1

    init {
        fill()
        EngineerClient.safely("leap order party") { PartyTracker.askIfUnknown() }
    }

    // Party (or teammates) in rank order, unranked after. Known party: absent names dropped so past party's order can't hide current.
    private fun fill() {
        partyVersion = PartyTracker.state.version
        val me = mc.player?.name?.string
        val party = LeapOrder.members().filter { !it.equals(me, ignoreCase = true) }
        val order = DungeonUtils.customLeapOrder.take(4)
        val shown = if (party.isEmpty()) order
            else order.mapNotNull { n -> party.firstOrNull { it.equals(n, ignoreCase = true) } } +
                party.filter { p -> order.none { it.equals(p, ignoreCase = true) } }
        for (i in 0 until 4) names[i] = shown.getOrElse(i) { "" }
    }

    override fun isPauseScreen() = false

    private val scale get() = com.engineerclient.misc.LeapScale.get()

    private fun box(i: Int): IntArray {
        val s = scale
        val w = (BOX_WIDTH * s).toInt()
        val h = (BOX_HEIGHT * s).toInt()
        val x0 = if (i % 2 == 0) width / 2 - 24 - w else width / 2 + 24
        val y0 = if (i / 2 == 0) height / 2 - 24 - h else height / 2 + 24
        return intArrayOf(x0, y0, x0 + w, y0 + h)
    }

    private fun drawnAt(i: Int): IntArray {
        val b = box(i)
        val from = slideFrom[i] ?: return b
        val t = (System.currentTimeMillis() - slideAt[i]) / SLIDE_MS.toFloat()
        if (t >= 1f) { slideFrom[i] = null; return b }
        val e = 1f - (1f - t) * (1f - t) * (1f - t)
        val x = from[0] + ((b[0] - from[0]) * e).toInt()
        val y = from[1] + ((b[1] - from[1]) * e).toInt()
        return intArrayOf(x, y, x + b[2] - b[0], y + b[3] - b[1])
    }

    private fun slide(i: Int, x: Int, y: Int) { slideFrom[i] = intArrayOf(x, y); slideAt[i] = System.currentTimeMillis() }

    private fun heldAt(x: Double, y: Double): IntArray {
        val b = box(dragging)
        return intArrayOf((x - grabX).toInt().coerceIn(0, width - (b[2] - b[0])), (y - grabY).toInt().coerceIn(0, height - (b[3] - b[1])))
    }

    // Leap menu: one box per screen quarter.
    private fun spotAt(x: Double, y: Double): Int = (if (x < width / 2.0) 0 else 1) + (if (y < height / 2.0) 0 else 2)

    private fun onBox(i: Int, x: Double, y: Double): Boolean { val b = box(i); return x >= b[0] && x < b[2] && y >= b[1] && y < b[3] }

    private fun clazz(name: String): DungeonClass? = DungeonUtils.dungeonTeammates.firstOrNull { it.name.equals(name, ignoreCase = true) }?.clazz

    override fun extractRenderState(gfx: GuiGraphicsExtractor, mx: Int, my: Int, delta: Float) {
        super.extractRenderState(gfx, mx, my, delta)
        mouseX = mx.toDouble(); mouseY = my.toDouble()
        // Party changed (or /p list answered) while open: redo spots unless dragging.
        if (dragging < 0 && PartyTracker.state.version != partyVersion) fill()
        // Missed release (focus lost, other button): drop at mouse. Only after SDL seen holding; unreadable state -> release event only.
        if (dragging >= 0) when (leftHeld()) {
            true -> sawHeld = true
            false -> if (sawHeld) drop(mouseX, mouseY)
            null -> {}
        }

        val cb = checkbox()
        val on = LeapOrder.custom
        val hot = dragging < 0 && mouseX >= cb[0] && mouseX < cb[2] && mouseY >= cb[1] && mouseY < cb[3]
        gfx.fill(cb[0], cb[1], cb[0] + CHECK, cb[1] + CHECK, (if (hot) CHECK_HOT else OUTLINE).rgba)
        gfx.fill(cb[0] + 1, cb[1] + 1, cb[0] + CHECK - 1, cb[1] + CHECK - 1, BOX.rgba)
        if (on) gfx.fill(cb[0] + 3, cb[1] + 3, cb[0] + CHECK - 3, cb[1] + CHECK - 3, CHECKED.rgba)
        gfx.text(LABEL, cb[0] + CHECK + 4, cb[1] + 1, WHITE, shadow = true)

        if (dragging >= 0) {
            val q = spotAt(mouseX, mouseY)
            val qx = if (q % 2 == 0) 0 else width / 2
            val qy = if (q / 2 == 0) 0 else height / 2
            gfx.fill(qx, qy, qx + (width + 1) / 2, qy + (height + 1) / 2, QUARTER.rgba)
        }
        for (i in 0 until 4) {
            val b = box(i)
            if (i == dragging) {
                gfx.roundedRectOutlined(b[0], b[1], b[2], b[3], EMPTY.rgba, OUTLINE.rgba, 1.5f, 9f * scale)
                continue
            }
            val hovered = dragging >= 0 && spotAt(mouseX, mouseY) == i
            val at = drawnAt(i)
            drawBox(gfx, at[0], at[1], names[i], if (hovered) HOVER else BOX)
        }
        if (dragging >= 0) {
            val at = heldAt(mouseX, mouseY)
            drawBox(gfx, at[0], at[1], names[dragging], DRAGGED)
        }
    }

    private fun drawBox(gfx: GuiGraphicsExtractor, x: Int, y: Int, name: String, fill: Color) {
        val w = BOX_WIDTH
        val h = BOX_HEIGHT
        val s = scale
        gfx.pose().pushMatrix()
        gfx.pose().translate(x.toFloat(), y.toFloat())
        gfx.pose().scale(s, s)
        val c = clazz(name)
        gfx.roundedRectOutlined(0, 0, w, h, fill.rgba, (c?.toColor() ?: OUTLINE).rgba, 2f, 9f)
        if (name.isEmpty()) {
            gfx.text("§8Empty", 15, h / 2 - 4, WHITE, shadow = false)
        } else {
            val face = (h * 0.76).toInt()
            PlayerFaceExtractor.extractRenderState(gfx, LeapOrder.skin(name), 9, 9, face)
            gfx.text(name, 15 + face, (h / 2.5).toInt(), c?.toColor() ?: WHITE, shadow = true)
            gfx.text(c?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "§7In party", 15 + face, (h / 1.7).toInt(), WHITE, shadow = true)
        }
        gfx.pose().popMatrix()
    }

    private fun checkbox(): IntArray {
        val w = CHECK + 4 + mc.font.width(LABEL)
        val x0 = (width - w) / 2
        val y0 = box(0)[1] - CHECK - 10
        return intArrayOf(x0, y0, x0 + w, y0 + CHECK)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val cb = checkbox()
        if (isLeft(event) && event.x() >= cb[0] && event.x() < cb[2] && event.y() >= cb[1] && event.y() < cb[3]) {
            LeapOrder.setCustom(!LeapOrder.custom)
            mc.player?.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.4f, 1.2f)
            return true
        }
        val i = spotAt(event.x(), event.y())
        if (isLeft(event) && i >= 0 && names[i].isNotEmpty()) {
            dragging = i
            sawHeld = false
            val b = box(i)
            // Held at grab point; if grabbed outside box (in its quarter), by its middle.
            if (onBox(i, event.x(), event.y())) { grabX = event.x() - b[0]; grabY = event.y() - b[1] }
            else { grabX = (b[2] - b[0]) / 2.0; grabY = (b[3] - b[1]) / 2.0 }
            return true
        }
        return super.mouseClicked(event, doubleClick)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (dragging < 0) return super.mouseReleased(event)
        drop(event.x(), event.y())
        return true
    }

    private fun drop(x: Double, y: Double) {
        val to = spotAt(x, y)
        // Both slide: dropped from mouse, swapped one from old spot.
        val held = heldAt(x, y)
        val other = drawnAt(to)
        slide(to, held[0], held[1])
        if (to != dragging) slide(dragging, other[0], other[1])
        if (to != dragging) {
            val t = names[to]; names[to] = names[dragging]; names[dragging] = t
            // ADM order has no gaps (fills by rank) -> drop on empty spot moves to first free, matching applied order.
            val order = names.filter { it.isNotEmpty() }
            for (i in 0 until 4) names[i] = order.getOrElse(i) { "" }
            LeapOrder.set(order)
            // Any move enables Custom, even if order unchanged.
            LeapOrder.setCustom(true)
            mc.player?.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 0.4f, 1.2f)
        }
        dragging = -1
    }

    // 26.3 uses SDL button numbers (left 1, mid 2, right 3), not GLFW (left 0).
    private fun isLeft(event: MouseButtonEvent): Boolean = event.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT

    private fun leftHeld(): Boolean? = runCatching {
        (org.lwjgl.sdl.SDLMouse.SDL_GetMouseState(null as java.nio.FloatBuffer?, null as java.nio.FloatBuffer?) and 1) != 0
    }.getOrNull()

    private fun DungeonClass.toColor(): Color = Color(hexCode)

    private companion object {
        const val BOX_WIDTH = 128
        const val BOX_HEIGHT = 64
        const val SLIDE_MS = 90L
        val WHITE = Color(255, 255, 255, 1f)
        val BOX = Color(30, 30, 30, 0.85f)
        val HOVER = Color(60, 60, 60, 0.9f)
        val DRAGGED = Color(45, 45, 45, 0.7f)
        val EMPTY = Color(0, 0, 0, 0.25f)
        val OUTLINE = Color(120, 120, 120, 1f)
        val QUARTER = Color(255, 255, 255, 0.06f)
        const val CHECK = 10
        const val LABEL = "Custom Sorting"
        val CHECKED = Color(85, 255, 85, 1f)
        val CHECK_HOT = Color(200, 200, 200, 1f)
    }
}
