package adm.kit

import adm.kit.menu.Canvas
import adm.line.Core
import adm.line.Run
import com.google.gson.JsonObject
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.font.TextRenderable
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.state.gui.ColoredRectangleRenderState
import net.minecraft.client.renderer.state.gui.GlyphRenderState
import org.joml.Matrix3x2f

enum class HudPhase(val label: String) {
    CLEAR("Clear"),
    BOSS("Boss"),
    BOTH("Both"),
}

enum class BossPhase(val label: String) {
    ALL("All"),
    P1("P1"),
    P2("P2"),
    P3("P3"),
    P4("P4"),
    P5("P5"),
}

// One moveable, scaleable, phase-aware HUD element with zero-alloc MC 26.3 GPU state baking.
class HudElement(
    val feature: Feature,
    val id: String,
    val label: String,
    val phase: HudPhase,
    val defaultX: Int,
    val defaultY: Int,
    val defaultScale: Float = 1f,
    val bossPhase: BossPhase = BossPhase.ALL,
    val defaultSlot: String? = null,
    val enabledWhen: () -> Boolean = { true },
    val stateHash: () -> Long = { 1L },
    val bake: (Canvas, Boolean) -> Pair<Int, Int>,
    val live: ((GuiGraphicsExtractor, HudElement) -> Unit)? = null,
    val managedByRetainedCache: Boolean = false,
) {
    val key = "${feature.id}.$id"

    // Current computed screen-space position and unscaled size.
    var x = defaultX
    var y = defaultY
    var w = 0
    var h = 0
    var scale = defaultScale

    // Edge/center-relative anchor (0 = left/top, 1 = center, 2 = right/bottom) so resize keeps HUDs pinned.
    var ax = 0
    var ay = 0
    var ox = defaultX
    var oy = defaultY
    var anchored = false

    // Shared slot link: HUDs with the same non-null slot move/scale together unless unlinked (slot = null).
    var slot: String? = defaultSlot

    val width get() = maxOf(1, (w * scale).toInt())
    val height get() = maxOf(1, (h * scale).toInt())

    // Cached immutable MC 26.3 GPU render states (zero allocations on non-dirty frames).
    internal var bakedHash = Long.MIN_VALUE
    internal var bakedEpoch = -1
    internal var bakedX = Int.MIN_VALUE
    internal var bakedY = Int.MIN_VALUE
    internal var bakedScaleBits = 0
    internal var bakedRects: Array<ColoredRectangleRenderState> = emptyArray()
    internal var bakedGlyphs: Array<GlyphRenderState> = emptyArray()
    internal var bakedVisible = false

    fun activeInGame(): Boolean = feature.enabled && enabledWhen()

    fun matchesGamePhase(inBoss: Boolean, curBoss: BossPhase): Boolean = when (phase) {
        HudPhase.BOTH -> true
        HudPhase.CLEAR -> !inBoss
        HudPhase.BOSS -> inBoss && (bossPhase == BossPhase.ALL || curBoss == BossPhase.ALL || bossPhase == curBoss)
    }

    fun matchesEditorTab(tab: HudPhase, bossFilter: BossPhase): Boolean = when (tab) {
        HudPhase.BOTH -> true
        HudPhase.CLEAR -> phase == HudPhase.CLEAR || phase == HudPhase.BOTH
        HudPhase.BOSS -> phase == HudPhase.BOTH || (phase == HudPhase.BOSS && (bossFilter == BossPhase.ALL || bossPhase == BossPhase.ALL || bossPhase == bossFilter))
    }

    fun invalidate() {
        bakedHash = Long.MIN_VALUE
    }

    fun applyLegacyPlacement(legacyX: Int, legacyY: Int, legacyScale: Float) {
        ox = legacyX
        oy = legacyY
        x = legacyX
        y = legacyY
        scale = legacyScale.coerceIn(0.25f, 6f)
        anchored = false
        slot = null
        invalidate()
    }

    fun reset() {
        ox = defaultX
        oy = defaultY
        x = defaultX
        y = defaultY
        scale = defaultScale
        ax = 0
        ay = 0
        anchored = false
        slot = defaultSlot
        invalidate()
    }

    private fun along(a: Int, size: Int, len: Int) = when (a) {
        0 -> 0
        1 -> size / 2 - len / 2
        else -> size - len
    }

    private fun third(mid: Int, size: Int) = if (mid * 3 < size) 0 else if (mid * 3 > size * 2) 2 else 1

    fun place(sw: Int, sh: Int) {
        if (!anchored) {
            x = ox.coerceIn(0, maxOf(0, sw - width))
            y = oy.coerceIn(0, maxOf(0, sh - height))
            if (w > 0 && h > 0) keep(sw, sh)
            return
        }
        x = (along(ax, sw, width) + ox).coerceIn(0, maxOf(0, sw - width))
        y = (along(ay, sh, height) + oy).coerceIn(0, maxOf(0, sh - height))
    }

    fun keep(sw: Int, sh: Int) {
        ax = third(x + width / 2, sw)
        ay = third(y + height / 2, sh)
        ox = x - along(ax, sw, width)
        oy = y - along(ay, sh, height)
        anchored = true
        invalidate()
    }

    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("ox", ox)
        addProperty("oy", oy)
        addProperty("ax", ax)
        addProperty("ay", ay)
        addProperty("a", anchored)
        addProperty("s", scale)
        addProperty("slot", slot ?: "")
    }

    fun fromJson(o: JsonObject) {
        o.get("ox")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let {
            runCatching { it.asInt }.getOrNull()?.let { v -> ox = v }
        }
        o.get("oy")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let {
            runCatching { it.asInt }.getOrNull()?.let { v -> oy = v }
        }
        o.get("ax")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let {
            runCatching { it.asInt }.getOrNull()?.let { v -> ax = v.coerceIn(0, 2) }
        }
        o.get("ay")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let {
            runCatching { it.asInt }.getOrNull()?.let { v -> ay = v.coerceIn(0, 2) }
        }
        o.get("a")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.let { anchored = it.asBoolean }
        o.get("s")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let {
            runCatching { it.asFloat }.getOrNull()?.let { v -> if (v.isFinite()) scale = v.coerceIn(0.25f, 6f) }
        }
        o.get("slot")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.let {
            val v = it.asString
            slot = v.ifEmpty { null }
        }
        invalidate()
    }
}

