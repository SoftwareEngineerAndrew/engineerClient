package adm.ec.features.boss

import adm.ec.events.BlockUpdateEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.alert
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.WorldDrawState
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import adm.ec.utils.toFixed
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3

object LividSolver : Module(
    name = "Livid Solver",
    category = Category.BOSS,
    description = "Identifies the real Livid in F5/M5 using the ceiling wool color.",
) {
    // Exact 7 settings
    private val timerPrefix by StringSetting("Timer Prefix", "§eLivid: ", length = 32, desc = "Prefix displayed before Livid timer text.")
    private val highlightColor by ColorSetting("Highlight Color", Colors.MINECRAFT_GREEN, allowAlpha = true, desc = "Box highlight color for the real Livid.")
    private val tracer by BooleanSetting("Tracer", true, desc = "Draws a tracer line to the real Livid.")
    private val tracerColor by ColorSetting("Tracer Color", Colors.MINECRAFT_GREEN, allowAlpha = true, desc = "Color of the tracer line.").withDependency { tracer }
    private val hpText by BooleanSetting("HP Text", true, desc = "Shows remaining HP above the real Livid.")
    private val hideWrongLivids by BooleanSetting("Hide Wrong Livids", false, desc = "Flags decoy Livids to be hidden.")
    private val iceSprayAlert by BooleanSetting("Ice Spray Alert", true, desc = "Alerts when the real Livid is Ice Sprayed.")

    private enum class LividType(val entityName: String, val block: Block, val colorCode: String, val color: Color) {
        VENDETTA("Vendetta Livid", Blocks.WOOL.white(), "§f", Colors.WHITE),
        CROSSED("Crossed Livid", Blocks.WOOL.magenta(), "§d", Colors.MINECRAFT_LIGHT_PURPLE),
        ARCADE("Arcade Livid", Blocks.WOOL.yellow(), "§e", Colors.MINECRAFT_YELLOW),
        SMILE("Smile Livid", Blocks.WOOL.lime(), "§a", Colors.MINECRAFT_GREEN),
        DOCTOR("Doctor Livid", Blocks.WOOL.gray(), "§7", Colors.MINECRAFT_GRAY),
        PURPLE("Purple Livid", Blocks.WOOL.purple(), "§5", Colors.MINECRAFT_DARK_PURPLE),
        SCREAM("Scream Livid", Blocks.WOOL.blue(), "§9", Colors.MINECRAFT_BLUE),
        FROG("Frog Livid", Blocks.WOOL.green(), "§2", Colors.MINECRAFT_DARK_GREEN),
        HOCKEY("Hockey Livid", Blocks.WOOL.red(), "§c", Colors.MINECRAFT_RED),
    }

    private val WOOL_POS = BlockPos(5, 108, 42)
    private var currentLivid: LividType? = null
    private var realEntityId: Int = -1
    private var bossStartMs: Long = 0L
    private var iceSprayAlerted = false

    private val ICE_SPRAY_RE = Regex("""(?i)ice\s*spray(?:ed)?""")

    init {
        on<LevelEvent.Load> { resetState() }
        on<LevelEvent.Unload> { resetState() }

        on<BlockUpdateEvent> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(5)) return@on
            if (pos != WOOL_POS) return@on
            matchBlock(updated.block)
        }

        on<TickEvent.End> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(5)) {
                if (currentLivid != null) resetState()
                return@on
            }
            val level = mc.level ?: return@on
            if (bossStartMs == 0L) bossStartMs = System.currentTimeMillis()

            val state = level.getBlockState(WOOL_POS)
            matchBlock(state.block)

            val target = currentLivid ?: return@on
            val found = level.players().firstOrNull { p ->
                p.name.string.noControlCodes.equals(target.entityName, ignoreCase = true)
            }
            realEntityId = found?.id ?: -1
        }

        on<MessageEvent.Chat> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(5)) return@on
            if (!iceSprayAlert || iceSprayAlerted) return@on
            val clean = text.noControlCodes
            if (ICE_SPRAY_RE.containsMatchIn(clean) && clean.contains("Livid", ignoreCase = true)) {
                iceSprayAlerted = true
                alert("§bLivid Ice Sprayed!", "§fDPS now!", playSound = true)
                modMessage("§bReal Livid has been Ice Sprayed!")
            }
        }

        on<RenderExtractEvent> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(5)) return@on
            val target = currentLivid ?: return@on
            val level = mc.level ?: return@on
            val player = mc.player ?: return@on
            val entity = level.getEntity(realEntityId) as? Player ?: return@on

            val box = entity.boundingBox.inflate(0.1)
            renderBoundingBox(box, highlightColor, BoxStyle.FILLED_OUTLINE, lineWidth = 2.5f, depth = false)

            val elapsed = if (bossStartMs > 0L) (System.currentTimeMillis() - bossStartMs) / 1000.0 else 0.0
            val labelLines = ArrayList<String>(2)
            labelLines += "$timerPrefix${target.colorCode}${elapsed.toFixed(1)}s"
            if (hpText) {
                labelLines += "${target.colorCode}${entity.health.toInt()}/${entity.maxHealth.toInt()} HP"
            }
            var yOff = entity.boundingBox.maxY + 0.55
            for (line in labelLines.asReversed()) {
                drawText(line, Vec3(entity.x, yOff, entity.z), scale = 1.25f, depth = false)
                yOff += 0.32
            }

            if (tracer) {
                val ctx = WorldDrawState.active ?: return@on
                val start = player.getEyePosition(delta)
                val dest = entity.position().add(0.0, entity.bbHeight * 0.5, 0.0)
                ctx.line(start.x, start.y, start.z, dest.x, dest.y, dest.z, tracerColor.rgba, 2.0f, depth = false)
            }
        }
    }

    fun shouldHide(entity: Entity): Boolean {
        if (!enabled || !hideWrongLivids) return false
        if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(5)) return false
        val target = currentLivid ?: return false
        val name = entity.name.string.noControlCodes
        if (!name.endsWith("Livid", ignoreCase = true)) return false
        return !name.equals(target.entityName, ignoreCase = true)
    }

    private fun matchBlock(block: Block) {
        val matched = LividType.entries.firstOrNull { it.block == block } ?: return
        if (currentLivid != matched) {
            currentLivid = matched
            iceSprayAlerted = false
        }
    }

    private fun resetState() {
        currentLivid = null
        realEntityId = -1
        bossStartMs = 0L
        iceSprayAlerted = false
    }
}
