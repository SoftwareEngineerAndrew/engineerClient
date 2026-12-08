package com.adm.clickgui.ui

import androidx.compose.runtime.*; import androidx.compose.runtime.snapshots.Snapshot
import com.adm.AdmMod.mc; import com.adm.clickgui.*; import com.adm.clickgui.settings.RenderableSetting
import com.adm.features.Category; import com.adm.features.Module; import com.adm.features.ModuleManager; import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.Colors; import com.adm.utils.render.*; import com.adm.utils.ui.animations.Easing; import com.adm.utils.ui.compose.*
import com.mojang.blaze3d.platform.InputConstants; import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier; import net.minecraft.util.FormattedCharSequence; import kotlin.math.roundToInt

@Composable fun animateFloatAsState(target: Float, durationMillis: Int = 150, easing: Easing = Easing.LINEAR): Animatable =
    remember { Animatable(target) }.also { SideEffect { it.animateTo(target, durationMillis, easing) } }
@Composable fun animateProgress(target: Boolean, durationMillis: Int = 150, easing: Easing = Easing.LINEAR) = animateFloatAsState(if (target) 1f else 0f, durationMillis, easing)
@Composable fun animateProgress(durationMillis: Int = 150, easing: Easing = Easing.LINEAR, target: () -> Boolean): Animatable {
    val cond = rememberUpdatedState(target); return remember { Following(Snapshot.withoutReadObservation(target), cond, durationMillis, easing) }
}
private class Following(startOn: Boolean, private val condition: State<() -> Boolean>, private val durationMillis: Int, private val easing: Easing) : Animatable(if (startOn) 1f else 0f) {
    override val value: Float get() { animateTo(if (condition.value()) 1f else 0f, durationMillis, easing); return super.value }
}
@Composable fun AnimatedVisibility(visible: Boolean, durationMillis: Int = 200, easing: Easing = Easing.EASE_IN_OUT, content: @Composable () -> Unit): UiNode? {
    val p = animateProgress(visible, durationMillis, easing); var lingering by remember { mutableStateOf(visible) }
    SideEffect { if (visible) lingering = true }; return if (!visible && !lingering) null else Unfold(p, { lingering = false }, content)
}
@Composable fun AnimatedVisibility(visible: () -> Boolean, durationMillis: Int = 200, easing: Easing = Easing.EASE_IN_OUT, content: @Composable () -> Unit): UiNode = Unfold(animateProgress(durationMillis, easing, visible), {}, content)
@Composable private fun Unfold(progress: Animatable, onFolded: () -> Unit, content: @Composable () -> Unit): UiNode =
    Column(content = content).apply { width { if (progress.value == 0f) 0 else width }; height { val s = progress.value; if (s == 0f && progress.target == 0f) onFolded(); (height * s).toInt() } }.clip { progress.value < 1f }

@Composable fun RenderableSetting<*>.SettingRow(height: Int = GuiTheme.SETTING_HEIGHT, trailing: @Composable (hovered: () -> Boolean) -> Unit = {}): UiNode {
    val pointer = remember { InteractionSource() }; val label = remember(shownName) { WrappedLabel(shownName) }; var room = GuiTheme.INNER_WIDTH
    return Box {
        val controls = Row(GuiTheme.PADDING) { trailing { pointer.hovered } }
        controls.offset({ GuiTheme.ROW_WIDTH - GuiTheme.PADDING - controls.width }, { ((controls.parent?.height ?: 0) - controls.height) / 2 })
    }.width(GuiTheme.ROW_WIDTH).height { val used = children.firstOrNull()?.width ?: 0; room = GuiTheme.INNER_WIDTH - if (used > 0) used + LABEL_GAP else 0; label.height(room, height) }
        .hoverable(pointer).tooltip(description).drawBehind { g -> label.draw(g, x + GuiTheme.PADDING, y, height, room) }
}

