package com.engineerclient.misc

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.EntityEvent
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.features.impl.dungeon.Highlight
import com.adm.utils.Color
import com.adm.utils.NameMemo
import com.adm.utils.render.BoxBatch
import com.adm.utils.render.drawBoxes
import com.adm.utils.renderBoundingBox
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.LivingEntity
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import kotlin.math.abs
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.Enderman
import net.minecraft.world.entity.monster.zombie.Zombie
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.phys.AABB
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style as TextStyle

/**
 * ADM's Mob Highlight, as the only mob highlight: it lives in ADM's Highlight module, saved with it. Each kind
 * in its own colour, filled, outlined or both: starred mobs, tanks, minibosses, Fels, Shadow Assassins, secret
 * bats and boss withers. A mob is found from its name tag: by entity id (the mob is spawned just before its tag, one
 * id less, three for a Withermancer), checked to stand under the tag, else the only mob under it. Boxes are depth tested,
 * so only what you can see is drawn.
 * Shadow Assassins have no tag: they are the fake players holding "Silent Death" in leather boots.
 */
object HighlightLook {

    private enum class Style { OUTLINE, FILLED, BOTH }
    private enum class Kind { STAR, TANK, MINI, FEL, ASSASSIN, BAT, WITHER }
    private enum class Tags(private val label: String) {
        SHOWN("Shown"), HEALTH("Health Only"), HIDDEN("Hidden");
        override fun toString() = label
    }

    private val mobHighlight = BooleanSetting("Mob Highlight", true, desc = "Boxes dungeon mobs by kind.")
    private val style = SelectorSetting("Highlight Style", Style.OUTLINE, desc = "Outline, filled or both.").withDependency { mobHighlight.value }
    private val outlineWidth = NumberSetting("Outline Width", 4, 1..10, 1, desc = "Thickness of the outline.").withDependency { mobHighlight.value && style.value != Style.FILLED }
    private val hideInvisible = BooleanSetting("Don't Highlight Invisible", true, desc = "No box on an invisible Shadow Assassin, and only the head of an invisible Fel.").withDependency { mobHighlight.value }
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

    // In Kind order.
    private val colours = arrayOf(
        Colours("Starred", 0xFF00FF00.toInt(), 0xFF00FF00.toInt()),
        Colours("Tank", 0xFFFF0000.toInt(), 0xFFFF0000.toInt()),
        Colours("Miniboss", 0xFFFFFF00.toInt(), 0xFFFFFF00.toInt()),
        Colours("Fel", 0xFF00FFFF.toInt(), 0xFF00FFFF.toInt()),
        Colours("Shadow Assassin", 0xFF800080.toInt(), 0xFF800080.toInt()),
        Colours("Bat", -14531329, -14531329),
        Colours("Wither", -2011028958, -2011028958),
    )

    private val BAT_HEALTHS = setOf(100f, 200f, 400f, 800f)

    private val TANKS = listOf("Zombie Commander", "Zombie Lord", "Skeleton Lord", "Withermancer", "Super Archer")
    private val MINIS = listOf("Lost Adventurer", "Angry Archaeologist", "Frozen Adventurer")

    private val STARRED = setOf(Kind.STAR, Kind.TANK, Kind.MINI, Kind.FEL)

    private val found = HashMap<Int, Pair<Entity, Kind>>()
    private val claimedTags = it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Kind>()
    /** Each found mob's tag: a mob that unloads frees its tag, so the pair is matched again when they load back in. */
    private val tagOf = HashMap<Int, Int>()
    private val pending = HashMap<Int, Pair<ArmorStand, Kind>>()
    // Tags the rescan just found no mob for: nothing moves before match() runs, so it would find none either.
    private val missed = IntOpenHashSet()
    private var rescanning = false
    /** Mobs boxed from their spawn spot alone, with the tick they were: dropped when no starred tag claims them in time. */
    private val seeded = it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap()
    private var ticks = 0
    private const val SEED_TICKS = 100

    private val mc: Minecraft get() = Minecraft.getInstance()
    private val batch = BoxBatch()

    private fun kindOf(name: String): Kind? = when {
        "King Midas" in name -> Kind.MINI
        "❤" in name && MINIS.any { it in name } -> Kind.MINI
        "✯ " !in name -> null
        "Fel" in name -> Kind.FEL
        TANKS.any { it in name } -> Kind.TANK
        else -> Kind.STAR
    }

    private val kinds = NameMemo { kindOf(it.string) }
    private val withermancers = NameMemo { "withermancer" in it.string.lowercase() }

    private fun isShadowAssassin(p: Player): Boolean =
        p.uuid.version() == 2 && p.getItemBySlot(EquipmentSlot.FEET).`is`(Items.LEATHER_BOOTS) &&
            p.mainHandItem.customName?.string == "Silent Death"

