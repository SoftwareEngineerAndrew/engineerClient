package com.engineerclient.skyblock

import com.adm.clickgui.settings.impl.*
import com.adm.features.*
import com.adm.utils.*
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.screen.v1.*
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import java.util.*
import kotlin.collections.ArrayDeque
import kotlin.math.pow

object SearchBar : Module("Search Bar", null, Category.SKYBLOCK, "Ctrl+F in any inventory opens a search bar that dims items that don't match (>1m or <500k filter by worth), and works as a calculator.", toggled = true) {
    private val formatMath by BooleanSetting("Format Math Results", true, desc = "Shows results as 1.5M instead of 1500000.")
    private val searchLore by BooleanSetting("Search Lore", true, desc = "Also matches text in the item's lore.")
    private val missColor by ColorSetting("Miss Color", Color(0x11, 0x11, 0x11, 0xaa / 255f), true, desc = "Drawn over items that don't match.")

    private var shown = false; private var value = ""; private var result = Double.NaN
    private var terms = emptyList<List<Part>>(); private var priceTerms = false; private var box: EditBox? = null
    private var resultLine: String? = null; private var resultFormatted = false; private var resultX = 0
    private val matches = IdentityHashMap<ItemStack, Boolean>(); private var matchedLore = true; private var matchedPrices = 0L

    private class Part(val text: String?, val above: Double, val below: Double)

    init {
        ScreenEvents.AFTER_INIT.register { _, screen, width, _ ->
            if (!enabled || screen !is AbstractContainerScreen<*>) return@register
            val edit = EditBox(mc.font, (width - 150) / 2, 20, 150, 20, Component.empty()).apply { setMaxLength(100); value = this@SearchBar.value; setResponder(::update); isFocused = shown }
            box = edit
            ScreenKeyboardEvents.allowKeyPress(screen).register { _, key -> !keyPressed(edit, key) }
            ScreenKeyboardEvents.allowCharType(screen).register { _, char -> if (!active() || !edit.isFocused) true else { edit.charTyped(char); false } }
            ScreenMouseEvents.beforeMouseClick(screen).register { _, click ->
                if (active()) edit.isFocused = click.x() in edit.x.toDouble()..(edit.x + edit.width).toDouble() && click.y() in edit.y.toDouble()..(edit.y + edit.height).toDouble()
            }
            ScreenEvents.afterExtract(screen).register { _, g, mx, my, d -> if (active()) render(edit, g, mx, my, d) }
            ScreenEvents.remove(screen).register { if (box === edit) box = null; matches.clear() }
        }
    }

    private fun active() = enabled && shown
    private fun keyPressed(edit: EditBox, key: KeyEvent): Boolean {
        if (!enabled) return false
        if (key.hasControlDown() && key.key() == InputConstants.KEY_F) { shown = !shown; edit.isFocused = shown; return true }
        if (!shown || !edit.isFocused) return false
        if (key.key() == InputConstants.KEY_RETURN || key.key() == InputConstants.KEY_NUMPADENTER) { if (!result.isNaN()) edit.value = format(result); return true }
        if (key.key() == InputConstants.KEY_ESCAPE) return false
        edit.keyPressed(key); return true
    }

    private fun update(text: String) {
        value = text; val lower = text.lowercase(); result = MathParser.calculation(lower); resultLine = null
        terms = lower.split(",").map { t -> t.split("&").map { it.trim() }.filter { it.isNotEmpty() }.map(::part) }.filter { it.isNotEmpty() }
        priceTerms = terms.any { term -> term.any { it.text == null } }; matches.clear()
    }

    private fun part(text: String): Part {
        if (text.length > 1 && (text[0] == '>' || text[0] == '<')) {
            val bound = MathParser.parse(text.substring(1))
            if (!bound.isNaN()) return if (text[0] == '>') Part(null, bound, Double.POSITIVE_INFINITY) else Part(null, Double.NEGATIVE_INFINITY, bound)
        }
        return Part(text, 0.0, 0.0)
    }

    private fun render(edit: EditBox, graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        edit.extractRenderState(graphics, mouseX, mouseY, delta); if (result.isNaN()) return
        val formatted = formatMath
        if (resultLine == null || formatted != resultFormatted) {
            resultFormatted = formatted; resultLine = "  §e= §2" + (if (formatted) format(result) else result.toLong().toString())
            resultX = mc.font.width(value) + 4
        }
        graphics.text(mc.font, resultLine!!, edit.x + resultX, edit.y + (edit.height - 8) / 2, -1, true)
    }

