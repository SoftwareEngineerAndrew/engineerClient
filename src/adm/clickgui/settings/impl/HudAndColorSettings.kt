package com.adm.clickgui.settings.impl

import androidx.compose.runtime.*; import com.adm.AdmMod.mc; import com.adm.clickgui.GuiTheme; import com.adm.clickgui.HudManager; import com.adm.clickgui.fullHue
import com.adm.clickgui.settings.RenderableSetting; import com.adm.clickgui.settings.Saving; import com.adm.clickgui.settings.SettingState; import com.adm.clickgui.ui.*
import com.adm.features.Module; import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.Color; import com.adm.utils.Color.Companion.darker; import com.adm.utils.Color.Companion.withAlpha; import com.adm.utils.Colors
import com.adm.utils.render.*; import com.adm.utils.ui.compose.*; import com.engineerclient.hud.HudPhaseRules; import com.engineerclient.hud.HudPhases
import com.google.gson.Gson; import com.google.gson.JsonArray; import com.google.gson.JsonElement; import com.google.gson.JsonObject; import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.client.input.MouseButtonEvent; import net.minecraft.resources.Identifier; import kotlin.math.roundToInt

class ColorSetting(name: String, override val default: Color, private val allowAlpha: Boolean = false, desc: String, private val startExpanded: Boolean = false) :
    RenderableSetting<Color>(name, desc), Saving {
    override var value: Color by SettingState(default.copy()); private val digits = if (allowAlpha) 8 else 6
    fun applyHex(hex: String) { val typed = hex.filter { it.isHex() }; if (typed.length == digits && typed != value.hex(allowAlpha)) value = Color(typed.padEnd(8, 'F')) }

    @Composable override fun Content() {
        var open by remember { mutableStateOf(startExpanded) }; val color = value
        Column {
            SettingRow { val rim = remember(color) { color.withAlpha(1f).darker().rgba }; Canvas { g -> g.roundedRectOutlined(x, y, right, bottom, color.rgba, rim, 1.5f, GuiTheme.RADIUS) }.clickable(onClick = { open = !open }).size(22, 12) }
            AnimatedVisibility(open) {
                Column {
                    Gap(3)
                    Row(spacing = 3) {
                        ShadeSquare(color).size(GuiTheme.INNER_WIDTH - 13 * (if (allowAlpha) 2 else 1), 112)
                        ColorBar(color.hue, { value = Color(it, value.saturation, value.brightness, value.alphaFloat) }) { g -> g.roundedTexture(x, y, right, bottom, HUE_GRADIENT, corners = BAR_CORNERS) }
                        if (allowAlpha) { val solid = remember(color) { color.withAlpha(1f).rgba }; ColorBar(color.alphaFloat, { value = value.withAlpha(it) }) { g -> g.roundedGradient(x, y, right, bottom, Colors.TRANSPARENT.rgba, solid, GradientDirection.TOP_TO_BOTTOM, BAR_CORNERS) } }
                    }.offset({ GuiTheme.PADDING })
                    Gap(3)
                    Box {
                        TextBox(value.hex(allowAlpha), ::applyHex, maxLength = digits, centered = true, filter = { it.filter(Char::isHex).uppercase() }).size(60, 16)
                        Row(spacing = 3) { repeat(4) { Favorite(it) } }.offset({ GuiTheme.INNER_WIDTH - 73 })
                    }.offset({ GuiTheme.PADDING })
                    Gap(2)
                }.width(GuiTheme.ROW_WIDTH)
            }
        }
    }

    @Composable private fun Favorite(slot: Int) {
        Canvas { g -> g.roundedRectOutlined(x, y, right, bottom, ClickGUIModule.favoriteColors[slot]?.rgba ?: emptySlot, GuiTheme.surface.rgba, 1f, 3f) }
            .size(16).clickable(onRightClick = { ClickGUIModule.favoriteColors[slot] = value.copy() }) { ClickGUIModule.favoriteColors[slot]?.let { value = it.copy() } }
    }
    @Composable private fun ShadeSquare(color: Color): UiNode {
        val sat = animateFloatAsState(color.saturation, 100); val bright = animateFloatAsState(color.brightness, 100); val pure = remember(color) { color.fullHue() }
        return Canvas { g ->
            g.roundedGradient(x, y, right, bottom, Colors.WHITE.rgba, pure, GradientDirection.LEFT_TO_RIGHT, BAR_CORNERS); g.roundedGradient(x, y, right, bottom, Colors.TRANSPARENT.rgba, Colors.BLACK.rgba, GradientDirection.TOP_TO_BOTTOM, BAR_CORNERS)
            g.circle((x + sat.value * width).roundToInt(), (y + (1f - bright.value) * height).roundToInt(), 4f, Colors.WHITE.rgba)
        }.dragArea { fx, fy -> value = Color(value.hue, fx, 1f - fy, value.alphaFloat) }
    }
    @Composable private fun ColorBar(progress: Float, onPick: (Float) -> Unit, fill: UiNode.(GuiGraphicsExtractor) -> Unit) {
        val anim = animateFloatAsState(progress, 100)
        Canvas { g -> fill(g); val my = (y + anim.value * height).roundToInt(); g.roundedRect(x - 1, my - 2, right + 1, my + 2, Colors.WHITE.rgba, 2f) }.size(10, 112).dragArea { _, fy -> onPick(fy) }
    }
    override fun write(gson: Gson): JsonElement = gson.toJsonTree(value, Color::class.java)
    override fun read(element: JsonElement, gson: Gson) { value = gson.fromJson(element, Color::class.java) ?: default.copy() }
    private companion object { val HUE_GRADIENT: Identifier = Identifier.fromNamespaceAndPath("engineerclient", "textures/huegradient.png"); val emptySlot: Int by lazy { GuiTheme.background.withAlpha(0.4f).rgba }; val BAR_CORNERS = Corners(2f) }
}

