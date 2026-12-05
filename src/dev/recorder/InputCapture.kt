package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import com.devgineerclient.mixin.GameModeDestroyAccessor
import com.mojang.blaze3d.platform.InputConstants
import com.adm.events.BlockInteractEvent
import com.adm.events.EntityInteractEvent
import com.adm.events.GuiEvent
import com.adm.events.InputEvent
import com.adm.events.MessageSentEvent
import com.adm.events.ScreenEvent
import com.adm.events.TickEvent
import com.adm.events.UseItemOnPostEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents
import net.fabricmc.fabric.api.event.client.player.ClientHotbarScrollEvents
import net.fabricmc.fabric.api.event.client.player.ClientPlayerBlockBreakEvents
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineEditBox
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.gui.screens.inventory.BookEditScreen
import net.minecraft.client.gui.screens.inventory.BookSignScreen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.input.MouseButtonInfo
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3

// Dungeon Recorder raw input (pre-packet): keys, mouse btn/scroll/move, look turns (ns in tick: GLFW polled per frame, >1 frame/tick),
// actions started (attack/use/pick) + done or cancelled, Odin bus clicks/keys + cancelled, crosshair target, interaction results,
// chat/cmds that never became pkts, block-break progress. all game thread (GLFW re-posted via mc.execute), observe-only.
// discrete events written immediately -> seq sits between surrounding pkts; cursor/look samples batched per tick, flushed before any
// discrete event -> order true. privacy: chat/sign/book screen or focused text field -> keys {"redacted":true} unless Typed Chat; chars only w/ Typed Chat
object InputCapture {

    private val mc get() = DevgineerClient.mc

    private fun on(): Boolean = Rec.active && DungeonRecorder.inputOn

    private val cur = InputJson.SampleBuffer()
    private val look = InputJson.SampleBuffer()

    private var installed = false

    // called once from DungeonRecorder
    fun install() {
        if (installed) return
        installed = true
        EventBus.subscribe(this)

        ClientHotbarScrollEvents.AFTER.register { _, from, to, dx, dy ->
            if (on()) DevgineerClient.safely("recorder hotbar") {
                event("attempt", "\"what\":\"hotbar_scroll\",\"from\":$from,\"to\":$to,\"dx\":${n(dx)},\"dy\":${n(dy)},\"cancelled\":false")
            }
        }
        ClientSendMessageEvents.CHAT.register { m -> typed("chat", m, null) }
        ClientSendMessageEvents.COMMAND.register { m -> typed("command", m, null) }
        ClientSendMessageEvents.CHAT_CANCELED.register { m -> typed("chat", m, true) }
        ClientSendMessageEvents.COMMAND_CANCELED.register { m -> typed("command", m, true) }
        ClientPlayerBlockBreakEvents.AFTER.register { _, _, pos, state ->
            if (on()) DevgineerClient.safely("recorder broke") {
                event("broke", "\"pos\":${bp(pos)},\"state\":${q(BlockStateParser.serialize(state))}")
            }
        }

        // in-screen: Fabric per-screen events; new event objects per init -> re-register each init.
        // mouse listeners' bool feeds next listener: always return passed-in flag
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            ScreenKeyboardEvents.afterKeyPress(screen).register { s, k -> screenKey("screen.afterKeyPress", s, k) }
            ScreenKeyboardEvents.afterKeyRelease(screen).register { s, k -> screenKey("screen.afterKeyRelease", s, k) }
            ScreenMouseEvents.afterMouseClick(screen).register { s, e, consumed -> screenMouse("screen.afterMouseClick", s, e, consumed, null); consumed }
            ScreenMouseEvents.afterMouseRelease(screen).register { s, e, consumed -> screenMouse("screen.afterMouseRelease", s, e, consumed, null); consumed }
            ScreenMouseEvents.afterMouseDrag(screen).register { s, e, dx, dy, consumed ->
                screenMouse("screen.afterMouseDrag", s, e, consumed, ",\"dx\":${n(dx)},\"dy\":${n(dy)}"); consumed
            }
            ScreenMouseEvents.afterMouseScroll(screen).register { s, x, y, dx, dy, consumed ->
                if (on()) DevgineerClient.safely("recorder screen scroll") {
                    event("attempt", "\"what\":\"screen.afterMouseScroll\",\"x\":${n(x)},\"y\":${n(y)},\"dx\":${n(dx)},\"dy\":${n(dy)},\"consumed\":$consumed,\"screen\":${screenName(s)}")
                }
                consumed
            }
        }

