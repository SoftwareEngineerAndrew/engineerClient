package com.adm.utils.ui.compose

import androidx.compose.runtime.*; import androidx.compose.runtime.snapshots.Snapshot
import com.adm.AdmMod.mc; import com.adm.utils.Colors; import com.adm.utils.render.pushPixelSnap; import com.adm.utils.render.scissored; import com.adm.utils.ui.animations.Easing
import com.mojang.blaze3d.platform.InputConstants; import kotlinx.coroutines.*
import net.minecraft.client.Minecraft; import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.client.gui.components.EditBox; import net.minecraft.client.input.*; import net.minecraft.network.chat.Component
import java.lang.Runnable; import java.util.concurrent.ConcurrentLinkedQueue; import kotlin.coroutines.CoroutineContext; import kotlin.math.sign

internal object Motion { var frameNanos = 0L; var settling = false }
open class Animatable(initial: Float) {
    var target = initial; private set; private var from = initial; private var start = 0L; private var duration = 0L; private var easing = Easing.LINEAR
    open val value: Float get() = current()
    private fun current(): Float { val e = Motion.frameNanos - start; return if (e >= duration) target else from + (target - from) * easing.at(e.toFloat() / duration) }
    fun snapTo(target: Float) { this.target = target; duration = 0L }
    fun animateTo(target: Float, durationMillis: Int, easing: Easing = Easing.LINEAR) { if (target == this.target) return; if (Motion.settling) return snapTo(target); from = current(); this.target = target; this.easing = easing; start = Motion.frameNanos; duration = durationMillis * 1_000_000L }
}
class ScrollState(private val step: Int = 16) {
    var maxScroll = 0; private var value = 0
    var offset: Int get() = value.coerceIn(-maxScroll.coerceAtLeast(0), 0); set(new) { value = new.coerceIn(-maxScroll.coerceAtLeast(0), 0) }
    fun by(amount: Double) { offset += (amount.sign * step).toInt() }
}

typealias Draw = UiNode.(graphics: GuiGraphicsExtractor) -> Unit
interface MeasurePolicy { fun measure(node: UiNode); fun place(node: UiNode) }

class UiNode {
    var parent: UiNode? = null; internal set; val children = ArrayList<UiNode>(0)
    var x = 0; internal set; var y = 0; internal set; var width = 0; var height = 0; val right: Int get() = x + width; val bottom: Int get() = y + height
    var policy: MeasurePolicy = BoxPolicy; var content: Draw? = null; var widthOf: (UiNode.() -> Int)? = null; var heightOf: (UiNode.() -> Int)? = null
    var clipWhen: (UiNode.() -> Boolean)? = null; var inertWhen: (() -> Boolean)? = null; var offsetX: (() -> Int)? = null; var offsetY: (() -> Int)? = null; var scale: (() -> Float)? = null
    val layers = ArrayList<Draw>(0); val hoverSources = ArrayList<InteractionSource>(0); var onPress: (() -> Unit)? = null; var pointer: PointerInput? = null
    var onScroll: (UiNode.(amount: Double) -> Boolean)? = null; var onKey: (UiNode.(event: KeyEvent) -> Boolean)? = null; var onChar: (UiNode.(event: CharacterEvent) -> Boolean)? = null
    var onFocusChanged: ((focused: Boolean) -> Unit)? = null; var tag: Any? = null

    fun reset() { widthOf = null; heightOf = null; clipWhen = null; inertWhen = null; offsetX = null; offsetY = null; scale = null; layers.clear(); hoverSources.clear(); onPress = null; pointer = null; onScroll = null; onKey = null; onChar = null; onFocusChanged = null; tag = null }
    fun measure() { policy.measure(this); widthOf?.let { width = it(this) }; heightOf?.let { height = it(this) } }
    fun place(x: Int, y: Int) { this.x = x + (offsetX?.invoke() ?: 0); this.y = y + (offsetY?.invoke() ?: 0); policy.place(this) }
    fun render(graphics: GuiGraphicsExtractor, parentPointerInside: Boolean) {
        if (width <= 0 || height <= 0) return; val pointerInside = parentPointerInside && inertWhen?.invoke() != true; val over = pointerInside && Pointer.isOver(x, y, width, height)
        for (i in hoverSources.indices) hoverSources[i].hovered = over
        val snapped = graphics.pushPixelSnap(x, y, width, height); val factor = scale?.invoke() ?: 1f
        if (factor != 1f) { val px = x + width / 2f; val py = y + height / 2f; graphics.pose().apply { pushMatrix(); translate(px, py); scale(factor, factor); translate(-px, -py) } }
        if (clips) graphics.scissored(x, y, right, bottom) { draw(graphics, over) } else draw(graphics, pointerInside)
        if (factor != 1f) graphics.pose().popMatrix(); if (snapped) graphics.pose().popMatrix()
    }
    private val clips: Boolean get() = clipWhen?.invoke(this) == true
    private fun draw(graphics: GuiGraphicsExtractor, pointerInside: Boolean) { for (i in layers.indices) layers[i](graphics); content?.invoke(this, graphics); val clipped = clips; forEachChild { c -> if (!clipped || (c.y < bottom && c.bottom > y)) c.render(graphics, pointerInside) } }
    fun pick(pointX: Double, pointY: Double): UiNode? {
        if (width <= 0 || height <= 0) return null; val inside = pointX >= x && pointX < right && pointY >= y && pointY < bottom; if (clips && !inside) return null
        for (i in children.indices.reversed()) children[i].pick(pointX, pointY)?.let { return it }; return if (inside) this else null
    }
    internal inline fun forEachChild(action: (UiNode) -> Unit) { for (i in children.indices) action(children[i]) }
}