// Zero-alloc HUD renderer: bakes each HUD's fills & prepared font glyphs into immutable MC 26.3 render states
// only when that HUD's primitive stateHash changes, then replays them directly into GuiRenderState with zero allocs.
object HudEngine {
    val all = ArrayList<HudElement>()
    var editing = false

    @Volatile var epoch = 0
        private set
    private var lastGuiW = -1
    private var lastGuiH = -1
    private var lastGuiScale = -1
    private var wasOverlay = false

    // Lightweight counters for diagnostics/profiling.
    var rebuilds = 0L
        private set
    var reuses = 0L
        private set

    private val pendingJson = LinkedHashMap<String, JsonObject>()

    fun register(h: HudElement): HudElement {
        all += h
        pendingJson.remove(h.key)?.let { saved ->
            runCatching { h.fromJson(saved) }
        }
        return h
    }

    fun byKey(key: String): HudElement? = all.firstOrNull { it.key == key }

    fun invalidateAll() {
        epoch++
        for (i in all.indices) all[i].invalidate()
        runCatching { io.github.aeterna.gui.HudVersions.settingsChanged() }
    }

    fun currentBossPhase(): BossPhase = when (Run.phase) {
        "maxor" -> BossPhase.P1
        "storm" -> BossPhase.P2
        "terms", "goldor" -> BossPhase.P3
        "necron" -> BossPhase.P4
        "dragons" -> BossPhase.P5
        else -> BossPhase.ALL
    }

    fun inBossNow(): Boolean = Core.inDungeon && Run.reached("boss")

    // Zero-alloc frame render: 1 stratum switch + primitive hash checks + direct immutable record submission.
    fun render(g: GuiGraphicsExtractor) {
        if (editing) return
        val mc = Minecraft.getInstance()
        if (mc.gui.overlay() != null) {
            wasOverlay = true
            return
        }
        if (wasOverlay) {
            wasOverlay = false
            invalidateAll()
        }
        if (mc.gui.hud.isHidden) return
        val sw = g.guiWidth()
        val sh = g.guiHeight()
        val gs = mc.window.guiScale
        if (sw != lastGuiW || sh != lastGuiH || gs != lastGuiScale) {
            lastGuiW = sw
            lastGuiH = sh
            lastGuiScale = gs
            invalidateAll()
        }
        val inBoss = inBossNow()
        val curBoss = if (inBoss) currentBossPhase() else BossPhase.ALL
        val state = g.guiRenderState
        val font = mc.font
        var stratumStarted = false

        for (i in all.indices) {
            val hud = all[i]
            if (hud.managedByRetainedCache) continue
            if (!hud.activeInGame() || !hud.matchesGamePhase(inBoss, curBoss)) continue
            val hash = hud.stateHash()
            if (hash == 0L) {
                hud.bakedVisible = false
                continue
            }
            hud.place(sw, sh)
            val sBits = java.lang.Float.floatToRawIntBits(hud.scale)
            val dirty = !hud.bakedVisible ||
                hash != hud.bakedHash ||
                hud.bakedEpoch != epoch ||
                hud.x != hud.bakedX ||
                hud.y != hud.bakedY ||
                sBits != hud.bakedScaleBits

            if (dirty) {
                rebake(hud, font)
                hud.bakedHash = hash
                hud.bakedEpoch = epoch
                hud.bakedX = hud.x
                hud.bakedY = hud.y
                hud.bakedScaleBits = sBits
                hud.bakedVisible = true
                rebuilds++
                // Re-place once if initial size was unknown before first bake.
                val prevX = hud.x
                val prevY = hud.y
                hud.place(sw, sh)
                if (hud.x != prevX || hud.y != prevY) {
                    rebake(hud, font)
                    hud.bakedX = hud.x
                    hud.bakedY = hud.y
                }
            } else {
                reuses++
            }

            if (!stratumStarted) {
                state.nextStratum()
                stratumStarted = true
            }
            val rects = hud.bakedRects
            for (j in rects.indices) state.addGuiElement(rects[j])
            val glyphs = hud.bakedGlyphs
            for (j in glyphs.indices) state.addGlyphToCurrentLayer(glyphs[j])
            hud.live?.invoke(g, hud)
        }
    }

