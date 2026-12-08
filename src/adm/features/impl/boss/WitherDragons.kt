package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.*
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.*
import net.minecraft.world.entity.boss.enderdragon.EnderDragon
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.item.*
import net.minecraft.world.phys.AABB
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.*

interface DragonTintState { fun `ec$tint`(): Int; fun `ec$setTint`(tint: Int) }
enum class WitherDragonState { SPAWNING, ALIVE, DEAD }

enum class WitherDragonsEnum(
    val spawnPos: BlockPos, val statuePos: BlockPos, val aabbDimensions: AABB,
    val colorCode: Char, val color: Color, val xRange: ClosedFloatingPointRange<Double>, val zRange: ClosedFloatingPointRange<Double>,
    var timeToSpawn: Int = 100, var state: WitherDragonState = WitherDragonState.DEAD, var timesSpawned: Int = 0,
    var entityUUID: UUID? = null, var isSprayed: Boolean = false, var spawnedTime: Long = 0
) {
    Red(BlockPos(27, 14, 59), BlockPos(32, 22, 59), AABB(14.5, 13.0, 45.5, 39.5, 28.0, 70.5), 'c', Colors.MINECRAFT_RED, 24.0..30.0, 56.0..62.0),
    Orange(BlockPos(85, 14, 56), BlockPos(80, 23, 56), AABB(72.0, 8.0, 47.0, 102.0, 28.0, 77.0), '6', Colors.MINECRAFT_GOLD, 82.0..88.0, 53.0..59.0),
    Green(BlockPos(27, 14, 94), BlockPos(32, 23, 94), AABB(7.0, 8.0, 80.0, 37.0, 28.0, 110.0), 'a', Colors.MINECRAFT_GREEN, 23.0..29.0, 91.0..97.0),
    Blue(BlockPos(84, 14, 94), BlockPos(79, 23, 94), AABB(71.5, 13.0, 82.5, 96.5, 26.0, 107.5), 'b', Colors.MINECRAFT_AQUA, 82.0..88.0, 91.0..97.0),
    Purple(BlockPos(56, 14, 125), BlockPos(56, 22, 120), AABB(45.5, 13.0, 113.5, 68.5, 23.0, 136.5), '5', Colors.MINECRAFT_DARK_PURPLE, 53.0..59.0, 122.0..128.0);

    var arrowHits = 0
    fun spawnsAt(x: Double, y: Double, z: Double) = abs(x - spawnPos.x) <= 1.5 && abs(z - spawnPos.z) <= 1.5 && y in (spawnPos.y - 1.0)..(spawnPos.y + 16.0)
    fun setAlive(entityUUID: UUID?) {
        if (entityUUID != null) this.entityUUID = entityUUID; if (state != WitherDragonState.SPAWNING) return
        state = WitherDragonState.ALIVE; timesSpawned++; spawnedTime = WitherDragons.currentTick; isSprayed = false; arrowHits = 0
        DragonArrowHits.spawned(this); if (WitherDragons.enabled && WitherDragons.sendSpawned) modMessage("§$colorCode$name §fdragon spawned §8(§7$timesSpawned§8)")
    }
    fun setDead(realTime: Boolean) {
        state = WitherDragonState.DEAD; entityUUID = null; WitherDragons.spawnOrder.remove(this)
        if (WitherDragons.enabled && realTime) {
            if (WitherDragons.sendTime) WitherDragons.dragonPBs.time(name, (WitherDragons.currentTick - spawnedTime) / 20f, "s§7!", "§$colorCode$name §7was alive for §6")
            if (WitherDragons.arrowHits) modMessage("§$colorCode$name §7took §e$arrowHits §7of your arrows.")
            if (WitherDragons.partyArrowHits) DragonArrowHits.report(this)
        }
    }
    companion object {
        fun reset(soft: Boolean = false) {
            entries.forEach { it.state = WitherDragonState.DEAD; if (soft) it.timesSpawned++ else { it.timeToSpawn = 0; it.timesSpawned = 0; it.entityUUID = null; it.isSprayed = false; it.spawnedTime = 0 } }
            WitherDragons.spawnOrder.clear()
        }
    }
}

