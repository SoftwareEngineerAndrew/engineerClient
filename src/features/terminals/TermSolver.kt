package adm.features.terminals

import adm.kit.Feature
import adm.line.Login
import adm.line.TextPlain
import adm.line.World
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.inventory.Slot

enum class TermKind {
    NUMBERS,
    COLORS,
    STARTS_WITH,
    RUBIX,
    PANES,
    MELODY,
}

data class SlotInput(
    val index: Int,
    val itemId: String,
    val name: String,
    val count: Int,
    val glint: Boolean = false,
)

data class SlotMark(
    val index: Int,
    val argb: Int,
    val label: String = "",
)

object TermSolver : Feature("termsolver") {
    val numbers by toggle("Numbers", true)
    val colors by toggle("Select color", true)
    val startsWith by toggle("Starts with", true)
    val rubix by toggle("Rubix", true)
    val panes by toggle("Panes", true)
    val melody by toggle("Melody", true)
    val showCount by toggle("Show step/click counts", true)

    private val COLOR_TITLE_RE = Regex("""^Select all the ([A-Z ]+?) items!$""", RegexOption.IGNORE_CASE)
    private val STARTS_WITH_TITLE_RE = Regex("""^What starts with:\s*'([^']+)'\?$""", RegexOption.IGNORE_CASE)

    private val RUBIX_ORDER = listOf(
        "red_stained_glass_pane",
        "orange_stained_glass_pane",
        "yellow_stained_glass_pane",
        "green_stained_glass_pane",
        "blue_stained_glass_pane",
    )

    private const val COL_GREEN = 0xAA00E676.toInt()
    private const val COL_CYAN = 0x8800E5FF.toInt()
    private const val COL_YELLOW = 0x88FFD600.toInt()
    private const val COL_RED = 0xAAFF5252.toInt()
    private const val COL_MAGENTA = 0xAAFF40FF.toInt()
    private const val COL_LIME = 0xAA76FF03.toInt()

    private val COLOR_ALIASES: Map<String, Set<String>> = mapOf(
        "BLACK" to setOf("black", "ink_sac", "wither_rose"),
        "WHITE" to setOf("white", "bone_meal", "bone"),
        "BLUE" to setOf("blue", "lapis_lazuli", "lapis"),
        "BROWN" to setOf("brown", "cocoa_beans"),
        "RED" to setOf("red", "poppy", "red_tulip"),
        "GREEN" to setOf("green", "cactus"),
        "LIME" to setOf("lime"),
        "YELLOW" to setOf("yellow", "dandelion"),
        "ORANGE" to setOf("orange"),
        "PINK" to setOf("pink"),
        "MAGENTA" to setOf("magenta"),
        "PURPLE" to setOf("purple"),
        "CYAN" to setOf("cyan"),
        "LIGHT BLUE" to setOf("light_blue"),
        "LIGHT GRAY" to setOf("light_gray", "silver"),
        "SILVER" to setOf("light_gray", "silver"),
        "GRAY" to setOf("gray"),
    )

    fun detectKind(title: String): TermKind? {
        val t = TextPlain.strip(title).trim()
        return when {
            t == "Click in order!" -> TermKind.NUMBERS
            t == "Change all to same color!" -> TermKind.RUBIX
            t == "Correct all the panes!" -> TermKind.PANES
            t == "Click the button on time!" -> TermKind.MELODY
            COLOR_TITLE_RE.matches(t) -> TermKind.COLORS
            STARTS_WITH_TITLE_RE.matches(t) -> TermKind.STARTS_WITH
            else -> null
        }
    }

    fun solve(title: String, slots: List<SlotInput>): List<SlotMark> {
        val cleanTitle = TextPlain.strip(title).trim()
        return when (detectKind(cleanTitle)) {
            TermKind.NUMBERS -> solveNumbers(slots)
            TermKind.COLORS -> {
                val color = COLOR_TITLE_RE.matchEntire(cleanTitle)?.groupValues?.get(1)?.uppercase() ?: return emptyList()
                solveColors(color, slots)
            }
            TermKind.STARTS_WITH -> {
                val prefix = STARTS_WITH_TITLE_RE.matchEntire(cleanTitle)?.groupValues?.get(1) ?: return emptyList()
                solveStartsWith(prefix, slots)
            }
            TermKind.RUBIX -> solveRubix(slots)
            TermKind.PANES -> solvePanes(slots)
            TermKind.MELODY -> solveMelody(slots)
            null -> emptyList()
        }
    }

    private fun solveNumbers(slots: List<SlotInput>): List<SlotMark> {
        val ordered = slots
            .filter { it.itemId == "red_stained_glass_pane" && it.count in 1..14 }
            .sortedBy { it.count }
        return ordered.take(3).mapIndexed { rank, s ->
            val col = when (rank) {
                0 -> COL_GREEN
                1 -> COL_CYAN
                else -> COL_YELLOW
            }
            SlotMark(s.index, col, s.count.toString())
        }
    }

    private fun solveColors(color: String, slots: List<SlotInput>): List<SlotMark> {
        val tokens = COLOR_ALIASES[color] ?: setOf(color.lowercase().replace(' ', '_'))
        val out = ArrayList<SlotMark>()
        for (s in slots) {
            if (s.glint || s.itemId == "air" || s.itemId == "black_stained_glass_pane") continue
            val id = s.itemId.lowercase()
            val name = TextPlain.strip(s.name).lowercase()
            val hit = tokens.any { tok ->
                // Avoid matching "light_blue" when searching for "blue", or "light_gray" for "gray".
                if (tok == "blue" && id.contains("light_blue")) false
                else if (tok == "gray" && id.contains("light_gray")) false
                else if (tok == "red" && id.contains("redstone")) false
                else id.startsWith(tok) || id.contains("_${tok}_") || id.endsWith("_$tok") || name.startsWith(tok.replace('_', ' '))
            }
            if (hit) out += SlotMark(s.index, COL_GREEN)
        }
        return out
    }