    private fun rebake(hud: HudElement, font: Font) {
        val rects = ArrayList<ColoredRectangleRenderState>(8)
        val glyphs = ArrayList<GlyphRenderState>(32)
        val bc = BakeCanvas(font, hud.x.toFloat(), hud.y.toFloat(), hud.scale, rects, glyphs)
        val (w, h) = hud.bake(bc, false)
        hud.w = w
        hud.h = h
        hud.bakedRects = if (rects.isEmpty()) emptyArray() else rects.toTypedArray()
        hud.bakedGlyphs = if (glyphs.isEmpty()) emptyArray() else glyphs.toTypedArray()
    }

    // Canvas that records fills & shaped text directly into immutable MC 26.3 GPU render states.
    private class BakeCanvas(
        private val font: Font,
        baseX: Float,
        baseY: Float,
        baseScale: Float,
        private val rects: ArrayList<ColoredRectangleRenderState>,
        private val glyphs: ArrayList<GlyphRenderState>,
    ) : Canvas {
        private val stack = ArrayList<Matrix3x2f>(4)
        private var cur = Matrix3x2f().translate(baseX, baseY).scale(baseScale, baseScale)
        private var snap: Matrix3x2f? = null

        private fun frozenPose(): Matrix3x2f {
            val s = snap
            if (s != null) return s
            val copy = Matrix3x2f(cur)
            snap = copy
            return copy
        }

        override fun push() {
            stack += Matrix3x2f(cur)
        }

        override fun pop() {
            if (stack.isNotEmpty()) {
                cur = stack.removeAt(stack.size - 1)
                snap = null
            }
        }

        override fun move(x: Float, y: Float) {
            cur.translate(x, y)
            snap = null
        }

        override fun zoom(s: Float) {
            cur.scale(s, s)
            snap = null
        }

        override fun fill(x1: Int, y1: Int, x2: Int, y2: Int, colour: Int) {
            if (x2 <= x1 || y2 <= y1 || (colour ushr 24) == 0) return
            rects += ColoredRectangleRenderState(
                RenderPipelines.GUI, TextureSetup.noTexture(), frozenPose(),
                x1, y1, x2, y2, colour, colour, null,
            )
        }

        override fun text(s: String, x: Int, y: Int, colour: Int, shadow: Boolean) {
            if (s.isEmpty()) return
            val p = frozenPose()
            val effectiveShadow = shadow && adm.features.admmeta.HudSettings.shadowEnabled() && !com.engineerclient.render.Visibility.noTextShadow()
            val prepared = font.prepareText(s, x.toFloat(), y.toFloat(), colour, effectiveShadow, 0)
            prepared.visit(object : Font.GlyphVisitor {
                override fun acceptRenderable(r: TextRenderable) {
                    glyphs += GlyphRenderState(p, r, null)
                }
            })
        }

        override fun width(s: String) = font.width(s)
        override val line get() = font.lineHeight
    }

    // Load/save HUD layout into Settings._huds JSON namespace.
    fun saveTo(root: JsonObject) {
        val obj = JsonObject()
        for ((k, v) in pendingJson) obj.add(k, v.deepCopy())
        for (h in all) obj.add(h.key, h.toJson())
        root.add("_huds", obj)
    }

    fun loadFrom(root: JsonObject?) {
        val obj = root?.get("_huds")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
        pendingJson.clear()
        for ((k, v) in obj.entrySet()) {
            val entry = v.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            pendingJson[k] = entry.deepCopy()
        }
        for (h in all) {
            val entry = pendingJson.remove(h.key) ?: continue
            runCatching { h.fromJson(entry) }
        }
        invalidateAll()
    }

    // 60 Hz frame bucket for smooth real-time hundredths clocks (never 2000 Hz).
    fun frame60(): Long = System.nanoTime() / 16_666_667L

    fun mix(h: Long, v: Long): Long = (h xor v) * 0x100000001B3L
    fun mix(h: Long, v: Int): Long = (h xor (v.toLong() and 0xFFFFFFFFL)) * 0x100000001B3L
}
