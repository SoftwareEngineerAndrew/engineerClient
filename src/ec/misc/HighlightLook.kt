package com.engineerclient.misc

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.EventBus
import adm.ec.events.core.GateState
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.features.impl.dungeon.Highlight
import adm.ec.utils.Color
import adm.ec.utils.NameMemo
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.BoxBatch
import adm.ec.skyblock.DungeonUtils
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.LivingEntity
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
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
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style as TextStyle

// ADM Mob Highlight (only mob highlight; lives in/saved with ADM Highlight). Kinds: starred, tanks, minibosses, Fels, SAs, secret bats,
// boss withers. Mob from name tag by entity id (spawned just before tag: id-1, Withermancer id-3), verified under tag, else only mob
// under it. Depth-tested. Shadow Assassins have no tag: fake players holding "Silent Death" in leather boots.
// Visual style credit: Dungeon mob highlight visual style (per-kind boxes/colors) inspired by Blade Addons by BladeMasterGabe (github.com/BladeMasterGabe/blade-addons). Clean-room implementation.
object HighlightLook {

    private enum class Style { OUTLINE, FILLED, BOTH }
    internal enum class Kind { STAR, TANK, MINI, FEL, ASSASSIN, BAT, WITHER }
    private enum class Tags(private val label: String) {
        SHOWN("Shown"), HEALTH("Health Only"), HIDDEN("Hidden");
        override fun toString() = label
    }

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

    // Kind order.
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
    private val MINI_PLAYERS = listOf("Lost Adventurer", "Frozen Adventurer", "Diamond Guy", "Angry Archaeologist", "King Midas")

    private val STARRED = setOf(Kind.STAR, Kind.TANK, Kind.MINI, Kind.FEL)

    private val found = HashMap<Int, Pair<Entity, Kind>>()
    private val claimedTags = it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Kind>()
    // Tags whose claimed mob was removed/died: prevents lingering floating nametag from re-claiming a nearby non-starred mob.
    private val retiredTags = IntOpenHashSet()
    // mob -> tag; unload frees tag so pair rematches on reload.
    private val tagOf = HashMap<Int, Int>()
    private val pending = HashMap<Int, Pair<ArmorStand, Kind>>()
    // Tags rescan found no mob for: nothing moves before match(), so skip.
    private val missed = IntOpenHashSet()
    private var rescanning = false
    // Boxed from spawn spot alone (-> tick); dropped if no starred tag claims in time.
    private val seeded = it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap()
    private var ticks = 0
    private const val SEED_TICKS = 100

    private val mc: Minecraft get() = Minecraft.getInstance()
    private val batch = BoxBatch()
    // boxes follow mobs (interpolated every frame): instanced unit cube, one record per box per frame (World Overlays)
    private val dynamic = com.engineerclient.render.overlay.OverlayDynamic(com.engineerclient.render.overlay.OverlayOwner.MOB_HIGHLIGHT, "mobs")

    private val DEAD_TAG_RE = Regex("""\b0(?:/\d+[kKmMbB]?)?[❤\uE010]\s*$""")

    internal fun isDeadTagName(raw: String): Boolean {
        val clean = raw.noControlCodes.trim()
        return clean.endsWith(" 0❤") || clean.endsWith(" 0\uE010") || clean.endsWith("/0❤") || DEAD_TAG_RE.containsMatchIn(clean)
    }

    private fun hasNonStarredOwnTag(level: ClientLevel, mob: Entity): Boolean {
        for (off in intArrayOf(1, 3)) {
            val stand = level.getEntity(mob.id + off) as? ArmorStand ?: continue
            val name = stand.customName ?: continue
            if (abs(stand.x - mob.x) >= 1.0 || abs(stand.z - mob.z) >= 1.0) continue
            if (kinds[stand, name] == null) return true
        }
        return false
    }

    internal fun kindOf(name: String): Kind? {
        val clean = name.noControlCodes
        return when {
            "King Midas" in clean -> Kind.MINI
            MINIS.any { it in clean } -> Kind.MINI
            "Shadow Assassin" in clean -> Kind.ASSASSIN
            '\u272f' !in clean -> null
            "Fel" in clean -> Kind.FEL
            TANKS.any { it in clean } -> Kind.TANK
            else -> Kind.STAR
        }
    }

