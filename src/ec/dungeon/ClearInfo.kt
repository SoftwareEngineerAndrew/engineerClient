package com.engineerclient.dungeon

import com.engineerclient.clearbreakdown.ClearBreakdown
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.hud.HudPhaseRules
import com.engineerclient.hud.PhaseSetting
import com.engineerclient.lcm.LcmMapInfo
import com.engineerclient.lcm.PaulScore
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.features.impl.boss.ExtraStats
import adm.ec.features.impl.dungeon.MapInfo
import adm.ec.utils.Color.Companion.withAlpha
import adm.ec.utils.Colors

// Visual style credit: Map Info HUD look ("as LCM shows them") inspired by dtMap (DTM) by rice.who (ricedotwho, github.com/ricedotwho/dtMap). Clean-room implementation.
object ClearInfo : Module(
    name = "Clear Info",
    key = null,
    category = Category.DUNGEON,
    description = "Map info, score times, room alerts, end of run stats and the clear breakdown.",
    toggled = true,
) {
    private val mapDrop by DropdownSetting("Map Info", true, desc = "Score, secrets and the missing bonus, as LCM shows them.")
    val mapInfo by BooleanSetting("Enable Map Info", true, desc = "The 300 alert, portal highlight and the HUD.").withDependency { mapDrop }
    private val mapHud by HUD("Map Info HUD", "Secrets found, missing and total, unknown secrets, score and the missing bonus.", toggleable = false) { example ->
        if (!mapInfo && !example) 0 to 0 else LcmMapInfo.render(this, example)
    }.withStateHash { if (mapInfo) LcmMapInfo.hash() else 0L }.withActiveWhen { mapInfo }.withPhase(adm.kit.HudPhase.CLEAR).withDependency { mapDrop && mapInfo }
    val disableInBoss by PhaseSetting("Disable in boss", mapHud, HudPhaseRules.CLEAR, true, desc = "No HUD in the boss.").withDependency { mapDrop && mapInfo }
    val scoreAlert by BooleanSetting("300 Score Alert", true, desc = "A title and the run time in chat at 300.").withDependency { mapDrop && mapInfo }
    val scoreAlertText by StringSetting("300 Alert Text", "&c300 Score!", desc = "The 300 title; & for colours.", placeholder = "&c300 Score!").withDependency { mapDrop && mapInfo && scoreAlert }
    val highlightPortal by BooleanSetting("Highlight Portal", true, desc = "Highlights the blood portal, colored by score.").withDependency { mapDrop && mapInfo }
    val portalUnderS by ColorSetting("Portal Under S", Colors.MINECRAFT_RED.withAlpha(0.5f), true, desc = "Portal color under 270. Alpha 0 hides it.").withDependency { mapDrop && mapInfo && highlightPortal }
    val portalS by ColorSetting("Portal S", Colors.MINECRAFT_YELLOW.withAlpha(0.5f), true, desc = "Portal color from 270. Alpha 0 hides it.").withDependency { mapDrop && mapInfo && highlightPortal }
    val portalSPlus by ColorSetting("Portal S+", Colors.MINECRAFT_GREEN.withAlpha(0.5f), true, desc = "Portal color from 300. Alpha 0 hides it.").withDependency { mapDrop && mapInfo && highlightPortal }
    val paulScore by SelectorSetting("Paul Score", PaulScore.Mode.AUTO, desc = "Whether Paul's +10 counts: Auto goes by the mayor.").withDependency { mapDrop }

    private val skipDrop by DropdownSetting("Skip Counter", false, desc = "Secrets skipped against how many 300 lets you skip.")
    private val skipHud by HUD("Skip Counter HUD", "Secrets left behind in rooms you or your team left, and how many you can skip.") { example ->
        SkipCounter.render(this, example)
    }.withStateHash { SkipCounter.hash() }.withPhase(adm.kit.HudPhase.CLEAR).withDependency { skipDrop }
    val skipBonusM67 by NumberSetting("Planned Bonus M6/M7", 9.0, 0.0..18.0, 1.0, desc = "Bonus score you plan to get: crypts, Mimic, Prince, bats.").withDependency { skipDrop }
    val skipBonusOther by NumberSetting("Planned Bonus Other", 7.0, 0.0..18.0, 1.0, desc = "The same on other floors.").withDependency { skipDrop }
    val skipHideInBoss by PhaseSetting("Hide Skip Counter In Boss", skipHud, HudPhaseRules.CLEAR, true, desc = "No skip counter in the boss.").withDependency { skipDrop }

    private val scoreDrop by DropdownSetting("Score Time", false, desc = "The run time at S and at the S+ secrets.")
    val scoreTime by BooleanSetting("Enable Score Time", true, desc = "Says the run time at each.").withDependency { scoreDrop }
    val showS by BooleanSetting("S Score", true, desc = "When the score reaches 270.").withDependency { scoreDrop && scoreTime }
    val sText by StringSetting("S Text", "&eS", desc = "What the S line says; & for colours.", placeholder = "&eS").withDependency { scoreDrop && scoreTime && showS }
    val showMinSecrets by BooleanSetting("Min Secrets", false, desc = "When the secrets needed for S+ are found.").withDependency { scoreDrop && scoreTime }
    val scoreTitle by BooleanSetting("Score Time Title", true, desc = "A title as well as the chat line.").withDependency { scoreDrop && scoreTime }
    internal val scoreSound = SoundOption(this, "minecraft:entity.experience_orb.pickup", prefix = "Score Time ") { scoreDrop && scoreTime }

    private val roomDrop by DropdownSetting("Room Alerts", false, desc = "A title when your room is cleared or has all its secrets.")
    val roomAlerts by BooleanSetting("Enable Room Alerts", true, desc = "Titles for the room you are in.").withDependency { roomDrop }
    val cleared by BooleanSetting("Cleared", true, desc = "When your room gets its checkmark.").withDependency { roomDrop && roomAlerts }
    val secretsDone by BooleanSetting("Secrets Done", true, desc = "When your cleared room turns green.").withDependency { roomDrop && roomAlerts }
    val alertStyle by SelectorSetting("Alert Style", RoomAlerts.Style.TITLE, desc = "A title, or the screen's edges glowing in the alert's color.").withDependency { roomDrop && roomAlerts }
    val roomClearedHud by HUD(
        name = "Room Cleared",
        desc = "Position and scale of the Room Cleared / Secrets Done alert.",
        toggleable = false,
        x = 180,
        y = 110,
        scale = 1.5f,
    ) { example ->
        if (!roomAlertsOn && !example) 0 to 0 else RoomAlerts.renderHud(this, example)
    }.withStateHash { RoomAlerts.hudHash() }
     .withActiveWhen { roomAlerts && alertStyle == RoomAlerts.Style.TITLE }
     .withPhase(adm.kit.HudPhase.CLEAR)
     .withDependency { roomDrop && roomAlerts && alertStyle == RoomAlerts.Style.TITLE }
    val displayTime by NumberSetting("Display Time", 0.5, 0.1..3.0, 0.1, desc = "How long the alert stays.", unit = "s").withDependency { roomDrop && roomAlerts }
    val keyRooms by SelectorSetting("Key Rooms", RoomAlerts.Rush.ANY, desc = "Key rooms are the ones next to a wither or blood door.").withDependency { roomDrop && roomAlerts }
    val noBlood by BooleanSetting("No Blood Room", false, desc = "No alert for the blood room.").withDependency { roomDrop && roomAlerts }
    val clearedColor by ColorSetting("Cleared Color", Colors.WHITE, false, desc = "Room cleared with secrets left.").withDependency { roomDrop && roomAlerts }
    val allDoneColor by ColorSetting("Cleared All Color", Colors.MINECRAFT_GREEN, false, desc = "Room cleared with every secret found.").withDependency { roomDrop && roomAlerts }
    val secretsColor by ColorSetting("Secrets Done Color", Colors.MINECRAFT_AQUA, false, desc = "Secrets done in a cleared room.").withDependency { roomDrop && roomAlerts }
    internal val roomSound = SoundOption(this, "block.note_block.pling", prefix = "Room Alert ") { roomDrop && roomAlerts }

    private val statsDrop by DropdownSetting("Extra Stats", false, desc = "Hypixel's end of run stats in one message.")
    val extraStats by BooleanSetting("Enable Extra Stats", true, desc = "Replaces the end of run stats in chat.").withDependency { statsDrop }
    val showBits by BooleanSetting("Show Bits", true, desc = "Show bits earned.").withDependency { statsDrop && extraStats }
    val showClassEXP by BooleanSetting("Show Class EXP", true, desc = "Show class experience.").withDependency { statsDrop && extraStats }
    val showCombatStats by BooleanSetting("Show Combat Stats", true, desc = "Show damage, enemy kills and healing.").withDependency { statsDrop && extraStats }
    enum class TeamStats(private val label: String) {
        PERSONAL("Personal"), TEAM("Team"), BOTH("Both");
        override fun toString() = label
    }

    val teamStats by SelectorSetting("Show Team Stats", TeamStats.BOTH, desc = "Personal stats, the team's or both.").withDependency { statsDrop && extraStats }
    val showTeammates by BooleanSetting("Show Teammates", false, desc = "Show teammates.").withDependency { statsDrop && extraStats }

    private val breakdownDrop by DropdownSetting("Clear Breakdown", false, desc = "Everyone's secrets at the end of a run, below Extra Stats.")
    val clearBreakdown by BooleanSetting("Enable Clear Breakdown", true, desc = "Each player's secrets at the end of every run.").withDependency { breakdownDrop }
    val breakdownMode by SelectorSetting("Breakdown", ClearBreakdown.Mode.FULL, desc = "Just secret totals, or rooms cleared and secrets by room too.").withDependency { breakdownDrop && clearBreakdown }

    val mapInfoOn get() = enabled && mapInfo
    val scoreTimeOn get() = enabled && scoreTime
    val roomAlertsOn get() = enabled && roomAlerts
    val extraStatsOn get() = enabled && extraStats
    val clearBreakdownOn get() = enabled && clearBreakdown

    private var alerted300 = false
    private var portalBox: net.minecraft.world.phys.AABB? = null
    private var portalScanTicks = 0

    fun install() {
        on<adm.ec.events.LevelEvent.Load> {
            alerted300 = false
            portalBox = null
            portalScanTicks = 0
            adm.ec.skyblock.DungeonListener.dungeonStats.batsKilled = 0
        }
        on<adm.ec.events.LevelEvent.Unload> {
            alerted300 = false
            portalBox = null
            portalScanTicks = 0
            adm.ec.skyblock.DungeonListener.dungeonStats.batsKilled = 0
        }
        on<adm.ec.events.SecretPickupEvent.Bat> {
            adm.ec.skyblock.DungeonListener.dungeonStats.batsKilled++
        }
        on<adm.ec.events.ScoreUpdateEvent> {
            if (mapInfoOn && scoreAlert && !alerted300 && score >= 300 &&
                adm.ec.skyblock.DungeonUtils.inDungeons &&
                adm.line.Run.reached("open") &&
                !adm.line.Run.over &&
                adm.line.DungeonScore.clearedPercent >= 50
            ) {
                alerted300 = true
                com.engineerclient.EngineerClient.mc.execute {
                    showTitle(scoreAlertText, 1.8)
                    com.engineerclient.EngineerClient.chat("§a300 Score reached at §e${adm.ec.skyblock.DungeonUtils.dungeonTime}")
                }
            }
        }
        on<adm.ec.events.TickEvent.End> {
            PaulScore.forced()?.let { forced ->
                if (adm.line.DungeonScore.paulBonus != forced) {
                    adm.line.DungeonScore.paulBonus = forced
                }
            }
            if (!mapInfoOn || !highlightPortal || !adm.ec.skyblock.DungeonUtils.inClear || portalBox != null) return@on
            if (++portalScanTicks < 10) return@on
            portalScanTicks = 0
            val level = com.engineerclient.EngineerClient.mc.level ?: return@on
            val blood = adm.ec.skyblock.DungeonScan.rooms.firstOrNull { it.type == adm.ec.skyblock.RoomType.BLOOD } ?: return@on
            val tile = blood.gridTiles.firstOrNull() ?: return@on
            val minX = -200 + tile.x * 32
            val minZ = -200 + tile.z * 32
            var bx0 = Int.MAX_VALUE; var by0 = Int.MAX_VALUE; var bz0 = Int.MAX_VALUE
            var bx1 = Int.MIN_VALUE; var by1 = Int.MIN_VALUE; var bz1 = Int.MIN_VALUE
            val pos = net.minecraft.core.BlockPos.MutableBlockPos()
            for (x in minX..(minX + 30)) {
                for (z in minZ..(minZ + 30)) {
                    if (!level.isLoaded(pos.set(x, 69, z))) continue
                    for (y in 65..80) {
                        if (level.getBlockState(pos.set(x, y, z)).`is`(net.minecraft.world.level.block.Blocks.END_PORTAL)) {
                            if (x < bx0) bx0 = x; if (x > bx1) bx1 = x
                            if (y < by0) by0 = y; if (y > by1) by1 = y
                            if (z < bz0) bz0 = z; if (z > bz1) bz1 = z
                        }
                    }
                }
            }
            if (bx1 >= bx0) {
                portalBox = net.minecraft.world.phys.AABB(
                    bx0.toDouble(), by0.toDouble(), bz0.toDouble(),
                    bx1 + 1.0, by1 + 1.0, bz1 + 1.0,
                )
            }
        }
        on<adm.ec.events.RenderExtractEvent> {
            if (!mapInfoOn || !highlightPortal || !adm.ec.skyblock.DungeonUtils.inClear) return@on
            val box = portalBox ?: return@on
            val sc = adm.line.DungeonScore.total
            val col = when {
                sc >= 300 -> portalSPlus
                sc >= 270 -> portalS
                else -> portalUnderS
            }
            if ((col.rgba ushr 24) != 0) {
                adm.ec.utils.render.renderBoundingBox(box, col, adm.ec.utils.render.BoxStyle.FILLED_OUTLINE, lineWidth = 2f, depth = false)
            }
        }
        ScoreTime.install()
        RoomAlerts.install()
        ClearBreakdown.install()
        SkipCounter.install()
    }
}
