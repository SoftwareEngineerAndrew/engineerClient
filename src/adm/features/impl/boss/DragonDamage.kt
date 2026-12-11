package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.utils.ServerUtils
import com.adm.utils.modMessage
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.pov.PoseShare
import com.engineerclient.terminals.TermDoneWarning
import net.minecraft.world.entity.boss.enderdragon.EnderDragon
import java.nio.ByteBuffer

// tracked and sent whatever the setting, since teammates count on it
object DragonDamage {
    const val DAMAGE = 5
    private const val WAIT_MS = 1500L
    private const val MATCH_MS = 8000L

    private class Report(val damage: Double, val at: Long)
    private class Death(val dragon: WitherDragonsEnum, val ledger: DamageLedger, val arrows: Map<String, Int>, val tick: Long) {
        var at = 0L
    }

    private val sizes = HitSizes()
    private val ledgers = HashMap<WitherDragonsEnum, DamageLedger>()
    private val reports = HashMap<WitherDragonsEnum, HashMap<String, Report>>()
    private val deaths = ArrayList<Death>()
    // server tick handled on the client thread: hits and drops of one tick stay together when a slow frame runs several client ticks
    private val ticks get() = ServerUtils.clientServerTick.toLong()

    fun clear() { sizes.clear(); ledgers.clear(); reports.clear(); deaths.clear() }

    fun spawned(d: WitherDragonsEnum) {
        ledgers[d] = DamageLedger(sizes)
        reports.remove(d)
    }

    fun health(dragon: EnderDragon, hp: Float) {
        val d = WitherDragonsEnum.entries.firstOrNull { it.entityUUID == dragon.uuid } ?: return
        val l = ledgers[d] ?: return
        if (dragon.maxHealth > DragonCheck.SYNCED_HP) l.start(dragon.maxHealth.toDouble())
        l.health(ticks, hp.toDouble())
    }

    // arrows come under the party's spelling of a name, own melee under the account's
    fun arrowHit(d: WitherDragonsEnum, owner: String) { ledgers[d]?.hit(ticks, owner.lowercase()) }

    // a dragon's parts take the ids right after it
    fun attacked(entityId: Int) {
        val level = mc.level ?: return
        for (d in WitherDragonsEnum.entries) {
            if (d.state != WitherDragonState.ALIVE) continue
            val dragon = d.entityUUID?.let { level.getEntity(it) } as? EnderDragon ?: continue
            if (entityId < dragon.id || entityId > dragon.id + PARTS) continue
            ledgers[d]?.hit(ticks, mc.user.name.lowercase(), ServerUtils.pingTicks, DamageLedger.MELEE_SLACK)
            return
        }
    }

    fun tick() {
        for (l in ledgers.values) l.resolve(ticks)
        if (deaths.isEmpty()) return
        val now = System.currentTimeMillis()
        val it = deaths.iterator()
        while (it.hasNext()) {
            val death = it.next()
            if (death.at == 0L) {
                if (ticks < death.tick + DamageLedger.RESOLVE) { death.ledger.resolve(ticks); continue }
                settle(death, now)
            } else if (now - death.at >= WAIT_MS) {
                it.remove()
                if (WitherDragons.enabled && WitherDragons.damageBoard) print(death)
            }
        }
    }

    fun died(d: WitherDragonsEnum, arrows: Map<String, Int>?) {
        val l = ledgers.remove(d) ?: return
        deaths += Death(d, l, arrows ?: emptyMap(), ticks)
    }

    private fun settle(death: Death, now: Long) {
        death.ledger.resolve(ticks, force = true)
        death.at = now
        val me = mc.user.name.lowercase()
        val mine = death.ledger.damage[me] ?: 0.0
        reports.getOrPut(death.dragon) { HashMap() }[me] = Report(mine, now)
        PoseShare.shareReliable(ByteBuffer.allocate(11).put(TermDoneWarning.KIND.toByte()).put(DAMAGE.toByte())
            .put(death.dragon.ordinal.toByte()).putLong(mine.toLong()).array())
    }

    fun heard(sender: String, b: ByteBuffer) {
        if (b.remaining() != 9) return
        val ordinal = b.get().toInt() and 255
        val damage = b.getLong().toDouble()
        val d = WitherDragonsEnum.entries.getOrNull(ordinal) ?: return
        if (damage < 0) return
        mc.execute { EngineerClient.safely("dragon damage") {
            reports.getOrPut(d) { HashMap() }[sender.lowercase()] = Report(damage, System.currentTimeMillis())
        } }
    }

    private fun print(death: Death) {
        val d = death.dragon
        val party = DungeonUtils.dungeonTeammates.map { it.name }.ifEmpty { listOf(mc.user.name) }
        val heard = reports.remove(d).orEmpty().filterValues { kotlin.math.abs(it.at - death.at) <= MATCH_MS }
        val byName = HashMap<String, Double>()
        for ((key, r) in heard) byName[party.firstOrNull { it.equals(key, ignoreCase = true) } ?: continue] = r.damage
        val (rows, left) = DamageBoard.rows(byName, party)
        if (rows.isEmpty()) return
        val line = rows.joinToString("§7, ") { r ->
            val arrows = death.arrows.entries.firstOrNull { it.key.equals(r.name, ignoreCase = true) }?.value ?: 0
            "§f${r.name} §e${DamageBoard.short(r.damage)} §8($arrows)"
        }
        val rest = if (left > 0) " §8+$left without EngineerClient" else ""
        modMessage("§${d.colorCode}${d.name} §7damage: $line$rest")
    }

    private const val PARTS = 8
}