fun handleSpawnPacket(p: ClientboundLevelParticlesPacket) {
    if (p.count != 20 || (p.y != 19.0 && p.y != 27.0) || p.particle.type != ParticleTypes.FLAME || p.xDist != 2f || p.yDist != 3f || p.zDist != 2f || p.xMaxSpeed != 0f || p.yMaxSpeed != 0f || p.zMaxSpeed != 0f || p.x % 1 != 0.0 || p.z % 1 != 0.0 || WitherDragons.runOver) return
    val d = WitherDragonsEnum.entries.find { it.state != WitherDragonState.SPAWNING && p.x in it.xRange && p.z in it.zRange } ?: return
    if (d.state == WitherDragonState.ALIVE) d.setDead(false); d.state = WitherDragonState.SPAWNING; d.timeToSpawn = 100; WitherDragons.spawnOrder.add(d)
    if (!WitherDragons.enabled || !WitherDragons.dragonTitle) return
    val high = if (p.y == 27.0) " §lHIGH" else ""; val mine = WitherDragons.myDragon()
    val second = mine != null && WitherDragons.split && WitherDragons.spawnOrder.count { it.state == WitherDragonState.SPAWNING } > 1
    mc.execute { alert(if (second) "§${mine!!.colorCode}${mine.name} is yours!$high" else "§${d.colorCode}${d.name} is spawning!$high", true) }
}

object DragonCheck {
    val dragonHealthMap = mutableMapOf<UUID, Pair<EnderDragon, Float>>(); const val SYNCED_HP = 1024f
    fun clear() = dragonHealthMap.clear()
    fun dragonUpdate(e: EntityEvent.SetData) {
        val d = e.entity as? EnderDragon ?: return; val hp = e.synchedDataValues.firstOrNull { it.id == 9 }?.value as? Float ?: return
        if (hp > SYNCED_HP) { dragonHealthMap[d.uuid] = Pair(d, hp); return }; if (hp != 0f) return
        if (dragonHealthMap.containsKey(d.uuid)) dragonHealthMap[d.uuid] = Pair(d, 0f)
        WitherDragonsEnum.entries.firstOrNull { it.entityUUID == d.uuid }?.let { if (it.state != WitherDragonState.DEAD) it.setDead(true) }
    }
    fun dragonSpawn(e: EntityEvent.Add) { val d = e.entity as? EnderDragon ?: return; if (WitherDragonsEnum.entries.none { it.entityUUID == d.uuid }) WitherDragonsEnum.entries.find { it.spawnsAt(d.x, d.y, d.z) }?.setAlive(d.uuid) }
    fun dragonSprayed(e: EntityEvent.SetItemSlot) {
        if (e.stack.item != Items.PACKED_ICE) return; val s = e.entity as? ArmorStand ?: return
        WitherDragonsEnum.entries.forEach { d ->
            val en = mc.level?.getEntity(d.entityUUID ?: return@forEach) as? EnderDragon ?: return@forEach
            if (!d.isSprayed && d.state == WitherDragonState.ALIVE && s.distanceTo(en) <= 8) {
                if (WitherDragons.sendSpray) modMessage("§${d.colorCode}${d.name} §fdragon was sprayed in §c${(WitherDragons.currentTick - d.spawnedTime).let { "$it §ftick${if (it > 1) "s" else ""}" }}.")
                d.isSprayed = true
            }
        }
    }
}

