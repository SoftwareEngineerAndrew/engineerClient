package com.engineerclient.dungeon

import adm.ec.utils.ServerUtils
import com.engineerclient.EngineerClient
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.practice.LeapHighlightLook
import com.engineerclient.practice.LeapTeammates
import com.engineerclient.terminals.P3Terminals
import adm.ec.settings.impl.BooleanSetting
import adm.ec.events.BlockInteractEvent
import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.SetSlotEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.FormatCache
import adm.ec.utils.PersonalBest
import adm.ec.utils.equalsOneOf
import adm.ec.utils.itemId
import adm.ec.utils.Color.Companion.withAlpha
import adm.ec.utils.render.drawCustomBeacon
import adm.ec.utils.render.textDim
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.Floor
import adm.ec.skyblock.M7Phases
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.Locale
import kotlin.math.hypot

/**
 * Pure server-tick arithmetic for P5 Relics (isolated from Minecraft/Module init so unit tests can load it headlessly).
 */
internal object RelicTiming {
    const val THROES_TO_RELICS = 60

    fun computeSpawnTick(throesTick: Int, leadTicks: Int = THROES_TO_RELICS): Int = throesTick + leadTicks

    fun spawnTicksRemaining(spawnTick: Int, currentServerTick: Int): Int =
        if (spawnTick < 0) 0 else (spawnTick - currentServerTick).coerceAtLeast(0)

    fun elapsedServerTicks(startTick: Int, currentServerTick: Int): Int =
        if (startTick < 0) -1 else (currentServerTick - startTick).coerceAtLeast(0)
}

