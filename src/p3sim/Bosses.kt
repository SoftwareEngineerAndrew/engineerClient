package com.engineerclient.p3sim

import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.EngineerClient
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.*
import net.minecraft.server.level.*
import net.minecraft.sounds.*
import net.minecraft.tags.BlockTags
import net.minecraft.world.BossEvent
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.*
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.projectile.hurtingprojectile.*
import net.minecraft.world.item.*
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks as B
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.*
import java.util.*
import kotlin.math.*
import kotlin.random.Random

class BossWither(val name: String, at: Vec3, inv: Int = 1, armoured: Boolean = true, tagDelay: Int = 0) {
    val e: WitherBoss = SimWither(Sim.level).also { w -> w.setNoAi(true); w.isSilent = true; w.isPermanentlyInvulnerable = true; w.setNoGravity(true); w.invulnerableTicks = inv; w.health = if (armoured) 1f else w.maxHealth; w.snapTo(at.x, at.y, at.z, 0f, 0f); BossBar.hideOwn(w); Sim.spawn(w) }
    private var tag: ArmorStand? = null; private var speech: ArmorStand? = null; private var speechText = ""; private var speechUntil = -1; private var removed = false; var pos: Vec3 = at; private set
    init { live[name] = this; if (tagDelay <= 0) showTag() else Fight.later(tagDelay, "$name name") { if (!removed) showTag() } }
    private fun showTag() { tag = Sim.stand(pos.add(0.0, TAG_Y, 0.0), "§e\uFD3E §r§8\uE085§r§5\uE073 §r§c§l$name§r §e\uFD3F", true); if (Fight.serverTick < speechUntil) showSpeech() }
    fun speak(line: String) { if (removed) return; speechText = "§4§l$line"; speechUntil = Fight.serverTick + if (name == "Goldor") GOLDOR_SPEECH_TICKS else SPEECH_TICKS; speech?.discard(); speech = null; if (tag != null) showSpeech() }
    private fun showSpeech() { speech?.discard(); val s = Sim.stand(pos.add(0.0, SPEECH_Y, 0.0), speechText, true).also { speech = it }; Fight.later(speechUntil - Fight.serverTick, "$name speech end") { if (speech === s) { s.discard(); speech = null } } }
    fun armour(on: Boolean) { if (e.health > 0f) e.health = if (on) 1f else e.maxHealth }; val armoured get() = e.health > 0f && e.health <= e.maxHealth / 2
    fun dieAnim() { e.health = 0f; tag?.discard(); speech?.discard() }
    fun moveTo(p: Vec3, faceTo: Vec3? = null) { pos = p; val yaw = if (faceTo != null) Math.toDegrees(atan2(-(faceTo.x - p.x), faceTo.z - p.z)).toFloat() else e.yRot; e.snapTo(p.x, p.y, p.z, yaw, 0f); e.yHeadRot = yaw; e.yBodyRot = yaw; tag?.snapTo(p.x, p.y + TAG_Y, p.z, 0f, 0f); speech?.snapTo(p.x, p.y + SPEECH_Y, p.z, 0f, 0f) }
    fun step(target: Vec3, speed: Double, face: Vec3? = target): Boolean { val d = target.subtract(pos); val len = d.length(); if (len <= speed) { moveTo(target, face); return true }; moveTo(pos.add(d.scale(speed / len)), face); return false }
    fun remove() { removed = true; e.discard(); tag?.discard(); speech?.discard(); if (live[name] === this) live.remove(name) }
    companion object {
        const val TAG_Y = 3.6875; const val SPEECH_Y = 4.09375; const val SPEECH_TICKS = 41; const val GOLDOR_SPEECH_TICKS = 61
        private val live = HashMap<String, BossWither>(); fun speak(name: String, line: String) { live[name]?.takeIf { !it.removed && !it.e.isRemoved }?.speak(line) }
    }
}
class SimWither(level: Level) : WitherBoss(EntityTypes.WITHER, level) { override fun checkDespawn() {} }
object BossBar {
    private var bar: ServerBossEvent? = null; private val ownField by lazy { WitherBoss::class.java.declaredFields.firstOrNull { ServerBossEvent::class.java.isAssignableFrom(it.type) }?.apply { isAccessible = true } }
    fun show(name: String, progress: Float = 1f) { val b = bar ?: ServerBossEvent(UUID.randomUUID(), Sim.legacy(name), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS).also { bar = it }; b.name = Sim.legacy(name); b.progress = progress.coerceIn(0f, 1f); val all = Sim.players(); if (b.players.size != all.size || !b.players.containsAll(all)) { b.removeAllPlayers(); all.forEach(b::addPlayer) } }
    fun showTo(p: ServerPlayer) { bar?.let { if (p !in it.players) it.addPlayer(p) } }; fun progress(f: Float) { bar?.progress = f.coerceIn(0f, 1f) }
    fun resend() { val b = bar ?: return; for (p in b.players) p.connection.apply { send(ClientboundBossEventPacket.createUpdateNamePacket(b)); send(ClientboundBossEventPacket.createUpdateStylePacket(b)); send(ClientboundBossEventPacket.createUpdateProgressPacket(b)) } }
    val progress: Float get() = bar?.progress ?: 0f; fun hide() { bar?.removeAllPlayers(); bar = null }
    fun hideOwn(w: WitherBoss) { runCatching { (ownField?.get(w) as? ServerBossEvent)?.isVisible = false } }
}
internal fun closest(p: Vec3): Vec3 {
    var best = p; var bestD = Double.POSITIVE_INFINITY
    for (pl in Sim.players()) { val d = pl.position().distanceToSqr(p); if (d < bestD) { bestD = d; best = pl.position() } }
    for (b in Party.bots()) if (b.entity != null) { val d = b.pos.distanceToSqr(p); if (d < bestD) { bestD = d; best = b.pos } }; return best
}
fun lookingAt(at: Vec3, degrees: Double, range: Double): Boolean { val p = Sim.player ?: return false; val to = at.subtract(p.eyePosition); return to.length() <= range && p.getViewVector(1f).dot(to.normalize()) >= cos(Math.toRadians(degrees)) }

class P1Maxor : Fight.Phase("P1") {
    override val restart get() = Fight.Start.P1; private lateinit var maxor: BossWither
    private inner class Top(val side: Int, stands: Boolean) {
        val e = spawnCrystal(TOPS[side]); var name: ArmorStand? = null; var click: ArmorStand? = null; init { if (stands) labels() }
        fun labels() { if (name == null && !e.isRemoved) { name = Sim.stand(TOPS[side].add(0.0, 0.125, 0.0), "§bEnergy Crystal", false); click = Sim.stand(TOPS[side].add(0.0, -0.25, 0.0), "§e§lCLICK HERE", false) } }
        fun owns(x: Entity) = x === e || x === name || x === click; fun remove() { e.discard(); name?.discard(); click?.discard() }
    }
    private inner class Pylon(val side: Int) {
        var crystal: EndCrystal? = null; var placedAt = -1; var top: ArmorStand? = null; var bottom: ArmorStand? = null; val placed get() = crystal != null
        fun open() { if (top == null) { top = Sim.stand(PYLONS[side].add(0.0, -0.875, 0.0), "§cEnergy Crystal Missing", false); bottom = Sim.stand(PYLONS[side].add(0.0, -1.25, 0.0), "§e§lCLICK HERE", false) } }
        fun set(a: String, b: String) { listOf(top to a, bottom to b).forEach { (s, t) -> s?.let { it.setCustomName(Sim.legacy(t)); it.isCustomNameVisible = t.isNotEmpty() } } }
        fun owns(x: Entity) = x === crystal || x === top || x === bottom; fun clear() { crystal?.discard(); crystal = null }; fun remove() { clear(); top?.discard(); bottom?.discard(); top = null; bottom = null }
    }
    private inner class Carrier(val bot: Party.Bot, val side: Int) { var holding = false; var leaveAt = 5 + Random.nextInt(20); var pylon = side; var fetch = side }
    private val tops = arrayOfNulls<Top>(2); private val pylons = arrayOf(Pylon(0), Pylon(1)); private val carriers = ArrayList<Carrier>()
    private var lure: Party.Bot? = null; private var healer: Party.Bot? = null; private var archer: Party.Bot? = null
    private val carryingBy = perPlayer { 0 }; private var carrying by carryingBy; private var crystalSlot by perPlayer { -1 }
    private val placeTimes = ArrayList<Int>(); private val pending = HashMap<Int, String>(); private val clicked = HashSet<Int>()
    private var open = false; private var chargeAt = -1; private var beacon = false; private var hits = 0; private var lastHit = -1000; private var stunned = false; private var enrageAt = -1; private var moveAt = MOVE; private var stunLines = 0
    private var tauntAt = -1; private var killAt = -1; private var health = 1f; private var healthFloor = 1f; private var healthRate = 0f
    private val lights = HashMap<Int, MutableList<Pair<BlockPos, Boolean>>>(); private var centreLit = false; private val skullTauntAt = if (Random.nextInt(100) < 11) 436 + Random.nextInt(12) else -1; private var handed = false; private var belowAt = -1

