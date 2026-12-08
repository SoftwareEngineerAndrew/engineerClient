package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

// Module settings the recorder core needs; pushed by DungeonRecorder on change.
data class RecConfig(
    val hidePrivate: Boolean = true,
    val typedChat: Boolean = false,
    val compactEntities: Boolean = false,
    val minFreeGb: Double = 10.0,
    val maxFolderGb: Double = 0.0,
    val deleteOldest: Boolean = false,
)

// Single entry point for all capture units. Line: {"k":kind,"seq":S,"t":T,"n":N,"ms":MS,"ns":NS,...}; t = client tick, n = server ticks seen (pings), ns = monotonic since session start.
// seq taken on producing thread -> true order though net/game/render lines reach file in writer's order. All calls thread-safe, cheap no-op w/o session.
// Freeze mutable state into a string on its owning thread before emit; only immutable inputs via emitLazy (builder runs on writer thread).
object Rec {

    // Client END_LEVEL_TICK count.
    @Volatile var tick = 0
    // Server ticks from ping packets.
    @Volatile var serverTicks = 0

    @Volatile var config = RecConfig()
    @Volatile var settingsSource: (() -> Map<String, String>)? = null

    // Learned on first tick; units with per-tick buffers check it.
    @Volatile var gameThread: Thread? = null
        private set

    private val current = AtomicReference<RecorderSession?>()
    private val seq = AtomicLong()

    val session: RecorderSession? get() = current.get()

    val active: Boolean get() = current.get()?.running == true

    // Contributors tag keyframe lines with this as "kf".
    @Volatile var keyframeId = 0L

    fun nextSeq(): Long = seq.incrementAndGet()
    internal fun nextSeqPeek(): Long = seq.get()

    fun nowNs(): Long = current.get()?.let { System.nanoTime() - it.startNs } ?: 0L

    fun envelope(kind: String, seq: Long = nextSeq()): String =
        RecorderFiles.envelope(kind, seq, tick, serverTicks, System.currentTimeMillis(), nowNs())

    fun emit(kind: String, body: String) {
        val s = current.get() ?: return
        if (!s.running) return
        val sq = nextSeq()
        val ms = System.currentTimeMillis()
        s.line(sq, kind, ms, close(RecorderFiles.envelope(kind, sq, tick, serverTicks, ms, System.nanoTime() - s.startNs), body))
        // Side indexes (entities.jsonl, events.jsonl) repeat the line w/ "of":seq -> reader finds entities + big moments w/o decompressing parts or joining.
        if (kind in EVENT_KINDS) index("events", "\"of\":$sq,\"kind\":${RecorderFiles.q(kind)}" + if (body.isBlank()) "" else ",$body")
        else if (kind == "espawn" && body.contains("\"at\":\"load\"")) index("entities", "\"of\":$sq,$body")
    }

    // Also go to events.jsonl (+ manifest marks).
    private val EVENT_KINDS = setOf("world", "end", "death", "revive", "leap", "settings")

    // Body built on writer thread; immutable inputs only (decoded packets w/o ItemStacks, copied arrays/sections). Envelope taken now. est = bytes, for queue memory cap.
    fun emitLazy(kind: String, est: Int, typeTag: String, build: () -> String) {
        val s = current.get() ?: return
        if (!s.running) return
        val sq = nextSeq()
        val ms = System.currentTimeMillis()
        val env = RecorderFiles.envelope(kind, sq, tick, serverTicks, ms, System.nanoTime() - s.startNs)
        s.lazyLine(sq, est, typeTag, ms) { close(env, build()) }
    }

    // Whole line incl. envelope built on writer thread (packet path; takes own seq).
    fun emitLine(seq: Long, est: Int, typeTag: String, ms: Long, build: () -> String) {
        val s = current.get() ?: return
        if (!s.running) return
        s.lazyLine(seq, est, typeTag, ms, build)
    }

