package com.adm.features.impl.m4

import com.adm.AdmMod.mc
import com.adm.events.BlockUpdateEvent
import com.adm.events.EntityEvent
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.events.core.onSend
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.ServerUtils
import com.adm.utils.itemId
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.thorn.BearTrail
import com.engineerclient.thorn.HitDamage
import com.engineerclient.thorn.Thorn
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.DustParticleOptions
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.animal.chicken.Chicken
import net.minecraft.world.entity.animal.cow.Cow
import net.minecraft.world.entity.animal.rabbit.Rabbit
import net.minecraft.world.entity.animal.sheep.Sheep
import net.minecraft.world.entity.animal.wolf.Wolf
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.Ghast
import net.minecraft.world.entity.monster.skeleton.Skeleton
import net.minecraft.world.entity.monster.skeleton.WitherSkeleton
import net.minecraft.world.entity.monster.zombie.Zombie
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.lang.ref.WeakReference
import kotlin.math.min

// Shared F4/M4 boss state for the M4 panel's modules. Subscribed while any of them is on and you're in the boss;
// the modules' own listeners check active.
object M4 {
    val FEATURES: List<Module> by lazy {
        listOf(BearTimer, M4Waypoints, M4Highlight, StunTimer, Rabbits, M4Titles, MobCounter, BlockOverkill, HideCrowd, HideSpiritTags)
    }

    var active = false
        private set

    val NAMES = arrayOf("Cows", "Sheep", "Chickens", "Bats", "Wolves", "Rabbits")
    val COLORS = arrayOf(Colors.MINECRAFT_AQUA, Colors.MINECRAFT_YELLOW, Colors.MINECRAFT_RED, Colors.MINECRAFT_DARK_BLUE, Colors.MINECRAFT_GOLD, Colors.MINECRAFT_DARK_GREEN)

    private fun kindOf(e: Entity) = when (e) {
        is Cow -> Thorn.COW; is Sheep -> Thorn.SHEEP; is Chicken -> Thorn.CHICKEN
        is Bat -> Thorn.BAT; is Wolf -> Thorn.WOLF; is Rabbit -> Thorn.RABBIT
        else -> -1
    }

    // boss.thorn.spirits: effect bats, not spirits: at the middle the tick a bear appears (live 61), a stream at the south edge (live 82)
    private fun effectBat(e: Entity) = e is Bat && (Math.abs(e.x - 6) < 1.5 && Math.abs(e.z - 6) < 1.5 || Math.abs(e.z - 40) < 3 && Math.abs(e.x - 6) < 2)

    private val ARENA = AABB(-36.0, 68.0, -36.0, 47.0, 110.0, 47.0)
    private fun inArena(e: Entity) = e.x >= ARENA.minX && e.x <= ARENA.maxX && e.y >= ARENA.minY && e.y <= ARENA.maxY && e.z >= ARENA.minZ && e.z <= ARENA.maxZ

    private val THORN_START = Regex("^\\[BOSS] Thorn: Welcome Adventurers!")
    private const val BEAR_SPAWNED = "A Spirit Bear has appeared!"
    private const val BOW_DROPPED = "The Spirit Bow has dropped!"
    private val bowMissed = Regex("""^\[CROWD] [^:]+: (Yeah!!! Keep dodging them Thorn!|\w+ missed the shot! No way!! Hahaha|My goodness, \w+ really can't aim!!|Alright those humans are a joke, missing easy shots like that\.\.\.|\w+ has no thumbs!)$""")