class PointerInput(val onPress: UiNode.(event: MouseButtonEvent) -> Boolean, val onDrag: (UiNode.(event: MouseButtonEvent) -> Unit)?, val onRelease: (UiNode.(event: MouseButtonEvent) -> Unit)?)
object Pointer { var x = 0; internal set; var y = 0; internal set; var doubleClick = false; internal set; fun isOver(x: Int, y: Int, width: Int, height: Int) = this.x in x until (x + width) && this.y in y until (y + height) }

fun UiNode.size(w: Int, h: Int) = width(w).height(h); fun UiNode.size(size: Int) = size(size, size)
fun UiNode.width(w: Int) = apply { widthOf = { w } }; fun UiNode.height(h: Int) = apply { heightOf = { h } }
fun UiNode.width(compute: UiNode.() -> Int) = apply { widthOf = compute }; fun UiNode.height(compute: UiNode.() -> Int) = apply { heightOf = compute }
fun UiNode.clip(enabled: UiNode.() -> Boolean = { true }) = apply { clipWhen = enabled }; fun UiNode.inert(inert: () -> Boolean) = apply { inertWhen = inert }
fun UiNode.offset(x: () -> Int = { 0 }, y: () -> Int = { 0 }) = apply { offsetX = x; offsetY = y }; fun UiNode.at(x: Int, y: Int) = offset({ x }, { y })
fun UiNode.scale(factor: () -> Float) = apply { scale = factor }; fun UiNode.drawBehind(draw: Draw) = apply { layers += draw }
fun UiNode.hoverable(source: InteractionSource) = apply { hoverSources += source }; fun UiNode.tag(value: Any) = apply { tag = value }; fun UiNode.onPress(action: () -> Unit) = apply { onPress = action }
fun UiNode.pointerInput(onDrag: (UiNode.(event: MouseButtonEvent) -> Unit)? = null, onRelease: (UiNode.(event: MouseButtonEvent) -> Unit)? = null, onPress: UiNode.(event: MouseButtonEvent) -> Boolean) = apply { pointer = PointerInput(onPress, onDrag, onRelease) }
fun UiNode.clickable(onRightClick: (() -> Unit)? = null, onClick: (() -> Unit)? = null): UiNode = if (onClick == null && onRightClick == null) this else pointerInput { e ->
    when (e.button()) { InputConstants.MOUSE_BUTTON_LEFT -> onClick?.invoke() ?: return@pointerInput false; InputConstants.MOUSE_BUTTON_RIGHT -> onRightClick?.invoke() ?: return@pointerInput false; else -> return@pointerInput false }; true
}
fun UiNode.onScroll(handler: UiNode.(amount: Double) -> Boolean) = apply { onScroll = handler }; fun UiNode.onKey(handler: UiNode.(event: KeyEvent) -> Boolean) = apply { onKey = handler }
fun UiNode.onChar(handler: UiNode.(event: CharacterEvent) -> Boolean) = apply { onChar = handler }; fun UiNode.onFocusChanged(handler: (focused: Boolean) -> Unit) = apply { onFocusChanged = handler }
fun UiNode.focusRequester(requester: FocusRequester) = apply { requester.node = this }