object Relics : Module(
    name = "Relics",
    category = Category.BOSS,
    description = "P5 relics: correct cauldron beacon and highlight, wrong cauldron click block, place times, PBs and a leap highlight.",
    key = null,
) {
    private val relicBeacon by BooleanSetting("Relic Beacon", true, desc = "Draws a beacon at your relic's cauldron.")
    private val cauldronHighlight by BooleanSetting("Cauldron Highlight", true, desc = "Boxes your relic's cauldron, seen through walls.")
    private val cauldronTracer by BooleanSetting("Cauldron Tracer", false, desc = "Draws a line to your relic's cauldron.")
    private val spawnHud by HUD("Relic Spawn HUD", "Time until the relics appear, from Necron's death throes.") { example ->
        if (example) return@HUD textDim(if (adm.ec.features.impl.render.ClickGUIModule.timerPrefixes && spawnPrefix) "§dRelics: §a2.95s" else "§a2.95s", 0, 0, Colors.WHITE)
        val t = spawnIn
        if (!enabled || t <= 0) 0 to 0 else textDim((if (adm.ec.features.impl.render.ClickGUIModule.timerPrefixes && spawnPrefix) spawnTexts else bareSpawnTexts)(t.toDouble()), 0, 0, Colors.WHITE)
    }.withStateHash { EngineerHudCache.serverTickWhile(spawnIn > 0) }
    private val spawnPrefix by BooleanSetting("Relic Spawn Prefix", true, desc = "\"Relics:\" in front of the spawn time.")
    private val blockWrong by BooleanSetting("Block Wrong Cauldron", true, desc = "Right clicks on a cauldron that isn't your relic's do nothing.")
    private val allTimes by BooleanSetting("All Relic Times", true, desc = "Once all five relics are in, says in chat when each was placed.")
    private val leapHighlight by BooleanSetting("Relic Leap Highlight", true, desc = "Before P5, where the teammate below Necron's platform is in the leap menu.")
    private val look = LeapHighlightLook(this, "Relic Leap Look", { leapHighlight }, "someone is below Necron's platform",
        "Shows the highlight now, top right, as if someone were below Necron's platform. Turn it off after.",
        Color(170, 0, 255, 121 / 255f))

    private val relicPBs = PersonalBest(this, "Relics")

    private enum class Relic(val id: String, val colorCode: Char, val color: Color, val cauldron: BlockPos) {
        Green("GREEN_KING_RELIC", 'a', Colors.MINECRAFT_GREEN, BlockPos(49, 7, 44)),
        Red("RED_KING_RELIC", 'c', Colors.MINECRAFT_RED, BlockPos(51, 7, 42)),
        Purple("PURPLE_KING_RELIC", '5', Colors.MINECRAFT_DARK_PURPLE, BlockPos(54, 7, 41)),
        Orange("ORANGE_KING_RELIC", '6', Colors.MINECRAFT_GOLD, BlockPos(57, 7, 42)),
        Blue("BLUE_KING_RELIC", 'b', Colors.MINECRAFT_BLUE, BlockPos(59, 7, 44));

        val box = AABB(cauldron)
        val fill = color.withAlpha(0.3f)
    }

    private val PICKED = Regex("^(.+) picked the Corrupted (Red|Purple|Orange|Green|Blue) Relic!$")
    private val RELIC_BOX = AABB(51.5, 3.0, 73.5, 57.5, 8.0, 79.5)

    private var currentRelic: Relic? = null
    // retained cauldron box + tracer (World Overlays): key = which relic (its box and colours are fixed per relic)
    private val cauldronLayer = OverlayLayer(OverlayOwner.RELICS, "cauldron")
    private val cauldronTracerLayer = OverlayTracer(OverlayOwner.RELICS, "cauldronTracer")
    private var relicPlaceStartTick = -1
    private var relicPlaceTick = -1
    private var p5At = -1
    private val p5Ticks get() = RelicTiming.elapsedServerTicks(p5At, ServerUtils.clientServerTick.toInt())
    private val placed = HashMap<Relic, Int>()
    private var sent = false
    private val inBoxSince = LinkedHashMap<String, Long>()
    // Server ticks stamped from Necron's first death-throes sound (S + 60); -1 = none armed yet this run.
    private var throesTick = -1
    private var spawnTick = -1
    @Volatile private var throesQueued = false
    private var reportedSpawnsMask = 0
    private val spawnIn: Int get() = RelicTiming.spawnTicksRemaining(spawnTick, ServerUtils.clientServerTick.toInt())
    private val spawnTexts = FormatCache(4) { "§dRelics: §a${String.format(Locale.ROOT, "%.2f", it / 20.0)}s" }
    private val bareSpawnTexts = FormatCache(4) { "§a${String.format(Locale.ROOT, "%.2f", it / 20.0)}s" }

    private fun relicAt(pos: BlockPos) = Relic.entries.firstOrNull { pos.x == it.cauldron.x && pos.z == it.cauldron.z && (pos.y == 7 || pos.y == 6) }

    private val RELICS = Relic.values()
    private const val THROES_MAX_Y = 100.0

    private fun nearOpenCauldron(x: Double, z: Double): Boolean {
        for (r in RELICS) if (r !in placed && hypot(x - r.cauldron.x - 0.5, z - r.cauldron.z - 0.5) < 1.5) return true
        return false
    }

    private fun reset() {
        currentRelic = null; relicPlaceStartTick = -1; relicPlaceTick = -1; p5At = -1; placed.clear(); sent = false; inBoxSince.clear()
        throesTick = -1; spawnTick = -1; throesQueued = false; reportedSpawnsMask = 0
    }

    private fun acceptThroes(tick: Int, src: String) {
        if (spawnTick >= 0 || DungeonUtils.floor != Floor.M7 || !DungeonUtils.inBoss) return
        throesTick = tick
        spawnTick = RelicTiming.computeSpawnTick(tick)
        EngineerClient.logger.info("[RELICS][THROES] S={} spawnTick={} src={}", tick, spawnTick, src)
    }

    @JvmStatic
    fun onSound(packet: ClientboundSoundPacket) {
        if (spawnTick >= 0 || !enabled) return
        if (packet.volume != 15f || packet.pitch != 1f || packet.y > THROES_MAX_Y || packet.sound.value() != SoundEvents.WITHER_HURT) return
        if (DungeonUtils.floor == Floor.M7 && DungeonUtils.inBoss) acceptThroes(ServerUtils.clientServerTick.toInt(), "client")
    }

    private fun beforeP5() = DungeonUtils.isFloor(7) && DungeonUtils.inBoss && DungeonUtils.getF7Phase() != M7Phases.P5

    private fun trackBox() {
        val level = mc.level
        if (!leapHighlight || level == null || !beforeP5()) { inBoxSince.clear(); return }
        val now = System.currentTimeMillis()
        for (m in DungeonUtils.leapTeammates) {
            if (m.name == "Empty") continue
            val p = LeapTeammates.entity(m, level)
            if (p == null || com.engineerclient.DeadPlayers.isDead(m.name) || !RELIC_BOX.contains(p.position())) inBoxSince.remove(m.name)
            else if (!LeapTeammates.inFlight(p)) inBoxSince.putIfAbsent(m.name, now)
        }
    }

    private fun highlighting() = enabled && leapHighlight && (look.preview || inBoxSince.isNotEmpty()) && look.screenAllows()

    private fun drawHighlight(gfx: GuiGraphicsExtractor) {
        val self = mc.player ?: return
        val targets = if (look.preview) {
            listOf(LeapHighlightLook.Target(1, "Teammate", "mage", self.skin, System.currentTimeMillis() / 3000 * 3000))
        } else {
            val mates = DungeonUtils.leapTeammates
            inBoxSince.entries.sortedBy { it.value }.mapNotNull { (n, since) ->
                val i = mates.indexOfFirst { it.name == n }.takeIf { it in 0..3 } ?: return@mapNotNull null
                LeapHighlightLook.Target(i, mates[i].name, mates[i].clazz.name.lowercase(), mates[i].playerSkin ?: self.skin, since)
            }
        }
        look.draw(gfx, targets)
    }

    // everything below only acts in the F7/M7 boss (or a local world); Load reset kept as off
    private object Boss

    init {
        Boss.on<SetSlotEvent> {
            if (DungeonUtils.getF7Phase() != M7Phases.P5 || menu !== mc.player?.inventoryMenu || slotIndex != 44) return@on
            currentRelic = Relic.entries.find { it.id == itemStack.itemId }
            if (currentRelic != null && relicPlaceStartTick == -1) {
                relicPlaceStartTick = ServerUtils.clientServerTick.toInt()
                relicPlaceTick = 0
            }
        }

        Boss.on<MessageEvent.Chat>(chat = adm.ec.events.core.ChatKeys.contains(" picked the Corrupted ")) {
            if (!text.contains(" picked the Corrupted ")) return@on
            val m = PICKED.matchEntire(text) ?: return@on
            if (m.groupValues[1] == mc.user.name) currentRelic = Relic.entries.find { it.name == m.groupValues[2] }
        }

        Boss.on<BlockInteractEvent> {
            if (DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            val relic = currentRelic ?: return@on
            val clicked = relicAt(pos) ?: return@on
            val name = mc.player?.mainHandItem?.hoverName?.string ?: ""
            // Held item lags pickup -> SkyBlock Menu/arrows still count as relic.
            val holdingRelic = name.contains("Relic") || name.contains("SkyBlock Menu", true) || name.contains("Arrow")
            if (blockWrong && !(holdingRelic && clicked == relic)) {
                cancel()
                EngineerClient.chat("§cBlocked a click on the wrong cauldron.")
                return@on
            }
            if (clicked != relic || relicPlaceStartTick < 0 || !mc.level?.getBlockState(pos)?.block.equalsOneOf(Blocks.CAULDRON, Blocks.ANVIL)) return@on
            val placeTicks = RelicTiming.elapsedServerTicks(relicPlaceStartTick, ServerUtils.clientServerTick.toInt())
            relicPlaceTick = placeTicks
            relicPBs.time(relic.name, placeTicks / 20.0, message = "§${relic.colorCode}${relic.name} relic §7placed in §6")
            relicPlaceStartTick = -2
            relicPlaceTick = -2
        }

        Boss.on<RenderExtractEvent>(gate = adm.ec.events.core.GateState.F7_P5) { // gate: returns at once unless getF7Phase() == P5
            if (DungeonUtils.getF7Phase() != M7Phases.P5) return@on
            val relic = currentRelic ?: return@on
            if (relicBeacon) drawCustomBeacon("", Vec3(relic.cauldron.x + 0.5, relic.cauldron.y.toDouble(), relic.cauldron.z + 0.5), relic.color)
            if (cauldronTracer) cauldronTracerLayer.draw(this, relic.box.center, relic.color, depth = false)
            if (cauldronHighlight) cauldronLayer.draw(this, OverlayKeys.versioned(OverlayKeys.L_RELICS, relic.ordinal.toLong())) { batch ->
                batch.filled(relic.box, relic.fill, depth = false)
                batch.outline(relic.box, relic.color, depth = false)
            }
        }

        // Necron death throes start with this sound at arena middle; fresh relic stands spawn S + 60 ticks later.
        // Client-thread ServerSoundMixin stamps S in packet order; this high-priority receive fallback still arms it if Mute F7 drops audio.
        Boss.onReceive<ClientboundSoundPacket>(priority = 10) {
            if (spawnTick >= 0 || throesQueued || volume != 15f || pitch != 1f || y > THROES_MAX_Y || sound.value() != SoundEvents.WITHER_HURT) return@onReceive
            if (DungeonUtils.floor == Floor.M7 && DungeonUtils.inBoss) {
                throesQueued = true
                val tick = ServerUtils.serverTicks.toInt()
                mc.execute { acceptThroes(tick, "netty_fallback") }
            }
        }

        Boss.on<EntityEvent.SetItemSlot> {
            if (throesTick < 0 || entity !is ArmorStand || DungeonUtils.floor != Floor.M7 || !DungeonUtils.inBoss) return@on
            val id = stack.itemId
            if (!id.endsWith("_KING_RELIC")) return@on
            val relic = Relic.entries.find { it.id == id } ?: return@on
            val bit = 1 shl relic.ordinal
            if ((reportedSpawnsMask and bit) != 0 || relic in placed || nearOpenCauldron(entity.x, entity.z)) return@on
            reportedSpawnsMask = reportedSpawnsMask or bit
            val dn = ServerUtils.clientServerTick.toInt() - throesTick
            if (dn == RelicTiming.THROES_TO_RELICS) EngineerClient.logger.info("[RELICS][SPAWN] color={} dn={}", relic.name, dn)
            else EngineerClient.logger.warn("[RELICS][SPAWN] color={} dn={} expected={}", relic.name, dn, RelicTiming.THROES_TO_RELICS)
        }

        Boss.on<TickEvent.ServerClient> {
            if (DungeonUtils.getF7Phase() == M7Phases.P5 && relicPlaceStartTick >= 0) {
                relicPlaceTick = RelicTiming.elapsedServerTicks(relicPlaceStartTick, ServerUtils.serverTick.toInt())
            }
            // M7 only: on F7 nothing ends the scan.
            if (p5At < 0 && DungeonUtils.floor == Floor.M7 && DungeonUtils.inBoss && DungeonUtils.getF7Phase() == M7Phases.P5) p5At = ServerUtils.serverTick.toInt()
        }

        Boss.on<TickEvent.End>(gate = adm.ec.events.core.GateState.BOSS) { // gate: returns at once unless inBoss (last of its first checks, none with side effects)
            if (!allTimes || sent || p5Ticks < 0 || F7Boss.ended || !DungeonUtils.inBoss) return@on
            val level = mc.level ?: return@on
            for (e in level.entitiesForRendering()) {
                if (e !is ArmorStand) continue
                if (!nearOpenCauldron(e.x, e.z)) continue
                val id = e.getItemBySlot(EquipmentSlot.MAINHAND).itemId.ifEmpty { e.getItemBySlot(EquipmentSlot.HEAD).itemId }
                if (!id.contains("RELIC")) continue
                for (r in Relic.entries) {
                    if (r !in placed && hypot(e.x - r.cauldron.x - 0.5, e.z - r.cauldron.z - 0.5) < 1.5) placed[r] = p5Ticks
                }
            }
            if (placed.size < Relic.entries.size) return@on
            sent = true
            for (r in Relic.entries.sortedBy { placed[it] }) {
                EngineerClient.chat("§${r.colorCode}${r.name} §aRelic placed in §e${String.format(Locale.ROOT, "%.2f", placed.getValue(r) / 20.0)}s§a.")
            }
        }

        Boss.on<LevelEvent.Load> { reset() }

        Boss.on<TickEvent.End> { trackBox() }
        SubscribeWhile.add(Boss, { if (!P3Terminals.inF7Boss()) reset() }) { enabled && P3Terminals.inF7Boss() }
        EngineerHudCache.overlay("relic leap", { EngineerHudCache.tickWhile(highlighting()) }, ::drawHighlight)
    }
}
