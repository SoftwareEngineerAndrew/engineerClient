package com.engineerclient.p3sim

import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.EngineerClient
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.*
import net.minecraft.util.Mth
import net.minecraft.world.entity.*
import net.minecraft.world.entity.animal.sheep.Sheep
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.*
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.*
import net.minecraft.world.entity.projectile.arrow.*
import net.minecraft.world.item.*
import net.minecraft.world.level.*
import net.minecraft.world.phys.*
import kotlin.math.*
import kotlin.random.Random

object Bows {
    const val TERMINATOR = "TERMINATOR"; const val SPIRIT = "ITEM_SPIRIT_BOW"; const val MOSQUITO = "MOSQUITO_BOW"; const val LAST_BREATH = "LAST_BREATH"; const val EXPLOSIVE = "EXPLOSIVE_BOW"
    val DRAWN = setOf(LAST_BREATH, EXPLOSIVE); val SHORTBOWS = setOf(TERMINATOR, SPIRIT, MOSQUITO); private const val NASTY_BITE_COOLDOWN = 10
    private class Aim(val pos: Vec3, val yaw: Float, val pitch: Float, val crouch: Boolean); private fun aim(p: ServerPlayer) = Aim(p.position(), p.yRot, p.xRot, p.isShiftKeyDown)
    private class Click(val bow: String, val left: Boolean, val aim: Aim, val power: Float = 1f); private class Later(val at: Int, val run: () -> Unit)
    private val clicks: ArrayList<Click> by perPlayer { ArrayList() }; private val later: ArrayList<Later> by perPlayer { ArrayList() }; private val history: ArrayDeque<Aim> by perPlayer { ArrayDeque() }
    private var shotReady by perPlayer { 0 }; private var biteReady by perPlayer { 0 }; private var pendingShot: String? by perPlayer { null }; private var pendingBite by perPlayer { false }; private val live: ArrayList<SimArrow> by perPlayer { ArrayList() }

    fun reset() { clicks.clear(); later.clear(); history.clear(); shotReady = 0; biteReady = 0; pendingShot = null; pendingBite = false; live.forEach { if (!it.isRemoved) it.discard() }; live.clear(); Hydra.reset() }
    fun start() { clicks.clear(); later.clear(); pendingShot = null; pendingBite = false; Hydra.start() }
    fun click(p: ServerPlayer, bow: String, left: Boolean) = aim(p).let { a -> Fight.afterPing("shortbow") { if (!p.isRemoved) clicks += Click(bow, left, a) } }
    fun release(p: ServerPlayer, bow: String, power: Float) = aim(p).let { a -> Fight.afterPing("bow") { if (!p.isRemoved) clicks += Click(bow, false, a, power) } }