@Composable private fun Layout(policy: MeasurePolicy, content: Draw? = null, children: @Composable () -> Unit = {}): UiNode {
    val node = remember { UiNode() }; node.reset(); node.policy = policy; node.content = content; ComposeNode<UiNode, Applier<UiNode>>(factory = { node }, update = {}, content = children); return node
}
@Composable fun Box(content: @Composable () -> Unit = {}): UiNode = Layout(BoxPolicy, children = content)
@Composable fun Column(spacing: Int = 0, content: @Composable () -> Unit): UiNode = Layout(remember(spacing) { LinearPolicy(true, spacing) }, children = content)
@Composable fun Row(spacing: Int = 0, content: @Composable () -> Unit): UiNode = Layout(remember(spacing) { LinearPolicy(false, spacing) }, children = content)
@Composable fun Canvas(draw: Draw): UiNode = Layout(BoxPolicy, draw)
@Composable fun Canvas(size: () -> Pair<Int, Int>, draw: Draw): UiNode = Canvas(draw).width { size().first }.height { size().second }
val LocalTextShadow = staticCompositionLocalOf { false }
@Composable fun Text(text: () -> String, color: () -> Int = { Colors.WHITE.rgba }, shadow: Boolean = LocalTextShadow.current): UiNode = Canvas(size = { mc.font.width(text()) to 8 }) { g -> g.text(mc.font, text(), x, y, color(), shadow) }

@Composable fun TextInput(value: String, onValueChange: (String) -> Unit, maxLength: Int = 32, centered: Boolean = false, filter: (String) -> String = { it }, focusRequester: FocusRequester? = null, onFocusChanged: (Boolean) -> Unit = {}): UiNode {
    val onChange = rememberUpdatedState(onValueChange); val onFocus = rememberUpdatedState(onFocusChanged); val inserted = rememberUpdatedState(filter)
    val box = remember { object : EditBox(mc.font, 0, 0, 200, 8, Component.empty()) { override fun insertText(text: String) = super.insertText(inserted.value(text)) }.apply { isBordered = false; setTextShadow(false); setTextColor(Colors.WHITE.rgba); this.value = value; setResponder { onChange.value(it) } } }
    box.setMaxLength(maxLength); box.setCentered(centered); SideEffect { if (!box.isFocused && box.value != value) box.value = value; focusRequester?.onRequest = { box.moveCursorToStart(false); box.moveCursorToEnd(true) } }
    val node = Canvas { g -> box.x = x + 4; box.y = y + (height - 8) / 2; box.width = width - 8; box.extractRenderState(g, Pointer.x, Pointer.y, 0f) }
        .height(8).pointerInput(onDrag = { e -> box.mouseDragged(e, 0.0, 0.0) }) { e -> (e.button() == InputConstants.MOUSE_BUTTON_LEFT).also { if (it) box.onClick(e, Pointer.doubleClick) } }
        .onKey { box.keyPressed(it) }.onChar { box.charTyped(it) }.onFocusChanged { box.isFocused = it; onFocus.value(it) }
    if (focusRequester != null) node.focusRequester(focusRequester); return node
}

internal object BoxPolicy : MeasurePolicy {
    override fun measure(node: UiNode) { var w = 0; var h = 0; node.forEachChild { it.measure(); w = maxOf(w, it.width); h = maxOf(h, it.height) }; node.width = w; node.height = h }
    override fun place(node: UiNode) { node.forEachChild { it.place(node.x, node.y) } }
}
private class LinearPolicy(private val vertical: Boolean, private val spacing: Int = 0) : MeasurePolicy {
    override fun measure(node: UiNode) { var main = 0; var cross = 0; node.forEachChild { c -> c.measure(); val cm = if (vertical) c.height else c.width; val cc = if (vertical) c.width else c.height; if (cm > 0) { if (main > 0) main += spacing; main += cm; cross = maxOf(cross, cc) } }; node.width = if (vertical) cross else main; node.height = if (vertical) main else cross }
    override fun place(node: UiNode) { var pos = if (vertical) node.y else node.x; node.forEachChild { c -> if (vertical) c.place(node.x, pos) else c.place(pos, node.y); val cm = if (vertical) c.height else c.width; if (cm > 0) pos += cm + spacing } }
}

