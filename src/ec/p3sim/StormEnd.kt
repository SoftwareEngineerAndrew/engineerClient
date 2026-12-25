package com.engineerclient.p3sim

import net.minecraft.world.entity.EntityTypes
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.LightningBolt
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball
import net.minecraft.world.entity.projectile.hurtingprojectile.WitherSkull
import net.minecraft.world.level.Level
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.Locale
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

// P3 start lead-in: Storm's death line -> Goldor "Who dares trespass" = LEAD t since Hypixel boss update (was 102); "At least my son died by your hands." at SON.
// You on P3 spot w/ P3 hotbar; party already leapt to SS (leave Yellow 5-20t after line, land ~(108, 120, 94)). Storm's body spins at Yellow (he nearly always dies there) under StormCorpse lightning.
class StormEnd : Fight.Phase("Storm end") {
    override val restart get() = Fight.Start.P3
    private var body: BossWither? = null

    override fun start() {
        Sim.forEachPlayer { p ->
            val spot = Spots.p3Start(1)
            Sim.tp(p, spot.x, spot.y, spot.z, spot.yaw, spot.pitch)
            SimItems.giveHotbar(p, p3 = true)
        }
        Party.standAt(SS_LANDING)
        // bots head for their P3 start spots now, arriving by its start
        Party.startLeadIn(LEAD - GoldorPhase.LEAD_IN)
        val b = BossWither("Storm", DEATH_AT, armoured = false)
        body = b
        StormFx.line(b, "I should have known that I stood no chance.")
        // Hypixel: bar usually still 0.45 at the line, 0 ~4t later.
        BossBar.show("§c§lStorm", 0.45f)
        StormCorpse(b).start()
    }

    override fun tick() {
        Party.tickLeadIn(t)
        when (t) {
            4 -> BossBar.progress(0f)
            SON -> StormFx.line(body, "At least my son died by your hands.")
            // LEAD_IN early: first lever credit can land 1-2t before "Who dares"; line itself still at LEAD
            LEAD - GoldorPhase.LEAD_IN -> Fight.begin(GoldorPhase(1, arrived = true))
        }
    }

    companion object {
        // Death line -> Goldor first line / "At least my son...": 62 / 42 in all 234 post-update recordings (102 / 62 before).
        const val LEAD = 62
        const val SON = 42
        // Median of recorded bodies, pinned under Yellow.
        val DEATH_AT = Vec3(44.6, 172.9, 65.2)
        // Party after leaping onto SS player.
        val SS_LANDING = listOf(Vec3(108.3, 120.0, 94.0), Vec3(107.4, 120.0, 92.8), Vec3(108.3, 120.0, 95.4), Vec3(107.0, 120.0, 94.6))
    }
}

// Storm after death line into P3. Body never falls at the line: stays where crush pinned it, spinning 40°/t; wither.hurt (hostile, 15, 1.0) every 9-11t; explode (2, ~0.6) at +0 and +4; wooden door break (3, ~0.9) ~+12.
// Post boss update: health 0 (vanilla death fall) at +60 (2t before Goldor's line), removed +80 (was +200/+220). As before update: 480 bolts = 24 spirals from body on fixed SPIRALS schedule (same every fight ±1-2t),
// each 20 bolts 2 blocks apart out to 38, one per STEP t, turning 90°/bolt; last at +366 (Goldor n ~304). Ticks = server gameTime (Boss Recorder files, both eras). Runs on Fight.later -> outlives phase.
internal class StormCorpse(private val body: BossWither) {

    private val at = body.pos
    private var n = 0
    private var yaw = body.e.yRot.toDouble()
    private var nextHurt = 0
    private val bolts = HashMap<Int, MutableList<Vec3>>()

    init {
        for (s in SPIRALS) {
            val a0 = Random.nextDouble(360.0)
            for (j in 0 until 20) {
                val a = Math.toRadians(a0 + 90.0 * j)
                bolts.getOrPut(s + j * STEP) { ArrayList() } += Vec3(at.x + 2.0 * j * cos(a), at.y, at.z + 2.0 * j * sin(a))
            }
        }
    }

    fun start() = step()

    private fun step() {
        tick()
        n++
        if (n <= LAST) Fight.later(1, "storm corpse") { step() }
    }

    private fun tick() {
        if (n < DEAD) {
            yaw += 40.0
            val r = Math.toRadians(yaw)
            body.moveTo(at, at.add(-sin(r), 0.0, cos(r)))
            if (n == nextHurt) { Sim.sound(SoundEvents.WITHER_HURT, 15f, 1f, at, net.minecraft.sounds.SoundSource.HOSTILE); nextHurt += Random.nextInt(9, 12) }
        }
        when (n) {
            0, 4 -> Sim.sound(SoundEvents.GENERIC_EXPLODE, 2f, 0.6f, at, net.minecraft.sounds.SoundSource.BLOCKS)
            12 -> Sim.sound(SoundEvents.ZOMBIE_BREAK_WOODEN_DOOR, 3f, 0.9f, at)
            DEAD -> body.dieAnim()
            GONE -> body.remove()
        }
        bolts[n]?.forEach { StormFx.bolt(it.x, it.z, it.y, thunder = true) }
    }

