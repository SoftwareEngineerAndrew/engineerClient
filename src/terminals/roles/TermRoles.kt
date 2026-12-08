package com.engineerclient.terminals.roles

import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.boss.MelodyMessage
import com.adm.utils.playSoundSettings
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.*
import com.engineerclient.EngineerClient.mc
import com.engineerclient.misc.MelodyChat
import com.engineerclient.mixin.HudTitleAccessor
import com.engineerclient.party.TermProgress
import com.engineerclient.terminals.*
import net.minecraft.network.chat.Component

data class Rule(val stack: String, val ifMelody: Int)
data class SectionRole(val terminals: List<Int>, val tasks: String, val rules: List<Rule>) {
    fun next(done: StackTracker.Done): Int? = terminals.firstOrNull { !done.done(it) }
}
class RoleSet(val name: String, val roles: Map<DungeonClass, List<SectionRole>>) {
    fun role(c: DungeonClass, section: Int): SectionRole? = roles[c]?.getOrNull(section - 1)
    override fun toString() = name
}

enum class StackSet(private val label: String, text: String) {
    PF("pf", "Arch: 43 / 4 rl / 4 bl / 2 (no stack responsibilities)\nTank: 21 / ll ee3 / 1 (stack bl if 4 is melody) / 1\nBers: i4 / 53 (stack rl if 4 is melody) / 3 dev / 3 bl\nHeal: ss / 1 (stack 3 if 5 is melody, stack rl if 4 is melody) / 2 dev / 4 bl\nMage: bl ee2 / 2 / core / recore");
    val set = RoleSets.parse(label, text)
    override fun toString() = label
}

enum class StackClass(val clazz: DungeonClass?) { Auto(null), Arch(DungeonClass.ARCHER), Tank(DungeonClass.TANK), Bers(DungeonClass.BERSERK), Heal(DungeonClass.HEALER), Mage(DungeonClass.MAGE) }

object RoleSets {
    private val CLASSES = mapOf("arch" to DungeonClass.ARCHER, "archer" to DungeonClass.ARCHER, "tank" to DungeonClass.TANK, "bers" to DungeonClass.BERSERK, "berserk" to DungeonClass.BERSERK, "berserker" to DungeonClass.BERSERK, "heal" to DungeonClass.HEALER, "healer" to DungeonClass.HEALER, "mage" to DungeonClass.MAGE)
    private val NOTE = Regex("""\(([^)]*)\)""")
    private val RULE = Regex("""(?i)stack\s+(\S+)\s+if\s+(\d)\s+is\s+melody""")
    private val SPACE = Regex("""\s+""")
    val PF get() = StackSet.PF.set
    val all get() = StackSet.entries.map { it.set }

    fun parse(name: String, text: String): RoleSet {
        val roles = LinkedHashMap<DungeonClass, List<SectionRole>>()
        for (line in text.lines()) {
            val colon = line.indexOf(':'); if (colon < 0) continue
            val clazz = CLASSES[line.substring(0, colon).trim().lowercase()] ?: continue
            roles[clazz] = line.substring(colon + 1).split('/').mapIndexed { i, part -> section(i + 1, part) }
        }
        return RoleSet(name, roles)
    }

    private fun section(n: Int, part: String): SectionRole {
        val max = if (n == 2) 5 else 4
        val rules = NOTE.findAll(part).flatMap { RULE.findAll(it.groupValues[1]) }.map { Rule(it.groupValues[1], it.groupValues[2].toInt()) }.filter { it.ifMelody in 1..max }.toList()
        val tasks = NOTE.replace(part, "").trim().replace(SPACE, " ")
        val terminals = tasks.split(' ').filter { it.isNotEmpty() && it.all(Char::isDigit) }.flatMap { it.map(Char::digitToInt) }.filter { it in 1..max }
        return SectionRole(terminals, tasks, rules)
    }
}

object MelodyStack {
    data class Found(val terminal: Int, val strong: Boolean)
    fun pick(linked: Int?, strong: Int?, bare: Int?) = linked?.let { Found(it, true) } ?: strong?.let { Found(it, true) } ?: bare?.let { Found(it, false) }
    fun melodyTerminal(linked: Int?, callerRole: SectionRole?, done: StackTracker.Done) = linked ?: callerRole?.next(done)
    fun stackFor(mine: SectionRole?, melody: Int?) = if (mine == null || melody == null) null else mine.rules.firstOrNull { it.ifMelody == melody }?.stack
    fun interface ClassOf { fun of(name: String): DungeonClass? }
    fun byRole(names: Iterable<String>, self: String, classOf: ClassOf, set: RoleSet, sec: Int, done: StackTracker.Done): Int? {
        for (name in names) if (!name.equals(self, true)) classOf.of(name)?.let { melodyTerminal(null, set.role(it, sec), done)?.let { m -> return m } }
        return null
    }
    fun numberOf(label: String) = if (label.length == 2 && label[0] == 'T') label[1].digitToIntOrNull() else null
}

