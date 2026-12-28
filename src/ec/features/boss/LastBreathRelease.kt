package adm.ec.features.boss

import adm.ec.AdmMod.mc
import adm.ec.events.RenderExtractEvent
import adm.ec.utils.Color
import adm.ec.utils.ServerUtils
import adm.ec.utils.playSoundAtPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.phys.AABB
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

// Times and aims Last Breath shots (including Duplex follow-up 3t behind) so they land in the dragon's 16x8 spawn box on spawn tick.
object LastBreathRelease {
    private const val DUPLEX = 3
    private const val ARROWS = 2
    private const val FULL_DRAW = 20

    private var firstIn: Int? = null
    private var drawLeft = -1
    private var wasFull = false
    private var arrows = 0
    private var aimYaw = 0f
    private var aimPitch: Float? = null
    private var aimDist = 0.0
    private var target: WitherDragons.Dragon? = null
    val aiming: Boolean get() = target != null

    private val path = ArrowFlight(160)

    fun reset() {
        firstIn = null
        drawLeft = -1
        wasFull = false
        arrows = 0
        aimPitch = null
        target = null
    }

    fun tick(ding: Boolean) {
        val player = runCatching { mc.player }.getOrNull()
        val dragon = if (!WitherDragons.isInP5()) null else WitherDragons.nextSpawningDragon()
        if (player == null || dragon == null || !LastBreathSpeed.holding()) {
            firstIn = null
            aimPitch = null
            target = null
            return
        }
        val ticksToSpawn = WitherDragons.spawningTicks(dragon)
        if (ticksToSpawn <= 0) {
            firstIn = null
            aimPitch = null
            target = null
            return
        }
        target = dragon
        val box = box(dragon)
        val eye = player.y + if (player.isCrouching) 1.27 else 1.62
        val speed = LastBreathSpeed.speed
        val need = Math.round(ticksToSpawn - ServerUtils.averagePing / 100.0).toInt()
        val c = dragon.spawnPos
        aimYaw = Math.toDegrees(atan2(-(c.x - player.x), c.z - player.z)).toFloat()
        aimDist = sqrt(
            (c.x - player.x) * (c.x - player.x) +
                (c.y + 4 - eye) * (c.y + 4 - eye) +
                (c.z - player.z) * (c.z - player.z),
        )

        var most = 0
        var off = Double.MAX_VALUE
        var best: Float? = null
        var top = 0
        var latest = 0
        var pitch = -89f
        while (pitch <= 30f) {
            path.fly(player.x, eye, player.z, aimYaw, pitch, box.minY, speed)
            var from = -1
            var to = -1
            for (k in 1..path.flown) {
                if (!box.contains(path.xs[k], path.ys[k], path.zs[k])) {
                    if (from >= 0) break else continue
                }
                if (from < 0) from = k
                to = k
            }
            if (from >= 0) {
                val n = (if (need in from..to) 1 else 0) + (if (need - DUPLEX in from..to) 1 else 0)
                val o = abs((from + to) / 2.0 - need)
                if (n > most || (n == most && n > 0 && o < off)) {
                    most = n
                    off = o
                    best = pitch
                }
                val can = if (to - from >= DUPLEX) ARROWS else 1
                if (can > top || (can == top && to > latest)) {
                    top = can
                    latest = to
                }
            }
            pitch += 0.5f
        }
        aimPitch = best
        arrows = most
        val before = firstIn
        firstIn = if (top == 0) null else need - latest
        val now = firstIn
        val drawing = player.isUsingItem
        drawLeft = if (drawing) (FULL_DRAW - player.ticksUsingItem).coerceAtLeast(0) else -1
        val full = drawLeft == 0
        val open = now != null && now <= 0 && arrows > 0
        val opened = before != null && now != null && before > 0 && now <= 0
        if (ding && open && ((opened && (full || !drawing)) || (full && !wasFull))) {
            playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2f)
        }
        wasFull = full
    }

    fun render(event: RenderExtractEvent, color: Color) {
        AimRing.drawRing(event, aimYaw, aimPitch ?: return, aimDist, color)
    }

    fun hudText(): String? {
        val dragon = target ?: return null
        val name = "${dragon.colorCode}${dragon.displayName}"
        val left = firstIn ?: return "$name §7out of reach"
        return when {
            left > 0 -> "$name §ffirst shot in §e${left}t"
            arrows == 0 -> "$name §7out of reach"
            drawLeft > 0 -> "$name §fdraw §e${drawLeft}t §7($arrows/$ARROWS at the marker)"
            else -> "$name §a§lRELEASE §7($arrows/$ARROWS at the marker)"
        }
    }

    fun countdownText(): String? {
        val left = firstIn ?: return null
        return when {
            left > 0 -> "${if (left <= 10) "§c" else if (left <= 30) "§e" else "§a"}${left}t"
            arrows == 0 -> null
            drawLeft > 0 -> "§e${drawLeft}t"
            else -> "§a§lRELEASE §7$arrows/$ARROWS"
        }
    }

    private fun box(dragon: WitherDragons.Dragon): AABB {
        val s = dragon.spawnPos
        return AABB(s.x - 8.0, s.y.toDouble(), s.z - 8.0, s.x + 8.0, s.y + 8.0, s.z + 8.0)
    }
}
