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
// computed per slot and per provider only when that slot's stack changes (identity, count, component version) or that
// provider's epoch changes (module settings / state), and replayed every frame as precomputed fills, with no per-slot
// EventBus dispatch. Providers' ops are replayed in registration order (same order as one combined plan).
// Listeners that genuinely draw per frame (Terminal Solver's hover outline / melody bar) stay on GuiEvent.RenderSlot,
// which is still posted per slot, but only while such a listener is subscribed (compat path).
object SlotPlan {
    interface Provider {
        val name: String

        // Read once per frame; a change replans this provider's ops on every slot (lazily, as each is drawn; every provider
        // when GUI Engine > Per-Provider Slot Plans is off). Must be allocation-free.
        fun epoch(screen: AbstractContainerScreen<*>): Long

        // Called only when the slot's plan is stale. Append ops to out (write-only: out holds only this provider's ops).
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

        // provider epoch this Deco was planned at; slot-level staleness (stack / count / components) lives on SlotEntry
        internal var stack: ItemStack? = null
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
    // per slot: one Deco per provider
    private var entries = arrayOfNulls<SlotEntry>(96)
    private var frameScreen: Any? = null
    // screen identity + menu identity (+ every provider epoch when per-provider planning is off = previous behaviour)
    private var frameEpoch = Long.MIN_VALUE
    private var providerEpochs = LongArray(0)
    private val shadowScratch = Deco()
    private var shadowLogs = 0

    internal class SlotEntry {
        var decos = arrayOfNulls<Deco>(0)
        var stack: ItemStack? = null
        var count = 0
        var compVersion = 0
        var epoch = Long.MIN_VALUE
        var screen: Any? = null
        var hide = false
        var countText: String? = null

        fun deco(i: Int): Deco {
            if (i >= decos.size) decos = decos.copyOf(i + 1)
            return decos[i] ?: Deco().also { decos[i] = it }
        }

        fun release() {
            stack = null
            screen = null
            countText = null
            for (d in decos) d?.let { it.clear(); it.stack = null; it.screen = null; it.epoch = Long.MIN_VALUE }
        }
    }

    // slot currently being drawn (set at extractSlot HEAD): TerminalNumberMixin's count redirect reads it instead of its
    // own HEAD inject
    @JvmStatic
    var currentSlot: Slot? = null
        private set

    init {
        // the screen holds menu -> LocalPlayer -> ClientLevel
        try {
            net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
                if (screen is AbstractContainerScreen<*>) {
                    net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.remove(screen).register { s -> releaseScreen(s) }
                }
            }
        } catch (t: Throwable) {
            io.github.aeterna.Aeterna.LOG.warn("[GUI][SLOT_PLAN] screen-remove hook unavailable: {}", t.toString())
        }
    }

    fun register(provider: Provider) {
        providers += provider
        frameEpoch = Long.MIN_VALUE
    }

    @JvmStatic
    fun releaseScreen(screen: Any) {
        io.github.aeterna.gui.TooltipCache.releaseScreen(screen)
        if (screen === frameScreen) release()
    }

    // drops every reference the plan holds (screen, stacks, plan objects)
    @JvmStatic
    fun release() {
        frameScreen = null
        frameEpoch = Long.MIN_VALUE
        currentSlot = null
        for (e in entries) e?.release()
        io.github.aeterna.gui.GuiWaveStats.inc(io.github.aeterna.gui.GuiWaveStats.SCREEN_RELEASES)
    }

    internal fun holdsReferences(): Boolean {
        if (frameScreen != null || currentSlot != null) return true
        for (e in entries) {
            if (e == null) continue
            if (e.stack != null || e.screen != null) return true
            for (d in e.decos) if (d != null && (d.stack != null || d.screen != null || d.objCount > 0)) return true
        }
        return false
    }

    // AbstractContainerScreen.extractRenderState HEAD, once per frame
    @JvmStatic
    fun beginFrame(screen: Screen) {
        val s = screen as? AbstractContainerScreen<*> ?: return
        if (providerEpochs.size != providers.size) providerEpochs = LongArray(providers.size)
        var e = 0x51_7C_C1_B7_27_22_0A_95L xor System.identityHashCode(s).toLong()
        e = (e xor System.identityHashCode(s.menu).toLong()) * 0x100000001B3L
        var all = e
        val perProvider = io.github.aeterna.gui.GuiWaveStats.slotPlanPerProvider
        for (i in providers.indices) {
            val pe = try { providers[i].epoch(s) } catch (_: RuntimeException) { i.toLong() }
            if (providerEpochs[i] != pe && perProvider) HudWaveStats.inc(HudWaveStats.SLOT_PLAN_REBUILDS)
            providerEpochs[i] = pe
            all = (all xor pe) * 0x100000001B3L
        }
        val epoch = if (perProvider) e else all
        if (epoch != frameEpoch || s !== frameScreen) {
            if (!perProvider || s !== frameScreen) HudWaveStats.inc(HudWaveStats.SLOT_PLAN_REBUILDS)
            frameEpoch = epoch
            frameScreen = s
        }
    }

