package com.engineerclient.practice

import com.engineerclient.EngineerClient
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.poi.PoiPresence
import com.engineerclient.poi.PoiWire
import com.engineerclient.poi.PointsOfInterest
import com.engineerclient.pov.PoseShare
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.alert
import adm.ec.utils.render.text
import adm.ec.utils.render.drawText
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import adm.ec.skyblock.DungeonUtils
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

// Recore Core Leap Highlight for EEs (PointsOfInterest): S1-S3, highlight ADM Leap Menu slot of teammates on next section's EE. Looks: LeapHighlightLook.
// Only when sure (PoiPresence): wrong highlight worse than none. All current readings must agree+settle: in view this tick, shared pose, own game via Pose POV party link
// (kind 13, PoiWire; every game sends in S1-S3 on change + 4/s, module on or not, like Term Progress), <= 0.7 s old. Out of view w/o fresh frame = none; party chat ("at ee3!") ignored.
// Leap Count: on a spot in boss, teammates arrived (server pos, counts on arrival, stays counted if stepped off) / expected per spot; red until all-but-one, then blue; title+sound when all.
// P3 end logs: frames out, max teammates reached over TURN, what came in, who highlighted where by which sources; + each source disagreement.
object EeHighlight : Module(
    name = "EE Highlight",
    category = Category.custom("Engineer Client", 860, 10),
    description = "Like Recore's Core Leap Highlight, for the early enters: in S1-S3, where the teammates surely on the next section's early enter are in ADM's Leap Menu, so you flick there as it opens. Shared over Pose POV's party link.",
    key = null,
    toggled = true,
) {
    private val ss by BooleanSetting("SS", false, desc = "In S1: whoever's at S1's device (Simon Says).")
    private val ee2 by BooleanSetting("EE2", true, desc = "In S1: whoever's on the platform in front of S2's device (Lights).")
    private val ee3 by BooleanSetting("EE3", true, desc = "In S2: whoever's on the low walkway over the lava past S2's gate, by the S2 / S3 corner.")
    private val ee3High by BooleanSetting("EE3 High", false, desc = "In S2: whoever's on the slab ledge high on S3's east wall. A strategy some parties use, decided ahead of time: turn it on for a party that does.")
    private val ee4 by BooleanSetting("EE4", true, desc = "In S3: whoever's on the walkway up to the core door.")
    private val all by BooleanSetting("Highlight All", true, desc = "Every teammate who's on the early enter, each where they'll be in the leap menu, not just the first one there.")
    private val hideThere by BooleanSetting("Hide Once You're There", true, desc = "Off for the rest of the section once you're through to the next one yourself.")
    private val leapCount by BooleanSetting("Leap Count", true, desc = "While you stand on an early enter spot, shows how many teammates are on it with you, out of how many you expect there.")
    private val ssPlayers by NumberSetting("SS Players", 4, 1..4, 1, desc = "How many teammates you expect to leap to you at SS (not counting you), for Leap Count.").withDependency { leapCount && ss }
    private val ee2Players by NumberSetting("EE2 Players", 4, 1..4, 1, desc = "How many teammates you expect to leap to you on EE2 (not counting you), for Leap Count.").withDependency { leapCount }
    private val ee3Players by NumberSetting("EE3 Players", 3, 1..4, 1, desc = "How many teammates you expect to leap to you on EE3 and EE3 High (not counting you), for Leap Count.").withDependency { leapCount }
    private val ee4Players by NumberSetting("EE4 Players", 4, 1..4, 1, desc = "How many teammates you expect to leap to you on EE4 (not counting you), for Leap Count.").withDependency { leapCount }
    private val leapAlert by BooleanSetting("All Leaped Alert", true, desc = "A title and sound once everyone you expect has leapt to your spot.").withDependency { leapCount }
    private val leapHud by HUD("Leap Count HUD", "How many teammates have leapt to the early enter you are on.", true, 400, 280, 2f) { example ->
        if (example) return@HUD drawLeap("§c2/4 Leaped")
        val max = leapMax
        if (!enabled || !leapCount || max == 0) return@HUD 0 to 0
        drawLeap((if (leapNow >= max - 1) "§9" else "§c") + "$leapNow/$max Leaped")
    }.withStateHash { if (!leapCount || leapMax == 0) 0L else EngineerHudCache.mix(leapMax.toLong(), leapNow) }
    private val look = LeapHighlightLook(this, "EE Leap Look", { true }, "someone is on the early enter",
        "Shows the highlight now, top right, as if someone were on EE2 (also over this menu), to try the looks below; with Highlight All, bottom left too. Turn it off after.",
        Color(0, 200, 255, 121 / 255f))
    private val showSpots by BooleanSetting("Show Spots", false, desc = "Draws the early enter spots' boxes in the boss, through walls: where standing counts.")

    // own frame resend period S1-S3; vs PoiPresence.SHARE_FRESH_MS one may be lost
    private const val RESEND_MS = 250L
    // min gap between change frames (box-edge jitter would send one per tick)
    private const val CHANGE_GAP_MS = 100L
    private val SPOT_COLOR = Color(0, 200, 255, 0.9f)
    // retained spot boxes (World Overlays): the spots are fixed data (PointsOfInterest.ALL); only the SS toggle changes the set
    private val spotLayer = OverlayLayer(OverlayOwner.EE_HIGHLIGHT, "spots")

    private val presence = PoiPresence()
    private var section = 0
    private var selfThere = false
    private var leapMax = 0
    private var leapNow = 0
    private val leapt = HashMap<Int, HashSet<String>>()
    private val leapAlerted = HashSet<Int>()

    private fun GuiGraphicsExtractor.drawLeap(s: String): Pair<Int, Int> {
        text(s, 0, 0, Colors.WHITE, shadow = true)
        return mc.font.width(s) to 9
    }

    init {
        PoseShare.onExtra(PoiWire.KIND) { sender, b ->
            val h = PoiWire.decode(b) ?: return@onExtra
            mc.execute { EngineerClient.safely("ee highlight heard") { heard(sender, h) } }
        }
        ClientTickEvents.END_CLIENT_TICK.register { EngineerClient.safely("ee highlight") { tick(); targets = findTargets() } }
        // The HUD is drawn under any open screen too, so this is also the behind-the-terminal draw.
        EngineerHudCache.overlay("ee highlight draw", { EngineerHudCache.tickWhile(targets.isNotEmpty() && enabled && look.screenAllows()) }) { look.draw(it, targets) }
        on<RenderExtractEvent> {
            if (!showSpots || !(DungeonUtils.inBoss || com.engineerclient.p3sim.P3Sim.inSim)) return@on
            val withSs = ss
            spotLayer.draw(this, OverlayKeys.versioned(OverlayKeys.L_EE_SPOTS, if (withSs) 1L else 0L)) { batch ->
                for (p in PointsOfInterest.ALL) if (p !== PointsOfInterest.SS || withSs) for (b in p.boxes)
                    batch.outline(AABB(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ), SPOT_COLOR, depth = false)
            }
            for (p in PointsOfInterest.ALL) if (p !== PointsOfInterest.SS || withSs) for (b in p.boxes) {
                drawText("${p.label} ($b)", Vec3((b.minX + b.maxX) / 2, b.maxY + 0.5, (b.minZ + b.maxZ) / 2), 1f, false)
            }
        }
    }

    private fun poiAt(x: Double, y: Double, z: Double) = PointsOfInterest.at(x, y, z)?.id ?: 0

    private fun opensOf(poi: Int) = PointsOfInterest.byId(poi)?.opens ?: 0

    private fun duringOf(poi: Int) = PointsOfInterest.byId(poi)?.during ?: 0

    private fun poiOn(poi: PointsOfInterest.Poi) = when (poi) {
        PointsOfInterest.EE2 -> ee2
        PointsOfInterest.EE3 -> ee3
        PointsOfInterest.EE3_HIGH -> ee3High
        PointsOfInterest.EE4 -> ee4
        PointsOfInterest.SS -> ss
        else -> false
    }

    private var curPoi = 0
    private var curSince = 0L
    private var sentPoi = -1
    private var sentAt = 0L
    private var seq = 0
    // teammate last shared pose pos + ms: detect leap drag vs standing
    private val lastPose = HashMap<String, Pair<Vec3, Long>>()

    private fun tick() {
        val me = mc.player
        val level = mc.level
        val sec = if (me != null && level != null && (DungeonUtils.inBoss || com.engineerclient.p3sim.P3Sim.inSim)) TermInfo.sectionNumber() ?: 0 else 0
        if (sec != section) sectionChanged(sec)
        if (me == null || level == null) { leapMax = 0; leapNow = 0; return }
        // leap spots are all in the F7/M7 boss
        val inBoss = com.engineerclient.terminals.P3Terminals.inFight()
        if (sec !in 1..3 && !(inBoss && enabled && leapCount)) { leapMax = 0; leapNow = 0; return }
        val now = System.currentTimeMillis()

        // own frame for teammates regardless of enabled (as Term Progress), unless Pose POV sharing off. Leap drag or dead -> no spot.
        val dead = me.isSpectator || com.engineerclient.DeadPlayers.isDead(me.name.string)
        val moving = LeapTeammates.inFlight(me)
        val myPoi = if (dead || moving) 0 else poiAt(me.x, me.y, me.z)
        countLeaps(me, level, myPoi, inBoss && enabled && leapCount)
        if (sec !in 1..3) return
        if (myPoi != curPoi) { curPoi = myPoi; curSince = now }
        if ((curPoi != sentPoi && now - sentAt >= CHANGE_GAP_MS) || now - sentAt >= RESEND_MS) {
            sentPoi = curPoi; sentAt = now
            if (PoseShare.sharing) share(PoiWire.encode(seq, curPoi, now - curSince))
            seq = (seq + 1) and 255
        }
        if (!enabled) return

        val opens = sec + 1
        // hiding is safe-wrong: self anywhere in next section counts
        if (!dead && !moving && (opensOf(myPoi) == opens || P3Sections.sectionAt(me.x, me.y, me.z) == opens)) selfThere = true

        // teammates: in view, else shared pose, each tick; neither -> no reading
        for (m in DungeonUtils.leapTeammates) {
            if (m.name == "Empty") continue
            val key = m.name.lowercase()
            if (com.engineerclient.DeadPlayers.isDead(m.name)) { presence.forget(key); continue }
            val e = LeapTeammates.entity(m, level)
            if (e != null) {
                presence.seen(key, if (LeapTeammates.inFlight(e)) 0 else poiAt(e.x, e.y, e.z), now, PoiPresence.Source.SEEN)
            } else {
                val pose = PoseShare.pose(m.name, System.nanoTime())
                if (pose != null) {
                    val p = pose.pos
                    val last = lastPose.put(key, p to now)
                    // leap drag: > 2 blocks/t since last
                    val dragged = last != null && now - last.second < 200 &&
                        last.first.distanceToSqr(p) > (2.0 * ((now - last.second) / 50.0).coerceAtLeast(1.0)).let { it * it }
                    presence.seen(key, if (dragged) 0 else poiAt(p.x, p.y, p.z), now, PoiPresence.Source.POSE)
                }
            }
            logIfNew(m.name, key, now)
        }
    }

    private fun countLeaps(me: net.minecraft.world.entity.Entity, level: net.minecraft.client.multiplayer.ClientLevel, myPoi: Int, on: Boolean) {
        leapMax = 0; leapNow = 0
        if (!on) return
        val self = me.name.string
        for (m in DungeonUtils.leapTeammates) {
            if (m.name == "Empty" || m.name == self || com.engineerclient.DeadPlayers.isDead(m.name)) continue
            val at = (LeapTeammates.entity(m, level) ?: continue).positionCodec.base
            val spot = PointsOfInterest.at(at.x, at.y, at.z) ?: continue
            if (spot === PointsOfInterest.SS && !ss) continue
            leapt.getOrPut(spot.id) { HashSet() }.add(m.name)
        }
        val spot = PointsOfInterest.byId(myPoi)?.takeIf { it !== PointsOfInterest.SS || ss } ?: return
        leapMax = when (spot) {
            PointsOfInterest.SS -> ssPlayers
            PointsOfInterest.EE2 -> ee2Players
            PointsOfInterest.EE4 -> ee4Players
            else -> ee3Players
        }
        leapNow = leapt[spot.id]?.size ?: 0
        if (leapNow >= leapMax && leapAlerted.add(spot.id) && leapAlert) alert("§9All Leaped!")
    }

    private fun sectionChanged(sec: Int) {
        if (section != 0 && sec == 0) EngineerClient.safely("ee highlight report") { report() }
        if (section == 0 && sec != 0) { framesOut = 0; mostDirect = 0; mostLinked = 0; heardFrom.clear(); outOfOrder = 0; picked.clear(); split.clear() }
        section = sec
        sectionStartAt = System.currentTimeMillis()
        selfThere = false
        if (sec == 0) {
            presence.clear(); lastPose.clear(); leapt.clear(); leapAlerted.clear()
            curPoi = 0; sentPoi = -1; sentAt = 0L
        }
    }

    private var framesOut = 0
    private var mostDirect = 0
    private var mostLinked = 0
    private val heardFrom = HashMap<String, Int>()
    private var outOfOrder = 0
    private val picked = LinkedHashMap<String, String>()
    private val split = HashSet<String>()
    private var sectionStartAt = 0L

    private fun share(frame: ByteArray) {
        framesOut++
        mostDirect = maxOf(mostDirect, PoseShare.shareExtra(frame))
        mostLinked = maxOf(mostLinked, PoseShare.linkedCount)
    }

    private fun heard(sender: String, h: PoiWire.Heard) {
        if (section !in 1..3) return
        if (DungeonUtils.leapTeammates.none { it.name.equals(sender, ignoreCase = true) }) return
        if (!presence.shared(sender.lowercase(), h.seq, h.poi, h.heldMs, System.currentTimeMillis())) outOfOrder++
        heardFrom.merge(sender, 1, Int::plus)
    }

    private fun report() {
        val heard = heardFrom.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.value} from ${it.key}" }.ifEmpty { "nothing" }
        val late = if (outOfOrder > 0) " ($outOfOrder out of order, dropped)" else ""
        val relay = if (PoseShare.relayTakes(PoiWire.KIND)) "the relay takes them too" else "TURN only"
        val who = picked.entries.joinToString("; ") { "${it.key}: ${it.value}" }.ifEmpty { "nobody highlighted" }
        EngineerClient.logger.info("[ee highlight] P3: $framesOut frames out, TURN reached up to $mostDirect of up to $mostLinked linked teammates ($relay); heard $heard$late; $who")
    }

    private fun logIfNew(name: String, key: String, now: Long) {
        val w = presence.sureAt(key, now)
        if (w != null) {
            val poi = PointsOfInterest.byId(w.poi) ?: return
            if (poi.during != section || !poiOn(poi)) return
            val k = "S$section $name"
            if (k in picked) return
            val label = poi.label
            val by = w.sources.joinToString("+") { it.label }
            val at = "%.1f s into S$section".format(java.util.Locale.ROOT, (w.since - sectionStartAt) / 1000.0)
            picked[k] = "$label ($by) $at"
            EngineerClient.logger.info("[ee highlight] S$section: $name on $label, by $by, there from $at")
            return
        }
        val cur = presence.current(key, now)
        if (cur.values.none { duringOf(it) == section } || cur.values.toSet().size < 2) return
        if (!split.add("S$section $name")) return
        val says = cur.entries.joinToString(", ") { (s, poi) -> "${s.label} ${PointsOfInterest.byId(poi)?.label ?: "none"}" }
        EngineerClient.logger.info("[ee highlight] S$section: $name not highlighted, sources disagree: $says")
    }

    private var targets = emptyList<LeapHighlightLook.Target>()

    private fun findTargets(): List<LeapHighlightLook.Target> {
        val self = mc.player
        if (!enabled || self == null) return emptyList()
        if (look.preview) {
            val since = System.currentTimeMillis() / 3000 * 3000
            return listOfNotNull(
                LeapHighlightLook.Target(1, "Teammate", "mage", self.skin, since, "EE2"),
                if (all) LeapHighlightLook.Target(2, "Teammate", "archer", self.skin, since, "EE2") else null,
            )
        }
        if (section !in 1..3 || hideThere && selfThere) return emptyList()
        val now = System.currentTimeMillis()
        val on = adm.ec.features.dungeon.LeapMenu.orderTeammates(DungeonUtils.leapTeammates.filter { !it.isDead }).withIndex().mapNotNull { (i, m) ->
            if (i > 3 || m.name == "Empty") return@mapNotNull null
            val w = presence.sureAt(m.name.lowercase(), now) ?: return@mapNotNull null
            val poi = PointsOfInterest.byId(w.poi)?.takeIf { it.during == section && poiOn(it) } ?: return@mapNotNull null
            // first arrived first; each fades in from when sure
            w.since to LeapHighlightLook.Target(i, m.name, m.clazz.name.lowercase(), m.playerSkin ?: self.skin, w.sureFrom, poi.label)
        }.sortedBy { it.first }.map { it.second }
        return if (all) on else on.take(1)
    }
}
