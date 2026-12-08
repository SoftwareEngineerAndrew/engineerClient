package com.engineerclient.skyblock

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.features.*
import com.adm.utils.*
import com.adm.utils.skyblock.LocationUtils
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.*
import java.util.IdentityHashMap

internal class Ench(val ultimate: Boolean, val good: Int, val max: Int)

private const val ENCH_TABLE =
    "Absorb=0X;Angler=56;Aqua Affinity=11;Bane of Arthropods=57;Bank=u5;Big Brain=55;Blast Protection=57;Blessing=56;Bobbin' Time=u5;Bug Blender=15;Caster=56;Cayenne=45;Champion=0X;Chance=35;Charm=46;Chimera=u5;" +
    "Cleave=56;Combo=u5;Compact=0X;Corruption=45;Counter-Strike=05;Critical=57;Crop Fever=u5;Cubism=56;Cultivating=0X;Dedication=34;Delicate=05;Depth Strider=33;Divine Gift=33;Dragon Tracer=55;Drain=35;Duplex=u5;" +
    "Efficiency=5X;Ender Slayer=57;Execute=56;Experience=35;Expertise=0X;Fatal Tempo=u5;Feast=15;Feather Falling=5X;Fire Aspect=23;Fire Protection=57;First Impression=u5;First Strike=45;Flame=22;Flash=u5;" +
    "Flowstate=u3;Forest Pledge=36;Fortune=34;Frail=57;Giant Killer=57;Gravity=56;Great Spook=01;Green Thumb=05;Growth=57;Habanero Tactics=u5;Hardened Vitality=5X;Harvesting=56;Hecatomb=0X;Ice Cold=05;Impaling=55;" +
    "Inferno=u5;Infinite Quiver=5X;Karma=16;Knockback=22;Lapidary=05;Last Stand=u5;Legion=u5;Lethality=56;Life Steal=35;Looting=35;Luck=57;Luck of the Sea=57;Lure=56;Magnet=56;Mana Steal=03;Missile=u5;" +
    "No Pain No Gain=u5;One For All=u1;Overload=05;Paleontologist=05;Pesterminator=46;Petalfall=15;Piercing=11;Piscary=57;Power=57;Prismatic=05;Projectile Protection=57;Prosecute=56;Prosperity=05;Protection=57;Punch=22;" +
    "Pyroclasm=56;Quantum=35;Quick Bite=05;Rainbow=13;Reflection=05;Refrigerate=u5;Rejuvenate=05;Rend=u5;Replenish=11;Respiration=34;Respite=55;Scavenger=36;Scuba=36;Sharpness=57;Silk Touch=11;Small Brain=35;" +
    "Smarty Pants=05;Smelting Touch=11;Smite=57;Smoldering=45;Snipe=34;Soul Eater=u5;Spiked Hook=57;Stealth=06;Strong Vitality=5X;Sugar Rush=03;Sunset=u5;Swarm=u5;Tabasco=23;The One=u5;Thorns=34;Thunderbolt=57;" +
    "Thunderlord=57;Tidal=23;Titan Killer=57;Toxophilite=0X;Transylvanian=35;Triple-Strike=45;True Protection=01;Turbo-Cacti=07;Turbo-Cane=07;Turbo-Carrot=07;Turbo-Cocoa=07;Turbo-Melon=07;Turbo-Moonflower=07;" +
    "Turbo-Mushrooms=07;Turbo-Potato=07;Turbo-Pumpkin=07;Turbo-Rose=07;Turbo-Sunflower=07;Turbo-Warts=07;Turbo-Wheat=07;Ultimate Jerry=u5;Ultimate Wise=u5;Vampiric Vitality=5X;Vampirism=56;Venomous=57;Vicious=25;" +
    "Vivacious Vitality=5X;Wisdom=u5;Woodsplitter=56"

private val byKey: HashMap<String, Ench> by lazy(LazyThreadSafetyMode.NONE) {
    HashMap<String, Ench>(256).apply {
        for (e in ENCH_TABLE.split(';')) {
            val eq = e.indexOf('='); val g = e[eq + 1]; val m = e[eq + 2]
            this[e.substring(0, eq).lowercase().replace("'", "")] = Ench(g == 'u', if (g == 'u') 0 else g - '0', if (m == 'X') 10 else m - '0')
        }
    }
}

internal fun enchantInfo(key: String): Ench? = byKey[key]

object EnchantColors : Module("Enchant Colors", null, Category.SKYBLOCK, "Colours enchantments in item tooltips by level.") {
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
    private class Piece(val before: String, val name: String, val roman: String, val level: Int, val ench: Ench) { val maxed = level >= ench.max }
    private class Line(val pieces: List<Piece>, val tail: String) {
        val anyMaxed = pieces.any { it.maxed && !it.ench.ultimate }
        var built: Component? = null; var builtAt = -1; var layout: List<Any>? = null; var layoutAt = -1; var chromaRow = -1; var chromaTime = -1L
    }
    private class Cycle(val glyphs: Array<String>, val xs: FloatArray, val bold: Boolean)
    private val noEnchants = Line(emptyList(), ""); private val lines = HashMap<String, Line>(); private val byRef = IdentityHashMap<Component, Line>()
    private var looks = 0; private var lookScheme = Scheme.CLASSIC; private var lookBold = false; private var lookChroma = false; private var lookNumbers = false; private val lookColors = IntArray(5)