    fun tick() {
        val p = Sim.player ?: return; val now = Fight.serverTick; Hydra.tick(p, now); val held = SimItems.idOf(p.mainHandItem)
        pendingShot?.let { bow -> if (now >= shotReady) { pendingShot = null; if (held == bow) fire(p, bow, false, past(p)) } }
        if (pendingBite && now >= biteReady) { pendingBite = false; if (held == MOSQUITO) fire(p, MOSQUITO, true, past(p)) }
        for (c in clicks) when { c.bow !in SHORTBOWS -> fire(p, c.bow, false, c.aim, c.power); c.bow == MOSQUITO && c.left -> if (now >= biteReady) fire(p, MOSQUITO, true, past(p)) else pendingBite = true; now >= shotReady -> fire(p, c.bow, false, past(p)); else -> pendingShot = c.bow }
        clicks.clear(); if (later.isNotEmpty()) { val due = later.filter { it.at <= now }; later.removeAll(due.toSet()); due.forEach { EngineerClient.safely("p3sim bow") { it.run() } } }
        live.removeAll { it.isRemoved }; live.filter { it.tickCount > 100 }.forEach { it.discard() }; history.addLast(aim(p)); while (history.size > 40) history.removeFirst()
    }
    private fun past(p: ServerPlayer) = Fight.pingTicks.let { d -> if (d <= 0 || history.isEmpty()) aim(p) else history[(history.size - d).coerceAtLeast(0)] }
    private fun fire(p: ServerPlayer, bow: String, nasty: Boolean, a: Aim, power: Float = 1f) {
        val now = Fight.serverTick; val r = java.util.Random(); val noise = Vec3(r.nextGaussian(), r.nextGaussian(), r.nextGaussian()).scale(0.0075)
        val duplex = Random.nextDouble().let { if (it < 0.39) 3 else if (it < 0.91) 4 else 5 }; var dupIdx = 0; val dupShift = if (Random.nextDouble() < 42.0 / 64.0) 0 else if (Random.nextBoolean()) 1 else -1
        for (arrow in ShotPlan.plan(bow, a.pos, a.yaw, a.pitch, a.crouch, Hydra.stacks, noise, duplex, 3.0 * power)) {
            if (arrow.delay == 0) launch(arrow.from, arrow.at, arrow.v, owner = if (arrow.owned) p else null, onHit = if (bow == EXPLOSIVE && arrow.owned) ({ h -> explode(h.location) }) else null)?.let { if (arrow.owned && bow in DRAWN && power >= 1f) it.isCritArrow = true }
            else { val delay = arrow.delay + (if (bow in ShotPlan.DUPLEX && dupIdx++ == 1) dupShift else 0); later += Later(now + delay) { launch(arrow.from, arrow.at, arrow.v); if (bow in ShotPlan.DUPLEX) sound(SoundEvents.ARROW_SHOOT, SoundSource.MASTER, 0.5f, 0.7f, Vec3(Mth.floor(arrow.at.x) + 0.5, Mth.floor(arrow.at.y) + 0.5, Mth.floor(arrow.at.z) + 0.5)) } }
        }
        sound(SoundEvents.ARROW_SHOOT, SoundSource.NEUTRAL, 1f, 1f / (Random.nextFloat() * 0.4f + 1.2f) + 0.5f * power); SimItems.quiverShot(); if (bow !in SHORTBOWS) return
        val cd = if (nasty) NASTY_BITE_COOLDOWN.also { biteReady = now + it } else P3Sim.shortbowCooldown.also { shotReady = now + it }; p.cooldowns.addCooldown(p.mainHandItem, cd)
    }
    fun launch(from: Vec3, at: Vec3, v: Vec3, owner: ServerPlayer? = null, onHit: ((HitResult) -> Unit)? = null): SimArrow? {
        val level = Sim.level
        if (from != at) {
            val block = level.clip(ClipContext(from, at, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, owner ?: Sim.player!!)); val end = if (block.type == HitResult.Type.MISS) at else block.location
            val boss = level.getEntitiesOfClass(LivingEntity::class.java, AABB(from, end).inflate(1.0)) { isBoss(it) }.filter { !immune(it) }.mapNotNull { w -> w.boundingBox.inflate(0.3).clip(from, end).map { w to it }.orElse(null) }.minByOrNull { it.second.distanceToSqr(from) }
            if (boss != null) { hit(EntityHitResult(boss.first, boss.second), onHit); return null }
            if (block.type != HitResult.Type.MISS) { level.playSound(null, from.x, from.y, from.z, SoundEvents.ARROW_HIT, SoundSource.NEUTRAL, 1f, Mth.floor(1.2f / (Random.nextFloat() * 0.2f + 0.9f) * 63f) / 63f); hit(block, onHit); return null }
        }
        val shooter = Sim.acting ?: owner; val all = Sim.toAll
        val a = SimArrow(level, at.x, at.y, at.z) { _, h -> Sim.asPlayer(shooter, all) { hit(h, onHit) } }.apply { immune = ::immune; if (owner != null) setOwner(owner); pickup = AbstractArrow.Pickup.DISALLOWED; deltaMovement = v; yRot = Math.toDegrees(atan2(v.x, v.z)).toFloat(); xRot = Math.toDegrees(atan2(v.y, sqrt(v.x * v.x + v.z * v.z))).toFloat(); yRotO = yRot; xRotO = xRot }
        Sim.spawn(a); live += a; return a
    }
    fun immune(e: Entity) = e is LivingEntity && e.invulnerableTime > 10; private fun isBoss(e: Entity) = e is WitherBoss && e.isAlive && e.entityTags().contains(Sim.TAG)
    private fun hit(h: HitResult, onHit: ((HitResult) -> Unit)?) { when (h) { is BlockHitResult -> (Fight.phase as? GoldorPhase)?.devices?.target?.hit(h.blockPos); is EntityHitResult -> { Hydra.hit(Fight.serverTick); sound(SoundEvents.ARROW_HIT_PLAYER, SoundSource.NEUTRAL, 1f, 0.8f) } }; onHit?.invoke(h) }
    private fun explode(at: Vec3) { Sim.sound(SoundEvents.GENERIC_EXPLODE, 1f, 0.8f + Random.nextFloat() * 0.18f, at, SoundSource.MASTER); Sim.level.sendParticles(ParticleTypes.EXPLOSION, at.x, at.y, at.z, 1, 0.0, 0.0, 0.0, 0.0); (Fight.phase as? GoldorPhase)?.let { g -> g.gateNear(at, 2.0).takeIf { it > 0 }?.let { g.blowGate(it, Sim.me) } } }
    private fun sound(s: SoundEvent, source: SoundSource, volume: Float, pitch: Float, at: Vec3? = null) { val p = Sim.player ?: return; Sim.level.playSound(null, at?.x ?: p.x, at?.y ?: p.y, at?.z ?: p.z, s, source, volume, Mth.floor(pitch * 63f) / 63f) }

