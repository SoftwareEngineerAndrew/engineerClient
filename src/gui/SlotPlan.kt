package com.engineerclient.gui

import com.adm.events.GuiEvent
import com.adm.events.core.EventBus
import com.adm.utils.render.roundedOutline
import io.github.aeterna.ComponentVersionHolder
import io.github.aeterna.gui.HudWaveStats
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

// Per-slot decoration plan for open container screens. Decorations (fills, outlines, hide-and-redraw, count text) are
// computed per slot only when that slot's stack changes (identity, count, component version) or a provider's epoch
// changes (module settings / state), and replayed every frame as precomputed fills, with no per-slot EventBus dispatch.
// Listeners that genuinely draw per frame (Terminal Solver's hover outline / melody bar) stay on GuiEvent.RenderSlot,
// which is still posted per slot, but only while such a listener is subscribed (compat path).
object SlotPlan {
    interface Provider {
        val name: String

        // Read once per frame; any change replans every slot (lazily, as each is drawn). Must be allocation-free.
        fun epoch(screen: AbstractContainerScreen<*>): Long

        // Called only when the slot's plan is stale. Append ops to out.
        fun decorate(screen: AbstractContainerScreen<*>, slot: Slot, stack: ItemStack, out: Deco)
    }

    const val OP_FILL = 0
    const val OP_OUTLINE = 1
    const val OP_ITEM = 2
    // [code, xBits, yBits, scaleBits, objIndex, argb]: text (String or FormattedCharSequence) at a slot-relative float
    // position, scaled, with shadow
    const val OP_TEXT = 3
    // [code, x0, y0, -, objIndex, argb]: 16x16 texture (Identifier), tinted
    const val OP_BLIT = 4
    private const val OP_INTS = 6

    class Deco {
        // HEAD ops (before vanilla's slot body) and TAIL ops (after it); each op = [code, x0, y0, x1, y1, argb] slot-relative
        var head = IntArray(OP_INTS * 4)
        var headCount = 0
        var tail = IntArray(OP_INTS * 4)
        var tailCount = 0
        // skip vanilla's slot body (item + decorations)
        var hide = false
        // count text override (PetDisplay candy) when vanilla shows none; null = vanilla
        var countText: String? = null
        // texts / textures referenced by OP_TEXT / OP_BLIT
        internal var objs = arrayOfNulls<Any>(4)
        internal var objCount = 0

        internal var stack: ItemStack? = null
        internal var count = 0
        internal var compVersion = 0
        internal var epoch = Long.MIN_VALUE
        internal var screen: Any? = null

        fun fill(x0: Int, y0: Int, x1: Int, y1: Int, argb: Int) = add(OP_FILL, x0, y0, x1, y1, argb, false)
        fun fillOver(x0: Int, y0: Int, x1: Int, y1: Int, argb: Int) = add(OP_FILL, x0, y0, x1, y1, argb, true)
        fun outline(argb: Int) = add(OP_OUTLINE, 0, 0, 16, 16, argb, false)
        fun itemNoDecorations() = add(OP_ITEM, 0, 0, 16, 16, 0, false)
        // text after vanilla's slot body (over the item); text = String or FormattedCharSequence
        fun textOver(text: Any, x: Float, y: Float, scale: Float, argb: Int) =
            add(OP_TEXT, x.toRawBits(), y.toRawBits(), scale.toRawBits(), obj(text), argb, true)
        // 16x16 texture behind the item
        fun blit(texture: net.minecraft.resources.Identifier, argb: Int) = add(OP_BLIT, 0, 0, 0, obj(texture), argb, false)

        private fun obj(o: Any): Int {
            if (objCount == objs.size) objs = objs.copyOf(objs.size * 2)
            objs[objCount] = o
            return objCount++
        }

        private fun add(op: Int, x0: Int, y0: Int, x1: Int, y1: Int, argb: Int, atTail: Boolean) {
            if (atTail) {
                if ((tailCount + 1) * OP_INTS > tail.size) tail = tail.copyOf(tail.size * 2)
                put(tail, tailCount++, op, x0, y0, x1, y1, argb)
            } else {
                if ((headCount + 1) * OP_INTS > head.size) head = head.copyOf(head.size * 2)
                put(head, headCount++, op, x0, y0, x1, y1, argb)
            }
        }

        private fun put(a: IntArray, i: Int, op: Int, x0: Int, y0: Int, x1: Int, y1: Int, argb: Int) {
            val o = i * OP_INTS
            a[o] = op; a[o + 1] = x0; a[o + 2] = y0; a[o + 3] = x1; a[o + 4] = y1; a[o + 5] = argb
        }

        internal fun clear() {
            headCount = 0
            tailCount = 0
            hide = false
            countText = null
            for (i in 0 until objCount) objs[i] = null
            objCount = 0
        }
    }

    private val providers = ArrayList<Provider>()
    private var entries = arrayOfNulls<Deco>(96)
    private var frameScreen: Any? = null
    private var frameEpoch = Long.MIN_VALUE

    // slot currently being drawn (set at extractSlot HEAD): TerminalNumberMixin's count redirect reads it instead of its
    // own HEAD inject
    @JvmStatic
    var currentSlot: Slot? = null
        private set

    fun register(provider: Provider) {
        providers += provider
        frameEpoch = Long.MIN_VALUE
    }

