package com.engineerclient.misc

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.dungeon.Highlight
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.dungeonpack.pack.*
import com.engineerclient.dungeonpack.pack.mobs.*
import com.engineerclient.dungeonpack.pack.rooms.*
import com.engineerclient.pov.KnownWorld
import it.unimi.dsi.fastutil.ints.*
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.*
import kotlin.math.cos
import kotlin.math.sin
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.*
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.Enderman
import net.minecraft.world.entity.monster.zombie.Zombie
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.phys.AABB
import java.util.*
import java.util.concurrent.CompletableFuture
import kotlin.math.abs

internal object MobSpawnSpots {
    @Volatile private var ownRooms: RoomPack? = null; @Volatile private var ownMobs: MobPack? = null; private var loading = false
    private val spots = Long2ObjectOpenHashMap<MobArchetype>(); private val placed = HashSet<String>()
    fun clear() { spots.clear(); placed.clear() }
    fun refresh() {
        val rooms = KnownWorld.roomPack ?: ownRooms; val mobs = ownMobs
        if (rooms == null || mobs == null) return load()
        for (room in DungeonScan.rooms) runCatching { add(room, rooms, mobs) }
    }
    fun near(x: Int, y: Int, z: Int): MobArchetype? {
        if (spots.isEmpty()) return null
        for (dx in -1..1) for (dz in -1..1) spots.get(BlockPos.asLong(x + dx, y, z + dz))?.let { return it }
        return null
    }
    fun ready(): Boolean { if (ownMobs != null && (KnownWorld.roomPack ?: ownRooms) != null) return true; load(); return false }
    fun minibossAt(room: DungeonRoom): WorldPos? {
        val rooms = KnownWorld.roomPack ?: ownRooms ?: return null; val mobs = ownMobs ?: return null
        val name = room.data?.name ?: return null; val table = mobs.room(name)
        val boss = mobs.minibosses.firstOrNull { it.room == (table?.name ?: name) } ?: return null; val cell = boss.cell ?: return null
        return runCatching { placement(room, rooms, table, name)?.toWorld(cell.x, cell.y, cell.z) }.getOrNull()
    }
    private fun placement(room: DungeonRoom, rooms: RoomPack, table: RoomMobs?, name: String): Placement? {
        val rot = Rot.fromWord(room.rotation?.name) ?: return null; if (room.shape == RoomShape.OneByOne && room.clayPos == null) return null
        val tiles = room.tiles.map { Tile(it.x, it.z) }; if (tiles.isEmpty() || tiles.any { it.x !in 0..5 || it.z !in 0..5 }) return null
        val design = table?.designs?.firstNotNullOfOrNull { rooms.design(it) } ?: rooms.designsByName(name).firstOrNull() ?: return null
        return design.place(rot, tiles)
    }
    private fun add(room: DungeonRoom, rooms: RoomPack, mobs: MobPack) {
        val name = room.data?.name ?: return; val table = mobs.room(name) ?: return
        val p = placement(room, rooms, table, name) ?: return; if (!placed.add("$name|${p.rot}|${p.tiles()}")) return
        val unsure = HashSet<Long>()
        for (c in table.cells) if (!c.star) unsure += BlockPos.asLong(c.x, c.y, c.z)
        for (c in table.cells) {
            if (!c.star || BlockPos.asLong(c.x, c.y, c.z) in unsure) continue
            val arch = mobs.archetype(c.arch)?.takeIf { it.star } ?: continue
            val w = p.toWorld(c.x, c.y, c.z); spots.putIfAbsent(BlockPos.asLong(w.x, w.y, w.z), arch)
        }
    }
    private fun load() {
        if (loading) return; loading = true
        CompletableFuture.runAsync {
            ownMobs = runCatching { BundledPacks.JAR.open(PackFiles.MOBS)?.use { MobPack.fromJson(readGzipJson(it)) } }.getOrNull()
            if (KnownWorld.roomPack == null) { val dir = PackFiles.defaultDir(); ownRooms = RoomPack.load(PackSource.resolve(dir, BundledPacks.JAR, PackFiles.cacheRootFor(dir), PackReport(), listOf(PackFiles.ROOMS_INDEX, PackFiles.ROOMS_BLOCKS))) }
        }
    }
}
object HighlightLook {
    private enum class Style { OUTLINE, FILLED, BOTH }
    private enum class Kind { STAR, TANK, MINI, FEL, ASSASSIN, BAT, WITHER }
    private enum class Tags(private val label: String) { SHOWN("Shown"), HEALTH("Health Only"), HIDDEN("Hidden"); override fun toString() = label }
    private val mobHighlight = BooleanSetting("Mob Highlight", true, desc = "Boxes dungeon mobs by kind.")
    private val style = SelectorSetting("Highlight Style", Style.OUTLINE, desc = "Outline, filled or both.").withDependency { mobHighlight.value }
    private val outlineWidth = NumberSetting("Outline Width", 4, 1..10, 1, desc = "Thickness of the outline.").withDependency { mobHighlight.value && style.value != Style.FILLED }
    private val hideInvisible = BooleanSetting("Don't Highlight Invisible", true, desc = "An invisible Shadow Assassin gets boxes on its boots and sword only, an invisible Fel on its head only.").withDependency { mobHighlight.value }
    private val notWhileBlind = BooleanSetting("Not While Blind", true, desc = "No boxes while you have Blindness.").withDependency { mobHighlight.value }
    private val witherWidth = NumberSetting("Wither Extra Width", 0.0, 0.0..3.0, 0.1, desc = "Widens the boss withers' boxes.").withDependency { mobHighlight.value }
    private val starWidth = NumberSetting("Starred Extra Width", 0.0, 0.0..3.0, 0.1, desc = "Widens starred mobs' boxes.").withDependency { mobHighlight.value }
    private val tags = SelectorSetting("Boxed Mob Tags", Tags.SHOWN, desc = "Name tags of boxed mobs: shown, just their health, or only the box.").withDependency { mobHighlight.value }
    private val spawnSpots = BooleanSetting("Box At Spawn Spots", false, desc = "Boxes mobs on known starred spawn spots before their name tags load.").withDependency { mobHighlight.value }
    private class Colours(kind: String, fill: Int, outline: Int) {
        val on = BooleanSetting("Highlight $kind", true, desc = "Boxes this kind.").withDependency { mobHighlight.value }
        val fill = ColorSetting("$kind Fill", Color(fill), true, desc = "$kind filled colour.").withDependency { mobHighlight.value && on.value && style.value != Style.OUTLINE }
        val outline = ColorSetting("$kind Outline", Color(outline), true, desc = "$kind outline colour.").withDependency { mobHighlight.value && on.value && style.value != Style.FILLED }
    }
    private val colours = arrayOf(Colours("Starred", 0xFF00FF00.toInt(), 0xFF00FF00.toInt()), Colours("Tank", 0xFFFF0000.toInt(), 0xFFFF0000.toInt()), Colours("Miniboss", 0xFFFFFF00.toInt(), 0xFFFFFF00.toInt()), Colours("Fel", 0xFF00FFFF.toInt(), 0xFF00FFFF.toInt()), Colours("Shadow Assassin", 0xFF800080.toInt(), 0xFF800080.toInt()), Colours("Bat", -14531329, -14531329), Colours("Wither", -2011028958, -2011028958))
    private val BAT_HEALTHS = setOf(100f, 200f, 400f, 800f); private val TANKS = arrayOf("Zombie Commander", "Zombie Lord", "Skeleton Lord", "Withermancer", "Super Archer"); private val MINIS = arrayOf("Lost Adventurer", "Angry Archaeologist", "Frozen Adventurer")
    private val found = HashMap<Int, Pair<Entity, Kind>>(); private val claimedTags = Int2ObjectOpenHashMap<Kind>(); private val tagOf = HashMap<Int, Int>()
    private val pending = HashMap<Int, Pair<ArmorStand, Kind>>(); private val missed = IntOpenHashSet(); private val seeded = Int2IntOpenHashMap()
    private var rescanning = false; private var ticks = 0; private val mc: Minecraft get() = Minecraft.getInstance(); private val batch = BoxBatch()
    private val kinds = NameMemo { n -> n.string.let { when { "King Midas" in it -> Kind.MINI; "❤" in it && MINIS.any { m -> m in it } -> Kind.MINI; "✯ " !in it -> null; "Fel" in it -> Kind.FEL; TANKS.any { t -> t in it } -> Kind.TANK; else -> Kind.STAR } } }
    private val withermancers = NameMemo { "withermancer" in it.string.lowercase() }
    private fun box(e: Entity, kind: Kind): AABB {
        var b = e.renderBoundingBox
        if (e is Enderman && e.isInvisible && hideInvisible.value) b = b.inflate(0.0, -1.8, 0.0).move(0.0, -1.2, 0.0)
        if (e is Zombie && e.isBaby) b = b.inflate(0.15, 0.2, 0.15)
        if (e is WitherBoss) b = b.inflate(witherWidth.value, 0.0, witherWidth.value)
        if (kind.ordinal <= 3) b = b.inflate(starWidth.value, 0.0, starWidth.value)
        return b
    }
    private fun boots(e: Player): AABB? {
        if (e.getItemBySlot(EquipmentSlot.FEET).isEmpty) return null
        val b = e.renderBoundingBox
        return AABB(b.minX, b.minY, b.minZ, b.maxX, b.minY + BOOTS_H, b.maxZ)
    }