    object Hydra {
        var stacks by perPlayer { 0 }; private set; private var lastGain by perPlayer { -100 }; private var nextLoss by perPlayer { Int.MAX_VALUE }; private var period by perPlayer { 0 }; private var grid by perPlayer { Random.nextInt(20) }; private var shown by perPlayer { 0 }
        private val pieces get() = P3Sim.terrorPieces; private fun periodNow() = ((if (pieces >= 4) 10 else if (pieces == 3) 7 else 4) + 1) * 20
        fun reset() { stacks = 0; lastGain = -100; nextLoss = Int.MAX_VALUE; shown = 0; grid = Random.nextInt(20); start() }
        fun start() { stacks = if (pieces > 0) P3Sim.hydraStart else 0; period = periodNow(); nextLoss = Fight.serverTick + period }
        fun hit(now: Int) { if (pieces > 0 && now - lastGain >= 4) { lastGain = now; period = periodNow(); nextLoss = now + period; if (stacks < 10) stacks++ } }
        fun tick(p: ServerPlayer, now: Int) { if (pieces == 0) stacks = 0; if (pieces > 0 && stacks > 0 && now >= nextLoss) { stacks--; nextLoss += period }; if ((now - grid).mod(20) % 10 != 0) return; if (stacks > 0) p.sendSystemMessage(Component.literal(if (stacks >= 10) "§6§l10⁑§r" else "§6$stacks⁑"), true) else if (shown > 0) p.sendSystemMessage(Component.empty(), true); shown = stacks }
    }
}

class SimArrow(level: Level, x: Double, y: Double, z: Double, private val whenHit: (SimArrow, HitResult) -> Unit) : Arrow(level, x, y, z, ItemStack(Items.ARROW), null) {
    var immune: (Entity) -> Boolean = { false }; private var removeAt = -1; override fun tick() { if (removeAt >= 0 && tickCount >= removeAt) discard() else super.tick() }
    override fun canHitEntity(entity: Entity) = removeAt < 0 && entity.isAlive && entity is WitherBoss && entity.entityTags().contains(Sim.TAG)
    override fun findHitEntities(from: Vec3, to: Vec3): Collection<EntityHitResult> = ProjectileUtil.getManyEntityHitResult(level(), this, from, to, boundingBox.expandTowards(deltaMovement).inflate(1.0), { canHitEntity(it) }, 0.3f, ClipContext.Block.COLLIDER, false, true)
    override fun hitTargetOrDeflectSelf(hitResult: HitResult): ProjectileDeflection {
        if (removeAt >= 0) return ProjectileDeflection.NONE
        if (hitResult.type == HitResult.Type.ENTITY) {
            setNoGravity(true); if (immune((hitResult as EntityHitResult).entity)) { val speed = 0.29 + Random.nextDouble() * 0.03; val yaw = Math.toRadians(yRot.toDouble() + (if (Random.nextBoolean()) 172.0 else -172.0)); deltaMovement = Vec3(sin(yaw) * speed, 0.0, cos(yaw) * speed); yRot = Math.toDegrees(yaw).toFloat(); yRotO = yRot; removeAt = tickCount + 9 + Random.nextInt(2); return ProjectileDeflection.NONE }
            EngineerClient.safely("p3sim arrow hit") { whenHit(this, hitResult) }; deltaMovement = Vec3.ZERO; removeAt = tickCount + 1 + Random.nextInt(2); return ProjectileDeflection.NONE
        }
        return super.hitTargetOrDeflectSelf(hitResult).also { if (hitResult.type == HitResult.Type.BLOCK) { EngineerClient.safely("p3sim arrow hit") { whenHit(this, hitResult) }; discard() } }
    }
}

