package com.engineerclient.dungeon

import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import adm.ec.events.LevelEvent
import adm.ec.events.ScoreUpdateEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.skyblock.DungeonUtils

object ScoreTime {
    private var saidS = false
    private var saidSecrets = false
    // World it was switched off in; a world load missed since -> restart.
    private var offIn = java.lang.ref.WeakReference<Any?>(null)

    fun install() {
        on<LevelEvent.Load> {
            saidS = false
            saidSecrets = false
        }
        on<LevelEvent.Unload> {
            saidS = false
            saidSecrets = false
        }
        // Secrets, needed secrets, boss state all move score -> score change = check trigger. S = 270.
        on<ScoreUpdateEvent> {
            if (!DungeonUtils.inClear || !adm.line.Run.reached("open") || adm.line.Run.over) return@on
            if (runSeconds(DungeonUtils.dungeonTime) < 10) return@on
            if (!saidS && score >= 270 && ClearInfo.showS) {
                saidS = true
                mc.execute { say(ClearInfo.sText) }
            }
            if (!saidSecrets && ClearInfo.showMinSecrets && secretsMet()) {
                saidSecrets = true
                mc.execute { say("&bMin Secrets") }
            }
        }
        SubscribeWhile.add(this, { if (offIn.get() !== mc.level) { saidS = false; saidSecrets = false } }, { offIn = java.lang.ref.WeakReference(mc.level) }) {
            ClearInfo.scoreTimeOn && (ClearInfo.showS || ClearInfo.showMinSecrets)
        }
    }

    private fun secretsMet(): Boolean {
        val needed = DungeonUtils.neededSecretsAmount
        return needed > 0 && DungeonUtils.secretCount >= needed && runSeconds(DungeonUtils.dungeonTime) >= 20
    }

    private fun say(what: String) {
        val time = DungeonUtils.dungeonTime
        val seconds = runSeconds(time)
        val shown = if (seconds < 0) time else "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
        val text = "$what &breached at &a$shown &7(${DungeonUtils.floor?.name ?: "?"})"
        EngineerClient.chat(text.replace('&', '§'))
        if (ClearInfo.scoreTitle) showTitle(text, 1.5)
        ClearInfo.scoreSound.play()
    }

    // Supports both "MM:SS" (e.g. "03:15") and "1h 2m 3s"; -1 if unparseable.
    internal fun runSeconds(time: String): Int {
        val trimmed = time.trim()
        if (':' in trimmed) {
            val parts = trimmed.split(':')
            val nums = parts.map { it.toIntOrNull() ?: return -1 }
            return when (nums.size) {
                2 -> nums[0] * 60 + nums[1]
                3 -> nums[0] * 3600 + nums[1] * 60 + nums[2]
                else -> -1
            }
        }
        var total = 0
        var value = 0
        var digits = false
        var any = false
        for (c in time) {
            if (c in '0'..'9') {
                value = value * 10 + (c - '0')
                digits = true
                continue
            }
            val unit = when (c) { 'h' -> 3600; 'm' -> 60; 's' -> 1; else -> 0 }
            if (digits && unit != 0) {
                total += value * unit
                any = true
            }
            value = 0
            digits = false
        }
        return if (any) total else -1
    }
}