    val HUTCHES = arrayOf(
        Vec3(16.5, 71.5, -21.5), Vec3(32.5, 71.5, -5.5), Vec3(32.5, 71.5, 16.5), Vec3(16.5, 71.5, 32.5),
        Vec3(-5.5, 71.5, 32.5), Vec3(-21.5, 71.5, 16.5), Vec3(-21.5, 71.5, -5.5), Vec3(-5.5, 71.5, -21.5)
    )
    // Decoy spots (x, z), best first; the first six have a cave spot.
    private val DECOYS = intArrayOf(
        26, 29, 29, 26, 31, 28, 27, 32, 21, 31, 32, 21, 19, 33, 33, 19, 30, 32, 33, 30, 27, 35,
        32, 34, 35, 31, 29, 36, 34, 24, 35, 27, 37, 27, 27, 38, 24, 37, 21, 36, 24, 40
    )
    private val WITHER_BLADES = setOf("HYPERION", "ASTRAEA", "SCYLLA", "VALKYRIE", "NECRON_BLADE")
    private val DECOY_NAMES = setOf("Lost Adventurer", "Crypt Souleater", "Crypt Dreadlord", "Diamond Guy")

    fun inBoss() = DungeonUtils.floor?.floorNumber == 4 && DungeonUtils.inBoss
    var myClass = DungeonClass.EMPTY
        private set
    fun isClass(c: DungeonClass) = myClass == c
    fun seconds(ticks: Int) = "${ticks / 20}.${((ticks % 20) * 5).toString().padStart(2, '0')}s"

    // ---- what is in the arena: entity events keep it, nothing scans the level after entering ----
    var thornEntity: Ghast? = null
        private set
    @Volatile var thornId = Int.MIN_VALUE
        private set
    var bearEntity: Player? = null
        private set
    val spirits = ArrayList<Entity>()
    val kinds = IntArrayList()
    // health from each spirit's tag, NaN until read
    val hp = DoubleArrayList()
    // tag id -> spirit id
    private val tagSpirit = Int2IntOpenHashMap().apply { defaultReturnValue(-1) }
    private var hitId = -1
    private var hitAt = -1000
    private var hitItem = ""
    private var useAt = -1000
    private var useItem = ""
    // id -> index in spirits
    private val index = Int2IntOpenHashMap().apply { defaultReturnValue(-1) }
    // stands without a name yet (name comes in a later packet): looked at each tick until named
    private val unnamed = ArrayList<ArmorStand>()
    val bows = ArrayList<ArmorStand>()
    private val tagIds = IntOpenHashSet()
    private val crowd = ArrayList<Entity>()
    private val crowdIds = IntOpenHashSet()
    private var decoyId = Int.MIN_VALUE
    var decoyIndex = Int.MAX_VALUE
        private set
    var decoyBox: AABB? = null
        private set
    private var lastWarned = -1

    var underThorn = 0
        private set
    var rabbitsMid = 0
        private set
    val hutchCounts = IntArray(HUTCHES.size)
    val hutchText = arrayOfNulls<String>(HUTCHES.size)

    fun isSpirit(id: Int) = index.containsKey(id)

    private fun track(e: Entity) {
        if (!e.isAlive || !inArena(e)) return
        when (e) {
            is Ghast -> { thornEntity = e; thornId = e.id }
            // a player's name is fixed when it is added
            is Player -> {
                val name = e.plainTextName
                if (name.startsWith("Spirit Bear")) bearEntity = e else if (name in DECOY_NAMES) addCrowd(e)
            }
            is ArmorStand -> if (e.customName == null) unnamed.add(e) else named(e)
            is Zombie, is Skeleton, is WitherSkeleton -> addCrowd(e)
            else -> {
                val kind = kindOf(e)
                if (kind < 0 || effectBat(e) || index.get(e.id) >= 0) return
                index.put(e.id, spirits.size); spirits.add(e); kinds.add(kind); hp.add(Double.NaN)
                Thorn.added(kind)
            }
        }
    }

    private fun untrack(e: Entity) {
        when (e) {
            is Ghast -> if (e === thornEntity) { thornEntity = null; thornId = Int.MIN_VALUE }
            is Player -> { if (e === bearEntity) bearEntity = null; removeCrowd(e) }
            is ArmorStand -> { unnamed.remove(e); bows.remove(e); tagIds.remove(e.id); tagSpirit.remove(e.id) }
            is Zombie, is Skeleton, is WitherSkeleton -> removeCrowd(e)
            else -> dropSpirit(e.id)
        }
    }