    override fun start() {
        if (Sim.players().isEmpty()) return; Spots.P1.let { s -> Sim.forEachPlayer { p -> Sim.tp(p, s.x, s.y, s.z, s.yaw, s.pitch); SimItems.giveHotbar(p, p3 = false) } }
        BossBar.show("§c§lMaxor", 1f); Sim.boss("Maxor", "WELL! WELL! WELL! LOOK WHO'S HERE!", at = null)
        Blocks.extra("anims-p124.json", "p1stripStart")?.getAsJsonArray("blocks")?.forEach { e -> val a = e.asJsonArray; val p = BlockPos(a[0].asInt, a[1].asInt, a[2].asInt); if (p !in COLUMN) Blocks.set(p, Arena.parse(a[3].asString)) }
        Blocks.play("p1strip", exclude = COLUMN); Party.standAt(listOf(Vec3(71.5, 221.0, 16.5), Vec3(75.5, 221.0, 16.5), Vec3(69.5, 221.0, 18.5), Vec3(77.5, 221.0, 18.5)))
        val bots = if (P3Sim.bots) Party.bots().filter { it.entity != null } else emptyList(); fun of(c: DungeonClass) = bots.firstOrNull { it.clazz == c }
        of(DungeonClass.BERSERK)?.let { carriers += Carrier(it, 0) }; of(DungeonClass.MAGE)?.let { carriers += Carrier(it, 1) }; lure = of(DungeonClass.TANK); healer = of(DungeonClass.HEALER); archer = of(DungeonClass.ARCHER)
    }
    override fun stop() { tops.forEach { it?.remove() }; pylons.forEach { it.remove() }; if (::maxor.isInitialized && !handed) maxor.remove(); Blocks.stop("p1strip"); Sim.forEachPlayer { if (carrying > 0) { carrying = 0; giveBackMenu() } } }
    private fun check() = t % 10 == 0; private fun charged() = chargeAt in 0..t; private fun inBeam() = maxor.pos.y >= 225.0 && hypot(maxor.pos.x - BEAM.x, maxor.pos.z - BEAM.z) <= 3.5; private fun inAbility() = tauntAt >= 0 && t in (tauntAt - 1) until (tauntAt + 62)