object DragonArrowHits {
    private class Track(val arrow: Entity, var owner: String?, var age: Int = 0)
    private val tracks = HashMap<Int, Track>(); private val hits = HashMap<WitherDragonsEnum, HashMap<String, Int>>()
    fun clear() { tracks.clear(); hits.clear() }
    fun add(e: Entity) { if (e is AbstractArrow) tracks[e.id] = Track(e, ownerNear(e)) }
    fun tick() { val it = tracks.values.iterator(); while (it.hasNext()) { val t = it.next(); t.age++; if (t.owner == null) t.owner = ownerOnLine(t.arrow); if (t.age > 200 || t.owner == null && t.age > 3) it.remove() } }
    fun remove(e: Entity) {
        val owner = tracks.remove(e.id)?.owner ?: return; val dx = e.x - e.xo; val dy = e.y - e.yo; val dz = e.z - e.zo
        if (dx * dx + dy * dy + dz * dz < 0.09) return; val lvl = mc.level ?: return
        for (d in WitherDragonsEnum.entries) {
            if (d.state != WitherDragonState.ALIVE) continue; val dr = d.entityUUID?.let { lvl.getEntity(it) } as? EnderDragon ?: continue
            if (abs(e.x - dr.x) <= 11.0 && abs(e.z - dr.z) <= 11.0 && e.y in (dr.y - 3.0)..(dr.y + 11.0)) { val m = hits.getOrPut(d) { HashMap() }; m[owner] = (m[owner] ?: 0) + 1; return }
        }
    }
    fun spawned(d: WitherDragonsEnum) = mc.execute { hits.remove(d) }
    fun report(d: WitherDragonsEnum) = mc.execute { hits.remove(d)?.let { m -> modMessage("§${d.colorCode}${d.name} §7arrows: ${m.entries.sortedByDescending { it.value }.joinToString("§7, ") { "§f${it.key} §e${it.value}" }}") } }
    private fun ownerNear(a: Entity): String? { var best: String? = null; var bd = 20.25; forEachTeammate { n, x, y, z -> val d = (a.x - x) * (a.x - x) + (a.y - y) * (a.y - y) + (a.z - z) * (a.z - z); if (d < bd) { bd = d; best = n } }; return best }
    private fun ownerOnLine(a: Entity): String? {
        val v = a.deltaMovement; val len = v.length().takeIf { it > 0.5 } ?: return null
        val ux = v.x / len; val uy = v.y / len; val uz = v.z / len; var best: String? = null; var bp = 2.25
        forEachTeammate { n, x, y, z ->
            val wx = x - a.x; val wy = y - a.y; val wz = z - a.z; val al = -(wx * ux + wy * uy + wz * uz)
            if (al in 0.0..16.0) { val px = wx + al * ux; val py = wy + al * uy; val pz = wz + al * uz; val p = px * px + py * py + pz * pz; if (p < bp) { bp = p; best = n } }
        }; return best
    }
    private inline fun forEachTeammate(f: (String, Double, Double, Double) -> Unit) {
        val lvl = mc.level ?: return; for (p in DungeonUtils.dungeonTeammates) { val e = p.entity ?: lvl.players().firstOrNull { it.gameProfile.name == p.name } ?: continue; f(p.name, e.x, e.y + e.eyeHeight - ArrowFlight.DROP, e.z) }
    }
}

object WitherDragons : Module(name = "Wither Dragons", description = "Tools for managing M7 dragons timers, boxes, priority, health and alerts.") {
    private val dragonTimerDropDown by DropdownSetting("Dragon Timer Dropdown", desc = "Spawn timers under the statues and on screen.", label = "Spawn Timer")
    private val dragonTimer by BooleanSetting("Dragon Timer", true, desc = "A spawn timer under each statue, separate from the HUD timer.").withDependency { dragonTimerDropDown }
    private val displayStyle by SelectorSetting("Display Style", DisplayStyle.DEFAULT, desc = "Blade shows each spawning dragon's seconds in its colour.").withDependency { (dragonTimer || hud.enabled) && dragonTimerDropDown }
    private val dragonTimerStyle by SelectorSetting("Timer Style", TimerStyle.MILLISECONDS, desc = "The style of the dragon timer.").withDependency { (dragonTimer || hud.enabled) && dragonTimerDropDown && displayStyle == DisplayStyle.DEFAULT }
    private val showSymbol by BooleanSetting("Timer Symbol", true, desc = "Displays a symbol for the timer.").withDependency { (dragonTimer || hud.enabled) && dragonTimerDropDown && displayStyle == DisplayStyle.DEFAULT }
    private val hud: HudElement by HUD("Dragon Timer HUD", "An on-screen spawn timer, separate from the statue timer.") { ex ->
        if (ex) { val b = displayStyle == DisplayStyle.BLADE; return@HUD maxOf(textDim(if (b) "§c3.25s" else "§cR: §a3250ms", 0, 0, Colors.WHITE).first, textDim(if (b) "§54.50s" else "§5P: §a4500ms", 0, 10, Colors.WHITE).first) to 19 }
        val count = collectSpawning(); var w = 0; for (i in 0 until count) w = maxOf(w, textDim(timerLabel(hudOrder[i]!!), 0, i * 10, Colors.WHITE).first)
        if (count == 0) 0 to 0 else w to count * 10 - 1
    }.withStateHash { EngineerHudCache.tickWhile(anySpawning()) }.withDependency { dragonTimerDropDown }