    // Swap-remove: the lists stay in step without shifting.
    private fun dropSpirit(id: Int): Int {
        val i = index.remove(id)
        if (i < 0) return -1
        val kind = kinds.getInt(i)
        val last = spirits.size - 1
        if (i != last) {
            spirits[i] = spirits[last]; kinds.set(i, kinds.getInt(last)); hp.set(i, hp.getDouble(last)); index.put(spirits[i].id, i)
        }
        spirits.removeAt(last); kinds.removeInt(last); hp.removeDouble(last)
        Thorn.removed(kind)
        return kind
    }

    private fun addCrowd(e: Entity) { if (crowdIds.add(e.id)) crowd.add(e) }
    private fun removeCrowd(e: Entity) { if (crowdIds.remove(e.id)) crowd.remove(e) }

    // Health tags: "[Lv403]  Spirit Wolf 12.2M/12.2M❤", rabbits and the bear "Spirit Rabbit 6.5M❤". A tag is its spirit's
    // id + 1 (BR), else the nearest spirit under it. Damage numbers are bare digits.
    private fun named(stand: ArmorStand) {
        val text = stand.customName?.string ?: return
        if (text == "Spirit Bow") { if (stand !in bows) bows.add(stand); return }
        val heart = text.indexOf('❤')
        if (heart < 0) { damageNumber(stand, text); return }
        if (!text.contains("Spirit")) { if (text.contains("Thorn")) Thorn.health = health(text, heart); return }
        tagIds.add(stand.id)
        var spirit = tagSpirit.get(stand.id)
        if (spirit < 0) {
            spirit = if (index.containsKey(stand.id - 1)) stand.id - 1 else nearestSpirit(stand)
            if (spirit < 0) return
            tagSpirit.put(stand.id, spirit)
        }
        val i = index.get(spirit)
        if (i >= 0) hp.set(i, health(text, heart))
    }

    private fun nearestSpirit(stand: ArmorStand): Int {
        var best = 4.0; var id = -1
        for (e in spirits) {
            val dx = e.x - stand.x; val dz = e.z - stand.z; val d = dx * dx + dz * dz
            if (d < best && stand.y > e.y) { best = d; id = e.id }
        }
        return id
    }

    // The current health: the number before "/" or "❤", with k/M/B.
    private fun health(text: String, heart: Int): Double {
        val slash = text.lastIndexOf('/', heart)
        val end = if (slash >= 0) slash else heart
        var start = end
        while (start > 0 && text[start - 1] != ' ') start--
        if (start >= end) return Double.NaN
        val unit = when (text[end - 1]) { 'k' -> 1e3; 'M' -> 1e6; 'B' -> 1e9; else -> 1.0 }
        val digits = if (unit == 1.0) text.substring(start, end) else text.substring(start, end - 1)
        return (digits.replace(",", "").toDoubleOrNull() ?: return Double.NaN) * unit
    }

    private fun damageNumber(stand: ArmorStand, text: String) {
        val damage = HitDamage.parse(text)
        if (damage.isNaN()) return
        if (ticks - hitAt <= HitDamage.WINDOW) {
            val target = mc.level?.getEntity(hitId) ?: return
            val dx = target.x - stand.x; val dz = target.z - stand.z
            if (dx * dx + dz * dz <= 4.0) HitDamage.learned(hitItem, damage)
        } else if (ticks - useAt <= HitDamage.WINDOW) {
            val p = mc.player ?: return
            if (p.distanceToSqr(stand) <= 100.0) HitDamage.learned(useItem, damage)
        }
    }

    // Called by EntityVisibilityBridge.
    @JvmStatic
    fun hidesMob(entity: Entity): Boolean {
        val id = entity.id
        if (HideCrowd.enabled && id != decoyId && id in crowdIds) return true
        return M4Highlight.hides(entity)
    }

    @JvmStatic
    fun hidesTag(entity: ArmorStand): Boolean = HideSpiritTags.enabled && entity.id in tagIds