    override fun tick() {
        when (t) {
            5 -> { maxor = BossWither("Maxor", Vec3(73.0, 226.0, 53.0), inv = 200, tagDelay = 17); maxor.speak("WELL! WELL! WELL! LOOK WHO'S HERE!"); for (i in 0..1) tops[i] = Top(i, false) }
            28 -> tops.forEach { it?.labels() }; 42 -> Sim.boss("Maxor", "I'VE BEEN TOLD I COULD HAVE A BIT OF FUN WITH YOU."); 84 -> Sim.boss("Maxor", "DON'T DISAPPOINT ME, I HAVEN'T HAD A GOOD FIGHT IN A WHILE.")
            OPEN -> { open = true; Blocks.set(73, 221, 73, B.AIR.defaultBlockState()); Blocks.set(73, 222, 73, B.AIR.defaultBlockState()); pylons.forEach { it.open() }; Sim.note("The pylons take crystals now: pick one up on top, right-click a pylon (or let the bots).") }
            BEACON -> { beacon = true; Blocks.set(73, 221, 73, B.BEACON.defaultBlockState()) }
        }
        lights.remove(t)?.forEach { (p, on) -> lamp(p, on) }; if (!::maxor.isInitialized) return; if ((t + 3) % 20 == 0) BossBar.progress(health)
        if (killAt >= 0) return killed(); bots(); if (open && t % 10 == 1) { pending.forEach { (i, by) -> place(i, by) }; pending.clear() }
        if (t == chargeAt) Sim.chat("§aThe Energy Laser is charging up!"); if (check()) column(); if (t == tauntAt) Sim.boss("Maxor", TAUNTS_A.random()); if (t == skullTauntAt && !stunned && !inAbility()) Sim.boss("Maxor", TAUNTS_SKULL.random())
        if (stunned && t == enrageAt) { Sim.chat("§c⚠ Maxor is enraged! ⚠"); stunned = false; moveAt = t + 1 + Random.nextInt(5); tauntAt = t + 161 + Random.nextInt(4); health = 0.25f; maxor.armour(true) }
        if (t == BEACON - 1 && tauntAt < 0) tauntAt = BEACON + 161; if (stunned) { maxor.armour(Random.nextInt(25) == 0); health = maxOf(healthFloor, health - healthRate) }
        val target = closest(maxor.pos).add(0.0, 1.0, 0.0)
        if (stunned) maxor.moveTo(maxor.pos, maxor.pos.add(0.0, 0.0, 1.0)) else if (t >= moveAt) { val d = maxor.pos.distanceTo(target); if (d > 3.0) maxor.step(target, min(0.9, 0.24 + 0.02 * d)) else maxor.moveTo(maxor.pos, target) } else maxor.moveTo(maxor.pos, target)
        if (check() && charged() && beacon && inBeam()) hit()
    }
    private fun spawnCrystal(at: Vec3) = Sim.spawn(EndCrystal(EntityTypes.END_CRYSTAL, Sim.level).apply { setShowBottom(false); isPermanentlyInvulnerable = true; snapTo(at.x, at.y, at.z, 0f, 0f) })
    fun useCrystal(c: Entity): Boolean {
        tops.firstOrNull { it != null && it.owns(c) }?.let { top -> if (killAt >= 0) return true; top.remove(); tops[top.side] = null; carrying++; val me = Sim.me; Sim.everyone { Sim.chat("§b$me§r§a picked up an §r§bEnergy Crystal§r§a!") }; holdCrystal(); return true }
        val pylon = pylons.firstOrNull { it.owns(c) } ?: return false; if (pylon.placed || pylon.side in pending || pylon.side in clicked || killAt >= 0) return true
        if (carrying <= 0) Sim.chat("§cYou do not current have an §r§bEnergy Crystal§r§c! Find one and bring it here!") else usePylon(PYLONS[pylon.side]); return true
    }
    fun usePylon(at: Vec3): Boolean {
        if (carrying <= 0 || !open || killAt >= 0) return false; val i = PYLONS.indexOfFirst { hypot(it.x - at.x, it.z - at.z) < 3.5 && abs(it.y - at.y) < 4 }
        if (i < 0 || pylons[i].placed || i in pending || i in clicked) return false; carrying--; clicked += i; Fight.afterPing("maxor place") { clicked -= i; if (killAt < 0) place(i, Sim.me) }; return true
    }
    private fun holdCrystal() {
        val p = Sim.player ?: return; val inv = p.inventory; if (crystalSlot < 0) crystalSlot = (0..8).firstOrNull { SimItems.idOf(inv.getItem(it)) == "SKYBLOCK_MENU" } ?: 8
        inv.setItem(crystalSlot, ItemStack(Items.NETHER_STAR).apply { set(DataComponents.CUSTOM_NAME, Component.literal("§bEnergy Crystal").withStyle { it.withItalic(false) }); set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putString("id", "MAXOR_ENERGY_CRYSTAL"); putBoolean("p3sim", true) })) })
        inv.selectedSlot = crystalSlot; p.connection.send(ClientboundSetHeldSlotPacket(crystalSlot)); p.inventoryMenu.broadcastChanges()
    }
    private fun giveBackMenu() { val p = Sim.player ?: return; val slot = crystalSlot.takeIf { it >= 0 } ?: return; crystalSlot = -1; if (SimItems.idOf(p.inventory.getItem(slot)) == "MAXOR_ENERGY_CRYSTAL") p.inventory.setItem(slot, SimItems.MENU); p.inventoryMenu.broadcastChanges() }
    private fun place(i: Int, by: String) {
        val pylon = pylons[i]; if (pylon.placed) return; pylon.crystal = spawnCrystal(PYLONS[i]); pylon.placedAt = t; if (by == Sim.me && carrying == 0) giveBackMenu()
        val x = 1 + placeTimes.count { t >= it + 28 }; placeTimes += t; Sim.everyone { Sim.chat(if (x >= 2) "§a$x/2 Energy Crystals are now active!" else "§c$x§r§a/2 Energy Crystals are now active!") }
        val c = pylon.crystal; Fight.later(20, "maxor pylon active") { if (Fight.phase === this && pylon.crystal === c && c != null) pylon.set("§aCrystal Active", "") }
        light(t, i, true, !centreLit); centreLit = true; if (pylons.all { it.placed } && chargeAt < 0) chargeAt = t + 28
    }
    private fun light(at: Int, side: Int, on: Boolean, centre: Boolean) { fun q(tick: Int, p: BlockPos) { if (tick <= t) lamp(p, on) else { lights.getOrPut(tick) { ArrayList() } += p to on } }; FLOORS[side].forEachIndexed { i, p -> q(at + i, p) }; CEILINGS[side].forEachIndexed { j, p -> q(at + 19 + j, p) }; if (centre) CENTRE.forEachIndexed { k, p -> q(at + 24 + k, p) } }
    private fun lamp(p: BlockPos, on: Boolean) = Blocks.set(p, (if (on) B.SEA_LANTERN else B.COAL_BLOCK).defaultBlockState())
    private fun column() { val n = placeTimes.count { t >= it + 28 }; val state = (when { charged() && beacon -> B.STAINED_GLASS.red(); n >= 1 -> B.STAINED_GLASS.yellow(); else -> B.STAINED_GLASS.black() }).defaultBlockState(); for (y in (if (t >= BEACON + 120) 222 else 223)..224) { val p = BlockPos(73, y, 73); if (Blocks.get(p) != state) Blocks.set(p, state) } }
    private fun bots() {
        lure?.let { if (t >= 5) Sim.stepBot(it, LURE, 0.7) }
        for (c in carriers) {
            if (c.bot.entity == null) continue
            if (!c.holding) {
                if (c.leaveAt == Int.MAX_VALUE && carryingBy.values().all { it == 0 } && open) (0..1).firstOrNull { s -> tops[s] != null && carriers.none { it.side == s } && t >= maxOf(OPEN, lastHit + 40) + 60 }?.let { c.fetch = it; c.leaveAt = t }
                if (t < c.leaveAt) continue; val top = tops[c.fetch]; if (Sim.stepBot(c.bot, TOP_STANDS[c.fetch], 0.7) && top != null) { top.remove(); tops[top.side] = null; c.holding = true; Sim.chat("§a${c.bot.name}§r§a picked up an §r§bEnergy Crystal§r§a!") }
            } else {
                if (pylons[c.pylon].placed || c.pylon in clicked || (c.pylon in pending && pending[c.pylon] != c.bot.name)) c.pylon = 1 - c.pylon
                if (Sim.stepBot(c.bot, PYLON_STANDS[c.pylon], 0.7) && open && !pylons[c.pylon].placed && c.pylon !in pending && c.pylon !in clicked) { pending[c.pylon] = c.bot.name; c.holding = false; c.leaveAt = Int.MAX_VALUE }
            }
        }
    }
    private fun restoreMissing(had: Int) { if (had > 0 && killAt < 0) { val botHeld = carriers.filter { it.holding }.map { it.fetch }; (0..1).filter { tops[it] == null && !pylons[it].placed && it !in pending && it !in clicked && it !in botHeld }.drop(carryingBy.values().sum()).take(had).forEach { tops[it] = Top(it, true) } } }
    fun botsChanged() { val gone = carriers.filter { it.bot.entity == null }; if (gone.isNotEmpty()) { carriers.removeAll(gone.toSet()); restoreMissing(gone.count { it.holding }) }; if (lure?.entity == null) lure = null }
    fun playerLeft(p: ServerPlayer) = Sim.asPlayer(p) { val had = carrying; if (had > 0) { carrying = 0; restoreMissing(had) } }
    private fun hit() {
        hits++; lastHit = t; chargeAt = -1; val at = t
        if (hits == 1) { health = 0.95f; healthFloor = 0.30f + Random.nextFloat() * 0.35f; healthRate = 0.004f + Random.nextFloat() * 0.006f } else { health = 0.12f + Random.nextFloat() * 0.08f; healthFloor = 0.01f; healthRate = 0.01f }
        carriers.forEach { if (!it.holding) { it.fetch = it.side; it.leaveAt = at + 15 + Random.nextInt(10) } }
        Fight.later(40, "maxor lines dark") { if (Fight.phase === this) { light(t, 0, false, true); light(t, 1, false, false); centreLit = false } }
        Fight.later(40, "maxor crystals") { if (Fight.phase === this) for (i in 0..1) if (tops[i] == null) tops[i] = Top(i, true) }
        Fight.later(41, "maxor pylons") { if (Fight.phase === this && killAt < 0) pylons.forEach { if (it.placed && it.placedAt <= at) { it.clear(); it.set("§cEnergy Crystal Missing", "§e§lCLICK HERE") } }; placeTimes.removeAll { it <= at } }
        if (hits >= 2) killAt = t + if (P3Sim.bots) 1 + Random.nextInt(9) else 8 + Random.nextInt(8)
        if (inAbility()) Fight.later(tauntAt + 62 - t, "maxor late stun") { if (Fight.phase === this || handed) stunLine(); if (Fight.phase === this && killAt < 0) freeze() } else { freeze(); Fight.later(STUN_LINE, "maxor stun line") { if (Fight.phase === this || handed) stunLine() } }
    }
    private fun stunLine() { stunLines++; Sim.boss("Maxor", if (Random.nextBoolean()) "THAT BEAM! IT HURTS! IT HURTS!!" else "YOU TRICKED ME!"); val at = t; if (stunLines == 2 || hits >= 2) Fight.later(82, "too young") { if ((Fight.phase === this || handed) && (killAt < 0 || at + 82 < killAt + 80)) Sim.boss("Maxor", "I'M TOO YOUNG TO DIE AGAIN!") } }
    private fun freeze() { stunned = true; if (tauntAt > t) tauntAt = -1; if (hits < 2) enrageAt = t + (if (P3Sim.bots && Random.nextInt(5) != 0) 6 + Random.nextInt(7) else 100 + Random.nextInt(100)).coerceAtMost(240) }
    private fun killed() {
        val since = t - killAt; if (since == 0) { health = 0f; maxor.armour(false); Blocks.set(73, 221, 73, B.BEDROCK.defaultBlockState()); pylons.forEach { it.remove() }; Blocks.stop("p1strip"); Sim.forEachPlayer { if (carrying > 0) { carrying = 0; giveBackMenu() } } }
        if (since == STORM_AFTER - 3) Blocks.play("p1end", skip = -24); if (since == 59) maxor.dieAnim()
        if (P3Sim.bots) (listOfNotNull(healer, archer, lure) + carriers.map { it.bot }).forEachIndexed { i, b -> if (b.entity != null && since >= DROPS.getOrElse(i) { 35 + 5 * i }) Sim.stepBot(b, DROP_SPOTS.getOrElse(i) { DROP_SPOTS.last() }, 1.5) }
        if (belowAt < 0 && (Sim.players().any { it.y < 196.0 } || Party.bots().any { it.entity != null && it.pos.y < 196.0 })) belowAt = since
        if (since >= STORM_AFTER && belowAt >= 0 && since >= belowAt + 2) { handed = true; val body = maxor; Fight.later(80 - since, "maxor despawn") { body.remove() }; Fight.begin(P2Storm()) }
    }
    fun status() = when { killAt >= 0 -> "Maxor dead"; hits > 0 -> "Hits $hits/2" + if (stunned) " (stunned)" else ""; else -> "Crystals ${pylons.count { it.placed }}/2" + if (carrying > 0) " (carrying)" else "" }
    private companion object {
        const val OPEN = 80; const val BEACON = OPEN + 40; const val MOVE = 84; const val STUN_LINE = 6; const val STORM_AFTER = 62
        val TAUNTS_A = listOf("YOUR WEAPONS CAN'T PIERCE THROUGH MY SHIELD!", "YOUR MOBILITY TRICKS DON'T WORK IN MY DOMAIN!", "I HOPE YOU LIKE EXPLOSIONS TOO!", "MY MINIONS WILL HAVE TO WIPE THE FLOOR AFTER I'M DONE WITH YOU ALL!")
        val TAUNTS_SKULL = listOf("How about you taste some rapid fire Wither Skulls!", "Time for me to blast you away for good!", "Eat Wither Skulls, scum!"); val DROPS = listOf(7, 17, 26, 35)
        val BEAM = Vec3(73.5, 226.0, 73.5); val LURE = Vec3(73.6, 225.0, 77.2); val TOPS = listOf(Vec3(64.5, 238.375, 50.5), Vec3(82.5, 238.375, 50.5)); val PYLONS = listOf(Vec3(52.5, 224.375, 41.5), Vec3(94.5, 224.375, 41.5))
        val TOP_STANDS = listOf(Vec3(63.5, 238.0, 49.5), Vec3(83.5, 238.0, 49.5)); val PYLON_STANDS = listOf(Vec3(51.8, 224.0, 40.6), Vec3(95.9, 224.0, 40.4))
        val DROP_SPOTS = listOf(Vec3(96.5, 165.0, 41.5), Vec3(36.5, 170.0, 90.5), Vec3(73.5, 169.0, 60.5), Vec3(73.5, 169.0, 45.5), Vec3(73.5, 169.0, 50.5)); val COLUMN = (221..224).mapTo(HashSet()) { BlockPos(73, it, 73) }
        val FLOORS = listOf((56..64).map { BlockPos(it, 221, 41) } + (42..51).map { BlockPos(64, 221, it) }, (45..48).map { BlockPos(94, 221, it) } + (93 downTo 82).map { BlockPos(it, 221, 48) } + (49..51).map { BlockPos(82, 221, it) })
        val CEILINGS = listOf((68..72).map { BlockPos(it, 236, 64) }, (78 downTo 74).map { BlockPos(it, 236, 64) }); val CENTRE = listOf(BlockPos(73, 236, 64)) + (65..69).map { BlockPos(73, 236, it) }
    }
}