    private val kinds = NameMemo { kindOf(it.string) }
    private val withermancers = NameMemo { "withermancer" in it.string.lowercase() }

    private fun isShadowAssassin(p: Player): Boolean =
        p.uuid.version() == 2 && !isDecoy(p) && (
            p.name.string.noControlCodes.contains("Shadow Assassin", ignoreCase = true) ||
                (p.getItemBySlot(EquipmentSlot.FEET).`is`(Items.LEATHER_BOOTS) &&
                    (p.mainHandItem.customName?.string?.noControlCodes?.contains("Silent Death", ignoreCase = true) == true ||
                        p.mainHandItem.hoverName.string.noControlCodes.contains("Silent Death", ignoreCase = true)))
            )

    private fun isMinibossPlayer(p: Player): Boolean {
        if (p.uuid.version() != 2 || isDecoy(p)) return false
        val name = p.name.string.noControlCodes
        return MINI_PLAYERS.any { name.contains(it, ignoreCase = true) }
    }

    // -> scratch box (x0..z1). Same math as renderBoundingBox + AABB.inflate/move, without allocating.
    private fun box(e: Entity, kind: Kind) {
        renderBox(e)
        if (e is Enderman && e.isInvisible && hideInvisible.value) { inflate(0.0, -1.8, 0.0); y0 -= 1.2; y1 -= 1.2 }
        if (e is Zombie && e.isBaby) inflate(0.15, 0.2, 0.15)
        if (e is WitherBoss) inflate(witherWidth.value, 0.0, witherWidth.value)
        if (kind in STARRED) inflate(starWidth.value, 0.0, starWidth.value)
    }

    // Invisible Shadow Assassin: the client still draws its boots and held sword -> box just those. -> scratch box set
    private fun boots(e: Player): Boolean {
        if (e.getItemBySlot(EquipmentSlot.FEET).isEmpty) return false
        renderBox(e)
        y1 = y0 + BOOTS_H
        return true
    }

    // Right hand: HAND_SIDE right of the body centre, HAND_FWD ahead, along the body's yaw.
    private fun sword(e: Player): Boolean {
        if (e.mainHandItem.isEmpty) return false
        renderBox(e)
        val yaw = Math.toRadians(e.yBodyRot.toDouble())
        val x = (x0 + x1) / 2 - cos(yaw) * HAND_SIDE - sin(yaw) * HAND_FWD
        val z = (z0 + z1) / 2 - sin(yaw) * HAND_SIDE + cos(yaw) * HAND_FWD
        val minY = y0
        x0 = x - SWORD_HALF; y0 = minY + SWORD_LOW; z0 = z - SWORD_HALF
        x1 = x + SWORD_HALF; y1 = minY + SWORD_HIGH; z1 = z + SWORD_HALF
        return true
    }

    private const val BOOTS_H = 0.4
    private const val HAND_SIDE = 0.35
    private const val HAND_FWD = 0.3
    private const val SWORD_HALF = 0.25
    private const val SWORD_LOW = 0.5
    private const val SWORD_HIGH = 1.45

    // Decoys = fake players named "Decoy #id".
    private fun isDecoy(p: Player) = p.name.string.startsWith("Decoy #")

    private fun under(tag: Entity, m: Entity?): Boolean =
        m is LivingEntity && m !is ArmorStand && m.isAlive && (m !is Player || m !== mc.player && !isDecoy(m) && DungeonUtils.dungeonTeammates.none { it.name == m.name.string }) && abs(m.x - tag.x) < 1.5 && abs(m.z - tag.z) < 1.5 && tag.y - m.y in -1.0..4.5

    // Mobs come in packs: nearest mob/nearby id often a neighbour; prefer direct id offset, then tight fallback rejecting mobs with non-starred own tags.
    private fun mobUnder(level: ClientLevel, tag: ArmorStand, offset: Int, kind: Kind = Kind.STAR): Entity? {
        val own = level.getEntity(tag.id - offset)
        if (own != null && under(tag, own) && !hasNonStarredOwnTag(level, own)) return own
        if (own is LivingEntity && own !is ArmorStand) return null
        val candidates = level.getEntities(tag, tag.boundingBox.inflate(0.75, 3.2, 0.75)) {
            under(tag, it) && unclaimed(it) &&
                abs(it.x - tag.x) < 0.75 && abs(it.z - tag.z) < 0.75 &&
                (tag.y - it.y) in -0.5..3.2 &&
                !hasNonStarredOwnTag(level, it) &&
                !(it is LivingEntity && it.isDeadOrDying) &&
                !(kind != Kind.BAT && it is Bat)
        }
        if (kind == Kind.MINI || kind == Kind.ASSASSIN) {
            candidates.filterIsInstance<Player>().minByOrNull { it.distanceToSqr(tag) }?.let { return it }
        }
        return candidates.minByOrNull { it.distanceToSqr(tag) }
    }

