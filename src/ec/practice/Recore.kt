package com.engineerclient.practice

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Color
import adm.ec.skyblock.DungeonUtils
import com.engineerclient.dungeon.F7Boss
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.terminals.P3Progress
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.entity.Entity

// F7/M7 core leap (ex Term Info Core Leap, then Sub Splits). Paste Last In Core set here, sent by DungeonSplits, whose Goldor tracking times everyone into core (runs for this even w/ Sub Splits off).
// Drawn only as part of the HUD, which every screen draws over -> shows behind terminals without covering/recolouring a slot.
object Recore : Module(
    name = "Recore",
    category = Category.custom("Engineer Client", 860, 10),
    description = "The core after S4: the Core Leap Highlight (where the teammates already in the core are in ADM's Leap Menu, so you flick there as it opens) and Paste Last In Core.",
    key = null,
) {
    val pasteLast by BooleanSetting("Paste Last In Core", true, desc = "Says in party chat who was last into the core after S4 and their time (e.g. \"Last in core: Name 1.35s\"), once all five are in. Only when every time is exact (each teammate in view just before they came in) and nobody has died.")
    private val coreLeap by BooleanSetting("Core Leap Highlight", true, desc = "Once S3 is done, the side of the screen where the first teammate inside the core will be in ADM's Leap Menu, in gold, so you flick there as the menu opens. Shown behind terminals too, never over them.")
    private val allInCore by BooleanSetting("Highlight All Players In Core", true, desc = "Highlights every teammate who made it to the core before you, each where they'll be in the leap menu, not just the first one. All of them go once you're in the core yourself (with Hide When In Core).").withDependency { coreLeap }
    private val look = LeapHighlightLook(this, "Core Leap Look", { coreLeap }, "someone is in the core",
        "Shows the highlight now, top right, as if someone were in the core (also over this menu), to try the looks below; with Highlight All Players In Core, bottom left too. Turn it off after.",
        Color(255, 170, 0, 121 / 255f))
    private val hideInCore by BooleanSetting("Hide When In Core", true, desc = "Off for the rest of the run once you've been in the core yourself (after S3), even if you step back out.").withDependency { look.open }

    // S3 done: watching core until Necron or new world.
    @Volatile private var coreWatch = false
    // You've been in core since watching began: off until next run.
    private var selfBeenInCore = false

    // P3 Sim start at section (2-4: earlier done, no Goldor line; 5 = core): count as if run seen so far.
    @JvmStatic
    fun simStart(section: Int) {
        reset()
        coreWatch = section == 4 || section == 5
    }

    // Teammates inside core box by name -> first seen ms.
    private val inCoreSince = LinkedHashMap<String, Long>()

    private fun inCore(p: Entity) = F7Boss.inCore(p.x, p.y, p.z)

    // Own P3 Sim in S4, straight off the sim (as Term Info): restart/later start has no chat.
    private fun simS4(): Boolean {
        if (!com.engineerclient.p3sim.P3Sim.localSim) return false
        return (com.engineerclient.p3sim.Fight.phase as? com.engineerclient.p3sim.GoldorPhase)?.section == 4
    }

    private fun watchingCore() = coreWatch || simS4()

    private fun trackCore() {
        if (!coreLeap || !watchingCore()) { inCoreSince.clear(); return }
        val level = mc.level ?: return
        if (mc.player?.let { inCore(it) && !LeapTeammates.inFlight(it) } == true) selfBeenInCore = true
        val now = System.currentTimeMillis()
        for (m in DungeonUtils.leapTeammates) {
            if (m.name == "Empty") continue
            val p = LeapTeammates.entity(m, level)
            // unseen (out of render distance) keeps place; dead or out of box loses it. Passing through on leap drag: neither (not in, known stays).
            if (p == null) continue
            if (com.engineerclient.DeadPlayers.isDead(m.name) || !inCore(p)) inCoreSince.remove(m.name)
            else if (!LeapTeammates.inFlight(p)) inCoreSince.putIfAbsent(m.name, now)
        }
    }

    private fun highlighting() = enabled && coreLeap && look.screenAllows() &&
        (look.preview || inCoreSince.isNotEmpty() && watchingCore() && !(hideInCore && selfBeenInCore))

    private fun drawRecore(gfx: GuiGraphicsExtractor) {
        val self = mc.player ?: return
        val targets = if (look.preview) {
            val since = System.currentTimeMillis() / 3000 * 3000
            listOfNotNull(
                LeapHighlightLook.Target(1, "Teammate", "mage", self.skin, since),
                if (allInCore) LeapHighlightLook.Target(2, "Teammate", "archer", self.skin, since) else null,
            )
        } else {
            val mates = adm.ec.features.dungeon.LeapMenu.orderTeammates(DungeonUtils.leapTeammates.filter { !it.isDead })
            // earliest first: Side or Top/Bottom half shared by two drawn once, as first one's
            val inOrder = inCoreSince.entries.sortedBy { it.value }
            (if (allInCore) inOrder else inOrder.take(1)).mapNotNull { (n, since) ->
                val i = mates.indexOfFirst { it.name == n }.takeIf { it in 0..3 } ?: return@mapNotNull null
                LeapHighlightLook.Target(i, mates[i].name, mates[i].clazz.name.lowercase(), mates[i].playerSkin ?: self.skin, since)
            }
        }
        look.draw(gfx, targets)
    }

    private fun reset() {
        coreWatch = false
        inCoreSince.clear()
        selfBeenInCore = false
    }

    override fun onEnable() {
        // anything half-seen while off is stale
        reset()
        super.onEnable()
    }

    init {
        on<LevelEvent.Load> { reset() }
        on<TickEvent.End> { trackCore() }
        // HUD draws under any open screen -> this is also the behind-terminal draw
        EngineerHudCache.overlay("recore", { EngineerHudCache.tickWhile(highlighting()) }, ::drawRecore)

        on<P3Progress.Start> { reset() }
        on<P3Progress.SectionEnd> { if (section == 3) coreWatch = true }
        on<P3Progress.Core> { coreWatch = true }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (!overlay && it.chatText.startsWith("[BOSS] Necron:")) coreWatch = false
        }
    }
}