    private val dragonsDropDown by DropdownSetting("Dragons Dropdown", desc = "How the dragons and their spawn boxes are drawn.", label = "Dragons")
    private val dragonBoxes by BooleanSetting("Dragon Boxes", true, desc = "Displays boxes for where M7 dragons spawn.").withDependency { dragonsDropDown }
    private val dragonTint by BooleanSetting("Dragon Tint", false, desc = "Colours each dragon solid in its box's colour.").withDependency { dragonsDropDown }
    private val dragonHealth by BooleanSetting("Dragon Health", true, desc = "Displays the health of M7 dragons.").withDependency { dragonsDropDown }

    private val yourDragonDropDown by DropdownSetting("Your Dragon Dropdown", desc = "Which spawning dragon is yours, and a line to it.", label = "Your Dragon")
    val split by BooleanSetting("Split", false, desc = "With two dragons spawning, the later one is yours if your class is listed.").withDependency { yourDragonDropDown }
    private val splitClasses by StringSetting("Later Dragon Classes", "Healer", 64, desc = "Classes that take the later of two dragons, comma separated.", placeholder = "Healer").withDependency { yourDragonDropDown && split }
    private val dragonTracers by BooleanSetting("Target Tracer", true, desc = "A line to the box of your dragon while it spawns.").withDependency { yourDragonDropDown }

    private val dragonAlerts by DropdownSetting("Dragon Alerts Dropdown", desc = "Titles and chat messages for spawns, deaths, ice sprays and arrow hits.", label = "Alerts")
    val dragonTitle by BooleanSetting("Dragon Title", true, desc = "Displays a title for spawning dragons.").withDependency { dragonAlerts }
    val sendTime by BooleanSetting("Send Dragon Time Alive", true, desc = "Sends a message when a dragon dies with the time it was alive.").withDependency { dragonAlerts }
    val sendSpawned by BooleanSetting("Send Dragon Spawned", true, desc = "Sends a message when a dragon has spawned.").withDependency { dragonAlerts }
    val sendSpray by BooleanSetting("Send Ice Sprayed", true, desc = "Sends a message when a dragon has been ice sprayed.").withDependency { dragonAlerts }
    val arrowHits by BooleanSetting("My Arrow Hits", false, desc = "Your own bow hits on the dragon you aim at, added to its death message.").withDependency { dragonAlerts }
    val partyArrowHits by BooleanSetting("Party Arrow Hits", false, desc = "Every party member's arrows into each dragon, listed in chat when it dies.").withDependency { dragonAlerts }