class WrappedLabel(private val text: String) {
    private var wrappedFor = -1; private var lines: List<String> = listOf(text)
    fun lines(room: Int): List<String> { if (room != wrappedFor) { wrappedFor = room; lines = wrapLabel(text, room) }; return lines }
    fun height(room: Int, min: Int): Int = maxOf(min, lines(room).size * 9 + 3)
    fun draw(graphics: GuiGraphicsExtractor, left: Int, top: Int, height: Int, room: Int, color: Int = Colors.WHITE.rgba) {
        val shown = lines(room); var lineY = top + (height - shown.size * 9 + 1) / 2; for (line in shown) { graphics.text(mc.font, line, left, lineY, color, false); lineY += 9 }
    }
}

fun wrapLabel(text: String, room: Int): List<String> {
    val font = mc.font; if (room <= 0 || font.width(text) <= room) return listOf(text)
    val lines = ArrayList<String>(2); var line = ""; var fresh = true
    for (word in text.split(' ')) { val joined = if (fresh) word else "$line $word"; if (fresh || font.width(joined) <= room) { line = joined; fresh = false } else { lines += line; line = carriedCodes(line) + word } }
    if (!fresh) lines += line; return lines
}

internal fun carriedCodes(line: String): String {
    var color = ""; val styles = StringBuilder(); var i = line.indexOf('§')
    while (i >= 0 && i + 1 < line.length) {
        when (val code = line[i + 1].lowercaseChar()) { in '0'..'9', in 'a'..'f' -> { color = "§$code"; styles.clear() }; in 'k'..'o' -> if ("§$code" !in styles) styles.append('§').append(code); 'r' -> { color = ""; styles.clear() } }
        i = line.indexOf('§', i + 2)
    }
    return color + styles
}

const val LABEL_GAP = 4
@Composable fun Gap(height: Int): UiNode = Box().height(height)
fun GuiGraphicsExtractor.textCentered(value: String, left: Int, top: Int, right: Int, bottom: Int, color: Int = Colors.WHITE.rgba) =
    text(mc.font, value, left + (right - left - mc.font.width(value)) / 2, top + (bottom - top - 8) / 2, color, false)

@Composable fun UiNode.tooltip(text: String): UiNode {
    if (text.isEmpty()) return this; val pointer = remember { InteractionSource() }; val dwell = animateProgress(600) { pointer.hovered }
    val bubble = remember(text) { Bubble(mc.font.split(Component.literal(text), 200)) }
    return hoverable(pointer).drawBehind {
        if (!pointer.hovered || dwell.value < 1f) return@drawBehind
        bubble.left = (right + 10).coerceIn(0, (ClickGUI.virtualWidth - bubble.width).coerceAtLeast(0))
        bubble.top = y.coerceIn(0, (ClickGUI.virtualHeight - bubble.height).coerceAtLeast(0)); Overlay.defer(bubble)
    }
}

private class Bubble(private val lines: List<FormattedCharSequence>) : (GuiGraphicsExtractor) -> Unit {
    val width = (lines.maxOfOrNull { mc.font.width(it) } ?: 0) + 16; val height = lines.size * mc.font.lineHeight + 16; var left = 0; var top = 0
    override fun invoke(graphics: GuiGraphicsExtractor) {
        graphics.roundedRectOutlined(left, top, left + width, top + height, GuiTheme.surface.rgba, GuiTheme.accent.fullHue(), 1.5f, GuiTheme.RADIUS)
        val step = mc.font.lineHeight; for (i in lines.indices) graphics.text(mc.font, lines[i], left + 8, top + 8 + i * step, Colors.WHITE.rgba, false)
    }
}

fun UiNode.outlined(corners: Corners, width: Float = 1f, fill: () -> Int = { GuiTheme.surface.rgba }) = drawBehind { g -> g.roundedRectOutlined(x, y, right, bottom, fill(), GuiTheme.accent.rgba, width, corners) }
fun UiNode.outlined(radius: Float = GuiTheme.RADIUS, width: Float = 1f, fill: () -> Int = { GuiTheme.surface.rgba }) = outlined(Corners(radius), width, fill)

