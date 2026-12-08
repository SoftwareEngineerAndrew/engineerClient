package com.devgineerclient.betterrecorder

import com.adm.clickgui.settings.impl.*; import com.adm.events.core.onReceive; import com.adm.features.*; import com.adm.utils.itemId
import com.devgineerclient.DevgineerClient; import com.devgineerclient.mixin.*; import com.devgineerclient.recorder.*; import com.engineerclient.adr.*
import com.mojang.blaze3d.platform.InputConstants; import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback; import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import net.fabricmc.fabric.api.client.event.lifecycle.v1.*; import net.minecraft.SharedConstants; import net.minecraft.client.KeyMapping; import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries; import net.minecraft.network.protocol.game.ClientboundSystemChatPacket; import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.projectile.arrow.AbstractArrow; import net.minecraft.world.item.ItemStack; import java.nio.file.*; import java.time.LocalDateTime; import java.time.format.DateTimeFormatter

object BetterRecorder : Module(name = "Better Recorder", key = null, category = Category.custom("Devgineer Client", 860, 10), description = "Records every Hypixel dungeon run in full (every packet raw, your inputs and look per tick, your profile at the start) into a folder next to the ADR run, for ADS's replay. Records on its own while ADR does; /brec start [note] and /brec stop record anywhere else (any server, singleplayer). Local only.") {
    private val openFolder by ActionSetting("Open Folder", desc = "Opens the folder the recordings are saved in.") { DevgineerClient.safely("better recorder folder") { Files.createDirectories(dir); com.mojang.blaze3d.Blaze3D.openPath(dir) } }
    private var switchedOn by BooleanSetting("Switched On", false, desc = "").hide()
    fun enableByDefault() { if (!switchedOn) { switchedOn = true; if (!enabled) toggle(); ModuleManager.saveConfigurations() } }

    private val dir: Path get() = DevgineerClient.mc.gameDirectory.toPath().resolve("devgineerclient-recordings").resolve("better")
    private class Session(val run: RunRecorder?, val rec: RecorderSession, val name: String) { val last = HashMap<String, String>(); var lastTickNs = 0L; var ticks = 0L }
    private var session: Session? = null; private var stoppedRun: RunRecorder? = null; private var clientTick = 0; private val clicks = IntArray(3); private var keyBits = 0; private var cachedKeys: Array<KeyMapping>? = null
    @Volatile private var profileId: String? = null; @Volatile private var profileName: String? = null

    init {
        ClientTickEvents.START_CLIENT_TICK.register { DevgineerClient.safely("better recorder input") { tickStart() } }
        ClientTickEvents.END_CLIENT_TICK.register { DevgineerClient.safely("better recorder tick") { tickEnd() } }
        ClientLifecycleEvents.CLIENT_STOPPING.register { DevgineerClient.safely("better recorder exit") { stop(wait = true) } }
        onReceive<ClientboundSystemChatPacket> { if (overlay) return@onReceive; val t = content.string; if (t.contains("Profile ID:")) PROFILE_ID.find(t)?.let { profileId = it.groupValues[1] } else if (t.contains("You are playing on profile:")) PROFILE_NAME.find(t)?.let { profileName = it.groupValues[1] } }
        ClientCommandRegistrationCallback.EVENT.register { d, _ -> d.register(literal("brec").executes { DevgineerClient.msg(status()); 1 }.then(literal("start").executes { startManual(null); 1 }.then(argument("note", StringArgumentType.greedyString()).executes { startManual(StringArgumentType.getString(it, "note")); 1 })).then(literal("stop").executes { stopManual(); 1 }).then(literal("mark").executes { mark(null); 1 }.then(argument("note", StringArgumentType.greedyString()).executes { mark(StringArgumentType.getString(it, "note")); 1 }))) }
        Thread({ runCatching { RecorderFiles.recover(dir) } }, "better-recorder-recover").apply { isDaemon = true; start() }
    }

    override fun onEnable() { BrecWire.on = true; super.onEnable() }; override fun onDisable() { stop(wait = false); BrecWire.on = false; BrecWire.buffering = false; BrecWire.reset(); super.onDisable() }

    private fun tickStart() {
        clientTick++; BrecWire.tick = clientTick; if (session == null) return; val o = DevgineerClient.mc.options
        clicks[0] = (o.keyUse as BrecKeyClicksAccessor).`brec$clicks`(); clicks[1] = (o.keyAttack as BrecKeyClicksAccessor).`brec$clicks`(); clicks[2] = (o.keyDrop as BrecKeyClicksAccessor).`brec$clicks`()
        var b = 0; val keys = cachedKeys ?: arrayOf(o.keyUp, o.keyDown, o.keyLeft, o.keyRight, o.keyJump, o.keyShift, o.keySprint, o.keyUse, o.keyAttack, o.keyDrop).also { cachedKeys = it }
        for (i in keys.indices) if (keys[i].isDown) b = b or (1 shl i); if (InputConstants.isKeyDown(InputConstants.KEY_LCONTROL) || InputConstants.isKeyDown(InputConstants.KEY_RCONTROL)) b = b or (1 shl 10); keyBits = b
    }