    private val lastBreathDropDown by DropdownSetting("Last Breath Dropdown", desc = "Times and aims Last Breath shots to be in your dragon as it spawns.", label = "Last Breath")
    private val lastBreath by BooleanSetting("Last Breath Release", false, desc = "Times and aims each Last Breath shot to be in your dragon as it spawns.").withDependency { lastBreathDropDown }
    private val lastBreathDing by BooleanSetting("Last Breath Ding", true, desc = "Dings at each Last Breath release: when the first shot can reach, then at every full draw.").withDependency { lastBreathDropDown && lastBreath }
    private val lastBreathBunch by BooleanSetting("Last Breath Aim Marker", true, desc = "Ring for a Last Breath shot released now to be in your dragon as it spawns: high early, flat late.").withDependency { lastBreathDropDown && lastBreath }
    private val lastBreathColor by ColorSetting("Last Breath Marker Color", Colors.MINECRAFT_GREEN, true, desc = "Colour of the Last Breath ring.").withDependency { lastBreathDropDown && lastBreath && lastBreathBunch }
    private val lastBreathHud by HUD("Last Breath Status", "One line: your dragon, ticks to the first shot, then draw or release and arrows per shot.") { ex ->
        if (ex) textDim("§cRed §ffirst shot in §e25t", 0, 0, Colors.WHITE) else if (!lastBreath) 0 to 0 else LastBreathRelease.hudText()?.let { textDim(it, 0, 0, Colors.WHITE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.tickWhile(lastBreath && LastBreathRelease.aiming) }.withDependency { lastBreathDropDown && lastBreath }
    private val lastBreathCountdown by HUD("Last Breath Countdown", "Big tick count: to the first Last Breath shot, then to each full draw, ping included.", true, 400, 280, 3f) { ex ->
        if (ex) textDim("§e25t", 0, 0, Colors.WHITE) else if (!lastBreath) 0 to 0 else LastBreathRelease.countdownText()?.let { textDim(it, 0, 0, Colors.WHITE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.tickWhile(lastBreath && LastBreathRelease.aiming) }.withDependency { lastBreathDropDown && lastBreath }

    private val stackDropDown by DropdownSetting("Terminator Dropdown", desc = "Where to aim your Terminator at your dragon, and when to run at it so your arrows land together on its spawn.", label = "Terminator")
    private val aimTarget by BooleanSetting("Terminator Aim Target", true, desc = "Ring where every arrow of a shot crosses your dragon's spawn box, nearest where you'll aim once it starts moving; ahead of it once alive. Hidden while the Last Breath ring shows.").withDependency { stackDropDown }
    private val aimColor by ColorSetting("Terminator Aim Color", Colors.MINECRAFT_LIGHT_PURPLE, true, desc = "Colour of the Terminator ring.").withDependency { stackDropDown && aimTarget }
    private val arrowStack by BooleanSetting("Arrow Stack Timer", false, desc = "Counts down to when to start running at your dragon so your Terminator arrows land together on its spawn.").withDependency { stackDropDown }
    private val stackDing by BooleanSetting("Run Ding", true, desc = "Dings when to start running, and in Solo when to release the Last Breath first.").withDependency { stackDropDown && arrowStack }
    private val stackSolo by BooleanSetting("Solo Last Breath", false, desc = "Arrow Stack for a solo: one Last Breath release first, then run with the Terminator.").withDependency { stackDropDown && arrowStack }
    private val stackHud by HUD("Arrow Stack Countdown", "Seconds and ticks to start running, and to the Solo Last Breath release, ping included.", true, 400, 300, 3f) { ex ->
        if (ex) textDim("§eRUN 0.65 §713t", 0, 0, Colors.WHITE) else if (!arrowStack) 0 to 0 else ArrowStack.countdownText()?.let { textDim(it, 0, 0, Colors.WHITE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.tickWhile(arrowStack && ArrowStack.active) }.withDependency { stackDropDown && arrowStack }

    val spawnOrder: MutableList<WitherDragonsEnum> = CopyOnWriteArrayList(); val priorityDragon: WitherDragonsEnum? get() = spawnOrder.firstOrNull()
    var currentTick = 0L; @Volatile var runOver = false; val dragonPBs = PersonalBest(this, "DragonPBs")
    private val boxes = BoxBatch(); private val dragons = WitherDragonsEnum.entries; private val spawnCenters = Array(dragons.size) { dragons[it].spawnPos.center }
    private val labelKeys = IntArray(dragons.size) { -1 }; private val labels = arrayOfNulls<String>(dragons.size); private val hudOrder = arrayOfNulls<WitherDragonsEnum>(dragons.size)
    private val healthTexts = FormatCache(8) { healthText(it.toFloat()) }; private val stackTick = Runnable { ArrowStack.tick(arrowStack, stackDing, stackSolo) }
    private val countHit = Runnable {
        val p = mc.player ?: return@Runnable; if (p.mainHandItem.item !is BowItem) return@Runnable
        val look = p.lookAngle; var best: WitherDragonsEnum? = null; var bestCos = -2.0
        for (d in dragons) {
            if (d.state != WitherDragonState.ALIVE) continue; val e = d.entityUUID?.let { mc.level?.getEntity(it) }
            val dx = (e?.x ?: (d.spawnPos.x + 0.5)) - p.x; val dy = (e?.y ?: d.spawnPos.y.toDouble()) - p.eyeY; val dz = (e?.z ?: (d.spawnPos.z + 0.5)) - p.z
            val len = sqrt(dx * dx + dy * dy + dz * dz).takeIf { it > 0.0 } ?: continue; val cos = (dx * look.x + dy * look.y + dz * look.z) / len; if (cos > bestCos) { bestCos = cos; best = d }
        }; best?.let { it.arrowHits++ }
    }

    init {
        onReceive<ClientboundLevelParticlesPacket> { if (DungeonUtils.getF7Phase() == M7Phases.P5) handleSpawnPacket(this) }
        onReceive<ClientboundSoundPacket> { if (arrowHits && sound.value() == SoundEvents.ARROW_HIT_PLAYER && DungeonUtils.getF7Phase() == M7Phases.P5) mc.execute(countHit) }
        on<EntityEvent.SetItemSlot> { if (DungeonUtils.getF7Phase() == M7Phases.P5) DragonCheck.dragonSprayed(this) }
        on<EntityEvent.Add> { if (DungeonUtils.getF7Phase() == M7Phases.P5) if (entity.type == EntityTypes.ENDER_DRAGON) DragonCheck.dragonSpawn(this) else if (partyArrowHits) DragonArrowHits.add(entity) }
        on<EntityEvent.Remove> { if (partyArrowHits && DungeonUtils.getF7Phase() == M7Phases.P5) DragonArrowHits.remove(entity) }
        on<TickEvent.End> { if (partyArrowHits && DungeonUtils.getF7Phase() == M7Phases.P5) DragonArrowHits.tick() }
        on<EntityEvent.SetData> { if (DungeonUtils.getF7Phase() == M7Phases.P5) DragonCheck.dragonUpdate(this) }
        on<BlockUpdateEvent> { if (DungeonUtils.getF7Phase() == M7Phases.P5 && updated.isAir) dragons.find { it.statuePos == pos }?.setDead(false) }
        on<TickEvent.Server> {
            if (DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            dragons.forEach { if (it.timeToSpawn > 0) it.timeToSpawn-- else if (it.state == WitherDragonState.SPAWNING) it.setAlive(null) }; currentTick++
            if (lastBreath) { val d = lastBreathDing; mc.execute { LastBreathRelease.tick(d) } }
            if (arrowStack || aimTarget) mc.execute(stackTick)
        }
        on<RenderExtractEvent> {
            if (DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            if (dragonHealth) for ((dr, hp) in DragonCheck.dragonHealthMap.values) if (hp > 0 && !dr.isRemoved) drawText(healthTexts(hp.toDouble()), dr.renderPos, 5f, false)
            boxes.clear(); for (i in dragons.indices) { val d = dragons[i]; if (dragonTimer && d.timeToSpawn > 0) drawText(timerLabel(d), spawnCenters[i], if (displayStyle == DisplayStyle.BLADE) 8f else 5f, false); if (dragonBoxes && d.state != WitherDragonState.DEAD) boxes.outline(d.aabbDimensions, d.color, depth = true) }
            drawBoxes(boxes)
            if (dragonTracers && mc.player != null) myDragon()?.let { drawTracer(spawnCenters[it.ordinal], it.color, true) }
            if (lastBreath && lastBreathBunch) LastBreathRelease.render(this, lastBreathColor)
            if (aimTarget && !(lastBreath && LastBreathRelease.aiming)) ArrowStack.render(this, aimColor)
        }
        on<MessageEvent.Chat> {
            if (runOver || DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            val i = message.indexOf("☠ Defeated "); if (i !in 0..8) return@on; runOver = true
            for (d in dragons) if (d.state == WitherDragonState.SPAWNING) { d.state = WitherDragonState.DEAD; d.timeToSpawn = 0; spawnOrder.remove(d) }
        }
        on<LevelEvent.Load> { runOver = false; DragonCheck.clear(); DragonArrowHits.clear(); WitherDragonsEnum.reset() }
    }

    @JvmStatic fun tintOf(dragon: Entity): Int { if (!enabled || !dragonTint) return 0; val u = dragon.uuid; for (d in dragons) if (d.entityUUID == u) return d.color.rgba or (0xFF shl 24); return 0 }
    fun myDragon(): WitherDragonsEnum? {
        var first: WitherDragonsEnum? = null; val later = split && DungeonUtils.currentDungeonPlayer.clazz.let { it != DungeonClass.EMPTY && splitClasses.contains(it.name, true) }
        for (i in spawnOrder.indices) { val d = spawnOrder.getOrNull(i) ?: break; if (d.state == WitherDragonState.SPAWNING) if (first == null) first = d else return if (later) d else first }; return first
    }
    private fun timerLabel(d: WitherDragonsEnum): String {
        val ticks = (d.timeToSpawn - ServerUtils.pingTicks).coerceAtLeast(0); val key = (ticks shl 4) or (displayStyle.ordinal shl 3) or (dragonTimerStyle.ordinal shl 1) or (if (showSymbol) 1 else 0); val i = d.ordinal
        if (labelKeys[i] != key || labels[i] == null) {
            labelKeys[i] = key; val c = if (ticks <= 20) "§c" else if (ticks <= 60) "§e" else "§a"
            val sym = if (showSymbol) when (dragonTimerStyle) { TimerStyle.MILLISECONDS -> "ms"; TimerStyle.SECONDS -> "s"; TimerStyle.TICKS -> "t" } else ""
            val txt = when (dragonTimerStyle) { TimerStyle.MILLISECONDS -> "${ticks * 50}"; TimerStyle.SECONDS -> (ticks / 20f).toFixed(1); TimerStyle.TICKS -> "$ticks" }
            labels[i] = if (displayStyle == DisplayStyle.BLADE) "§${d.colorCode}${(ticks / 20f).toFixed(2)}s" else "§${d.colorCode}${d.name.first()}: $c$txt$sym"
        }
        return labels[i]!!
    }
    private fun anySpawning() = dragons.any { it.timeToSpawn > 0 && it.state == WitherDragonState.SPAWNING }
    private fun collectSpawning(): Int { var count = 0; for (d in dragons) if (d.timeToSpawn > 0 && d.state == WitherDragonState.SPAWNING) { var j = count++; while (j > 0 && hudOrder[j - 1]!!.timeToSpawn > d.timeToSpawn) { hudOrder[j] = hudOrder[j - 1]; j-- }; hudOrder[j] = d }; return count }
    fun nextSpawnTicks(): Int { if (!enabled || DungeonUtils.getF7Phase() != M7Phases.P5) return -1; var best = -1; for (d in dragons) if (d.state == WitherDragonState.SPAWNING && d.timeToSpawn > 0 && (best < 0 || d.timeToSpawn < best)) best = d.timeToSpawn; return best }
    private fun healthText(hp: Float): String { val c = when { hp >= 750_000_000 -> "§a"; hp >= 500_000_000 -> "§e"; hp >= 250_000_000 -> "§6"; else -> "§c" }; return when { hp >= 1_000_000_000 -> "$c${(hp / 1e9).toFixed(1)}b"; hp >= 1_000_000 -> "$c${(hp / 1e6).toFixed(1)}m"; hp >= 1_000 -> "$c${(hp / 1e3).toFixed(1)}k"; else -> "$c${hp.toInt()}" } }
    enum class TimerStyle { MILLISECONDS, SECONDS, TICKS }; enum class DisplayStyle { DEFAULT, BLADE }
}
