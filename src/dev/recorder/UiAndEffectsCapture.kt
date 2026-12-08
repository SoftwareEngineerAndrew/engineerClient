package com.devgineerclient.recorder
import com.adm.events.*
import com.adm.events.core.*
import com.devgineerclient.DevgineerClient
import com.devgineerclient.mixin.*
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.*
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.minecraft.client.gui.components.toasts.Toast
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.multiplayer.chat.*
import net.minecraft.client.particle.Particle
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.*
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.*
import net.minecraft.network.protocol.game.*
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundSource
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.entity.Entity
import net.minecraft.world.inventory.*
import net.minecraft.world.item.ItemStack
import net.minecraft.world.scores.*
import java.awt.image.BufferedImage
import java.io.*
import java.nio.file.*
import java.util.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.*
import javax.imageio.stream.MemoryCacheImageOutputStream
private fun uq(s: String?) = RecorderFiles.q(s)
private fun kfPrefix(full: Boolean) = if (full) "\"kf\":${Rec.keyframeId}," else ""
object ScreenCapture {
    private var installed = false; private var current: Screen? = null; private var lastSession: RecorderSession? = null
    private var slotCopies: Array<ItemStack?> = emptyArray(); private var carriedCopy: ItemStack? = null
    private var lastHover: Int? = -2; private var lastDrag = ""; private val mouse = StringBuilder(); private var mouseCount = 0
    private var tooltipHash = 0; private var tooltipTick = -10; private var seqHash = 0; private var seqFor = 0
    fun install() {
        if (installed) return; installed = true
        ScreenEvents.AFTER_INIT.register { _, screen, w, h ->
            if (!Rec.active) return@register
            DevgineerClient.safely("recorder screen") { opened(screen, w, h) }
            DevgineerClient.safely("recorder screen hooks") {
                ScreenEvents.remove(screen).register { s -> if (Rec.active) DevgineerClient.safely("recorder screen close") { closed(s) } }
                ScreenEvents.afterExtract(screen).register { s, _, mx, my, _ ->
                    if (Rec.active && s === current) runCatching { if (mouseCount++ > 0) mouse.append(','); mouse.append('[').append(Rec.nowNs()).append(',').append(mx).append(',').append(my).append(']') }
                }
            }
        }
        on<TickEvent.End> { if (Rec.active) DevgineerClient.safely("recorder screens") { tick() } }
        Rec.onKeyframe("screen") { keyframe() }; EventBus.subscribe(this)
    }
    private fun opened(screen: Screen, w: Int, h: Int) {
        val reinit = screen === current; current = screen; if (!reinit) resetDiff(screen)
        Rec.emit("screen", openBody(screen, w, h, reinit)); if (!reinit) ThumbCapture.request("screen")
    }
    private fun closed(screen: Screen) {
        Rec.emit("screen", "\"open\":false,\"class\":${uq(screen.javaClass.name)}")
        if (screen === current) { flushMouse(); current = null; resetDiff(null) }
    }
    private fun resetDiff(screen: Screen?) {
        slotCopies = arrayOfNulls((screen as? AbstractContainerScreen<*>)?.menu?.slots?.size ?: 0)
        carriedCopy = null; lastHover = -2; lastDrag = ""; tooltipHash = 0
    }
    private fun openBody(screen: Screen, w: Int, h: Int, reinit: Boolean): String {
        val win = DevgineerClient.mc.window
        val j = J(1024).b("open", true).s("class", screen.javaClass.name).apply { if (reinit) b("reinit", true) }
            .comp("title", screen.title).n("w", w).n("h", h).n("gw", win.guiScaledWidth).n("gh", win.guiScaledHeight).n("scale", win.guiScale)
        if (screen is AbstractContainerScreen<*>) {
            val menu = screen.menu; val acc = screen as RecContainerScreenAccessor
            j.s("menu", menuKey(menu)).n("cid", menu.containerId).n("state", menu.stateId)
            RichJson.member(j.sb, "left") { j.sb.append(acc.`dc$recLeftPos`()); true }; RichJson.member(j.sb, "top") { j.sb.append(acc.`dc$recTopPos`()); true }
            RichJson.member(j.sb, "iw") { j.sb.append(acc.`dc$recImageWidth`()); true }; RichJson.member(j.sb, "ih") { j.sb.append(acc.`dc$recImageHeight`()); true }
            j.arr("slots", menu.slots) { sb, s -> sb.append('[').append(s.index).append(',').append(s.x).append(',').append(s.y).append(',').append(s.containerSlot).append(',').append(uq(s.container.javaClass.name)).append(',').append(s.isActive).append(']') }
        }
        return j.toString()
    }
    private fun menuKey(menu: AbstractContainerMenu) = if (menu is InventoryMenu) "inventory" else runCatching { BuiltInRegistries.MENU.getKey(menu.type)?.toString() }.getOrNull() ?: "?"
    private fun tick() {
        Rec.session.let { s -> if (s !== lastSession) { lastSession = s; resetDiff(current) } }
        val screen = DevgineerClient.mc.gui.screen()
        if (screen !== current) { current?.let { closed(it) }; if (screen != null) { current = screen; resetDiff(screen); Rec.emit("screen", openBody(screen, screen.width, screen.height, false)) } }
        flushMouse(); if (Rec.tick - tooltipTick > 1) tooltipHash = 0
        (current as? AbstractContainerScreen<*>)?.let { containerState(it, false) }
    }
    private fun containerState(cs: AbstractContainerScreen<*>, full: Boolean) {
        val menu = cs.menu; val slots = menu.slots; if (slotCopies.size != slots.size) slotCopies = arrayOfNulls(slots.size)
        val sb = StringBuilder(); var n = 0
        for (i in slots.indices) {
            val stack = slots[i].item; val before = slotCopies[i]
            if (!full && before != null && ItemStack.matches(stack, before)) continue
            slotCopies[i] = stack.copy(); if (n++ > 0) sb.append(','); sb.append('[').append(i).append(',').append(RichJson.itemNow(stack)).append(']')
        }
        if (n > 0) Rec.emit("slots", "${kfPrefix(full)}\"cid\":${menu.containerId},\"state\":${menu.stateId},\"s\":[$sb]")
        val carried = menu.carried
        if (full || carriedCopy == null || !ItemStack.matches(carried, carriedCopy!!)) { carriedCopy = carried.copy(); Rec.emit("carried", "${kfPrefix(full)}\"item\":${RichJson.itemNow(carried)}") }
        val acc = cs as RecContainerScreenAccessor; val hover = acc.`dc$recHoveredSlot`()?.index
        if (full || hover != lastHover) { lastHover = hover; Rec.emit("hover", "${kfPrefix(full)}\"slot\":${hover ?: "null"}") }
        val dragging = acc.`dc$recIsQuickCrafting`()
        val drag = if (!dragging) "" else acc.`dc$recQuickCraftSlots`().map { it.index }.sorted().joinToString(",")
        val dragKey = if (dragging) "on:$drag" else ""
        if (full || dragKey != lastDrag) { lastDrag = dragKey; Rec.emit("drag", "${kfPrefix(full)}\"on\":$dragging,\"slots\":[$drag]") }
    }
    private fun flushMouse() { if (mouseCount > 0) { val d = mouse.toString(); mouse.setLength(0); mouseCount = 0; Rec.emit("gmouse", "\"d\":[$d]") } }
    private fun keyframe() {
        val screen = current ?: DevgineerClient.mc.gui.screen() ?: return
        current = screen; Rec.emit("screen", kfPrefix(true) + openBody(screen, screen.width, screen.height, false))
        (screen as? AbstractContainerScreen<*>)?.let { containerState(it, true) }
    }
    fun tooltip(lines: List<Component>, x: Int, y: Int) = tooltip(lines, x, y, seq = false)
    fun tooltipSeq(lines: List<FormattedCharSequence>, x: Int, y: Int) {
        if (!Rec.active) return; var h = lines.size
        for (line in lines) { var last: Style? = null; line.accept { _, st, cp -> h = 31 * h + cp; if (st !== last) { h = 31 * h + st.hashCode(); last = st }; true } }
        if (h == seqHash && tooltipHash == seqFor && Rec.tick - tooltipTick <= 1) { tooltipTick = Rec.tick; return }
        tooltip(lines.map { seqToComponent(it) }, x, y, seq = true); seqHash = h; seqFor = tooltipHash
    }
    fun seqToComponent(s: FormattedCharSequence): Component {
        val out = Component.empty(); val run = StringBuilder(); var style: Style? = null
        s.accept { _, st, cp -> if (st != style && run.isNotEmpty()) { out.append(Component.literal(run.toString()).withStyle(style!!)); run.setLength(0) }; style = st; run.appendCodePoint(cp); true }
        if (run.isNotEmpty()) out.append(Component.literal(run.toString()).withStyle(style!!)); return out
    }
    private fun tooltip(lines: List<Component>, x: Int, y: Int, seq: Boolean) {
        if (!Rec.active) return; val hash = 31 * lines.hashCode() + lines.size
        val again = hash == tooltipHash && Rec.tick - tooltipTick <= 1; tooltipTick = Rec.tick; if (again) return; tooltipHash = hash
        val slot = (DevgineerClient.mc.gui.screen() as? RecContainerScreenAccessor)?.let { runCatching { it.`dc$recHoveredSlot`()?.index }.getOrNull() }
        Rec.emit("tooltip", J(256).n("slot", slot).n("x", x).n("y", y).arr("lines", lines) { sb, c -> RichJson.component(sb, c) }.apply { if (seq) b("seq", true) }.toString())
    }
}
object HudCapture {
    private var installed = false; private var lastSession: RecorderSession? = null
    private val actionBars = RepeatCounter<Pair<Component, Boolean>>(); private val tabRows = RowDiff()
    private var tabHeader: Component? = null; private var tabFooter: Component? = null; private var tabOpen: Boolean? = null; private var tabSeen = false
    private val boardKeys = HashMap<DisplaySlot, String>(); private val drawn = HashMap<UUID, Boolean>(); private var lastBars = ""
    private class TabKey(val disp: Any?, val team: Any?, val prefix: Any?, val suffix: Any?, val color: Any?, val latency: Int, val mode: Any?, val order: Int, val name: String) {
        fun same(o: TabKey) = disp === o.disp && team === o.team && prefix == o.prefix && suffix == o.suffix && color == o.color && latency == o.latency && mode == o.mode && order == o.order && name == o.name
    }
    private class TabRow(val key: TabKey, val json: String)
    private var tabCache = IdentityHashMap<Any, TabRow>()
    fun install() {
        if (installed) return; installed = true
        ClientReceiveMessageEvents.GAME_CANCELED.register { m, ov -> if (Rec.active) DevgineerClient.safely("recorder chat dropped") { dropped("game", m, ov) } }
        ClientReceiveMessageEvents.CHAT_CANCELED.register { m, _, _, _, _ -> if (Rec.active) DevgineerClient.safely("recorder chat dropped") { dropped("chat", m, false) } }
        on<RenderBossBarEvent>(priority = Int.MIN_VALUE) { if (Rec.active) runCatching { drawn[bossBar.id] = !isCancelled } }
        on<TickEvent.End> { if (Rec.active) DevgineerClient.safely("recorder hud") { tick() } }
        Rec.onKeyframe("hud") { keyframe() }; EventBus.subscribe(this)
    }
    fun chatOffered(c: Component, sig: MessageSignature?, src: GuiMessageSource?, tag: GuiMessageTag?) { if (Rec.active) Rec.emit("chatui", chatBody("offered", c, sig, src, tag, null)) }
    fun chatShown(m: GuiMessage) { if (Rec.active) Rec.emit("chatui", chatBody("shown", m.content(), m.signature(), m.source(), m.tag(), m.addedTime())) }
    fun chatDeleted(sig: MessageSignature?) { if (Rec.active) Rec.emit("chatdel", "\"sig\":${sig(sig)}") }
    fun chatCleared(history: Boolean) { if (Rec.active) Rec.emit("chatclear", "\"history\":$history") }
    private fun dropped(src: String, c: Component, overlay: Boolean) = Rec.emit("chat.dropped", J(256).s("src", src).b("overlay", overlay).apply { if (Rec.privateText(c.string)) s("hidden", "private") else comp("c", c) }.toString())
    private fun chatBody(stage: String, c: Component, sig: MessageSignature?, src: GuiMessageSource?, tag: GuiMessageTag?, added: Int?): String {
        val j = J(256).s("stage", stage); if (Rec.privateText(c.string)) return j.s("hidden", "private").toString()
        j.s("src", src?.name).s("tag", tag?.logTag()); if (sig != null) j.raw("sig", sig(sig)); if (added != null) j.n("added", added); return j.comp("c", c).toString()
    }
    private fun sig(s: MessageSignature?) = if (s == null) "null" else uq(Base64.getEncoder().encodeToString(s.bytes()))
    fun actionBar(c: Component, animate: Boolean) {
        if (!Rec.active) return; val prev = actionBars.offer(c to animate) ?: return
        Rec.emit("hud", J(256).s("what", "actionbar").b("anim", animate).n("prevRepeats", prev).comp("c", c).toString())
    }
    fun hudText(what: String, c: Component) { if (Rec.active) Rec.emit("hud", J(256).s("what", what).comp("c", c).toString()) }
    fun hudTimes(fadeIn: Int, stay: Int, fadeOut: Int) { if (Rec.active) Rec.emit("hud", "\"what\":\"times\",\"times\":[$fadeIn,$stay,$fadeOut]") }
    fun hudPlain(what: String) { if (Rec.active) Rec.emit("hud", "\"what\":${uq(what)}") }
    fun toast(t: Toast) {
        if (!Rec.active) return; val sb = StringBuilder(128).append("\"class\":").append(uq(t.javaClass.name))
        RichJson.member(sb, "token") { val tok = t.token; if (tok === Toast.NO_TOKEN) false else { PacketJson.str(sb, tok.toString()); true } }
        RichJson.member(sb, "w") { sb.append(t.width()); true }; RichJson.member(sb, "h") { sb.append(t.height()); true }
        Rec.emit("toast", sb.toString())
    }
    private fun tick() {
        Rec.session.let { s -> if (s !== lastSession) { lastSession = s; tabRows.reset(); tabHeader = null; tabFooter = null; tabOpen = null; tabSeen = false; tabCache.clear(); boardKeys.clear(); lastBars = ""; actionBars.reset() } }
        Rec.guard("hud:tab") { tab(false) }; Rec.guard("hud:board") { boards(false) }; Rec.guard("hud:bars") { bars(false) }
    }
    private fun tab(full: Boolean) {
        val mc = DevgineerClient.mc; if (mc.player == null) return
        val overlay = mc.gui.hud.tabList; val acc = overlay as RecTabOverlayAccessor; val infos = acc.`dc$recPlayerInfos`()
        if (full) tabCache.clear(); val next = IdentityHashMap<Any, TabRow>(infos.size * 2)
        val rows = infos.map { info ->
            val p = info.profile; val team = info.team
            val key = TabKey(info.tabListDisplayName, team, team?.playerPrefix, team?.playerSuffix, team?.color, info.latency, info.gameMode, info.tabListOrder, p.name())
            val cached = tabCache[info]
            val json = if (cached != null && cached.key.same(key)) cached.json else StringBuilder(160).apply {
                PacketJson.str(this, p.id().toString()); append(','); PacketJson.str(this, p.name()); append(','); RichJson.component(this, overlay.getNameForDisplay(info))
                append(',').append(info.latency).append(','); PacketJson.str(this, info.gameMode.serializedName); append(','); RichJson.str(this, team?.name); append(',').append(info.tabListOrder)
            }.toString()
            next[info] = TabRow(key, json); json
        }
        tabCache = next; if (full) tabRows.reset()
        val d = tabRows.diff(rows); val header = acc.`dc$recHeader`(); val footer = acc.`dc$recFooter`(); val open = acc.`dc$recVisible`()
        val hc = full || !tabSeen || header != tabHeader; val fc = full || !tabSeen || footer != tabFooter; val oc = full || open != tabOpen
        if (d.changed.isEmpty() && !d.countChanged && !hc && !fc && !oc) return
        tabSeen = true; tabHeader = header; tabFooter = footer; tabOpen = open
        val j = J(512).b("open", open).n("count", rows.size).apply { if (hc) comp("header", header); if (fc) comp("footer", footer) }
            .arr("rows", d.changed) { sb, i -> sb.append('[').append(i).append(',').append(rows[i]).append(']') }
        Rec.emit("tab", kfPrefix(full) + j.toString())
    }
    private fun boards(full: Boolean) {
        val board = DevgineerClient.mc.level?.scoreboard ?: return; if (full) boardKeys.clear()
        for (slot in DisplaySlot.entries) {
            val obj = board.getDisplayObjective(slot)
            if (obj == null) { if (boardKeys.remove(slot) != null) Rec.emit("board", "\"slot\":${uq(slot.serializedName)},\"obj\":null"); continue }
            val entries = if (slot == DisplaySlot.SIDEBAR) board.listPlayerScores(obj).filter { !it.isHidden }
                .sortedWith(compareByDescending<PlayerScoreEntry> { it.value() }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.owner() }).take(15)
            else board.listPlayerScores(obj).sortedBy { it.owner() }
            val lines = entries.map { Triple(it, PlayerTeam.formatNameForTeam(board.getPlayersTeam(it.owner()), it.ownerName()), it.display()) }
            val key = "${obj.name}\u0000${obj.displayName.hashCode()}\u0000" + lines.joinToString("\u0001") { (e, l, d) -> "${e.owner()}\u0002${e.value()}\u0002${l.hashCode()}\u0002${d?.hashCode()}" }
            if (!full && boardKeys[slot] == key) continue; boardKeys[slot] = key
            Rec.emit("board", kfPrefix(full) + J(1024).s("slot", slot.serializedName).s("obj", obj.name).comp("title", obj.displayName)
                .arr("lines", lines) { sb, (e, l, d) -> sb.append('['); PacketJson.str(sb, e.owner()); sb.append(',').append(e.value()).append(','); RichJson.component(sb, l); d?.let { sb.append(','); RichJson.component(sb, it) }; sb.append(']') }.toString())
        }
    }
    private fun bars(full: Boolean) {
        val events = (DevgineerClient.mc.gui.hud.bossOverlay as RecBossOverlayAccessor).`dc$recEvents`()
        drawn.keys.retainAll(events.keys)
        val now = StringBuilder(256).apply {
            var i = 0
            for ((id, e) in events) {
                if (i++ > 0) append(','); append('['); PacketJson.str(this, id.toString()); append(','); RichJson.component(this, e.name)
                append(','); PacketJson.num(this, e.progress); append(','); PacketJson.str(this, e.color.getName()); append(','); PacketJson.str(this, e.overlay.getName())
                append(',').append(e.shouldDarkenScreen()).append(',').append(e.shouldPlayBossMusic()).append(',').append(e.shouldCreateWorldFog()).append(',').append(drawn[id]?.toString() ?: "null").append(']')
            }
        }.toString()
        if (!full && now == lastBars) return; lastBars = now; Rec.emit("bars", "${kfPrefix(full)}\"d\":[$now]")
    }
    private fun keyframe() {
        Rec.guard("hud:kf hud") {
            val g = DevgineerClient.mc.gui.hud as RecGuiAccessor
            Rec.emit("hud", J(256).n("kf", Rec.keyframeId).s("what", "state").comp("title", g.`dc$recTitle`()).comp("subtitle", g.`dc$recSubtitle`())
                .n("titleTime", g.`dc$recTitleTime`()).raw("times", "[${g.`dc$recTitleFadeIn`()},${g.`dc$recTitleStay`()},${g.`dc$recTitleFadeOut`()}]")
                .comp("actionbar", g.`dc$recOverlayMessage`()).n("actionbarTime", g.`dc$recOverlayMessageTime`()).b("anim", g.`dc$recAnimateOverlay`()).toString())
        }
        Rec.guard("hud:kf tab") { tab(true) }; Rec.guard("hud:kf board") { boards(true) }; Rec.guard("hud:kf board state") { boardState() }; Rec.guard("hud:kf bars") { bars(true) }
    }
    private fun boardState() {
        val board = DevgineerClient.mc.level?.scoreboard ?: return
        Rec.emit("kfboard", J(4096).n("kf", Rec.keyframeId)
            .arr("objectives", board.objectives) { sb, o ->
                sb.append("{\"name\":"); PacketJson.str(sb, o.name); RichJson.member(sb, "criteria") { PacketJson.str(sb, o.criteria.name); true }
                sb.append(",\"title\":"); RichJson.component(sb, o.displayName); sb.append(",\"render\":"); PacketJson.str(sb, o.renderType.serializedName)
                sb.append(",\"scores\":"); RichJson.arr(sb, board.listPlayerScores(o).sortedBy { it.owner() }) { o2, e ->
                    o2.append('['); PacketJson.str(o2, e.owner()); o2.append(',').append(e.value()); e.display()?.let { o2.append(','); RichJson.component(o2, it) }; o2.append(']')
                }; sb.append('}')
            }
            .arr("teams", board.playerTeams) { sb, t ->
                sb.append('['); PacketJson.str(sb, t.name); sb.append(','); RichJson.component(sb, t.displayName); sb.append(','); RichJson.component(sb, t.playerPrefix)
                sb.append(','); RichJson.component(sb, t.playerSuffix); sb.append(','); PacketJson.str(sb, t.color.map { it.serializedName }.orElse("reset")); sb.append(',')
                RichJson.arr(sb, t.players.sorted()) { o2, p -> PacketJson.str(o2, p) }; sb.append(']')
            }.toString())
    }
}
internal class RowDiff {
    class Result(val changed: List<Int>, val countChanged: Boolean)
    private var last: List<String>? = null
    fun reset() { last = null }
    fun diff(rows: List<String>): Result { val b = last; last = rows; return if (b == null) Result(rows.indices.toList(), true) else Result(rows.indices.filter { it >= b.size || b[it] != rows[it] }, b.size != rows.size) }
}
internal class RepeatCounter<T> {
    private object NONE; private var last: Any? = NONE; private var repeats = 0
    fun reset() { last = NONE; repeats = 0 }
    fun offer(v: T): Int? = if (last !== NONE && last == v) { repeats++; null } else repeats.also { last = v; repeats = 0 }
}
object EffectsCapture {
    @Volatile var sounds = true; @Volatile var particles = true
    private var listening = false; private class Heard(val inst: SoundInstance, val weighed: WeighedSoundEvents?, val range: Float)
    private val heard = ThreadLocal<Heard?>(); private val lock = Any()
    private val buf = ParticleBuffer { StringBuilder(64).also { sb -> RichJson.particle(sb, it as ParticleOptions) }.toString() }
    private val particleIds = ConcurrentHashMap<Any, String>(); private val classNames = HashMap<Class<*>, String>(); private var failures = 0
    fun install() {
        ClientLifecycleEvents.CLIENT_STARTED.register { _ -> DevgineerClient.safely("recorder sound listener") { listen() } }
        ClientTickEvents.END_CLIENT_TICK.register { _ -> DevgineerClient.safely("recorder effects tick") { if (!listening) listen(); if (Rec.active) flushParticles() else synchronized(lock) { buf.clear() } } }
    }
    private fun listen() {
        if (listening) return; val sm = DevgineerClient.mc.soundManager ?: return
        sm.addListener(SoundEventListener { inst, weighed, range -> if (Rec.active && sounds) heard.set(Heard(inst, weighed, range)) }); listening = true
    }
    @JvmStatic fun played(inst: SoundInstance?, result: SoundEngine.PlayResult?) {
        if (!Rec.active || !sounds || inst == null) return
        try {
            val h = heard.get()?.takeIf { it.inst === inst }; heard.remove()
            val j = J(320).s("id", runCatching { inst.identifier }.getOrNull()?.toString())
            RichJson.member(j.sb, "file") { val s = inst.sound ?: return@member false; PacketJson.str(j.sb, s.location.toString()); true }
            RichJson.member(j.sb, "path") { val s = inst.sound ?: return@member false; PacketJson.str(j.sb, s.path.toString()); true }
            RichJson.member(j.sb, "src") { PacketJson.str(j.sb, inst.source.name); true }; j.vec("pos", inst.x, inst.y, inst.z)
            RichJson.member(j.sb, "vol") { if (inst.sound == null) false else { PacketJson.num(j.sb, inst.volume); true } }
            RichJson.member(j.sb, "pitch") { if (inst.sound == null) false else { PacketJson.num(j.sb, inst.pitch); true } }
            RichJson.member(j.sb, "att") { PacketJson.str(j.sb, inst.attenuation.name); true }; j.b("rel", inst.isRelative).b("loop", inst.isLooping).n("delay", inst.delay)
            if (h != null) { j.n("range", h.range); RichJson.member(j.sb, "sub") { val c = h.weighed?.subtitle ?: return@member false; RichJson.component(j.sb, c); true } }
            Rec.emit("snd", j.s("cls", PacketJson.simpleName(inst.javaClass)).s("res", result?.name).toString())
        } catch (t: Throwable) { fail("snd", t) }
    }
    @JvmStatic fun recordingSounds(): Boolean = Rec.active && sounds
    @JvmStatic fun stopped(inst: SoundInstance?, active: Boolean) {
        if (!Rec.active || !sounds) return
        try {
            val j = J(128).s("what", "inst").s("id", inst?.let { runCatching { it.identifier }.getOrNull()?.toString() })
            if (inst != null) { RichJson.member(j.sb, "src") { PacketJson.str(j.sb, inst.source.name); true }; j.s("cls", PacketJson.simpleName(inst.javaClass)) }
            Rec.emit("sndstop", j.b("active", active).toString())
        } catch (t: Throwable) { fail("sndstop", t) }
    }
    @JvmStatic fun stoppedMatching(id: Identifier?, src: SoundSource?) { if (Rec.active && sounds) try { Rec.emit("sndstop", J(96).s("what", "match").s("id", id?.toString()).s("src", src?.name).toString()) } catch (t: Throwable) { fail("sndstop", t) } }
    @JvmStatic fun stoppedAll() { if (Rec.active && sounds) try { Rec.emit("sndstop", "\"what\":\"all\"") } catch (t: Throwable) { fail("sndstop", t) } }
    @JvmStatic fun requested(opts: ParticleOptions?, force: Boolean, always: Boolean, x: Double, y: Double, z: Double, dx: Double, dy: Double, dz: Double) {
        if (!Rec.active || !particles || opts == null) return
        try {
            val id = particleIds.getOrPut(opts.type) { runCatching { BuiltInRegistries.PARTICLE_TYPE.getKey(opts.type)?.toString() }.getOrNull() ?: PacketJson.simpleName(opts.javaClass) }
            synchronized(lock) { buf.request(id, opts, x, y, z, dx, dy, dz, force, always) }
        } catch (t: Throwable) { fail("ptc", t) }
    }
    @JvmStatic fun requestDone() { if (Rec.active && particles) try { synchronized(lock) { buf.requestDone() } } catch (t: Throwable) { fail("ptc", t) } }
    @JvmStatic fun spawned(p: Particle?) {
        if (!Rec.active || !particles || p == null) return
        try {
            val a = p as RecParticleAccessor; val cls = classNames.getOrPut(p.javaClass) { ParticleBuffer.className(p.javaClass.name) }
            synchronized(lock) { buf.spawned(cls, a.ec_getX(), a.ec_getY(), a.ec_getZ(), a.ec_getXd(), a.ec_getYd(), a.ec_getZd(), a.ec_getLifetime()) }
        } catch (t: Throwable) { fail("ptc", t) }
    }
    @JvmStatic fun emitter(entity: Entity?, opts: ParticleOptions?, lifetime: Int) {
        if (!Rec.active || !particles || opts == null) return
        try {
            val type = entity?.let { runCatching { BuiltInRegistries.ENTITY_TYPE.getKey(it.type).toString() }.getOrNull() }
            synchronized(lock) { buf.emitter(entity?.id ?: -1, type, opts, lifetime) }
        } catch (t: Throwable) { fail("ptc", t) }
    }
    private fun flushParticles() { val snap = synchronized(lock) { buf.take() } ?: return; Rec.emitLazy("ptc", snap.est, "ptc") { snap.json() } }
    private fun fail(what: String, t: Throwable) { if (failures++ < 5) DevgineerClient.logger.error("[dc] recorder $what capture failed", t); runCatching { Rec.emitError("effects:$what", t) } }
}
class ParticleBuffer(private val optsJson: (Any) -> String) {
    internal class Emit(val id: Int, val type: String?, val o: Int, val lifetime: Int)
    private var reqD = DoubleArray(6 * 64); private var reqI = IntArray(REQ_INTS * 64); private var nReq = 0
    private var spD = DoubleArray(6 * 64); private var spI = IntArray(2 * 64); private var nSp = 0
    private val emitRows = ArrayList<Emit>(); private val strings = ArrayList<String>(); private val stringIndex = HashMap<String, Int>()
    private val opts = ArrayList<Any>(); private val optsIndex = IdentityHashMap<Any, Int>()
    private var spawnedCount = 0; private var openRequest = -1; private var openRequestSpawnedAt = -1
    fun optsIndex(key: Any): Int = optsIndex.getOrPut(key) { opts += key; opts.size - 1 }
    private fun str(s: String): Int = stringIndex.getOrPut(s) { strings += s; strings.size - 1 }
    fun request(typeId: String, key: Any, x: Double, y: Double, z: Double, dx: Double, dy: Double, dz: Double, force: Boolean, always: Boolean) {
        openRequest = -1; openRequestSpawnedAt = -1
        if (nReq * REQ_INTS == reqI.size) { reqI = reqI.copyOf(reqI.size * 2); reqD = reqD.copyOf(reqD.size * 2) }
        val d = nReq * 6; reqD[d] = x; reqD[d + 1] = y; reqD[d + 2] = z; reqD[d + 3] = dx; reqD[d + 4] = dy; reqD[d + 5] = dz
        val i = nReq * REQ_INTS; reqI[i] = str(typeId); reqI[i + 1] = (if (force) 1 else 0) or (if (always) 2 else 0); reqI[i + 2] = optsIndex(key); reqI[i + 3] = -1
        openRequest = nReq++; openRequestSpawnedAt = spawnedCount
    }
    fun requestDone() { if (openRequest >= 0) { reqI[openRequest * REQ_INTS + 3] = spawnedCount - openRequestSpawnedAt; openRequest = -1; openRequestSpawnedAt = -1 } }
    fun spawned(cls: String, x: Double, y: Double, z: Double, xd: Double, yd: Double, zd: Double, lifetime: Int) {
        spawnedCount++; if (nSp * 2 == spI.size) { spI = spI.copyOf(spI.size * 2); spD = spD.copyOf(spD.size * 2) }
        val d = nSp * 6; spD[d] = x; spD[d + 1] = y; spD[d + 2] = z; spD[d + 3] = xd; spD[d + 4] = yd; spD[d + 5] = zd
        spI[nSp * 2] = str(cls); spI[nSp * 2 + 1] = lifetime; nSp++
    }
    fun emitter(entityId: Int, entityType: String?, key: Any, lifetime: Int) { emitRows += Emit(entityId, entityType, optsIndex(key), lifetime) }
    class Snapshot internal constructor(
        private val reqD: DoubleArray, private val reqI: IntArray, private val nReq: Int,
        private val spD: DoubleArray, private val spI: IntArray, private val nSp: Int,
        private val emits: List<Emit>, private val strings: List<String>, private val opts: List<Any>, private val optsJson: (Any) -> String,
    ) {
        val est: Int get() = 64 + nReq * 160 + nSp * 150 + emits.size * 48 + opts.size * 96
        private fun rowStart(sb: StringBuilder, r: Int, strIdx: Int, d: DoubleArray) {
            if (r > 0) sb.append(','); sb.append('['); PacketJson.str(sb, strings[strIdx])
            for (k in 0 until 6) { sb.append(','); PacketJson.num(sb, d[r * 6 + k]) }
        }
        fun json(): String = StringBuilder(est).apply {
            append("\"opts\":["); opts.forEachIndexed { i, o -> if (i > 0) append(','); append(optsJson(o)) }; append(']')
            if (nReq > 0) {
                append(",\"req\":[")
                for (r in 0 until nReq) {
                    val i = r * REQ_INTS; rowStart(this, r, reqI[i], reqD)
                    val f = reqI[i + 1]; val made = reqI[i + 3]
                    append(',').append(f and 1 != 0).append(',').append(f and 2 != 0).append(',').append(reqI[i + 2]).append(','); if (made < 0) append("null") else append(made); append(']')
                }; append(']')
            }
            if (nSp > 0) {
                append(",\"spawned\":[")
                for (r in 0 until nSp) { rowStart(this, r, spI[r * 2], spD); append(',').append(spI[r * 2 + 1]).append(']') }
                append(']')
            }
            if (emits.isNotEmpty()) { append(",\"emit\":"); RichJson.arr(this, emits) { o, e -> o.append('[').append(e.id).append(','); RichJson.str(o, e.type); o.append(',').append(e.o).append(',').append(e.lifetime).append(']') } }
        }.toString()
    }
    fun take(): Snapshot? {
        openRequest = -1; openRequestSpawnedAt = -1; if (nReq == 0 && nSp == 0 && emitRows.isEmpty()) { clear(); return null }
        return Snapshot(reqD.copyOf(nReq * 6), reqI.copyOf(nReq * REQ_INTS), nReq, spD.copyOf(nSp * 6), spI.copyOf(nSp * 2), nSp, ArrayList(emitRows), ArrayList(strings), ArrayList(opts), optsJson).also { clear() }
    }
    fun clear() {
        nReq = 0; nSp = 0; emitRows.clear(); strings.clear(); stringIndex.clear(); opts.clear(); optsIndex.clear(); spawnedCount = 0; openRequest = -1; openRequestSpawnedAt = -1
        if (reqI.size > REQ_INTS * 65536) { reqD = DoubleArray(6 * 64); reqI = IntArray(REQ_INTS * 64) }
        if (spI.size > 2 * 65536) { spD = DoubleArray(6 * 64); spI = IntArray(2 * 64) }
    }
    companion object { private const val VANILLA = "net.minecraft.client.particle."; private const val REQ_INTS = 4; fun className(binaryName: String) = if (binaryName.startsWith(VANILLA)) binaryName.substring(VANILLA.length) else binaryName }
}
object ThumbCapture {
    @Volatile var on = false; @Volatile var fps = 1.0
    const val QUALITY = 0.75f; private const val MAX_IN_FLIGHT = 3; private const val IN_FLIGHT_TIMEOUT_MS = 5_000L; private const val QUEUE_FRAMES = 4
    private val requests: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var lastNs = 0L; private val inFlight = AtomicInteger(); @Volatile private var inFlightSinceMs = 0L
    private val skippedGpu = AtomicInteger(); private val skippedQueue = AtomicInteger(); private val skippedTyping = AtomicInteger()
    private class Job(val session: RecorderSession, val seq: Long, val rel: String, val abgr: IntArray, val w: Int, val h: Int, val ow: Int, val oh: Int)
    private val queue = LinkedBlockingQueue<Job>(QUEUE_FRAMES); private val pool = ConcurrentLinkedQueue<IntArray>(); @Volatile private var encoder: Thread? = null
    fun install() {
        onReceive<ClientboundSetTitleTextPacket>(priority = Int.MIN_VALUE) { request("title") }
        onReceive<ClientboundSetSubtitleTextPacket>(priority = Int.MIN_VALUE) { request("subtitle") }
        EventBus.subscribe(this)
    }
    fun request(why: String) { if (on && Rec.active) requests += why }
    fun onFrameEnd() {
        if (!on) { if (requests.isNotEmpty()) requests.clear(); pool.clear(); return }
        if (!Rec.active) { pool.clear(); return }
        DevgineerClient.safely("recorder thumb") { capture() }
    }
    private fun capture() {
        val now = System.nanoTime(); val due = now - lastNs >= (1e9 / fps.coerceIn(0.1, 60.0)).toLong()
        if (!due && requests.isEmpty()) return
        if (inFlight.get() >= MAX_IN_FLIGHT) {
            if (System.currentTimeMillis() - inFlightSinceMs < IN_FLIGHT_TIMEOUT_MS) { if (due) { lastNs = now; skippedGpu.incrementAndGet() }; return }
            inFlight.set(0)
        }
        val whys = ArrayList<String>(2).apply { requests.toList().forEach { if (requests.remove(it)) add(it) }; if (due) add("fps") }
        lastNs = now; if (InputCapture.redactKeys(DevgineerClient.mc.gui.screen())) { skippedTyping.incrementAndGet(); return }
        val session = Rec.session ?: return; val target = DevgineerClient.mc.gameRenderer.mainRenderTarget()
        val fw = target.width; val fh = target.height; val tex = target.colorTexture ?: return
        if (fw <= 0 || fh <= 0 || tex.format.blockSize() != 4) return
        val (ow, oh) = ThumbMath.outSize(fw, fh); val seq = Rec.nextSeq(); val env = Rec.envelope("thumb", seq)
        val ms = System.currentTimeMillis(); val rel = ThumbMath.relPath(maxOf(1, session.currentPart), seq); val why = whys.sorted().joinToString("+")
        if (inFlight.getAndIncrement() == 0) inFlightSinceMs = System.currentTimeMillis()
        try {
            val device = RenderSystem.getDevice()
            val buf = device.createBuffer({ "Recorder thumbnail" }, GpuBuffer.USAGE_MAP_READ or GpuBuffer.USAGE_COPY_DST, fw.toLong() * fh * 4)
            try { device.createCommandEncoder().copyTextureToBuffer(tex, buf, 0L, Runnable { delivered(buf, session, seq, env, ms, rel, why, fw, fh, ow, oh) }, 0) }
            catch (t: Throwable) { runCatching { buf.close() }; throw t }
        } catch (t: Throwable) { inFlight.decrementAndGet(); throw t }
    }
    private fun delivered(buf: GpuBuffer, session: RecorderSession, seq: Long, env: String, ms: Long, rel: String, why: String, fw: Int, fh: Int, ow: Int, oh: Int) {
        inFlight.updateAndGet { if (it > 0) it - 1 else 0 }; var abgr: IntArray? = null
        try { if (Rec.session === session && session.running) buf.map(true, false).use { v -> abgr = pixels(fw * fh).also { v.data().asIntBuffer().get(it) } } }
        catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder thumb read failed", t) } finally { runCatching { buf.close() } }
        val px = abgr ?: return; if (Rec.session !== session || !session.running) { recycle(px); return }
        if (queue.offer(Job(session, seq, rel, px, fw, fh, ow, oh))) ensureEncoder() else { skippedQueue.incrementAndGet(); recycle(px); return }
        val sg = skippedGpu.getAndSet(0); val sq = skippedQueue.getAndSet(0); val st = skippedTyping.getAndSet(0)
        val skipped = if (sg + sq + st > 0) ",\"skipped\":{\"gpu\":$sg,\"queue\":$sq,\"typing\":$st}" else ""
        val body = ",\"file\":${uq(rel)},\"w\":$ow,\"h\":$oh,\"why\":${uq(why)},\"fw\":$fw,\"fh\":$fh,\"q\":$QUALITY$skipped}"
        Rec.emitLine(seq, env.length + body.length, "thumb", ms) { env + body }
    }
    private fun pixels(n: Int): IntArray { while (true) { val a = pool.poll() ?: return IntArray(n); if (a.size == n) return a } }
    private fun recycle(a: IntArray) { if (on && Rec.active && pool.size < 2) pool.offer(a) }
    private fun ensureEncoder() { if (encoder?.isAlive != true) synchronized(this) { if (encoder?.isAlive != true) encoder = Thread(::encodeLoop, "dc-recorder-thumbs").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() } } }
    private fun encodeLoop() {
        while (true) {
            val job = try { queue.take() } catch (_: InterruptedException) { return }
            if (job.session.isAbandoned) { recycle(job.abgr); continue }
            try {
                val bytes = try { ThumbMath.jpeg(ThumbMath.downscale(ThumbMath.fromGl(job.abgr, job.w, job.h), job.w, job.h, job.ow, job.oh), job.ow, job.oh, QUALITY) } finally { recycle(job.abgr) }
                write(job, bytes)
            } catch (t: Throwable) {
                DevgineerClient.logger.warn("[dc] recorder thumb ${job.rel} failed", t)
                if (Rec.session === job.session) Rec.emit("error", "\"p\":\"thumb\",\"of\":${job.seq},\"file\":${uq(job.rel)},\"err\":${uq(t.toString())}")
            }
        }
    }
    private fun write(job: Job, bytes: ByteArray) {
        for (attempt in 0 until 20) {
            if (job.session.isAbandoned) return; val dir = job.session.dir
            if (Files.isDirectory(dir)) {
                try { writeInto(dir, job.rel, bytes); if (job.session.isAbandoned) runCatching { RecorderFiles.deleteRecursively(dir) }; return }
                catch (_: NoSuchFileException) {}
            } else if (!job.session.running && attempt > 0) return
            Thread.sleep(100)
        }
        throw IOException("recording directory unavailable: ${job.session.dir}")
    }
    internal fun writeInto(dir: Path, rel: String, bytes: ByteArray) {
        val f = dir.resolve(rel); var p = dir
        for (part in dir.relativize(f.parent)) { p = p.resolve(part.toString()); try { Files.createDirectory(p) } catch (_: FileAlreadyExistsException) {} }
        Files.write(f, bytes)
    }
}
object ThumbMath {
    const val SCALE = 4
    fun fromGl(abgr: IntArray, w: Int, h: Int): IntArray {
        for (y in 0 until (h + 1) / 2) { val top = y * w; val bot = (h - 1 - y) * w; for (x in 0 until w) { val a = argb(abgr[top + x]); abgr[top + x] = argb(abgr[bot + x]); abgr[bot + x] = a } }
        return abgr
    }
    private fun argb(p: Int) = 0xFF000000.toInt() or ((p and 0xFF) shl 16) or (p and 0xFF00) or ((p ushr 16) and 0xFF)
    fun outSize(w: Int, h: Int) = maxOf(1, w / SCALE) to maxOf(1, h / SCALE)
    fun relPath(part: Int, seq: Long) = "thumbs/part%04d/%d.jpg".format(part, seq)
    fun downscale(src: IntArray, w: Int, h: Int, ow: Int, oh: Int): IntArray {
        if (w == ow && h == oh) return src; val out = IntArray(ow * oh)
        for (y in 0 until oh) {
            val y0 = (y.toLong() * h / oh).toInt(); val y1 = minOf(h, maxOf(y0 + 1, ((y + 1).toLong() * h / oh).toInt()))
            for (x in 0 until ow) {
                val x0 = (x.toLong() * w / ow).toInt(); val x1 = minOf(w, maxOf(x0 + 1, ((x + 1).toLong() * w / ow).toInt()))
                var r = 0L; var g = 0L; var b = 0L; var n = 0
                for (yy in y0 until y1) { val row = yy * w; for (xx in x0 until x1) { val p = src[row + xx]; r += (p ushr 16) and 0xFF; g += (p ushr 8) and 0xFF; b += p and 0xFF; n++ } }
                if (n == 0) n = 1; out[y * ow + x] = (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            }
        }
        return out
    }
    fun jpeg(px: IntArray, w: Int, h: Int, quality: Float): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, w, h, px, 0, w) }
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next(); val out = ByteArrayOutputStream(w * h / 4)
        try { MemoryCacheImageOutputStream(out).use { ios -> writer.output = ios; writer.write(null, IIOImage(img, null, null), writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = quality }) } }
        finally { writer.dispose() }
        return out.toByteArray()
    }
}
