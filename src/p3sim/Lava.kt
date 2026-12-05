package com.engineerclient.p3sim

import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.tags.FluidTags
import net.minecraft.world.phys.Vec3
import kotlin.random.Random

// Hypixel lava bounce (recorded from boss packets + per-tick dungeon runs):
// - Server checks every 2t, 1.8 rule: box x/z +-0.2, feet +0.4..+1.4 overlaps any lava block (any level). P3 floor: feet < 106.6.
// - If hit and no bounce in last 4t: motion = exactly (0,2.25,0), or (0,3.0375,0) if server-side pitch <= HIGH_PITCH (looking up).
// - No random delay: contact->bounce = RTT + wait for next check (Hypixel ~33ms -> avg RTT+1t). Sim: server sees player half ping late, bounce arrives half ping later -> Simulated Ping = RTT.
// - Client physics does the rest: from y106.00 -> 108.25, 110.03 (110.025 not sprinting), 111.69...; jump held in lava +0.04 (108.29).
// - No health lost; hurt tilt/sound presence not in packets, only frequency ([silentChance]).
object Lava {
    private const val HIGH_PITCH = -40.7f
    private const val VY = 2.25
    private const val VY_HIGH = 3.0375
    private const val COOLDOWN = 4

    private class Seen(val ns: Long, val inLava: Boolean, val pitch: Float)
    private val seen: java.util.ArrayDeque<Seen> by perPlayer { java.util.ArrayDeque() }
    private var bouncedAt by perPlayer { -1000 }
    private var hurtAt by perPlayer { -1000 }
    fun reset() { seen.clear(); bouncedAt = -1000; hurtAt = -1000 }

    fun tick(p: ServerPlayer) {
        if (p.isSpectator || p.isCreative) { reset(); return }
        val now = Fight.serverTick
        // Never on fire in sim; vanilla lava ignites every touching tick.
        if (p.remainingFireTicks > 0) p.clearFire()
        val nowNs = System.nanoTime()
        seen.addLast(Seen(nowNs, inLava(p), p.xRot))
        while (seen.size > 40) seen.removeFirst()
        if (now % 2 != 0) return
        // Server's view: pos + look half RTT ago.
        val half = P3Sim.ping / 2.0
        val target = nowNs - (half * 1e6).toLong()
        val s = seen.lastOrNull { it.ns <= target } ?: seen.first()
        if (!s.inLava) return
        // A bounce on its way still shows you in the lava for a round trip: the cooldown counts from when it lands.
        if (now - bouncedAt < COOLDOWN + 2 * Math.round(half / 50.0).toInt()) return
        val sinceLast = now - bouncedAt
        bouncedAt = now
        val vy = if (s.pitch <= HIGH_PITCH) VY_HIGH else VY
        Fight.afterMs(if (half > 0) Fight.pingMs() / 2 else 0.0, "lava bounce") { if (!p.isRemoved) bounce(p, vy, sinceLast) }
    }

    private fun inLava(p: ServerPlayer): Boolean {
        val l = Sim.level
        for (x in Math.floor(p.x - 0.2).toInt()..Math.floor(p.x + 0.2).toInt())
            for (y in Math.floor(p.y + 0.4).toInt()..Math.floor(p.y + 1.4).toInt())
                for (z in Math.floor(p.z - 0.2).toInt()..Math.floor(p.z + 0.2).toInt())
                    if (l.getFluidState(BlockPos(x, y, z)).`is`(FluidTags.LAVA)) return true
        return false
    }

    // P(no tilt/sound), recorded: 3/4 within 10t of last hurt; else by t since last bounce (Hypixel burn lasts 300t, bounces while burning mostly loud): 7% <50, 16% <150, 20% <200, 32% <250, ~50% after or first touch.
    private fun silentChance(sinceLast: Int, sinceHurt: Int) = when {
        sinceHurt < 10 -> 0.75
        sinceLast < 50 -> 0.07
        sinceLast < 150 -> 0.16
        sinceLast < 200 -> 0.20
        sinceLast < 250 -> 0.32
        else -> 0.47
    }

    private fun bounce(p: ServerPlayer, vy: Double, sinceLast: Int) {
        p.deltaMovement = Vec3(0.0, vy, 0.0)
        p.syncVelocity = true
        p.fallDistance = 0.0
        p.clearFire()
        val now = Fight.serverTick
        if (Random.nextDouble() < silentChance(sinceLast, now - hurtAt)) return
        hurtAt = now
        // The tilt and sound come with the bounce 60% of the time, a tick after it the rest.
        val hurt = {
            if (!p.isRemoved) {
                p.connection.send(ClientboundHurtAnimationPacket(p))
                Sim.sound(SoundEvents.PLAYER_HURT, 1f, 1f, p.position(), net.minecraft.sounds.SoundSource.PLAYERS)
            }
        }
        if (Random.nextDouble() < 0.4) Fight.later(1, "lava hurt") { hurt() } else hurt()
    }
}
