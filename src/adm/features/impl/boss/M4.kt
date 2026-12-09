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
import com.adm.events.core.onSend
import com.adm.utils.itemId
import com.engineerclient.thorn.HitDamage
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.tags.ItemTags
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.Colors
import com.adm.utils.ServerUtils
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.BoxBatch
import com.engineerclient.render.overlay.OverlayDynamic
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.render.drawText
import com.adm.utils.render.textDim
import com.adm.utils.renderBoundingBox
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.dungeon.showTitle
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.thorn.BearTrail
import com.engineerclient.thorn.Thorn
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.DustParticleOptions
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
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object M4 : Module(
    name = "M4",
    description = "Thorn in F4 and M4: bear timer, waypoints, highlights, stun, rabbits, titles and mob counts."
) {
    private val hud by HUD("Bear Timer", "Lamps lit, the bear's spawn and the spirits alive.", false) { example ->
        if (example) return@HUD textDim("§6Bear 1: §d22/30 §7· §b41", 0, 0, Colors.WHITE)
        if (!inBoss()) return@HUD 0 to 0
        textDim(bearLabel(), 0, 0, Colors.WHITE)
    }.withStateHash { if (!inBoss()) 0L else EngineerHudCache.mix(EngineerHudCache.mix(1L, Thorn.version), Thorn.spawnLeft(ServerUtils.serverTicks)) }
    private val showBanked by BooleanSetting("Show Alive", true, desc = "Adds the spirits alive to the bear timer: 30+ when the bear dies starts the next one fast.")

    private val waypointsDropDown by DropdownSetting("Waypoints", desc = "Shows the waypoint settings.", label = "Waypoints")
    private val waypointStyle by SelectorSetting("Waypoint Style", BoxStyle.OUTLINE, desc = "Style of the waypoint boxes.").withDependency { waypointsDropDown }
    private val bearSpot by BooleanSetting("Bear Spot", true, desc = "Where the bear spawns: red while it spawns, green when you look at it, gold when close enough to melee.").withDependency { waypointsDropDown }
    private val bearSpotMage by BooleanSetting("Bear Spot Only On Mage", true, desc = "Only shows the bear spot on Mage.").withDependency { waypointsDropDown && bearSpot }
    private val bowSpot by BooleanSetting("Bow Spot", true, desc = "Rings where bows lie and where the next one drops.").withDependency { waypointsDropDown }
    private val bowSpotTank by BooleanSetting("Bow Spot Only On Tank", true, desc = "Only shows the bow spots on Tank.").withDependency { waypointsDropDown && bowSpot }
    private val leaf by BooleanSetting("Leaf", true, desc = "Leaf spots. Other classes: the second leaf all boss. Healer: the first, then the second once you etherwarp onto the first.").withDependency { waypointsDropDown }
    private val decoySpot by BooleanSetting("Decoy Spot", true, desc = "The best decoy spot left, until the first bear spawns.").withDependency { waypointsDropDown }
    private val caveSpot by BooleanSetting("Cave Spot", true, desc = "Where to right click for cave, for bears 4 and 5.").withDependency { waypointsDropDown }
    private val spawnSpots by BooleanSetting("Spawn Spots", false, desc = "Marks where cows, sheep and wolves spawn.").withDependency { waypointsDropDown }

    private val highlightDropDown by DropdownSetting("Highlight", desc = "Shows the highlight settings.", label = "Highlight")
    private val highlightStyle by SelectorSetting("Highlight Style", BoxStyle.FILLED_OUTLINE, desc = "Style of the highlight boxes.").withDependency { highlightDropDown }
    private val thorn by BooleanSetting("Highlight Thorn", false, desc = "Draws a box around Thorn.").withDependency { highlightDropDown }
    private val thornColor by ColorSetting("Thorn Color", Colors.MINECRAFT_RED, true, desc = "Color of Thorn's box.").withDependency { highlightDropDown && thorn }
    private val bear by BooleanSetting("Highlight Spirit Bear", false, desc = "Draws a box around the Spirit Bear.").withDependency { highlightDropDown }
    private val bearColor by ColorSetting("Spirit Bear Color", Colors.MINECRAFT_LIGHT_PURPLE, true, desc = "Color of the Spirit Bear's box.").withDependency { highlightDropDown && bear }
    private val animals by BooleanSetting("Highlight Animals", true, desc = "Draws a box around every spirit, one color per kind.").withDependency { highlightDropDown }
    private val holdHighlight by BooleanSetting("Hold Color", true, desc = "Spirits turn one color while a bear spawns or lives: kills then count for nothing.").withDependency { highlightDropDown && animals }
    private val holdColor by ColorSetting("Hold Color Value", Color(0x80808080.toInt()), true, desc = "Color of spirits while holding.").withDependency { highlightDropDown && animals && holdHighlight }
    private val oneTap by BooleanSetting("One Tap Color", true, desc = "Spirits your held weapon kills in one hit, from their health tags. Your hit is learned from your own damage numbers; before your first hit it's guessed from the item's stats, which reads low.").withDependency { highlightDropDown && animals }
    private val oneTapColor by ColorSetting("One Tap Color Value", Colors.WHITE, true, desc = "Color of spirits you one tap.").withDependency { highlightDropDown && animals && oneTap }
    private val hideHighlighted by BooleanSetting("Hide Highlighted Mobs", false, desc = "Stops drawing the mobs that have a box: Thorn, the Spirit Bear and the spirits, each only while its highlight is on.").withDependency { highlightDropDown }

    private val stunDropDown by DropdownSetting("Stun", desc = "Shows the stun settings.", label = "Stun")
    private val stunHud by HUD("Stun Timer", "How long Thorn stays stunned.", true, 10, 25) { example ->
        if (example) return@HUD textDim("§5Stunned for 3.45s", 0, 0, Colors.WHITE)
        if (!stunShown()) return@HUD 0 to 0
        val left = Thorn.stunLeft(ServerUtils.serverTicks)
        textDim(if (left >= 0) "§5Stunned for ${seconds(left)}" else "§5Stunned for §cN/A", 0, 0, Colors.WHITE)
    }.withStateHash { if (!stunShown()) 0L else if (Thorn.stunLeft(ServerUtils.serverTicks) >= 0) EngineerHudCache.tickToken() else 1L }.withDependency { stunDropDown }
    private val stunHelper by BooleanSetting("Stun Helper", true, desc = "Counts down to each stun at its spot.").withDependency { stunDropDown }
    private val stunHealer by BooleanSetting("Only On Healer", true, desc = "Only shows the stun timer and helper on Healer.").withDependency { stunDropDown }

    private val rabbitsDropDown by DropdownSetting("Rabbits", desc = "Shows the rabbit settings.", label = "Rabbits")
    private val rabbitHud by HUD("Rabbit Countdown", "M4: time until rabbits spawn, once the first bear starts spawning, with the air and ground spirits alive.", true, 10, 40) { example ->
        if (!example && !rabbitsCounting()) return@HUD 0 to 0
        var width = textDim(if (example) "§bRabbits in 31.50s" else "§bRabbits in ${seconds(Thorn.rabbitsLeft(ServerUtils.serverTicks))}", 0, 0, Colors.WHITE).first
        var y = 9
        val air = if (example) 3 else Thorn.counts[Thorn.CHICKEN] + Thorn.counts[Thorn.BAT]
        val ground = if (example) 7 else Thorn.banked - air
        if (air > 0) { width = max(width, textDim("§fAir: §e$air", 0, y, Colors.WHITE).first); y += 9 }
        if (ground > 0) { width = max(width, textDim("§fGround: §e$ground", 0, y, Colors.WHITE).first); y += 9 }
        width to y - 1
    }.withStateHash { EngineerHudCache.tickWhile(rabbitsCounting()) }.withDependency { rabbitsDropDown }
    private val hutches by BooleanSetting("Hutches", true, desc = "How many rabbits sit in each hutch.").withDependency { rabbitsDropDown }

    private val titlesDropDown by DropdownSetting("Titles", desc = "Shows the title settings. Leave a title blank to turn it off.", label = "Titles")
    private val hideTitles by BooleanSetting("Hide Default Titles", true, desc = "Hides Hypixel's titles in the boss, such as bow pickups and bear deaths.").withDependency { titlesDropDown }
    private val killTitle by StringSetting("Kill Title", "§aResume Killing", 64, desc = "When the bear dies.", placeholder = "").withDependency { titlesDropDown }
    private val lastTitle by StringSetting("Last Kills Title", "§eLast Kills", 64, desc = "When the ring is this many kills from full.", placeholder = "").withDependency { titlesDropDown }
    private val lastAt by NumberSetting("Last Kills At", 3, 1..10, 1, desc = "Kills left when the last kills title shows.").withDependency { titlesDropDown }
    private val stopTitle by StringSetting("Stop Title", "§cSTOP KILLING", 64, desc = "When the last lamp lights and the bear starts spawning.", placeholder = "").withDependency { titlesDropDown }
    private val missTitle by StringSetting("Miss Title", "§cBow Missed", 64, desc = "When the Spirit Bow misses Thorn.", placeholder = "").withDependency { titlesDropDown }
    private val titleTime by NumberSetting("Title Time", 1.0, 0.5..5.0, 0.1, desc = "How long a title stays up.", unit = "s").withDependency { titlesDropDown }

    private val mobDropDown by DropdownSetting("Mob Display", desc = "Shows the mob display settings.", label = "Mob Display")
    private val mobHud by HUD("Mob Counter", "Spirits alive by kind, those under Thorn and rabbits in the middle.", true, 10, 55) { example ->
        if (!example && !inBoss()) return@HUD 0 to 0
        var width = textDim("Mobs: ${if (example) 0 else Thorn.banked}", 0, 0, Colors.WHITE).first
        for (i in 0 until Thorn.KINDS) width = max(width, textDim("${NAMES[i]}: ${if (example) 0 else Thorn.counts[i]}", 0, (i + 1) * 9, COLORS[i]).first)
        width = max(width, textDim("Under Thorn: ${if (example) 0 else underThorn}", 0, 63, thornColor).first)
        width = max(width, textDim("Rabbits in Mid: ${if (example) 0 else rabbitsMid}", 0, 72, COLORS[Thorn.RABBIT]).first)
        width to 80
    }.withStateHash { if (inBoss()) EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(1L, Thorn.version), underThorn), rabbitsMid) else 0L }.withDependency { mobDropDown }
    private val overkillHud by HUD("Overkill Counter", "Spirits killed while the bear spawns or is alive, by kind: kills that count for nothing.", true, 10, 150) { example ->
        if (!example && !inBoss()) return@HUD 0 to 0
        var width = textDim("Overkill: ${if (example) 0 else Thorn.overkillTotal}", 0, 0, Colors.WHITE).first
        for (i in 0 until Thorn.KINDS) width = max(width, textDim("${NAMES[i]}: ${if (example) 0 else Thorn.overkill[i]}", 0, (i + 1) * 9, COLORS[i]).first)
        width to 62
    }.withStateHash { if (inBoss()) EngineerHudCache.mix(1L, Thorn.overkillTotal) else 0L }.withDependency { mobDropDown }

    private val blockDropDown by DropdownSetting("Block Overkill", desc = "Stops your kills while a bear spawns or is alive: they would count for nothing. Off for the last bear: bear 6 on M4, 4 on F4, one later for each miss.", label = "Block Overkill")
    private val blockMelee by BooleanSetting("Block Melee", true, desc = "Cancels your hits on spirits. A mage's left click with a sword still beams, as a click on air.").withDependency { blockDropDown }
    private val blockWither by BooleanSetting("Block Wither Impact", true, desc = "Cancels Hyperion, Astraea, Scylla, Valkyrie and Necron's Blade right clicks.").withDependency { blockDropDown }

    private val miscDropdown by DropdownSetting("Misc", desc = "Shows misc m4 settings", label = "Misc")
    private val hideCrowd by BooleanSetting("Hide Crowd", false, desc = "Stops drawing the crowd mobs you put decoys on, except the one at the best decoy spot.").withDependency { miscDropdown }
    private val hideAnimalTags by BooleanSetting("Hide Animal Name Tags", false, desc = "Hides the health name tags above the spirits.").withDependency { miscDropdown }

    private val NAMES = arrayOf("Cows", "Sheep", "Chickens", "Bats", "Wolves", "Rabbits")
    private val COLORS = arrayOf(Colors.MINECRAFT_AQUA, Colors.MINECRAFT_YELLOW, Colors.MINECRAFT_RED, Colors.MINECRAFT_DARK_BLUE, Colors.MINECRAFT_GOLD, Colors.MINECRAFT_DARK_GREEN)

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

    private val HUTCHES = arrayOf(
        Vec3(16.5, 71.5, -21.5), Vec3(32.5, 71.5, -5.5), Vec3(32.5, 71.5, 16.5), Vec3(16.5, 71.5, 32.5),
        Vec3(-5.5, 71.5, 32.5), Vec3(-21.5, 71.5, 16.5), Vec3(-21.5, 71.5, -5.5), Vec3(-5.5, 71.5, -21.5)
    )
    private val HUTCH_HIGH = Array(HUTCHES.size) { HUTCHES[it].add(0.0, 0.5, 0.0) }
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
    private val CAVE_BOXES = arrayOf(Vec3(28.0, 75.5, 28.0), Vec3(28.0, 75.5, 28.0), Vec3(29.0, 75.5, 29.0), Vec3(29.0, 75.5, 29.0), Vec3(20.0, 76.5, 30.0), Vec3(29.0, 76.5, 22.0))
        .map { AABB(it.x, it.y, it.z, it.x + 1, it.y, it.z + 1) }
    private val LEAVES = arrayOf(BlockPos(-5, 83, 27), BlockPos(27, 81, 18))
    private val LEAF_BOXES = Array(LEAVES.size) { AABB(LEAVES[it]) }
    private const val BLOCK_PRIORITY = 1000
    private val WITHER_BLADES = setOf("HYPERION", "ASTRAEA", "SCYLLA", "VALKYRIE", "NECRON_BLADE")
    private val DECOY_NAMES = setOf("Lost Adventurer", "Crypt Souleater", "Crypt Dreadlord", "Diamond Guy")
    // boss.thorn.spirits: cow/sheep wall spots (y 79) and wolf floor spots (y 69)
    private val SPAWN_BOXES = (listOf(32 to 2, 32 to 8, 2 to 32, 8 to 32, -22 to 2, -22 to 8, 2 to -22, 8 to -22).map { (x, z) -> AABB(x.toDouble(), 79.0, z.toDouble(), x + 1.0, 80.0, z + 1.0) } +
        listOf(28 to 28, 37 to 5, -18 to 28, 28 to -18, -18 to -18, -27 to 5).map { (x, z) -> AABB(x.toDouble(), 69.0, z.toDouble(), x + 1.0, 70.0, z + 1.0) }).toTypedArray()

    private fun inBoss() = DungeonUtils.floor?.floorNumber == 4 && DungeonUtils.inBoss
    private var myClass = DungeonClass.EMPTY
    private fun isClass(c: DungeonClass) = myClass == c
    private fun seconds(ticks: Int) = "${ticks / 20}.${((ticks % 20) * 5).toString().padStart(2, '0')}s"
    private fun stunShown() = inBoss() && (!stunHealer || isClass(DungeonClass.HEALER))
    private fun rabbitsCounting() = inBoss() && Thorn.starts > 0 && Thorn.rabbitsLeft(ServerUtils.serverTicks) > 0

    // ---- what is in the arena: entity events keep it, nothing scans the level after entering ----
    private var thornEntity: Ghast? = null
    @Volatile private var thornId = Int.MIN_VALUE
    private var bearEntity: Player? = null
    private val spirits = ArrayList<Entity>()
    private val kinds = IntArrayList()
    // health from each spirit's tag, NaN until read
    private val hp = DoubleArrayList()
    // tag id -> spirit id
    private val tagSpirit = Int2IntOpenHashMap().apply { defaultReturnValue(-1) }
    private var myHit = Double.NaN
    private var hitId = -1
    private var hitAt = -1000
    private var hitItem = ""
    private var useAt = -1000
    private var useItem = ""
    // id -> index in spirits
    private val index = Int2IntOpenHashMap().apply { defaultReturnValue(-1) }
    // stands without a name yet (name comes in a later packet): looked at each tick until named
    private val unnamed = ArrayList<ArmorStand>()
    private val bows = ArrayList<ArmorStand>()
    private val tagIds = IntOpenHashSet()
    private val crowd = ArrayList<Entity>()
    private val crowdIds = IntOpenHashSet()
    private var decoyId = Int.MIN_VALUE
    private var decoyIndex = Int.MAX_VALUE
    private var decoyBox: AABB? = null
    private var leafStep = 0
    private var secondStun = -1
    private var lastWarned = -1

    private var underThorn = 0
    private var rabbitsMid = 0
    private val hutchCounts = IntArray(HUTCHES.size)
    private val hutchText = arrayOfNulls<String>(HUTCHES.size)

    private var bearX = 5.5
    private var bearZ = 5.5
    private var bearBox = bearBox(5.5, 5.5)
    private fun bearBox(x: Double, z: Double) = AABB(x - 0.3, 69.85, z - 0.3, x + 0.3, 71.65, z + 0.3)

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

    @JvmStatic
    fun hidesMob(entity: Entity): Boolean {
        val id = entity.id
        if (hideCrowd && id != decoyId && id in crowdIds) return true
        if (!hideHighlighted) return false
        return thorn && id == thornId || bear && entity === bearEntity || animals && index.containsKey(id)
    }

    @JvmStatic
    fun hidesTag(entity: ArmorStand): Boolean = hideAnimalTags && entity.id in tagIds

    @JvmStatic
    fun hidesActive(): Boolean = enabled && (hideCrowd || hideAnimalTags || hideHighlighted && (thorn || bear || animals))

    private fun clearEntities() {
        thornEntity = null; thornId = Int.MIN_VALUE; bearEntity = null
        spirits.clear(); kinds.clear(); hp.clear(); index.clear(); unnamed.clear(); bows.clear(); tagIds.clear(); tagSpirit.clear()
        crowd.clear(); crowdIds.clear(); decoyId = Int.MIN_VALUE
        hutchCounts.fill(0); hutchText.fill(null); underThorn = 0; rabbitsMid = 0
        rings.clear()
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
            decoyIndex = Int.MAX_VALUE; decoyBox = null; leafStep = 0; secondStun = -1; lastWarned = -1
            bearX = 5.5; bearZ = 5.5; bearBox = bearBox(5.5, 5.5)
        }
        for (e in level.getEntities(null as Entity?, ARENA)) track(e)
        restoreLamps(level)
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

    private fun title(text: String) { if (text.isNotBlank()) showTitle(text, titleTime) }

    private var labelKey = Long.MIN_VALUE
    private var labelText = ""

    private fun bearLabel(): String {
        val left = Thorn.spawnLeft(ServerUtils.serverTicks)
        val key = EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(1L, Thorn.version), left), if (showBanked) 1 else 0)
        if (key != labelKey) {
            labelKey = key
            val alive = if (!showBanked) "" else " §7· " + (if (Thorn.banked >= Thorn.lamps) "§a" else "§b") + Thorn.banked
            labelText = "§6Bear ${Thorn.kills + 1}: " + when {
                Thorn.spawning -> "§e${seconds(left)}"
                Thorn.alive -> "§aAlive!$alive"
                else -> "§d${Thorn.lit}/${Thorn.lamps}$alive"
            }
        }
        return labelText
    }

    private var ticks = 0

    private fun tick() {
        if (myClass == DungeonClass.EMPTY) myClass = DungeonUtils.currentDungeonPlayer.clazz
        val now = ServerUtils.serverTicks
        Thorn.expire(now)
        myHit = if (oneTap) mc.player?.mainHandItem?.let(HitDamage::of) ?: Double.NaN else Double.NaN
        if (unnamed.isNotEmpty()) {
            val it = unnamed.iterator()
            while (it.hasNext()) { val s = it.next(); if (s.customName != null) { named(s); it.remove() } else if (s.isRemoved) it.remove() }
        }
        if (++ticks % 20 == 0 && !Thorn.holding) mc.level?.let(::restoreLamps)

        // Positions move every tick; only worked out for what shows them.
        if (mobHud.enabled || hutches) {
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

        val th = thornEntity
        if (th != null) {
            if (!Thorn.spawning) {
                // before a spawn: 0.7 from the middle at Thorn's angle (boss.thorn.bear: within 0.3 for 59%)
                val a = atan2(th.z - 5.5, th.x - 5.5)
                setBear(5.5 + 0.7 * cos(a), 5.5 + 0.7 * sin(a))
            } else BearTrail.prediction?.let { setBear(it.x, it.z) }
            // Thorn starts at angle 0 and swings negative before the first stun; the second is timed off him passing 0.
            if (secondStun < 0 && Thorn.firstLine >= 0 && atan2(th.x - 5.5, th.z - 5.5) > 0) secondStun = now + Thorn.SECOND_STUN
        }

        // the decoy spot matters until the cave for bear 5; stops once the best spot is found
        if (Thorn.starts <= 5 && decoyIndex > 0 && ticks % 10 == 0) for (e in crowd) if (e.isAlive) decoy(e)

        if (leaf && isClass(DungeonClass.HEALER)) checkLeaves()
    }

    private fun setBear(x: Double, z: Double) {
        if (x == bearX && z == bearZ) return
        bearX = x; bearZ = z; bearBox = bearBox(x, z)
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

    // Etherwarp puts you on top of the block: standing on a leaf marks it, and any before it, reached.
    private fun checkLeaves() {
        if (leafStep >= LEAVES.size) return
        val p = mc.player ?: return
        if (!p.onGround()) return
        val x = Mth.floor(p.x); val y = Mth.floor(p.y) - 1; val z = Mth.floor(p.z)
        for (i in leafStep until LEAVES.size) if (LEAVES[i].x == x && LEAVES[i].y == y && LEAVES[i].z == z) leafStep = i + 1
    }

    // How far along your look the box is, -1 if you aren't looking at it.
    private fun lookDistance(box: AABB): Double {
        val p = mc.player ?: return -1.0
        val yaw = Math.toRadians(p.yRot.toDouble()); val pitch = Math.toRadians(p.xRot.toDouble())
        val d = doubleArrayOf(-sin(yaw) * cos(pitch), -sin(pitch), cos(yaw) * cos(pitch))
        val o = doubleArrayOf(p.x, p.eyeY, p.z)
        val lo = doubleArrayOf(box.minX, box.minY, box.minZ); val hi = doubleArrayOf(box.maxX, box.maxY, box.maxZ)
        var near = Double.NEGATIVE_INFINITY; var far = Double.POSITIVE_INFINITY
        for (a in 0..2) {
            if (d[a] == 0.0) { if (o[a] < lo[a] || o[a] > hi[a]) return -1.0; continue }
            val t1 = (lo[a] - o[a]) / d[a]; val t2 = (hi[a] - o[a]) / d[a]
            near = max(near, min(t1, t2)); far = min(far, max(t1, t2))
        }
        if (near > far || far < 0) return -1.0
        return max(near, 0.0)
    }

    // Ring segments per spot, built once: spots don't move.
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

    // World Overlays: Thorn/bear/spirit boxes follow their mobs every frame (instanced); spots and bow rings are content-keyed (the set
    // changes with phase/holding/look distance, rarely per frame)
    private val mobBoxes = BoxBatch()
    private val mobs = OverlayDynamic(OverlayOwner.M4, "mobs")
    private val spotLayer = OverlayLayer(OverlayOwner.M4, "spots")

    private fun ring(batch: BoxBatch, x: Double, y: Double, z: Double) {
        var ring: Ring? = null
        for (r in rings) if (r.x == x && r.y == y && r.z == z) { ring = r; break }
        if (ring == null) {
            // a moving stand would add one per spot it passes
            if (rings.size >= 64) rings.clear()
            ring = Ring(x, y, z).also { rings.add(it) }
        }
        val c = ring.coords
        val rgba = Colors.MINECRAFT_GREEN.rgba
        var i = 0
        while (i + 5 < c.size) { batch.segment(c[i], c[i + 1], c[i + 2], c[i + 3], c[i + 4], c[i + 5], rgba, rgba, 3f, true); i += 6 }
    }

    private fun box(e: Entity?, color: Color) {
        if (e == null || e.isRemoved || !e.isAlive) return
        mobBoxes.styled(e.renderBoundingBox, color, highlightStyle, true)
    }

    private fun waypoints(batch: BoxBatch) {
        if (bearSpot && (!bearSpotMage || isClass(DungeonClass.MAGE))) {
            val color = if (!Thorn.holding) Colors.MINECRAFT_BLUE else {
                val d = lookDistance(bearBox)
                when { d < 0 || d > 100 -> Colors.MINECRAFT_RED; d <= 3 -> Colors.MINECRAFT_GOLD; else -> Colors.MINECRAFT_GREEN }
            }
            batch.styled(bearBox, color, waypointStyle, true)
        }
        if (bowSpot && (!bowSpotTank || isClass(DungeonClass.TANK))) {
            for (s in bows) ring(batch, s.x - 0.5, ceil(s.y), s.z - 0.5)
            if (bows.isEmpty() || Thorn.holding) {
                val b = bearEntity
                var next = BOW_DROPS[0]
                // the next bow drops at the spot nearest the bear
                if (b != null && Thorn.alive) {
                    var best = Double.MAX_VALUE
                    for (s in BOW_DROPS) { val d = (s.x - b.x) * (s.x - b.x) + (s.z - b.z) * (s.z - b.z); if (d < best) { best = d; next = s } }
                }
                ring(batch, next.x, next.y, next.z)
            }
        }
        if (leaf) {
            if (isClass(DungeonClass.HEALER)) { if (leafStep < LEAVES.size) batch.styled(LEAF_BOXES[leafStep], Colors.MINECRAFT_LIGHT_PURPLE, waypointStyle, false) }
            else batch.styled(LEAF_BOXES[1], Colors.MINECRAFT_GREEN, waypointStyle, false)
        }
        if (spawnSpots) for (b in SPAWN_BOXES) batch.styled(b, Colors.MINECRAFT_GRAY, BoxStyle.OUTLINE, true)
        val decoy = decoyBox ?: return
        if (decoySpot && Thorn.spawns == 0) batch.styled(decoy, Colors.MINECRAFT_RED, waypointStyle, true)
        val cave = CAVE_BOXES.getOrNull(decoyIndex)
        if (caveSpot && cave != null && Thorn.starts in 4..5) batch.styled(cave, Colors.MINECRAFT_RED, waypointStyle, true)
    }

    private val stunText = arrayOfNulls<String>(2)
    private val stunKey = IntArray(2) { Int.MIN_VALUE }
    private fun stunLabel(i: Int, ticks: Int): String {
        if (stunKey[i] != ticks) { stunKey[i] = ticks; stunText[i] = "§5${seconds(ticks)}" }
        return stunText[i]!!
    }

    // Every boss listener lives here, subscribed only while M4 is on and you're in the F4/M4 boss.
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
                if (!was) afterKill(now)
            }

            on<BlockUpdateEvent> {
                if (pos.y != Thorn.LAMP_Y || updated.block !== Blocks.SEA_LANTERN || old.block !== Blocks.COAL_BLOCK) return@on
                val n = Thorn.lampAt(pos.x, pos.z)
                if (n == 0) return@on
                val now = ServerUtils.serverTicks
                val was = Thorn.holding
                Thorn.lamp(n, now)
                if (!was) afterKill(now)
            }

            on<MessageEvent.Chat> {
                val now = ServerUtils.serverTicks
                when {
                    THORN_START.containsMatchIn(message) -> Thorn.line(now)
                    message == BEAR_SPAWNED -> Thorn.bearAppeared()
                    message == BOW_DROPPED -> if (Thorn.alive) {
                        Thorn.bowDropped()
                        BearTrail.clear()
                        title(killTitle)
                    }
                    bowMissed.matches(message) -> { Thorn.missed(); title(missTitle) }
                }
            }

            on<TickEvent.End> { tick() }

            on<EntityEvent.SetData> { (entity as? ArmorStand)?.let { if (it.customName != null) { unnamed.remove(it); named(it) } } }

            // Ahead of every other send listener: Zpew would jump the camera for a click that never goes out.
            onSend<ServerboundAttackPacket>(priority = BLOCK_PRIORITY) {
                val id = entityId
                if (blockMelee && Thorn.voids && index.containsKey(id)) {
                    it.cancel()
                    val p = mc.player ?: return@onSend
                    if (isClass(DungeonClass.MAGE) && p.mainHandItem.`is`(ItemTags.SWORDS)) mc.connection?.send(ServerboundPunchPacket())
                    return@onSend
                }
                hitId = id; hitAt = ticks; hitItem = mc.player?.mainHandItem?.itemId ?: ""
            }

            onSend<ServerboundUseItemPacket>(priority = BLOCK_PRIORITY) {
                val item = mc.player?.mainHandItem?.itemId ?: return@onSend
                if (item !in WITHER_BLADES) return@onSend
                if (blockWither && Thorn.voids) { it.cancel(); return@onSend }
                useAt = ticks; useItem = item
            }

            onReceive<ClientboundLevelParticlesPacket> {
                val dust = particle as? DustParticleOptions ?: return@onReceive
                val c = dust.color
                if (c.x() != BearTrail.DUST || c.y() != BearTrail.DUST || c.z() != BearTrail.DUST) return@onReceive
                BearTrail.particle(x, y, z, ServerUtils.serverTicks)
            }

            onReceive<ClientboundHurtAnimationPacket> { if (id == thornId) Thorn.hurt = ServerUtils.serverTicks }

            onReceive<ClientboundSetTitleTextPacket> { if (hideTitles) it.cancel() }
            onReceive<ClientboundSetSubtitleTextPacket> { if (hideTitles) it.cancel() }
            onReceive<ClientboundSetTitlesAnimationPacket> { if (hideTitles) it.cancel() }

            on<RenderExtractEvent> {
                mobBoxes.clear()
                if (thorn) box(thornEntity, thornColor)
                if (bear) box(bearEntity, bearColor)
                if (animals) {
                    val hold = holdHighlight && Thorn.voids
                    val hit = myHit
                    for (i in spirits.indices) {
                        val tap = !hit.isNaN() && hp.getDouble(i) <= hit
                        box(spirits[i], if (tap) oneTapColor else if (hold) holdColor else COLORS[kinds.getInt(i)])
                    }
                }
                mobs.draw(this, mobBoxes)
                spotLayer.drawContent(this) { waypoints(it) }
                if (hutches) for (i in HUTCHES.indices) {
                    val text = hutchText[i] ?: continue
                    val n = hutchCounts[i]
                    if (n < 5) drawText(text, HUTCHES[i], 2f, true) else if (n < 10) drawText(text, HUTCHES[i], 3f, true) else drawText(text, HUTCH_HIGH[i], 5f, true)
                }
                if (stunHelper && (!stunHealer || isClass(DungeonClass.HEALER))) {
                    val now = ServerUtils.serverTicks
                    val first = Thorn.firstStunLeft(now)
                    if (first >= 0) drawText(stunLabel(0, first), FIRST_STUN, 2f, false)
                    if (secondStun >= 0 && secondStun - now >= 0) drawText(stunLabel(1, secondStun - now), SECOND_STUN, 2f, false)
                }
            }
        }
    }

    // After a kill that counted: the spawn may have started, or the ring may be nearly full.
    private fun afterKill(now: Int) {
        if (Thorn.holding) {
            BearTrail.start = Thorn.spawnStart
            if (!Thorn.lastHit) title(stopTitle)
            return
        }
        val left = Thorn.lamps - Thorn.lit
        if (left in 1..lastAt && lastWarned != Thorn.kills) { lastWarned = Thorn.kills; title(lastTitle) }
    }

    init {
        // On -> state reset for a new run and entities seeded; off -> entities cleared (seeded again on the way back in).
        SubscribeWhile.add(BossEvents, ::enterBoss, ::clearEntities) { enabled && inBoss() }
    }
}