class P2Storm : Fight.Phase("P2") {
    override val restart get() = Fight.Start.P2; private lateinit var storm: BossWither
    inner class Pillar(val name: String, val minX: Int, val minZ: Int, var bottom: Int, val pad: AABB?) {
        var steps = 0; var nextStep = -1; var lastStep = -1000; var floorAt = -1; var raising = false; var lowerTo = -1; var spent = false; var resetAt = -1
        val square get() = AABB(minX.toDouble(), 168.5, minZ.toDouble(), minX + 7.0, 170.5, minZ + 7.0); val centre get() = Vec3(minX + 3.5, 169.0, minZ + 3.5)
        fun under(p: Vec3) = square.contains(p); fun resting() = !spent && steps == 0 && floorAt < 0 && !raising && lowerTo < 0 && bottom > 169
    }
    private val pillars = listOf(Pillar("Purple", 97, 62, 175, AABB(111.0, 169.5, 91.0, 118.0, 171.5, 98.0)), Pillar("Yellow", 43, 62, 175, AABB(29.0, 169.5, 91.0, 36.0, 171.5, 98.0)), Pillar("Green", 43, 38, 175, AABB(29.0, 169.5, 9.0, 36.0, 171.5, 16.0)), Pillar("Red", 97, 38, 181, null))
    private val purple get() = pillars[0]; private val yellow get() = pillars[1]
    private val footprint: List<Pair<Int, Int>> by lazy { Blocks.extra("anims-p124.json", "pillars")?.getAsJsonArray("footprint")?.map { val a = it.asJsonArray; a[0].asInt to a[1].asInt } ?: (0..6).flatMap { x -> (0..6).map { z -> x to z } }.filter { (x, z) -> !((x == 0 || x == 6) && (z < 2 || z > 4)) && !((x == 1 || x == 5) && (z == 0 || z == 6)) } }
    private val ROUTE = listOf(Vec3(73.0, 183.0, 83.0), Vec3(43.0, 183.0, 53.0), Vec3(73.0, 183.0, 23.0), Vec3(103.0, 183.0, 53.0)); private val PARK = Vec3(102.375, 183.0, 52.375)
    private var leg = 0; private var crushes = 0; private var pinnedUntilBeam = false; private var pinnedAt = -1; private var enrageAt = -1; private var enragedAt = -1; private var takeoffAt = -1; private var crush2At = -1
    private var lastCrush: Pillar? = null; private var flyingToYellow = false; private var deadAt = -1; private var lightningAt = 548; private val LEAVE = 99; private val giga2 = 19 + Random.nextInt(2); private val lightning2At get() = lightningAt + 940
    private var chasing = false; private var laterChase = false; private var chaseSince = -1; private var handed = false; private var gigaDamage = 9350.0; private var nextTaunt = -1; private var nextFireball = -1; private var nextSkull = -1
    private val frenzyPhase = Random.nextInt(10); private var beamed = false; private val fields = ArrayList<Field>(); private val barPhase = Random.nextInt(20); private val botTo = HashMap<Party.Bot, Vec3>(); private val role = HashMap<String, Party.Bot>(); private var stuck: Pillar? = null; private var yellowPress = -1; private val mpos = BlockPos.MutableBlockPos()

    override fun start() {
        if (Fight.previous !is P1Maxor) Spots.PURPLE_PAD.let { s -> Sim.forEachPlayer { Sim.tp(it, s.x, s.y, s.z, s.yaw, s.pitch); SimItems.giveHotbar(it, p3 = false) } }
        storm = BossWither("Storm", Vec3(103.0, 188.0, 53.0)); line("Pathetic Maxor, just like expected."); startBots()
        val r = Random.nextDouble(); gigaDamage = Math.round(if (r < 0.5) 1783 + r * 2 * (9350 - 1783) else 9350 + (r - 0.5) * 2 * (18194 - 9350)).toDouble()
        val q = Random.nextDouble(); nextTaunt = if (q < 0.5) Random.nextInt(844, 848) else if (q < 0.85) Random.nextInt(848, 882) else Random.nextInt(882, 902); nextFireball = 75 + (Random.nextDouble().pow(2.0) * 150).toInt()
    }
    override fun stop() { if (::storm.isInitialized && !handed) storm.remove(); if (!handed) StormFx.clearSpeech() }; private fun line(text: String) = StormFx.line(storm, text)

