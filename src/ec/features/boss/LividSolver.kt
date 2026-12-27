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
import adm.ec.utils.ServerUtils
import adm.ec.utils.alert
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.BoxStyle
import adm.ec.utils.render.WorldDrawState
import adm.ec.utils.render.drawText
import adm.ec.utils.render.renderBoundingBox
import adm.ec.utils.render.textDim
import adm.ec.utils.toFixed
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3

object LividSolver : Module(
    name = "Livid Solver",
    category = Category.BOSS,
    description = "Identifies the real Livid in F5/M5 using the ceiling wool color, tracks invulnerability timer, and alerts when to Ice Spray.",
) {
    private val timerPrefix by StringSetting("Timer Prefix", "§eLivid: ", length = 32, desc = "Prefix displayed before Livid timer text.")
    private val highlightColor by ColorSetting("Highlight Color", Colors.MINECRAFT_GREEN, allowAlpha = true, desc = "Box highlight color for the real Livid.")
    private val tracer by BooleanSetting("Tracer", true, desc = "Draws a tracer line to the real Livid.")
    private val tracerColor by ColorSetting("Tracer Color", Colors.MINECRAFT_GREEN, allowAlpha = true, desc = "Color of the tracer line.").withDependency { tracer }
    private val hpText by BooleanSetting("HP Text", true, desc = "Shows remaining SkyBlock HP above the real Livid.")
    private val hideWrongLivids by BooleanSetting("Hide Wrong Livids", false, desc = "Hides decoy Livids.")
    private val iceSprayAlert by BooleanSetting("Ice Spray Alert", true, desc = "Alerts when Livid's invulnerability ends so you can Ice Spray.")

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

    // Verified F5/M5 ceiling wool position: (5, 108, 43)
    internal val WOOL_POS = BlockPos(5, 108, 43)
    private const val INVULN_TICKS = 340
    private val LIVID_START_RE = Regex("""^\[BOSS] Livid: Welcome, you've arrived right on time\..*""")
    private val HP_TAG_RE = Regex("""(\d+(?:\.\d+)?[kKmMbB]?)\s*❤""")

    private var currentLivid: LividType? = null
    private var realEntityId: Int = -1
    private var realHpLabel: String = ""
    private var invulnTicks: Int = 0
    private var bossStartMs: Long = 0L
    private var iceSprayAlerted = false

    private val invulnHud by HUD("Livid Invuln Timer", desc = "Countdown until Livid becomes vulnerable.", toggleable = true, x = 400, y = 200, scale = 1.5f) { example ->
        val text = if (example) {
            "${timerPrefix}§a12.40s"
        } else if (DungeonUtils.inBoss && DungeonUtils.isFloor(5) && invulnTicks > 0) {
            val adj = (invulnTicks - ServerUtils.pingTicks).coerceAtLeast(0)
            val col = if (adj <= 20) "§c" else if (adj <= 60) "§e" else "§a"
            "$timerPrefix$col${(adj / 20.0).toFixed(2)}s"
        } else {
            ""
        }
        if (text.isEmpty()) 0 to 0 else textDim(text, 0, 0, Colors.WHITE)
    }

    init {
        on<LevelEvent.Load> { resetState() }
        on<LevelEvent.Unload> { resetState() }

        on<BlockUpdateEvent> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(5)) return@on
            if (pos != WOOL_POS) return@on
            matchBlock(updated.block)
        }

        on<TickEvent.Server> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(5)) return@on
            if (invulnTicks > 0) {
                invulnTicks--
                val pingAdj = ServerUtils.pingTicks.coerceIn(0, 20)
                if (iceSprayAlert && !iceSprayAlerted && invulnTicks <= pingAdj) {
                    iceSprayAlerted = true
                    alert("§bIce Spray Livid!", "§fVulnerable now!", playSound = true)
                }
            }
        }

        on<TickEvent.End> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(5)) {
                if (currentLivid != null || invulnTicks > 0) resetState()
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

            if (found != null && hpText) {
                realHpLabel = findSkyblockHp(level, found)
            } else {
                realHpLabel = ""
            }
        }

        on<MessageEvent.Chat> {
            if (!DungeonUtils.inBoss || !DungeonUtils.isFloor(5)) return@on
            val clean = text.noControlCodes.trim()
            if (LIVID_START_RE.matches(clean)) {
                invulnTicks = INVULN_TICKS
                bossStartMs = System.currentTimeMillis()
                iceSprayAlerted = false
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

            val labelLines = ArrayList<String>(2)
            if (invulnTicks > 0) {
                val adj = (invulnTicks - ServerUtils.pingTicks).coerceAtLeast(0)
                labelLines += "$timerPrefix${target.colorCode}${(adj / 20.0).toFixed(2)}s"
            } else {
                val elapsed = if (bossStartMs > 0L) (System.currentTimeMillis() - bossStartMs) / 1000.0 else 0.0
                labelLines += "$timerPrefix${target.colorCode}${elapsed.toFixed(1)}s"
            }
            if (hpText && realHpLabel.isNotEmpty()) {
                labelLines += "${target.colorCode}$realHpLabel"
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

    private fun findSkyblockHp(level: net.minecraft.client.multiplayer.ClientLevel, livid: Player): String {
        val near = level.getEntity(livid.id + 1) as? ArmorStand
        near?.customName?.string?.noControlCodes?.let { n ->
            HP_TAG_RE.find(n)?.let { return "${it.groupValues[1]}❤" }
        }
        var bestDist = 9.0
        var best = ""
        for (e in level.entitiesForRendering()) {
            if (e !is ArmorStand || e.isRemoved) continue
            val d = e.distanceToSqr(livid)
            if (d > bestDist) continue
            val n = e.customName?.string?.noControlCodes ?: continue
            if (!n.contains("Livid", ignoreCase = true)) continue
            val m = HP_TAG_RE.find(n) ?: continue
            bestDist = d
            best = "${m.groupValues[1]}❤"
        }
        return best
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
        }
    }

    private fun resetState() {
        currentLivid = null
        realEntityId = -1
        realHpLabel = ""
        invulnTicks = 0
        bossStartMs = 0L
        iceSprayAlerted = false
    }
}
