package com.engineerclient.dungeon

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.events.CheckmarkUpdateEvent
import adm.ec.events.LevelEvent
import adm.ec.events.RoomEnterEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.features.impl.dungeon.SecretClicked
import adm.ec.skyblock.DungeonRoom
import adm.ec.skyblock.MapCheckmark
import adm.ec.utils.Colors
import adm.ec.utils.render.textDim
import adm.ec.utils.noControlCodes
import adm.ec.skyblock.DungeonUtils
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import java.util.Optional

object SecretCounter {
    private val dropdown = DropdownSetting("Counter", desc = "The room's secret count as a HUD.")
    private val show = BooleanSetting("Show Counter", true, desc = "The room's secrets found and total; the action bar's count goes while it's on.").withDependency { dropdown.value }
    private val hud = SecretClicked.HUD("Secret Counter", "Where the counter sits.", false, 470, 300, 1.5f) { example ->
        if (!show.value) return@HUD 0 to 0
        val (found, max) = if (example) 3 to 5 else count?.takeIf { DungeonUtils.inClear } ?: return@HUD 0 to 0
        val color = when {
            found >= max -> "§a"
            found == 0 -> "§c"
            else -> "§e"
        }
        textDim("$color$found/$max", 0, 0, Colors.WHITE)
    }.withStateHash {
        syncCurrentRoomCheckmark(DungeonUtils.currentRoom)
        val c = count
        if (c == null || !show.value || !DungeonUtils.inClear) 0L else EngineerHudCache.mix(c.first + 1L, c.second)
    }.withActiveWhen { show.value }.withPhase(adm.kit.HudPhase.CLEAR).withDependency { dropdown.value }

    private val SECRETS = Regex("""\s*(§.)*\d+/\d+ Secrets""")
    private val COUNT = Regex("""(\d+)/(\d+) Secrets""")
    private var count: Pair<Int, Int>? = null

    private fun on() = SecretClicked.enabled && show.value && DungeonUtils.inDungeons

    internal fun syncCurrentRoomCheckmark(room: DungeonRoom?) {
        if (room == null) return
        val max = (room.data?.maxSecrets ?: 0).takeIf { it > 0 } ?: count?.second ?: return
        if (room.checkmark == MapCheckmark.GREEN && max > 0) {
            if (room.foundSecrets < max) room.foundSecrets = max
            count = max to max
        }
    }

    internal fun getCountForTest(): Pair<Int, Int>? = count
    internal fun setCountForTest(v: Pair<Int, Int>?) { count = v }

    fun install() {
        SecretClicked.registerSetting(dropdown)
        SecretClicked.registerSetting(show)
        SecretClicked.registerSetting(hud)
        on<LevelEvent.Load> { count = null }
        // scanned room's numbers until action bar has a count
        on<RoomEnterEvent> {
            val r = room
            val max = r?.data?.maxSecrets ?: 0
            count = if (r == null || max <= 0) null
            else (if (r.checkmark == MapCheckmark.GREEN) max else r.foundSecrets) to max
        }
        on<CheckmarkUpdateEvent> {
            if (room === DungeonUtils.currentRoom && checkmark == MapCheckmark.GREEN) {
                syncCurrentRoomCheckmark(room)
            }
        }
        on<TickEvent.End> {
            if (on()) syncCurrentRoomCheckmark(DungeonUtils.currentRoom)
        }
        SubscribeWhile.add(this, { count = null }) { SecretClicked.enabled && show.value }
    }

    @JvmStatic
    fun overlay(c: Component): Component {
        if (!on()) return c
        val m = COUNT.find(c.string.noControlCodes) ?: return c
        val found = m.groupValues[1].toInt()
        val max = m.groupValues[2].toInt()
        val cur = DungeonUtils.currentRoom
        if (cur != null && cur.checkmark == MapCheckmark.GREEN && max > 0) {
            cur.foundSecrets = max
            count = max to max
        } else {
            if (cur != null && found >= 0) cur.foundSecrets = found
            count = found to max
        }
        return without(c, SECRETS)
    }

    private fun without(c: Component, cut: Regex): Component {
        val parts = ArrayList<Pair<Style, String>>()
        c.visit({ style, text -> parts += style to text; Optional.empty<Unit>() }, Style.EMPTY)
        val plain = parts.joinToString("") { it.second }
        val range = cut.find(plain)?.range ?: return c
        val out: MutableComponent = Component.empty()
        var at = 0
        for ((style, text) in parts) {
            val start = at; val end = at + text.length
            at = end
            val keep = buildString { for (i in start until end) if (i !in range) append(text[i - start]) }
            if (keep.isNotEmpty()) out.append(Component.literal(keep).setStyle(style))
        }
        return out
    }
}