@Composable fun Switch(checked: Boolean, onClick: (() -> Unit)? = null): UiNode {
    val pointer = remember { InteractionSource() }; val hover = animateProgress { pointer.hovered }; val on = animateProgress(checked, 200)
    return Box {
        Box().size(24, SWITCH_HEIGHT).outlined(SWITCH_CORNERS, 1.5f) { GuiTheme.surface.hoverTint(hover.value) }
        Canvas { g -> if (on.value > 0f) g.roundedRectClipped(x, y, right, bottom, x, y, x + (24 * on.value).roundToInt(), bottom, GuiTheme.accent.hoverTint(hover.value), SWITCH_CORNERS) }.size(24, SWITCH_HEIGHT)
        Canvas { g -> g.circle(x + SWITCH_HEIGHT / 2, y + SWITCH_HEIGHT / 2, KNOB_RADIUS, Colors.WHITE.rgba) }.size(SWITCH_HEIGHT).offset(x = { ((24 - SWITCH_HEIGHT) * on.value).roundToInt() })
    }.clickable(onClick = onClick).hoverable(pointer).scale { 1f - 0.06f * hover.value }
}

@Composable fun Button(text: String, width: Int, height: Int, onClick: () -> Unit): UiNode {
    val pointer = remember { InteractionSource() }; val hover = animateProgress { pointer.hovered }
    return Box().size(width, height).hoverable(pointer).clickable(onClick = onClick).scale { 1f - 0.06f * hover.value }
        .outlined { GuiTheme.surface.hoverTint(hover.value) }.drawBehind { g -> g.textCentered(text, x, y, right, bottom) }
}

@Composable fun Pill(text: () -> String, color: () -> Int = { Colors.WHITE.rgba }, onClick: (() -> Unit)? = null, onRightClick: (() -> Unit)? = null): UiNode {
    val pointer = remember { InteractionSource() }; val hover = animateProgress { pointer.hovered }
    return Canvas(size = { mc.font.width(text()) + GuiTheme.PADDING * 2 to 14 }) { g -> g.text(mc.font, text(), x + GuiTheme.PADDING, y + (height - 8) / 2, color(), false) }
        .clickable(onRightClick = onRightClick, onClick = onClick).hoverable(pointer).outlined { GuiTheme.surface.hoverTint(hover.value, 1.2f) }
}
@Composable fun Pill(text: String, onClick: (() -> Unit)? = null, onRightClick: (() -> Unit)? = null): UiNode = rememberUpdatedState(text).let { Pill({ it.value }, onClick = onClick, onRightClick = onRightClick) }

@Composable fun Icon(texture: Identifier, size: Int, hovered: (() -> Boolean)? = null, rotation: () -> Float = { 0f }, onRightClick: (() -> Unit)? = null, onClick: (() -> Unit)? = null): UiNode {
    val pointer = remember { InteractionSource() }; val hover = animateProgress { hovered?.invoke() ?: pointer.hovered }; val half = size / 2f
    return Canvas { g -> val p = g.pose(); p.pushMatrix(); p.translate(x + half, y + half); p.scale(1f + 0.15f * hover.value); p.rotate(rotation()); p.translate(-half, -half); g.roundedTexture(0, 0, size, size, texture); p.popMatrix() }
        .clickable(onRightClick = onRightClick, onClick = onClick).size(size).hoverable(pointer)
}

@Composable fun TextBox(value: String, onValueChange: (String) -> Unit, placeholder: String = "", maxLength: Int = 32, centered: Boolean = false, radius: Float = GuiTheme.RADIUS, filter: (String) -> String = { it }, focusRequester: FocusRequester? = null): UiNode {
    var typing by remember { mutableStateOf(false) }
    return TextInput(value, onValueChange, maxLength, centered, filter, focusRequester, onFocusChanged = { typing = it }).outlined(radius).drawBehind { g ->
        if (placeholder.isNotEmpty() && value.isEmpty() && !typing) g.text(mc.font, placeholder, if (centered) x + width / 2 - mc.font.width(placeholder) / 2 else x + 4, y + (height - 8) / 2, Colors.MINECRAFT_GRAY.rgba, false)
    }
}

