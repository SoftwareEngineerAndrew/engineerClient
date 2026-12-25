package adm.features.secrets

import adm.kit.Alert
import adm.kit.Feature
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.kit.WorldRender
import adm.line.ChatMsg
import adm.line.Core
import adm.line.Encoder
import adm.line.Login
import adm.line.Run
import adm.line.TextPlain
import adm.line.World
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.block.Blocks

object Secrets : Feature("secrets") {
    val chime by toggle("Secret chime", true)
    val hud by toggle("Room secrets HUD", true, moveable = true)
    val highlightChests by toggle("Highlight nearby chests", false)

    private val ACTIONBAR_RE = Regex("""(\d+)/(\d+)\s+Secrets""")

    var roomFound = 0; private set
    var roomTotal = 0; private set
    private var version = 0
    private var lastServer = ""

    fun reset() {
        roomFound = 0
        roomTotal = 0
        version++
    }

    fun readActionBar(raw: String): Boolean {
        val m = ACTIONBAR_RE.find(TextPlain.strip(raw)) ?: return false
        val found = m.groupValues[1].toIntOrNull() ?: return false
        val total = m.groupValues[2].toIntOrNull() ?: return false
        val increased = found > roomFound && total == roomTotal && roomTotal > 0
        if (found != roomFound || total != roomTotal) {
            roomFound = found
            roomTotal = total
            version++
        }
        return increased
    }

    init {
        on<Login> { reset() }
        on<World> { reset() }
        Run.onChange {
            if (Run.server != lastServer) {
                lastServer = Run.server
                reset()
            }
        }
        on<ChatMsg> { e ->
            if (e.overlay == 0 || !Core.inDungeon) return@on
            if (readActionBar(TextPlain.blob(e.data)) && chime && !ecOn("secret clicked")) {
                Alert.sound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.8f, 1.5f)
            }
        }

        hudElement(
            id = "secrets",
            label = "Room Secrets",
            phase = HudPhase.CLEAR,
            x = 240,
            y = 110,
            enabledWhen = { hud },
            stateHash = {
                if (!Core.inDungeon || roomTotal <= 0) 0L
                else HudEngine.mix(0x5EC7E75EC7E70001L, version)
            },
        ) { c, example ->
            val found = if (example) 3 else roomFound
            val total = if (example) 5 else roomTotal
            val txt = "Secrets: $found/$total"
            val col = when {
                found >= total -> 0xFF55FF55.toInt()
                found > 0 -> 0xFFFFFF55.toInt()
                else -> 0xFFFF5555.toInt()
            }
            c.text(txt, 0, 0, col, shadow = true)
            c.width(txt) to c.line
        }

        WorldRender.register(this) { ctx ->
            if (!highlightChests || !Encoder.live || !Core.inDungeon) return@register
            val mc = Minecraft.getInstance()
            val p = mc.player ?: return@register
            val level = mc.level ?: return@register
            val px = p.blockX
            val py = p.blockY
            val pz = p.blockZ
            val pos = BlockPos.MutableBlockPos()
            for (dx in -6..6) {
                for (dy in -3..3) {
                    for (dz in -6..6) {
                        pos.set(px + dx, py + dy, pz + dz)
                        val b = level.getBlockState(pos).block
                        if (b === Blocks.CHEST || b === Blocks.TRAPPED_CHEST) {
                            ctx.outlineBox(
                                pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(),
                                pos.x + 1.0, pos.y + 1.0, pos.z + 1.0,
                                0xFF55FF55.toInt(),
                            )
                        }
                    }
                }
            }
        }
    }
}
