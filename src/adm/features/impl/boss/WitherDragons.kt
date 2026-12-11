package com.adm.features.impl.boss

import com.adm.utils.ServerUtils
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.*
import com.adm.events.core.GateState
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.events.core.onSend
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.render.drawBeaconBeam
import com.adm.utils.render.drawText
import com.engineerclient.render.overlay.BoxBatchKeys
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import com.adm.utils.render.textDim
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.M7Phases
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.item.BowItem
import java.util.concurrent.CopyOnWriteArrayList

object WitherDragons : Module(
    name = "Wither Dragons",
    description = "Tools for managing M7 dragons timers, boxes, priority, health and alerts."
) {
    private val dragonTimerDropDown by DropdownSetting("Dragon Timer Dropdown", desc = "Spawn timers under the statues and on screen.", label = "Spawn Timer")
    private val dragonTimer by BooleanSetting("Dragon Timer", true, desc = "A spawn timer under each statue, separate from the HUD timer.").withDependency { dragonTimerDropDown }
    private val displayStyle by SelectorSetting("Display Style", DisplayStyle.DEFAULT, desc = "Blade shows each spawning dragon's seconds in its colour.").withDependency { (dragonTimer || hud.enabled) && dragonTimerDropDown }
    private val dragonTimerStyle by SelectorSetting("Timer Style", TimerStyle.MILLISECONDS, desc = "The style of the dragon timer.").withDependency { (dragonTimer || hud.enabled) && dragonTimerDropDown && displayStyle == DisplayStyle.DEFAULT }
    private val showSymbol by BooleanSetting("Timer Symbol", true, desc = "Displays a symbol for the timer.").withDependency { (dragonTimer || hud.enabled) && dragonTimerDropDown && displayStyle == DisplayStyle.DEFAULT }
    private val hud: com.adm.clickgui.settings.impl.HudElement by HUD("Dragon Timer HUD", "An on-screen spawn timer, separate from the statue timer.") { example ->
        if (example) {
            val blade = displayStyle == DisplayStyle.BLADE
            val a = textDim(if (blade) "§c3.25s" else "§cR: §a3250ms", 0, 0, Colors.WHITE)
            val b = textDim(if (blade) "§54.50s" else "§5P: §a4500ms", 0, 10, Colors.WHITE)
            return@HUD maxOf(a.first, b.first) to 19
        }
        val count = collectSpawning()
        var width = 0
        for (i in 0 until count) {
            val w = textDim(timerLabel(hudOrder[i]!!), 0, i * 10, Colors.WHITE).first
            if (w > width) width = w
        }
        if (count == 0) 0 to 0 else width to count * 10 - 1
    }.withStateHash { EngineerHudCache.serverTickWhile(anySpawning()) }.withDependency { dragonTimerDropDown }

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
    val damageBoard by BooleanSetting("Dragon Damage Leaderboard", false, desc = "When a dragon dies: the damage each EngineerClient player did to it, and everyone's arrows into it. A teammate without EngineerClient is shown only if they're the only one (~ = what's left of the dragon's health).").withDependency { dragonAlerts }

    private val lastBreathDropDown by DropdownSetting("Last Breath Dropdown", desc = "Times and aims Last Breath shots to be in your dragon as it spawns.", label = "Last Breath")
    private val lastBreath by BooleanSetting("Last Breath Release", false, desc = "Times and aims each Last Breath shot to be in your dragon as it spawns.").withDependency { lastBreathDropDown }
    private val lastBreathDing by BooleanSetting("Last Breath Ding", true, desc = "Dings at each Last Breath release: when the first shot can reach, then at every full draw.").withDependency { lastBreathDropDown && lastBreath }
    private val lastBreathBunch by BooleanSetting("Last Breath Aim Marker", true, desc = "Ring for a Last Breath shot released now to be in your dragon as it spawns: high early, flat late.").withDependency { lastBreathDropDown && lastBreath }
    private val lastBreathColor by ColorSetting("Last Breath Marker Color", Colors.MINECRAFT_GREEN, true, desc = "Colour of the Last Breath ring.").withDependency { lastBreathDropDown && lastBreath && lastBreathBunch }
    private val lbStands by BooleanSetting("LB Stand Waypoints", false, desc = "A beam in each spawning or alive dragon's colour where to stand for Last Breath.").withDependency { lastBreathDropDown }
    private val lbStandHeight by NumberSetting("LB Stand Beam Height", 17, 1..64, 1, desc = "How high the stand beams reach.").withDependency { lastBreathDropDown && lbStands }
    private val lastBreathHud by HUD("Last Breath Status", "One line: your dragon, ticks to the first shot, then draw or release and arrows per shot.") { example ->
        if (example) return@HUD textDim("§cRed §ffirst shot in §e25t", 0, 0, Colors.WHITE)
        if (!lastBreath) return@HUD 0 to 0
        LastBreathRelease.hudText()?.let { textDim(it, 0, 0, Colors.WHITE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.anyTickWhile(lastBreath && LastBreathRelease.aiming) }.withDependency { lastBreathDropDown && lastBreath }
    private val lastBreathCountdown by HUD("Last Breath Countdown", "Big tick count: to the first Last Breath shot, then to each full draw, ping included.", true, 400, 280, 3f) { example ->
        if (example) return@HUD textDim("§e25t", 0, 0, Colors.WHITE)
        if (!lastBreath) return@HUD 0 to 0
        LastBreathRelease.countdownText()?.let { textDim(it, 0, 0, Colors.WHITE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.anyTickWhile(lastBreath && LastBreathRelease.aiming) }.withDependency { lastBreathDropDown && lastBreath }

    private val stackDropDown by DropdownSetting("Terminator Dropdown", desc = "Where to aim your Terminator at your dragon, and when to run at it so your arrows land together on its spawn.", label = "Terminator")
    private val aimTarget by BooleanSetting("Terminator Aim Target", true, desc = "Ring where every arrow of a shot crosses your dragon's spawn box, nearest where you'll aim once it starts moving; ahead of it once alive. Hidden while the Last Breath ring shows.").withDependency { stackDropDown }
    private val aimColor by ColorSetting("Terminator Aim Color", Colors.MINECRAFT_LIGHT_PURPLE, true, desc = "Colour of the Terminator ring.").withDependency { stackDropDown && aimTarget }
    private val arrowStack by BooleanSetting("Arrow Stack Timer", false, desc = "Counts down to when to start running at your dragon so your Terminator arrows land together on its spawn.").withDependency { stackDropDown }
    private val stackDing by BooleanSetting("Run Ding", true, desc = "Dings when to start running, and in Solo when to release the Last Breath first.").withDependency { stackDropDown && arrowStack }
    private val stackSolo by BooleanSetting("Solo Last Breath", false, desc = "Arrow Stack for a solo: one Last Breath release first, then run with the Terminator.").withDependency { stackDropDown && arrowStack }
    private val stackLabel by BooleanSetting("Arrow Stack Label", true, desc = "Shows RUN or LB before the countdown.").withDependency { stackDropDown && arrowStack }
    private val stackHud by HUD("Arrow Stack Countdown", "Seconds and ticks to start running, and to the Solo Last Breath release, ping included.", true, 400, 300, 3f) { example ->
        if (example) return@HUD textDim(if (stackLabel) "§eRUN 0.65 §713t" else "§e0.65 §713t", 0, 0, Colors.WHITE)
        if (!arrowStack) return@HUD 0 to 0
        ArrowStack.countdownText(stackLabel)?.let { textDim(it, 0, 0, Colors.WHITE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.anyTickWhile(arrowStack && ArrowStack.active) }.withDependency { stackDropDown && arrowStack }

    // spawn packets + server ticks: netty thread; deaths: client thread
    val spawnOrder: MutableList<WitherDragonsEnum> = CopyOnWriteArrayList()
    val priorityDragon: WitherDragonsEnum? get() = spawnOrder.firstOrNull()
    var currentTick = 0L
    // Hypixel starts one extra spawn as boss dies; never arrives
    @Volatile var runOver = false

    val dragonPBs = PersonalBest(this, "DragonPBs")

    // retained spawn boxes: change only when a dragon dies/respawns (state) or its colour changes
    private val boxesLayer = OverlayLayer(OverlayOwner.WITHER_DRAGONS, "spawnBoxes")
    private val tracerLayer = OverlayTracer(OverlayOwner.WITHER_DRAGONS, "tracer")

    init {
        // Gates (GateState): every handler below but TickEvent.ServerClient returns unless getF7Phase() == P5, so they sit off the
        // bus outside the F7 boss (F7), and tick/render outside P5 itself (positional, exact at dispatch start).
        onReceive<ClientboundLevelParticlesPacket>(gate = GateState.F7) {
            if (DungeonUtils.getF7Phase() == M7Phases.P5) handleSpawnPacket(this)
        }

        // Hypixel hit ding sent only to shooter
        onReceive<ClientboundSoundPacket>(gate = GateState.F7) {
            if (arrowHits && sound.value() == SoundEvents.ARROW_HIT_PLAYER && DungeonUtils.getF7Phase() == M7Phases.P5) mc.execute(countHit)
        }

        on<EntityEvent.SetItemSlot>(gate = GateState.F7) {
            if (DungeonUtils.getF7Phase() == M7Phases.P5) DragonCheck.dragonSprayed(this)
        }

        on<EntityEvent.Add>(gate = GateState.F7) {
            if (DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            if (entity.type == EntityTypes.ENDER_DRAGON) DragonCheck.dragonSpawn(this)
            else DragonArrowHits.add(entity)
        }

        on<EntityEvent.Remove>(gate = GateState.F7) {
            if (DungeonUtils.getF7Phase() == M7Phases.P5) DragonArrowHits.remove(entity)
        }

        onSend<ServerboundAttackPacket>(gate = GateState.F7) {
            if (DungeonUtils.getF7Phase() == M7Phases.P5) DragonDamage.attacked(entityId)
        }

        on<TickEvent.End>(gate = GateState.F7_P5) {
            if (DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            DragonArrowHits.tick()
            DragonDamage.tick()
        }

        on<EntityEvent.SetData>(gate = GateState.F7) {
            if (DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            DragonCheck.dragonUpdate(this)
        }

        on<BlockUpdateEvent>(gate = GateState.F7) {
            if (DungeonUtils.getF7Phase() == M7Phases.P5 && updated.isAir)
                WitherDragonsEnum.entries.find { it.statuePos == pos }?.setDead(false)
        }

        on<TickEvent.ServerClient> {
            WitherDragonsEnum.entries.forEach {
                if (it.timeToSpawn > 0) it.timeToSpawn--
                else if (it.state == WitherDragonState.SPAWNING) it.setAlive(null)
            }
            currentTick++
            if (lastBreath) LastBreathRelease.tick(lastBreathDing)
            if (arrowStack || aimTarget) stackTick.run()
        }

        on<RenderExtractEvent>(gate = GateState.F7_P5) {
            if (DungeonUtils.getF7Phase() == M7Phases.P5) {
                drawDragons()
                if (lastBreath && lastBreathBunch) LastBreathRelease.render(this, lastBreathColor)
                if (aimTarget && !(lastBreath && LastBreathRelease.aiming)) ArrowStack.render(this, aimColor)
            }
        }

        on<MessageEvent.Chat>(gate = GateState.F7, chat = com.adm.events.core.ChatKeys.contains("☠ Defeated ")) {
            if (runOver || DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            val i = message.indexOf("☠ Defeated ")
            if (i < 0 || i > 8) return@on
            runOver = true
            for (dragon in WitherDragonsEnum.entries) if (dragon.state == WitherDragonState.SPAWNING) {
                dragon.state = WitherDragonState.DEAD
                dragon.timeToSpawn = 0
                spawnOrder.remove(dragon)
            }
        }

        on<LevelEvent.Load> {
            runOver = false
            DragonCheck.clear()
            DragonArrowHits.clear()
            DragonDamage.clear()
            WitherDragonsEnum.reset()
        }
    }

    @JvmStatic
    fun tintOf(dragon: net.minecraft.world.entity.Entity): Int {
        if (!enabled || !dragonTint) return 0
        val uuid = dragon.uuid
        for (d in dragons) if (d.entityUUID == uuid) return d.color.rgba or (0xFF shl 24)
        return 0
    }

    private val dragons = WitherDragonsEnum.entries
    private val spawnCenters = Array(dragons.size) { dragons[it].spawnPos.center }
    private val labelKeys = IntArray(dragons.size) { -1 }
    private val labels = arrayOfNulls<String>(dragons.size)

    private fun RenderExtractEvent.drawDragons() {
        if (dragonHealth) for (label in DragonCheck.labels.values) {
            if (!label.dragon.isRemoved) drawText(label.text, label.dragon.renderPos, 5f, false)
        }

        var alive = 0L
        var colours = 0L
        for (i in dragons.indices) {
            val dragon = dragons[i]
            if (dragonTimer && dragon.timeToSpawn > 0)
                drawText(timerLabel(dragon), spawnCenters[i], if (displayStyle == DisplayStyle.BLADE) 8f else 5f, false)
            if (dragon.state == WitherDragonState.DEAD) continue
            alive = alive or (1L shl i)
            colours = BoxBatchKeys.mix(colours, dragon.color.rgba)
            if (lbStands) drawBeaconBeam(dragon.lbStand, dragon.color, lbStandHeight)
        }
        if (dragonBoxes && alive != 0L) boxesLayer.draw(this, OverlayKeys.versioned(OverlayKeys.L_DRAGONS, alive, colours)) { batch ->
            for (i in dragons.indices) {
                val dragon = dragons[i]
                if (dragon.state != WitherDragonState.DEAD) batch.outline(dragon.aabbDimensions, dragon.color, depth = true)
            }
        }

        if (!dragonTracers || mc.player == null) return
        val target = myDragon() ?: return
        tracerLayer.draw(this, spawnCenters[target.ordinal], target.color, true)
    }

    private val stackTick = Runnable { ArrowStack.tick(arrowStack, stackDing, stackSolo) }

    // ding plays at shooter not dragon -> credit alive dragon nearest aim
    private val countHit = Runnable {
        val player = mc.player ?: return@Runnable
        if (player.mainHandItem.item !is BowItem) return@Runnable
        val look = player.lookAngle
        var best: WitherDragonsEnum? = null
        var bestCos = -2.0
        for (d in WitherDragonsEnum.entries) {
            if (d.state != WitherDragonState.ALIVE) continue
            val entity = d.entityUUID?.let { mc.level?.getEntity(it) }
            val dx = (entity?.x ?: (d.spawnPos.x + 0.5)) - player.x
            val dy = (entity?.y ?: d.spawnPos.y.toDouble()) - player.eyeY
            val dz = (entity?.z ?: (d.spawnPos.z + 0.5)) - player.z
            val len = Math.sqrt(dx * dx + dy * dy + dz * dz).takeIf { it > 0.0 } ?: continue
            val cos = (dx * look.x + dy * look.y + dz * look.z) / len
            if (cos > bestCos) { bestCos = cos; best = d }
        }
        best?.let { it.arrowHits++ }
    }

    private fun takesLater(): Boolean {
        if (!split) return false
        val clazz = DungeonUtils.currentDungeonPlayer.clazz
        return clazz != DungeonClass.EMPTY && splitClasses.contains(clazz.name, ignoreCase = true)
    }

    fun myDragon(): WitherDragonsEnum? {
        var first: WitherDragonsEnum? = null
        for (i in spawnOrder.indices) {
            val d = spawnOrder.getOrNull(i) ?: break
            if (d.state != WitherDragonState.SPAWNING) continue
            if (first == null) first = d else return if (takesLater()) d else first
        }
        return first
    }

    private fun timerLabel(dragon: WitherDragonsEnum): String {
        val ticks = (dragon.timeToSpawn - ServerUtils.pingTicks).coerceAtLeast(0)
        val key = (ticks shl 4) or (displayStyle.ordinal shl 3) or (dragonTimerStyle.ordinal shl 1) or (if (showSymbol) 1 else 0)
        val i = dragon.ordinal
        if (labelKeys[i] != key || labels[i] == null) {
            labelKeys[i] = key
            labels[i] =
                if (displayStyle == DisplayStyle.BLADE) "§${dragon.colorCode}${(ticks / 20f).toFixed(2)}s"
                else "§${dragon.colorCode}${dragon.name.first()}: ${timerText(ticks)}"
        }
        return labels[i]!!
    }

    private fun timerText(ticks: Int): String {
        val colour = if (ticks <= 20) "§c" else if (ticks <= 60) "§e" else "§a"
        return when (dragonTimerStyle) {
            TimerStyle.MILLISECONDS -> "$colour${ticks * 50}${if (showSymbol) "ms" else ""}"
            TimerStyle.SECONDS -> "$colour${(ticks / 20f).toFixed(1)}${if (showSymbol) "s" else ""}"
            TimerStyle.TICKS -> "$colour$ticks${if (showSymbol) "t" else ""}"
        }
    }

    enum class TimerStyle { MILLISECONDS, SECONDS, TICKS }

    enum class DisplayStyle { DEFAULT, BLADE }

    private val hudOrder = arrayOfNulls<WitherDragonsEnum>(dragons.size)

    private fun anySpawning(): Boolean {
        for (i in dragons.indices) if (dragons[i].timeToSpawn > 0 && dragons[i].state == WitherDragonState.SPAWNING) return true
        return false
    }

    private fun collectSpawning(): Int {
        var count = 0
        for (dragon in dragons) {
            if (dragon.timeToSpawn <= 0 || dragon.state != WitherDragonState.SPAWNING) continue
            var j = count++
            while (j > 0 && hudOrder[j - 1]!!.timeToSpawn > dragon.timeToSpawn) {
                hudOrder[j] = hudOrder[j - 1]
                j--
            }
            hudOrder[j] = dragon
        }
        return count
    }

    fun nextSpawnTicks(): Int {
        if (!enabled || DungeonUtils.getF7Phase() != M7Phases.P5) return -1
        var best = -1
        for (dragon in dragons)
            if (dragon.state == WitherDragonState.SPAWNING && dragon.timeToSpawn > 0 && (best < 0 || dragon.timeToSpawn < best)) best = dragon.timeToSpawn
        return best
    }
}
