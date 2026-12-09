package com.adm.features.impl.dungeon

import com.engineerclient.dungeon.ClearInfo
import com.adm.AdmMod.mc
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.RoomEnterEvent
import com.adm.events.ScoreUpdateEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.alert
import com.adm.utils.modMessage
import com.engineerclient.render.overlay.ContentVersion
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import java.lang.ref.WeakReference

// Clear Info's Map Info: 300-score alert + blood portal highlight; HUD = com.engineerclient.lcm.LcmMapInfo.
object MapInfo {
    // every assignment bumps portalVersion (the retained layer's key; was the box's identity hash, which can collide)
    private var portalAABB: AABB? = null
        set(v) { if (v !== field) { field = v; portalVersion.bump() } }
    private val portalVersion = ContentVersion()
    private var shownTitle = false
    private var ticks = 0
    private var offIn = WeakReference<Any?>(null)
    // retained portal box (World Overlays): key = portal content version + its score colour
    private val layer = OverlayLayer(OverlayOwner.MAP_INFO, "portal")

    fun install() {
        on<ScoreUpdateEvent> {
            if (shownTitle || !DungeonUtils.inDungeons || !ClearInfo.scoreAlert || score < 300) return@on
            shownTitle = true
            mc.execute { alert(ClearInfo.scoreAlertText.replace('&', '§')) }
            modMessage("§b${DungeonUtils.score} §ascore reached in §6${DungeonUtils.dungeonTime} §8|| §e${DungeonUtils.floor?.name}§8.")
        }

        on<RoomEnterEvent> {
            if (portalAABB == null && room?.type == RoomType.BLOOD) portalAABB = portalOf(room)
        }

        // Scanned map knows blood pos+rotation long before anyone enters.
        on<TickEvent.End> {
            if (portalAABB != null || ++ticks % 10 != 0 || !ClearInfo.highlightPortal || !DungeonUtils.inClear) return@on
            for (room in DungeonScan.rooms) if (room.type == RoomType.BLOOD) {
                portalAABB = portalOf(room)
                break
            }
        }

        on<RenderExtractEvent>(gate = com.adm.events.core.GateState.CLEAR) { // gate: draws only inClear (no side effects before)
            val box = portalAABB ?: return@on
            if (!ClearInfo.highlightPortal || !DungeonUtils.inClear) return@on
            val score = DungeonUtils.score
            val color = if (score >= 300) ClearInfo.portalSPlus else if (score >= 270) ClearInfo.portalS else ClearInfo.portalUnderS
            if (color.isTransparent) return@on
            layer.draw(this, OverlayKeys.versioned(OverlayKeys.L_MAP_INFO, portalVersion.value.toLong(), color.rgba.toLong())) { it.filled(box, color, depth = true) }
        }

        on<LevelEvent.Load> {
            shownTitle = false
            portalAABB = null
        }
        // off: no listeners; back on in another world -> fresh state as a missed world load would give
        SubscribeWhile.add(this, { if (offIn.get() !== mc.level) { shownTitle = false; portalAABB = null } }, { offIn = WeakReference(mc.level) }) {
            ClearInfo.mapInfoOn && (ClearInfo.scoreAlert || ClearInfo.highlightPortal)
        }
    }

    private fun portalOf(room: DungeonRoom): AABB? {
        if (room.rotation == null || room.clayPos == null) return null
        return AABB.encapsulatingFullBlocks(room.getRealCoords(BlockPos(16, 69, 29)), room.getRealCoords(BlockPos(14, 69, 29))).inflate(0.0, 4.0, 0.0)
    }
}
