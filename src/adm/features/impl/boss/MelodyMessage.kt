package com.adm.features.impl.boss

import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.party.PartyChat
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.SetSlotEvent
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.getPositionString
import com.adm.utils.hexText
import com.adm.utils.network.WebUtils.gson
import com.adm.utils.network.webSocket
import com.adm.utils.render.getStringWidth
import com.adm.utils.render.text
import com.adm.utils.sendChatMessage
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import com.engineerclient.terminals.TerminalEvent
import com.engineerclient.terminals.TerminalTypes
import com.engineerclient.terminals.TerminalUtils
import com.engineerclient.terminals.sim.TermSimGUI
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import java.util.concurrent.ConcurrentHashMap

object MelodyMessage : Module(
    name = "Melody Message",
    description = "Helpful messages for the melody terminal in floor 7."
) {
    private val melodyProgress by BooleanSetting("Melody Progress", false, desc = "Tells the party about melody terminal progress.")
    private val melodySendCoords by BooleanSetting("Melody Send Coords", false, desc = "Sends the coordinates of the melody terminal.").withDependency { melodyProgress }
    private val melodyOpen by BooleanSetting("Melody Open", false, desc = "Tells the party when you open the melody terminal.")
    private val melodyOpenText by StringSetting("Melody Open Text", "Melody open!", 64, desc = "The party message sent when you open melody.", placeholder = "Melody open!").withDependency { melodyOpen }

    private val melodyGui by HUD("Progress GUI", "Each teammate's melody: from the party link, Odin's socket, else party chat.", true) { example ->
        var rows = 0
        var captionWidth = 0
        val self = mc.user.name
        if (example) {
            captionWidth = drawRow(preview, 0, self)
            rows = 1
        }
        if (melodyWebSocket.connected || melodies.isNotEmpty()) {
            var row = 0
            for ((name, data) in melodies) {
                if (name == self) continue
                captionWidth = maxOf(captionWidth, drawRow(data, row, name))
                rows = maxOf(rows, row + 1)
                row++
            }
        }
        (cell * 5 + 2 + captionWidth) to (cell * rows)
    }.withStateHash { guiHash() }

    // Bumped after every mutation (websocket, party chat, clear), all on the client thread (websocket messages are handed over):
    // zero-alloc O(1) hashing, and HudVersions.data moves the HUD epoch so the row shows the frame it changed (L18).
    private var stateVersion = 0

    private fun changed() {
        if (!mc.isSameThread) {
            io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.DATA_OFF_THREAD)
            if (!offThreadLogged) {
                offThreadLogged = true
                com.engineerclient.EngineerClient.logger.error("[HUD][MELODY][OFF_THREAD] thread={} (rows race the HUD; hand it to mc.execute)", Thread.currentThread().name)
            }
        }
        stateVersion++
        io.github.aeterna.gui.HudVersions.dataChanged()
    }

    private var offThreadLogged = false

    // the HUD draws only rows (guiHash is 0 without any): an empty clear changes nothing it shows, so no epoch move
    // (cp19 dumps: every world load bumped HudVersions.data with no rows)
    private fun clearRows() {
        socketNames.clear()
        if (melodies.isEmpty()) return
        melodies.clear()
        changed()
    }

    // Zero-alloc version hash; returns 0L when no melody row is active.
    private fun guiHash(): Long {
        val v = stateVersion
        if (melodies.isEmpty()) return 0L
        return (EngineerHudCache.mix(v.toLong(), showPlayer.ordinal) shl 1) or 1L
    }

    private val showPlayer by SelectorSetting("Show Player", ShowPlayer.NONE, desc = "How player details should be rendered in the Melody GUI.")

    val melodyWebSocket = webSocket {
        onMessage { message ->
            val update = try { gson.fromJson(message, UpdateMessage::class.java) } catch (_: Exception) { return@onMessage }
            // parsed here, applied on the client thread: the rows and the teammate list are client-thread state; it runs at the
            // next frame's task drain (Minecraft.runTick runAllTasks every frame), under a frame later
            mc.execute { applySocket(update) }
        }
    }

    private fun applySocket(update: UpdateMessage) {
        val name = update.username
        val clazz = DungeonUtils.dungeonTeammates.find { it.name == name }?.clazz ?: return
        // link/socket row outranks chat row
        val data = melodies[name]?.takeIf { !it.chat } ?: MelodyData(null, null, null, clazz).also { melodies[name] = it }
        socketNames += name
        when (update.type) {
            CLOSED -> { melodies.remove(name); socketNames -= name }
            CLAY -> data.clay = update.slot
            PURPLE -> data.purple = update.slot
            PANE -> data.pane = update.slot
        }
        io.github.aeterna.gui.HudWaveStats.inc(io.github.aeterna.gui.HudWaveStats.MELODY_SOCKET_APPLIED)
        changed()
    }

    private val melodies = ConcurrentHashMap<String, MelodyData>()
    // link/Odin-socket rows only: chat row can read 100% with melody already done
    private val socketNames = ConcurrentHashMap.newKeySet<String>()
    private val sent = MelodyData(null, null, null, DungeonClass.EMPTY)
    private val preview = MelodyData(3, 1, 2, DungeonClass.ARCHER)

    init {
        on<TerminalEvent.Open> {
            if (!inLiveMelody(terminal.type)) return@on
            if (melodyOpen && melodyOpenText.isNotBlank()) PartyChat.say(melodyOpenText)
            if (melodySendCoords) sendChatMessage(getPositionString())
        }

        on<MessageEvent.Chat> {
            when (message) {
                CORE_OPENING -> {
                    melodyWebSocket.shutdown()
                    clearRows()
                }
                GOLDOR_START -> LocationUtils.lobbyId?.let { melodyWebSocket.connect("${ClickGUIModule.webSocketUrl}$it") }
            }
        }

        on<SetSlotEvent> {
            if (melodyProgress) onMelodySlot(slotIndex, itemStack.item)
        }

        on<LevelEvent.Load> {
            melodyWebSocket.shutdown()
            melodies.clear()
            socketNames.clear()
            sent.clay = null
            sent.purple = null
            sent.pane = null
            clearRows()
        }

        on<TerminalEvent.Close> {
            if (terminal.type == TerminalTypes.MELODY) melodyWebSocket.send(update(CLOSED, 0))
        }
    }

    // party-chat % -> row; ignored if link/socket already has teammate
    fun chatProgress(name: String, percent: Int) {
        val have = melodies[name]
        if (have != null && !have.chat) return
        val clay = when { percent >= 75 -> 4; percent >= 50 -> 3; percent >= 25 -> 2; else -> 1 }
        if (have == null) {
            val clazz = DungeonUtils.dungeonTeammates.firstOrNull { it.name.equals(name, true) }?.clazz ?: return
            melodies[name] = MelodyData(null, null, clay, clazz).apply { chat = true }
            changed()
        } else if ((have.clay ?: 1) < clay) {
            have.clay = clay
            changed()
        }
    }

    fun socketProgress(): Map<String, Double> {
        val self = mc.user.name
        val out = HashMap<String, Double>()
        for ((name, data) in melodies) {
            val clay = data.clay ?: continue
            if (!data.chat && name != self) out[name] = (clay - 1).coerceIn(0, 4) / 4.0
        }
        return out
    }

    // = socketProgress().isNotEmpty(), no map
    fun hasSocketProgress(): Boolean {
        val self = mc.user.name
        for ((name, data) in melodies) if (data.clay != null && !data.chat && name != self) return true
        return false
    }

    fun socketMelody(): Set<String> = socketNames

    fun chatDone(name: String? = null) {
        if (melodies.entries.removeIf { it.value.chat && (name == null || it.key.equals(name, true)) }) changed()
    }

    private fun inLiveMelody(type: TerminalTypes) =
        type == TerminalTypes.MELODY && DungeonUtils.getF7Phase() == M7Phases.P3 && mc.gui.screen() !is TermSimGUI

    private fun onMelodySlot(slot: Int, item: Item) {
        val term = TerminalUtils.currentTerm ?: return
        if (!inLiveMelody(term.type)) return

        if (item == Items.DYED_TERRACOTTA.pick(DyeColor.LIME)) {
            val row = slot / 9
            if (sent.clay == row) return
            melodyWebSocket.send(update(CLAY, row))
            when (row) {
                2 -> PartyChat.say("Melody 33%")
                3 -> PartyChat.say("Melody 67%")
            }
            sent.clay = row
            return
        }

        val purple = item == Items.STAINED_GLASS_PANE.pick(DyeColor.MAGENTA)
        if (!purple && item != Items.STAINED_GLASS_PANE.pick(DyeColor.LIME)) return
        val column = slot % 9 - 1
        if (column !in 0..4 || slot >= 36) return
        if (purple) {
            if (sent.purple == column) return
            sent.purple = column
            melodyWebSocket.send(update(PURPLE, column))
        } else {
            if (sent.pane == column) return
            sent.pane = column
            melodyWebSocket.send(update(PANE, column))
        }
    }

    private fun update(type: Int, slot: Int): String = gson.toJson(UpdateMessage(mc.user.name, type, slot))

    private val cell by lazy { getStringWidth("§d■") }

    private fun GuiGraphicsExtractor.drawRow(data: MelodyData, row: Int, name: String): Int {
        val y = cell * row - 1
        val pane = data.pane
        val purple = data.purple
        for (column in 0 until 5) {
            val square = if (data.chat) UNKNOWN_SQUARE else if (column == pane) PANE_SQUARE else if (column == purple) PURPLE_SQUARE else EMPTY_SQUARE
            text(square, cell * column, y)
        }
        val clay = data.clay ?: return 0
        val mode = showPlayer
        val key = clay * 4 + mode.ordinal
        val hex = data.dungeonClass.hexCode
        if (data.captionKey != key || data.captionName !== name || data.captionHex !== hex) {
            data.captionKey = key
            data.captionName = name
            data.captionHex = hex
            data.caption = hexText("$clay ${playerTag(mode, data.dungeonClass, hex, name)}").visualOrderText
            data.captionWidth = mc.font.width(data.caption)
        }
        text(data.caption, cell * 5 + 2, y)
        return data.captionWidth
    }

    private fun playerTag(mode: ShowPlayer, clazz: DungeonClass, hex: String, name: String): String = when (mode) {
        ShowPlayer.NONE -> ""
        ShowPlayer.CLASS -> "$hex${clazz.name.lowercase()}"
        ShowPlayer.NAME -> "§6$name"
        ShowPlayer.CLASS_AND_NAME -> "§6$name §8($hex${clazz.name.lowercase()}§8)"
    }

    private const val CLOSED = 0
    private const val CLAY = 1
    private const val PURPLE = 2
    private const val PANE = 5

    private const val CORE_OPENING = "The Core entrance is opening!"
    private const val GOLDOR_START = "[BOSS] Goldor: Who dares trespass into my domain?"

    private const val PANE_SQUARE = "§a■"
    private const val PURPLE_SQUARE = "§d■"
    private const val EMPTY_SQUARE = "§f■"
    private const val UNKNOWN_SQUARE = "§8■"

    private data class UpdateMessage(val username: String, val type: Int, val slot: Int)

    private data class MelodyData(var purple: Int?, var pane: Int?, var clay: Int?, val dungeonClass: DungeonClass) {
        var chat = false
        var captionKey = -1
        var captionName: String? = null
        var captionHex: String? = null
        var caption: FormattedCharSequence = FormattedCharSequence.EMPTY
        var captionWidth = 0
    }

    private enum class ShowPlayer(private val label: String) {
        NONE("None"), CLASS("Class"), NAME("Name"), CLASS_AND_NAME("Class & Name");

        override fun toString(): String = label
    }
}