    // Raw frame for sidecar: dir 0 in/1 out, phase = protocol phase id. withheld (crypto|private|typed_chat) -> length only.
    fun raw(seq: Long, dir: Int, phase: Int, bytes: ByteArray?, withheld: String?) {
        val s = current.get() ?: return
        if (!s.running) return
        s.raw(seq, dir, phase, bytes, withheld != null, bytes?.size ?: 0)
    }

    fun index(kind: String, json: String) {
        val s = current.get() ?: return
        if (!s.running) return
        val file = kind.lowercase().replace(Regex("[^a-z0-9_]"), "").ifEmpty { "events" }
        val sq = nextSeq()
        s.index(sq, file, close(envelope(kind, sq), RecorderFiles.members(json)))
    }

    private val contributors = CopyOnWriteArrayList<Pair<String, (String) -> Unit>>()
    private val pendingKeyframe = AtomicReference<String?>()
    private var lastKeyframeMs = 0L
    private val UNTHROTTLED = setOf("confirm", "part", "enable")

    fun onKeyframe(name: String, fn: (reason: String) -> Unit) {
        contributors.removeIf { it.first == name }
        contributors += name to fn
    }

    // Full snapshot at next tick end (any thread). Max 1 per 10 s except UNTHROTTLED; throttled request waits, not lost.
    fun requestKeyframe(reason: String) {
        if (current.get() == null) return
        pendingKeyframe.getAndUpdate { cur -> if (cur == null || (cur !in UNTHROTTLED && reason in UNTHROTTLED)) reason else cur }
    }

    // Hypixel's forms, then vanilla's /msg as the chat box shows it (signed chat on other servers).
    private val PRIVATE_CHAT = Regex("""^(?:(?:From|To) (?:\[[^\]]+] )?\w{1,16}: |(?:Guild|Officer|Co-op|Friend) > |\w{1,16} whispers to you: |You whisper to \w{1,16}: )""")
    private val COLOR = Regex("§.")

    fun privateText(plain: String): Boolean = config.hidePrivate && PRIVATE_CHAT.containsMatchIn(COLOR.replace(plain, ""))

    fun privateType(b: net.minecraft.network.chat.ChatType.Bound): Boolean = config.hidePrivate && runCatching {
        b.chatType().unwrapKey().map { it == net.minecraft.network.chat.ChatType.MSG_COMMAND_INCOMING || it == net.minecraft.network.chat.ChatType.MSG_COMMAND_OUTGOING ||
            it == net.minecraft.network.chat.ChatType.TEAM_MSG_COMMAND_INCOMING || it == net.minecraft.network.chat.ChatType.TEAM_MSG_COMMAND_OUTGOING }.orElse(false)
    }.getOrDefault(false)

    // Typed Chat setting: own typed text may be written.
    val typedChat: Boolean get() = config.typedChat

    private val PRIVATE_COMMANDS = setOf("msg", "w", "whisper", "tell", "message", "pm", "r", "reply", "teammsg", "tm",
        "gc", "gchat", "guildchat", "oc", "ochat", "officerchat", "cc", "coopchat")
    private val PRIVATE_SUBCOMMANDS = setOf("chat", "c", "officerchat", "oc", "officer", "o")
    private val PRIVATE_CHANNELS = setOf("g", "guild", "o", "officer", "coop", "co-op", "cc")

    // From last `/chat <channel>` sent; best effort; "all" on new connection.
    @Volatile var chatChannel = "all"

    fun privateCommand(cmd: String): Boolean {
        val words = cmd.trim().removePrefix("/").split(' ', limit = 3)
        val root = words[0].lowercase()
        if (root in PRIVATE_COMMANDS) return true
        return (root == "g" || root == "guild") && words.getOrNull(1)?.lowercase() in PRIVATE_SUBCOMMANDS
    }

    fun noteCommand(cmd: String) {
        val words = cmd.trim().removePrefix("/").split(' ')
        if (words[0].equals("chat", true)) chatChannel = words.getOrNull(1)?.lowercase()?.ifEmpty { null } ?: "all"
    }