    private fun box(e: Entity, kind: Kind): AABB {
        var box = e.renderBoundingBox
        if (e is Enderman && e.isInvisible && hideInvisible.value) box = box.inflate(0.0, -1.8, 0.0).move(0.0, -1.2, 0.0)
        if (e is Zombie && e.isBaby) box = box.inflate(0.15, 0.2, 0.15)
        if (e is WitherBoss) box = box.inflate(witherWidth.value, 0.0, witherWidth.value)
        if (kind in STARRED) box = box.inflate(starWidth.value, 0.0, starWidth.value)
        return box
    }

    /** Decoys are fake players like the starred ones: "Decoy #id". */
    private fun isDecoy(p: Player) = p.name.string.startsWith("Decoy #")

    private fun under(tag: Entity, m: Entity?): Boolean =
        m is LivingEntity && m !is ArmorStand && m.isAlive && (m !is Player || m !== mc.player && !isDecoy(m) && DungeonUtils.dungeonTeammates.none { it.name == m.name.string }) && abs(m.x - tag.x) < 1.5 && abs(m.z - tag.z) < 1.5 && tag.y - m.y in -1.0..4.5

    // Mobs come in packs, so the nearest mob or a nearby id is often a plain neighbour: only take one that is surely the tag's own.
    private fun mobUnder(level: ClientLevel, tag: ArmorStand, offset: Int): Entity? {
        val own = level.getEntity(tag.id - offset)
        if (own != null && under(tag, own)) return own
        if (own is LivingEntity && own !is ArmorStand) return null
        return level.getEntities(tag, tag.boundingBox.inflate(1.5, 4.5, 1.5)) { under(tag, it) && unclaimed(it) }.singleOrNull()
    }

    private fun unclaimed(e: Entity) = e.id !in found || seeded.containsKey(e.id)

    /** A mob just spawned on a known starred spot: boxed now, before its tag. */
    private fun seed(e: Entity) {
        if (e !is LivingEntity || e is ArmorStand || e.id in found || !DungeonUtils.inClear) return
        if (e is Player && (e.uuid.version() != 2 || isDecoy(e))) return
        val arch = MobSpawnSpots.near(e.blockX, e.blockY, e.blockZ) ?: return
        val kind = when {
            arch.cls == "miniboss" -> Kind.MINI
            arch.name == "Fels" -> Kind.FEL
            TANKS.any { it == arch.name } -> Kind.TANK
            else -> Kind.STAR
        }
        found[e.id] = e to kind
        seeded.put(e.id, ticks)
    }

    private fun active(): Boolean = Highlight.enabled && mobHighlight.value && DungeonUtils.inDungeons

    /** One entity, when it comes in or its name, health or gear changes: starred tags wait in [pending] for their mob. */
    private fun consider(e: Entity) {
        if (e.id in found) return
        when (e) {
            is ArmorStand -> {
                if (claimedTags.containsKey(e.id)) return
                val kind = e.customName?.let { kinds[e, it] }
                if (kind == null) { pending.remove(e.id); return }
                val mob = mc.level?.let { mobUnder(it, e, offsetOf(e, kind)) }
                if (mob == null) {
                    pending[e.id] = e to kind
                    if (rescanning) missed.add(e.id)
                } else { claim(e, mob, kind); pending.remove(e.id) }
            }
            is Player -> if (isShadowAssassin(e)) found[e.id] = e to Kind.ASSASSIN
            is Bat -> if (DungeonUtils.inClear && e.health in BAT_HEALTHS) found[e.id] = e to Kind.BAT
            is WitherBoss -> if (DungeonUtils.inBoss && e.health != 300f) found[e.id] = e to Kind.WITHER
            else -> {}
        }
    }

    private fun offsetOf(tag: ArmorStand, kind: Kind) = if (kind == Kind.TANK && tag.customName?.let { withermancers[tag, it] } == true) 3 else 1

    private fun claim(tag: ArmorStand, mob: Entity, kind: Kind) {
        seeded.remove(mob.id)
        claimedTags.put(tag.id, kind)
        tagOf[mob.id] = tag.id
        found[mob.id] = mob to kind
        (tag as? io.github.aeterna.CacheHolder)?.let {
            it.`aeterna$resident`()?.dirtyName = true
            it.`aeterna$clearEcHide`()
        }
    }

    /** A mob that unloaded (not one that died: its tag still floats there a moment) gives its tag back. */
    private fun unclaim(id: Int, mob: Entity) {
        val tag = tagOf.remove(id) ?: return
        if (mob is LivingEntity && mob.isDeadOrDying) return
        claimedTags.remove(tag)
        (mc.level?.getEntity(tag) as? io.github.aeterna.CacheHolder)?.let {
            it.`aeterna$resident`()?.dirtyName = true
            it.`aeterna$clearEcHide`()
        }
    }