    private fun componentVersion(stack: ItemStack): Int =
        (stack.components as? ComponentVersionHolder)?.`aeterna$componentVersion`() ?: -1

    private fun entry(index: Int): SlotEntry {
        if (index >= entries.size) entries = entries.copyOf(maxOf(index + 1, entries.size * 2))
        return entries[index] ?: SlotEntry().also { entries[index] = it }
    }

    // extractSlot HEAD. Returns true when vanilla's slot body must be skipped.
    @JvmStatic
    fun beginSlot(screen: Screen, graphics: GuiGraphicsExtractor, slot: Slot): Boolean {
        currentSlot = slot
        var cancel = false
        var hiddenByPlan = false
        val s = screen as? AbstractContainerScreen<*>
        if (s != null && providers.isNotEmpty()) {
            val e = plan(s, slot)
            if (e != null) {
                for (i in providers.indices) {
                    val d = e.decos.getOrNull(i) ?: continue
                    emit(graphics, slot, d.head, d.headCount, d.objs)
                }
                hiddenByPlan = e.hide
                cancel = e.hide
                HudWaveStats.inc(HudWaveStats.SLOT_PLANNED_DRAWS)
            }
        }
        // compat: per-frame listeners (Terminal Solver) still get the event, only while one is subscribed
        if (EventBus.hasListeners(GuiEvent.RenderSlot::class.java)) {
            HudWaveStats.inc(HudWaveStats.SLOT_COMPAT_POSTS)
            if (GuiEvent.RenderSlot(screen, graphics, slot).postAndCatch()) cancel = true
        }
        // TAIL is never reached when the body is hidden
        if (hiddenByPlan && io.github.aeterna.gui.GuiWaveStats.slotHiddenTail) {
            io.github.aeterna.gui.GuiWaveStats.inc(io.github.aeterna.gui.GuiWaveStats.SLOT_HIDDEN_TAILS)
            afterBody(graphics, slot)
        }
        return cancel
    }

    // Everything drawn after vanilla's slot body: planned TAIL ops, then Search Bar shading. extractSlot TAIL (when the body ran)
    // or beginSlot (when a plan hid it).
    @JvmStatic
    fun afterBody(graphics: GuiGraphicsExtractor, slot: Slot) {
        endSlot(graphics, slot)
        com.engineerclient.skyblock.SearchBar.shadeSlot(graphics, slot)
    }

    // planned TAIL ops of the slot being drawn
    @JvmStatic
    fun endSlot(graphics: GuiGraphicsExtractor, slot: Slot) {
        val e = entries.getOrNull(slot.index) ?: return
        if (e.screen !== frameScreen || e.stack !== slot.item) return
        for (i in providers.indices) {
            val d = e.decos.getOrNull(i) ?: continue
            emit(graphics, slot, d.tail, d.tailCount, d.objs)
        }
    }

    // plan count text for the slot being drawn (null = vanilla text)
    @JvmStatic
    fun countText(slot: Slot, vanilla: String?): String? {
        if (vanilla != null) return vanilla
        val e = entries.getOrNull(slot.index) ?: return null
        if (e.screen !== frameScreen || e.stack !== slot.item) return null
        return e.countText
    }

    @JvmStatic
    fun hasPlan(slot: Slot): Boolean {
        val e = entries.getOrNull(slot.index) ?: return false
        return e.screen === frameScreen && e.stack === slot.item
    }