    init {
        ItemTooltipCallback.EVENT.register { stack, _, _, tooltip ->
            if (!enabled || !LocationUtils.isInSkyblock || stack.itemId.isEmpty()) return@register
            checkLooks()
            for (i in 1 until tooltip.size) {
                val c = tooltip[i]
                val line = byRef[c] ?: lineOf(c.string).also { if (byRef.size >= 512) byRef.clear(); byRef[c] = it }
                if (line !== noEnchants) tooltip[i] = render(line, i)
            }
        }
    }

    private fun lineOf(text: String) = if (text.isEmpty() || '\u25c6' in text) noEnchants else lines[text] ?: split(text).also { if (lines.size >= 512) lines.clear(); lines[text] = it }

    private fun checkLooks() {
        val c = lookColors; val custom = scheme == Scheme.CUSTOM
        val max = if (custom) maxColor.rgba else 0; val high = if (custom) highColor.rgba else 0
        val good = if (custom) goodColor.rgba else 0; val low = if (custom) lowColor.rgba else 0; val ult = if (custom) ultimateColor.rgba else 0
        if (looks != 0 && scheme == lookScheme && boldMax == lookBold && chromaMax == lookChroma && numbers == lookNumbers &&
            c[0] == max && c[1] == high && c[2] == good && c[3] == low && c[4] == ult) return
        looks++; lookScheme = scheme; lookBold = boldMax; lookChroma = chromaMax; lookNumbers = numbers
        c[0] = max; c[1] = high; c[2] = good; c[3] = low; c[4] = ult
    }

    private fun split(text: String): Line {
        var pieces: ArrayList<Piece>? = null; var last = 0
        for (m in pattern.findAll(text)) {
            val name = m.groupValues[1]; val ench = enchantInfo(name.lowercase().replace("'", "")) ?: continue
            val roman = m.groupValues[2]
            (pieces ?: ArrayList<Piece>(4).also { pieces = it }).add(Piece(text.substring(last, m.range.first), name, roman, romanToInt(roman), ench))
            last = m.range.last + 1
        }
        return pieces?.let { Line(it, text.substring(last)) } ?: noEnchants
    }

    private fun render(line: Line, row: Int): Component {
        if (line.anyMaxed && (chromaMax || scheme == Scheme.CHROMA)) return chroma(line, row)
        if (line.builtAt == looks) return line.built!!
        val out = Component.empty().withStyle(ChatFormatting.GRAY)
        for (p in line.pieces) out.append(p.before).append(piece(p, p.name + " " + if (numbers) p.level.toString() else p.roman))
        out.append(line.tail); line.built = out; line.builtAt = looks; line.chromaRow = -1; return out
    }

    private fun piece(p: Piece, shown: String): MutableComponent {
        val ench = p.ench; val custom = scheme == Scheme.CUSTOM
        if (ench.ultimate) return Component.literal(shown).withStyle(Style.EMPTY.withColor(rgb(if (custom) ultimateColor.rgba else 0xFF55FF)).withBold(true))
        val color = when {
            custom && p.maxed -> maxColor.rgba
            p.level > ench.good -> if (custom) highColor.rgba else 0xFFAA00
            p.level == ench.good -> if (custom) goodColor.rgba else if (scheme == Scheme.CHROMA) 0x5555FF else 0x00AAAA
            else -> if (custom) lowColor.rgba else 0xAAAAAA
        }
        return Component.literal(shown).withStyle(Style.EMPTY.withColor(rgb(color)).withBold(boldMax && p.maxed))
    }

    private fun chroma(line: Line, row: Int): Component {
        val now = System.currentTimeMillis()
        if (line.builtAt == looks && line.chromaRow == row && now / 20 == line.chromaTime) return line.built!!
        val parts = line.layout?.takeIf { line.layoutAt == looks } ?: layout(line).also { line.layout = it; line.layoutAt = looks }
        val out = Component.empty().withStyle(ChatFormatting.GRAY); val phase = now * chromaSpeed - row * 100
        for (part in parts) when (part) {
            is String -> out.append(part); is Component -> out.append(part)
            is Cycle -> {
                val inner = Component.empty()
                for (i in part.glyphs.indices) inner.append(Component.literal(part.glyphs[i]).withStyle(Style.EMPTY.withColor(rgb(java.awt.Color.HSBtoRGB((((phase - part.xs[i] * 15) / 3000.0) % 1.0).toFloat(), 1f, 1f))).withBold(part.bold)))
                out.append(inner)
            }
        }
        line.built = out; line.builtAt = looks; line.chromaRow = row; line.chromaTime = now / 20; return out
    }

    private fun layout(line: Line): List<Any> {
        val parts = ArrayList<Any>(); var x = 0f
        for (p in line.pieces) {
            parts += p.before; x += mc.font.width(p.before); val shown = p.name + " " + if (numbers) p.level.toString() else p.roman
            if (!p.ench.ultimate && p.maxed) {
                val glyphs = Array(shown.length) { shown.substring(it, it + 1) }; val xs = FloatArray(glyphs.size); var gx = x
                for (i in glyphs.indices) { xs[i] = gx; gx += mc.font.width(glyphs[i]) }
                parts += Cycle(glyphs, xs, boldMax)
            } else parts += piece(p, shown)
            x += mc.font.width(shown)
        }
        parts += line.tail; return parts
    }

    private fun rgb(color: Int) = TextColor.fromRgb(color and 0xFFFFFF)
}