    private fun unclaimed(e: Entity) = e.id !in found || seeded.containsKey(e.id)

    // Mob spawned on known starred spot: boxed now, before its tag.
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

    // On spawn / name/health/gear change; starred tags wait in pending for their mob.
    private fun consider(e: Entity) {
        if (e.id in found) return
        when (e) {
            is ArmorStand -> {
                if (claimedTags.containsKey(e.id) || e.id in retiredTags) return
                val rawName = e.customName
                if (rawName == null || isDeadTagName(rawName.string)) { pending.remove(e.id); return }
                val kind = kinds[e, rawName]
                if (kind == null) { pending.remove(e.id); return }
                val mob = mc.level?.let { mobUnder(it, e, offsetOf(e, kind), kind) }
                if (mob == null) {
                    pending[e.id] = e to kind
                    if (rescanning) missed.add(e.id)
                } else { claim(e, mob, kind); pending.remove(e.id) }
            }
            is Player -> when {
                isShadowAssassin(e) -> found[e.id] = e to Kind.ASSASSIN
                isMinibossPlayer(e) -> found[e.id] = e to Kind.MINI
            }
            is Bat -> if (DungeonUtils.inClear && e.health in BAT_HEALTHS) found[e.id] = e to Kind.BAT
            is WitherBoss -> if (DungeonUtils.inBoss && e.health != 300f && !e.isInvisible && Witherborn.isBoss(e)) found[e.id] = e to Kind.WITHER
            else -> {}
        }
    }

    private fun offsetOf(tag: ArmorStand, kind: Kind) = if (kind == Kind.TANK && tag.customName?.let { withermancers[tag, it] } == true) 3 else 1

    private fun claim(tag: ArmorStand, mob: Entity, kind: Kind) {
        seeded.remove(mob.id)
        claimedTags.put(tag.id, kind)
        tagOf[mob.id] = tag.id
        found[mob.id] = mob to kind
        io.github.aeterna.RenderStateCache.onEcTagInputsChanged(tag)
    }

    // Unload only; on death tag still floats briefly — retire it so it can never re-claim a nearby non-starred mob.
    private fun unclaim(id: Int, mob: Entity) {
        val tag = tagOf.remove(id) ?: return
        retiredTags.add(tag)
        if (mob is LivingEntity && mob.isDeadOrDying) return
        claimedTags.remove(tag)
        mc.level?.getEntity(tag)?.let(io.github.aeterna.RenderStateCache::onEcTagInputsChanged)
    }

