package com.engineerclient.skyblock

import adm.ec.AdmMod.mc
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Color
import adm.ec.utils.itemId
import adm.ec.utils.romanToInt
import adm.ec.skyblock.LocationUtils
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import java.util.IdentityHashMap

// Visual style credit: "Noam" enchant color scheme inspired by NoammAddons by Noamm9 (github.com/Noamm9/NoammAddons); "Devonian" chroma scheme inspired by Devonian by Synnerz (github.com/Synnerz/devonian). Clean-room implementation.
object EnchantColors : Module(
    name = "Enchant Colors",
    category = Category.SKYBLOCK,
    description = "Colours enchantments in item tooltips by level.",
    key = null,
) {
    enum class Scheme(private val label: String) { CLASSIC("Noam"), CHROMA("Devonian"), CUSTOM("Custom"); override fun toString() = label }

    private val scheme by SelectorSetting("Scheme", Scheme.CLASSIC, desc = "Which colour scheme to use.")
    private val boldMax by BooleanSetting("Bold Max Level", true, desc = "Max level enchants in bold.")
    private val chromaMax by BooleanSetting("Chroma Max Level", false, desc = "Max level enchants cycle through colours.")
    private val chromaSpeed by NumberSetting("Chroma Speed", 1.0, 0.1..3.0, 0.1, desc = "How fast the colours cycle.").withDependency { chromaMax || scheme == Scheme.CHROMA }
    private val numbers by BooleanSetting("Levels as Numbers", false, desc = "Shows 5 instead of V.")
    private val maxColor by ColorSetting("Max Color", Color(255, 170, 0), false, desc = "Max level.").withDependency { scheme == Scheme.CUSTOM }
    private val highColor by ColorSetting("High Color", Color(255, 170, 0), false, desc = "Above the usual level.").withDependency { scheme == Scheme.CUSTOM }
    private val goodColor by ColorSetting("Good Color", Color(0, 170, 170), false, desc = "The usual level.").withDependency { scheme == Scheme.CUSTOM }
    private val lowColor by ColorSetting("Low Color", Color(170, 170, 170), false, desc = "Below the usual level.").withDependency { scheme == Scheme.CUSTOM }
    private val ultimateColor by ColorSetting("Ultimate Color", Color(255, 85, 255), false, desc = "Ultimate enchants.").withDependency { scheme == Scheme.CUSTOM }

    private val pattern = Regex("([A-Za-z][A-Za-z '\\-]+?) ([IVXLCDM]+|\\d+)(?=,\\s*|\\)|$| [\\d,]+$)")

    private class Piece(val before: String, val name: String, val roman: String, val level: Int, val ench: Ench) {
        val maxed = level >= ench.max
    }

    // Tooltip line split at enchants; plain build cached until a setting changes.
    private class Line(val pieces: List<Piece>, val tail: String) {
        val anyMaxed = pieces.any { it.maxed && !it.ench.ultimate }
        var built: Component? = null
        var builtAt = -1
        var layout: List<Any>? = null
        var layoutAt = -1
        var chromaRow = -1
        var chromaTime = -1L
    }

    // Max-level enchant letters + positions; chroma frame only recomputes colours.
    private class Cycle(val glyphs: Array<String>, val xs: FloatArray, val bold: Boolean)

    private val noEnchants = Line(emptyList(), "")
    private val lines = HashMap<String, Line>()
    // Lore lines = same Component ref each frame -> most lookups skip string build.
    private val byRef = IdentityHashMap<Component, Line>()

    private var looks = 0
    private var lookScheme = Scheme.CLASSIC
    private var lookBold = false
    private var lookChroma = false
    private var lookNumbers = false
    private val lookColors = IntArray(5)

    init {
        ItemTooltipCallback.EVENT.register { stack, _, _, tooltip ->
            if (!enabled || !LocationUtils.isInSkyblock || stack.itemId.isEmpty()) return@register
            checkLooks()
            for (i in 1 until tooltip.size) {
                val c = tooltip[i]
                val line = byRef[c] ?: lineOf(c.string).also {
                    if (byRef.size >= 512) byRef.clear()
                    byRef[c] = it
                }
                if (line !== noEnchants) tooltip[i] = render(line, i)
            }
        }
    }

    private fun lineOf(text: String): Line {
        if (text.isEmpty() || '\u25c6' in text) return noEnchants
        return lines[text] ?: split(text).also {
            if (lines.size >= 512) lines.clear()
            lines[text] = it
        }
    }

    private fun checkLooks() {
        val c = lookColors
        val custom = scheme == Scheme.CUSTOM
        val max = if (custom) maxColor.rgba else 0
        val high = if (custom) highColor.rgba else 0
        val good = if (custom) goodColor.rgba else 0
        val low = if (custom) lowColor.rgba else 0
        val ultimate = if (custom) ultimateColor.rgba else 0
        if (looks != 0 && scheme == lookScheme && boldMax == lookBold && chromaMax == lookChroma && numbers == lookNumbers &&
            c[0] == max && c[1] == high && c[2] == good && c[3] == low && c[4] == ultimate) return
        looks++
        lookScheme = scheme
        lookBold = boldMax
        lookChroma = chromaMax
        lookNumbers = numbers
        c[0] = max; c[1] = high; c[2] = good; c[3] = low; c[4] = ultimate
    }

    private fun split(text: String): Line {
        var pieces: ArrayList<Piece>? = null
        var last = 0
        for (m in pattern.findAll(text)) {
            val name = m.groupValues[1]
            val ench = enchantInfo(name.lowercase().replace("'", "")) ?: continue
            val roman = m.groupValues[2]
            val list = pieces ?: ArrayList<Piece>(4).also { pieces = it }
            list.add(Piece(text.substring(last, m.range.first), name, roman, romanToInt(roman), ench))
            last = m.range.last + 1
        }
        return pieces?.let { Line(it, text.substring(last)) } ?: noEnchants
    }

    private fun render(line: Line, row: Int): Component {
        val chroma = line.anyMaxed && (chromaMax || scheme == Scheme.CHROMA)
        if (chroma) return chroma(line, row)
        if (line.builtAt == looks) return line.built!!
        val out = Component.empty().withStyle(ChatFormatting.GRAY)
        for (p in line.pieces) {
            out.append(p.before)
            out.append(piece(p, p.name + " " + if (numbers) p.level.toString() else p.roman))
        }
        out.append(line.tail)
        line.built = out
        line.builtAt = looks
        line.chromaRow = -1
        return out
    }

    private fun piece(p: Piece, shown: String): MutableComponent {
        val ench = p.ench
        val custom = scheme == Scheme.CUSTOM
        if (ench.ultimate) return Component.literal(shown).withStyle(Style.EMPTY.withColor(rgb(if (custom) ultimateColor.rgba else 0xFF55FF)).withBold(true))
        val bold = boldMax && p.maxed
        val level = p.level
        val color = when {
            custom && p.maxed -> maxColor.rgba
            level > ench.good -> if (custom) highColor.rgba else 0xFFAA00
            level == ench.good -> if (custom) goodColor.rgba else if (scheme == Scheme.CHROMA) 0x5555FF else 0x00AAAA
            else -> if (custom) lowColor.rgba else 0xAAAAAA
        }
        return Component.literal(shown).withStyle(Style.EMPTY.withColor(rgb(color)).withBold(bold))
    }

    // Clock-driven colours; rebuilt <=1/20ms.
    private fun chroma(line: Line, row: Int): Component {
        // time-animated line: the container tooltip cache must rebuild this tooltip every frame
        io.github.aeterna.gui.TooltipCache.markAnimated()
        val now = System.currentTimeMillis()
        if (line.builtAt == looks && line.chromaRow == row && now / 20 == line.chromaTime) return line.built!!
        val parts = line.layout?.takeIf { line.layoutAt == looks } ?: layout(line).also { line.layout = it; line.layoutAt = looks }
        val out = Component.empty().withStyle(ChatFormatting.GRAY)
        val phase = now * chromaSpeed - row * 100
        for (part in parts) when (part) {
            is String -> out.append(part)
            is Component -> out.append(part)
            is Cycle -> {
                val inner = Component.empty()
                for (i in part.glyphs.indices) {
                    val hue = (((phase - part.xs[i] * 15) / 3000.0) % 1.0).toFloat()
                    inner.append(Component.literal(part.glyphs[i]).withStyle(Style.EMPTY.withColor(rgb(java.awt.Color.HSBtoRGB(hue, 1f, 1f))).withBold(part.bold)))
                }
                out.append(inner)
            }
        }
        line.built = out
        line.builtAt = looks
        line.chromaRow = row
        line.chromaTime = now / 20
        return out
    }

    private fun layout(line: Line): List<Any> {
        val parts = ArrayList<Any>()
        var x = 0f
        for (p in line.pieces) {
            parts += p.before
            val shown = p.name + " " + if (numbers) p.level.toString() else p.roman
            x += mc.font.width(p.before)
            if (!p.ench.ultimate && p.maxed) {
                val glyphs = Array(shown.length) { shown.substring(it, it + 1) }
                val xs = FloatArray(glyphs.size)
                var gx = x
                for (i in glyphs.indices) { xs[i] = gx; gx += mc.font.width(glyphs[i]) }
                parts += Cycle(glyphs, xs, boldMax)
            } else parts += piece(p, shown)
            x += mc.font.width(shown)
        }
        parts += line.tail
        return parts
    }

    private fun rgb(color: Int) = TextColor.fromRgb(color and 0xFFFFFF)
}