    @JvmStatic
    fun hidesActive(): Boolean = active && (HideCrowd.enabled || HideSpiritTags.enabled || M4Highlight.hidesAny())

    private fun clearEntities() {
        active = false
        thornEntity = null; thornId = Int.MIN_VALUE; bearEntity = null
        spirits.clear(); kinds.clear(); hp.clear(); index.clear(); unnamed.clear(); bows.clear(); tagIds.clear(); tagSpirit.clear()
        crowd.clear(); crowdIds.clear(); decoyId = Int.MIN_VALUE
        hutchCounts.fill(0); hutchText.fill(null); underThorn = 0; rabbitsMid = 0
        M4Waypoints.clearRings()
        Thorn.clearSpirits()
    }

    // Boss state belongs to a world: entering the boss in another one is a new run. inBoss is position-based, so a ghost
    // leaving and coming back must not reset it.
    private var bossLevel = WeakReference<ClientLevel?>(null)

    private fun enterBoss() {
        myClass = DungeonUtils.currentDungeonPlayer.clazz
        val level = mc.level ?: return
        if (bossLevel.get() !== level) {
            bossLevel = WeakReference(level)
            Thorn.reset(DungeonUtils.floor?.isMM == true)
            BearTrail.clear()
            decoyIndex = Int.MAX_VALUE; decoyBox = null; lastWarned = -1
            M4Waypoints.reset(); StunTimer.reset()
        }
        for (e in level.getEntities(null as Entity?, ARENA)) track(e)
        restoreLamps(level)
        active = true
    }

    // The ring is blocks, sent again in full with the chunks: a rejoin reads the count back.
    private fun restoreLamps(level: ClientLevel) {
        var lit = 0
        val pos = BlockPos.MutableBlockPos()
        for (i in 0 until Thorn.lamps) {
            pos.set(Thorn.lampX(i), Thorn.LAMP_Y, Thorn.lampZ(i))
            if (level.getBlockState(pos).`is`(Blocks.SEA_LANTERN)) lit++
        }
        Thorn.restore(lit)
    }

    var ticks = 0
        private set

    private fun tick() {
        if (myClass == DungeonClass.EMPTY) myClass = DungeonUtils.currentDungeonPlayer.clazz
        val now = ServerUtils.serverTicks
        Thorn.expire(now)
        if (unnamed.isNotEmpty()) {
            val it = unnamed.iterator()
            while (it.hasNext()) { val s = it.next(); if (s.customName != null) { named(s); it.remove() } else if (s.isRemoved) it.remove() }
        }
        if (++ticks % 20 == 0 && !Thorn.holding) mc.level?.let(::restoreLamps)

        // Positions move every tick; only worked out for what shows them.
        val hutches = Rabbits.enabled && Rabbits.hutches
        if (MobCounter.enabled && MobCounter.mobHud.enabled || hutches) {
            hutchCounts.fill(0); underThorn = 0; rabbitsMid = 0
            for (i in spirits.indices) {
                val e = spirits[i]
                val rabbit = kinds.getInt(i) == Thorn.RABBIT
                if (e.y < 75 && (e.x > 21 && e.z > 21 || e.x > 26 && e.z > 16 || e.x > 16 && e.z > 26)) underThorn++
                else if (rabbit) rabbitsMid++
                if (rabbit && hutches) for (h in HUTCHES.indices) {
                    val c = HUTCHES[h]
                    if (Math.abs(e.x - c.x) < 0.5 && Math.abs(e.z - c.z) < 0.5) { hutchCounts[h]++; break }
                }
            }
            for (h in HUTCHES.indices) {
                val n = hutchCounts[h]
                hutchText[h] = when { n == 0 -> null; n < 5 -> "§a$n"; n < 10 -> "§e$n"; else -> "§4$n" }
            }
        }

        M4Waypoints.tick()
        StunTimer.tick(now)

        // the decoy spot matters until the cave for bear 5; stops once the best spot is found
        if ((M4Waypoints.enabled || HideCrowd.enabled) && Thorn.starts <= 5 && decoyIndex > 0 && ticks % 10 == 0) for (e in crowd) if (e.isAlive) decoy(e)
    }