object ShotPlan {
    class Planned(val from: Vec3, val at: Vec3, val v: Vec3, val owned: Boolean, val delay: Int)
    private const val G = 0.05; private const val RIGHT = 0.01745; val DUPLEX = setOf(Bows.MOSQUITO, Bows.LAST_BREATH); private val HYDRA = doubleArrayOf(-8.0, 8.0); private val SIDES = doubleArrayOf(5.5, -5.5, 5.5, -5.5)
    private val HYDRA_C = DoubleArray(2) { cos(Math.toRadians(HYDRA[it])) }; private val HYDRA_S = DoubleArray(2) { sin(Math.toRadians(HYDRA[it])) }; private val SIDES_C = DoubleArray(4) { cos(Math.toRadians(SIDES[it])) }; private val SIDES_S = DoubleArray(4) { sin(Math.toRadians(SIDES[it])) }
    fun look(yaw: Float, pitch: Float): Vec3 = SimItems.lookVec(yaw, pitch)
    class Arrows {
        var n = 0; val from = DoubleArray(3 * MAX); val at = DoubleArray(3 * MAX); val v = DoubleArray(3 * MAX); val dFrom = DoubleArray(MAX); val dAt = DoubleArray(MAX); val dV = DoubleArray(9 * MAX); val delay = IntArray(MAX); val owned = BooleanArray(MAX)
        internal fun add(fx: Double, fy: Double, fz: Double, ax: Double, ay: Double, az: Double, vx: Double, vy: Double, vz: Double, dFrom: Double, dAt: Double, owned: Boolean, delay: Int): Int {
            val i = n++; from[3 * i] = fx; from[3 * i + 1] = fy; from[3 * i + 2] = fz; at[3 * i] = ax; at[3 * i + 1] = ay; at[3 * i + 2] = az; v[3 * i] = vx; v[3 * i + 1] = vy; v[3 * i + 2] = vz; this.dFrom[i] = dFrom; this.dAt[i] = dAt; this.owned[i] = owned; this.delay[i] = delay; return i
        }
        companion object { const val MAX = 9 }
    }
    fun plan(bow: String, pos: Vec3, yaw: Float, pitch: Float, crouch: Boolean, stacks: Int, noise: Vec3, duplexDelay: Int, speed: Double = 3.0): List<Planned> {
        val a = Arrows(); planInto(a, bow, pos.x, pos.y, pos.z, yaw, pitch, crouch, stacks, noise.x, noise.y, noise.z, duplexDelay, speed)
        return List(a.n) { i -> Planned(Vec3(a.from[3 * i], a.from[3 * i + 1], a.from[3 * i + 2]), Vec3(a.at[3 * i], a.at[3 * i + 1], a.at[3 * i + 2]), Vec3(a.v[3 * i], a.v[3 * i + 1], a.v[3 * i + 2]), a.owned[i], a.delay[i]) }
    }
    fun planInto(out: Arrows, bow: String, px: Double, py: Double, pz: Double, yaw: Float, pitch: Float, crouch: Boolean, stacks: Int, nx: Double, ny: Double, nz: Double, duplexDelay: Int, speed: Double = 3.0) {
        out.n = 0; val k = 1 + 0.01 * stacks; val yr = Math.toRadians(yaw.toDouble()); val pr = Math.toRadians(pitch.toDouble()); val cy = cos(yr); val sy = sin(yr); val cp = cos(pr); val sp = sin(pr)
        val dx = -sy * cp; val dy = -sp; val dz = cy * cp; val ux = (dx + nx) * speed; val uy = (dy + ny) * speed; val uz = (dz + nz) * speed
        val fx = px - cy * RIGHT; val fy = py + (if (crouch) 1.27 else 1.62) - 0.1; val fz = pz - sy * RIGHT; val p1x = fx + ux; val p1y = fy + uy; val p1z = fz + uz
        val mx = 0.99 * ux * k; val my = (0.99 * uy - G) * k; val mz = 0.99 * uz * k; val dm = 0.99 * k * speed
        diag(out, out.add(fx, fy, fz, p1x, p1y, p1z, mx, my, mz, 0.0, speed, owned = true, delay = 0), dm)
        if (stacks >= 10) for (h in 0 until 2) { val c = HYDRA_C[h]; val s = HYDRA_S[h]; val o = 9 * out.add(p1x, p1y, p1z, p1x, p1y, p1z, mx * c - mz * s, my, mx * s + mz * c, speed, speed, owned = false, delay = 0); val d = out.dV; d[o] = dm * c; d[o + 1] = 0.0; d[o + 2] = -dm * s; d[o + 3] = 0.0; d[o + 4] = dm; d[o + 5] = 0.0; d[o + 6] = dm * s; d[o + 7] = 0.0; d[o + 8] = dm * c }
        if (bow == Bows.TERMINATOR) { val ml = sqrt(mx * mx + my * my + mz * mz); val gx = dm * mx / ml; val gy = dm * my / ml; val gz = dm * mz / ml; for (t in 0 until 4) { val c = SIDES_C[t]; val s = SIDES_S[t]; val rx = dx * c - dz * s; val rz = dx * s + dz * c; val o = 9 * out.add(p1x, p1y - 0.5, p1z, p1x, p1y - 0.5, p1z, rx * ml, dy * ml + G, rz * ml, speed, speed, owned = false, delay = 0); val d = out.dV; d[o] = rx * gx; d[o + 1] = rx * gy; d[o + 2] = rx * gz; d[o + 3] = dy * gx; d[o + 4] = dy * gy; d[o + 5] = dy * gz; d[o + 6] = rz * gx; d[o + 7] = rz * gy; d[o + 8] = rz * gz } }
        if (bow in DUPLEX) repeat(2) { diag(out, out.add(p1x, p1y, p1z, p1x, p1y, p1z, mx, my, mz, speed, speed, owned = false, delay = duplexDelay), dm) }
    }
    private fun diag(out: Arrows, i: Int, d: Double) { val o = 9 * i; for (r in 0 until 9) out.dV[o + r] = 0.0; out.dV[o] = d; out.dV[o + 4] = d; out.dV[o + 8] = d }
}

