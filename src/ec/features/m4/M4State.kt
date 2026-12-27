package adm.ec.features.m4

import adm.ec.AdmMod
import adm.ec.events.BlockUpdateEvent
import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.noControlCodes
import adm.line.Core
import com.engineerclient.thorn.BearTrail
import com.engineerclient.thorn.Thorn
import net.minecraft.core.particles.DustParticleOptions
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.animal.chicken.Chicken
import net.minecraft.world.entity.animal.cow.Cow
import net.minecraft.world.entity.animal.polarbear.PolarBear
import net.minecraft.world.entity.animal.rabbit.Rabbit
import net.minecraft.world.entity.animal.sheep.Sheep
import net.minecraft.world.entity.animal.wolf.Wolf
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.Ghast
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RedstoneLampBlock
import java.util.concurrent.ConcurrentHashMap

internal object M4State {
    private var installed = false
    @Volatile var inF4Boss = false
        private set
    @Volatile var thornEntityId = -1
        private set
    @Volatile var bearEntityId = -1
        private set
    @Volatile var bearSpawnedTick = -1
        private set

    // Entity ID -> Thorn kind for active spirit mobs in the arena.
    val spiritMobs = ConcurrentHashMap<Int, Int>()

    // Real F4/M4 arena bounding box: x in [-36, 47], y in [66, 110], z in [-36, 47]
    const val ARENA_CENTER_X = 5.5
    const val ARENA_CENTER_Z = 5.5
    const val ARENA_MIN_X = -36.0
    const val ARENA_MAX_X = 47.0
    const val ARENA_MIN_Y = 66.0
    const val ARENA_MAX_Y = 110.0
    const val ARENA_MIN_Z = -36.0
    const val ARENA_MAX_Z = 47.0

    private val MISS_RE = Regex(
        """(?i)(?:spirit bow.*miss|arrow.*missed|missed the shot|nothing happened|keep dodging them thorn|has no thumbs|really can't aim|can't hit|missed thorn)""",
    )
    private val SPIRIT_TAG_RE = Regex("""(?i)(spirit\s+(?:cow|sheep|chicken|bat|wolf|rabbit|bear)|[✧✯]?[\d,]+[✧✯]?|❤)""")

    fun serverTick(): Int = Core.serverTick