    override fun tick() {
        when (t) { 62 -> line("Don't boast about beating this simple-minded Wither."); 124 -> line("My abilities are unparalleled, in many ways I am the last bastion."); 186 -> line("The memory of your death will be your fondest, focus up!"); 424 -> line("The power of lightning is quite phenomenal. A single strike can vaporize a person whole."); 486 -> line("I'd be happy to show you what that's like!") }
        if (t == lightningAt || (t == lightning2At && deadAt < 0)) line(if (Random.nextBoolean()) "ENERGY HEED MY CALL!" else "THUNDER LET ME BE YOUR CATALYST!")
        if (t == lightningAt + 10 || t == lightningAt + giga2) giga(); if (deadAt < 0 && (t == lightning2At + 36 || t == lightning2At + 46)) giga(); if (deadAt < 0 && t == nextTaunt) { line(TAUNTS.random()); nextTaunt = t + Random.nextInt(60, 64) }
        pillars.forEach(::tickPillar); fields.removeAll { !it.tick() }; bar(); tickBots(); StormFx.follow()
        if (deadAt in 0..t) return dead(); move(); if (t % 20 == 19) check(); if (deadAt == t) return dead(); attacks()
        if (pinnedUntilBeam && crushes < 2) { if (beamed && t >= pinnedAt && takeoffAt < 0) { val e = t + Random.nextInt(2); if (enrageAt < 0 || e < enrageAt) enrageAt = e }; if (enrageAt in 0..t && takeoffAt < 0) release(); if (takeoffAt in 0..t) takeoff() }; beamed = false
    }
    private fun dead() = when (t - deadAt) { 0 -> { line("I should have known that I stood no chance."); handed = true; StormCorpse(storm).start() }; StormEnd.SON -> line("At least my son died by your hands."); StormEnd.LEAD - GoldorPhase.LEAD_IN -> Fight.begin(GoldorPhase(1, arrived = true)); else -> Unit }
    fun beam() { if (lookingAt(storm.pos.add(0.0, 2.0, 0.0), 6.0, 45.0)) beamed = true }
    private fun sampleCdf(probs: DoubleArray, lo: IntArray, hi: IntArray): Int { val r = Random.nextDouble(); for (i in probs.indices) if (r < probs[i]) return if (lo[i] == hi[i]) lo[i] else Random.nextInt(lo[i], hi[i]); return Random.nextInt(lo.last(), hi.last()) }
    private fun move() {
        if (pinnedUntilBeam) return
        if (flyingToYellow) { val pt = Vec3(46.0, 172.8, 65.0); val d = hypot(storm.pos.x - pt.x, storm.pos.z - pt.z); if (d <= 2.4) { flyingToYellow = false; laterChase = true; chaseSince = t; return }; if (Random.nextDouble() >= (if (storm.pos.x > 82) 0.02 else if (storm.pos.x > 70) 0.07 else 0.0)) storm.step(pt, min(0.7157, 0.36 + 0.0134 * d)); return }
        if (laterChase || chasing) {
            val target = closest(storm.pos); val aim = target.add(0.0, if (laterChase) 3.3 else 3.0, 0.0); val d = hypot(aim.x - storm.pos.x, aim.z - storm.pos.z)
            if (laterChase) { if (d > 3.0) { val sp = 0.145 + 0.0205 * d; storm.moveTo(Vec3(storm.pos.x + (aim.x - storm.pos.x) / d * sp, storm.pos.y + (aim.y - storm.pos.y).coerceIn(-0.3, 0.3), storm.pos.z + (aim.z - storm.pos.z) / d * sp), target) } else storm.moveTo(storm.pos, target) }
            else if (d > 3.0) storm.step(aim, min(0.9, 0.2 + 0.023 * storm.pos.distanceTo(aim)), target); return
        }
        if (leg < ROUTE.size) { if (storm.pos.distanceTo(ROUTE[leg]) < 1.0 && ++leg == ROUTE.size) storm.moveTo(PARK); if (leg < ROUTE.size) storm.step(ROUTE[leg], 0.40) }; if (t >= lightningAt + LEAVE) { chasing = true; chaseSince = t }
    }
    private fun check() {
        val on = everyone(); for (pl in pillars) if (pl.pad != null) { if (pl.resting() && on.any { pl.pad.contains(it) }) pl.steps = 5; if (pl.steps > 0 && pl.nextStep < 0) pl.nextStep = t }
        if (deadAt >= 0 || pinnedUntilBeam) return; val s = storm.pos; for (pl in pillars) if (!pl.spent && s.x in pl.minX.toDouble()..(pl.minX + 6).toDouble() && s.z in pl.minZ.toDouble()..(pl.minZ + 6).toDouble() && s.y + 2.975 >= pl.bottom && t - pl.lastStep <= 60) return crush(pl)
    }
    private fun crush(pl: Pillar) {
        crushes++; line(if (Random.nextBoolean()) "Ouch, that hurt!" else "Oof"); storm.armour(false); pl.resetAt = t + 20; pl.spent = true; pl.steps = 0; pl.nextStep = -1; storm.moveTo(storm.pos); flyingToYellow = false; chasing = false; laterChase = false; stuck = null; pinnedUntilBeam = true
        if (crushes >= 2) { deadAt = t + sampleCdf(doubleArrayOf(0.10, 0.55, 0.70, 0.85, 0.92, 1.0), intArrayOf(0, 3, 8, 11, 22, 25), intArrayOf(3, 8, 11, 22, 25, 31)); crush2At = t; return }
        pinnedAt = t; lastCrush = pl; takeoffAt = -1; enrageAt = if (!Players.isPlayerClass(DungeonClass.MAGE) && (P3Sim.bots || !P3Sim.mageAll)) t + sampleCdf(doubleArrayOf(0.40, 0.50, 0.72, 0.80, 0.90, 1.0), intArrayOf(0, 5, 10, 24, 21, 26), intArrayOf(5, 10, 21, 24, 26, 61)) else -1
    }
    private fun release() {
        if (crushes >= 2) return; Sim.chat("§c⚠ Storm is enraged! ⚠"); enragedAt = t; takeoffAt = t + if (Random.nextDouble() < 0.6) 2 else 3; nextSkull = t + 6 + (Random.nextDouble().pow(1.6) * 41).toInt()
        if (P3Sim.bots && lastCrush === purple && !yellow.spent) { var c = t + 35; while (c % 20 != 19) c++; yellowPress = c }
    }
    private fun takeoff() { pinnedUntilBeam = false; storm.armour(true); takeoffAt = -1; enrageAt = -1; chasing = false; if (lastCrush?.name == "Purple") { flyingToYellow = true; laterChase = false } else { laterChase = true; chaseSince = t } }
    private fun pushDown(pl: Pillar) { if (!::storm.isInitialized || handed) return; val s = storm.pos; if (s.x + 0.45 <= pl.minX || s.x - 0.45 >= pl.minX + 7 || s.z + 0.45 <= pl.minZ || s.z - 0.45 >= pl.minZ + 7 || s.y >= pl.bottom + 1 || s.y + 3.5 <= pl.bottom) return; val y = max(169.0, pl.bottom - 3.5); if (y < s.y) storm.moveTo(Vec3(s.x, y, s.z)) }
    private fun tickPillar(pl: Pillar) {
        if (pl.resetAt in 0..t) { pl.resetAt = -1; for (y in 169 until RESET_BOTTOM) layer(pl, y, false); for (y in RESET_BOTTOM..189) layer(pl, y, true); pl.bottom = RESET_BOTTOM; return }; if (pl.spent) return
        if (pl.nextStep in 0..t && pl.steps > 0) { if (pl.bottom > 169) { pl.bottom--; layer(pl, pl.bottom, true); pl.lastStep = t; pushDown(pl); piston(pl, SoundEvents.PISTON_EXTEND, pl.bottom) }; pl.steps--; pl.nextStep = if (pl.steps > 0) t + 4 else -1; if (pl.bottom <= 169) { pl.steps = 0; pl.nextStep = -1; pl.floorAt = t } }
        if (pl.floorAt >= 0 && t >= pl.floorAt + 28) { pl.floorAt = -1; pl.raising = true; pl.nextStep = t }
        if (pl.raising && t >= pl.nextStep) { if (pl.bottom < 189) { layer(pl, pl.bottom, false); piston(pl, SoundEvents.PISTON_CONTRACT, pl.bottom); pl.bottom++; pl.nextStep = t + 4 } else { pl.raising = false; pl.lowerTo = 186; pl.nextStep = t + 24 } }
        if (pl.lowerTo >= 0 && t >= pl.nextStep) { if (pl.bottom > pl.lowerTo) { pl.bottom--; layer(pl, pl.bottom, true); pushDown(pl); piston(pl, SoundEvents.PISTON_EXTEND, pl.bottom); pl.nextStep = t + 4 } else pl.lowerTo = -1 }
    }
    private fun piston(pl: Pillar, s: SoundEvent, y: Int) = Sim.sound(s, 3f, 1f, Vec3(pl.minX + 0.5, y + 0.5, pl.minZ + 2.5), SoundSource.BLOCKS)
    private fun layer(pl: Pillar, y: Int, solid: Boolean) { val st = (if (solid) B.POLISHED_DIORITE else B.AIR).defaultBlockState(); for ((dx, dz) in footprint) Blocks.set(mpos.set(pl.minX + dx, y, pl.minZ + dz), st) }
    private fun everyone() = ArrayList<Vec3>().apply { Sim.players().forEach { add(it.position()) }; Party.bots().forEach { if (it.entity != null) add(it.pos) } }
    private fun giga() {
        val rings = HashSet<Pillar>()
        for (p in everyone()) { val under = pillars.firstOrNull { it.under(p) }; if (under != null) { rings += under; continue }; StormFx.bolt(p.x + Random.nextDouble(-0.5, 0.5), p.z + Random.nextDouble(-1.0, 1.0), p.y); repeat(30) { StormFx.bolt(p.x + Random.nextDouble(-8.0, 8.0), p.z + Random.nextDouble(-8.0, 8.0), p.y) } }
        for (pl in rings) for (i in 0 until 40) { val a = 2 * Math.PI * i / 40; StormFx.bolt(pl.minX + 4 + 7 * cos(a), pl.minZ + 4 + 7 * sin(a), 169.0) }
        Sim.sound(SoundEvents.LIGHTNING_BOLT_THUNDER, 2f, 1.4f); Sim.forEachPlayer { p -> if (pillars.none { it.under(p.position()) } && !SimItems.cloaked) StormFx.hit("Giga Lightning", gigaDamage, trueDamage = true) }
    }
    private fun attacks() {
        if (leg < ROUTE.size && nextFireball in 0..t) { fireball(); nextFireball = t + if (Random.nextDouble() < 0.8) Random.nextInt(37, 52) else Random.nextInt(52, 71) }
        val free = crushes == 1 && !pinnedUntilBeam; if (free && nextSkull in 0..t) { skulls(); nextSkull = t + 5 }
        if (free && t % 10 == frenzyPhase) Sim.forEachPlayer { p -> if (p.position().distanceTo(storm.pos.add(0.0, 1.5, 0.0)) <= 6.3 && !SimItems.cloaked) StormFx.hit("Frenzy", Math.round((if (Random.nextDouble() < 0.7) Random.nextDouble(1990.0, 2170.0) else Random.nextDouble(2170.0, 14000.0)) * 10) / 10.0) }
    }
    private fun fireball() {
        val to = everyone().ifEmpty { return }.random().add(0.0, 1.0, 0.0); val from = storm.pos.add(0.0, 0.8, 0.0)
        Sim.spawn(StormFireball(Sim.level) { if (Fight.phase === this) { StormFx.burst(it); Sim.forEachPlayer { p -> if (p.position().add(0.0, 0.9, 0.0).distanceTo(it) <= 3.5 && !SimItems.cloaked) StormFx.hit("Lightning Fireball", 75000.0) }; if (Random.nextDouble() < 0.55) fields += Field(it, Random.nextDouble() < 0.55, t) } }.apply { setOwner(storm.e); snapTo(from.x, from.y, from.z, 0f, 0f); accelerationPower = 0.15; deltaMovement = to.subtract(from).normalize().scale(0.001) })
    }
    private fun skulls() {
        val target = closest(storm.pos).add(0.0, 1.0, 0.0); val r = Math.toRadians(storm.e.yRot.toDouble()); val side = Vec3(cos(r), 0.0, sin(r))
        for (s in doubleArrayOf(-1.3, 1.3)) { val from = storm.pos.add(0.0, 2.2, 0.0).add(side.scale(s)); Sim.spawn(StormSkull(Sim.level).apply { setOwner(storm.e); snapTo(from.x, from.y, from.z, 0f, 0f); accelerationPower = 0.1; deltaMovement = target.subtract(from).normalize().scale(0.001) }) }
    }
    private inner class Field(val c: Vec3, val plus: Boolean, val start: Int) {
        val hit = HashSet<String>()
        fun tick(): Boolean {
            val k = RING_T.indexOf(t - start); if (k < 0) return t - start < RING_T.last(); val a = 1.8 * k
            for (i in 0 until 4) {
                val dx = when { k == 0 -> 0.0; plus -> if (i < 2) (if (i == 0) a else -a) else 0.0; else -> if (i < 2) a else -a }
                val dz = when { k == 0 -> 0.0; plus -> if (i >= 2) (if (i == 2) a else -a) else 0.0; else -> if (i % 2 == 0) a else -a }
                val b = StormFx.bolt(c.x + dx, c.z + dz, c.y + 0.5); Sim.forEachPlayer { pl -> val p = pl.position(); val name = pl.gameProfile.name; if (name !in hit && hypot(b.x - p.x, b.z - p.z) <= 3.0 && abs(b.y - p.y) < 3 && !SimItems.cloaked) { hit += name; StormFx.hit("Static Field", 10800.0) } }
            }; return k < RING_T.size - 1
        }
    }
    private fun bar() {
        if (t % 20 != barPhase && !(t == 0 && Fight.previous !is P1Maxor)) return
        BossBar.show("§c§lStorm", when { deadAt >= 0 && t >= deadAt -> 0f; crush2At >= 0 -> (0.40 * (1 - (t - crush2At).toDouble() / max(1, deadAt - crush2At))).toFloat(); enragedAt >= 0 -> 0.45f; crushes == 1 -> if (enrageAt > pinnedAt) (0.45 + 0.50 * (1 - (t - pinnedAt).toDouble() / (enrageAt - pinnedAt))).toFloat() else max(0.47, 0.95 - 0.005 * (t - pinnedAt)).toFloat(); else -> 1f })
    }
    private fun startBots() {
        if (!P3Sim.bots) return; val bots = Party.bots(); val taken = HashSet<Party.Bot>()
        fun pick(key: String, vararg order: DungeonClass) { val b = order.firstNotNullOfOrNull { c -> bots.firstOrNull { it.clazz == c && it !in taken } } ?: bots.firstOrNull { it !in taken } ?: return; taken += b; role[key] = b }
        pick("yellow", DungeonClass.ARCHER, DungeonClass.BERSERK, DungeonClass.MAGE, DungeonClass.TANK, DungeonClass.HEALER); pick("purple", DungeonClass.TANK, DungeonClass.MAGE, DungeonClass.BERSERK, DungeonClass.HEALER, DungeonClass.ARCHER)
        pick("lure", DungeonClass.BERSERK, DungeonClass.MAGE, DungeonClass.HEALER, DungeonClass.ARCHER, DungeonClass.TANK); pick("other", DungeonClass.MAGE, DungeonClass.HEALER, DungeonClass.BERSERK, DungeonClass.ARCHER, DungeonClass.TANK)
        val p3 = role["other"]?.clazz == DungeonClass.HEALER; val at = mapOf("yellow" to Vec3(32.5, 170.0, 94.5), "purple" to Vec3(114.5, 170.0, 94.5), "lure" to Vec3(73.5, 169.0, 60.5), "other" to if (p3) PREDEV else Vec3(73.5, 169.0, 45.5))
        Party.standAt(bots.map { b -> role.entries.firstOrNull { it.value === b }?.key?.let { at[it] } ?: Vec3(73.5, 169.0, 50.5) }); if (p3) role.remove("other")
    }
    private fun send(key: String, to: Vec3) { role[key]?.let { botTo[it] = to } }; private fun baitKey() = if ("other" in role) "other" else "lure"
    fun botsChanged() { if (!P3Sim.bots) return; for (key in role.keys.toList()) { val old = role[key] ?: continue; if (old.entity != null) continue; val free = Party.bots().firstOrNull { b -> b.entity != null && role.values.none { it === b } } ?: run { role.remove(key); continue }; role[key] = free; botTo.remove(old)?.let { botTo[free] = it } } }
    private fun tickBots() {
        if (!P3Sim.bots || role.isEmpty()) return
        when (t) { 40 -> { send("yellow", Vec3(32.5, 169.0, 86.5)); send("purple", Vec3(114.5, 169.0, 86.5)) }; 520 -> { send("yellow", Vec3(46.5, 169.0, 65.5)); send("lure", Vec3(45.0, 169.0, 67.0)); send("purple", Vec3(100.5, 169.0, 65.5)); send("other", Vec3(99.0, 169.0, 67.0)) }; 575 -> { send("yellow", YELLOW_WAIT); send("lure", LURE); send("purple", PURPLE_WAIT); send("other", Vec3(58.0, 169.0, 68.0)) }; 595 -> send("purple", Vec3(114.5, 170.0, 94.5)); 601 -> send("purple", PURPLE_WAIT) }
        if (yellowPress >= 0 && crushes == 1) { if (t == yellowPress - 12) send("yellow", Vec3(32.5, 170.0, 94.5)); if (t == yellowPress + 22) send("yellow", YELLOW_WAIT) }
        if (crushes == 1 && t == takeoffAt) { send("lure", Vec3(60.0, 169.0, 80.0)); send(baitKey(), BAIT_ON) }
        if (deadAt < 0 && !pinnedUntilBeam && !flyingToYellow && (chasing || laterChase) && t - chaseSince >= 60 && stuck == null) {
            listOf(purple, yellow, pillars[2]).firstOrNull { !it.spent }?.let { pl -> stuck = pl; val c = pl.centre; val dir = Vec3(c.x - storm.pos.x, 0.0, c.z - storm.pos.z).let { if (it.lengthSqr() < 1e-4) Vec3(1.0, 0.0, 0.0) else it.normalize() }; send(baitKey(), Vec3(c.x + dir.x * 1.5, 170.0, c.z + dir.z * 1.5)); send("purple", Vec3(pl.pad!!.minX + 3.5, 170.0, pl.pad.minZ + 3.5)) }
        }
        if (deadAt >= 0 && t == deadAt + 8) { botTo.clear(); role.clear(); Party.standAt(StormEnd.SS_LANDING); return }; for ((b, to) in botTo) Sim.stepBot(b, to, 0.6, snapFar = 30.0)
    }
    fun status() = when { deadAt >= 0 -> "Storm dead"; pinnedUntilBeam -> "Pinned (crush $crushes)"; else -> "Crushes $crushes/2" + pillars.filter { it.pad != null }.joinToString("") { " ${it.name[0]}${if (it.spent) "x" else it.bottom}" } }
    companion object {
        const val RESET_BOTTOM = 183; val PREDEV = Vec3(56.5, 114.0, 95.5); val LURE = Vec3(94.5, 165.0, 92.0); val PURPLE_WAIT = Vec3(116.0, 170.0, 103.0); val YELLOW_WAIT = Vec3(32.5, 170.0, 88.5); val BAIT_ON = Vec3(46.0, 170.0, 66.0); val RING_T = listOf(0, 3, 7, 12, 16, 21, 25)
        private val TAUNTS = listOf("BEGONE PILLAR!", "No more adventurers, no more heroes, death and thunder!", "FINALLY! This took way too long.", "Not just your land, but every kingdom will soon be ruled by our army of undead!", "This factory is too small for me!", "Slowing me down will be your greatest accomplishment!", "The days are numbered until I am finally unleashed again on the world!", "Now that you're a Ghost, can you help me clean up?", "The Age of Men is over, we are creating tens, hundreds of withers!!", "THAT WAS ONLY IN MY WAY!")
    }
}