private fun UiNode.dragArea(onMove: (fx: Float, fy: Float) -> Unit): UiNode {
    val follow: UiNode.(MouseButtonEvent) -> Unit = { e -> onMove(((e.x() - x) / width).toFloat().coerceIn(0f, 1f), ((e.y() - y) / height).toFloat().coerceIn(0f, 1f)) }
    return pointerInput(onDrag = follow) { e -> (e.button() == InputConstants.MOUSE_BUTTON_LEFT).also { if (it) follow(e) } }
}
fun Char.isHex() = isDigit() || this in 'a'..'f' || this in 'A'..'F'

open class HudElement(x: Int, y: Int, var scale: Float, enabled: Boolean = true) {
    private class Axis(var px: Int) {
        var share = Double.NaN; var linkD = 0
        fun get(dim: Int, pVal: Int?): Int { if (pVal != null) return pVal + linkD; if (dim == 0) return px; if (share.isNaN()) share = px.toDouble() / dim; return Math.round(share * dim).toInt() }
        fun set(v: Int, dim: Int, pVal: Int?) { if (pVal != null) { linkD = v - pVal; return }; px = v; share = if (dim == 0) Double.NaN else v.toDouble() / dim }
    }
    private val ax = Axis(x); private val ay = Axis(y)
    var id = ""; var phases = HudPhaseRules.ALWAYS; set(v) { if (field != v) { field = v; HudPhases.changed() } }
    var link: String? = null; private set; private var anchor: HudElement? = null; private var anchorId: String? = null; private var walking = false

    fun parent(): HudElement? { val target = link ?: return null; if (walking) return null; if (anchorId != target) { anchor = resolve(target) ?: return null; anchorId = target }; return anchor }
    private inline fun <T> walk(block: () -> T): T { walking = true; try { return block() } finally { walking = false } }
    fun linkTo(other: HudElement): Boolean {
        var step: HudElement? = other; var depth = 0; while (step != null && depth++ < 64) { if (step === this) return false; step = step.parent() }
        val ox = x; val oy = y; link = other.id; ax.linkD = ox - other.x; ay.linkD = oy - other.y; return true
    }
    fun unlink() { val ox = x; val oy = y; link = null; x = ox; y = oy }
    var x: Int get() = ax.get(liveSize(true), parent()?.let { walk { it.x } }); set(v) = ax.set(v, liveSize(true), parent()?.let { walk { it.x } })
    var y: Int get() = ay.get(liveSize(false), parent()?.let { walk { it.y } }); set(v) = ay.set(v, liveSize(false), parent()?.let { walk { it.y } })

    var enabled: Boolean by SettingState(enabled); var width = 0; private set; var height = 0; private set
    val scaledWidth: Int get() = (width * scale).toInt(); val scaledHeight: Int get() = (height * scale).toInt()
    var contentWidth = 0; private set; private var widest = 0; private var placedWidth = 0; private val anchorWidth: Int get() = if (placedWidth > 0) placedWidth else widest
    var leftAlign = false; val centerOffset: Int get() = if (!leftAlign && inMiddle()) centered(anchorWidth, contentWidth) else 0