    // AbstractContainerScreen.extractRenderState HEAD, once per frame
    @JvmStatic
    fun beginFrame(screen: Screen) {
        val s = screen as? AbstractContainerScreen<*> ?: return
        var e = 0x51_7C_C1_B7_27_22_0A_95L xor System.identityHashCode(s).toLong()
        e = (e xor System.identityHashCode(s.menu).toLong()) * 0x100000001B3L
        for (i in providers.indices) {
            val pe = try { providers[i].epoch(s) } catch (_: RuntimeException) { i.toLong() }
            e = (e xor pe) * 0x100000001B3L
        }
        if (e != frameEpoch || s !== frameScreen) {
            frameEpoch = e
            frameScreen = s
            HudWaveStats.inc(HudWaveStats.SLOT_PLAN_REBUILDS)
        }
    }

    private fun componentVersion(stack: ItemStack): Int =
        (stack.components as? ComponentVersionHolder)?.`aeterna$componentVersion`() ?: -1

    private fun entry(index: Int): Deco {
        if (index >= entries.size) entries = entries.copyOf(maxOf(index + 1, entries.size * 2))
        return entries[index] ?: Deco().also { entries[index] = it }
    }

    // extractSlot HEAD. Returns true when vanilla's slot body must be skipped.
    @JvmStatic
    fun beginSlot(screen: Screen, graphics: GuiGraphicsExtractor, slot: Slot): Boolean {
        currentSlot = slot
        var cancel = false
        val s = screen as? AbstractContainerScreen<*>
        if (s != null && providers.isNotEmpty()) {
            val d = plan(s, slot)
            if (d != null) {
                emit(graphics, slot, d.head, d.headCount, d.objs)
                cancel = d.hide
                HudWaveStats.inc(HudWaveStats.SLOT_PLANNED_DRAWS)
            }
        }
        // compat: per-frame listeners (Terminal Solver) still get the event, only while one is subscribed
        if (EventBus.hasListeners(GuiEvent.RenderSlot::class.java)) {
            HudWaveStats.inc(HudWaveStats.SLOT_COMPAT_POSTS)
            if (GuiEvent.RenderSlot(screen, graphics, slot).postAndCatch()) cancel = true
        }
        return cancel
    }

    // extractSlot TAIL (only reached when not cancelled)
    @JvmStatic
    fun endSlot(graphics: GuiGraphicsExtractor, slot: Slot) {
        val d = entries.getOrNull(slot.index) ?: return
        if (d.screen !== frameScreen || d.stack !== slot.item) return
        emit(graphics, slot, d.tail, d.tailCount, d.objs)
    }

    // plan count text for the slot being drawn (null = vanilla text)
    @JvmStatic
    fun countText(slot: Slot, vanilla: String?): String? {
        if (vanilla != null) return vanilla
        val d = entries.getOrNull(slot.index) ?: return null
        if (d.screen !== frameScreen || d.stack !== slot.item) return null
        return d.countText
    }

    @JvmStatic
    fun hasPlan(slot: Slot): Boolean {
        val d = entries.getOrNull(slot.index) ?: return false
        return d.screen === frameScreen && d.stack === slot.item
    }

    private fun plan(screen: AbstractContainerScreen<*>, slot: Slot): Deco? {
        val index = slot.index
        if (index < 0) return null
        val d = entry(index)
        val stack = slot.item
        val cv = componentVersion(stack)
        // toggle off = replan every frame (same per-frame work as the old listeners, minus the event bus)
        val fresh = HudWaveStats.slotPlan && d.screen === screen && d.epoch == frameEpoch && d.stack === stack &&
            d.count == stack.count && d.compVersion == cv && (cv >= 0 || stack.isEmpty)
        if (!fresh) {
            d.clear()
            d.screen = screen
            d.epoch = frameEpoch
            d.stack = stack
            d.count = stack.count
            d.compVersion = cv
            for (i in providers.indices) {
                val p = providers[i]
                try { p.decorate(screen, slot, stack, d) } catch (_: RuntimeException) {}
            }
            HudWaveStats.inc(HudWaveStats.SLOT_ENTRY_RECOMPUTES)
        }
        return d
    }

    private fun emit(g: GuiGraphicsExtractor, slot: Slot, ops: IntArray, count: Int, objs: Array<Any?>) {
        val x = slot.x
        val y = slot.y
        for (i in 0 until count) {
            val o = i * OP_INTS
            when (ops[o]) {
                OP_FILL -> g.fill(x + ops[o + 1], y + ops[o + 2], x + ops[o + 3], y + ops[o + 4], ops[o + 5])
                OP_OUTLINE -> g.roundedOutline(x + ops[o + 1], y + ops[o + 2], x + ops[o + 3], y + ops[o + 4], ops[o + 5], 1f)
                OP_ITEM -> g.fakeItem(slot.item, x, y)
                OP_TEXT -> text(g, objs[ops[o + 4]], x + Float.fromBits(ops[o + 1]), y + Float.fromBits(ops[o + 2]), Float.fromBits(ops[o + 3]), ops[o + 5])
                OP_BLIT -> (objs[ops[o + 4]] as? net.minecraft.resources.Identifier)?.let {
                    g.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, it, x + ops[o + 1], y + ops[o + 2], 0f, 0f, 16, 16, 16, 16, ops[o + 5])
                }
            }
        }
    }

    private fun text(g: GuiGraphicsExtractor, t: Any?, x: Float, y: Float, scale: Float, argb: Int) {
        val font = net.minecraft.client.Minecraft.getInstance().font
        val pose = g.pose()
        pose.pushMatrix()
        pose.translate(x, y)
        if (scale != 1f) pose.scale(scale)
        when (t) {
            is String -> g.text(font, t, 0, 0, argb, true)
            is net.minecraft.util.FormattedCharSequence -> g.text(font, t, 0, 0, argb, true)
        }
        pose.popMatrix()
    }

    internal fun resetForTest() {
        providers.clear()
        entries = arrayOfNulls(96)
        frameScreen = null
        frameEpoch = Long.MIN_VALUE
    }
}