        // aim at keyframes so reader starting there knows crosshair target
        Rec.onKeyframe("input") { aim(force = true) }
    }

    init {
        // Odin bus, priority MIN_VALUE + cancelled delivered -> cancelled flag = final word of all modules
        on<InputEvent>(priority = Int.MIN_VALUE) {
            if (!on()) return@on
            DevgineerClient.safely("recorder bind") {
                val body = if (redactKeys(mc.gui.screen())) "\"redacted\":true" else "\"key\":${q(key.name)}"
                event("bind", "$body,\"cancelled\":$isCancelled")
            }
        }
        on<GuiEvent.SlotClick>(priority = Int.MIN_VALUE) {
            if (!on()) return@on
            DevgineerClient.safely("recorder slot click") {
                event("attempt", "\"what\":\"slot_click\",\"slot\":$slotIndex,\"button\":$button,\"cancelled\":$isCancelled,\"screen\":${screenName(screen)}")
            }
        }
        on<BlockInteractEvent>(priority = Int.MIN_VALUE) {
            if (!on()) return@on
            DevgineerClient.safely("recorder block interact") {
                event("attempt", "\"what\":\"block_interact\",\"pos\":${bp(pos)},\"cancelled\":$isCancelled")
            }
        }
        on<EntityInteractEvent>(priority = Int.MIN_VALUE) {
            if (!on()) return@on
            DevgineerClient.safely("recorder entity interact") {
                event("attempt", "\"what\":\"entity_interact\",\"eid\":${entity.id},\"etype\":${q(RichJson.registryId(entity.type))},\"pos\":${vec(pos)},\"cancelled\":$isCancelled")
            }
        }
        on<ScreenEvent.MouseClick>(priority = Int.MIN_VALUE) {
            if (!on()) return@on
            DevgineerClient.safely("recorder screen click") { screenClick("screen_click", screen, click, isCancelled) }
        }
        on<ScreenEvent.MouseRelease>(priority = Int.MIN_VALUE) {
            if (!on()) return@on
            DevgineerClient.safely("recorder screen release") { screenClick("screen_release", screen, click, isCancelled) }
        }
        on<ScreenEvent.KeyPress>(priority = Int.MIN_VALUE) {
            if (!on()) return@on
            DevgineerClient.safely("recorder screen key") {
                val body = if (redactKeys(screen)) "\"redacted\":true" else keyMembers(input)
                event("attempt", "\"what\":\"screen_key\",$body,\"cancelled\":$isCancelled,\"screen\":${screenName(screen)}")
            }
        }
        on<UseItemOnPostEvent>(priority = Int.MIN_VALUE) {
            if (!on()) return@on
            DevgineerClient.safely("recorder use on") {
                event("useon", "\"hand\":${q(hand.name)},${blockHit(hitResult)},\"result\":${result(interactionResult)}")
            }
        }
        on<MessageSentEvent>(priority = Int.MIN_VALUE) { typed("odin", message, isCancelled) }
        on<TickEvent.End> { if (Rec.active) DevgineerClient.safely("recorder input tick") { onTick() } }
    }

    // <- KeyboardHandler.keyPress HEAD (InputTapMixin). action 0 release, 1 press, 2 repeat
    @JvmStatic fun key(action: Int, ev: KeyEvent) {
        if (!on()) return
        val screen = mc.gui.screen()
        val body = if (redactKeys(screen)) "\"redacted\":true,\"screen\":${screenName(screen)}"
            else "${keyMembers(ev)},\"act\":$action,\"screen\":${screenName(screen)},\"maps\":${maps { it.matches(ev) }}"
        event("key", body)
    }

    // <- KeyboardHandler.charTyped HEAD; Typed Chat only
    @JvmStatic fun charTyped(ev: CharacterEvent) {
        if (!on() || !Rec.typedChat) return
        // private msg draft (Hide Private Chats) still redacted
        if (redactKeys(mc.gui.screen())) { event("char", "\"redacted\":true,\"screen\":${screenName(mc.gui.screen())}"); return }
        event("char", "\"cp\":${ev.codepoint()},\"s\":${q(ev.codepointAsString())},\"screen\":${screenName(mc.gui.screen())}")
    }

    // <- MouseHandler.onButton HEAD. action 0 release, 1 press; gx/gy window px
    @JvmStatic fun button(info: MouseButtonInfo, action: Int, gx: Double, gy: Double) {
        if (!on()) return
        val ev = MouseButtonEvent(gx, gy, info)
        event("btn", "\"b\":${info.button()},\"act\":$action,\"mods\":${info.modifiers()},\"gx\":${n(gx)},\"gy\":${n(gy)}," +
            "\"screen\":${screenName(mc.gui.screen())},\"maps\":${maps { it.matchesMouse(ev) }}")
    }

    // <- MouseHandler.onScroll HEAD, before cancellers (wand scroll)
    @JvmStatic fun scroll(dx: Double, dy: Double) {
        if (!on()) return
        event("scroll", "\"dx\":${n(dx)},\"dy\":${n(dy)},\"screen\":${screenName(mc.gui.screen())}")
    }

    // <- MouseHandler.onMove HEAD: [ns,x,y,grabbed] sample, written w/ tick batch
    @JvmStatic fun move(x: Double, y: Double, grabbed: Boolean) {
        if (!on() || !DungeonRecorder.cursorMovesOn) return
        val s = Rec.session ?: return
        cur.add(s) { it.append(Rec.nowNs()).append(','); PacketJson.num(it, x); it.append(','); PacketJson.num(it, y); it.append(',').append(grabbed) }
    }

    // <- Entity.turn HEAD, local player: delta post sensitivity/smoothing/invert (game turns by delta*0.15 deg)
    @JvmStatic fun turn(dYaw: Double, dPitch: Double) {
        if (!on()) return
        val s = Rec.session ?: return
        look.add(s) { it.append(Rec.nowNs()).append(','); PacketJson.num(it, dYaw); it.append(','); PacketJson.num(it, dPitch) }
    }

    private class Pending(val seq: Long, val env: String, val ms: Long, val body: String)
    private val pending = HashMap<String, Pending>()

    // <- Minecraft startAttack/startUseItem/continueAttack/pickBlockOrEntity HEAD; RETURN writes done=true.
    // no RETURN (another mod's HEAD cancelled) -> done=false at next start of same action or tick end. seq taken now -> sorts before action's pkts
    @JvmStatic fun actHead(what: String, arg: String?) {
        if (!on()) return
        pending.remove(what)?.let { finish(it, false, null) }
        val seq = Rec.nextSeq()
        val body = "\"what\":${q(what)}" + (arg?.let { ",\"arg\":$it" } ?: "") + ",\"aim\":${aimJson()}"
        pending[what] = Pending(seq, Rec.envelope("act", seq), System.currentTimeMillis(), body)
    }

    // ret = JSON return value (startAttack bool)
    @JvmStatic fun actReturn(what: String, ret: String?) {
        val p = pending.remove(what) ?: return
        finish(p, true, ret)
    }

    // continueAttack runs every tick: recorded while attack held + once on release tick
    private var attackHeld = false

    @JvmStatic fun continueAttackHead(down: Boolean) {
        if (!on()) return
        val wanted = down || attackHeld
        attackHeld = down
        if (wanted) actHead("continueAttack", down.toString())
    }

    private fun finish(p: Pending, done: Boolean, ret: String?) {
        flushMotion()
        val line = "${p.env},${p.body},\"done\":$done" + (ret?.let { ",\"r\":$it" } ?: "") + "}"
        Rec.emitLine(p.seq, line.length, "act", p.ms) { line }
    }

    // <- MultiPlayerGameMode.useItem RETURN
    @JvmStatic fun used(hand: InteractionHand, r: InteractionResult?) {
        if (!on()) return
        event("use", "\"hand\":${q(hand.name)},\"result\":${result(r)}")
    }

    // <- MultiPlayerGameMode.interact RETURN
    @JvmStatic fun interacted(target: Entity, hit: EntityHitResult, hand: InteractionHand, r: InteractionResult?) {
        if (!on()) return
        event("interact", "\"id\":${target.id},\"etype\":${q(RichJson.registryId(target.type))},\"hand\":${q(hand.name)}," +
            "\"hit\":${vec(hit.location)},\"result\":${result(r)}")
    }

    // <- MultiPlayerGameMode.attack HEAD
    @JvmStatic fun attacked(target: Entity) {
        if (!on()) return
        event("attack", "\"id\":${target.id},\"etype\":${q(RichJson.registryId(target.type))}")
    }

    // <- ClientLevel.destroyBlockProgress HEAD: anyone's stage (-1 or >=10 clears)
    @JvmStatic fun breakProgress(breaker: Int, pos: BlockPos, stage: Int) {
        if (!on()) return
        event("break", "\"by\":$breaker,\"self\":${breaker == mc.player?.id},\"pos\":${bp(pos)},\"stage\":$stage")
    }

    // `,"mine":{pos,stage,progress}` while breaking else ""; for `me` line; game thread
    fun mineMembers(): String {
        if (!DungeonRecorder.inputOn) return ""
        val gm = mc.gameMode ?: return ""
        if (!gm.isDestroying) return ""
        val acc = gm as GameModeDestroyAccessor
        return ",\"mine\":{\"pos\":${bp(acc.`dc$destroyBlockPos`())},\"stage\":${gm.destroyStage},\"progress\":${n(acc.`dc$destroyProgress`())}}"
    }

    private fun onTick() {
        if (pending.isNotEmpty()) {
            val left = pending.values.toList(); pending.clear()
            left.forEach { finish(it, false, null) }
        }
        flushMotion()
        if (on()) aim(force = false)
    }

    private fun aim(force: Boolean) {
        if (!on()) return
        val a = aimJson()
        if (Rec.changed("aim", a) || force) event("aim", RecorderFiles.members(a) + if (force) ",\"kf\":${Rec.keyframeId}" else "")
    }

    private fun aimJson(): String {
        val hr = mc.hitResult ?: return "{\"type\":null}"
        val sb = StringBuilder(160)
        sb.append("{\"type\":").append(q(hr.type.name))
        when (hr) {
            is BlockHitResult -> sb.append(',').append(blockHit(hr))
            is EntityHitResult -> sb.append(",\"id\":").append(hr.entity.id).append(",\"etype\":").append(q(RichJson.registryId(hr.entity.type)))
                .append(",\"hit\":").append(vec(hr.location))
            else -> sb.append(",\"hit\":").append(vec(hr.location))
        }
        mc.crosshairPickEntity?.let { sb.append(",\"pick\":").append(it.id) }
        return sb.append('}').toString()
    }

    private fun blockHit(h: BlockHitResult) =
        "\"pos\":${bp(h.blockPos)},\"face\":${q(h.direction.name)},\"hit\":${vec(h.location)},\"inside\":${h.isInside},\"border\":${h.isWorldBorderHit}"

    private fun event(kind: String, body: String) {
        flushMotion()
        Rec.emit(kind, body)
    }

    private fun flushMotion() {
        val s = Rec.session
        cur.take(s)?.let { Rec.emit("cur", it) }
        look.take(s)?.let { Rec.emit("look", it) }
    }

    private fun typed(kind: String, text: String, cancelled: Boolean?) {
        if (!on()) return
        val command = kind == "command" || (kind == "odin" && text.startsWith("/"))
        DevgineerClient.safely("recorder typed") { event("typed", InputJson.typedBody(kind, text, Rec.typedAllowed(text, command), cancelled)) }
    }

    private fun screenKey(what: String, s: Screen, k: KeyEvent) {
        if (!on()) return
        DevgineerClient.safely("recorder $what") {
            val body = if (redactKeys(s)) "\"redacted\":true" else keyMembers(k)
            event("attempt", "\"what\":${q(what)},$body,\"screen\":${screenName(s)}")
        }
    }

    private fun screenMouse(what: String, s: Screen, e: MouseButtonEvent, consumed: Boolean, extra: String?) {
        if (!on()) return
        DevgineerClient.safely("recorder $what") {
            event("attempt", "\"what\":${q(what)},\"button\":${e.button()},\"mods\":${e.buttonInfo().modifiers()},\"x\":${n(e.x())},\"y\":${n(e.y())}" +
                (extra ?: "") + ",\"consumed\":$consumed,\"screen\":${screenName(s)}")
        }
    }

    private fun screenClick(what: String, s: Screen, e: MouseButtonEvent, cancelled: Boolean) {
        event("attempt", "\"what\":${q(what)},\"button\":${e.button()},\"mods\":${e.buttonInfo().modifiers()},\"x\":${n(e.x())},\"y\":${n(e.y())}," +
            "\"cancelled\":$cancelled,\"screen\":${screenName(s)}")
    }

    // 26.3 (SDL): code = scancode; keycode = layout key typed
    private fun keyMembers(ev: KeyEvent) =
        "\"key\":${q(InputConstants.getKey(ev).name)},\"code\":${ev.key()},\"keycode\":${ev.keycode()},\"mods\":${ev.modifiers()}"

    private inline fun maps(match: (net.minecraft.client.KeyMapping) -> Boolean): String =
        mc.options.keyMappings.filter { runCatching { match(it) }.getOrDefault(false) }.joinToString(",", "[", "]") { q(it.name) }

    // keys spell typed text (chat/sign/book/focused field) -> redact: always w/o Typed Chat; private msg even with. also used by ThumbCapture
    internal fun redactKeys(screen: Screen?): Boolean {
        if (screen == null) return false
        val typing = screen is ChatScreen || screen is AbstractSignEditScreen || screen is BookEditScreen || screen is BookSignScreen ||
            screen.focused.let { it is EditBox || it is MultiLineEditBox }
        if (!typing) return false
        if (!Rec.typedChat) return true
        // Typed Chat on: still hidden for private msg draft (/msg, /gc, guild channel...)
        if (screen !is ChatScreen) return false
        val draft = (screen.focused as? EditBox)?.value ?: return false
        return Rec.privateOutbound(draft, draft.startsWith("/"))
    }

    private fun screenName(s: Screen?): String = if (s == null) "null" else q(PacketJson.simpleName(s.javaClass))

    private fun result(r: InteractionResult?): String = if (r == null) "null" else
        runCatching { PacketJson.writeNow(r) }.getOrElse { q(r.toString()) }

    private fun bp(p: BlockPos) = "[${p.x},${p.y},${p.z}]"
    private fun vec(v: Vec3) = "[${n(v.x)},${n(v.y)},${n(v.z)}]"
    private fun n(d: Double) = StringBuilder(24).also { PacketJson.num(it, d) }.toString()
    private fun n(f: Float) = StringBuilder(16).also { PacketJson.num(it, f) }.toString()
    private fun q(s: String?) = RecorderFiles.q(s)
}

