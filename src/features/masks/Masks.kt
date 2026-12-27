package adm.features.masks

import adm.kit.Alert
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.line.ChatMsg
import adm.line.ChatPlain
import adm.line.ChatRef
import adm.line.Core
import adm.line.Login
import adm.line.TextPlain

object Masks : Feature("masks") {
    val hud by toggle("Cooldown HUD", true, moveable = true)
    val procTitle by toggle("Proc title alert", true)

    private val BONZO_RE = Regex("""^Your\s+(?:[^\n:]{1,24}\s+)?Bonzo's Mask\s+saved your life!$""", RegexOption.IGNORE_CASE)
    private val SPIRIT_RE = Regex("""^Second Wind Activated!\s*Your\s+(?:[^\n:]{1,24}\s+)?Spirit Mask\s+saved your life!$""", RegexOption.IGNORE_CASE)
    private val PHOENIX_RE = Regex("""^Your\s+(?:[^\n:]{1,24}\s+)?Phoenix Pet\s+saved you from certain death!$""", RegexOption.IGNORE_CASE)

    const val BONZO_CD_MS = 180_000L
    const val SPIRIT_CD_MS = 30_000L
    const val PHOENIX_CD_MS = 60_000L

    var bonzoReadyAtMs = 0L; private set
    var spiritReadyAtMs = 0L; private set
    var phoenixReadyAtMs = 0L; private set

    fun reset() {
        bonzoReadyAtMs = 0L
        spiritReadyAtMs = 0L
        phoenixReadyAtMs = 0L
    }

    fun readChat(plain: String, nowMs: Long = Core.ms): String? {
        val m = plain.trim()
        return when {
            BONZO_RE.containsMatchIn(m) -> {
                bonzoReadyAtMs = nowMs + BONZO_CD_MS
                "Bonzo"
            }
            SPIRIT_RE.containsMatchIn(m) -> {
                spiritReadyAtMs = nowMs + SPIRIT_CD_MS
                "Spirit"
            }
            PHOENIX_RE.containsMatchIn(m) -> {
                phoenixReadyAtMs = nowMs + PHOENIX_CD_MS
                "Phoenix"
            }
            else -> null
        }
    }

    init {
        on<Login> { reset() }
        on<ChatPlain> { e -> handle(TextPlain.strip(e.text ?: "")) }
        on<ChatMsg> { e -> if (e.overlay == 0) handle(TextPlain.strip(TextPlain.blob(e.data))) }
        on<ChatRef> { e -> Core.chatLine(e.id)?.let { handle(it) } }

        hudElement(
            id = "masks",
            label = "Masks",
            phase = HudPhase.BOTH,
            x = 12,
            y = 240,
            enabledWhen = { hud && !ecOn("invincibility timer") },
            stateHash = {
                val now = Core.ms
                val b = ((bonzoReadyAtMs - now).coerceAtLeast(0L) / 100L).toInt()
                val s = ((spiritReadyAtMs - now).coerceAtLeast(0L) / 100L).toInt()
                val p = ((phoenixReadyAtMs - now).coerceAtLeast(0L) / 100L).toInt()
                if (b == 0 && s == 0 && p == 0) 0L
                else {
                    var h = 0x2545F4914F6CDD1DUL.toLong()
                    h = HudEngine.mix(h, b)
                    h = HudEngine.mix(h, s)
                    h = HudEngine.mix(h, p)
                    h
                }
            },
        ) { c, example ->
            val now = Core.ms
            val lines = if (example) {
                listOf("Bonzo: 142.3s", "Spirit: 18.0s", "Phoenix: 44.5s")
            } else {
                buildList {
                    val b = bonzoReadyAtMs - now
                    val s = spiritReadyAtMs - now
                    val p = phoenixReadyAtMs - now
                    if (b > 0) add(String.format("Bonzo: %.1fs", b / 1000.0))
                    if (s > 0) add(String.format("Spirit: %.1fs", s / 1000.0))
                    if (p > 0) add(String.format("Phoenix: %.1fs", p / 1000.0))
                }
            }
            var w = 0
            for ((i, line) in lines.withIndex()) {
                c.text(line, 0, i * c.line, 0xFFFFAA55.toInt(), shadow = true)
                w = maxOf(w, c.width(line))
            }
            w to (maxOf(1, lines.size) * c.line)
        }
    }

    private fun handle(plain: String) {
        val triggered = readChat(plain) ?: return
        if (procTitle && !ecOn("invincibility timer")) Alert.title("§c$triggered Procced!", "")
    }
}