class StormEnd : Fight.Phase("Storm end") {
    override val restart get() = Fight.Start.P3; private var body: BossWither? = null
    override fun start() { Sim.forEachPlayer { p -> val s = Spots.p3Start(1); Sim.tp(p, s.x, s.y, s.z, s.yaw, s.pitch); SimItems.giveHotbar(p, p3 = true) }; Party.standAt(SS_LANDING); Party.startLeadIn(LEAD - GoldorPhase.LEAD_IN); val b = BossWither("Storm", DEATH_AT, armoured = false).also { body = it }; StormFx.line(b, "I should have known that I stood no chance."); BossBar.show("§c§lStorm", 0.45f); StormCorpse(b).start() }
    override fun tick() { Party.tickLeadIn(t); when (t) { 4 -> BossBar.progress(0f); SON -> StormFx.line(body, "At least my son died by your hands."); LEAD - GoldorPhase.LEAD_IN -> Fight.begin(GoldorPhase(1, arrived = true)) } }
    companion object { const val LEAD = 62; const val SON = 42; val DEATH_AT = Vec3(44.6, 172.9, 65.2); val SS_LANDING = listOf(Vec3(108.3, 120.0, 94.0), Vec3(107.4, 120.0, 92.8), Vec3(108.3, 120.0, 95.4), Vec3(107.0, 120.0, 94.6)) }
}

internal class StormCorpse(private val body: BossWither) {
    private val at = body.pos; private var n = 0; private var yaw = body.e.yRot.toDouble(); private var nextHurt = 0; private val bolts = HashMap<Int, MutableList<Vec3>>()
    init { for (s in SPIRALS) { val a0 = Random.nextDouble(360.0); for (j in 0 until 20) { val a = Math.toRadians(a0 + 90.0 * j); bolts.getOrPut(s + j * STEP) { ArrayList() } += Vec3(at.x + 2.0 * j * cos(a), at.y, at.z + 2.0 * j * sin(a)) } } }
    fun start() = step(); private fun step() { tick(); if (++n <= LAST) Fight.later(1, "storm corpse") { step() } }
    private fun tick() {
        if (n < DEAD) { yaw += 40.0; val r = Math.toRadians(yaw); body.moveTo(at, at.add(-sin(r), 0.0, cos(r))); if (n == nextHurt) { Sim.sound(SoundEvents.WITHER_HURT, 15f, 1f, at, SoundSource.HOSTILE); nextHurt += Random.nextInt(9, 12) } }
        when (n) { 0, 4 -> Sim.sound(SoundEvents.GENERIC_EXPLODE, 2f, 0.6f, at, SoundSource.BLOCKS); 12 -> Sim.sound(SoundEvents.ZOMBIE_BREAK_WOODEN_DOOR, 3f, 0.9f, at); DEAD -> body.dieAnim(); GONE -> body.remove() }; bolts[n]?.forEach { StormFx.bolt(it.x, it.z, it.y, thunder = true) }
    }
    companion object { const val DEAD = 60; const val GONE = 80; const val STEP = 4; val SPIRALS = listOf(0, 20, 40, 60, 75, 90, 105, 120, 135, 150, 160, 170, 180, 190, 200, 210, 220, 230, 240, 250, 260, 270, 280, 290); val LAST = SPIRALS.last() + 19 * STEP }
}

internal object StormFx {
    private val speech = ArrayList<Pair<ArmorStand, BossWither>>(); private const val SPEECH_Y = 4.1; private val mpos = BlockPos.MutableBlockPos()
    fun line(w: BossWither?, text: String) { Sim.chat("§4[BOSS] Storm§r§c: $text"); Sim.sound(SoundEvents.WITHER_AMBIENT, 5f, 1.19f, w?.pos); w ?: return; val s = Sim.stand(w.pos.add(0.0, SPEECH_Y, 0.0), "§4§l$text", marker = true); speech += s to w; Fight.later(40, "storm speech") { s.discard(); speech.removeIf { it.first === s } } }
    fun follow() { speech.removeIf { it.first.isRemoved }; speech.forEach { (s, w) -> s.snapTo(w.pos.x, w.pos.y + SPEECH_Y, w.pos.z, 0f, 0f) } }; fun clearSpeech() { speech.forEach { it.first.discard() }; speech.clear() }
    fun bolt(x: Double, z: Double, fromY: Double, thunder: Boolean = false) = Vec3(x, ground(x, z, fromY), z).also { p -> Sim.bolt(p.x, p.y, p.z); if (thunder) Sim.sound(SoundEvents.LIGHTNING_BOLT_THUNDER, 10000f, 0.8f + Random.nextFloat() * 0.2f, p, SoundSource.WEATHER) }
    fun ground(x: Double, z: Double, fromY: Double): Double { val bx = floor(x).toInt(); val bz = floor(z).toInt(); var y = floor(fromY).toInt(); repeat(15) { if (Sim.level.getBlockState(mpos.set(bx, y, bz)).`is`(BlockTags.BLOCKS_MOTION)) return y + 1.0; y-- }; return fromY }
    fun dmg(v: Double) = String.format(Locale.US, "%,.1f", v).removeSuffix(".0"); fun hit(what: String, v: Double, trueDamage: Boolean = false) = Sim.chat("§cStorm's§r§7 $what hit you for §r§c${dmg(v)}§r§7 ${if (trueDamage) "true " else ""}damage.")
    fun burst(at: Vec3) = Sim.level.sendParticles(ParticleTypes.EXPLOSION, at.x, at.y, at.z, 1, 0.0, 0.0, 0.0, 0.0)
}
internal class StormFireball(level: Level, private val onImpact: (Vec3) -> Unit) : LargeFireball(EntityTypes.FIREBALL, level) { override fun onHit(result: HitResult) { if (!level().isClientSide && !isRemoved) { onImpact(result.location); discard() } }; override fun tick() { super.tick(); if (tickCount > 200) discard() } }
internal class StormSkull(level: Level) : WitherSkull(EntityTypes.WITHER_SKULL, level) { override fun onHit(result: HitResult) { if (!level().isClientSide && !isRemoved) { StormFx.burst(result.location); discard() } }; override fun tick() { super.tick(); if (tickCount > 200) discard() } }