    private fun tickEnd() {
        BrecWire.on = enabled; BrecWire.buffering = enabled; if (!BrecWire.buffering) BrecWire.dropWorld(); val manual = session?.let { it.run == null } == true; if (manual && !enabled) stop(wait = false)
        if (!manual) { val run = if (enabled && ADR.onHypixel()) ADR.recording else null; if (session?.run !== run) { stop(wait = false); if (run != null && run !== stoppedRun) start(run, null) } }
        val s = session ?: return; if (!s.rec.running) { if (s.run != null) stoppedRun = s.run; stop(wait = false); return }
        val now = System.nanoTime(); val sb = StringBuilder(160).append(",\"dt\":").append((now - s.lastTickNs) / 1000); s.lastTickNs = now
        val times = BrecWire.drainTimes(); if (times.isNotEmpty()) { sb.append(",\"fr\":["); for (i in times.indices step 2) sb.append(if (i > 0) "," else "").append(times[i]).append(',').append((times[i + 1] - s.rec.startNs) / 1000); sb.append(']') }
        val inp = input(s); if (inp.isNotEmpty()) sb.append(",\"in\":{").append(inp).append('}')
        DevgineerClient.mc.player?.let { p -> if (p.isUsingItem) sb.append(",\"use\":[").append(held(p.useItem)).append(',').append(p.ticksUsingItem).append(',').append(p.useItemRemainingTicks).append(',').append(if (p.usedItemHand == InteractionHand.MAIN_HAND) 0 else 1).append(']'); arrows(sb, p) }
        line(s, "tk", sb); s.ticks++
    }

    private fun input(s: Session): String {
        val mc = DevgineerClient.mc; val out = StringBuilder(); fun put(k: String, v: String) { if (s.last.put(k, v) != v) out.append(if (out.isEmpty()) "" else ",").append('"').append(k).append("\":").append(v) }
        put("k", keyBits.toString()); if (clicks[0] or clicks[1] or clicks[2] != 0) out.append(if (out.isEmpty()) "" else ",").append("\"c\":[").append(clicks[0]).append(',').append(clicks[1]).append(',').append(clicks[2]).append(']')
        mc.player?.let { p -> put("sl", p.inventory.selectedSlot.toString()); put("h", held(p.mainHandItem)); put("r", "[${p.yRot},${p.xRot}]"); put("p", "[${p.x},${p.y},${p.z}]"); val v = p.deltaMovement; put("v", "[${v.x},${v.y},${v.z}]"); put("g", if (p.onGround()) "1" else "0"); put("st", (if (p.isSprinting) 1 else 0).or(if (p.isShiftKeyDown) 2 else 0).or(if (p.isUsingItem) 4 else 0).toString()); put("ping", (mc.connection?.getPlayerInfo(p.uuid)?.latency ?: -1).toString()) }
        val scr = mc.gui.screen(); put("scr", if (scr == null) "null" else "[${RecorderFiles.q(scr.javaClass.simpleName)},${RecorderFiles.q(scr.title.string)}]"); put("fps", mc.fps.toString()); return out.toString()
    }

    private fun held(stack: ItemStack) = if (stack.isEmpty) "null" else "[${RecorderFiles.q(BuiltInRegistries.ITEM.getKey(stack.item).toString())},${RecorderFiles.q(stack.itemId.takeIf { it.isNotEmpty() })}]"
    private fun arrows(sb: StringBuilder, p: LocalPlayer) {
        val level = DevgineerClient.mc.level ?: return; var n = 0
        for (e in level.entitiesForRendering()) { if (e !is AbstractArrow || e.distanceToSqr(p) > 1024.0) continue; sb.append(if (n++ == 0) ",\"ar\":[" else ","); val v = e.deltaMovement; val a = e as BrecArrowAccessor; sb.append('[').append(e.id).append(',').append(RecorderFiles.q(BuiltInRegistries.ENTITY_TYPE.getKey(e.type).path)).append(',').append(e.x).append(',').append(e.y).append(',').append(e.z).append(',').append(v.x).append(',').append(v.y).append(',').append(v.z).append(',').append(e.yRot).append(',').append(e.xRot).append(',').append(e.tickCount).append(',').append(if (a.`brec$inGround`()) 1 else 0).append(',').append(a.`brec$inGroundTime`()).append(',').append(e.owner?.id ?: -1).append(']') }
        if (n > 0) sb.append(']')
    }

