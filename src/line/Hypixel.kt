package adm.line

import adm.features.performance.Performance
import net.hypixel.modapi.HypixelModAPI
import net.hypixel.modapi.packet.impl.clientbound.ClientboundPartyInfoPacket
import net.hypixel.modapi.packet.impl.clientbound.ClientboundPingPacket
import net.hypixel.modapi.packet.impl.clientbound.event.ClientboundLocationPacket

object Hypixel {
    fun install() {
        HypixelModAPI.getInstance().subscribeToEventPacket(ClientboundLocationPacket::class.java)
        handlers()
    }

    fun handlers() {
        val api = HypixelModAPI.getInstance()
        api.createHandler(ClientboundLocationPacket::class.java) { p ->
            Encoder.hypixel(Location(p.serverName, p.serverType.map { it.name }.orElse(null), p.lobbyName.orElse(null), p.mode.orElse(null), p.map.orElse(null)))
        }
        api.createHandler(ClientboundPartyInfoPacket::class.java) { p ->
            Encoder.hypixel(Party(if (!p.isInParty) null else p.memberMap.values.map { Member(it.uuid, it.role.name) }))
        }
        api.createHandler(ClientboundPingPacket::class.java) { _ ->
            Performance.onHypixelPong()
        }
    }
}