object Mage {
    private val BEAM_ITEMS = setOf("HYPERION", "WITHER_CLOAK", "STARRED_BONZO_STAFF", "BONZO_STAFF"); const val BEAM_RANGE = 40.0; private const val BEAM_GAP = 4; private const val SHEEP_COOLDOWN = 139; private const val SHEEP_LIFE = 60
    private var beamReady by perPlayer { 0 }; private val clicks: ArrayDeque<Int> by perPlayer { ArrayDeque() }; private var sheepReady by perPlayer { 0 }; private var readyNoted by perPlayer { true }
    class GhostSheep(level: Level) : Sheep(EntityTypes.SHEEP, level) { override fun isPickable() = false; override fun isPushable() = false; override fun canBeCollidedWith(other: Entity?) = false; override fun pushEntities() {} }
    private class Flying(val e: Sheep, val at: Int) { var boomAt = -1 }; private val sheep: ArrayList<Flying> by perPlayer { ArrayList() }
    fun isMage() = P3Sim.myClass == DungeonClass.MAGE || P3Sim.mageAll; fun beamItem(id: String?) = id in BEAM_ITEMS
    fun reset() { beamReady = 0; clicks.clear(); sheepReady = 0; readyNoted = true; sheep.forEach { it.e.discard() }; sheep.clear() }
    fun click(p: ServerPlayer) { if (!isMage()) return; val now = Fight.serverTick; if (now >= beamReady) { beamReady = now + BEAM_GAP; beam(p) }; clicks.addLast(now); while (clicks.size > 3) clicks.removeFirst(); if (clicks.size == 3 && clicks.zipWithNext().all { (a, b) -> b - a in 2..5 } && now >= sheepReady) { clicks.clear(); Fight.later(1, "guided sheep") { if (!p.isRemoved) launchSheep(p) } } }
    fun ability(p: ServerPlayer) { if (!isMage()) return; val now = Fight.serverTick; if (now < sheepReady) { Sim.chat("§cYour Regular Ability is currently on cooldown for ${(sheepReady - now + 19) / 20} more seconds."); return }; Sim.chat("§aUsed §6Guided Sheep§a!"); launchSheep(p) }
    private fun firstMob(from: Vec3, to: Vec3, p: ServerPlayer): Pair<LivingEntity, Vec3>? = Sim.level.getEntitiesOfClass(LivingEntity::class.java, AABB(from, to).inflate(1.0)) { it !== p && it.isAlive && it !is Player && it !is Mannequin && it !is ArmorStand && it !is Sheep && !it.isInvisible }.mapNotNull { e -> e.boundingBox.inflate(0.3).clip(from, to).orElse(null)?.let { e to it } }.minByOrNull { it.second.distanceToSqr(from) }
    private fun beam(p: ServerPlayer) {
        val eye = p.eyePosition; val dir = SimItems.lookVec(p.yRot, p.xRot); val far = eye.add(dir.scale(BEAM_RANGE)); val block = Sim.level.clip(ClipContext(eye, far, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p))
        var end = if (block.type == HitResult.Type.BLOCK) block.location else far; val mob = firstMob(eye, end, p)?.also { end = it.second }
        val start = eye.add(0.0, -0.2, 0.0).add(dir.scale(0.6)); val len = end.distanceTo(start); var d = 0.0; while (d <= len) { val at = start.add(dir.scale(d)); Sim.level.sendParticles(ParticleTypes.FIREWORK, at.x, at.y, at.z, 1, 0.0, 0.0, 0.0, 0.0); d += 0.5 }
        (Fight.phase as? P2Storm)?.beam(); mob?.first?.let { e -> p.connection.send(ClientboundHurtAnimationPacket(e)); Fight.later(1, "beam hit") { Sim.sound(if (e is WitherBoss) SoundEvents.WITHER_HURT else SoundEvents.GENERIC_HURT, 1f, 1f, p.position(), SoundSource.HOSTILE) } }
    }
    private fun launchSheep(p: ServerPlayer) { val now = Fight.serverTick; if (now >= sheepReady) { sheepReady = now + SHEEP_COOLDOWN; readyNoted = false; spawnSheep(p) } }
    internal fun spawnSheep(p: ServerPlayer) { val e = GhostSheep(Sim.level).apply { setNoAi(true); setNoGravity(true); isPermanentlyInvulnerable = true; isSilent = true; snapTo(p.x, p.y + 0.781, p.z, p.yRot, 0f); yHeadRot = p.yRot - 10f }; sheep += Flying(Sim.spawn(e), Fight.serverTick); Sim.sound(SoundEvents.GHAST_SHOOT, 0.3f, 1f, p.position(), SoundSource.HOSTILE) }
    fun tick() {
        val now = Fight.serverTick; if (!readyNoted && now >= sheepReady) { readyNoted = true; if (isMage()) Sim.chat("§6Guided Sheep §r§ais now available!") }; if (sheep.isEmpty()) return; val p = Sim.player; val it = sheep.iterator()
        while (it.hasNext()) {
            val f = it.next(); val e = f.e; if (e.isRemoved) { it.remove(); continue }; if (f.boomAt >= 0) { if (now > f.boomAt) { e.discard(); it.remove() }; continue }
            val v = (p?.let { SimItems.lookVec(it.yRot, it.xRot) } ?: e.deltaMovement.normalize()).scale(if (now - f.at in 4..6) 2.0 else 1.0); val from = e.position().add(0.0, 0.4, 0.0); val to = from.add(v)
            val block = Sim.level.clip(ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, e)); val mob = p?.let { firstMob(from, to, it) }; val stop = (mob?.second ?: block.takeIf { it.type == HitResult.Type.BLOCK }?.location)?.subtract(0.0, 0.4, 0.0)
            val at = stop ?: e.position().add(v); e.deltaMovement = v; e.snapTo(at.x, at.y, at.z, Math.toDegrees(atan2(-v.x, v.z)).toFloat(), 0f)
            if (stop != null || now - f.at >= SHEEP_LIFE) { f.boomAt = now; Sim.sound(SoundEvents.GENERIC_EXPLODE, 1f, 0.8f + Random.nextFloat() * 0.18f, at, SoundSource.MASTER); Sim.level.sendParticles(ParticleTypes.EXPLOSION, at.x, at.y + 0.5, at.z, 1, 0.0, 0.0, 0.0, 0.0); if (mob != null) Sim.chat("§7Your Guided Sheep hit §c1 §7enemy for §c0 §7damage."); (Fight.phase as? GoldorPhase)?.let { g -> g.gateNear(at, 2.0).takeIf { it > 0 }?.let { g.blowGate(it, Sim.me) } } }
        }
    }
}