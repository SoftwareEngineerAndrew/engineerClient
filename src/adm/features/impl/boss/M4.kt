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
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.Colors
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.drawLine
import com.adm.utils.render.drawStyledBox
import com.adm.utils.render.drawText
import com.adm.utils.render.textDim
import com.adm.utils.renderBoundingBox
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.dungeon.showTitle
import com.engineerclient.hud.EngineerHudCache
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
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
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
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
    }.withStateHash { if (!inBoss()) 0L else EngineerHudCache.mix(EngineerHudCache.mix(1L, spawnTicks), lit) }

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
    private val bow by BooleanSetting("Highlight Spirit Bow", false, desc = "Draws a box around the Spirit Bow.").withDependency { highlightDropDown }
    private val bowColor by ColorSetting("Spirit Bow Color", Colors.MINECRAFT_AQUA, true, desc = "Color of the Spirit Bow's box.").withDependency { highlightDropDown && bow }
    private val animals by BooleanSetting("Highlight Animals", false, desc = "Draws a box around every animal, one color per kind.").withDependency { highlightDropDown }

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

    private fun inBoss() = DungeonUtils.floor?.floorNumber == 4 && DungeonUtils.inBoss
    private fun inF4() = DungeonUtils.inDungeons && DungeonUtils.floor?.floorNumber == 4
    private fun isClass(clazz: DungeonClass) = DungeonUtils.currentDungeonPlayer.clazz == clazz
    private fun seconds(ticks: Int) = "${ticks / 20}.${((ticks % 20) * 5).toString().padStart(2, '0')}s"

    private fun stunShown() = inBoss() && (!stunHealer || isClass(DungeonClass.HEALER))
    private fun airMobs() = counts[CHICKEN] + counts[BAT]
    private fun rabbitsCounting() = inBoss() && DungeonUtils.floor?.isMM == true && starts > 0 && bossTicks < RABBIT_TICKS

    private const val LAMP_Y = 77
    private const val SPAWN_TICKS = 68
    private const val RABBIT_TICKS = 630
    private const val STUN_TICKS = 82
    private const val FIRST_STUN_TICKS = 230
    private const val SECOND_STUN_TICKS = 33
    private val BEAR_LAMP = BlockPos.asLong(7, LAMP_Y, 34)

    // One lamp lights per kill; last lit -> bear spawn timer starts.
    private val normalLamps = lamps(
        -3, 33, -9, 31, -16, 26, -20, 20, -23, 13, -24, 6, -24, 0, -22, -7, -18, -13, -12, -19, -5, -22, 1, -24, 8, -24,
        14, -23, 21, -19, 27, -14, 31, -8, 33, -1, 34, 5, 33, 12, 31, 19, 27, 25, 20, 30, 14, 33, 7, 34
    )
    private val masterLamps = lamps(
        -2, 33, -7, 32, -13, 28, -17, 24, -21, 18, -23, 13, -24, 7, -24, 2, -23, -4, -21, -9, -17, -14, -12, -19, -6, -22,
        -1, -23, 5, -24, 10, -24, 16, -22, 21, -19, 27, -15, 30, -10, 32, -5, 34, 1, 34, 7, 33, 12, 31, 18, 28, 23, 23, 28,
        18, 31, 12, 33, 7, 34
    )

    private fun lamps(vararg xz: Int) = LongOpenHashSet(xz.size / 2).apply {
        for (i in xz.indices step 2) add(BlockPos.asLong(xz[i], LAMP_Y, xz[i + 1]))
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

    private var stunTicks = FIRST_STUN_TICKS
    private var firstStun = FIRST_STUN_TICKS
    private var secondStun = -1
    private var secondStunStarted = false
    @Volatile private var thornId = Int.MIN_VALUE

    // Entities, rescanned every client tick in the boss
    private var thornEntity: Ghast? = null
    private var bearEntity: Player? = null
    private val bowHolders = ArrayList<ArmorStand>()
    private val bowNames = ArrayList<ArmorStand>()
    private val animalList = ArrayList<Entity>()
    private val animalTypes = IntArrayList()
    private val counts = IntArray(ANIMALS.size)
    private val hutchCounts = IntArray(HUTCHES.size)
    private var total = 0
    private var underThorn = 0
    private var rabbitsMid = 0
    private var mobHash = 0L

    private val overkill = IntArray(ANIMALS.size)
    private var overkillHash = 1L

    private var bearSpawnX = 5.5
    private var bearSpawnZ = 5.5
    private var decoyIndex = Int.MAX_VALUE
    private var decoyPos: Vec3? = null
    // Healer: index of the leaf to show next; LEAVES.size = all reached.
    private var leafStep = 0

    private var labelKey = Long.MIN_VALUE
    private var labelText = ""

    private fun label(master: Boolean): String {
        val key = (spawnTicks.toLong() shl 32) or (lit.toLong() shl 1) or (if (master) 1L else 0L)
        if (key != labelKey) {
            labelKey = key
            labelText = "§6Bear ${kills + 1}: " + when {
                spawnTicks < 0 -> "§d$lit/${if (master) masterLamps.size else normalLamps.size}"
                spawnTicks > 0 -> "§e${seconds(spawnTicks)}"
                else -> "§aAlive!"
            }
        }
        return labelText
    }

    private fun title(text: String) {
        if (text.isNotBlank()) mc.execute { showTitle(text, titleTime) }
    }

    private fun underThorn(e: Entity) = e.y < 75 && (e.x > 21 && e.z > 21 || e.x > 26 && e.z > 16 || e.x > 16 && e.z > 26)

    private fun scan(level: ClientLevel) {
        thornEntity = null
        bearEntity = null
        bowHolders.clear()
        bowNames.clear()
        animalList.clear()
        animalTypes.clear()
        counts.fill(0)
        hutchCounts.fill(0)
        underThorn = 0
        rabbitsMid = 0

        for (entity in level.getEntities(null as Entity?, ARENA)) {
            if (!entity.isAlive) continue
            when (entity) {
                is Ghast -> { thornEntity = entity; continue }
                is Player -> {
                    val name = entity.plainTextName
                    if (name.startsWith("Spirit Bear")) bearEntity = entity
                    else if (name in DECOY_NAMES) decoy(entity)
                    continue
                }
                is ArmorStand -> {
                    if (entity.getItemBySlot(EquipmentSlot.MAINHAND).hoverName.string == "Bow") bowHolders.add(entity)
                    if (entity.name.string == "Spirit Bow") bowNames.add(entity)
                    continue
                }
                is Zombie, is Skeleton, is WitherSkeleton -> { decoy(entity); continue }
            }
            val type = animalType(entity)
            if (type < 0 || entity is Bat && entity.isInvisible) continue
            animalList.add(entity)
            animalTypes.add(type)
            counts[type]++
            if (underThorn(entity)) underThorn++
            else if (type == RABBIT) rabbitsMid++
            if (type == RABBIT) for (h in HUTCHES.indices) {
                val hutch = HUTCHES[h]
                if (entity.x > hutch.x - 0.5 && entity.x < hutch.x + 0.5 && entity.z > hutch.z - 0.5 && entity.z < hutch.z + 0.5) hutchCounts[h]++
            }
        }
        total = animalList.size

        var h = EngineerHudCache.mix(1L, total)
        for (c in counts) h = EngineerHudCache.mix(h, c)
        h = EngineerHudCache.mix(EngineerHudCache.mix(h, underThorn), rabbitsMid)
        mobHash = EngineerHudCache.mix(h, thornColor.rgba)

        val thorn = thornEntity
        thornId = thorn?.id ?: Int.MIN_VALUE
        if (thorn != null) {
            // Bear spawns on a 0.7 circle around the middle, nearest where Thorn was as it started.
            if (!spawning()) {
                val angle = atan2(thorn.z - 5.5, thorn.x - 5.5)
                bearSpawnX = 5.5 + 0.7 * cos(angle)
                bearSpawnZ = 5.5 + 0.7 * sin(angle)
            }
            // Thorn starts at angle 0 and swings negative before the first stun; the second is timed off him passing 0.
            if (!secondStunStarted && atan2(thorn.x - 5.5, thorn.z - 5.5) > 0) {
                secondStun = SECOND_STUN_TICKS
                secondStunStarted = true
            }
        }
    }

    // Etherwarp puts you on top of the block: standing on a leaf marks it, and any before it, reached.
    private fun checkLeaves() {
        val player = mc.player ?: return
        if (!player.onGround()) return
        val below = player.blockPosition().below()
        for (i in leafStep until LEAVES.size) if (below == LEAVES[i]) leafStep = i + 1
    }

    private fun decoy(entity: Entity) {
        for (i in 0 until minOf(decoyIndex, DECOYS.size / 2)) {
            if (DECOYS[i * 2] + 0.5 == entity.x && DECOYS[i * 2 + 1] + 0.5 == entity.z) {
                decoyIndex = i
                decoyPos = entity.position()
                return
            }
        }
    }

    private fun RenderExtractEvent.box(entity: Entity?, color: Color) {
        if (entity == null || entity.isRemoved) return
        drawStyledBox(entity.renderBoundingBox, color, highlightStyle, true)
    }

    private fun lookingAt(box: AABB, range: Double): Boolean {
        val player = mc.player ?: return false
        val eye = player.eyePosition
        return box.clip(eye, eye.add(player.getViewVector(1f).scale(range))).isPresent
    }

    private fun RenderExtractEvent.ring(x: Double, y: Double, z: Double) {
        val points = ArrayList<Vec3>(65)
        for (i in 0..64) {
            val angle = Math.PI * i / 32
            points.add(Vec3(x + 1.5 * cos(angle), y, z + 1.5 * sin(angle)))
        }
        drawLine(points, Colors.MINECRAFT_GREEN, true)
    }

    private fun RenderExtractEvent.waypoints() {
        if (bearSpot && (!bearSpotMage || isClass(DungeonClass.MAGE))) {
            val box = AABB(bearSpawnX - 0.3, 69.85, bearSpawnZ - 0.3, bearSpawnX + 0.3, 71.65, bearSpawnZ + 0.3)
            val color = when {
                !spawning() && !spawned() -> Colors.MINECRAFT_BLUE
                lookingAt(box, 3.0) -> Colors.MINECRAFT_GOLD
                lookingAt(box, 100.0) -> Colors.MINECRAFT_GREEN
                else -> Colors.MINECRAFT_RED
            }
            drawStyledBox(box, color, waypointStyle, true)
        }

        if (bowSpot && (!bowSpotTank || isClass(DungeonClass.TANK))) {
            for (stand in bowNames) ring(stand.x - 0.5, ceil(stand.y), stand.z - 0.5)
            // The next bow drops at the spot nearest the bear.
            if (bowNames.isEmpty() || spawning() || spawned()) {
                val bear = bearEntity
                var next = BOW_DROPS[0]
                if (bear != null && spawned()) next = BOW_DROPS.minBy { (it.x - bear.x) * (it.x - bear.x) + (it.z - bear.z) * (it.z - bear.z) }
                ring(next.x, next.y, next.z)
            }
        }

        if (leaf) {
            if (isClass(DungeonClass.HEALER)) {
                // One at a time: the next leaf shows once you reach the one before.
                if (leafStep < LEAVES.size) drawStyledBox(AABB(LEAVES[leafStep]), Colors.MINECRAFT_LIGHT_PURPLE, waypointStyle, false)
            } else drawStyledBox(AABB(LEAVES[1]), Colors.MINECRAFT_GREEN, waypointStyle, false)
        }

        val decoy = decoyPos ?: return
        if (decoySpot && spawns == 0)
            drawStyledBox(AABB(decoy.x - 0.5, decoy.y, decoy.z - 0.5, decoy.x + 0.5, decoy.y, decoy.z + 0.5), Colors.MINECRAFT_RED, waypointStyle, true)
        val cave = CAVES.getOrNull(decoyIndex)
        if (caveSpot && cave != null && starts in 4..5)
            drawStyledBox(AABB(cave.x, cave.y, cave.z, cave.x + 1, cave.y, cave.z + 1), Colors.MINECRAFT_RED, waypointStyle, true)
    }

    init {
        on<BlockUpdateEvent> {
            if (pos.y != LAMP_Y) return@on
            val floor = DungeonUtils.floor
            if (floor?.floorNumber != 4 || !DungeonUtils.inBoss) return@on
            val key = pos.asLong()
            val lamps = if (floor.isMM) masterLamps else normalLamps
            if (key !in lamps) return@on
            val now = updated.block
            val before = old.block
            if (now === Blocks.SEA_LANTERN && before === Blocks.COAL_BLOCK) {
                if (lit < lamps.size) lit++
                if (key == BEAR_LAMP) {
                    spawnTicks = SPAWN_TICKS
                    if (!spawning()) {
                        starts++
                        title(stopTitle)
                    }
                }
            } else if (now === Blocks.COAL_BLOCK && before === Blocks.SEA_LANTERN) {
                if (lit > 0) lit--
                if (key == BEAR_LAMP) spawnTicks = -1
            }
        }

        on<MessageEvent.Chat> {
            if (!inBoss()) return@on
            when {
                message == THORN_START -> bossStarted = true
                message == BEAR_SPAWNED -> if (spawning()) spawns++
                message == BOW_DROPPED -> if (spawned()) {
                    kills++
                    title(killTitle)
                }
                bowMissed.matches(message) -> title(missTitle)
            }
        }

        on<TickEvent.Server> {
            if (spawnTicks > 0) spawnTicks--
            if (!inBoss()) return@on
            if (bossStarted) bossTicks++
            if (stunTicks >= 0) stunTicks--
            if (firstStun >= 0) firstStun--
            if (secondStun >= 0) secondStun--
        }

        on<TickEvent.End> {
            if (!inBoss()) return@on
            scan(level)
            if (leaf && isClass(DungeonClass.HEALER)) checkLeaves()
        }

        onReceive<ClientboundHurtAnimationPacket> {
            if (id == thornId && inBoss()) stunTicks = STUN_TICKS
        }

        onReceive<ClientboundSetTitleTextPacket> { if (hideTitles && inBoss()) it.cancel() }
        onReceive<ClientboundSetSubtitleTextPacket> { if (hideTitles && inBoss()) it.cancel() }
        onReceive<ClientboundSetTitlesAnimationPacket> { if (hideTitles && inBoss()) it.cancel() }

        // 3 = death; animals that die while the bear spawns or lives are overkill
        on<EntityEvent.Event> {
            if (id.toInt() != 3 || !inBoss() || !spawning() && !spawned()) return@on
            val type = animalType(entity)
            if (type < 0) return@on
            overkill[type]++
            overkillHash = EngineerHudCache.mix(overkillHash, type + 1)
        }

        on<RenderExtractEvent> {
            if (!inF4() || !DungeonUtils.inBoss) return@on

            if (thorn) box(thornEntity, thornColor)
            if (bear) bearEntity?.let { if (!it.isRemoved) box(bearEntity, bearColor) }
            if (bow) for (stand in bowHolders) box(stand, bowColor)
            if (animals) for (i in animalList.indices) box(animalList[i], ANIMAL_COLORS[animalTypes.getInt(i)])

            waypoints()

            if (hutches) for (i in HUTCHES.indices) {
                val count = hutchCounts[i]
                when {
                    count == 0 -> {}
                    count < 5 -> drawText("§a$count", HUTCHES[i], 2f, true)
                    count < 10 -> drawText("§e$count", HUTCHES[i], 3f, true)
                    else -> drawText("§4$count", HUTCHES[i].add(0.0, 0.5, 0.0), 5f, true)
                }
            }

            if (stunHelper && (!stunHealer || isClass(DungeonClass.HEALER))) {
                if (firstStun >= 0) drawText("§5${seconds(firstStun)}", FIRST_STUN, 2f, false)
                if (secondStun >= 0) drawText("§5${seconds(secondStun)}", SECOND_STUN, 2f, false)
            }
        }

        on<LevelEvent.Load> {
            thornEntity = null
            bearEntity = null
            thornId = Int.MIN_VALUE
            bowHolders.clear()
            bowNames.clear()
            animalList.clear()
            animalTypes.clear()
            counts.fill(0)
            hutchCounts.fill(0)
            total = 0
            underThorn = 0
            rabbitsMid = 0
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
            decoyIndex = Int.MAX_VALUE
            decoyPos = null
            leafStep = 0
        }
    }
}
