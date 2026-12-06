package com.adm.features.impl.boss

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.BlockUpdateEvent
import com.adm.events.EntityEvent
import com.adm.events.MessageEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.Colors
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.drawSegments
import com.adm.utils.render.drawStyledBox
import com.adm.utils.render.drawText
import com.adm.utils.render.textDim
import com.adm.utils.renderBoundingBox
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.dungeon.showTitle
import com.engineerclient.hud.EngineerHudCache
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.DustParticleOptions
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket
import net.minecraft.util.Mth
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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object M4 : Module(
    name = "M4",
    description = "Thorn in F4 and M4: bear timer, waypoints, highlights, stun, rabbits, titles and mob counts."
) {
    private val hud by HUD("Bear Timer", "Shows the state of the Spirit Bear", false) { example ->
        if (example) return@HUD textDim("§6Bear 1: §e1.45s", 0, 0, Colors.WHITE)
        val floor = DungeonUtils.floor
        if (floor?.floorNumber != 4 || !DungeonUtils.inBoss) return@HUD 0 to 0
        textDim(label(floor.isMM), 0, 0, Colors.WHITE)
    }.withStateHash { if (!inBoss()) 0L else EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(1L, spawnTicks), lit), bearState()) }

    private val waypointsDropDown by DropdownSetting("Waypoints", desc = "Shows the waypoint settings.", label = "Waypoints")
    private val waypointStyle by SelectorSetting("Waypoint Style", BoxStyle.OUTLINE, desc = "Style of the waypoint boxes.").withDependency { waypointsDropDown }
    private val bearSpot by BooleanSetting("Bear Spot", true, desc = "Where the bear spawns: red while it spawns, green when you look at it, gold when close enough to melee.").withDependency { waypointsDropDown }
    private val bearSpotMage by BooleanSetting("Bear Spot Only On Mage", true, desc = "Only shows the bear spot on Mage.").withDependency { waypointsDropDown && bearSpot }
    private val bowSpot by BooleanSetting("Bow Spot", true, desc = "Rings where bows lie and where the next one drops.").withDependency { waypointsDropDown }
    private val bowSpotTank by BooleanSetting("Bow Spot Only On Tank", true, desc = "Only shows the bow spots on Tank.").withDependency { waypointsDropDown && bowSpot }
    private val leaf by BooleanSetting("Leaf", true, desc = "Leaf spots. Other classes: the second leaf all boss. Healer: the first leaf, then the second once you etherwarp onto the first, each gone once reached.").withDependency { waypointsDropDown }
    private val decoySpot by BooleanSetting("Decoy Spot", true, desc = "The best decoy spot left, until the first bear spawns.").withDependency { waypointsDropDown }
    private val caveSpot by BooleanSetting("Cave Spot", true, desc = "Where to right click for cave, for bears 4 and 5.").withDependency { waypointsDropDown }

    private val highlightDropDown by DropdownSetting("Highlight", desc = "Shows the highlight settings.", label = "Highlight")
    private val highlightStyle by SelectorSetting("Highlight Style", BoxStyle.FILLED_OUTLINE, desc = "Style of the highlight boxes.").withDependency { highlightDropDown }
    private val thorn by BooleanSetting("Highlight Thorn", false, desc = "Draws a box around Thorn.").withDependency { highlightDropDown }
    private val thornColor by ColorSetting("Thorn Color", Colors.MINECRAFT_RED, true, desc = "Color of Thorn's box.").withDependency { highlightDropDown && thorn }
    private val bear by BooleanSetting("Highlight Spirit Bear", false, desc = "Draws a box around the Spirit Bear, where the server has it.").withDependency { highlightDropDown }
    private val bearColor by ColorSetting("Spirit Bear Color", Colors.MINECRAFT_LIGHT_PURPLE, true, desc = "Color of the Spirit Bear's box.").withDependency { highlightDropDown && bear }
    private val animals by BooleanSetting("Highlight Animals", true, desc = "Draws a box around every animal, one color per kind.").withDependency { highlightDropDown }
    private val hideHighlighted by BooleanSetting("Hide Highlighted Mobs", false, desc = "Stops drawing the mobs that have a box: Thorn, the Spirit Bear and the animals, each only while its highlight is on.").withDependency { highlightDropDown }

    private val stunDropDown by DropdownSetting("Stun", desc = "Shows the stun settings.", label = "Stun")
    private val stunHud by HUD("Stun Timer", "How long Thorn stays stunned.", true, 10, 25) { example ->
        if (example) return@HUD textDim("§5Stunned for 3.45s", 0, 0, Colors.WHITE)
        if (!stunShown()) return@HUD 0 to 0
        textDim(if (stunTicks >= 0) "§5Stunned for ${seconds(stunTicks)}" else "§5Stunned for §cN/A", 0, 0, Colors.WHITE)
    }.withStateHash { if (!stunShown()) 0L else if (stunTicks >= 0) EngineerHudCache.tickToken() else 1L }.withDependency { stunDropDown }
    private val stunHelper by BooleanSetting("Stun Helper", true, desc = "Counts down to each stun at its spot.").withDependency { stunDropDown }
    private val stunHealer by BooleanSetting("Only On Healer", true, desc = "Only shows the stun timer and helper on Healer.").withDependency { stunDropDown }

    private val rabbitsDropDown by DropdownSetting("Rabbits", desc = "Shows the rabbit settings.", label = "Rabbits")
    private val rabbitHud by HUD("Rabbit Countdown", "M4: time until rabbits spawn, once the first bear starts spawning, with the air and ground mobs left.", true, 10, 40) { example ->
        if (!example && !rabbitsCounting()) return@HUD 0 to 0
        var width = textDim(if (example) "§bRabbits in 31.50s" else "§bRabbits in ${seconds(RABBIT_TICKS - bossTicks)}", 0, 0, Colors.WHITE).first
        var y = 9
        // Air: chickens and bats; ground: the other four. A line with 0 is hidden.
        val air = if (example) 3 else airMobs()
        val ground = if (example) 7 else total - air
        if (air > 0) { width = maxOf(width, textDim("§fAir: §e$air", 0, y, Colors.WHITE).first); y += 9 }
        if (ground > 0) { width = maxOf(width, textDim("§fGround: §e$ground", 0, y, Colors.WHITE).first); y += 9 }
        width to y - 1
    }.withStateHash { EngineerHudCache.tickWhile(rabbitsCounting()) }.withDependency { rabbitsDropDown }
    private val hutches by BooleanSetting("Hutches", true, desc = "How many rabbits sit in each hutch.").withDependency { rabbitsDropDown }

    private val titlesDropDown by DropdownSetting("Titles", desc = "Shows the title settings. Leave a title blank to turn it off.", label = "Titles")
    private val hideTitles by BooleanSetting("Hide Default Titles", true, desc = "Hides Hypixel's titles in the boss, such as bow pickups and bear deaths.").withDependency { titlesDropDown }
    private val killTitle by StringSetting("Kill Title", "§aResume Killing", 64, desc = "When the bear dies.", placeholder = "").withDependency { titlesDropDown }
    private val stopTitle by StringSetting("Stop Title", "§cSTOP KILLING", 64, desc = "When the last lamp lights and the bear starts spawning.", placeholder = "").withDependency { titlesDropDown }
    private val missTitle by StringSetting("Miss Title", "§cBow Missed", 64, desc = "When the Spirit Bow misses Thorn.", placeholder = "").withDependency { titlesDropDown }
    private val titleTime by NumberSetting("Title Time", 1.0, 0.5..5.0, 0.1, desc = "How long a title stays up.", unit = "s").withDependency { titlesDropDown }

    private val mobDropDown by DropdownSetting("Mob Display", desc = "Shows the mob display settings.", label = "Mob Display")
    private val mobHud by HUD("Mob Counter", "Alive animals by kind, those under Thorn and rabbits in the middle.", true, 10, 55) { example ->
        if (!example && !inBoss()) return@HUD 0 to 0
        var width = textDim("Mobs: ${if (example) 0 else total}", 0, 0, Colors.WHITE).first
        for (i in ANIMALS.indices) width = maxOf(width, textDim("${ANIMAL_NAMES[i]}: ${if (example) 0 else counts[i]}", 0, (i + 1) * 9, ANIMAL_COLORS[i]).first)
        width = maxOf(width, textDim("Under Thorn: ${if (example) 0 else underThorn}", 0, 63, thornColor).first)
        width = maxOf(width, textDim("Rabbits in Mid: ${if (example) 0 else rabbitsMid}", 0, 72, ANIMAL_COLORS[RABBIT]).first)
        width to 80
    }.withStateHash { if (inBoss()) mobHash else 0L }.withDependency { mobDropDown }
    private val overkillHud by HUD("Overkill Counter", "Animals killed while the bear spawns or is alive, by kind.", true, 10, 150) { example ->
        if (!example && !inBoss()) return@HUD 0 to 0
        var width = textDim("Overkill: ${if (example) 0 else overkill.sum()}", 0, 0, Colors.WHITE).first
        for (i in ANIMALS.indices) width = maxOf(width, textDim("${ANIMAL_NAMES[i]}: ${if (example) 0 else overkill[i]}", 0, (i + 1) * 9, ANIMAL_COLORS[i]).first)
        width to 62
    }.withStateHash { if (inBoss()) overkillHash else 0L }.withDependency { mobDropDown }

    private val miscDropdown by DropdownSetting("Misc", desc = "Shows misc m4 settings", label = "Misc")
    private val hideCrowd by BooleanSetting("Hide Crowd", false, desc = "Stops drawing the crowd mobs you put decoys on, except the one at the best decoy spot.").withDependency { miscDropdown }
    private val hideAnimalTags by BooleanSetting("Hide Animal Name Tags", false, desc = "Hides the health name tags above the animals.").withDependency { miscDropdown }


    private fun inBoss() = DungeonUtils.floor?.floorNumber == 4 && DungeonUtils.inBoss
    // Your class, looked up on entering the boss: currentDungeonPlayer builds your name string and searches the party
    // on every call, and it doesn't change mid-boss.
    private var myClass = DungeonClass.EMPTY
    private fun isClass(clazz: DungeonClass) = myClass == clazz
    private fun seconds(ticks: Int) = "${ticks / 20}.${((ticks % 20) * 5).toString().padStart(2, '0')}s"

    private fun stunShown() = inBoss() && (!stunHealer || isClass(DungeonClass.HEALER))
    private fun airMobs() = counts[CHICKEN] + counts[BAT]
    private fun rabbitsCounting() = inBoss() && DungeonUtils.floor?.isMM == true && starts > 0 && bossTicks < RABBIT_TICKS

    private const val LAMP_Y = 77
    // Measured over 16 F4 bears: the spawn took 67-72 ticks after the last lamp/kill, 68.8 on average.
    private const val SPAWN_TICKS = 70
    private const val RABBIT_TICKS = 630
    private const val STUN_TICKS = 82
    private const val FIRST_STUN_TICKS = 230
    private const val SECOND_STUN_TICKS = 33
    private val BEAR_LAMP = BlockPos.asLong(7, LAMP_Y, 34)

    // One lamp lights per kill, in this order (pos -> lamp number); last lit -> bear spawn timer starts.
    private val normalLamps = lamps(
        -3, 33, -9, 31, -16, 26, -20, 20, -23, 13, -24, 6, -24, 0, -22, -7, -18, -13, -12, -19, -5, -22, 1, -24, 8, -24,
        14, -23, 21, -19, 27, -14, 31, -8, 33, -1, 34, 5, 33, 12, 31, 19, 27, 25, 20, 30, 14, 33, 7, 34
    )
    private val masterLamps = lamps(
        -2, 33, -7, 32, -13, 28, -17, 24, -21, 18, -23, 13, -24, 7, -24, 2, -23, -4, -21, -9, -17, -14, -12, -19, -6, -22,
        -1, -23, 5, -24, 10, -24, 16, -22, 21, -19, 27, -15, 30, -10, 32, -5, 34, 1, 34, 7, 33, 12, 31, 18, 28, 23, 23, 28,
        18, 31, 12, 33, 7, 34
    )

    private fun lamps(vararg xz: Int) = Long2IntOpenHashMap(xz.size / 2).apply {
        for (i in xz.indices step 2) put(BlockPos.asLong(xz[i], LAMP_Y, xz[i + 1]), i / 2 + 1)
    }

    private const val THORN_START = "[BOSS] Thorn: Welcome Adventurers! I am Thorn, the Spirit! And host of the Vegan Trials!"
    private const val BEAR_SPAWNED = "A Spirit Bear has appeared!"
    private const val BOW_DROPPED = "The Spirit Bow has dropped!"
    private val bowMissed = Regex("""^\[CROWD] [^:]+: (Yeah!!! Keep dodging them Thorn!|\w+ missed the shot! No way!! Hahaha|My goodness, \w+ really can't aim!!|Alright those humans are a joke, missing easy shots like that\.\.\.|\w+ has no thumbs!)$""")

    private val ANIMALS = arrayOf(Cow::class.java, Sheep::class.java, Chicken::class.java, Bat::class.java, Wolf::class.java, Rabbit::class.java)
    private val ANIMAL_NAMES = arrayOf("Cows", "Sheep", "Chickens", "Bats", "Wolves", "Rabbits")
    private val ANIMAL_COLORS = arrayOf(Colors.MINECRAFT_AQUA, Colors.MINECRAFT_YELLOW, Colors.MINECRAFT_RED, Colors.MINECRAFT_DARK_BLUE, Colors.MINECRAFT_GOLD, Colors.MINECRAFT_DARK_GREEN)
    private const val CHICKEN = 2
    private const val BAT = 3
    private const val RABBIT = 5

    private fun animalType(entity: Entity): Int {
        for (i in ANIMALS.indices) if (ANIMALS[i].isInstance(entity)) return i
        return -1
    }

    private val ARENA = AABB(-36.0, 68.0, -36.0, 47.0, 110.0, 47.0)
    private val HUTCHES = arrayOf(
        Vec3(16.5, 71.5, -21.5), Vec3(32.5, 71.5, -5.5), Vec3(32.5, 71.5, 16.5), Vec3(16.5, 71.5, 32.5),
        Vec3(-5.5, 71.5, 32.5), Vec3(-21.5, 71.5, 16.5), Vec3(-21.5, 71.5, -5.5), Vec3(-5.5, 71.5, -21.5)
    )
    private val BOW_DROPS = arrayOf(
        Vec3(5.0, 69.0, 4.0), Vec3(9.0, 69.0, 14.0), Vec3(16.0, 70.0, 7.0), Vec3(-2.0, 69.0, 0.0), Vec3(23.0, 69.0, 15.0),
        Vec3(3.0, 69.0, 21.0), Vec3(25.0, 69.0, 3.0), Vec3(24.0, 69.0, 25.0), Vec3(-2.0, 69.0, -6.0), Vec3(5.0, 71.0, -11.0),
        Vec3(12.0, 69.0, -4.0), Vec3(-1.0, 69.0, 11.0), Vec3(-18.0, 69.0, 6.0), Vec3(-15.0, 69.0, 24.0), Vec3(24.0, 69.0, -15.0),
        Vec3(-15.0, 69.0, -16.0), Vec3(-7.0, 69.0, 28.0), Vec3(0.0, 69.0, -15.0)
    )
    private val FIRST_STUN = Vec3(1.5, 86.0, 28.5)
    private val SECOND_STUN = Vec3(25.5, 85.0, 20.5)

    // Decoy spots (x, z), best first; the first six have a cave spot.
    private val DECOYS = intArrayOf(
        26, 29, 29, 26, 31, 28, 27, 32, 21, 31, 32, 21, 19, 33, 33, 19, 30, 32, 33, 30, 27, 35,
        32, 34, 35, 31, 29, 36, 34, 24, 35, 27, 37, 27, 27, 38, 24, 37, 21, 36, 24, 40
    )
    private val CAVES = arrayOf(
        Vec3(28.0, 75.5, 28.0), Vec3(28.0, 75.5, 28.0), Vec3(29.0, 75.5, 29.0),
        Vec3(29.0, 75.5, 29.0), Vec3(20.0, 76.5, 30.0), Vec3(29.0, 76.5, 22.0)
    )
    private val LEAVES = arrayOf(BlockPos(-5, 83, 27), BlockPos(27, 81, 18))
    private val DECOY_NAMES = setOf("Lost Adventurer", "Crypt Souleater", "Crypt Dreadlord", "Diamond Guy")

    // Lamps: -1 = last lamp unlit; 0 = bear up; else t until spawn.
    private var spawnTicks = -1
    private var lit = 0

    // Bears that started spawning, spawned and died; ticks since Thorn's first line.
    private var starts = 0
    private var spawns = 0
    private var kills = 0
    private var bossTicks = 0
    private var bossStarted = false
    private fun spawning() = starts > spawns
    private fun spawned() = spawns > kills
    // 0 = killing, 1 = spawning, 2 = alive.
    private fun bearState() = if (spawning()) 1 else if (spawned()) 2 else 0

    private var stunTicks = FIRST_STUN_TICKS
    private var firstStun = FIRST_STUN_TICKS
    private var secondStun = -1
    private var secondStunStarted = false
    @Volatile private var thornId = Int.MIN_VALUE

    // Entities: kept from entity packets (add, remove, data) while in the boss; seeded from the level as the listeners subscribe.
    private var thornEntity: Ghast? = null
    private var bearEntity: Player? = null
    private val stands = ArrayList<ArmorStand>()
    private val standNames = ArrayList<Component?>()
    private val bowNames = ArrayList<ArmorStand>()
    private val decoyCandidates = ArrayList<Entity>()
    // Ids of decoyCandidates, for the per-frame hide check; the one at the best decoy spot stays drawn.
    private val crowdIds = IntOpenHashSet()
    // Stands whose name is an animal's health tag.
    private val tagIds = IntOpenHashSet()
    private var decoyId = Int.MIN_VALUE
    private val animalList = ArrayList<Entity>()
    private val animalIds = IntOpenHashSet()
    private val animalTypes = IntArrayList()
    private val counts = IntArray(ANIMALS.size)
    private var total = 0
    private var underThorn = 0
    private var rabbitsMid = 0
    private var mobHash = 0L

    private val hutchCounts = IntArray(HUTCHES.size)
    private val hutchShown = IntArray(HUTCHES.size)
    private val hutchText = arrayOfNulls<String>(HUTCHES.size)
    private val HUTCH_HIGH = Array(HUTCHES.size) { HUTCHES[it].add(0.0, 0.5, 0.0) }

    private val overkill = IntArray(ANIMALS.size)
    private var overkillHash = 1L

    private var bearSpawnX = 5.5
    private var bearSpawnZ = 5.5
    private var bearBox = bearBox(5.5, 5.5)
    private var nextBow: Vec3? = null
    private var decoyIndex = Int.MAX_VALUE
    private var decoyBox: AABB? = null
    // Healer: index of the leaf to show next; LEAVES.size = all reached.
    private var leafStep = 0

    private val LEAF_BOXES = Array(LEAVES.size) { AABB(LEAVES[it]) }
    private val CAVE_BOXES = Array(CAVES.size) { val c = CAVES[it]; AABB(c.x, c.y, c.z, c.x + 1, c.y, c.z + 1) }

    private fun bearBox(x: Double, z: Double) = AABB(x - 0.3, 69.85, z - 0.3, x + 0.3, 71.65, z + 0.3)

    private var labelKey = Long.MIN_VALUE
    private var labelText = ""

    private fun label(master: Boolean): String {
        val key = (spawnTicks.toLong() shl 32) or (lit.toLong() shl 3) or (bearState().toLong() shl 1) or (if (master) 1L else 0L)
        if (key != labelKey) {
            labelKey = key
            labelText = "§6Bear ${kills + 1}: " + when {
                spawning() -> "§e${seconds(max(spawnTicks, 0))}"
                spawned() -> "§aAlive!"
                else -> "§d$lit/${if (master) masterLamps.size else normalLamps.size}"
            }
        }
        return labelText
    }

    // Stun countdown text, rebuilt only when the tick count changes, not every frame.
    private class TimerText {
        private var key = Int.MIN_VALUE
        private var text = ""
        fun get(ticks: Int): String {
            if (ticks != key) {
                key = ticks
                text = "§5${seconds(ticks)}"
            }
            return text
        }
    }
    private val firstStunText = TimerText()
    private val secondStunText = TimerText()

    private fun title(text: String) {
        if (text.isNotBlank()) mc.execute { showTitle(text, titleTime) }
    }

    private fun underThorn(e: Entity) = e.y < 75 && (e.x > 21 && e.z > 21 || e.x > 26 && e.z > 16 || e.x > 16 && e.z > 26)

    private fun inArena(e: Entity) =
        e.x >= ARENA.minX && e.x <= ARENA.maxX && e.y >= ARENA.minY && e.y <= ARENA.maxY && e.z >= ARENA.minZ && e.z <= ARENA.maxZ

    // A new entity in the boss, or one already there when seeding: sorts it into what this module keeps.
    private fun track(entity: Entity) {
        if (!entity.isAlive || !inArena(entity)) return
        when (entity) {
            is Ghast -> {
                thornEntity = entity
                thornId = entity.id
            }
            // A player's name is fixed when it is added, so it is only read here.
            is Player -> {
                val name = entity.plainTextName
                if (name.startsWith("Spirit Bear")) {
                    bearEntity = entity
                }
                else if (name in DECOY_NAMES) addCrowd(entity)
            }
            // Name and item come in later packets: checkStands picks them up.
            is ArmorStand -> if (entity !in stands) {
                stands.add(entity)
                standNames.add(null)
            }
            is Zombie, is Skeleton, is WitherSkeleton -> addCrowd(entity)
            else -> syncAnimal(entity)
        }
    }

    // Gone: unloaded or died.
    private fun untrack(entity: Entity) {
        when (entity) {
            is Ghast -> if (entity === thornEntity) {
                thornEntity = null
                thornId = Int.MIN_VALUE
            }
            is Player -> {
                if (entity === bearEntity) bearEntity = null
                removeCrowd(entity)
            }
            is ArmorStand -> {
                val i = stands.indexOf(entity)
                if (i >= 0) {
                    stands.removeAt(i)
                    standNames.removeAt(i)
                }
                bowNames.remove(entity)
                tagIds.remove(entity.id)
            }
            is Zombie, is Skeleton, is WitherSkeleton -> removeCrowd(entity)
            else -> removeAnimal(entity)
        }
    }

    private fun addCrowd(entity: Entity) {
        if (crowdIds.add(entity.id)) decoyCandidates.add(entity)
    }

    private fun removeCrowd(entity: Entity) {
        if (crowdIds.remove(entity.id)) decoyCandidates.remove(entity)
    }

    // A health tag ("... 1/1❤") naming one of the six animals.
    private fun isAnimalTag(text: String): Boolean {
        if (text.indexOf('❤') < 0) return false
        return text.contains("Spirit")
    }

    // Render thread, per entity: skipped before the render state is built. The sets are only filled in the boss.
    @JvmStatic
    fun hidesMob(entity: Entity): Boolean {
        val id = entity.id
        if (hideCrowd && id != decoyId && id in crowdIds) return true
        if (!hideHighlighted) return false
        return thorn && id == thornId || bear && entity === bearEntity || animals && id in animalIds
    }

    @JvmStatic
    fun hidesTag(entity: ArmorStand): Boolean = hideAnimalTags && entity.id in tagIds

    @JvmStatic
    fun hidesActive(): Boolean = enabled && (hideCrowd || hideAnimalTags || hideHighlighted && (thorn || bear || animals))

    // Name compared by reference: a new packet means a new object, so the string check only runs then.
    private fun checkStands() {
        for (i in stands.indices) {
            val stand = stands[i]
            val name = stand.customName
            if (name !== standNames[i]) {
                standNames[i] = name
                val text = name?.string
                if (text == "Spirit Bow") { if (stand !in bowNames) bowNames.add(stand) } else bowNames.remove(stand)
                if (text != null && isAnimalTag(text)) tagIds.add(stand.id) else tagIds.remove(stand.id)
            }
        }
    }


    // Counted: alive, in the arena, and not one of the invisible bats.
    private fun countsAsAnimal(entity: Entity) =
        entity.isAlive && !entity.isRemoved && !(entity is Bat && entity.isInvisible) && inArena(entity)

    // Adds or removes one entity so the animal list matches countsAsAnimal.
    private fun syncAnimal(entity: Entity) {
        val type = animalType(entity)
        if (type < 0) return
        val tracked = entity.id in animalIds
        if (countsAsAnimal(entity)) {
            if (tracked) return
            animalIds.add(entity.id)
            animalList.add(entity)
            animalTypes.add(type)
            counts[type]++
            total++
        } else if (tracked) removeAnimal(entity)
    }

    private fun removeAnimal(entity: Entity) {
        if (!animalIds.remove(entity.id)) return
        val i = animalList.indexOf(entity)
        if (i < 0) return
        // Swap-remove keeps both lists in step without shifting.
        val last = animalList.size - 1
        counts[animalTypes.getInt(i)]--
        animalList[i] = animalList[last]
        animalTypes.set(i, animalTypes.getInt(last))
        animalList.removeAt(last)
        animalTypes.removeInt(last)
        total--
    }

    private fun clearEntities() {
        thornEntity = null
        thornId = Int.MIN_VALUE
        bearEntity = null
        stands.clear()
        standNames.clear()
        bowNames.clear()
        decoyCandidates.clear()
        crowdIds.clear()
        tagIds.clear()
        decoyId = Int.MIN_VALUE
        animalList.clear()
        animalTypes.clear()
        animalIds.clear()
        counts.fill(0)
        total = 0
        underThorn = 0
        rabbitsMid = 0
        hutchCounts.fill(0)
        hutchShown.fill(0)
        hutchText.fill(null)
        nextBow = null
        rings.clear()
    }

    // World the boss state belongs to: entering the boss in another world means a new run.
    private var bossLevel = WeakReference<ClientLevel?>(null)

    // Runs as the listeners subscribe (entering the boss). Boss state resets only for a new world: inBoss is position-based,
    // so a ghost flying out and back in would otherwise wipe the lamp and bear counts mid-boss.
    // Then entities that loaded before you entered (Thorn while walking in, everything on a rejoin) are seeded;
    // this runs in the same tick the listeners subscribe, so nothing can load in between.
    private fun enterBoss() {
        myClass = DungeonUtils.currentDungeonPlayer.clazz
        val level = mc.level ?: return
        if (bossLevel.get() !== level) {
            bossLevel = WeakReference(level)
            resetBoss()
        }
        for (entity in level.getEntities(null as Entity?, ARENA)) track(entity)
    }

    private fun resetBoss() {
        resetTrail()
        overkill.fill(0)
        overkillHash = 1L
        lit = 0
        spawnTicks = -1
        starts = 0
        spawns = 0
        kills = 0
        bossTicks = 0
        bossStarted = false
        stunTicks = FIRST_STUN_TICKS
        firstStun = FIRST_STUN_TICKS
        secondStun = -1
        secondStunStarted = false
        bearSpawnX = 5.5
        bearSpawnZ = 5.5
        bearBox = bearBox(5.5, 5.5)
        decoyIndex = Int.MAX_VALUE
        decoyBox = null
        decoyId = Int.MIN_VALUE
        leafStep = 0
    }

    private fun tick() {
        // On a rejoin the party list can fill in after you're already in the boss: keep looking until your class is known.
        if (myClass == DungeonClass.EMPTY) myClass = DungeonUtils.currentDungeonPlayer.clazz
        checkStands()

        // Positions move every tick, so where the animals are is still worked out here.
        hutchCounts.fill(0)
        underThorn = 0
        rabbitsMid = 0
        for (i in animalList.indices) {
            val entity = animalList[i]
            val type = animalTypes.getInt(i)
            if (underThorn(entity)) underThorn++
            else if (type == RABBIT) rabbitsMid++
            if (type == RABBIT) for (h in HUTCHES.indices) {
                val hutch = HUTCHES[h]
                if (entity.x > hutch.x - 0.5 && entity.x < hutch.x + 0.5 && entity.z > hutch.z - 0.5 && entity.z < hutch.z + 0.5) hutchCounts[h]++
            }
        }
        for (h in HUTCHES.indices) {
            val count = hutchCounts[h]
            if (count == hutchShown[h]) continue
            hutchShown[h] = count
            hutchText[h] = when {
                count == 0 -> null
                count < 5 -> "§a$count"
                count < 10 -> "§e$count"
                else -> "§4$count"
            }
        }

        var h = EngineerHudCache.mix(1L, total)
        for (c in counts) h = EngineerHudCache.mix(h, c)
        h = EngineerHudCache.mix(EngineerHudCache.mix(h, underThorn), rabbitsMid)
        mobHash = EngineerHudCache.mix(h, thornColor.rgba)

        val thorn = thornEntity
        if (thorn != null) {
            // Bear spawns on a 0.7 circle around the middle, nearest where Thorn was as it started.
            if (spawning() && hasSpawnPrediction) {
                if (spawnPredX != bearSpawnX || spawnPredZ != bearSpawnZ) {
                    bearSpawnX = spawnPredX
                    bearSpawnZ = spawnPredZ
                    bearBox = bearBox(spawnPredX, spawnPredZ)
                }
            } else if (!spawning()) {
                val angle = atan2(thorn.z - 5.5, thorn.x - 5.5)
                val x = 5.5 + 0.7 * cos(angle)
                val z = 5.5 + 0.7 * sin(angle)
                if (x != bearSpawnX || z != bearSpawnZ) {
                    bearSpawnX = x
                    bearSpawnZ = z
                    bearBox = bearBox(x, z)
                }
            }
            // Thorn starts at angle 0 and swings negative before the first stun; the second is timed off him passing 0.
            if (!secondStunStarted && atan2(thorn.x - 5.5, thorn.z - 5.5) > 0) {
                secondStun = SECOND_STUN_TICKS
                secondStunStarted = true
            }
        }

        // The next bow drops at the spot nearest the bear.
        nextBow = if (bowNames.isEmpty() || spawning() || spawned()) {
            val bear = bearEntity
            if (bear != null && spawned()) {
                var best = BOW_DROPS[0]
                var bestDist = Double.MAX_VALUE
                for (spot in BOW_DROPS) {
                    val d = (spot.x - bear.x) * (spot.x - bear.x) + (spot.z - bear.z) * (spot.z - bear.z)
                    if (d < bestDist) { bestDist = d; best = spot }
                }
                best
            } else BOW_DROPS[0]
        } else null

        // The decoy spot only matters until the cave for bear 5; stops early once the best spot is found.
        if (starts <= 5 && decoyIndex > 0) for (i in decoyCandidates.indices) {
            val entity = decoyCandidates[i]
            if (entity.isAlive) decoy(entity)
        }
    }

    // Etherwarp puts you on top of the block: standing on a leaf marks it, and any before it, reached.
    private fun checkLeaves() {
        if (leafStep >= LEAVES.size) return
        val player = mc.player ?: return
        if (!player.onGround()) return
        val x = Mth.floor(player.x)
        val y = Mth.floor(player.y) - 1
        val z = Mth.floor(player.z)
        for (i in leafStep until LEAVES.size) {
            val leaf = LEAVES[i]
            if (leaf.x == x && leaf.y == y && leaf.z == z) leafStep = i + 1
        }
    }

    private fun decoy(entity: Entity) {
        for (i in 0 until minOf(decoyIndex, DECOYS.size / 2)) {
            if (DECOYS[i * 2] + 0.5 == entity.x && DECOYS[i * 2 + 1] + 0.5 == entity.z) {
                decoyIndex = i
                decoyId = entity.id
                decoyBox = AABB(entity.x - 0.5, entity.y, entity.z - 0.5, entity.x + 0.5, entity.y, entity.z + 0.5)
                return
            }
        }
    }

    private fun RenderExtractEvent.box(entity: Entity?, color: Color) {
        if (entity == null || entity.isRemoved || !entity.isAlive) return
        drawStyledBox(entity.renderBoundingBox, color, highlightStyle, true)
    }

    // How far along your look the box is, or -1 if you aren't looking at it (0 from inside it). Ray-box test without allocating.
    private fun lookDistance(box: AABB): Double {
        val player = mc.player ?: return -1.0
        val yaw = Math.toRadians(player.yRot.toDouble())
        val pitch = Math.toRadians(player.xRot.toDouble())
        val dx = -sin(yaw) * cos(pitch)
        val dy = -sin(pitch)
        val dz = cos(yaw) * cos(pitch)
        var near = Double.NEGATIVE_INFINITY
        var far = Double.POSITIVE_INFINITY
        // Per axis: where the ray enters and leaves the box's slab; parallel to it -> must already be inside.
        for (axis in 0..2) {
            val origin: Double; val d: Double; val lo: Double; val hi: Double
            when (axis) {
                0 -> { origin = player.x; d = dx; lo = box.minX; hi = box.maxX }
                1 -> { origin = player.eyeY; d = dy; lo = box.minY; hi = box.maxY }
                else -> { origin = player.z; d = dz; lo = box.minZ; hi = box.maxZ }
            }
            if (d == 0.0) {
                if (origin < lo || origin > hi) return -1.0
                continue
            }
            val t1 = (lo - origin) / d
            val t2 = (hi - origin) / d
            near = max(near, min(t1, t2))
            far = min(far, max(t1, t2))
        }
        if (near > far || far < 0) return -1.0
        return max(near, 0.0)
    }

    // Ring segments for each spot drawn so far this boss: spots don't move, so each is built once.
    private const val RING_SEGMENTS = 32
    private val RING_COS = DoubleArray(RING_SEGMENTS + 1) { 1.5 * cos(2 * Math.PI * it / RING_SEGMENTS) }
    private val RING_SIN = DoubleArray(RING_SEGMENTS + 1) { 1.5 * sin(2 * Math.PI * it / RING_SEGMENTS) }

    private class Ring(val x: Double, val y: Double, val z: Double) {
        val coords = DoubleArray(RING_SEGMENTS * 6).also { c ->
            var n = 0
            for (i in 0 until RING_SEGMENTS) {
                c[n++] = x + RING_COS[i]; c[n++] = y; c[n++] = z + RING_SIN[i]
                c[n++] = x + RING_COS[i + 1]; c[n++] = y; c[n++] = z + RING_SIN[i + 1]
            }
        }
    }
    private val rings = ArrayList<Ring>()

    private fun RenderExtractEvent.ring(x: Double, y: Double, z: Double) {
        var ring: Ring? = null
        for (i in rings.indices) {
            val r = rings[i]
            if (r.x == x && r.y == y && r.z == z) { ring = r; break }
        }
        if (ring == null) {
            // A moving stand would add a ring per spot it passes; capped so that can't grow without end.
            if (rings.size >= 64) rings.clear()
            ring = Ring(x, y, z)
            rings.add(ring)
        }
        drawSegments(ring.coords, ring.coords.size, Colors.MINECRAFT_GREEN.rgba, true)
    }

    private fun RenderExtractEvent.waypoints() {
        if (bearSpot && (!bearSpotMage || isClass(DungeonClass.MAGE))) {
            val box = bearBox
            val color = if (!spawning() && !spawned()) Colors.MINECRAFT_BLUE else {
                val distance = lookDistance(box)
                when {
                    distance < 0 || distance > 100 -> Colors.MINECRAFT_RED
                    distance <= 3 -> Colors.MINECRAFT_GOLD
                    else -> Colors.MINECRAFT_GREEN
                }
            }
            drawStyledBox(box, color, waypointStyle, true)
        }

        if (bowSpot && (!bowSpotTank || isClass(DungeonClass.TANK))) {
            for (i in bowNames.indices) {
                val stand = bowNames[i]
                ring(stand.x - 0.5, ceil(stand.y), stand.z - 0.5)
            }
            val next = nextBow
            if (next != null) ring(next.x, next.y, next.z)
        }

        if (leaf) {
            if (isClass(DungeonClass.HEALER)) {
                // One at a time: the next leaf shows once you reach the one before.
                if (leafStep < LEAVES.size) drawStyledBox(LEAF_BOXES[leafStep], Colors.MINECRAFT_LIGHT_PURPLE, waypointStyle, false)
            } else drawStyledBox(LEAF_BOXES[1], Colors.MINECRAFT_GREEN, waypointStyle, false)
        }

        val decoy = decoyBox ?: return
        if (decoySpot && spawns == 0) drawStyledBox(decoy, Colors.MINECRAFT_RED, waypointStyle, true)
        val cave = CAVE_BOXES.getOrNull(decoyIndex)
        if (caveSpot && cave != null && starts in 4..5) drawStyledBox(cave, Colors.MINECRAFT_RED, waypointStyle, true)
    }

    // Same as BirdAddon: kills (lit) are counted from death packets, which can be missed, so each lamp lighting
    // raises them to its number. The last kill or the last lamp starts the spawn, whichever comes first.
    // The bear spawning and dying come from chat, which is never missed.
    private fun startSpawn() {
        if (spawning()) return
        spawnStartTick = trailTick
        spawnEnd = -1
        hasSpawnPrediction = false
        spawnTicks = SPAWN_TICKS
        starts++
        title(stopTitle)
    }

    private fun lampCount() = if (DungeonUtils.floor?.isMM == true) masterLamps.size else normalLamps.size

    // ---- Bear particle trail ----
    // While the bear spawns, dark dust particles leave Thorn (P0, 1.72 above him), arc for 19 steps, then run straight
    // at exactly 0.5/step toward (5.5, 69, 5.5) until the next step would be under 0.92 from it. One particle per tick;
    // the bear appears on the last one (on a 1/32 grid), a tick before it. Any one point known to be on the straight
    // part, with its tick, gives the rest: the steps left, the last particle and the spawn tick. Two ways to find one:
    //  - the arc: P0, or any two consecutive arc particles, give the arc's end (P19), from about tick 2;
    //  - the straight part itself: two particles a whole number of 0.5 steps apart on the line to the target.
    private class TrailParticle(val x: Double, val y: Double, val z: Double, val tick: Int)

    // Measured over 45 F4 bears: the closest last particle sent was 0.929 from the target, the farthest next step
    // never sent was 0.909, so the cutoff is between them.
    private const val TRAIL_END_DIST = 0.92
    private const val BEAR_DUST = 0.09803922f

    // The last 8 ticks of bear dust; network thread only (particle packets and server ticks both arrive there).
    private val trail = ArrayList<TrailParticle>()
    // trailTick the bear spawns on (timer 0); -1 until a point on the trail is found. Counting server ticks from there
    // beats re-syncing on later particles, which arrive late or bunched.
    @Volatile private var spawnEnd = -1
    private var spawnPredX = 0.0
    private var spawnPredZ = 0.0
    @Volatile private var hasSpawnPrediction = false
    // Server ticks in the boss, and the one the current spawn started on (P0 comes within a few ticks of it).
    private var trailTick = 0
    private var spawnStartTick = -1

    // A reset from the client thread is only flagged, and done on the network thread.
    @Volatile private var trailResetPending = false

    // (x, y, z) on the straight part at this tick: lock the bear spot and spawn tick. False if it's already past the end.
    private fun lockStraight(x: Double, y: Double, z: Double, tick: Int): Boolean {
        val tx = 5.5 - x; val ty = 69.0 - y; val tz = 5.5 - z
        val d = Math.sqrt(tx * tx + ty * ty + tz * tz)
        val steps = floor((d - TRAIL_END_DIST) / 0.5).toInt()
        if (steps < 0) return false
        val f = 0.5 * steps / d
        spawnPredX = floor((x + tx * f) * 32) / 32
        spawnPredZ = floor((z + tz * f) * 32) / 32
        hasSpawnPrediction = true
        spawnEnd = tick + steps - 1
        return true
    }

    // b a whole number of 0.5 steps after a, on the line from a to the target? Arc steps never point at the target.
    private fun straightStep(a: TrailParticle, b: TrailParticle): Boolean {
        val lx = b.x - a.x; val ly = b.y - a.y; val lz = b.z - a.z
        val lengthSq = lx * lx + ly * ly + lz * lz
        val length = Math.sqrt(lengthSq)
        val k = Math.round(length / 0.5)
        if (k < 1 || abs(length - 0.5 * k) > 0.005) return false
        val tx = 5.5 - a.x; val ty = 69.0 - a.y; val tz = 5.5 - a.z
        if (lx * tx + ly * ty + lz * tz <= 0) return false
        val cx = ly * tz - lz * ty
        val cy = lz * tx - lx * tz
        val cz = lx * ty - ly * tx
        return cx * cx + cy * cy + cz * cz <= 1e-8 * lengthSq
    }

    private fun onBearParticle(x: Double, y: Double, z: Double) {
        if (trailResetPending) doResetTrail()
        if (!spawning() || spawnEnd >= 0) return
        val q = TrailParticle(x, y, z, trailTick)
        if (!findArc(q)) {
            for (i in trail.indices) {
                if (straightStep(trail[i], q) && lockStraight(x, y, z, q.tick)) break
            }
        }
        trail.add(q)
    }

    private fun resetTrail() {
        trailResetPending = true
    }

    private fun doResetTrail() {
        trailResetPending = false
        trail.clear()
        spawnEnd = -1
        hasSpawnPrediction = false
        trailTick = 0
        spawnStartTick = -1
    }

    private fun trailServerTick() {
        if (trailResetPending) doResetTrail()
        val cutoff = trailTick - 8
        trail.removeIf { it.tick < cutoff }
    }

    // ---- Arc ----
    // The arc only depends on how far P0 is from the middle (L0). Fitted on 13 F4 trails (L0 22.3..25.1), particle n of
    // the arc sits ds = A+B*L0 toward the middle and dy = A+B*L0 above P0, within 0.006; each step's vertical speed
    // falls in its own band, so two consecutive arc particles say which step they are. P0 is often never received.
    private val ARC_DS_A = doubleArrayOf(0.000000, 0.273757, 0.532014, 0.775854, 1.006357, 1.224582, 1.431535, 1.628205, 1.815527, 1.994380, 2.165602, 2.329986, 2.488300, 2.641263, 2.789569, 2.933889, 3.074882, 3.213204, 3.349491, 3.484407)
    private val ARC_DS_B = doubleArrayOf(0.000000, 0.005678, 0.011679, 0.017971, 0.024522, 0.031303, 0.038289, 0.045454, 0.052776, 0.060236, 0.067815, 0.075499, 0.083272, 0.091122, 0.099036, 0.107006, 0.115020, 0.123070, 0.131148, 0.139243)
    private val ARC_DY_A = doubleArrayOf(0.000000, 0.471248, 0.881809, 1.233368, 1.527150, 1.764462, 1.946234, 2.073367, 2.146525, 2.166353, 2.133416, 2.048086, 1.910774, 1.721838, 1.481526, 1.190103, 0.847764, 0.454733, 0.011122, -0.482792)
    private val ARC_DY_B = doubleArrayOf(0.000000, 0.008031, 0.016057, 0.024049, 0.031992, 0.039867, 0.047666, 0.055382, 0.063015, 0.070562, 0.078024, 0.085407, 0.092715, 0.099953, 0.107128, 0.114248, 0.121323, 0.128358, 0.135367, 0.142355)
    private val ARC_VY_LO = doubleArrayOf(0.638284, 0.577508, 0.517739, 0.458901, 0.400910, 0.343705, 0.287210, 0.231385, 0.176156, 0.121499, 0.067353, 0.013711, -0.039481, -0.092238, -0.144576, -0.196525, -0.248069, -0.299247, -0.350028)
    private val ARC_VY_HI = doubleArrayOf(0.685012, 0.624221, 0.564361, 0.505385, 0.447204, 0.389785, 0.333060, 0.276992, 0.221526, 0.166625, 0.112266, 0.058402, 0.005019, -0.047921, -0.100411, -0.152482, -0.204148, -0.255395, -0.306230)
    private const val ARC_LAST = 19

    // Is b one step after a, toward the middle, with this horizontal/vertical step?
    private fun arcStep(a: TrailParticle, b: TrailParticle, hMin: Double, hMax: Double, dyMin: Double, dyMax: Double, cos: Double): Boolean {
        val dy = b.y - a.y
        if (dy < dyMin || dy > dyMax) return false
        val hx = b.x - a.x; val hz = b.z - a.z
        val h = Math.hypot(hx, hz)
        if (h < hMin || h > hMax) return false
        val mx = 5.5 - a.x; val mz = 5.5 - a.z
        return (hx * mx + hz * mz) / (h * Math.hypot(mx, mz)) > cos
    }

    // P0 (y 85.72) followed by P1, or any two consecutive arc particles: lock from the arc's end.
    private fun findArc(q: TrailParticle): Boolean {
        for (i in trail.indices) {
            val p = trail[i]
            val dt = q.tick - p.tick
            if (p.y > 85.69 && p.y < 85.76 && dt in 1..3 && arcStep(p, q, 0.38, 0.44, 0.62, 0.70, 0.999)) {
                if (arcLock(p, 0)) return true
            }
            if (dt != 1 || p.y < 85.6 || p.y > 90.5) continue
            if (!arcStep(p, q, 0.30, 0.43, -0.40, 0.69, 0.9995)) continue
            val vy = q.y - p.y
            for (n in 0 until ARC_LAST) {
                if (vy >= ARC_VY_LO[n] && vy <= ARC_VY_HI[n]) {
                    if (arcLock(p, n)) return true
                    break
                }
            }
        }
        return false
    }

    // p is arc particle n: move it to the arc's end, the first point of the straight part.
    private fun arcLock(p: TrailParticle, n: Int): Boolean {
        val t0 = p.tick - n
        // Only a trail that started with this spawn; arcs of other dust are rejected here.
        if (spawnStartTick < 0 || t0 < spawnStartTick - 2 || t0 > spawnStartTick + 4) return false
        val ln = Math.hypot(5.5 - p.x, 5.5 - p.z)
        val l0 = (ln + ARC_DS_A[n]) / (1 - ARC_DS_B[n])
        val ds = ARC_DS_A[ARC_LAST] - ARC_DS_A[n] + (ARC_DS_B[ARC_LAST] - ARC_DS_B[n]) * l0
        val dy = ARC_DY_A[ARC_LAST] - ARC_DY_A[n] + (ARC_DY_B[ARC_LAST] - ARC_DY_B[n]) * l0
        return lockStraight(p.x + (5.5 - p.x) / ln * ds, p.y + dy, p.z + (5.5 - p.z) / ln * ds, t0 + ARC_LAST)
    }

    // Every boss listener lives here, subscribed only while M4 is on and you're in the F4/M4 boss: nothing runs anywhere else.
    private object BossEvents {
        init {
            on<EntityEvent.Add> { track(entity) }
            on<EntityEvent.Remove> { untrack(entity) }
            // Health hitting 0 and bats turning invisible both come as data.
            on<EntityEvent.SetData> { syncAnimal(entity) }

            // 3 = death; animals that die while the bear spawns or lives are overkill
            on<EntityEvent.Event> {
                if (id.toInt() != 3) return@on
                untrack(entity)
                val type = animalType(entity)
                if (type < 0) return@on
                if (!spawning() && !spawned()) {
                    lit++
                    if (lit >= lampCount()) startSpawn()
                    return@on
                }
                overkill[type]++
                overkillHash = EngineerHudCache.mix(overkillHash, type + 1)
            }

            on<BlockUpdateEvent> {
                if (pos.y != LAMP_Y) return@on
                val floor = DungeonUtils.floor ?: return@on
                val key = pos.asLong()
                val lamps = if (floor.isMM) masterLamps else normalLamps
                val number = lamps.get(key)
                if (number == 0) return@on
                val now = updated.block
                val before = old.block
                if (now === Blocks.SEA_LANTERN && before === Blocks.COAL_BLOCK) {
                    if (lit < lamps.size && number > lit) lit = number
                    if (key == BEAR_LAMP) startSpawn()
                }
            }

            on<MessageEvent.Chat> {
                when {
                    message == THORN_START -> bossStarted = true
                    message == BEAR_SPAWNED -> {
                        spawns++
                    }
                    message == BOW_DROPPED -> if (spawned()) {
                        kills++
                        spawnTicks = -1
                        lit = 0
                        title(killTitle)
                    }
                    bowMissed.matches(message) -> title(missTitle)
                }
            }

            on<TickEvent.Server> {
                trailServerTick()
                if (spawning()) {
                    if (spawnEnd >= 0) spawnTicks = (spawnEnd - trailTick).coerceAtLeast(0)
                    else if (spawnTicks > 0) spawnTicks--
                }
                trailTick++
                if (bossStarted) bossTicks++
                if (stunTicks >= 0) stunTicks--
                if (firstStun >= 0) firstStun--
                if (secondStun >= 0) secondStun--
            }

            on<TickEvent.End> {
                tick()
                if (leaf && isClass(DungeonClass.HEALER)) checkLeaves()
            }

            // Network thread, same as the server tick that ages the trail out.
            onReceive<ClientboundLevelParticlesPacket> {
                val dust = particle as? DustParticleOptions ?: return@onReceive
                val c = dust.color
                if (c.x() != BEAR_DUST || c.y() != BEAR_DUST || c.z() != BEAR_DUST) return@onReceive
                onBearParticle(x, y, z)
            }

            onReceive<ClientboundHurtAnimationPacket> {
                if (id == thornId) stunTicks = STUN_TICKS
            }

            onReceive<ClientboundSetTitleTextPacket> { if (hideTitles) it.cancel() }
            onReceive<ClientboundSetSubtitleTextPacket> { if (hideTitles) it.cancel() }
            onReceive<ClientboundSetTitlesAnimationPacket> { if (hideTitles) it.cancel() }

            on<RenderExtractEvent> {
                if (thorn) box(thornEntity, thornColor)
                if (bear) box(bearEntity, bearColor)
                if (animals) for (i in animalList.indices) box(animalList[i], ANIMAL_COLORS[animalTypes.getInt(i)])

                waypoints()

                if (hutches) for (i in HUTCHES.indices) {
                    val text = hutchText[i] ?: continue
                    val count = hutchShown[i]
                    when {
                        count < 5 -> drawText(text, HUTCHES[i], 2f, true)
                        count < 10 -> drawText(text, HUTCHES[i], 3f, true)
                        else -> drawText(text, HUTCH_HIGH[i], 5f, true)
                    }
                }

                if (stunHelper && (!stunHealer || isClass(DungeonClass.HEALER))) {
                    val first = firstStun
                    val second = secondStun
                    if (first >= 0) drawText(firstStunText.get(first), FIRST_STUN, 2f, false)
                    if (second >= 0) drawText(secondStunText.get(second), SECOND_STUN, 2f, false)
                }
            }
        }
    }

    init {
        // The only thing M4 subscribes: nothing of it runs outside the F4/M4 boss.
        // On -> state reset for a new run and entities seeded; off -> entities cleared (re-seeded on the way back in).
        SubscribeWhile.add(BossEvents, ::enterBoss, ::clearEntities) { enabled && inBoss() }
    }
}