    private fun decoy(e: Entity) {
        for (i in 0 until min(decoyIndex, DECOYS.size / 2)) {
            if (DECOYS[i * 2] + 0.5 == e.x && DECOYS[i * 2 + 1] + 0.5 == e.z) {
                decoyIndex = i; decoyId = e.id
                decoyBox = AABB(e.x - 0.5, e.y, e.z - 0.5, e.x + 0.5, e.y, e.z + 0.5)
                return
            }
        }
    }

    private object BossEvents {
        init {
            on<EntityEvent.Add> { track(entity) }
            on<EntityEvent.Remove> { untrack(entity) }

            // 3 = death
            on<EntityEvent.Event> {
                if (id.toInt() != 3) return@on
                val kind = dropSpirit(entity.id)
                if (kind < 0) return@on
                val now = ServerUtils.serverTicks
                val was = Thorn.holding
                Thorn.died(kind, now)
                if (!was) afterKill()
            }

            on<BlockUpdateEvent> {
                if (pos.y != Thorn.LAMP_Y || updated.block !== Blocks.SEA_LANTERN || old.block !== Blocks.COAL_BLOCK) return@on
                val n = Thorn.lampAt(pos.x, pos.z)
                if (n == 0) return@on
                val now = ServerUtils.serverTicks
                val was = Thorn.holding
                Thorn.lamp(n, now)
                if (!was) afterKill()
            }

            on<MessageEvent.Chat> {
                val now = ServerUtils.serverTicks
                when {
                    THORN_START.containsMatchIn(message) -> Thorn.line(now)
                    message == BEAR_SPAWNED -> Thorn.bearAppeared()
                    message == BOW_DROPPED -> if (Thorn.alive) {
                        Thorn.bowDropped()
                        BearTrail.clear()
                        M4Titles.bearDied()
                    }
                    bowMissed.matches(message) -> { Thorn.missed(); M4Titles.missed() }
                }
            }

            on<TickEvent.End> { tick() }

            on<EntityEvent.SetData> { (entity as? ArmorStand)?.let { if (it.customName != null) { unnamed.remove(it); named(it) } } }

            // after BlockOverkill: a cancelled hit never lands, so nothing to learn
            onSend<ServerboundAttackPacket> { hitId = entityId; hitAt = ticks; hitItem = mc.player?.mainHandItem?.itemId ?: "" }

            onSend<ServerboundUseItemPacket> {
                val item = mc.player?.mainHandItem?.itemId ?: return@onSend
                if (item in WITHER_BLADES) { useAt = ticks; useItem = item }
            }

            onReceive<ClientboundLevelParticlesPacket> {
                val dust = particle as? DustParticleOptions ?: return@onReceive
                val c = dust.color
                if (c.x() != BearTrail.DUST || c.y() != BearTrail.DUST || c.z() != BearTrail.DUST) return@onReceive
                BearTrail.particle(x, y, z, ServerUtils.serverTicks)
            }

            onReceive<ClientboundHurtAnimationPacket> { if (id == thornId) Thorn.hurt = ServerUtils.serverTicks }
        }
    }

    // After a kill that counted: the spawn may have started, or the ring may be nearly full.
    private fun afterKill() {
        if (Thorn.holding) {
            BearTrail.start = Thorn.spawnStart
            if (!Thorn.lastHit) M4Titles.stop()
            return
        }
        val left = Thorn.lamps - Thorn.lit
        if (lastWarned != Thorn.kills && M4Titles.lastKills(left)) lastWarned = Thorn.kills
    }

    fun start() {
        // On -> state reset for a new run and entities seeded; off -> entities cleared (seeded again on the way back in).
        SubscribeWhile.add(BossEvents, ::enterBoss, ::clearEntities) { inBoss() && FEATURES.any { it.enabled } }
    }
}