class P4Necron(val fromP3: Boolean = false) : Fight.Phase("P4") {
    override val restart get() = Fight.Start.P4; private lateinit var necron: BossWither
    companion object {
        private val MID = Vec3(54.0, 66.0, 76.0); private const val INTRO = 42; private const val V1 = 20; private const val L1 = 80; private const val B1 = L1 + 18; private const val FRENZY = 8
        private val TAUNT1 = max(3 * INTRO + 62, B1); private val ARGH1 = TAUNT1 + 82; private val SPACE = ARGH1 + 62; private const val V2 = V1 + 155; private const val L2 = V2 + 60; private const val B2 = L2 + 5; private const val BREAK = V2 + 100
        private val THROES = ARGH1 + 40; private val TNT = ARGH1 + 100; val GONE = ARGH1 + 119; private val STATS = ARGH1 + 146; const val HEAD_Y = 2.97; val PITCH = Math.toRadians(11.8); const val FRENZY_RANGE = 12.0; const val CLASSES = "Healer,Berserk,Archer,Tank,Mage"
        val TAUNTS = listOf("Sometimes when you have a problem, you just need to destroy it all and start again.", "WITNESS MY RAW NUCLEAR POWER!")
        val PLATFORMS = mapOf("N" to Vec3(54.0, 63.0, 42.0), "NW" to Vec3(28.0, 63.0, 50.0), "NE" to Vec3(80.0, 63.0, 50.0), "SW" to Vec3(28.0, 63.0, 102.0), "SE" to Vec3(80.0, 63.0, 102.0))
        val PILLARS = listOf(Triple(92, 76, 0.75), Triple(82, 48, 0.73), Triple(26, 48, 0.72), Triple(54, 38, 0.71), Triple(26, 104, 0.70), Triple(82, 104, 0.69), Triple(16, 76, 0.52))
    }
    private val side = Math.toRadians(Random.nextDouble(45.0, 75.0).let { if (Random.nextBoolean()) it else -it }).let { Vec3(-sin(it), Random.nextDouble(-0.9, 0.9), cos(it)) }
    private val taunt1 = TAUNTS.random(); private val platform = PLATFORMS.keys.random(); private val barPhase = Random.nextInt(20); private val spawned = ArrayList<Entity>(); private var tnts = emptyList<Entity>()
    private val score = Random.nextInt(300, 312); private val cataXp = Random.nextDouble(46_500.0, 50_000.0); private val bits = if (Random.nextDouble() < 0.72) Random.nextInt(45, 80) else 0; private lateinit var pillars: Pillars; private lateinit var storm: Storm