    private fun startManual(note: String?) {
        if (!enabled) { DevgineerClient.msg("§7Better Recorder is off: turn it on first."); return }
        session?.let { s -> DevgineerClient.msg(if (s.run == null) "§7Better Recorder: already recording (${s.name}). /brec stop first." else "§7Better Recorder: recording this run already (${s.run.stamp}); /brec mark to mark it."); return }
        val clean = note?.replace(Regex("[^A-Za-z0-9_-]+"), "-")?.trim('-')?.take(40)?.takeIf { it.isNotEmpty() }; val name = "manual-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) + (clean?.let { "-$it" } ?: "")
        start(null, name, note); DevgineerClient.msg("§aBetter Recorder§7: recording $name.br${if (DevgineerClient.mc.hasSingleplayerServer()) " (singleplayer: no packets go over a wire here, so ticks, inputs, arrows and the bow only)" else ""}. /brec stop to save.")
    }
    private fun stopManual() { val s = session?.takeIf { it.run == null } ?: run { DevgineerClient.msg("§7Better Recorder: no /brec start recording running."); return }; val ticks = s.ticks; stop(wait = false); DevgineerClient.msg("§aBetter Recorder§7: saved ${s.name}.br ($ticks ticks).") }

    private fun start(run: RunRecorder?, manualName: String?, note: String? = null) {
        Files.createDirectories(dir); val mc = DevgineerClient.mc; val p = mc.player; val v = SharedConstants.getCurrentVersion(); val single = mc.hasSingleplayerServer()
        val meta = buildString {
            append("\"brec\":4,\"brecFormat\":").append(RecorderFiles.q(FORMAT_NOTE)).append(",\"adr\":").append(RecorderFiles.q(run?.stamp)).append(",\"manual\":").append(run == null); if (run == null) append(",\"note\":").append(RecorderFiles.q(note))
            append(",\"singleplayer\":").append(single); if (single) append(",\"world\":").append(RecorderFiles.q(mc.singleplayerServer?.worldData?.levelName))
            append(",\"mc\":").append(RecorderFiles.q(v.name())).append(",\"protocol\":").append(v.protocolVersion()).append(",\"uuid\":").append(RecorderFiles.q(p?.uuid?.toString())).append(",\"name\":").append(RecorderFiles.q(p?.gameProfile?.name()))
            append(",\"server\":").append(RecorderFiles.q(mc.currentServer?.ip)).append(",\"profileId\":").append(RecorderFiles.q(profileId)).append(",\"profileName\":").append(RecorderFiles.q(profileName))
        }
        val rec = RecorderSession(dir, meta, { CONFIG }) { msg -> if (!msg.contains("Dungeon Recorder saved")) DevgineerClient.msg(msg.replace("Dungeon Recorder", "Better Recorder")) }.also { it.confirm("brec") }
        val s = Session(run, rec, manualName ?: run!!.stamp).also { it.lastTickNs = System.nanoTime(); session = it }; val (frames, dropped) = BrecWire.goLive(rec); val pre = StringBuilder(frames.size * 24 + 32).append(",\"fr\":[")
        frames.forEachIndexed { i, f -> if (i > 0) pre.append(','); pre.append(f.seq).append(',').append((f.ns - rec.startNs) / 1000).append(',').append(f.tick) }; pre.append(']'); if (dropped > 0) pre.append(",\"dropped\":").append(dropped); line(s, "pre", pre); p?.let { line(s, "prof", profile(it)) }
    }

