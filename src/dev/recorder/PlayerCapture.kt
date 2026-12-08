package com.devgineerclient.recorder
import com.adm.events.*
import com.adm.events.core.*
import com.devgineerclient.DevgineerClient
import com.devgineerclient.mixin.*
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents
import net.fabricmc.fabric.api.client.screen.v1.*
import net.fabricmc.fabric.api.event.client.player.*
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.*
import net.minecraft.client.gui.components.*
import net.minecraft.client.gui.screens.*
import net.minecraft.client.gui.screens.inventory.*
import net.minecraft.client.input.*
import net.minecraft.client.player.LocalPlayer
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.BlockPos
import net.minecraft.sounds.SoundSource
import net.minecraft.world.*
import net.minecraft.world.entity.Entity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.*
import java.lang.management.ManagementFactory
private val pFailLogged = HashSet<String>()
private inline fun pGuard(tag: String, what: String, block: () -> Unit) {
    try { block() } catch (t: Throwable) { if (pFailLogged.add("$tag:$what")) DevgineerClient.logger.error("[dc] recorder $tag $what failed", t); Rec.emitError("$tag:$what", t) }
}
private fun pq(s: String?) = RecorderFiles.q(s)
object InputCapture {
    private val mc get() = DevgineerClient.mc
    private fun on() = Rec.active && DungeonRecorder.inputOn
    private val cur = InputJson.SampleBuffer(); private val look = InputJson.SampleBuffer()
    private var installed = false; private class Pending(val seq: Long, val env: String, val ms: Long, val body: String)
    private val pending = HashMap<String, Pending>(); private var attackHeld = false
    fun install() {
        if (installed) return; installed = true; EventBus.subscribe(this)
        ClientHotbarScrollEvents.AFTER.register { _, from, to, dx, dy -> if (on()) DevgineerClient.safely("recorder hotbar") { event("attempt", J().s("what", "hotbar_scroll").n("from", from).n("to", to).n("dx", dx).n("dy", dy).b("cancelled", false).toString()) } }
        ClientSendMessageEvents.CHAT.register { typed("chat", it, null) }; ClientSendMessageEvents.COMMAND.register { typed("command", it, null) }
        ClientSendMessageEvents.CHAT_CANCELED.register { typed("chat", it, true) }; ClientSendMessageEvents.COMMAND_CANCELED.register { typed("command", it, true) }
        ClientPlayerBlockBreakEvents.AFTER.register { _, _, pos, state -> if (on()) DevgineerClient.safely("recorder broke") { event("broke", J().pos("pos", pos).s("state", BlockStateParser.serialize(state)).toString()) } }
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            ScreenKeyboardEvents.afterKeyPress(screen).register { s, k -> screenKey("screen.afterKeyPress", s, k) }
            ScreenKeyboardEvents.afterKeyRelease(screen).register { s, k -> screenKey("screen.afterKeyRelease", s, k) }
            ScreenMouseEvents.afterMouseClick(screen).register { s, e, c -> screenMouse("screen.afterMouseClick", s, e, c); c }
            ScreenMouseEvents.afterMouseRelease(screen).register { s, e, c -> screenMouse("screen.afterMouseRelease", s, e, c); c }
            ScreenMouseEvents.afterMouseDrag(screen).register { s, e, dx, dy, c -> screenMouse("screen.afterMouseDrag", s, e, c, dx, dy); c }
            ScreenMouseEvents.afterMouseScroll(screen).register { s, x, y, dx, dy, c -> if (on()) DevgineerClient.safely("recorder screen scroll") { event("attempt", J().s("what", "screen.afterMouseScroll").n("x", x).n("y", y).n("dx", dx).n("dy", dy).b("consumed", c).s("screen", screenName(s)).toString()) }; c }
        }
        Rec.onKeyframe("input") { aim(force = true) }
    }
    private inline fun <reified T : Event> onRec(name: String, crossinline fn: T.() -> Unit) {
        on<T>(priority = Int.MIN_VALUE) { if (on()) DevgineerClient.safely("recorder $name") { fn() } }
    }
    init {
        onRec<InputEvent>("bind") { event("bind", "${if (redactKeys(mc.gui.screen())) "\"redacted\":true" else "\"key\":${pq(key.name)}"},\"cancelled\":$isCancelled") }
        onRec<GuiEvent.SlotClick>("slot click") { event("attempt", J().s("what", "slot_click").n("slot", slotIndex).n("button", button).b("cancelled", isCancelled).s("screen", screenName(screen)).toString()) }
        onRec<BlockInteractEvent>("block interact") { event("attempt", J().s("what", "block_interact").pos("pos", pos).b("cancelled", isCancelled).toString()) }
        onRec<EntityInteractEvent>("entity interact") { event("attempt", J().s("what", "entity_interact").n("eid", entity.id).s("etype", RichJson.registryId(entity.type)).vec("pos", pos.x, pos.y, pos.z).b("cancelled", isCancelled).toString()) }
        onRec<ScreenEvent.MouseClick>("screen click") { screenClick("screen_click", screen, click, isCancelled) }
        onRec<ScreenEvent.MouseRelease>("screen release") { screenClick("screen_release", screen, click, isCancelled) }
        onRec<ScreenEvent.KeyPress>("screen key") { event("attempt", "\"what\":\"screen_key\",${if (redactKeys(screen)) "\"redacted\":true" else keyMembers(input)},\"cancelled\":$isCancelled,\"screen\":${pq(screenName(screen))}") }
        onRec<UseItemOnPostEvent>("use on") { event("useon", "\"hand\":${pq(hand.name)},${blockHit(hitResult)},\"result\":${result(interactionResult)}") }
        on<MessageSentEvent>(priority = Int.MIN_VALUE) { typed("odin", message, isCancelled) }
        on<TickEvent.End> { if (Rec.active) DevgineerClient.safely("recorder input tick") { onTick() } }
    }
    @JvmStatic fun key(action: Int, ev: KeyEvent) {
        if (!on()) return; val s = mc.gui.screen()
        event("key", if (redactKeys(s)) "\"redacted\":true,\"screen\":${pq(screenName(s))}" else "${keyMembers(ev)},\"act\":$action,\"screen\":${pq(screenName(s))},\"maps\":${maps { it.matches(ev) }}")
    }
    @JvmStatic fun charTyped(ev: CharacterEvent) {
        if (!on() || !Rec.typedChat) return; val scr = screenName(mc.gui.screen())
        event("char", if (redactKeys(mc.gui.screen())) "\"redacted\":true,\"screen\":${pq(scr)}" else J().n("cp", ev.codepoint()).s("s", ev.codepointAsString()).s("screen", scr).toString())
    }
    @JvmStatic fun button(info: MouseButtonInfo, action: Int, gx: Double, gy: Double) {
        if (!on()) return; val ev = MouseButtonEvent(gx, gy, info)
        event("btn", J().n("b", info.button()).n("act", action).n("mods", info.modifiers()).n("gx", gx).n("gy", gy).s("screen", screenName(mc.gui.screen())).raw("maps", maps { it.matchesMouse(ev) }).toString())
    }
    @JvmStatic fun scroll(dx: Double, dy: Double) { if (on()) event("scroll", J().n("dx", dx).n("dy", dy).s("screen", screenName(mc.gui.screen())).toString()) }
    @JvmStatic fun move(x: Double, y: Double, grabbed: Boolean) {
        if (on() && DungeonRecorder.cursorMovesOn) Rec.session?.let { s -> cur.add(s) { it.append(Rec.nowNs()).append(','); PacketJson.num(it, x); it.append(','); PacketJson.num(it, y); it.append(',').append(grabbed) } }
    }
    @JvmStatic fun turn(dYaw: Double, dPitch: Double) {
        if (on()) Rec.session?.let { s -> look.add(s) { it.append(Rec.nowNs()).append(','); PacketJson.num(it, dYaw); it.append(','); PacketJson.num(it, dPitch) } }
    }
    @JvmStatic fun actHead(what: String, arg: String?) {
        if (!on()) return; pending.remove(what)?.let { finish(it, false, null) }
        val seq = Rec.nextSeq(); pending[what] = Pending(seq, Rec.envelope("act", seq), System.currentTimeMillis(), "\"what\":${pq(what)}${arg?.let { ",\"arg\":$it" } ?: ""},\"aim\":${aimJson()}")
    }
    @JvmStatic fun actReturn(what: String, ret: String?) { pending.remove(what)?.let { finish(it, true, ret) } }
    @JvmStatic fun continueAttackHead(down: Boolean) { if (on()) { val w = down || attackHeld; attackHeld = down; if (w) actHead("continueAttack", down.toString()) } }
    private fun finish(p: Pending, done: Boolean, ret: String?) { flushMotion(); val l = "${p.env},${p.body},\"done\":$done${ret?.let { ",\"r\":$it" } ?: ""}}"; Rec.emitLine(p.seq, l.length, "act", p.ms) { l } }
    @JvmStatic fun used(hand: InteractionHand, r: InteractionResult?) { if (on()) event("use", "\"hand\":${pq(hand.name)},\"result\":${result(r)}") }
    @JvmStatic fun interacted(target: Entity, hit: EntityHitResult, hand: InteractionHand, r: InteractionResult?) {
        if (on()) event("interact", J().n("id", target.id).s("etype", RichJson.registryId(target.type)).s("hand", hand.name).vec("hit", hit.location.x, hit.location.y, hit.location.z).raw("result", result(r)).toString())
    }
    @JvmStatic fun attacked(target: Entity) { if (on()) event("attack", J().n("id", target.id).s("etype", RichJson.registryId(target.type)).toString()) }
    @JvmStatic fun breakProgress(breaker: Int, pos: BlockPos, stage: Int) { if (on()) event("break", J().n("by", breaker).b("self", breaker == mc.player?.id).pos("pos", pos).n("stage", stage).toString()) }
    fun mineMembers(): String {
        if (!DungeonRecorder.inputOn) return ""; val gm = mc.gameMode ?: return ""; if (!gm.isDestroying) return ""
        val acc = gm as GameModeDestroyAccessor
        return ",\"mine\":{${J().pos("pos", acc.`dc$destroyBlockPos`()).n("stage", gm.destroyStage).n("progress", acc.`dc$destroyProgress`())}}"
    }
    private fun onTick() { if (pending.isNotEmpty()) { val left = pending.values.toList(); pending.clear(); left.forEach { finish(it, false, null) } }; flushMotion(); if (on()) aim(false) }
    private fun aim(force: Boolean) { if (!on()) return; val a = aimJson(); if (Rec.changed("aim", a) || force) event("aim", RecorderFiles.members(a) + if (force) ",\"kf\":${Rec.keyframeId}" else "") }
    private fun aimJson(): String {
        val hr = mc.hitResult ?: return "{\"type\":null}"; val j = J(160).s("type", hr.type.name)
        when (hr) {
            is BlockHitResult -> j.sb.append(',').append(blockHit(hr))
            is EntityHitResult -> j.n("id", hr.entity.id).s("etype", RichJson.registryId(hr.entity.type)).vec("hit", hr.location.x, hr.location.y, hr.location.z)
            else -> j.vec("hit", hr.location.x, hr.location.y, hr.location.z)
        }
        mc.crosshairPickEntity?.let { j.n("pick", it.id) }; return "{$j}"
    }
    private fun blockHit(h: BlockHitResult) = J().pos("pos", h.blockPos).s("face", h.direction.name).vec("hit", h.location.x, h.location.y, h.location.z).b("inside", h.isInside).b("border", h.isWorldBorderHit).toString()
    private fun event(kind: String, body: String) { flushMotion(); Rec.emit(kind, body) }
    private fun flushMotion() { val s = Rec.session; cur.take(s)?.let { Rec.emit("cur", it) }; look.take(s)?.let { Rec.emit("look", it) } }
    private fun typed(kind: String, text: String, cancelled: Boolean?) {
        if (!on()) return; val cmd = kind == "command" || (kind == "odin" && text.startsWith("/"))
        DevgineerClient.safely("recorder typed") { event("typed", InputJson.typedBody(kind, text, Rec.typedAllowed(text, cmd), cancelled)) }
    }
    private fun screenKey(what: String, s: Screen, k: KeyEvent) {
        if (on()) DevgineerClient.safely("recorder $what") { event("attempt", "\"what\":${pq(what)},${if (redactKeys(s)) "\"redacted\":true" else keyMembers(k)},\"screen\":${pq(screenName(s))}") }
    }
    private fun screenMouse(what: String, s: Screen, e: MouseButtonEvent, consumed: Boolean, dx: Double? = null, dy: Double? = null) {
        if (on()) DevgineerClient.safely("recorder $what") {
            val j = J().s("what", what).n("button", e.button()).n("mods", e.buttonInfo().modifiers()).n("x", e.x()).n("y", e.y())
            if (dx != null && dy != null) j.n("dx", dx).n("dy", dy)
            event("attempt", j.b("consumed", consumed).s("screen", screenName(s)).toString())
        }
    }
    private fun screenClick(what: String, s: Screen, e: MouseButtonEvent, cancelled: Boolean) =
        event("attempt", J().s("what", what).n("button", e.button()).n("mods", e.buttonInfo().modifiers()).n("x", e.x()).n("y", e.y()).b("cancelled", cancelled).s("screen", screenName(s)).toString())
    private fun keyMembers(ev: KeyEvent) = J().s("key", InputConstants.getKey(ev).name).n("code", ev.key()).n("keycode", ev.keycode()).n("mods", ev.modifiers()).toString()
    private inline fun maps(match: (KeyMapping) -> Boolean) = mc.options.keyMappings.filter { runCatching { match(it) }.getOrDefault(false) }.joinToString(",", "[", "]") { pq(it.name) }
    internal fun redactKeys(screen: Screen?): Boolean {
        if (screen == null) return false
        val typing = screen is ChatScreen || screen is AbstractSignEditScreen || screen is BookEditScreen || screen is BookSignScreen || screen.focused.let { it is EditBox || it is MultiLineEditBox }
        if (!typing) return false; if (!Rec.typedChat) return true; if (screen !is ChatScreen) return false
        val draft = (screen.focused as? EditBox)?.value ?: return false
        return Rec.privateOutbound(draft, draft.startsWith("/"))
    }
    private fun screenName(s: Screen?) = s?.let { PacketJson.simpleName(it.javaClass) }
    private fun result(r: InteractionResult?) = if (r == null) "null" else runCatching { PacketJson.writeNow(r) }.getOrElse { pq(r.toString()) }
}
internal object InputJson {
    class SampleBuffer {
        private val sb = StringBuilder(); private var owner: Any? = null; var count = 0; private set
        @Synchronized fun add(owner: Any, fill: (StringBuilder) -> Unit) {
            if (this.owner !== owner) { sb.setLength(0); count = 0; this.owner = owner }
            if (count++ > 0) sb.append(','); sb.append('['); fill(sb); sb.append(']')
        }
        @Synchronized fun take(current: Any?): String? = if (count == 0) null else (if (owner === current && current != null) "\"d\":[$sb]" else null).also { sb.setLength(0); count = 0 }
    }
    fun commandRoot(cmd: String) = cmd.trim().removePrefix("/").substringBefore(' ')
    fun typedBody(kind: String, text: String, typedChat: Boolean, cancelled: Boolean?) = J().s("kind", kind).apply {
        if (typedChat) s("text", text) else { b("redacted", true).n("len", text.length); if (kind == "command" || (kind == "odin" && text.startsWith("/"))) s("root", commandRoot(text)) }
        if (cancelled != null) b("cancelled", cancelled)
    }.toString()
}
object PlayerState {
    @Volatile var enabled = true
    private val slots = SlotTracker<ItemStack>(ItemStack::matches, ItemStack::copy)
    private var forSession: Any? = null; private val cdLeft = HashMap<Int, Float>(); private var cdRestarts = 0
    fun install() { Rec.onKeyframe("player") { _ -> if (enabled && Rec.active) DevgineerClient.mc.player?.let { full(it) } } }
    fun tick() {
        if (!enabled || !Rec.active) return; val p = DevgineerClient.mc.player ?: return
        Rec.session.let { s -> if (s !== forSession) { forSession = s; slots.reset() } }
        pGuard("player", "me") { me(p) }
        pGuard("player", "effects") { val (e, k) = effects(p); if (Rec.changed("pl.effects", k)) Rec.emit("effects", "\"d\":$e") }
        pGuard("player", "inv") { inventory(p) }
        pGuard("player", "cd") { val (c, k) = cooldowns(p); if (Rec.changed("pl.cd", k)) Rec.emit("cd", "\"s\":$c") }
    }
    private fun me(p: LocalPlayer) {
        val mc = DevgineerClient.mc; val v = p.deltaMovement; val k = p.input.keyPresses; val mv = p.input.moveVector; val a = p.abilities
        val swing = (p as RecLivingEntityAccessor).`dc$recSwingState`() as RecSwingStateAccessor
        val j = J(1024).vec("pos", p.x, p.y, p.z).vec("old", p.xo, p.yo, p.zo).safe("rot") { RichJson.nums(it, p.yRot, p.xRot, p.yHeadRot, p.yBodyRot) }
            .vec("vel", v.x, v.y, v.z).b("ground", p.onGround()).b("hcol", p.horizontalCollision).b("vcol", p.verticalCollision).b("vcolBelow", p.verticalCollisionBelow)
            .n("fall", p.fallDistance).b("sprint", p.isSprinting).b("crouch", p.isCrouching).b("shift", p.isShiftKeyDown).s("pose", p.pose.name)
            .raw("in", "[${k.forward()},${k.backward()},${k.left()},${k.right()},${k.jump()},${k.shift()},${k.sprint()}]").safe("mv") { RichJson.nums(it, mv.x, mv.y) }
            .raw("use", if (!p.isUsingItem) "null" else "{${J(256).raw("item", RichJson.itemNow(p.useItem)).n("left", p.useItemRemainingTicks).s("hand", p.usedItemHand.name)}}")
            .b("swing", p.isSwinging).s("swingArm", p.currentSwing?.hand?.name).n("swingTime", swing.`dc$recTicks`()).n("atkAnim", swing.`dc$recAnimation`())
            .n("hurt", p.hurtTime).n("hp", p.health).n("abs", p.absorptionAmount).n("maxHp", p.maxHealth).n("food", p.foodData.foodLevel).n("sat", p.foodData.saturationLevel)
            .safe("xp") { RichJson.nums(it, p.experienceLevel, p.experienceProgress) }.n("air", p.airSupply).n("armor", p.armorValue).b("water", p.isInWater).b("lava", p.isInLava)
            .n("vehicle", p.vehicle?.id).obj("abil") { b("fly", a.flying).b("mayfly", a.mayfly).n("walk", a.walkingSpeed).n("flySpd", a.flyingSpeed).b("instabuild", a.instabuild).b("invulnerable", a.invulnerable).b("mayBuild", a.mayBuild) }
            .s("cam", mc.options.cameraType.name).n("atk", p.getAttackStrengthScale(0f)).n("slot", p.inventory.selectedSlot)
        val keys = StringBuilder(2048).apply { append('{'); mc.options.keyMappings.forEachIndexed { i, m -> if (i > 0) append(','); PacketJson.str(this, m.name); append(':').append(m.isDown) }; append('}') }.toString()
        if (Rec.changed("pl.keys", keys)) j.raw("keys", keys); j.sb.append(InputCapture.mineMembers()); Rec.emit("me", j.toString())
    }
    private fun effects(p: LocalPlayer): Pair<String, String> {
        val sb = StringBuilder(128).append('['); val key = StringBuilder(128); var first = true
        for (e in p.activeEffects) {
            if (!first) sb.append(','); first = false; val rest = ",${e.isAmbient},${e.isVisible},${e.showIcon()}]"; val name = pq(e.effect.registeredName)
            sb.append('[').append(name).append(',').append(e.amplifier).append(',').append(e.duration).append(rest)
            key.append('[').append(name).append(',').append(e.amplifier).append(',').append(if (e.duration < 0) -1 else Rec.tick + e.duration).append(rest)
        }
        return sb.append(']').toString() to key.toString()
    }
    private fun stacks(p: LocalPlayer) = p.inventory.let { inv -> List(inv.containerSize) { inv.getItem(it) } }
    private fun inventory(p: LocalPlayer) {
        val changed = slots.diff(stacks(p)).ifEmpty { return }; val inv = p.inventory
        Rec.emit("inv", J(256 * changed.size).n("sel", inv.selectedSlot).arr("s", changed) { sb, s -> sb.append('[').append(s).append(',').append(RichJson.itemNow(inv.getItem(s))).append(']') }.toString())
    }
    private fun cooldowns(p: LocalPlayer): Pair<String, String> {
        val cds = p.cooldowns; val inv = p.inventory; val sb = StringBuilder(64).append('['); val key = StringBuilder(64); val seen = HashSet<Int>(); var first = true
        for (slot in 0 until inv.containerSize) {
            val st = inv.getItem(slot); if (st.isEmpty || !cds.isOnCooldown(st)) continue; if (!first) sb.append(','); first = false
            val group = pq(cds.getCooldownGroup(st).toString()); val left = cds.getCooldownPercent(st, 0f)
            sb.append('[').append(slot).append(',').append(group).append(','); PacketJson.num(sb, left); sb.append(']'); key.append('[').append(slot).append(',').append(group).append(']'); seen += slot
            cdLeft.put(slot, left)?.let { was -> if (left > was) cdRestarts++ }
        }
        cdLeft.keys.retainAll(seen); return sb.append(']').toString() to "${key}#${cdRestarts}"
    }
    private fun full(p: LocalPlayer) {
        val kf = Rec.keyframeId
        pGuard("player", "inv.full") { val all = stacks(p); slots.seed(all); Rec.emit("inv", J(256 * all.size).n("kf", kf).b("full", true).n("sel", p.inventory.selectedSlot).arr("s", all.withIndex()) { sb, (i, st) -> sb.append('[').append(i).append(',').append(RichJson.itemNow(st)).append(']') }.toString()) }
        pGuard("player", "effects.full") { val (e, k) = effects(p); Rec.changed("pl.effects", k); Rec.emit("effects", "\"kf\":$kf,\"d\":$e") }
        pGuard("player", "cd.full") { val (c, k) = cooldowns(p); Rec.changed("pl.cd", k); Rec.emit("cd", "\"kf\":$kf,\"s\":$c") }
        Rec.changed("pl.keys", "")
    }
}
class SlotTracker<T : Any>(private val same: (T, T) -> Boolean, private val copy: (T) -> T) {
    private var copies = ArrayList<T?>()
    fun reset() { copies = ArrayList() }
    fun seed(now: List<T>) { copies = now.mapTo(ArrayList(now.size)) { copy(it) } }
    fun diff(now: List<T>): List<Int> {
        if (now.size != copies.size) copies = ArrayList<T?>(now.size).apply { repeat(now.size) { add(null) } }
        return ArrayList<Int>(0).apply { for (i in now.indices) { val st = now[i]; val c = copies[i]; if (c == null || !same(c, st)) { copies[i] = copy(st); add(i) } } }
    }
}
object FrameCapture {
    @Volatile var perFrame = true
    private val rows = StringBuilder(4096); private var frames = 0; private var tickStartNs = 0L
    fun install() {
        LevelExtractionEvents.END_EXTRACTION.register { ctx -> if (Rec.active) pGuard("frame", "frame") { frame(ctx.camera(), ctx.deltaTracker()) } }
        ClientTickEvents.START_CLIENT_TICK.register { _ -> tickStartNs = System.nanoTime() }
        ClientTickEvents.END_CLIENT_TICK.register { mc -> if (Rec.active) pGuard("frame", "tick") { endTick(mc) } else { rows.setLength(0); frames = 0 } }
    }
    private fun frame(cam: Camera, dt: DeltaTracker) {
        val mc = DevgineerClient.mc; val e = cam.entity() ?: return; if (e !== mc.player) return
        frames++; if (!perFrame) return; val pos = cam.position()
        frameRow(rows, Rec.nowNs(), dt.getGameTimeDeltaPartialTick(true), cam.yRot(), cam.xRot(), pos.x, pos.y, pos.z, cam.fov, cam.isDetached, cam.fluidInCamera.name, e.id, mc.frameTimeNs)
    }
    fun frameRow(sb: StringBuilder, ns: Long, pt: Float, yRot: Float, xRot: Float, x: Double, y: Double, z: Double, fov: Float, detached: Boolean, fluid: String, entityId: Int, frameTimeNs: Long) {
        if (sb.isNotEmpty()) sb.append(','); sb.append('[')
        RichJson.nums(sb, ns, pt, yRot, xRot, x, y, z, fov)
        sb.append(',').append(if (detached) 1 else 0).append(',').append(pq(fluid)).append(',').append(entityId).append(','); PacketJson.num(sb, frameTimeNs); sb.append(']')
    }
    private fun endTick(mc: Minecraft) {
        val dur = if (tickStartNs != 0L) System.nanoTime() - tickStartNs else -1L
        if (rows.isNotEmpty()) { Rec.emit("frames", "\"d\":[$rows]"); rows.setLength(0) }
        val j = J(320); mc.level?.let { l -> l.tickRateManager().let { trm -> j.n("gt", l.gameTime).n("clock", l.defaultClockTime).n("rate", trm.tickrate()).b("frozen", trm.isFrozen) } }
        val rt = Runtime.getRuntime(); val total = rt.totalMemory(); var count = 0L; var ms = 0L
        for (gc in ManagementFactory.getGarbageCollectorMXBeans()) { count += gc.collectionCount.coerceAtLeast(0); ms += gc.collectionTime.coerceAtLeast(0) }
        j.n("dur", dur).n("frames", frames).n("fps", mc.fps).n("rt", mc.deltaTracker.realtimeDeltaTicks).b("focus", mc.window.isFocused).b("active", mc.isWindowActive)
            .n("gpu", mc.gpuUtilization).safe("mem") { RichJson.nums(it, total - rt.freeMemory(), total, rt.maxMemory()) }.raw("gc", "[$count,$ms]")
        frames = 0; Rec.emit("tick", j.toString())
    }
}
object EnvOptions {
    private var forSession: Any? = null; private var last: Map<String, String> = emptyMap(); private var ticks = 0
    private val getters by lazy { Options::class.java.methods.filter { it.parameterCount == 0 && OptionInstance::class.java.isAssignableFrom(it.returnType) }.sortedBy { it.name } }
    fun install() {
        Rec.onKeyframe("options") { _ -> if (Rec.active) pGuard("env", "opts") { full(DevgineerClient.mc, Rec.keyframeId) } }
        ClientTickEvents.END_CLIENT_TICK.register { mc -> if (Rec.active) pGuard("env", "poll") { poll(mc) } }
    }
    private fun poll(mc: Minecraft) {
        val s = Rec.session; if (s !== forSession) { forSession = s; ticks = 0; full(mc, null); return }
        if (++ticks % 20 != 0) return
        val now = snapshot(mc); for ((k, v) in diff(last, now)) Rec.emit("opt", "\"name\":${pq(k)},\"v\":$v"); last = now
        net(mc)?.let { if (Rec.changed("env.net", it)) Rec.emit("net", it) }
    }
    private fun full(mc: Minecraft, kf: Long?) {
        val snap = snapshot(mc); last = snap; val j = J(8192); if (kf != null) j.n("kf", kf)
        j.obj("o") { for ((k, v) in snap) if (!k.startsWith("key:") && k != "win" && k != "packs") raw(k, v) }
            .obj("keys") { for ((k, v) in snap) if (k.startsWith("key:")) raw(k.removePrefix("key:"), v) }
            .raw("win", snap["win"] ?: "null").raw("packs", snap["packs"] ?: "null")
            .arr("mods", FabricLoader.getInstance().allMods.sortedBy { it.metadata.id }) { sb, m -> sb.append('[').append(pq(m.metadata.id)).append(',').append(pq(m.metadata.version.friendlyString)).append(']') }
        Rec.emit("opts", j.toString())
    }
    fun snapshot(mc: Minecraft): LinkedHashMap<String, String> {
        val o = mc.options; val m = LinkedHashMap<String, String>()
        for (g in getters) m[g.name] = runCatching { value((g.invoke(o) as OptionInstance<*>).get()) }.getOrElse { "{\"@error\":${pq(it.toString())}}" }
        m["effectiveRenderDistance"] = runCatching { o.effectiveRenderDistance.toString() }.getOrDefault("null")
        m["cameraType"] = value(o.cameraType); m["hideGui"] = mc.gui.hud.isHidden.toString(); m["smoothCamera"] = o.smoothCamera.toString()
        m["pauseOnLostFocus"] = o.pauseOnLostFocus.toString(); m["advancedItemTooltips"] = o.advancedItemTooltips.toString(); m["languageCode"] = value(o.languageCode)
        for (src in SoundSource.entries) m["volume.${src.getName()}"] = value(runCatching { o.getSoundSourceVolume(src) }.getOrNull())
        for (k in o.keyMappings) m["key:${k.name}"] = value(k.saveString())
        val w = mc.window
        m["win"] = "[${w.width},${w.height},${w.guiScaledWidth},${w.guiScaledHeight},${w.guiScale},${o.fullscreen().get()},${w.activeVideoMode?.refreshRate ?: 0}]"
        m["packs"] = mc.resourcePackRepository.selectedIds.joinToString(",", "[", "]") { pq(it) }
        return m
    }
    private fun net(mc: Minecraft): String? {
        val conn = mc.connection ?: return null
        return J(512).arr("lat", conn.onlinePlayers.sortedBy { it.profile.name() }) { sb, pi -> sb.append('[').append(pq(pi.profile.name())).append(',').append(pi.latency).append(']') }
            .n("self", mc.player?.let { conn.getPlayerInfo(it.uuid) }?.latency).toString()
    }
    fun value(v: Any?) = when (v) { null -> "null"; is Boolean -> v.toString(); is Number -> StringBuilder().also { PacketJson.num(it, v) }.toString(); is Enum<*> -> pq(v.name); else -> pq(v.toString()) }
    fun diff(before: Map<String, String>, now: Map<String, String>) = buildList { for ((k, v) in now) if (before[k] != v) add(k to v); for (k in before.keys) if (k !in now) add(k to "null") }
}