    private fun solveStartsWith(prefix: String, slots: List<SlotInput>): List<SlotMark> {
        val p = prefix.lowercase()
        val out = ArrayList<SlotMark>()
        for (s in slots) {
            if (s.glint || s.itemId == "air" || s.itemId == "black_stained_glass_pane") continue
            val clean = TextPlain.strip(s.name).trim().lowercase()
            if (clean.startsWith(p)) out += SlotMark(s.index, COL_GREEN)
        }
        return out
    }

    private fun solveRubix(slots: List<SlotInput>): List<SlotMark> {
        val panes = slots.mapNotNull { s ->
            val idx = RUBIX_ORDER.indexOf(s.itemId.lowercase())
            if (idx >= 0) s.index to idx else null
        }
        if (panes.isEmpty()) return emptyList()
        var bestTarget = 0
        var bestCost = Int.MAX_VALUE
        for (target in 0..4) {
            var cost = 0
            for ((_, cur) in panes) {
                val cw = (target - cur + 5) % 5
                val ccw = (cur - target + 5) % 5
                cost += minOf(cw, ccw)
            }
            if (cost < bestCost) {
                bestCost = cost
                bestTarget = target
            }
        }
        val out = ArrayList<SlotMark>()
        for ((slotIdx, cur) in panes) {
            val cw = (bestTarget - cur + 5) % 5
            val ccw = (cur - bestTarget + 5) % 5
            val signed = if (cw <= ccw) cw else -ccw
            if (signed != 0) {
                val col = if (signed > 0) COL_GREEN else COL_RED
                val label = if (signed > 0) "+$signed" else "$signed"
                out += SlotMark(slotIdx, col, label)
            }
        }
        return out
    }

    private fun solvePanes(slots: List<SlotInput>): List<SlotMark> =
        slots.filter { it.itemId == "red_stained_glass_pane" }.map { SlotMark(it.index, COL_GREEN) }

    private fun solveMelody(slots: List<SlotInput>): List<SlotMark> {
        val byIndex = slots.associateBy { it.index }
        val targetCol = (1..5).firstOrNull { col ->
            byIndex[col]?.itemId == "magenta_stained_glass_pane"
        } ?: return emptyList()
        val indicatorCol = (46..50).firstOrNull { idx ->
            byIndex[idx]?.itemId == "lime_stained_glass_pane"
        }?.minus(45)
        val out = ArrayList<SlotMark>()
        for (row in 1..4) {
            val idx = row * 9 + targetCol
            out += SlotMark(idx, COL_MAGENTA)
        }
        for (row in 1..4) {
            val buttonIdx = row * 9 + 7
            val item = byIndex[buttonIdx] ?: continue
            if (item.itemId == "lime_terracotta" || item.itemId == "lime_clay" || item.itemId == "green_terracotta") {
                val col = if (indicatorCol == targetCol) COL_LIME else COL_YELLOW
                out += SlotMark(buttonIdx, col, if (indicatorCol == targetCol) "!" else "")
            }
        }
        return out
    }

    private fun isKindEnabled(kind: TermKind): Boolean = when (kind) {
        TermKind.NUMBERS -> numbers
        TermKind.COLORS -> colors
        TermKind.STARTS_WITH -> startsWith
        TermKind.RUBIX -> rubix
        TermKind.PANES -> panes
        TermKind.MELODY -> melody
    }

    // Per-frame cache keyed by menu containerId + slot count + tick to keep extractSlot light.
    private var cachedContainerId = -1
    private var cachedTick = -1
    private var cachedMarks: Map<Int, SlotMark> = emptyMap()

    fun resetCache() {
        cachedContainerId = -1
        cachedTick = -1
        cachedMarks = emptyMap()
    }

    init {
        on<Login> { resetCache() }
        on<World> { resetCache() }
    }

    @JvmStatic
    fun extractSlot(screen: AbstractContainerScreen<*>, g: GuiGraphicsExtractor, slot: Slot) {
        if (!enabled) return
        val menu = screen.menu
        if (slot.container === Minecraft.getInstance().player?.inventory) return
        val title = screen.title.string
        val kind = detectKind(title) ?: return
        if (!isKindEnabled(kind)) return

        val tick = Minecraft.getInstance().player?.tickCount ?: 0
        if (cachedContainerId != menu.containerId || cachedTick != tick) {
            cachedContainerId = menu.containerId
            cachedTick = tick
            val inputs = ArrayList<SlotInput>(menu.slots.size)
            for (s in menu.slots) {
                if (s.container === Minecraft.getInstance().player?.inventory) continue
                val stack = s.item
                if (stack.isEmpty) continue
                val itemId = BuiltInRegistries.ITEM.getKey(stack.item).path
                inputs += SlotInput(
                    index = s.index,
                    itemId = itemId,
                    name = stack.hoverName.string,
                    count = stack.count,
                    glint = stack.hasFoil(),
                )
            }
            cachedMarks = solve(title, inputs).associateBy { it.index }
        }

        val mark = cachedMarks[slot.index] ?: return
        g.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, mark.argb)
        if (showCount && mark.label.isNotEmpty()) {
            val font = Minecraft.getInstance().font
            g.text(font, mark.label, slot.x + 2, slot.y + 4, 0xFFFFFFFF.toInt(), true)
        }
    }
}