class UiHost(content: @Composable () -> Unit) {
    private val root = UiNode(); private val tasks = ConcurrentLinkedQueue<Runnable>(); private val clock = BroadcastFrameClock()
    private val scope = CoroutineScope(RenderThread() + clock); private val recomposer = Recomposer(scope.coroutineContext); private val composition = Composition(UiApplier(root, ::onRemoved), recomposer)
    private var focused: UiNode? = null; private var pressed: UiNode? = null; private var settling = true; val dismissListeners = ArrayList<() -> Unit>()
    init { composing++; try { scope.launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }; composition.setContent { CompositionLocalProvider(LocalHost provides this, content = content) } } finally { composing-- } }

    fun render(graphics: GuiGraphicsExtractor, width: Int, height: Int, mouseX: Int, mouseY: Int) {
        Motion.frameNanos = System.nanoTime(); Motion.settling = settling; composing++
        try { Snapshot.sendApplyNotifications(); drain(); if (clock.hasAwaiters) { clock.sendFrame(Motion.frameNanos); drain() } } finally { composing-- }
        Pointer.x = mouseX; Pointer.y = mouseY; root.measure(); root.width = width; root.height = height; root.place(0, 0); root.render(graphics, true); Overlay.flush(graphics); Motion.settling = false; settling = false
    }
    fun dispose() { composition.dispose(); recomposer.cancel(); scope.cancel() }; fun settle() { settling = true }
    fun click(event: MouseButtonEvent, doubleClick: Boolean): Boolean { val t = root.pick(event.x(), event.y()); ancestry(t) { it.onPress?.invoke(); false }; Pointer.doubleClick = doubleClick; val h = ancestry(t) { it.pointer?.onPress?.invoke(it, event) == true } ?: return false; pressed = h; setFocused(h); return true }
    fun drag(event: MouseButtonEvent) = pressed?.let { it.pointer?.onDrag?.invoke(it, event); true } ?: false
    fun release(event: MouseButtonEvent) = pressed?.let { pressed = null; it.pointer?.onRelease?.invoke(it, event); true } ?: false
    fun scroll(mouseX: Double, mouseY: Double, amount: Double) = ancestry(root.pick(mouseX, mouseY)) { it.onScroll?.invoke(it, amount) == true } != null
    fun key(event: KeyEvent) = ancestry(focused) { it.onKey?.invoke(it, event) == true } != null
    fun char(event: CharacterEvent) = ancestry(focused) { it.onChar?.invoke(it, event) == true } != null
    fun focus(requester: FocusRequester) { setFocused(requester.node); requester.onRequest?.invoke() }
    fun dismiss() { pressed = null; setFocused(null); for (listener in dismissListeners.toList()) listener() }
    private fun onRemoved(node: UiNode) { if (focused?.let { ancestry(it) { a -> a === node } != null } == true) setFocused(null); if (pressed?.let { ancestry(it) { a -> a === node } != null } == true) pressed = null }
    private fun setFocused(node: UiNode?) { if (focused === node) return; focused?.onFocusChanged?.invoke(false); focused = node; node?.onFocusChanged?.invoke(true); val input = Minecraft.getInstance().textInputManager(); if (node?.onChar != null) input.startTextInput(this) else input.stopTextInput(this) }
    private inline fun ancestry(from: UiNode?, predicate: (UiNode) -> Boolean): UiNode? { var n = from; while (n != null) { if (predicate(n)) return n; n = n.parent }; return null }
    private fun drain() { while (true) (tasks.poll() ?: return).run() }
    companion object { @JvmField var composing = 0 }
    private inner class RenderThread : CoroutineDispatcher() { override fun dispatch(context: CoroutineContext, block: Runnable) { tasks += block } }
}

val LocalHost = staticCompositionLocalOf<UiHost> { error("No UiHost") }
@Composable fun OnDismiss(action: () -> Unit) { val host = LocalHost.current; val current by rememberUpdatedState(action); DisposableEffect(host) { val l = { current() }; host.dismissListeners += l; onDispose { host.dismissListeners -= l } } }
object Overlay { private val queue = ArrayList<(GuiGraphicsExtractor) -> Unit>(); fun defer(draw: (GuiGraphicsExtractor) -> Unit) { queue += draw }; fun flush(graphics: GuiGraphicsExtractor) { try { for (i in queue.indices) queue[i](graphics) } finally { queue.clear() } } }
class InteractionSource { var hovered by mutableStateOf(false); internal set }
class FocusRequester { var node: UiNode? = null; var onRequest: (() -> Unit)? = null }

private class UiApplier(root: UiNode, private val onRemoved: (UiNode) -> Unit) : AbstractApplier<UiNode>(root) {
    override fun insertTopDown(index: Int, instance: UiNode) = Unit
    override fun insertBottomUp(index: Int, instance: UiNode) { instance.parent = current; current.children.add(index, instance) }
    override fun remove(index: Int, count: Int) { for (i in index until index + count) onRemoved(current.children[i]); current.children.subList(index, index + count).clear() }
    override fun move(from: Int, to: Int, count: Int) { val ch = current.children; val moved = ch.subList(from, from + count).toList(); ch.subList(from, from + count).clear(); ch.addAll(if (from > to) to else to - count, moved) }
    override fun onClear() = root.children.clear()
}