    private fun plan(screen: AbstractContainerScreen<*>, slot: Slot): SlotEntry? {
        val index = slot.index
        if (index < 0) return null
        val e = entry(index)
        val stack = slot.item
        val cv = componentVersion(stack)
        // toggle off = replan every frame (same per-frame work as the old listeners, minus the event bus)
        val slotFresh = HudWaveStats.slotPlan && e.screen === screen && e.epoch == frameEpoch && e.stack === stack &&
            e.count == stack.count && e.compVersion == cv && (cv >= 0 || stack.isEmpty)
        if (!slotFresh) {
            e.screen = screen
            e.epoch = frameEpoch
            e.stack = stack
            e.count = stack.count
            e.compVersion = cv
        }
        var changed = false
        for (i in providers.indices) {
            val d = e.deco(i)
            val pe = providerEpochs.getOrElse(i) { 0L }
            if (slotFresh && d.epoch == pe) {
                io.github.aeterna.gui.GuiWaveStats.inc(io.github.aeterna.gui.GuiWaveStats.SLOT_PROVIDER_SKIPS)
                continue
            }
            d.clear()
            d.epoch = pe
            d.screen = screen
            d.stack = stack
            try { providers[i].decorate(screen, slot, stack, d) } catch (_: RuntimeException) {}
            io.github.aeterna.gui.GuiWaveStats.inc(io.github.aeterna.gui.GuiWaveStats.SLOT_PROVIDER_REPLANS)
            changed = true
        }
        if (changed || !slotFresh) {
            merge(e, providers.size)
            HudWaveStats.inc(HudWaveStats.SLOT_ENTRY_RECOMPUTES)
        }
        if (io.github.aeterna.gui.GuiWaveStats.slotPlanShadow) shadow(screen, slot, stack, e)
        return e
    }

    // Same result one shared Deco gives when providers decorate it in order: hide is sticky (any provider), the last countText wins.
    internal fun merge(e: SlotEntry, providerCount: Int) {
        var hide = false
        var count: String? = null
        for (i in 0 until minOf(providerCount, e.decos.size)) {
            val d = e.decos[i] ?: continue
            hide = hide or d.hide
            if (d.countText != null) count = d.countText
        }
        e.hide = hide
        e.countText = count
    }

    // debug: a mismatch with the combined from-scratch plan = a provider epoch misses an input
    private fun shadow(screen: AbstractContainerScreen<*>, slot: Slot, stack: ItemStack, e: SlotEntry) {
        val ref = shadowScratch
        ref.clear()
        for (i in providers.indices) {
            try { providers[i].decorate(screen, slot, stack, ref) } catch (_: RuntimeException) {}
        }
        io.github.aeterna.gui.GuiWaveStats.inc(io.github.aeterna.gui.GuiWaveStats.SLOT_SHADOW_CHECKS)
        val same = sameOps(ref.head, ref.headCount, ref.objs, e, true) && sameOps(ref.tail, ref.tailCount, ref.objs, e, false) &&
            ref.hide == e.hide && ref.countText == e.countText
        if (!same) {
            io.github.aeterna.gui.GuiWaveStats.inc(io.github.aeterna.gui.GuiWaveStats.SLOT_SHADOW_MISMATCH)
            if (shadowLogs++ < 64) {
                io.github.aeterna.Aeterna.LOG.warn("[GUI][SLOT_PLAN_SHADOW] mismatch screen={} slot={} item={}", screen.javaClass.simpleName, slot.index, stack.item)
            }
        }
        ref.clear()
    }

    private fun sameOps(ref: IntArray, refCount: Int, refObjs: Array<Any?>, e: SlotEntry, head: Boolean): Boolean =
        sameOps(ref, refCount, refObjs, e, head, providers.size)

    internal fun sameOps(ref: IntArray, refCount: Int, refObjs: Array<Any?>, e: SlotEntry, head: Boolean, providerCount: Int): Boolean {
        var k = 0
        for (i in 0 until providerCount) {
            val d = e.decos.getOrNull(i) ?: continue
            val ops = if (head) d.head else d.tail
            val n = if (head) d.headCount else d.tailCount
            for (j in 0 until n) {
                if (k >= refCount) return false
                val a = j * OP_INTS
                val b = k * OP_INTS
                if (ops[a] != ref[b]) return false
                val objOp = ops[a] == OP_TEXT || ops[a] == OP_BLIT
                for (f in 1 until OP_INTS) {
                    if (objOp && f == 4) {
                        if (d.objs[ops[a + 4]] != refObjs[ref[b + 4]]) return false
                    } else if (ops[a + f] != ref[b + f]) return false
                }
                k++
            }
        }
        return k == refCount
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
        providerEpochs = LongArray(0)
    }

    // test seam: plan a slot without a real screen draw (pure planning path)
    internal fun planForTest(screen: AbstractContainerScreen<*>, slot: Slot): SlotEntry? = plan(screen, slot)
}