    private fun match() {
        val level = mc.level ?: return
        val it = pending.values.iterator()
        while (it.hasNext()) {
            val (tag, kind) = it.next()
            if (tag.isRemoved) { it.remove(); continue }
            if (tag.id in missed) continue
            val mob = mobUnder(level, tag, offsetOf(tag, kind)) ?: continue
            claim(tag, mob, kind)
            it.remove()
        }
        if (!seeded.isEmpty()) {
            val s = seeded.int2IntEntrySet().iterator()
            while (s.hasNext()) {
                val e = s.next()
                if (ticks - e.intValue > SEED_TICKS) { found.remove(e.intKey); s.remove() }
            }
        }
        found.entries.removeIf { (id, v) -> (!v.first.isAlive || v.first.isRemoved).also { if (it) { unclaim(id, v.first); seeded.remove(id) } } }
    }

    /** Adds the settings to ADM's Highlight; before SplitsLook.install, which re-reads ADM's config. */
    fun install() {
        val all = listOf(mobHighlight, style, outlineWidth, hideInvisible, notWhileBlind, witherWidth, starWidth, tags, spawnSpots) + colours.flatMap { listOf(it.on, it.fill, it.outline) }
        for (s in all) Highlight.registerSetting(s)

        // Each entity is judged as it changes; every few ticks, everything again, for what came in before the dungeon or boss was known.
        on<TickEvent.End> {
            if (!active()) return@on
            if (spawnSpots.value && ticks % 20 == 0 && DungeonUtils.inClear) MobSpawnSpots.refresh()
            if (++ticks % 5 == 0) {
                rescanning = true
                try { mc.level?.entitiesForRendering()?.forEach(::consider) } finally { rescanning = false }
            }
            if (pending.isNotEmpty() || found.isNotEmpty()) match()
            missed.clear()
        }
        on<EntityEvent.Add> {
            if (!active()) return@on
            consider(entity)
            if (spawnSpots.value) seed(entity)
        }
        on<EntityEvent.SetData> { if (active()) consider(entity) }
        on<EntityEvent.SetItemSlot> { if (entity is Player && active()) consider(entity) }
        on<EntityEvent.Remove> {
            val id = entity.id
            if (entity is ArmorStand) { claimedTags.remove(id); pending.remove(id) }
            else if (found.remove(id) != null) { unclaim(id, entity); seeded.remove(id) }
        }

        on<RenderExtractEvent> {
            if (!active()) return@on
            if (notWhileBlind.value && mc.player?.hasEffect(MobEffects.BLINDNESS) == true) return@on
            val filled = style.value != Style.OUTLINE
            val outlined = style.value != Style.FILLED
            val width = outlineWidth.value.toFloat()
            batch.clear()
            for ((e, kind) in found.values) {
                if (!e.isAlive) continue
                if (hideInvisible.value && e is Player && e.isInvisible) continue
                val c = colours[kind.ordinal]
                if (!c.on.value) continue
                val b = box(e, kind)
                if (filled) batch.filled(b, c.fill.value, depth = true)
                if (outlined) batch.outline(b, c.outline.value, width, depth = true)
            }
            drawBoxes(batch)
        }

        on<LevelEvent.Load> { reset() }

        // Listening only while it can draw: off, nothing here runs for any entity.
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register {
            val want = active()
            val on = this in EventBus.activeSubscribers
            if (want && !on) EventBus.subscribe(this)
            else if (!want && on) { EventBus.unsubscribe(this); reset() }
        }
    }

    private fun boxedTag(entity: Entity): Boolean {
        if (entity !is ArmorStand || claimedTags.isEmpty()) return false
        val kind = claimedTags.get(entity.id) ?: return false
        return colours[kind.ordinal].on.value
    }

    @JvmStatic fun isMobHighlightEnabled(): Boolean = mobHighlight.value
    @JvmStatic fun tagsModeOrdinal(): Int = tags.value.ordinal
    @JvmStatic fun hidesTag(entity: Entity): Boolean = tags.value == Tags.HIDDEN && boxedTag(entity)

    // The health is the tag's last word: "✯ Zombie Lord 1.2M❤".
    private val healths = NameMemo { name ->
        val parts = ArrayList<Pair<TextStyle, String>>()
        name.visit({ style, text -> parts += style to text; java.util.Optional.empty<Unit>() }, TextStyle.EMPTY)
        val full = parts.joinToString("") { it.second }.trimEnd()
        val cut = full.lastIndexOf(' ') + 1
        if (cut == 0 || '❤' !in full) return@NameMemo name
        val out = Component.empty()
        var at = 0
        for ((style, text) in parts) {
            val from = (cut - at).coerceIn(0, text.length)
            if (from < text.length) out.append(Component.literal(text.substring(from)).withStyle(style))
            at += text.length
        }
        out as Component
    }

    @JvmStatic fun tagName(entity: Entity, shown: Component): Component {
        if (tags.value != Tags.HEALTH || !boxedTag(entity)) return shown
        val name = entity.customName ?: return shown
        return healths[entity, name]
    }

    private fun reset() {
        found.clear(); claimedTags.clear(); pending.clear(); tagOf.clear(); seeded.clear(); missed.clear()
        MobSpawnSpots.clear()
    }
}