    fun shadeSlot(graphics: GuiGraphicsExtractor, slot: Slot) {
        if (!active() || box == null || terms.isEmpty() || !result.isNaN()) return
        if (matchedLore != searchLore) { matchedLore = searchLore; matches.clear() }
        if (priceTerms && matchedPrices != ItemWorth.fetchedAt) { matchedPrices = ItemWorth.fetchedAt; matches.clear() }
        val stack = slot.item
        val hit = matches[stack] ?: matches(stack).also { if (matches.size >= 1024) matches.clear(); matches[stack] = it }
        if (!hit) graphics.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, missColor.rgba)
    }

    private fun matches(stack: ItemStack): Boolean {
        if (stack.isEmpty) return false
        val name = stack.hoverName.string.lowercase(); val lore = if (searchLore) stack.loreString.map { it.lowercase() } else emptyList()
        val worth = if (priceTerms) ItemWorth.worth(stack)?.first ?: Double.NaN else Double.NaN
        return terms.any { term -> term.all { p -> if (p.text == null) worth > p.above && worth < p.below else p.text in name || lore.any { p.text in it } } }
    }

    private fun format(num: Double) = when {
        num >= 1e9 -> "%.1fB".format(Locale.ROOT, num / 1e9); num >= 1e6 -> "%.1fM".format(Locale.ROOT, num / 1e6)
        num >= 1e3 -> "%.1fK".format(Locale.ROOT, num / 1e3); else -> num.toFloat().toString()
    }

    private object MathParser {
        private val number = Regex("^-?\\d+(\\.\\d+)?[bmk]?", RegexOption.IGNORE_CASE); private val operator = Regex("^[()+\\-*/^x]")
        fun calculation(text: String): Double = if ((tokens(text)?.size ?: 0) > 1) parse(text) else Double.NaN
        fun parse(text: String): Double {
            val tokens = tokens(text) ?: return Double.NaN; if (tokens.isEmpty()) return Double.NaN
            if (tokens.size == 1) return toNumber(tokens[0]) ?: Double.NaN
            val rpn = toRpn(tokens) ?: return Double.NaN; val stack = ArrayDeque<Double>()
            for (token in rpn) {
                toNumber(token)?.let { stack.addLast(it); continue }
                if (stack.size < 2) { if (stack.size == 1 && token == "-") { stack.addLast(-stack.removeLast()); continue }; return Double.NaN }
                val r = stack.removeLast(); val l = stack.removeLast()
                stack.addLast(when (token) { "+" -> l + r; "-" -> l - r; "*" -> l * r; "/" -> l / r; "^" -> l.pow(r); else -> return Double.NaN })
            }
            return stack.lastOrNull() ?: Double.NaN
        }
        private fun toNumber(token: String): Double? {
            if (!number.matches(token)) return null; val unit = token.last().lowercaseChar()
            val v = (if (unit in "bmk") token.dropLast(1) else token).toDoubleOrNull() ?: return null
            return v * when (unit) { 'b' -> 1e9; 'm' -> 1e6; 'k' -> 1e3; else -> 1.0 }
        }
        private fun prec(op: String) = when (op) { "^" -> 4; "*", "/" -> 3; "+", "-" -> 2; else -> -1 }
        private fun toRpn(tokens: List<String>): List<String>? {
            val out = ArrayList<String>(); val stack = ArrayDeque<String>()
            for (t in tokens) when {
                toNumber(t) != null -> out.add(t)
                prec(t) != -1 -> { while (stack.isNotEmpty() && stack.last() != "(" && (prec(stack.last()) > prec(t) || prec(stack.last()) == prec(t) && t != "^")) out.add(stack.removeLast()); stack.addLast(t) }
                t == "(" -> stack.addLast(t)
                t == ")" -> { while (stack.isNotEmpty() && stack.last() != "(") out.add(stack.removeLast()); if (stack.isEmpty()) return null; stack.removeLast() }
                else -> return null
            }
            while (stack.isNotEmpty()) { val t = stack.removeLast(); if (t == "(") return null; out.add(t) }
            return out
        }
        private fun tokens(text: String): List<String>? {
            val out = ArrayList<String>(); var rest = text.replace(" ", ""); var prev = false
            while (rest.isNotEmpty()) {
                if (!prev) number.find(rest)?.let { out.add(it.value); rest = rest.substring(it.value.length); prev = true; continue }
                val op = operator.find(rest) ?: return null; out.add(if (op.value == "x") "*" else op.value); rest = rest.substring(1); prev = op.value == ")"
            }
            return out
        }
    }
}