    fun onMeasured(measuredWidth: Int, measuredHeight: Int, example: Boolean = false) {
        val before = centerOffset
        if (measuredWidth > 0) contentWidth = measuredWidth; widest = if (example) measuredWidth else maxOf(widest, measuredWidth)
        if (example && measuredWidth > 0) placedWidth = measuredWidth; width = when { measuredWidth == 0 -> 0; inMiddle() -> anchorWidth; else -> measuredWidth }; height = measuredHeight
        if (centerOffset != before) layoutEpoch++
    }
    fun inMiddle(): Boolean { val w = liveSize(true); if (w == 0) return false; val mid = x + ((if (width > 0) width else anchorWidth) * scale).toInt() / 2; return mid > w / 3 && mid < w * 2 / 3 }
    fun clampToScreen() { x = x.coerceIn(0, (mc.window.guiScaledWidth - scaledWidth).coerceAtLeast(0)); y = y.coerceIn(0, (mc.window.guiScaledHeight - scaledHeight).coerceAtLeast(0)) }
    private fun liveSize(isW: Boolean) = mc.window?.takeIf { it.guiScaledWidth > 0 && it.guiScaledHeight > 0 }?.let { if (isW) it.guiScaledWidth else it.guiScaledHeight } ?: 0

    fun write(): JsonObject = JsonObject().apply {
        addProperty("x", x); addProperty("y", y); if (!ax.share.isNaN()) addProperty("fx", ax.share); if (!ay.share.isNaN()) addProperty("fy", ay.share)
        addProperty("scale", scale); addProperty("enabled", enabled); if (placedWidth > 0) addProperty("w", placedWidth)
        link?.let { addProperty("link", it); addProperty("lx", ax.linkD); addProperty("ly", ay.linkD) }; add("phases", HudPhaseRules.write(phases) ?: JsonArray())
    }
    fun read(element: JsonElement, toggleable: Boolean) {
        if (element !is JsonObject) return
        element.get("x")?.asInt?.let { ax.px = it; ax.share = Double.NaN }; element.get("y")?.asInt?.let { ay.px = it; ay.share = Double.NaN }
        element.get("fx")?.asDouble?.let { ax.share = it }; element.get("fy")?.asDouble?.let { ay.share = it }
        scale = element.get("scale")?.asFloat ?: scale; enabled = !toggleable || element.get("enabled")?.asBoolean ?: enabled
        placedWidth = element.get("w")?.asInt ?: 0; link = element.get("link")?.asString; ax.linkD = element.get("lx")?.asInt ?: 0; ay.linkD = element.get("ly")?.asInt ?: 0
        element.get("phases")?.let { phases = HudPhaseRules.read(it) }
    }
    companion object { var resolve: (String) -> HudElement? = { null }; var layoutEpoch = 0; private set; fun centered(box: Int, content: Int) = if (content > 0) (box - content) / 2 else 0; const val MIN_SCALE = 0.5f; const val MAX_SCALE = 5f }
}

fun GuiGraphicsExtractor.drawAtHud(hud: HudElement, content: GuiGraphicsExtractor.() -> Unit) {
    val pose = pose(); pose.pushMatrix(); pose.translate(hud.x.toFloat(), hud.y.toFloat()); pose.scale(hud.scale); content(); pose.popMatrix()
}

class HUDSetting(name: String, hud: HudElement, private val toggleable: Boolean = false, desc: String, val module: Module, val content: @Composable (example: Boolean) -> Unit) :
    RenderableSetting<HudElement>(name, desc), Saving {
    override val default: HudElement = hud; override var value: HudElement = default
    init { hud.id = "${module.name}/$name" }
    val isEnabled: Boolean get() = module.enabled && value.enabled; val hud get() = value
    internal var drawer: (GuiGraphicsExtractor.(example: Boolean) -> Pair<Int, Int>)? = null; internal var stateHash: (() -> Long)? = null
    fun withStateHash(provider: () -> Long): HUDSetting { stateHash = provider; return this }
    @Composable override fun Content() { SettingRow { if (toggleable) Switch(hud.enabled, onClick = { hud.enabled = !hud.enabled }); Icon(MOVEMENT, SWITCH_HEIGHT, onClick = { mc.setScreenAndShow(HudManager) }) } }
    override fun write(gson: Gson): JsonElement = value.write(); override fun read(element: JsonElement, gson: Gson) = value.read(element, toggleable)
    private companion object { val MOVEMENT: Identifier = Identifier.fromNamespaceAndPath("engineerclient", "textures/movementicon.png") }
}