    private fun match() {
        val level = mc.level ?: return
        val it = pending.values.iterator()
        while (it.hasNext()) {
            val (tag, kind) = it.next()
            if (tag.isRemoved || tag.id in retiredTags || tag.customName?.let { n -> isDeadTagName(n.string) } == true) { it.remove(); continue }
            if (tag.id in missed) continue
            val mob = mobUnder(level, tag, offsetOf(tag, kind), kind) ?: continue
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
        found.entries.removeIf { (id, v) ->
            val tagId = tagOf[id]
            val tagDead = if (tagId != null) {
                val t = level.getEntity(tagId) as? ArmorStand
                val tn = t?.customName
                t != null && tn != null && (isDeadTagName(tn.string) || kinds[t, tn] == null)
            } else false
            (!v.first.isAlive || v.first.isRemoved || tagDead).also { if (it) { unclaim(id, v.first); seeded.remove(id) } }
        }
    }

    // Adds settings to ADM Highlight. Must run before SplitsLook.install (re-reads ADM config).
    fun install() {
        for (s in listOf(mobHighlight, style, outlineWidth, hideInvisible, notWhileBlind, witherWidth, starWidth, tags, spawnSpots)) {
            Highlight.registerSetting(s)
        }
        for (c in colours) {
            Highlight.registerSetting(c.on)
            Highlight.registerSetting(c.fill)
            Highlight.registerSetting(c.outline)
        }

        // Event-driven: an entity is (re)considered whenever an input of consider() can change -
        // spawn (Add), name/health/flags (SetData), gear (SetItemSlot) - and every loaded entity is rescanned when one of
        // its area inputs flips (subscribe, dungeon/clear/boss gate change). Was a full rescan every 5 t for entities loaded
        // before the dungeon/boss was known; that rescan now only runs as a shadow check (Shadow) and counts what it adds.
        // Listeners are gated to dungeons (active() implies inDungeons): outside one they're off the bus.
        on<TickEvent.End>(gate = GateState.DUNGEON) {
            drainArea()
            if (!active()) return@on
            if (spawnSpots.value && ticks % 20 == 0 && DungeonUtils.inClear) MobSpawnSpots.refresh()
            if (++ticks % 5 == 0 && Shadow.on) shadowRescan()
            if (pending.isNotEmpty() || found.isNotEmpty()) match()
            missed.clear()
        }
        on<EntityEvent.Add>(gate = GateState.DUNGEON) {
            if (!active()) return@on
            consider(entity)
            if (spawnSpots.value) seed(entity)
        }
        on<EntityEvent.SetData>(gate = GateState.DUNGEON) { if (active()) consider(entity) }
        on<EntityEvent.SetItemSlot>(gate = GateState.DUNGEON) { if (entity is Player && active()) consider(entity) }
        on<EntityEvent.Remove>(gate = GateState.DUNGEON) {
            val id = entity.id
            if (entity is ArmorStand) { claimedTags.remove(id); pending.remove(id); retiredTags.remove(id) }
            else if (found.remove(id) != null) { unclaim(id, entity); seeded.remove(id) }
        }

        on<RenderExtractEvent>(gate = GateState.DUNGEON) {
            drainArea()
            if (!active()) return@on
            if (notWhileBlind.value && mc.player?.hasEffect(MobEffects.BLINDNESS) == true) return@on
            val filled = style.value != Style.OUTLINE
            val outlined = style.value != Style.FILLED
            val width = outlineWidth.value.toFloat()
            val hideInv = hideInvisible.value
            batch.clear()
            for (v in found.values) {
                val e = v.first
                if (!e.isAlive) continue
                if (com.engineerclient.dungeon.GhostMobs.hides(e)) continue
                val c = colours[v.second.ordinal]
                if (!c.on.value) continue
                val fill = if (filled) c.fill.value.rgba else 0
                val line = if (outlined) c.outline.value.rgba else 0
                if (hideInv && e is Player && e.isInvisible) {
                    if (boots(e)) put(filled, outlined, fill, line, width)
                    if (sword(e)) put(filled, outlined, fill, line, width)
                    continue
                }
                box(e, v.second)
                put(filled, outlined, fill, line, width)
            }
            dynamic.draw(this, batch)
        }

        on<LevelEvent.Load> { reset() }

        // On the bus while it can draw at all (module + setting); area handled by the gates above.
        SubscribeWhile.add(this, { seenArea = GateState.computed and AREA_BITS; rescan() }, ::reset) { Highlight.enabled && mobHighlight.value }
        // consider() reads inDungeons/inClear/inBoss: rescan when they flip, reset on leaving. Keyed on the computed bits,
        // so it also runs with Event Gates off. A flip on netty runs at the next task, tick or frame, whichever is first.
        // Note: GateState.onTruthChange is not exposed in EventsCore.kt; drainArea() runs on TickEvent.End and RenderExtractEvent.
        GateState.onOpened {
            if (mc.isSameThread) drainArea() else mc.execute(drainTask)
        }
    }

    private const val AREA_BITS = GateState.DUNGEON or GateState.CLEAR or GateState.BOSS
    // area bits the found set was last scanned for (client thread)
    private var seenArea = 0L
    private val drainTask = Runnable { drainArea() }

    private fun drainArea() {
        val a = GateState.computed and AREA_BITS
        if (a == seenArea) return
        seenArea = a
        if (this !in EventBus.activeSubscribers) return
        Shadow.areaDrains++
        if (a and GateState.DUNGEON == 0L) reset() else rescan()
    }

    object Shadow {
        // the old 5-tick full rescan, counting entities it adds that events missed
        @JvmField @Volatile var on = false
        @JvmField var rescans = 0L
        @JvmField var mismatches = 0L
        @JvmField var gateRescans = 0L
        @JvmField var areaDrains = 0L
    }

    private fun rescan() {
        if (!active()) return
        Shadow.gateRescans++
        rescanning = true
        try { mc.level?.entitiesForRendering()?.forEach(::consider) } finally { rescanning = false }
    }

    private fun shadowRescan() {
        Shadow.rescans++
        val before = found.size + pending.size + claimedTags.size
        rescanning = true
        try { mc.level?.entitiesForRendering()?.forEach(::consider) } finally { rescanning = false }
        val after = found.size + pending.size + claimedTags.size
        if (after != before) {
            Shadow.mismatches++
            if (Shadow.mismatches <= 20) com.engineerclient.EngineerClient.logger.warn("[TickWave][HighlightShadow] rescan changed state {} -> {} (event missed)", before, after)
        }
    }

    // scratch box (render thread), no AABB allocation
    private var x0 = 0.0; private var y0 = 0.0; private var z0 = 0.0
    private var x1 = 0.0; private var y1 = 0.0; private var z1 = 0.0

    private fun put(filled: Boolean, outlined: Boolean, fill: Int, line: Int, width: Float) {
        if (filled && (fill ushr 24) != 0) {
            val v = BoxBatch.V_DEPTH or (if ((fill ushr 24) == 255) BoxBatch.V_OPAQUE else 0)
            batch.addItem(v, x0, y0, z0, x1, y1, z1, fill, 1f)
        }
        if (outlined) batch.outline(x0, y0, z0, x1, y1, z1, line, width, depth = true)
    }

    // = renderBoundingBox: bounding box moved to the interpolated position
    private fun renderBox(e: Entity) {
        val b = e.boundingBox
        val pt = mc.deltaTracker.getGameTimeDeltaPartialTick(true).toDouble()
        val dx = (e.xo + (e.x - e.xo) * pt) - e.x
        val dy = (e.yo + (e.y - e.yo) * pt) - e.y
        val dz = (e.zo + (e.z - e.zo) * pt) - e.z
        x0 = b.minX + dx; y0 = b.minY + dy; z0 = b.minZ + dz
        x1 = b.maxX + dx; y1 = b.maxY + dy; z1 = b.maxZ + dz
    }

    // = AABB.inflate incl. its constructor's min/max normalisation (a negative inflate can cross)
    private fun inflate(x: Double, y: Double, z: Double) {
        val a = x0 - x; val b = y0 - y; val c = z0 - z; val d = x1 + x; val e = y1 + y; val f = z1 + z
        x0 = minOf(a, d); y0 = minOf(b, e); z0 = minOf(c, f); x1 = maxOf(a, d); y1 = maxOf(b, e); z1 = maxOf(c, f)
    }

    private fun boxedTag(entity: Entity): Boolean {
        if (entity !is ArmorStand || claimedTags.isEmpty()) return false
        val kind = claimedTags.get(entity.id) ?: return false
        return colours[kind.ordinal].on.value
    }

    @JvmStatic fun isMobHighlightEnabled(): Boolean = mobHighlight.value
    @JvmStatic fun tagsModeOrdinal(): Int = tags.value.ordinal
    @JvmStatic fun hidesTag(entity: Entity): Boolean = tags.value == Tags.HIDDEN && boxedTag(entity)

    // Health = tag's last word: "✯ Zombie Lord 1.2M❤".
    private val healths = NameMemo { name ->
        val parts = ArrayList<Pair<TextStyle, String>>()
        name.visit({ style, text -> parts += style to text; java.util.Optional.empty<Unit>() }, TextStyle.EMPTY)
        val full = parts.joinToString("") { it.second }.trimEnd()
        val cut = full.lastIndexOf(' ') + 1
        if (cut == 0 || ('❤' !in full && '\uE010' !in full)) return@NameMemo name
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
        // leaving the dungeon area with tags still loaded: each one's name / hide inputs change (Health Only, Hidden)
        mc.level?.let { level -> claimedTags.keys.forEach { id -> level.getEntity(id)?.let(io.github.aeterna.RenderStateCache::onEcTagInputsChanged) } }
        found.clear(); claimedTags.clear(); retiredTags.clear(); pending.clear(); tagOf.clear(); seeded.clear(); missed.clear()
        seenArea = 0L
        MobSpawnSpots.clear()
    }
}