    private fun profile(p: LocalPlayer): StringBuilder = StringBuilder(32 * 1024).apply {
        append(",\"profileId\":").append(RecorderFiles.q(profileId)).append(",\"profileName\":").append(RecorderFiles.q(profileName)).append(",\"hp\":").append(p.health).append(",\"maxHp\":").append(p.maxHealth).append(",\"abs\":").append(p.absorptionAmount).append(",\"food\":").append(p.foodData.foodLevel).append(",\"sat\":").append(p.foodData.saturationLevel).append(",\"xp\":[").append(p.experienceLevel).append(',').append(p.experienceProgress).append("],\"inv\":[")
        val inv = p.inventory; for (i in 0 until inv.containerSize) { if (i > 0) append(','); val st = inv.getItem(i); if (st.isEmpty) append("null") else RichJson.item(this, st) }
        append("],\"attrs\":["); p.attributes.syncableAttributes.forEachIndexed { i, a -> if (i > 0) append(','); append('[').append(RecorderFiles.q(a.attribute.registeredName)).append(',').append(a.baseValue).append(',').append(a.value).append(",["); a.modifiers.forEachIndexed { j, m -> if (j > 0) append(','); append('[').append(RecorderFiles.q(m.id().toString())).append(',').append(m.amount()).append(',').append(m.operation().ordinal).append(']') }; append("]]") }
        append("],\"fx\":["); p.activeEffects.forEachIndexed { i, e -> if (i > 0) append(','); append('[').append(RecorderFiles.q(e.effect.registeredName)).append(',').append(e.amplifier).append(',').append(e.duration).append(']') }
        val overlay = DevgineerClient.mc.gui.hud.tabList; val acc = overlay as RecTabOverlayAccessor; append("],\"tab\":["); acc.`dc$recPlayerInfos`().forEachIndexed { i, info -> if (i > 0) append(','); RichJson.component(this, overlay.getNameForDisplay(info)) }
        append("],\"tabHeader\":"); acc.`dc$recHeader`()?.let { RichJson.component(this, it) } ?: append("null"); append(",\"tabFooter\":"); acc.`dc$recFooter`()?.let { RichJson.component(this, it) } ?: append("null")
    }

    private fun stop(wait: Boolean) { val s = session ?: return; session = null; BrecWire.stopLive(s.rec); line(s, "end", StringBuilder(",\"ticks\":").append(s.ticks)); val finish = Runnable { if (s.rec.closeAndWait(if (wait) 3000 else 120_000)) runCatching { val t = dir.resolve("${s.name}.br"); if (!Files.exists(t)) Files.move(s.rec.dir, t) } }; if (wait) finish.run() else Thread(finish, "better-recorder-close").apply { isDaemon = false; start() } }
    private fun line(s: Session, kind: String, body: CharSequence) { val seq = Rec.nextSeq(); val ms = System.currentTimeMillis(); val t = s.run?.currentTick ?: s.ticks.toInt(); s.rec.line(seq, kind, ms, StringBuilder(body.length + 96).append(RecorderFiles.envelope(kind, seq, t, clientTick, ms, System.nanoTime() - s.rec.startNs)).append(body).append('}').toString(), t = t, n = clientTick) }
    private fun mark(note: String?) { val s = session ?: run { DevgineerClient.msg("§7Better Recorder: not recording."); return }; line(s, "mark", StringBuilder(",\"note\":").append(RecorderFiles.q(note))); s.rec.addMark(Rec.nextSeq(), System.currentTimeMillis(), note); DevgineerClient.msg("§aMarked§7 at tick ${s.run?.currentTick ?: s.ticks}${if (note != null) ": $note" else ""}") }
    private fun status() = session?.let { "§aBetter Recorder§7: ${it.name}.br, ${if (it.run != null) "tick ${it.run.currentTick}, " else ""}${it.ticks} client ticks." } ?: "§7Better Recorder: not recording${if (!enabled) " (off)" else " (it records while ADR records a Hypixel dungeon run, or /brec start [note] for one anywhere)"}."
    private const val FORMAT_NOTE = "Better Recorder v4 (src/dev/betterrecorder/FORMAT.md): Dungeon Recorder layout (manifest.json, partNNNN.jsonl.gz + .raw.gz sidecar + .idx.jsonl). An ADR run's (better/<ADR stamp>.br) or a /brec start one's (better/manual-<stamp>[-note].br; meta manual, note, server, singleplayer, world). Lines: envelope {k,seq,t=ADR tick (manual: ticks since start),n=client tick,ms,ns}. pre {fr:[seq,us,clientTick]...} frames buffered before the recording; tk {dt us, fr:[seq,us]... live frames this tick, in:{changed: k key bits fwd,back,left,right,jump,sneak,sprint,use,attack,drop,ctrl; c [use,attack,drop] presses; sl; h held [mc id, sb id]; r [yaw,pitch]; p; v; g; st sprint|sneak<<1|using<<2; ping; scr; fps}, use [[mc id, sb id], ticks using, ticks left, hand] while using an item, ar [[id,type,x,y,z,vx,vy,vz,yaw,pitch,age,inGround,inGroundTicks,owner|-1]...] every arrow within 32 blocks every tick}; prof (profile at start); mark; end. Raw sidecar: [u32 len][varlong seq][dir 0 in/1 out][phase 3 config/4 play][withheld][packet id + payload, uncompressed]."
    private val CONFIG = RecConfig(minFreeGb = 5.0); private val PROFILE_ID = Regex("""^Profile ID: ([0-9a-f-]{32,36})"""); private val PROFILE_NAME = Regex("""^You are playing on profile: (\w+)""")
}