    companion object {
        const val DEAD = 60
        const val GONE = 80
        // Spiral starts after death line: 20 apart, then 15, then 10. From bolts on his body in 22 Boss Recorder fights (server gameTime); old list was same schedule off a ping count running ~12% fast.
        val SPIRALS = listOf(0, 20, 40, 60, 75, 90, 105, 120, 135, 150, 160, 170, 180, 190, 200, 210, 220, 230, 240, 250, 260, 270, 280, 290)
        // 19 steps: spiral's last bolt 76t after first.
        const val STEP = 4
        val LAST = SPIRALS.last() + 19 * STEP
    }
}

// Storm's lines, bolts, projectiles; used by P2Storm + StormEnd.
internal object StormFx {
    // [BOSS] Storm line: chat + wither.ambient (5, 1.19) at his body (not you) + speech stand §4§l<line> SPEECH_Y above, following, ~40t (Hypixel spawns it next tick).
    fun line(w: BossWither?, text: String) {
        Sim.chat("§4[BOSS] Storm§r§c: $text")
        Sim.sound(SoundEvents.WITHER_AMBIENT, 5f, 1.19f, w?.pos)
        w ?: return
        val s = ArmorStand(EntityTypes.ARMOR_STAND, Sim.level)
        s.isInvisible = true; s.setNoGravity(true); s.isPermanentlyInvulnerable = true; s.isSilent = true
        Station.setMarker(s)
        s.setCustomName(Sim.legacy("§4§l$text"))
        s.isCustomNameVisible = true
        s.snapTo(w.pos.x, w.pos.y + SPEECH_Y, w.pos.z, 0f, 0f)
        Sim.spawn(s)
        speech += s to w
        Fight.later(40, "storm speech") { s.discard(); speech.removeIf { it.first === s } }
    }

    private val speech = ArrayList<Pair<ArmorStand, BossWither>>()
    private const val SPEECH_Y = 4.1

    fun follow() {
        speech.removeIf { it.first.isRemoved }
        speech.forEach { (s, w) -> s.snapTo(w.pos.x, w.pos.y + SPEECH_Y, w.pos.z, 0f, 0f) }
    }

    fun clearSpeech() { speech.forEach { it.first.discard() }; speech.clear() }

    // Visual-only bolt (vanilla flash/thunder) on ground at (x, z), searched down from fromY.
    fun bolt(x: Double, z: Double, fromY: Double, thunder: Boolean = false): Vec3 {
        val p = Vec3(x, ground(x, z, fromY), z)
        val b = LightningBolt(EntityTypes.LIGHTNING_BOLT, Sim.level)
        b.setVisualOnly(true)
        b.snapTo(p.x, p.y, p.z, 0f, 0f)
        Sim.spawn(b)
        // no sound of its own: in lead-in Hypixel sends thunder per bolt at it (vol 10000, pitch 0.8-1.0, WEATHER)
        if (thunder) Sim.sound(SoundEvents.LIGHTNING_BOLT_THUNDER, 10000f, 0.8f + Random.nextFloat() * 0.2f, p, net.minecraft.sounds.SoundSource.WEATHER)
        return p
    }

    // Top of first solid block at/below fromY (max 14 down), else fromY.
    fun ground(x: Double, z: Double, fromY: Double): Double {
        val bx = floor(x).toInt(); val bz = floor(z).toInt()
        var y = floor(fromY).toInt()
        repeat(15) {
            // 26.3 replaced blocksMotion() with blocks_motion tag
            if (Sim.level.getBlockState(BlockPos(bx, y, bz)).`is`(net.minecraft.tags.BlockTags.BLOCKS_MOTION)) return y + 1.0
            y--
        }
        return fromY
    }

    // Hypixel damage numbers: thousands commas, 1 decimal, none if .0 ("10,047", "9,292.1").
    fun dmg(v: Double): String = String.format(Locale.US, "%,.1f", v).removeSuffix(".0")

    fun hit(what: String, v: Double, trueDamage: Boolean = false) =
        Sim.chat("§cStorm's§r§7 $what hit you for §r§c${dmg(v)}§r§7 ${if (trueDamage) "true " else ""}damage.")

    // Burst particles only, no block damage: arena stays as built.
    fun burst(at: Vec3) = Sim.level.sendParticles(ParticleTypes.EXPLOSION, at.x, at.y, at.z, 1, 0.0, 0.0, 0.0, 0.0)
}

// Lightning Fireball: vanilla large fireball (fire-charge sprite) w/ Hypixel push 0.15/t (launch 0.15; avg 0.74 / 1.55 / 2.0 blocks/t over t1-10 / 10-20 / 20-30; vanilla 0.95 inertia, power 0.15).
// Never explodes itself; impact = onImpact.
internal class StormFireball(level: Level, private val onImpact: (Vec3) -> Unit) : LargeFireball(EntityTypes.FIREBALL, level) {
    override fun onHit(result: HitResult) {
        if (level().isClientSide || isRemoved) return
        onImpact(result.location)
        discard()
    }

    override fun tick() { super.tick(); if (tickCount > 200) discard() }
}

// Wither skull (power 0.1); bursts harmlessly.
internal class StormSkull(level: Level) : WitherSkull(EntityTypes.WITHER_SKULL, level) {
    override fun onHit(result: HitResult) {
        if (level().isClientSide || isRemoved) return
        StormFx.burst(result.location)
        discard()
    }

    override fun tick() { super.tick(); if (tickCount > 200) discard() }
}