    private fun sword(e: Player): AABB? {
        if (e.mainHandItem.isEmpty) return null
        val b = e.renderBoundingBox
        val yaw = Math.toRadians(e.yBodyRot.toDouble())
        val x = (b.minX + b.maxX) / 2 - cos(yaw) * HAND_SIDE - sin(yaw) * HAND_FWD
        val z = (b.minZ + b.maxZ) / 2 - sin(yaw) * HAND_SIDE + cos(yaw) * HAND_FWD
        return AABB(x - SWORD_HALF, b.minY + SWORD_LOW, z - SWORD_HALF, x + SWORD_HALF, b.minY + SWORD_HIGH, z + SWORD_HALF)
    }

    private const val BOOTS_H = 0.4; private const val HAND_SIDE = 0.35; private const val HAND_FWD = 0.3
    private const val SWORD_HALF = 0.25; private const val SWORD_LOW = 0.5; private const val SWORD_HIGH = 1.45
    private fun isDecoy(p: Player) = p.name.string.startsWith("Decoy #")
    private fun under(tag: Entity, m: Entity?): Boolean =
        m is LivingEntity && m !is ArmorStand && m.isAlive && (m !is Player || m !== mc.player && !isDecoy(m) && DungeonUtils.dungeonTeammates.none { it.name == m.name.string }) && abs(m.x - tag.x) < 1.5 && abs(m.z - tag.z) < 1.5 && tag.y - m.y in -1.0..4.5
    private fun mobUnder(level: ClientLevel, tag: ArmorStand, offset: Int): Entity? {
        val own = level.getEntity(tag.id - offset); if (own != null && under(tag, own)) return own; if (own is LivingEntity && own !is ArmorStand) return null
        return level.getEntities(tag, tag.boundingBox.inflate(1.5, 4.5, 1.5)) { under(tag, it) && (it.id !in found || seeded.containsKey(it.id)) }.singleOrNull()
    }
    private fun seed(e: Entity) {
        if (e !is LivingEntity || e is ArmorStand || e.id in found || !DungeonUtils.inClear || (e is Player && (e.uuid.version() != 2 || e.name.string.startsWith("Decoy #")))) return
        val arch = MobSpawnSpots.near(e.blockX, e.blockY, e.blockZ) ?: return
        val kind = when { arch.cls == "miniboss" -> Kind.MINI; arch.name == "Fels" -> Kind.FEL; TANKS.any { it == arch.name } -> Kind.TANK; else -> Kind.STAR }
        found[e.id] = e to kind; seeded.put(e.id, ticks)
    }
    private fun active() = Highlight.enabled && mobHighlight.value && DungeonUtils.inDungeons
    private fun consider(e: Entity) {
        if (e.id in found) return
        when (e) {
            is ArmorStand -> {
                if (claimedTags.containsKey(e.id)) return
                val kind = e.customName?.let { kinds[e, it] } ?: run { pending.remove(e.id); return }
                val mob = mc.level?.let { mobUnder(it, e, if (kind == Kind.TANK && e.customName?.let { n -> withermancers[e, n] } == true) 3 else 1) }
                if (mob == null) { pending[e.id] = e to kind; if (rescanning) missed.add(e.id) } else { claim(e, mob, kind); pending.remove(e.id) }
            }
            is Player -> if (e.uuid.version() == 2 && e.getItemBySlot(EquipmentSlot.FEET).`is`(Items.LEATHER_BOOTS) && e.mainHandItem.customName?.string == "Silent Death") found[e.id] = e to Kind.ASSASSIN
            is Bat -> if (DungeonUtils.inClear && e.health in BAT_HEALTHS) found[e.id] = e to Kind.BAT
            is WitherBoss -> if (DungeonUtils.inBoss && e.health != 300f) found[e.id] = e to Kind.WITHER
        }
    }
    private fun claim(tag: ArmorStand, mob: Entity, kind: Kind) {
        seeded.remove(mob.id); claimedTags.put(tag.id, kind); tagOf[mob.id] = tag.id; found[mob.id] = mob to kind
        (tag as? io.github.aeterna.CacheHolder)?.let { it.`aeterna$resident`()?.dirtyName = true; it.`aeterna$clearEcHide`() }
    }
    private fun unclaim(id: Int, mob: Entity) {
        val tag = tagOf.remove(id) ?: return; if (mob is LivingEntity && mob.isDeadOrDying) return; claimedTags.remove(tag)
        (mc.level?.getEntity(tag) as? io.github.aeterna.CacheHolder)?.let { it.`aeterna$resident`()?.dirtyName = true; it.`aeterna$clearEcHide`() }
    }
    private fun match() {
        val level = mc.level ?: return; val it = pending.values.iterator()
        while (it.hasNext()) {
            val (tag, kind) = it.next(); if (tag.isRemoved) { it.remove(); continue }; if (tag.id in missed) continue
            val mob = mobUnder(level, tag, if (kind == Kind.TANK && tag.customName?.let { n -> withermancers[tag, n] } == true) 3 else 1) ?: run { missed.add(tag.id); continue }
            claim(tag, mob, kind); it.remove()
        }
        if (!seeded.isEmpty()) { val s = seeded.int2IntEntrySet().iterator(); while (s.hasNext()) if (ticks - s.next().intValue > 100) { found.remove(s.next().intKey); s.remove() } }
        found.entries.removeIf { (id, v) -> (!v.first.isAlive || v.first.isRemoved).also { if (it) { unclaim(id, v.first); seeded.remove(id) } } }
    }
    fun install() {
        for (s in listOf(mobHighlight, style, outlineWidth, hideInvisible, notWhileBlind, witherWidth, starWidth, tags, spawnSpots)) Highlight.registerSetting(s)
        for (c in colours) { Highlight.registerSetting(c.on); Highlight.registerSetting(c.fill); Highlight.registerSetting(c.outline) }
        on<TickEvent.End> {
            if (!active()) return@on; if (spawnSpots.value && ticks % 20 == 0 && DungeonUtils.inClear) MobSpawnSpots.refresh()
            if (++ticks % 5 == 0) { missed.clear(); rescanning = true; try { mc.level?.entitiesForRendering()?.forEach(::consider) } finally { rescanning = false } }
            if (pending.isNotEmpty() || found.isNotEmpty()) match()
        }
        on<EntityEvent.Add> { if (active()) { if (entity is LivingEntity && entity !is ArmorStand && pending.isNotEmpty()) missed.clear(); consider(entity); if (spawnSpots.value) seed(entity) } }
        on<EntityEvent.SetData> { if (active()) consider(entity) }
        on<EntityEvent.SetItemSlot> { if (entity is Player && active()) consider(entity) }
        on<EntityEvent.Remove> { val id = entity.id; if (entity is ArmorStand) { claimedTags.remove(id); pending.remove(id) } else if (found.remove(id) != null) { unclaim(id, entity); seeded.remove(id) } }
        on<RenderExtractEvent> {
            if (!active() || (notWhileBlind.value && mc.player?.hasEffect(MobEffects.BLINDNESS) == true)) return@on
            val filled = style.value != Style.OUTLINE; val outlined = style.value != Style.FILLED; val w = outlineWidth.value.toFloat(); batch.clear()
            for ((e, kind) in found.values) {
                if (!e.isAlive) continue
                val c = colours[kind.ordinal]; if (!c.on.value) continue
                if (hideInvisible.value && e is Player && e.isInvisible) {
                    boots(e)?.let { b -> if (filled) batch.filled(b, c.fill.value, depth = true); if (outlined) batch.outline(b, c.outline.value, w, depth = true) }
                    sword(e)?.let { b -> if (filled) batch.filled(b, c.fill.value, depth = true); if (outlined) batch.outline(b, c.outline.value, w, depth = true) }
                    continue
                }
                val b = box(e, kind); if (filled) batch.filled(b, c.fill.value, depth = true); if (outlined) batch.outline(b, c.outline.value, w, depth = true)
            }
            drawBoxes(batch)
        }
        on<LevelEvent.Load> { reset() }
        ClientTickEvents.END_CLIENT_TICK.register { val want = active(); if (want != (this in EventBus.activeSubscribers)) if (want) EventBus.subscribe(this) else { EventBus.unsubscribe(this); reset() } }
    }
    private fun boxedTag(e: Entity) = e is ArmorStand && !claimedTags.isEmpty() && claimedTags.get(e.id)?.let { colours[it.ordinal].on.value } == true
    @JvmStatic fun isMobHighlightEnabled() = mobHighlight.value
    @JvmStatic fun tagsModeOrdinal() = tags.value.ordinal
    @JvmStatic fun hidesTag(entity: Entity) = tags.value == Tags.HIDDEN && boxedTag(entity)
    private val healths = NameMemo { name ->
        val parts = ArrayList<Pair<net.minecraft.network.chat.Style, String>>()
        name.visit({ style, text -> parts.add(style to text); Optional.empty<Unit>() }, net.minecraft.network.chat.Style.EMPTY)
        val full = parts.joinToString("") { it.second }.trimEnd(); val cut = full.lastIndexOf(' ') + 1
        if (cut == 0 || '❤' !in full) return@NameMemo name
        val out = Component.empty(); var at = 0
        for ((style, text) in parts) { val from = (cut - at).coerceIn(0, text.length); if (from < text.length) out.append(Component.literal(text.substring(from)).withStyle(style)); at += text.length }
        out as Component
    }
    @JvmStatic fun tagName(entity: Entity, shown: Component) = if (tags.value != Tags.HEALTH || !boxedTag(entity)) shown else entity.customName?.let { healths[entity, it] } ?: shown
    private fun reset() { found.clear(); claimedTags.clear(); pending.clear(); tagOf.clear(); seeded.clear(); missed.clear(); MobSpawnSpots.clear() }
}