    // Sent to private/guild/officer/co-op channel w/ Hide Private Chats on: hidden even w/ Typed Chat on.
    fun privateOutbound(text: String, command: Boolean): Boolean =
        config.hidePrivate && (if (command) privateCommand(text) else chatChannel in PRIVATE_CHANNELS)

    fun typedAllowed(text: String, command: Boolean): Boolean = typedChat && !privateOutbound(text, command)

    private val changedMap = ConcurrentHashMap<String, String>()

    // Game thread; reset each part.
    fun changed(key: String, value: String): Boolean = changedMap.put(key, value) != value

    internal fun clearChanged() = changedMap.clear()

    // `mark` line + keyframe + manifest marks entry.
    fun mark(note: String?) {
        val s = current.get() ?: return
        if (!s.running) return
        val sq = nextSeq()
        val ms = System.currentTimeMillis()
        s.line(sq, "mark", ms, RecorderFiles.envelope("mark", sq, tick, serverTicks, ms, System.nanoTime() - s.startNs) + ",\"note\":${RecorderFiles.q(note)}}")
        s.addMark(sq, ms, note)
        index("events", "\"of\":$sq,\"kind\":\"mark\",\"note\":${RecorderFiles.q(note)}")
        requestKeyframe("mark")
    }

    fun begin(s: RecorderSession) {
        current.getAndSet(s)?.takeIf { it !== s }?.close()
        pendingKeyframe.set(null)
        lastKeyframeMs = 0L
        lastSettings = null
        changedMap.clear()
        PacketFate.setActive(true)
    }

    fun end(): RecorderSession? {
        val prev = current.getAndSet(null)
        PacketFate.setActive(false)
        return prev
    }

    fun end(expected: RecorderSession): Boolean {
        val ok = current.compareAndSet(expected, null)
        if (ok) PacketFate.setActive(false)
        return ok
    }

    private var lastSettings: Map<String, String>? = null

    // DungeonRecorder at TickEvent.End after tick++: settings diff, then pending keyframe.
    fun onTickEnd() {
        gameThread = Thread.currentThread()
        val s = current.get() ?: return
        if (!s.running) return
        settingsSource?.let { src ->
            val now = runCatching { src() }.getOrNull()
            if (now != null) {
                val before = lastSettings
                lastSettings = now
                if (before != null && before != now) {
                    val changed = now.filter { (k, v) -> before[k] != v }.entries.joinToString(",") { "${RecorderFiles.q(it.key)}:${RecorderFiles.q(it.value)}" }
                    if (changed.isNotEmpty()) emit("settings", "\"changed\":{$changed}")
                }
            }
        }
        val reason = pendingKeyframe.get() ?: return
        val nowMs = System.currentTimeMillis()
        if (reason !in UNTHROTTLED && nowMs - lastKeyframeMs < 10_000) return
        if (!pendingKeyframe.compareAndSet(reason, null)) return
        lastKeyframeMs = nowMs
        val id = ++keyframeId
        val sq = nextSeq()
        s.line(sq, "keyframe", nowMs, RecorderFiles.envelope("keyframe", sq, tick, serverTicks, nowMs, System.nanoTime() - s.startNs) +
            ",\"kf\":$id,\"reason\":${RecorderFiles.q(reason)}}", kf = id)
        for ((name, fn) in contributors) {
            try { fn(reason) } catch (t: Throwable) {
                DevgineerClient.logger.error("[dc] recorder keyframe '$name' failed", t)
                emit("error", "\"p\":${RecorderFiles.q("keyframe:$name")},\"err\":${RecorderFiles.q(t.toString())}")
            }
        }
    }

    private fun close(env: String, body: String): String = if (body.isBlank()) "$env}" else "$env,$body}"
}

// Builder that knows its byte size while queued -> queue memory cap counts real content.
class Sized(val est: Int, private val build: () -> String) : () -> String {
    override fun invoke(): String = build()
}