// pure parts, no game classes -> testable
internal object InputJson {

    // samples for one batched line `"d":[[..],..]`; added game thread, taken tick end. owned by session; leftover dropped at
    // session end, not carried into next (different clock)
    class SampleBuffer {
        private val sb = StringBuilder()
        private var owner: Any? = null
        var count = 0
            private set

        @Synchronized fun add(owner: Any, fill: (StringBuilder) -> Unit) {
            if (this.owner !== owner) { sb.setLength(0); count = 0; this.owner = owner }
            if (count > 0) sb.append(',')
            sb.append('[')
            fill(sb)
            sb.append(']')
            count++
        }

        @Synchronized fun take(current: Any?): String? {
            if (count == 0) return null
            val out = if (owner === current && current != null) "\"d\":[$sb]" else null
            sb.setLength(0); count = 0
            return out
        }
    }

    fun commandRoot(cmd: String): String = cmd.trim().removePrefix("/").substringBefore(' ')

    // body of `typed` line: Typed Chat on -> text; off -> sent flag, length, cmd name only. kind = chat|command|odin (Odin MessageSentEvent; cmd if starts w/ /)
    fun typedBody(kind: String, text: String, typedChat: Boolean, cancelled: Boolean?): String {
        val sb = StringBuilder("\"kind\":").append(RecorderFiles.q(kind))
        if (typedChat) sb.append(",\"text\":").append(RecorderFiles.q(text))
        else {
            sb.append(",\"redacted\":true,\"len\":").append(text.length)
            if (kind == "command" || (kind == "odin" && text.startsWith("/"))) sb.append(",\"root\":").append(RecorderFiles.q(commandRoot(text)))
        }
        if (cancelled != null) sb.append(",\"cancelled\":").append(cancelled)
        return sb.toString()
    }
}