    fun ensureInstalled() {
        if (installed) return
        installed = true

        on<LevelEvent.Load> { reset() }
        on<LevelEvent.Unload> { reset() }

        on<TickEvent.End> {
            val active = DungeonUtils.inBoss && DungeonUtils.isFloor(4)
            if (!active) {
                if (inF4Boss) reset()
                inF4Boss = false
                return@on
            }
            if (!inF4Boss) {
                inF4Boss = true
                Thorn.reset(DungeonUtils.floor?.isMM == true)
                BearTrail.clear()
                spiritMobs.clear()
                thornEntityId = -1
                bearEntityId = -1
                bearSpawnedTick = -1
            }

            val now = serverTick()
            Thorn.expire(now)
            BearTrail.start = if (Thorn.spawning) Thorn.spawnStart else -1

            val level = AdmMod.mc.level ?: return@on
            if (thornEntityId != -1 && level.getEntity(thornEntityId) == null) {
                thornEntityId = -1
            }
            if (bearEntityId != -1 && level.getEntity(bearEntityId) == null) {
                bearEntityId = -1
            }
            if (thornEntityId == -1 || bearEntityId == -1) {
                for (ent in level.entitiesForRendering()) {
                    if (thornEntityId == -1 && ent is Ghast) {
                        thornEntityId = ent.id
                    }
                    if (bearEntityId == -1 && isSpiritBear(ent)) {
                        bearEntityId = ent.id
                        bearSpawnedTick = now
                        Thorn.bearAppeared()
                    }
                }
            }
        }

        on<BlockUpdateEvent> {
            if (!inF4Boss) return@on
            if (pos.y != Thorn.LAMP_Y) return@on
            val num = Thorn.lampAt(pos.x, pos.z)
            if (num <= 0) return@on
            if (updated.block == Blocks.SEA_LANTERN || updated.block == Blocks.GLOWSTONE ||
                (updated.block == Blocks.REDSTONE_LAMP && updated.getValue(RedstoneLampBlock.LIT))
            ) {
                Thorn.lamp(num, serverTick())
            }
        }

        on<MessageEvent.Chat> {
            if (!inF4Boss) return@on
            val clean = text.noControlCodes.trim()
            if (clean.isEmpty()) return@on

            if (clean.startsWith("Party >", ignoreCase = true) ||
                clean.startsWith("Guild >", ignoreCase = true) ||
                clean.startsWith("Co-op >", ignoreCase = true) ||
                clean.startsWith("Officer >", ignoreCase = true) ||
                clean.startsWith("From ", ignoreCase = true) ||
                clean.startsWith("To ", ignoreCase = true)
            ) return@on

            if (clean.startsWith("[BOSS] Thorn:", ignoreCase = true)) {
                Thorn.line(serverTick())
            }
            if (clean.contains("A Spirit Bear has appeared!", ignoreCase = true)) {
                bearSpawnedTick = serverTick()
                Thorn.bearAppeared()
            }
            if (clean.contains("Spirit Bow", ignoreCase = true) && clean.contains("dropped", ignoreCase = true)) {
                Thorn.bowDropped()
                bearEntityId = -1
                bearSpawnedTick = -1
            }
            if ((clean.contains("deflected", ignoreCase = true) || clean.contains("shot", ignoreCase = true)) && MISS_RE.containsMatchIn(clean)) {
                Thorn.missed()
            } else if (clean.startsWith("[CROWD]", ignoreCase = true) && MISS_RE.containsMatchIn(clean)) {
                Thorn.missed()
            }
        }

        on<EntityEvent.Join> {
            if (!inF4Boss) return@on
            when {
                entity is Ghast -> thornEntityId = entity.id
                isSpiritBear(entity) -> {
                    bearEntityId = entity.id
                    bearSpawnedTick = serverTick()
                    Thorn.bearAppeared()
                }
                else -> {
                    val kind = kindOf(entity)
                    if (kind >= 0 && isInsideArena(entity)) {
                        if (spiritMobs.putIfAbsent(entity.id, kind) == null) {
                            Thorn.added(kind)
                        }
                    }
                }
            }
        }

        on<EntityEvent.Leave> {
            if (!inF4Boss) return@on
            if (entity.id == thornEntityId) {
                thornEntityId = -1
                return@on
            }
            if (entity.id == bearEntityId) {
                bearEntityId = -1
                bearSpawnedTick = -1
                return@on
            }
            val kind = spiritMobs.remove(entity.id)
            if (kind != null) {
                Thorn.removed(kind)
                Thorn.died(kind, serverTick())
            }
        }

        onReceive<ClientboundLevelParticlesPacket> {
            if (!inF4Boss) return@onReceive
            val dust = particle as? DustParticleOptions ?: return@onReceive
            val r = dust.color.x()
            if (kotlin.math.abs(r - BearTrail.DUST) < 0.03f) {
                val px = x
                val py = y
                val pz = z
                val tick = serverTick()
                AdmMod.mc.execute {
                    if (inF4Boss) BearTrail.particle(px, py, pz, tick)
                }
            }
        }

        onReceive<ClientboundHurtAnimationPacket> {
            if (!inF4Boss) return@onReceive
            if (id == thornEntityId) {
                Thorn.hurt = serverTick()
            }
        }
    }

    fun kindOf(entity: Entity): Int = when (entity) {
        is Cow -> Thorn.COW
        is Sheep -> Thorn.SHEEP
        is Chicken -> Thorn.CHICKEN
        is Bat -> Thorn.BAT
        is Wolf -> Thorn.WOLF
        is Rabbit -> Thorn.RABBIT
        else -> -1
    }

    fun isInsideArena(entity: Entity): Boolean =
        entity.x in ARENA_MIN_X..ARENA_MAX_X &&
            entity.y in ARENA_MIN_Y..ARENA_MAX_Y &&
            entity.z in ARENA_MIN_Z..ARENA_MAX_Z

    fun isSpiritAnimal(entity: Entity): Boolean = kindOf(entity) >= 0 && isInsideArena(entity)
    fun isSpiritBear(entity: Entity): Boolean {
        if (!isInsideArena(entity)) return false
        if (entity is PolarBear) return true
        if (entity is Player) {
            return entity.name.string.noControlCodes.equals("Spirit Bear", ignoreCase = true)
        }
        return false
    }
    fun isThorn(entity: Entity): Boolean = entity is Ghast

    fun isCrowd(entity: Entity): Boolean {
        if (entity is Player) {
            if (entity.uuid == AdmMod.mc.player?.uuid) return false
            val teamNames = DungeonUtils.dungeonTeammates.map { it.name.lowercase() }
            if (entity.name.string.noControlCodes.lowercase() in teamNames) return false
            return !isInsideArena(entity) && entity.y >= 74.0
        }
        if (entity is ArmorStand && !isInsideArena(entity) && entity.y >= 74.0) {
            return true
        }
        return false
    }

    fun isSpiritTag(entity: Entity): Boolean {
        if (entity !is ArmorStand) return false
        if (!entity.isInvisible) return false
        val name = entity.customName?.string?.noControlCodes ?: return false
        return SPIRIT_TAG_RE.containsMatchIn(name)
    }

    private fun reset() {
        inF4Boss = false
        thornEntityId = -1
        bearEntityId = -1
        bearSpawnedTick = -1
        spiritMobs.clear()
        Thorn.reset(false)
        BearTrail.clear()
    }
}