class StackTracker {
    fun interface Done { fun done(n: Int): Boolean }
    private var section = 0; private var found: MelodyStack.Found? = null; private var stack: String? = null; private var alerted = false; private var ticks = 0
    val up get() = stack != null
    fun reset() { section = 0; found = null; stack = null; alerted = false; ticks = 0 }
    fun needsFind(sec: Int) = sec != section || !alerted && found?.strong != true
    fun tick(sec: Int, find: MelodyStack.Found?, mine: SectionRole?, done: Done, repeat: Int): String? {
        if (sec == 0) { reset(); return null }
        if (sec != section) { reset(); section = sec }
        if (!alerted) {
            if (find != null && found?.strong != true) found = find
            val m = found?.terminal ?: return null
            if (done.done(m) || mine == null) return null
            return MelodyStack.stackFor(mine, m)?.also { stack = it; alerted = true; ticks = 0 }
        }
        val s = stack ?: return null; val m = found?.terminal ?: return null; val target = s.toIntOrNull()
        if (done.done(m) || (target != null && done.done(target))) { stack = null; return null }
        return if (repeat > 0 && ++ticks % repeat == 0) s else null
    }
}

object StackAlert : StackTracker.Done, MelodyStack.ClassOf {
    private val tracker = StackTracker()
    private var section = 0; private var title: Component? = null; private var titleLeft = 0
    private fun reset() { tracker.reset(); section = 0; title = null; titleLeft = 0 }

    fun install() {
        on<TickEvent.End> { EngineerClient.safely("stack alert") { tick() } }
        on<LevelEvent.Load> { reset() }
        SubscribeWhile.add(this, ::reset) { TerminalSection.stackAlertOn }
    }

    private fun tick() {
        val sec = P3Terminals.liveSection().also { section = it }
        val find = if (sec != 0 && tracker.needsFind(sec)) findMelody(sec) else null
        val mine = (TerminalSection.stackClass.clazz ?: ClassDetect.myClass())?.let { TerminalSection.stackSet.set.role(it, sec) }
        tracker.tick(sec, find, mine, this, TerminalSection.stackRepeat)?.let(::fire)
        if (titleLeft > 0) {
            titleLeft--
            val t = title ?: return; val hud = mc.gui.hud as HudTitleAccessor
            if (!tracker.up) { titleLeft = 0; if (hud.`ec$title`() === t) hud.`ec$setTitleTime`(0) }
            else if (hud.`ec$title`() !== t) show(t, titleLeft)
        }
    }

    private fun findMelody(sec: Int): MelodyStack.Found? {
        val self = mc.user.name
        TermProgress.melodyTerminal()?.takeIf { !it.first.equals(self, true) }?.let { link ->
            P3Terminals.all.getOrNull(link.second)?.takeIf { it.section == sec }?.let { return MelodyStack.pick(MelodyStack.numberOf(it.label), null, null) }
        }
        val set = TerminalSection.stackSet.set; val chat = MelodyChat.section == sec
        val strong = MelodyStack.byRole(MelodyMessage.socketMelody(), self, this, set, sec, this) ?: if (chat) MelodyStack.byRole(MelodyChat.going(), self, this, set, sec, this) else null
        val bare = if (strong == null && chat) MelodyStack.byRole(MelodyChat.called(), self, this, set, sec, this) else null
        return MelodyStack.pick(null, strong, bare)
    }

    override fun of(name: String) = DungeonUtils.dungeonTeammates.firstOrNull { it.name.equals(name, true) }?.clazz
    override fun done(n: Int) = P3Terminals.indexOf(section, n).let { it >= 0 && P3Terminals.isDone(it) }

    private fun fire(s: String) {
        if (TerminalSection.stackTitle) {
            val r = TerminalSection.stackRepeat
            titleLeft = if (r > 0) maxOf(r + 5, 20) else 20
            title = Component.literal("§6Stack §f$s").also { show(it, titleLeft) }
        }
        if (TerminalSection.stackSound) playSoundSettings(TerminalSection.stackSoundSettings(), loud = true)
    }

    private fun show(t: Component, stay: Int) { mc.gui.hud.setTimes(0, stay, 5); mc.gui.hud.setTitle(t) }
}
