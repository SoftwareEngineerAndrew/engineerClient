package adm.line

import adm.features.performance.Performance
import net.hypixel.modapi.HypixelModAPI
import net.hypixel.modapi.packet.impl.clientbound.ClientboundPartyInfoPacket
import net.hypixel.modapi.packet.impl.clientbound.ClientboundPingPacket
import net.hypixel.modapi.packet.impl.clientbound.event.ClientboundLocationPacket
import net.hypixel.modapi.packet.impl.serverbound.ServerboundPartyInfoPacket

object Hypixel {
    @Volatile private var lastPartyInfoRequestMs: Long = 0L
    private const val PARTY_INFO_DEBOUNCE_MS = 1500L

    /** Requests authoritative party member list/count from Hypixel Mod API (debounced). */
    fun requestPartyInfo(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPartyInfoRequestMs < PARTY_INFO_DEBOUNCE_MS) return
        lastPartyInfoRequestMs = now
        runCatching {
            HypixelModAPI.getInstance().sendPacket(ServerboundPartyInfoPacket())
        }
    }

    fun install() {
        HypixelModAPI.getInstance().subscribeToEventPacket(ClientboundLocationPacket::class.java)
        handlers()
    }

    fun handlers() {
        val api = HypixelModAPI.getInstance()
        api.createHandler(ClientboundLocationPacket::class.java) { p ->
            Encoder.hypixel(Location(p.serverName, p.serverType.map { it.name }.orElse(null), p.lobbyName.orElse(null), p.mode.orElse(null), p.map.orElse(null)))
            requestPartyInfo()
        }
        api.createHandler(ClientboundPartyInfoPacket::class.java) { p ->
            Encoder.hypixel(Party(if (!p.isInParty) null else p.memberMap.values.map { Member(it.uuid, it.role.name) }))
            val mc = net.minecraft.client.Minecraft.getInstance()
            val conn = mc.connection
            val leader = if (!p.isInParty) null else p.leader.map { uuid ->
                conn?.getPlayerInfo(uuid)?.profile?.name
            }.orElse(null)
            val names = if (!p.isInParty) emptyList() else p.memberMap.keys.mapNotNull { uuid ->
                conn?.getPlayerInfo(uuid)?.profile?.name
            }
            val count = if (!p.isInParty) 0 else p.memberMap.size
            adm.ec.skyblock.PartyUtils.onPartyInfo(p.isInParty, leader, names, count)
        }
        api.createHandler(ClientboundPingPacket::class.java) { _ ->
            Performance.onHypixelPong()
        }
    }
}