@Composable fun ModuleView(module: Module) {
    val rows = remember { module.settings.values.filterIsInstance<RenderableSetting<*>>() }; var open by remember { mutableStateOf(false) }
    AnimatedVisibility({ module.name.contains(ClickGUI.searchString, ignoreCase = true) }, durationMillis = 150) {
        val pointer = remember { InteractionSource() }; val on = animateProgress(module.enabled); val hover = animateProgress { pointer.hovered }
        Box().size(GuiTheme.ROW_WIDTH, GuiTheme.MODULE_HEIGHT).hoverable(pointer).tooltip(module.description).clickable(onRightClick = { if (rows.isNotEmpty()) open = !open }) { module.toggle() }
            .drawBehind { g ->
                val bg = GuiTheme.background; val ac = GuiTheme.accent; val lit = on.value; var fill = blend(bg.rgba, ac.rgba, lit)
                if (hover.value > 0f) fill = blend(fill, blend(bg.lighter(1.4f), ac.dimmer(0.8f), lit), hover.value)
                g.fill(x, y, right, bottom, fill); g.textCentered(module.name, x, y, right, bottom)
            }
        AnimatedVisibility(open, durationMillis = 250) { for (row in rows) AnimatedVisibility(row.isVisible) { row.Content() } }
    }
}

@Composable fun Panel(category: Category, onPress: () -> Unit) {
    val place = remember { ClickGUIModule.panelSetting.getOrPut(category.name) { ClickGUIModule.PanelData(0, 0) } }
    val members = remember { ModuleManager.modulesByCategory[category]?.sortedByDescending { mc.font.width(it.name) }.orEmpty() }
    val scroll = remember(ClickGUI.searchString) { ScrollState() }
    Column {
        PanelHeader(category, place) { place.extended = !place.extended; scroll.offset = 0 }
        AnimatedVisibility({ place.extended }) {
            Box { Column { for (module in members) key(module) { ModuleView(module) } }.offset(y = { scroll.offset }) }.width(GuiTheme.ROW_WIDTH).height { scroll.maxScroll = height - 72; (height + scroll.offset).coerceAtLeast(0) }.clip()
        }
        Box().size(GuiTheme.ROW_WIDTH, GuiTheme.CAP).drawBehind { g -> g.roundedRect(x, y, right, bottom, (if (place.extended && members.lastOrNull()?.enabled == true) GuiTheme.accent else GuiTheme.background).rgba, FOOT) }
    }.width(GuiTheme.ROW_WIDTH).offset({ place.x.coerceIn(0, rightmost()) }, { place.y.coerceIn(0, lowest()) }).onPress(onPress).onScroll { amount -> place.extended.also { if (it) scroll.by(amount) } }
        .drawBehind { g -> g.roundedShadow(x, y, right, bottom, GuiTheme.shadow.rgba, GuiTheme.PANEL_BLUR, WHOLE) }
}

@Composable private fun PanelHeader(category: Category, place: ClickGUIModule.PanelData, onToggle: () -> Unit) {
    var heldX by remember { mutableIntStateOf(0) }; var heldY by remember { mutableIntStateOf(0) }; val title = remember(category) { "§l${category.name}" }
    Box().size(GuiTheme.ROW_WIDTH, GuiTheme.ROW_HEIGHT)
        .pointerInput(onDrag = { e -> if (e.button() == InputConstants.MOUSE_BUTTON_LEFT) { place.x = (e.x().toInt() - heldX).coerceIn(0, rightmost()); place.y = (e.y().toInt() - heldY).coerceIn(0, lowest()) } }) { e ->
            when (e.button()) { InputConstants.MOUSE_BUTTON_RIGHT -> { onToggle(); true }; InputConstants.MOUSE_BUTTON_LEFT -> { heldX = e.x().toInt() - x; heldY = e.y().toInt() - y; true }; else -> false }
        }.drawBehind { g -> g.roundedRect(x, y, right, bottom, GuiTheme.background.rgba, HEAD); g.textCentered(title, x, y, right, bottom) }
}

private fun rightmost() = (ClickGUI.virtualWidth - GuiTheme.ROW_WIDTH).coerceAtLeast(0); private fun lowest() = (ClickGUI.virtualHeight - GuiTheme.ROW_HEIGHT).coerceAtLeast(0)
const val SWITCH_HEIGHT = 13; private const val KNOB_RADIUS = SWITCH_HEIGHT / 2f - 2.5f
private val SWITCH_CORNERS = Corners(SWITCH_HEIGHT / 2f); private val WHOLE = Corners(GuiTheme.RADIUS); private val HEAD = Corners.top(GuiTheme.RADIUS); private val FOOT = Corners.bottom(GuiTheme.RADIUS)