    override fun start() { if (!fromP3 && Sim.players().isNotEmpty()) { Blocks.finish("p3end"); Spots.P4.let { s -> Sim.forEachPlayer { Sim.tp(it, s.x, s.y, s.z, s.yaw, s.pitch) } } }; Party.startP4(fromP3); necron = BossWither("Necron", MID); Sim.boss("Necron", "You went further than any human before, congratulations."); BossBar.show("§c§lNecron", 0f); pillars = Pillars.plan(); storm = Storm.plan() }
    override fun stop() { spawned.forEach { it.discard() }; spawned.clear(); if (::necron.isInitialized) necron.remove() }
    override fun tick() {
        when (t) { INTRO -> Sim.boss("Necron", "I'm afraid, your journey ends now."); 2 * INTRO -> Sim.boss("Necron", "Goodbye."); 3 * INTRO -> Sim.boss("Necron", "That's a very impressive trick. I guess I'll have to handle this myself."); TAUNT1 -> Sim.boss("Necron", taunt1); ARGH1 -> Sim.boss("Necron", "ARGH!"); SPACE -> Sim.boss("Necron", "Let's make some space!"); BREAK -> Data.platforms[platform]?.forEach { (pos, s) -> Blocks.set(pos, s) }; L2 -> skulls(); TNT -> tnts = List(10) { spawn(PrimedTnt(Sim.level, necron.pos.x, necron.pos.y, necron.pos.z, null)) }; TNT + 62 -> tnts.forEach { it.discard() }; GONE - 20 -> necron.dieAnim(); GONE -> necron.remove(); STATS -> stats(true); STATS + 3 -> { stats(false); Sim.note("Done. §fMenu§7 to go again.") } }
        move(); if (t % 20 == barPhase) BossBar.progress(round(health() * 100) / 100f); if (t in V1 until V1 + 80 && (t - V1) % 10 == 0) fire(0.0); if (t in V2 until V2 + 80 && (t - V2) % 10 == 0) fire(PLATFORMS.getValue(platform).let { atan2(-(it.x - MID.x), it.z - MID.z) }); if (t % 20 == FRENZY && (t in B1 + 1 until V2 || t in B2 + 1 until THROES)) frenzy(); if (t >= THROES && (t - THROES) % 5 == 0 && (t - THROES) / 5 < 24) throe((t - THROES) / 5); pillars.tick(t); storm.tick(t)
    }
    private fun health() = when { t < L1 -> 0f; t < B1 -> 1f - 0.2f * (t - L1) / (B1 - L1); t < V2 - 5 -> 0.8f; t < V2 + 10 -> 0.8f - 0.55f * (t - V2 + 5) / 15; t < L2 -> 0.25f; t < B2 -> 0.25f - 0.2f * (t - L2) / (B2 - L2); t < THROES -> 0.05f; else -> 0f }
    private fun move() {
        val target = PLATFORMS.getValue(platform)
        when { t in L1 until L1 + 7 -> necron.moveTo(necron.pos.add(side.scale(0.25)), necron.pos.add(side.x, 0.0, side.z)); t in L1 + 10 until B1 -> necron.step(closest(necron.pos).add(0.0, 2.0, 0.0), 0.49); t in L2 until B2 -> necron.step(closest(necron.pos).add(0.0, 2.0, 0.0), 0.63); t == B1 || t == B2 -> { necron.moveTo(MID, closest(MID)); Sim.sound(SoundEvents.ENDERMAN_TELEPORT, 10f, 31 / 63f, MID) }; t in V1 until V1 + 80 -> necron.moveTo(MID, MID.add(0.0, 0.0, 10.0)); t in V2 until L2 -> necron.moveTo(MID, target); t !in (L1 + 7) until (L1 + 10) && t < GONE && t % 5 == 0 -> necron.moveTo(necron.pos, closest(necron.pos)) }
    }
    private fun <T : Entity> spawn(e: T) = Sim.spawn(e).also { spawned += e }
    private fun fire(yaw: Double) { val from = necron.pos.add(0.0, HEAD_Y, 0.0); spawn(Fireball(Sim.level).apply { snapTo(from.x, from.y, from.z, 0f, 0f); deltaMovement = Vec3(-sin(yaw) * cos(PITCH), -sin(PITCH), cos(yaw) * cos(PITCH)).scale(0.5) }) }
    private fun skulls() { val at = closest(necron.pos).add(0.0, 1.0, 0.0); val d = at.subtract(necron.pos); val right = Vec3(-d.z, 0.0, d.x).let { if (it.lengthSqr() < 1e-4) Vec3(1.0, 0.0, 0.0) else it.normalize() }; for (s in doubleArrayOf(-1.3, 1.3)) { val from = necron.pos.add(right.scale(s)).add(0.0, 2.2, 0.0); spawn(Skull(Sim.level).apply { snapTo(from.x, from.y, from.z, 0f, 0f); deltaMovement = at.subtract(from).normalize().scale(0.1) }) } }
    private fun frenzy() { Sim.sound(SoundEvents.GENERIC_EXPLODE, 30f, 31 / 63f, necron.pos); Sim.sound(SoundEvents.WITHER_AMBIENT, 30f, 44 / 63f, necron.pos); Sim.forEachPlayer { p -> if (p.position().distanceTo(MID) <= FRENZY_RANGE && !SimItems.cloaked) Sim.chat("§cNecron's§r§7 Nuclear Frenzy hit you for §r§c57,600§r§7 damage.") } }
    private fun throe(i: Int) { Sim.sound(SoundEvents.WITHER_HURT, 15f, 1f, necron.pos); if (i % 2 == 0) { Sim.sound(SoundEvents.GENERIC_EXPLODE, 15f, 31 / 63f, necron.pos); Sim.level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, necron.pos.x, necron.pos.y + 1.5, necron.pos.z, 1, 0.0, 0.0, 0.0, 0.0) } }
    private fun stats(first: Boolean) = Sim.forEachPlayer { p ->
        val bar = "§a§l" + "▬".repeat(64); val classes = CLASSES.split(","); val mine = classes[Party.CLASSES.indexOf(Players.classOf(p)).coerceIn(0, 4)]
        val total = Stats.runTicks(); val defeated = if (total > 0) "§r§c☠ §r§eDefeated §r§cMaxor, Storm, Goldor, and Necron §r§ein §r§a%02dm %02ds".format(total / 1200, total / 20 % 60) else null
        fun xp(v: Double) = "%,.1f".format(Locale.US, v).removeSuffix(".0")
        val out = ArrayList<String>().apply { add(bar); add(centre("§r§cThe Catacombs §r§8- §r§eFloor VII${if (first) "" else " Stats"}")); add(""); add(centre("Team Score: §r§a$score §r§f(§r§b§lS+§r§f)")); defeated?.let { add(centre(it)) } }
        if (first) { out += centre("§6> §e§lEXTRA STATS §6<"); if (bits > 0) out += centre("§r§8+§r§b$bits Bits"); out += centre("§r§8+§r§3${xp(cataXp)} Catacombs Experience"); out += centre("§r§8+§r§3${xp(cataXp * 0.76)} $mine Experience"); for (c in classes.filter { it != mine }.shuffled()) out += centre("§r§8+§r§3${xp(cataXp * 0.19)} $c Experience §r§b(Team Bonus)") }
        else { out += ""; out += centre("Total Damage as $mine: §r§a${"%,d".format(Locale.US, Random.nextLong(600_000_000, 900_000_000))}"); out += centre("Ally Healing: §r§a${"%,d".format(Locale.US, if (mine == "Healer") Random.nextInt(50_000, 150_000) else Random.nextInt(800, 4000))}"); out += centre("Enemies Killed: §r§a${Random.nextInt(120, 180)}"); out += centre("Deaths: §r§c0"); out += centre("Secrets Found: §r§b${Random.nextInt(3, 13)}"); out += "" }; out += bar; out.forEach(Sim::chat)
    }
    private fun centre(text: String): String { var w = 0; var bold = false; var i = 0; while (i < text.length) { val c = text[i]; if (c == '§' && i + 1 < text.length) { val f = text[i + 1]; if (f == 'l') bold = true else if (f in "0123456789abcdefr") bold = false; i += 2; continue }; w += when (c) { '!', ',', '.', ':', ';', '\'', '|', 'i' -> 2; 'l', '`' -> 3; ' ', 'I', '[', ']', '"' -> 4; 't', 'f', 'k', '(', ')', '<', '>', '*', '{', '}', '☠' -> 5; '@' -> 7; else -> 6 } + if (bold) 1 else 0; i++ }; return "§f" + " ".repeat(ceil((160 - w / 2.0) / 4).toInt().coerceAtLeast(0)) + text }
    fun status() = if (t < GONE) "Necron ${t / 20}s" else "Necron dead"
    private class Fireball(level: ServerLevel) : LargeFireball(EntityTypes.FIREBALL, level) { private var life = 100; override fun tick() { super.tick(); if (--life <= 0) discard() }; override fun onHit(result: HitResult) { if (result.type == HitResult.Type.BLOCK) (level() as ServerLevel).let { l -> l.sendParticles(ParticleTypes.EXPLOSION, x, y, z, 1, 0.0, 0.0, 0.0, 0.0); l.playSound(null, x, y, z, SoundEvents.GENERIC_EXPLODE.value(), SoundSource.BLOCKS, 4f, Random.nextInt(38, 52) / 63f) }; discard() }; override fun canHitEntity(entity: Entity) = false; override fun hurtServer(level: ServerLevel, source: DamageSource, amount: Float) = false }
    private class Skull(level: ServerLevel) : WitherSkull(EntityTypes.WITHER_SKULL, level) { private var life = 100; override fun tick() { super.tick(); if (--life <= 0) discard() }; override fun onHit(result: HitResult) { (level() as ServerLevel).sendParticles(ParticleTypes.SMOKE, x, y, z, 6, 0.2, 0.2, 0.2, 0.01); discard() }; override fun canHitEntity(entity: Entity) = false; override fun hurtServer(level: ServerLevel, source: DamageSource, amount: Float) = false }
    private class Pillars(val frames: List<Triple<Int, BlockPos, BlockState>>) {
        private var next = 0; fun tick(t: Int) { while (next < frames.size && frames[next].first <= t) { Blocks.set(frames[next].second, frames[next].third); next++ } }
        companion object {
            fun plan(): Pillars { val first = PILLARS.random(); val out = ArrayList<Triple<Int, BlockPos, BlockState>>(); out += pillar(first.first, first.second, L1 + 15 + Random.nextInt(-3, 5)); var at = L2 + Random.nextInt(-2, 5); for (p in PILLARS.shuffled()) if (p !== first && Random.nextDouble() < p.third) out += pillar(p.first, p.second, at++); out.sortBy { it.first }; return Pillars(out) }
            private fun pillar(x: Int, z: Int, start: Int): List<Triple<Int, BlockPos, BlockState>> { val side = z == 76; val (sx, sz) = if (side) 16 to 76 else 82 to 48; val flipX = (x - 54) * (sx - 54) < 0; val flipZ = (z - 76) * (sz - 76) < 0; return (if (side) Data.sideFall else Data.cornerFall).mapNotNull { (dt, p, s) -> if (x == 54 && p.y < 64) null else Triple(start + dt, BlockPos(if (x == 54) x + p.x - sx else x + if (flipX) -(p.x - sx) else p.x - sx, p.y, if (x == 54) z + p.z - sz else z + if (flipZ) -(p.z - sz) else p.z - sz), s) } }
        }
    }
    private class Storm(val bolts: List<Int>, val frames: List<Triple<Int, BlockPos, BlockState>>, val centre: Vec3) {
        private var nextBolt = 0; private var next = 0; fun tick(t: Int) { while (next < frames.size && frames[next].first <= t) { Blocks.set(frames[next].second, frames[next].third); next++ }; while (nextBolt < bolts.size && bolts[nextBolt] <= t) { nextBolt++; val a = Random.nextDouble(Math.PI * 2); val r = 12 * sqrt(Random.nextDouble()); Sim.bolt(centre.x + r * cos(a), 63.0, centre.z + r * sin(a)) } }
        companion object { fun plan(): Storm { val (x0, z0, kind) = Data.columns.randomOrNull() ?: return Storm(emptyList(), emptyList(), Vec3.ZERO); val s = Data.storms[kind] ?: return Storm(emptyList(), emptyList(), Vec3.ZERO); val frames = ArrayList<Triple<Int, BlockPos, BlockState>>(); for ((dt, y, st) in s.frames) for (dx in 0..2) for (dz in 0..2) frames += Triple(22 + dt, BlockPos(x0 + dx, y, z0 + dz), st); return Storm(s.bolts.map { 22 + it }, frames, Vec3(x0 + 1.5, 63.0, z0 + 1.5)) } }
    }
    private object Data {
        class StormData(val bolts: List<Int>, val frames: List<Triple<Int, Int, BlockState>>)
        private val root by lazy { Sim.jsonRes("p4-necron.json").also { if (it == null) EngineerClient.logger.warn("[p3sim] p4-necron.json") } }; private val states = HashMap<String, BlockState>(); private fun state(s: String) = states.getOrPut(s) { Arena.parse(if (':' in s) s else "minecraft:$s") }
        val platforms by lazy { root?.getAsJsonObject("platforms")?.entrySet()?.associate { (k, v) -> k to v.asJsonArray.map { val a = it.asJsonArray; BlockPos(a[0].asInt, a[1].asInt, a[2].asInt) to state(a[3].asString) } } ?: emptyMap() }
        val columns by lazy { root?.getAsJsonObject("columns")?.entrySet()?.map { (_, v) -> val a = v.asJsonArray; Triple(a[0].asInt, a[1].asInt, a[2].asString) } ?: emptyList() }
        val storms by lazy { val lantern = state("sea_lantern"); val iron = state("iron_block"); root?.getAsJsonObject("storms")?.entrySet()?.associate { (k, v) -> val o = v.asJsonObject; k to StormData(o.getAsJsonArray("bolts").map { it.asInt }, o.getAsJsonArray("frames").map { val a = it.asJsonArray; Triple(a[0].asInt, a[1].asInt, if (a[2].asString == "s") lantern else iron) }) } ?: emptyMap() }
        private fun fall(x: Int, z: Int): List<Triple<Int, BlockPos, BlockState>> { val mine = (Blocks.anim("p4")?.frames ?: return emptyList()).filter { fr -> !fr.state.isAir && PILLARS.minBy { (px, pz) -> (fr.pos.x - px) * (fr.pos.x - px) + (fr.pos.z - pz) * (fr.pos.z - pz) }.let { it.first == x && it.second == z } }; val t0 = mine.minOfOrNull { it.dt } ?: return emptyList(); return mine.map { Triple(it.dt - t0, it.pos, it.state) } }
        val cornerFall by lazy { fall(82, 48) }; val sideFall by lazy { fall(16, 76) }
    }
}
